package com.nuvio.tv.ui.components

import android.os.Build
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyInputModifierNode
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Glow
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.contentColorFor
import androidx.tv.material3.surfaceColorAtElevation
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.runtime.remember

/**
 * Drop-in replacement for tv-material `Card` as the home rows configure it: one [shape] and
 * [containerColor] for every state, [focusedBorder] while focused or pressed, [focusedGlow]
 * while focused, and optional [focusedScale].
 *
 * Focus, D-pad select, z-index, scale and semantics live in one [Modifier.Node] and the focus
 * glow and border in a second one right after it, so focus/unfocus/press transitions trigger
 * zero recompositions and zero modifier-chain `applyChanges`.
 */
@Composable
fun LightweightCard(
    onClick: () -> Unit,
    shape: Shape,
    containerColor: Color,
    modifier: Modifier = Modifier,
    focusedBorder: Border = Border.None,
    focusedGlow: Glow = Glow.None,
    focusedScale: Float = 1f,
    suppressFocusChrome: State<Boolean>? = null,
    cinemaLift: Boolean = LocalCinemaStyle.current,
    content: @Composable ColumnScope.() -> Unit
) {
    val cardModifier = buildLightweightCardModifier(
        onClick = onClick,
        shape = shape,
        containerColor = containerColor,
        modifier = modifier,
        focusedBorder = focusedBorder,
        focusedGlow = focusedGlow,
        focusedScale = focusedScale,
        suppressFocusChrome = suppressFocusChrome,
        cinemaLift = cinemaLift
    )
    CompositionLocalProvider(LocalContentColor provides contentColorFor(containerColor)) {
        Column(modifier = cardModifier, content = content)
    }
}

@Composable
fun LightweightBoxCard(
    onClick: () -> Unit,
    shape: Shape,
    containerColor: Color,
    modifier: Modifier = Modifier,
    focusedBorder: Border = Border.None,
    focusedGlow: Glow = Glow.None,
    focusedScale: Float = 1f,
    suppressFocusChrome: State<Boolean>? = null,
    contentModifier: Modifier = Modifier,
    cinemaLift: Boolean = LocalCinemaStyle.current,
    cinemaScale: Float = CinemaTokens.FOCUS_SCALE,
    cinemaCustomShadow: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val cardModifier = buildLightweightCardModifier(
        onClick = onClick,
        shape = shape,
        containerColor = containerColor,
        modifier = modifier,
        focusedBorder = focusedBorder,
        focusedGlow = focusedGlow,
        focusedScale = focusedScale,
        suppressFocusChrome = suppressFocusChrome,
        contentModifier = contentModifier,
        cinemaLift = cinemaLift,
        cinemaScale = cinemaScale,
        cinemaCustomShadow = cinemaCustomShadow
    )
    CompositionLocalProvider(LocalContentColor provides contentColorFor(containerColor)) {
        Box(modifier = cardModifier, content = content)
    }
}

