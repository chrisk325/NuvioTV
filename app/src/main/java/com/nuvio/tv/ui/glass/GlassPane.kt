package com.nuvio.tv.ui.glass

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlin.math.ceil
import kotlin.math.roundToInt

/** How a pane of glass looks. Two equal ones draw the same, so composing it again redraws nothing. */
@Immutable
internal data class GlassLook(
    val shape: Shape,
    val blur: GlassBlur,
    val tint: Color = Color.Transparent,
    /** Over how much of the pane its edge is curved, and how far that bends what is behind it. */
    val bendDepth: Dp = 0.dp,
    val bend: Dp = 0.dp,
    /** How bright the light on the edge is. */
    val light: Float = 0f,
    /** How much of a fine grain lies on the glass. */
    val grain: Float = 0f
)

private val FullStrength: () -> Float = { 1f }

/**
 * A pane of glass over [source], with the content clipped to its shape. What is behind it is drawn small, blurred
 * there, and bent, tinted and lit in a single pass over the pane. None of that happens again until the source
 * changes or the pane moves over it. [strength] says how much there is of the glass, and is read while drawing.
 */
internal fun Modifier.glassPane(
    source: GlassSource,
    look: GlassLook,
    strength: () -> Float = FullStrength
): Modifier = if (glassCanBlur) this then GlassPaneElement(source, look, strength) else this

private data class GlassPaneElement(
    val source: GlassSource,
    val look: GlassLook,
    val strength: () -> Float
) : ModifierNodeElement<GlassPaneNode>() {
    override fun create() = GlassPaneNode(source, look, strength)

    override fun update(node: GlassPaneNode) = node.change(source, look, strength)

    override fun InspectorInfo.inspectableProperties() {
        name = "glassPane"
        properties["look"] = look
    }
}

