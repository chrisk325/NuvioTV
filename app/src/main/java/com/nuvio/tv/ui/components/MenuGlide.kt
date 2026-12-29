package com.nuvio.tv.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import kotlin.math.abs
import kotlin.math.exp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/*
 * The gliding highlight of menus: one pill that travels from the row that had focus to the row that
 * has it now, instead of one row fading out while the next fades in.
 *
 * The pill is always drawn by the focused row, in that row's own coordinates, shifted by the way it
 * still has to go. It therefore scrolls with the list, and a frame of the move redraws that one row
 * and the letters it touches: nothing is composed, measured or laid out while it travels. When focus
 * moves on in mid-flight the next row takes over the pill where it is, with the speed it has, so a
 * held key is one continuous movement.
 */

/** Natural frequency (rad/s) of the glide, critically damped: nine tenths of the way in 0.15 s, no overshoot. */
private const val GLIDE_RATE = 25.5f

/** The same motion as the stiffness of a spring, for the lists the highlight is in. */
internal const val GLIDE_STIFFNESS = GLIDE_RATE * GLIDE_RATE
private const val SETTLE_DISTANCE = 0.5f
private const val SETTLE_SPEED = 30f

/** Where there is no pill to move, it fades in on its row, and out when focus leaves the menu. */
private const val FADE_SECONDS = 0.1f
private const val FIRST_STEP_SECONDS = 1f / 60f

/** After a late frame the pill goes on from where it was, rather than jumping to where it would be. */
private const val LONGEST_STEP_SECONDS = 1f / 30f

/** Rows more solid than this hide what is behind them, so the pill always passes over them. */
private const val SOLID_ROW_ALPHA = 0.6f
private const val FAINTEST_FILL = 0.04f

/** How far each edge of the pill is from the edge of its row, and how fast it is closing in. */
internal class GlideMotion {
    private val offset = FloatArray(4)
    private val speed = FloatArray(4)

    var moving = false
        private set

    val left: Float get() = offset[0]
    val top: Float get() = offset[1]
    val right: Float get() = offset[2]
    val bottom: Float get() = offset[3]

    /** From the middle of the row to the middle of the pill. */
    val centerX: Float get() = (offset[0] + offset[2]) / 2f
    val centerY: Float get() = (offset[1] + offset[3]) / 2f

    val distance: Float get() = maxOf(maxOf(abs(left), abs(top)), maxOf(abs(right), abs(bottom)))

    fun rest() {
        offset.fill(0f)
        speed.fill(0f)
        moving = false
    }

    /**
     * Continues the pill of [other], whose row has its top left corner at ([x], [y]) in this row and
     * is larger than this one by [wider] and [taller].
     */
    fun takeOver(other: GlideMotion, x: Float, y: Float, wider: Float, taller: Float) {
        offset[0] = other.offset[0] + x
        offset[1] = other.offset[1] + y
        offset[2] = other.offset[2] + x + wider
        offset[3] = other.offset[3] + y + taller
        other.speed.copyInto(speed)
        moving = true
    }

    /** Moves on by [seconds]. False once the pill has arrived. */
    fun step(seconds: Float): Boolean {
        if (!moving) return false
        val decay = exp(-GLIDE_RATE * seconds)
        var arrived = true
        for (edge in 0..3) {
            val push = speed[edge] + GLIDE_RATE * offset[edge]
            val next = (offset[edge] + push * seconds) * decay
            val nextSpeed = (speed[edge] - GLIDE_RATE * push * seconds) * decay
            offset[edge] = next
            speed[edge] = nextSpeed
            if (abs(next) >= SETTLE_DISTANCE || abs(nextSpeed) >= SETTLE_SPEED) arrived = false
        }
        if (arrived) rest()
        return moving
    }
}

/** The one highlight that the rows of a menu share. [beneath]: see [MenuGlideScope]. */
@Stable
internal class MenuGlide(val beneath: Boolean = false) {
    /** The row that is drawing the pill. */
    var owner: MenuGlideNode? = null