@Composable
private fun buildLightweightCardModifier(
    onClick: () -> Unit,
    shape: Shape,
    containerColor: Color,
    modifier: Modifier,
    focusedBorder: Border,
    focusedGlow: Glow,
    focusedScale: Float,
    suppressFocusChrome: State<Boolean>?,
    contentModifier: Modifier = Modifier,
    cinemaLift: Boolean = false,
    cinemaScale: Float = CinemaTokens.FOCUS_SCALE,
    cinemaCustomShadow: Boolean = false
): Modifier {
    if (cinemaLift) {
        val cinemaBridge = remember { LightweightCardFocusBridge() }
        return modifier
            .then(LightweightCardFocusElement(bridge = cinemaBridge, onClick = onClick))
            .focusable(interactionSource = null)
            .then(
                CinemaCardVisualElement(
                    bridge = cinemaBridge,
                    shape = shape,
                    focusedScale = cinemaScale,
                    shadow = when {
                        cinemaCustomShadow || !LocalCardShadows.current -> CinemaShadowKind.NONE
                        containerColor.alpha == 1f && shape != CircleShape -> {
                            if (com.nuvio.tv.ui.theme.CinemaDevice.isLowEnd(androidx.compose.ui.platform.LocalContext.current))
                                CinemaShadowKind.FOCUS_ONLY else CinemaShadowKind.CARD
                        }
                        else -> CinemaShadowKind.SYSTEM
                    }
                )
            )
            .background(containerColor, shape)
            .graphicsLayer {
                this.shape = shape
                clip = true
            }
            // Inside the card's lift scale and shape clip: the border is drawn on the card itself.
            .then(CinemaCardBorderElement(bridge = cinemaBridge, shape = shape))
            .then(contentModifier)
    }
    val hasEligibleGlow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
        focusedGlow != Glow.None &&
        focusedGlow.elevation > 0.dp
    val glowColor: Color
    val glowBlurRadiusPx: Float
    if (hasEligibleGlow) {
        glowColor = if (focusedGlow.elevationColor == MaterialTheme.colorScheme.surface) {
            MaterialTheme.colorScheme.surfaceColorAtElevation(focusedGlow.elevation)
        } else {
            focusedGlow.elevationColor
        }
        glowBlurRadiusPx = with(LocalDensity.current) { focusedGlow.elevation.toPx() }
    } else {
        glowColor = Color.Transparent
        glowBlurRadiusPx = 0f
    }

    return modifier
        .then(
            LightweightCardElement(
                onClick = onClick,
                hasEligibleGlow = hasEligibleGlow,
                focusedScale = focusedScale
            )
        )
        // Must come straight after LightweightCardElement: see LightweightCardChromeNode.
        .then(
            LightweightCardChromeElement(
                shape = shape,
                focusedBorder = focusedBorder,
                hasEligibleGlow = hasEligibleGlow,
                glowBlurRadiusPx = glowBlurRadiusPx,
                glowColor = glowColor,
                suppressFocusChrome = suppressFocusChrome
            )
        )
        // Inside the focus scale layer, so the Cinema focus outline follows the card as drawn.
        .cinemaFocusShape(shape)
        .focusable(interactionSource = null)
        .background(containerColor, shape)
        .graphicsLayer {
            this.shape = shape
            clip = true
        }
        .then(contentModifier)
}

private const val FOCUSED_Z_INDEX = 0.5f
private val Z_INDEX_SPRING = spring(visibilityThreshold = 0.01f)
private const val FOCUS_SCALE_DURATION_MS = 300
private const val UNFOCUS_SCALE_DURATION_MS = 150
private val SCALE_EASING = CubicBezierEasing(0f, 0f, 0.2f, 1f)
private const val NON_FOCUSED_Z_INDEX = 0f

private val SELECT_KEY_CODES = intArrayOf(
    AndroidKeyEvent.KEYCODE_DPAD_CENTER,
    AndroidKeyEvent.KEYCODE_ENTER,
    AndroidKeyEvent.KEYCODE_NUMPAD_ENTER
)

// The shape a Border gets when none is passed; it means "use the card's shape".
private val DefaultBorderShape = Border(Border.None.border).shape

internal class OutlineCache {
    private var outline: Outline? = null
    private var shape: Shape? = null
    private var size = Size.Unspecified
    private var layoutDirection: LayoutDirection? = null
    private var density: Density? = null

    fun get(shape: Shape, size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val cached = outline
        if (cached != null && shape == this.shape && size == this.size &&
            layoutDirection == this.layoutDirection && density == this.density
        ) {
            return cached
        }
        this.shape = shape
        this.size = size
        this.layoutDirection = layoutDirection
        this.density = density
        return shape.createOutline(size, layoutDirection, density).also { outline = it }
    }
}