internal class GlassPaneNode(
    private var source: GlassSource,
    private var look: GlassLook,
    private var strength: () -> Float
) : Modifier.Node(), LayoutModifierNode, DrawModifierNode, GlobalPositionAwareModifierNode {

    override val shouldAutoInvalidate: Boolean
        get() = false

    private var coordinates: LayoutCoordinates? = null

    /** Where the pane lay on the first area of the source when it was last drawn. */
    private var drawnAt = Offset.Unspecified

    /** What is behind the pane, small and blurred; and that on the pane, bent. Kept for as long as they are right. */
    private var soft: GraphicsLayer? = null
    private var bent: GraphicsLayer? = null

    /** What each of the two was made from. */
    private var softFrom: Made? = null
    private var bentFrom: Made? = null

    private class Made(
        val look: GlassLook,
        val quality: GlassQuality,
        val rainbow: Float,
        val size: Size,
        val density: Float,
        val direction: LayoutDirection,
        val layers: List<GraphicsLayer>,
        val places: List<Offset>,
        val sizes: List<IntSize>,
        val times: List<Int>
    ) {
        fun still(other: Made): Boolean = sameGlass(other) &&
            layers == other.layers && places == other.places && sizes == other.sizes &&
            times == other.times

        /** With this the effects still hold, whatever is behind the pane. */
        fun sameGlass(other: Made): Boolean = look == other.look &&
            quality == other.quality && rainbow == other.rainbow && size == other.size &&
            density == other.density && direction == other.direction
    }

    private val clipToShape: GraphicsLayerScope.() -> Unit = {
        clip = true
        shape = look.shape
    }

    fun change(nextSource: GlassSource, nextLook: GlassLook, nextStrength: () -> Float) {
        if (nextSource !== source) {
            source.panes -= this
            source = nextSource
            source.panes += this
        }
        val reshaped = nextLook.shape != look.shape
        look = nextLook
        strength = nextStrength
        if (reshaped) invalidatePlacement()
        invalidateDraw()
    }

    override fun onAttach() {
        source.panes += this
    }

    override fun onDetach() {
        source.panes -= this
        coordinates = null
        drawnAt = Offset.Unspecified
        softFrom = null
        bentFrom = null
        val context = requireGraphicsContext()
        soft?.let(context::releaseGraphicsLayer)
        bent?.let(context::releaseGraphicsLayer)
        soft = null
        bent = null
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0, layerBlock = clipToShape)
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        onMoved()
    }

    /** Draws the pane again if it has come to lie over another part of the source. */
    fun onMoved() {
        if (Snapshot.withoutReadObservation { source.hidden }) return
        val at = coordinates?.let { own -> source.areas.firstOrNull()?.placeOf(own) } ?: return
        if (at.isSpecified && drawnAt.isSpecified && (at - drawnAt).getDistanceSquared() < StillEnough) return
        invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        drawGlass()
        drawContent()
    }

    private fun DrawScope.drawGlass() {
        // Read before anything else, for the pane to be drawn again once it can be seen.
        if (source.hidden) {
            drawnAt = Offset.Unspecified
            return
        }
        val own = coordinates ?: return
        val share = strength().coerceIn(0f, 1f)
        // Read here, and not just where the layers are made, for another one to have the pane drawn again.
        val tuning = GlassTuning.current
        val areas = if (tuning.enabled) {
            source.areas.filter { it.layer != null && it.placeOf(own).isSpecified }
        } else {
            emptyList()
        }
        drawnAt = areas.firstOrNull()?.placeOf(own) ?: Offset.Unspecified
        if (areas.isEmpty() || share <= 0f || size.minDimension < 1f) return

        val designed = look
        val look = designed.tuned(tuning)
        val bends = glassCanBend && look.bendDepth > 0.dp && look.bend > 0.dp
        val now = Made(
            look = look,
            quality = tuning.quality,
            rainbow = tuning.rainbow,
            size = size,
            density = density,
            direction = layoutDirection,
            layers = areas.map { checkNotNull(it.layer) },
            places = areas.map { it.placeOf(own) },
            sizes = areas.map { checkNotNull(it.layer).size },
            times = areas.map { it.timesToFollow(own) }
        )
        val shared = source.shared?.takeIf {
            it.blur == designed.blur && areas.size == 1 && (bends || share == 1f)
        }
        val behind: DrawScope.(Float) -> Unit = if (shared != null) {
            with(shared) { copy(now.layers[0], now.times[0]) }
            val draw: DrawScope.(Float) -> Unit = {
                translate(-now.places[0].x, -now.places[0].y) { with(shared) { draw() } }
            }
            draw
        } else {
            val layer = soft ?: requireGraphicsContext().createGraphicsLayer().also { soft = it }
            val bounds = blurBehind(layer, now)
            val draw: DrawScope.(Float) -> Unit = { alpha ->
                layer.alpha = alpha
                translate(bounds.left - now.places[0].x, bounds.top - now.places[0].y) {
                    scale(bounds.width / layer.size.width, bounds.height / layer.size.height, Offset.Zero) {
                        drawLayer(layer)
                    }
                }
            }
            if (bounds.isEmpty) null else draw
        } ?: return

        if (bends) {
            val layer = bent ?: requireGraphicsContext().createGraphicsLayer().also { bent = it }
            // What is bent is blurred, so that fewer pixels show all that there is. Not so the light on the edge, a line
            // of a pixel or two, which is then drawn by itself.
            val part = 1f / bendShrink(look, tuning.quality)
            val before = bentFrom
            if (before == null || !now.still(before)) {
                bentFrom = now
                val inLayer = size * part
                if (before == null || !now.sameGlass(before)) {
                    layer.renderEffect = PaneOptics.effect(
                        shape = look.shape,
                        size = inLayer,
                        direction = layoutDirection,
                        density = Density(density * part, fontScale),
                        bendDepthPx = look.bendDepth.toPx() * part,
                        bendPx = look.bend.toPx() * part,
                        tint = look.tint,
                        light = if (part < 1f) 0f else look.light
                    )
                }
                layer.record(IntSize(ceil(inLayer.width).toInt(), ceil(inLayer.height).toInt())) {
                    scale(part, part, Offset.Zero) { behind(1f) }
                }
            }
            layer.alpha = share
            scale(1f / part, 1f / part, Offset.Zero) { drawLayer(layer) }
            if (part < 1f && look.light > 0f) PaneOptics.drawLight(this, look.shape, look.light * share)
        } else {
            behind(share)
            if (look.tint.alpha > 0f) drawRect(look.tint, alpha = share)
            if (look.light > 0f) {
                drawOutline(
                    outline = look.shape.createOutline(size, layoutDirection, this),
                    color = Color.White.copy(alpha = look.light * share),
                    // The clip takes the outer half away.
                    style = Stroke(width = glassLightWidth(size, density) * 2f),
                    blendMode = BlendMode.Plus
                )
            }
        }
        if (look.grain > 0f) {
            val paint = GlassGrain.paint
            paint.alpha = (look.grain * share * 255f).roundToInt()
            drawContext.canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint)
        }
    }

    /** Has [layer] show what lies behind the pane. Returns where on the first area of the source that is. */
    private fun DrawScope.blurBehind(layer: GraphicsLayer, now: Made): Rect {
        val look = now.look
        val blur = look.blur
        val radius = blur.radius.toPx()
        val sigma = glassBlurSigma(radius)
        val shrink = glassShrink(sigma)
        // The bend shows nothing that is further out than it is itself.
        val margin = (radius - if (glassCanBend) look.bendDepth.toPx() else 0f).coerceAtLeast(0f)
        val bounds = glassCaptureBounds(now.places[0], size, margin, now.sizes[0].toSize())
        if (bounds.width < 1f || bounds.height < 1f) return Rect.Zero
        val before = softFrom
        if (before != null && now.still(before)) return bounds
        softFrom = now
        val capture = GlassCapture.of(bounds.size, shrink)
        if (glassCanBlur && (before == null || !now.sameGlass(before))) layer.renderEffect = glassBlurEffect(sigma / shrink, blur.colors)
        layer.record(capture.pixels) {
            if (blur.base.isSpecified) drawRect(blur.base)
            scale(capture.scaleX, capture.scaleY, Offset.Zero) {
                for (index in now.layers.indices) {
                    val apart = now.places[0] - now.places[index]
                    translate(apart.x - bounds.left, apart.y - bounds.top) { drawLayer(now.layers[index]) }
                }
            }
        }
        return bounds
    }

    /** How many pixels of the screen go into one of the bent picture, each way. */
    private fun Density.bendShrink(look: GlassLook, quality: GlassQuality): Int =
        if (quality == GlassQuality.FINE) 1
        else (glassBlurSigma(look.blur.radius.toPx()) / SigmaPerBentPixel).toInt().coerceIn(1, MostBendShrink)

    private companion object {
        /** How wide a blur has to be for each pixel of the screen that is left out of what it leaves. */
        const val SigmaPerBentPixel = 4.5f
        const val MostBendShrink = 4

        /** A quarter of a pixel, squared. */
        const val StillEnough = 0.0625f
    }
}