    /** Colours that rows of this menu take on with focus. */
    val fills = HashSet<Color>()
}

internal val LocalMenuGlide = staticCompositionLocalOf<MenuGlide?> { null }

/**
 * Lets the highlight glide between the focusable rows and buttons in [content].
 *
 * It passes over the row it leaves. With [beneath] it passes under that row's text instead, which
 * takes a list of see-through rows with nothing drawn behind them in the same parent.
 */
@Composable
internal fun MenuGlideScope(beneath: Boolean = false, content: @Composable () -> Unit) {
    val glide = remember(beneath) { MenuGlide(beneath) }
    CompositionLocalProvider(LocalMenuGlide provides glide, content = content)
}

/** What a row knows of the highlight, for the colour of its text. */
@Stable
internal class MenuGlideRow(val host: MenuGlide) {
    /** The row whose pill is over this one, or still leaving it. */
    var pill by mutableStateOf<MenuGlideNode?>(null)

    /**
     * How much of this row the pill lights, 0 to 1. The ink turns while the edge of the pill crosses
     * the letters. Changes on every frame of the glide, so read it while drawing.
     */
    fun light(): Float = pill?.lightOn(this) ?: 0f
}

@Composable
internal fun rememberMenuGlideRow(): MenuGlideRow {
    val host = LocalMenuGlide.current
    return remember(host) { MenuGlideRow(host ?: MenuGlide()) }
}

/** True while the pill covers more than half of this row. Changes twice per visit, not per frame. */
@Composable
internal fun MenuGlideRow.rememberLit(): State<Boolean> =
    remember(this) { derivedStateOf { light() > 0.5f } }

/**
 * The gliding highlight of a menu row. Put it before the `focusable`/`clickable`, and give the row no
 * focus fill or border of its own.
 *
 * [rest] is the fill the row has without focus, where the row leaves it out while focused. [merges]
 * is for a row that keeps a fill of the colour of the pill: the pill dissolves into it.
 */
internal fun Modifier.menuGlide(
    row: MenuGlideRow,
    fill: Color,
    shape: Shape,
    ring: Border? = null,
    rest: Color = Color.Transparent,
    merges: Boolean = false,
    active: Boolean = true
): Modifier = this then MenuGlideElement(row, fill, shape, ring, rest, merges, active && fill.alpha > FAINTEST_FILL)

internal data class MenuGlideElement(
    val row: MenuGlideRow,
    val fill: Color,
    val shape: Shape,
    val ring: Border?,
    val rest: Color,
    val merges: Boolean,
    val active: Boolean
) : ModifierNodeElement<MenuGlideNode>() {
    override fun create() = MenuGlideNode(this)
    override fun update(node: MenuGlideNode) = node.update(this)
    override fun InspectorInfo.inspectableProperties() {
        name = "menuGlide"
    }
}