private data class LightweightCardElement(
    val onClick: () -> Unit,
    val hasEligibleGlow: Boolean,
    val focusedScale: Float
) : ModifierNodeElement<LightweightCardNode>() {
    override fun create() = LightweightCardNode(
        onClick = onClick,
        hasEligibleGlow = hasEligibleGlow,
        focusedScale = focusedScale
    )

    override fun update(node: LightweightCardNode) {
        node.update(
            onClick = onClick,
            hasEligibleGlow = hasEligibleGlow,
            focusedScale = focusedScale
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "lightweightCard"
    }
}

/** Focus, D-pad select (press and click), z-index, focus scale and semantics of the card. */
private class LightweightCardNode(
    private var onClick: () -> Unit,
    private var hasEligibleGlow: Boolean,
    private var focusedScale: Float
) : FocusEventModifierNode,
    KeyInputModifierNode,
    LayoutModifierNode,
    SemanticsModifierNode,
    Modifier.Node() {

    private var focused: Boolean = false
    private var pressed: Boolean = false
    private var directZIndex: Float = NON_FOCUSED_Z_INDEX
    private var zIndexAnimatable: Animatable<Float, AnimationVector1D>? = null
    private var zIndexJob: Job? = null
    private var scaleAnimatable: Animatable<Float, AnimationVector1D>? = null
    private var scaleJob: Job? = null

    override val shouldAutoInvalidate: Boolean = false
    override val shouldMergeDescendantSemantics: Boolean = true

    fun update(
        onClick: () -> Unit,
        hasEligibleGlow: Boolean,
        focusedScale: Float
    ) {
        val prevScale = this.focusedScale
        this.onClick = onClick
        this.hasEligibleGlow = hasEligibleGlow
        this.focusedScale = focusedScale

        if (prevScale != focusedScale && focused && !pressed && isAttached && (focusedScale != 1f || scaleAnimatable != null)) {
            animateScaleTo(focusedScale, if (focusedScale != 1f) FOCUS_SCALE_DURATION_MS else UNFOCUS_SCALE_DURATION_MS)
        }
    }

    private fun animateScaleTo(target: Float, durationMs: Int) {
        val anim = scaleAnimatable ?: Animatable(1f).also {
            scaleAnimatable = it
            if (isAttached) invalidatePlacement()
        }
        if (anim.targetValue == target && scaleJob?.isActive == true) return
        scaleJob?.cancel()
        scaleJob = coroutineScope.launch {
            anim.animateTo(
                targetValue = target,
                animationSpec = tween(durationMillis = durationMs, easing = SCALE_EASING)
            )
        }
    }

    // A card detached mid-animation (scrolled away, row removed) must come back at rest,
    // not frozen part-way through its pop. If it is still focused when re-attached,
    // onFocusEvent animates it back up.
    private fun clearTransientState() {
        zIndexJob?.cancel()
        zIndexJob = null
        scaleJob?.cancel()
        scaleJob = null
        focused = false
        pressed = false
        directZIndex = NON_FOCUSED_Z_INDEX
        zIndexAnimatable = null
        scaleAnimatable = null
    }

    // Auto-invalidation is off, so a card attached again (a lazy-list item reused from the
    // reuse pool) has to re-place itself, or it keeps the scale and z-index it last had.
    override fun onAttach() {
        invalidatePlacement()
    }

    override fun onDetach() {
        clearTransientState()
    }

    override fun onReset() {
        clearTransientState()
        if (isAttached) invalidatePlacement()
    }

    override fun onFocusEvent(focusState: FocusState) {
        val nowFocused = focusState.isFocused
        if (focused == nowFocused) return
        focused = nowFocused
        if (!nowFocused && pressed) {
            pressed = false
        }

        val zTarget = if (nowFocused) FOCUSED_Z_INDEX else NON_FOCUSED_Z_INDEX
        val needsZSpring = focusedScale != 1f || hasEligibleGlow || zIndexAnimatable != null
        if (needsZSpring) {
            if (isAttached) {
                val anim = zIndexAnimatable ?: Animatable(directZIndex).also {
                    zIndexAnimatable = it
                    invalidatePlacement()
                }
                zIndexJob?.cancel()
                zIndexJob = coroutineScope.launch {
                    anim.animateTo(zTarget, Z_INDEX_SPRING)
                }
            } else {
                zIndexJob?.cancel()
                zIndexJob = null
                zIndexAnimatable = null
                directZIndex = zTarget
            }
        } else {
            directZIndex = zTarget
            if (isAttached) invalidatePlacement()
        }

        if (isAttached && (focusedScale != 1f || scaleAnimatable != null)) {
            val scaleTarget = if (nowFocused && !pressed) focusedScale else 1f
            val durationMs = if (nowFocused && !pressed) FOCUS_SCALE_DURATION_MS else UNFOCUS_SCALE_DURATION_MS
            animateScaleTo(scaleTarget, durationMs)
        }
    }

    override fun onPreKeyEvent(event: KeyEvent): Boolean = false

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val native = event.nativeKeyEvent
        if (native.keyCode !in SELECT_KEY_CODES) return false
        when (native.action) {
            AndroidKeyEvent.ACTION_DOWN -> if (native.repeatCount == 0 && !pressed) {
                pressed = true
                if (isAttached && (focusedScale != 1f || scaleAnimatable != null)) {
                    animateScaleTo(1f, UNFOCUS_SCALE_DURATION_MS)
                }
            }
            AndroidKeyEvent.ACTION_UP -> {
                if (pressed) {
                    pressed = false
                    if (isAttached && (focusedScale != 1f || scaleAnimatable != null)) {
                        val scaleTarget = if (focused) focusedScale else 1f
                        val durationMs = if (focused) FOCUS_SCALE_DURATION_MS else UNFOCUS_SCALE_DURATION_MS
                        animateScaleTo(scaleTarget, durationMs)
                    }
                }
                onClick()
            }
        }
        return true
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            val z = zIndexAnimatable?.value ?: directZIndex
            val scaleAnim = scaleAnimatable
            if (scaleAnim != null) {
                placeable.placeWithLayer(0, 0, zIndex = z) {
                    val s = scaleAnim.value
                    scaleX = s
                    scaleY = s
                }
            } else {
                placeable.place(0, 0, zIndex = z)
            }
        }
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        onClick {
            onClick()
            true
        }
        onLongClick { false }
    }
}

private data class LightweightCardChromeElement(
    val shape: Shape,
    val focusedBorder: Border,
    val hasEligibleGlow: Boolean,
    val glowBlurRadiusPx: Float,
    val glowColor: Color,
    val suppressFocusChrome: State<Boolean>?
) : ModifierNodeElement<LightweightCardChromeNode>() {
    override fun create() = LightweightCardChromeNode(
        shape = shape,
        focusedBorder = focusedBorder,
        hasEligibleGlow = hasEligibleGlow,
        glowBlurRadiusPx = glowBlurRadiusPx,
        glowColor = glowColor,
        suppressFocusChrome = suppressFocusChrome
    )

    override fun update(node: LightweightCardChromeNode) {
        node.update(
            shape = shape,
            focusedBorder = focusedBorder,
            hasEligibleGlow = hasEligibleGlow,
            glowBlurRadiusPx = glowBlurRadiusPx,
            glowColor = glowColor,
            suppressFocusChrome = suppressFocusChrome
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "lightweightCardChrome"
    }
}

/**
 * The card's focus glow (behind it) and focus border (over it), shown while it is focused or
 * pressed.
 *
 * This is a node of its own, not part of [LightweightCardNode], because of where Compose draws.
 * A layout node's own draw work runs in the coordinator below it, i.e. inside the layer that
 * [LightweightCardNode.measure] places with the focus scale, so glow, border and content scale
 * together. But a layout node's invalidateDraw() invalidates the layer *above* it, never that
 * scale layer, so once a card had popped once its border stayed frozen at whatever the scale
 * layer last recorded: kept on cards that had lost focus, missing on the focused one. This node
 * is not a layout node, so it lives in that same coordinator and its invalidateDraw() reaches
 * the scale layer. It must sit directly after [LightweightCardElement] to share it.
 *
 * It follows focus and the D-pad select press itself (key events reach it before
 * [LightweightCardNode], which consumes them), and keeps auto-invalidation on so a reused card
 * (a lazy-list slot recycled for another title) is redrawn.
 */
private class LightweightCardChromeNode(
    private var shape: Shape,
    private var focusedBorder: Border,
    private var hasEligibleGlow: Boolean,
    private var glowBlurRadiusPx: Float,
    private var glowColor: Color,
    private var suppressFocusChrome: State<Boolean>?
) : FocusEventModifierNode,
    KeyInputModifierNode,
    DrawModifierNode,
    Modifier.Node() {

    private var focused: Boolean = false
    private var pressed: Boolean = false

    private var glowPaint: Paint? = null
    private val glowOutlineCache = OutlineCache()
    private val borderOutlineCache = OutlineCache()
    private var borderStroke: Stroke? = null

    init {
        if (hasEligibleGlow) {
            applyGlowShadowLayer()
        }
    }

    fun update(
        shape: Shape,
        focusedBorder: Border,
        hasEligibleGlow: Boolean,
        glowBlurRadiusPx: Float,
        glowColor: Color,
        suppressFocusChrome: State<Boolean>?
    ) {
        val prevHasGlow = this.hasEligibleGlow
        val prevGlowBlur = this.glowBlurRadiusPx
        val prevGlowColor = this.glowColor

        this.shape = shape
        this.focusedBorder = focusedBorder
        this.hasEligibleGlow = hasEligibleGlow
        this.glowBlurRadiusPx = glowBlurRadiusPx
        this.glowColor = glowColor
        this.suppressFocusChrome = suppressFocusChrome

        if (hasEligibleGlow && (!prevHasGlow || prevGlowBlur != glowBlurRadiusPx || prevGlowColor != glowColor)) {
            applyGlowShadowLayer()
        }
        // Redrawn by auto-invalidation after update.
    }

    private fun applyGlowShadowLayer() {
        val paint = glowPaint ?: Paint().also { glowPaint = it }
        val frameworkPaint = paint.asFrameworkPaint()
        frameworkPaint.color = glowColor.copy(alpha = 0f).toArgb()
        frameworkPaint.setShadowLayer(glowBlurRadiusPx, 0f, 0f, glowColor.toArgb())
    }

    // A reused or re-attached card must not show the chrome of the focus it had before.
    override fun onAttach() {
        invalidateDraw()
    }

    override fun onDetach() {
        focused = false
        pressed = false
    }

    override fun onReset() {
        focused = false
        pressed = false
        if (isAttached) invalidateDraw()
    }

    override fun onFocusEvent(focusState: FocusState) {
        val nowFocused = focusState.isFocused
        if (focused == nowFocused) return
        focused = nowFocused
        if (!nowFocused) pressed = false
        if (isAttached) invalidateDraw()
    }

    override fun onPreKeyEvent(event: KeyEvent): Boolean = false

    // Only watches the select press; LightweightCardNode handles (and consumes) it.
    override fun onKeyEvent(event: KeyEvent): Boolean {
        val native = event.nativeKeyEvent
        if (native.keyCode !in SELECT_KEY_CODES) return false
        when (native.action) {
            AndroidKeyEvent.ACTION_DOWN -> if (native.repeatCount == 0 && !pressed) {
                pressed = true
                if (isAttached) invalidateDraw()
            }
            AndroidKeyEvent.ACTION_UP -> if (pressed) {
                pressed = false
                if (isAttached) invalidateDraw()
            }
        }
        return false
    }

    override fun ContentDrawScope.draw() {
        val hasFocusOrPress = focused || pressed
        val suppressed = hasFocusOrPress && suppressFocusChrome?.value == true
        val showGlow = focused && !pressed && !suppressed && hasEligibleGlow
        val showBorder = hasFocusOrPress && !suppressed && focusedBorder != Border.None

        if (showGlow) {
            val paint = glowPaint
            if (paint != null) {
                drawGlowOutline(paint)
            }
        }

        drawContent()

        if (showBorder) {
            drawBorderOutline()
        }
    }

    private fun DrawScope.drawGlowOutline(paint: Paint) {
        drawIntoCanvas { canvas ->
            when (val outline = glowOutlineCache.get(shape, size, layoutDirection, this)) {
                is Outline.Rectangle -> canvas.drawRect(outline.rect, paint)
                is Outline.Rounded -> canvas.drawRoundRect(
                    left = 0f,
                    top = 0f,
                    right = size.width,
                    bottom = size.height,
                    radiusX = outline.roundRect.topLeftCornerRadius.x,
                    radiusY = outline.roundRect.topLeftCornerRadius.y,
                    paint = paint
                )
                is Outline.Generic -> canvas.drawPath(outline.path, paint)
            }
        }
    }

    private fun DrawScope.drawBorderOutline() {
        val border = focusedBorder
        val borderShape = if (border.shape == DefaultBorderShape) shape else border.shape
        val strokeWidthPx = border.border.width.toPx()
        val outlineStroke = borderStroke?.takeIf { it.width == strokeWidthPx }
            ?: Stroke(width = strokeWidthPx, cap = StrokeCap.Round).also { borderStroke = it }
        inset(inset = -border.inset.toPx()) {
            drawOutline(
                outline = borderOutlineCache.get(borderShape, size, layoutDirection, this),
                brush = border.border.brush,
                alpha = 1f,
                style = outlineStroke
            )
        }
    }
}

/** What a card does when its focus or pressed state changes. */
internal interface CardFocusVisual {
    fun onFocusChanged(nowFocused: Boolean)
    fun onPressChanged(nowPressed: Boolean)
}

internal class LightweightCardFocusBridge {
    var focused: Boolean = false
        private set
    var pressed: Boolean = false
        private set
    var visualNode: CardFocusVisual? = null
    /** Draws the Cinema focus border inside the card's clip; redrawn when focus changes. */
    var borderNode: CinemaCardBorderNode? = null

    fun updateFocused(nowFocused: Boolean) {
        if (focused == nowFocused) return
        focused = nowFocused
        if (!nowFocused && pressed) {
            pressed = false
        }
        visualNode?.onFocusChanged(nowFocused)
        borderNode?.onFocusChanged()
    }

    fun updatePressed(nowPressed: Boolean) {
        if (pressed == nowPressed) return
        pressed = nowPressed
        visualNode?.onPressChanged(nowPressed)
    }

    fun clearInteractionState() {
        focused = false
        pressed = false
        borderNode?.onFocusChanged()
    }
}

private data class LightweightCardFocusElement(
    val bridge: LightweightCardFocusBridge,
    val onClick: () -> Unit
) : ModifierNodeElement<LightweightCardFocusNode>() {
    override fun create() = LightweightCardFocusNode(
        bridge = bridge,
        onClick = onClick
    )

    override fun update(node: LightweightCardFocusNode) {
        node.update(
            bridge = bridge,
            onClick = onClick
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "lightweightCardFocus"
    }
}

private class LightweightCardFocusNode(
    private var bridge: LightweightCardFocusBridge,
    private var onClick: () -> Unit
) : FocusEventModifierNode,
    KeyInputModifierNode,
    SemanticsModifierNode,
    Modifier.Node() {

    override val shouldAutoInvalidate: Boolean = false
    override val shouldMergeDescendantSemantics: Boolean = true

    fun update(
        bridge: LightweightCardFocusBridge,
        onClick: () -> Unit
    ) {
        if (this.bridge !== bridge) {
            this.bridge.clearInteractionState()
            this.bridge = bridge
        }
        this.onClick = onClick
    }

    override fun onDetach() {
        bridge.clearInteractionState()
    }

    override fun onReset() {
        bridge.clearInteractionState()
    }

    override fun onFocusEvent(focusState: FocusState) {
        bridge.updateFocused(focusState.isFocused)
    }

    override fun onPreKeyEvent(event: KeyEvent): Boolean = false

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val native = event.nativeKeyEvent
        if (native.keyCode !in SELECT_KEY_CODES) return false
        when (native.action) {
            AndroidKeyEvent.ACTION_DOWN -> if (native.repeatCount == 0) {
                bridge.updatePressed(true)
            }
            AndroidKeyEvent.ACTION_UP -> {
                bridge.updatePressed(false)
                onClick()
            }
        }
        return true
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        onClick {
            onClick()
            true
        }
        onLongClick { false }
    }
}