internal class MenuGlideNode(private var spec: MenuGlideElement) :
    Modifier.Node(),
    LayoutModifierNode,
    DrawModifierNode,
    FocusEventModifierNode,
    CompositionLocalConsumerModifierNode {

    override val shouldAutoInvalidate: Boolean = false

    private val motion = GlideMotion()
    private var fade = 0f
    private var fadingOut = false
    private var focused = false
    private var running: Job? = null

    /** Changes on every frame of the glide; reading it is what redraws. */
    private var frame by mutableIntStateOf(0)
    private var shown by mutableStateOf(false)
    private var order by mutableFloatStateOf(0f)

    private var box = IntSize.Zero
    private var ownRadius = 0f
    private var ownRadiusSize = Size.Unspecified

    // The pill as it was taken over, to blend from.
    private var startDistance = 0f
    private var startRadius = 0f
    private var startFill = Color.Unspecified

    // The row it came from: where its middle is from here, and how far apart the two rows are when
    // they just touch.
    private var previous: MenuGlideNode? = null
    private var previousX = 0f
    private var previousY = 0f
    private var reachX = 1f
    private var reachY = 1f

    override fun onAttach() {
        announce()
    }

    override fun onDetach() {
        if (spec.row.host.owner === this) spec.row.host.owner = null
        focused = false
        stop()
    }

    fun update(next: MenuGlideElement) {
        val last = spec
        if (last == next) return
        if (last.row !== next.row || (last.active && !next.active)) {
            if (last.row.host.owner === this) last.row.host.owner = null
            stop()
        }
        spec = next
        ownRadiusSize = Size.Unspecified
        announce()
        if (focused && next.active && next.row.host.owner !== this) arrive()
        invalidateDraw()
    }

    private fun announce() {
        if (spec.active && !spec.merges) spec.row.host.fills += spec.fill
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        box = IntSize(placeable.width, placeable.height)
        return layout(placeable.width, placeable.height) { placeable.place(0, 0, order) }
    }

    override fun onFocusEvent(focusState: FocusState) {
        val now = focusState.isFocused
        if (now == focused) return
        focused = now
        if (now) arrive() else leave()
    }

    private fun arrive() {
        if (!spec.active) return
        val host = spec.row.host
        // A picture card, say, whose colour is the same with and without focus: no pill comes to it.
        if (spec.merges && spec.fill !in host.fills) return
        val old = host.owner
        if (old !== this) {
            host.owner = this
            val taken = old != null && takeOver(old)
            old?.handOver(if (taken) this else null)
            if (!taken) {
                motion.rest()
                fade = 0f
            }
        }
        fadingOut = false
        shown = true
        order = if (host.beneath && !spec.merges && spec.rest.alpha <= SOLID_ROW_ALPHA) -1f else 1f
        spec.row.pill = this
        run()
    }

    /** False where the two rows have no common place to travel in, as when the old one is gone. */
    private fun takeOver(old: MenuGlideNode): Boolean {
        if (!old.shown || !old.isAttached || box.width == 0 || box.height == 0) return false
        val there = runCatching { old.requireLayoutCoordinates() }.getOrNull() ?: return false
        val at = runCatching { requireLayoutCoordinates().localPositionOf(there, Offset.Zero) }.getOrNull()
            ?: return false
        val wider = (there.size.width - box.width).toFloat()
        val taller = (there.size.height - box.height).toFloat()
        startFill = old.currentFill()
        startRadius = old.currentRadius()
        fade = old.fade
        motion.takeOver(old.motion, at.x, at.y, wider, taller)
        startDistance = motion.distance
        previous = old
        previousX = at.x + wider / 2f
        previousY = at.y + taller / 2f
        reachX = ((there.size.width + box.width) / 2f).coerceAtLeast(1f)
        reachY = ((there.size.height + box.height) / 2f).coerceAtLeast(1f)
        return true
    }

    /** The pill has gone to [next], which goes on lighting this row until it has left it. */
    private fun handOver(next: MenuGlideNode?) {
        stop()
        spec.row.pill = next
    }

    private fun leave() {
        if (!isAttached || spec.row.host.owner !== this) return
        // Focus usually goes straight to another row, which takes the pill along.
        coroutineScope.launch {
            withFrameNanos { }
            if (!focused && spec.row.host.owner === this@MenuGlideNode) {
                fadingOut = true
                run()
            }
        }
    }

    private fun stop() {
        running?.cancel()
        running = null
        shown = false
        order = 0f
        fade = 0f
        fadingOut = false
        motion.rest()
        forgetPrevious()
        if (spec.row.pill === this) spec.row.pill = null
    }

    private fun forgetPrevious() {
        previous?.spec?.row?.let { if (it.pill === this) it.pill = null }
        previous = null
    }

    private fun run() {
        if (running?.isActive == true) return
        running = coroutineScope.launch {
            var last = 0L
            var more = true
            while (more) {
                more = withFrameNanos { now ->
                    val seconds = if (last == 0L) FIRST_STEP_SECONDS
                        else ((now - last) / 1_000_000_000f).coerceIn(0f, LONGEST_STEP_SECONDS)
                    last = now
                    advance(seconds)
                }
            }
            if (fadingOut) {
                if (spec.row.host.owner === this@MenuGlideNode) spec.row.host.owner = null
                running = null
                stop()
            }
        }
    }

    /** False when there is nothing left to animate. */
    private fun advance(seconds: Float): Boolean {
        if (motion.moving && !motion.step(seconds)) forgetPrevious()
        val change = seconds / FADE_SECONDS
        fade = (if (fadingOut) fade - change else fade + change).coerceIn(0f, 1f)
        frame++
        return motion.moving || (if (fadingOut) fade > 0f else fade < 1f)
    }

    /** How much of [row] the pill lights: this row, or the one it is coming from. */
    fun lightOn(row: MenuGlideRow): Float {
        frame
        if (!shown) return 0f
        return when {
            row === spec.row -> fade * covered()
            previous != null && row === previous?.spec?.row ->
                fade * coverage(motion.centerX - previousX, motion.centerY - previousY)
            else -> 0f
        }
    }

    private fun covered(): Float =
        if (motion.moving) coverage(motion.centerX, motion.centerY) else 1f

    private fun coverage(dx: Float, dy: Float): Float {
        val part = (1f - abs(dx) / reachX).coerceIn(0f, 1f) * (1f - abs(dy) / reachY).coerceIn(0f, 1f)
        val x = ((part - 0.3f) / 0.4f).coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    /** 1 where the pill set off, 0 where it is going. */
    private fun remaining(): Float =
        if (!motion.moving || startDistance <= 0f) 0f else (motion.distance / startDistance).coerceIn(0f, 1f)

    private fun currentFill(): Color {
        val left = remaining()
        return if (left == 0f || startFill == Color.Unspecified || startFill == spec.fill) spec.fill
            else lerp(spec.fill, startFill, left)
    }

    private fun currentRadius(): Float = ownRadius + (startRadius - ownRadius) * remaining()

    override fun ContentDrawScope.draw() {
        if (!shown) {
            drawContent()
            return
        }
        frame
        if (ownRadiusSize != size) {
            ownRadiusSize = size
            ownRadius = cornerRadiusOf(spec.shape, size)
        }
        val lit = fade * covered()
        if (!spec.merges && spec.rest.alpha > 0f && lit < 1f) {
            drawRoundRect(spec.rest, cornerRadius = CornerRadius(ownRadius), alpha = 1f - lit)
        }
        val topLeft = Offset(motion.left, motion.top)
        val pill = Size(
            (size.width - motion.left + motion.right).coerceAtLeast(0f),
            (size.height - motion.top + motion.bottom).coerceAtLeast(0f)
        )
        val radius = currentRadius()
        val strength = if (spec.merges) fade * (1f - covered()) else fade
        if (strength > 0f) {
            drawRoundRect(currentFill(), topLeft, pill, CornerRadius(radius), alpha = strength)
        }
        drawContent()
        if (!spec.merges) drawRing(topLeft, pill, radius)
    }

    /** The focus border of the layout in use, carried along by the pill. */
    private fun ContentDrawScope.drawRing(topLeft: Offset, pill: Size, radius: Float) {
        val ring = spec.ring
        if (ring != null && ring.border.width > 0.dp) {
            val out = ring.inset.toPx()
            drawRoundRect(
                brush = ring.border.brush,
                topLeft = Offset(topLeft.x - out, topLeft.y - out),
                size = Size(pill.width + 2f * out, pill.height + 2f * out),
                cornerRadius = CornerRadius((radius + out).coerceAtLeast(0f)),
                alpha = fade,
                style = Stroke(ring.border.width.toPx())
            )
        }
        val width = CinemaFocusBorderWidth.toPx()
        if (currentValueOf(LocalCinemaStyle) && pill.width > width && pill.height > width) {
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(topLeft.x + width / 2f, topLeft.y + width / 2f),
                size = Size(pill.width - width, pill.height - width),
                cornerRadius = CornerRadius((radius - width / 2f).coerceAtLeast(0f)),
                alpha = fade,
                style = Stroke(width)
            )
        }
    }
}
