package com.nuvio.tv.ui.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.IntBuffer
import kotlin.math.roundToInt

/** Wide enough for what is left of a picture under the blur. */
private const val StillGlassWidth = 480

private val StillSaturation = GlassColors.Vibrant.saturation

/**
 * Glass over a picture that is known before it is on the screen. That is blurred once, off the main thread, and every
 * pane is a single draw without any layer of its own, however many of them there are and however much they move.
 * [glassPane] is for what can't be known beforehand.
 */
@Stable
internal class StillGlass {
    /** A point of the window is found in [bitmap] at `(point - bounds) * scale + margin`. */
    class Picture(
        val bitmap: Bitmap,
        val shader: BitmapShader,
        val bounds: Rect,
        val scaleX: Float,
        val scaleY: Float,
        val margin: Float,
        private val pixels: BakedGlassPixels
    ) {
        /** This one with [share] of [other] over it, for a fade between them that is cut short. */
        @RequiresApi(Build.VERSION_CODES.S)
        fun mixedWith(other: Picture, share: Float): Picture {
            val from = pixels.pixels
            val to = other.pixels.pixels
            if (pixels.width != other.pixels.width || from.size != to.size || bounds != other.bounds) return other
            val weight = (share * 256f).roundToInt().coerceIn(0, 256)
            val mixed = IntArray(from.size) { index ->
                val before = from[index]
                val after = to[index]
                fun channel(shift: Int): Int =
                    (((before ushr shift) and 0xFF) * (256 - weight) + ((after ushr shift) and 0xFF) * weight) shr 8
                (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
            }
            return pictureOf(BakedGlassPixels(pixels.width, pixels.height, mixed, pixels.scale, pixels.margin), bounds, scaleX, scaleY)
        }
    }

    /** Null until the first picture has been loaded and blurred. */
    var picture: Picture? by mutableStateOf(null)

    /** What was there before [picture], while that fades in over it. */
    var earlier: Picture? by mutableStateOf(null)
        private set

    /** Where in the window the pictures lie whose bounds start at zero, and how large the page is that they are of. */
    var origin by mutableStateOf(Offset.Zero)
    var pageSize by mutableStateOf(IntSize.Zero)

    private val fade = Animatable(1f)

    /** How far [picture] has come in over [earlier]. */
    val share: Float get() = if (earlier == null) 1f else fade.value

    /** Moves on to [next] along with a page that fades to it by [spec]. */
    @RequiresApi(Build.VERSION_CODES.S)
    suspend fun fadeTo(next: Picture, spec: AnimationSpec<Float>) {
        val from = earlier
        val shown = picture
        // A fade that was cut short goes on from what it had come to.
        val before = if (from == null || shown == null) {
            shown
        } else {
            val reached = share
            withContext(Dispatchers.Default) { from.mixedWith(shown, reached) }
        }
        if (before != null) fade.snapTo(0f)
        earlier = before
        picture = next
        if (before != null) {
            fade.animateTo(1f, spec)
            earlier = null
        }
    }
}

/**
 * Where the background of an [ArtworkPage] leaves its picture for the page's glass: that is blurred once then, and
 * not for each pane in every frame of a fade. Null where nobody asks for it.
 */
internal val LocalPageGlass = staticCompositionLocalOf<StillGlass?> { null }

/**
 * Hands the page's glass, if there is any, what [painter] gives to draw all of the page's background with. It fades
 * to that in [fadeMillis] as a Crossfade of the page does. Without a painter the glass keeps what it has.
 */
@Composable
internal fun PageGlassOf(vararg keys: Any?, fadeMillis: Int, painter: suspend () -> (DrawScope.() -> Unit)?) {
    val glass = LocalPageGlass.current ?: return
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val tuning = GlassTuning.current
    val radiusPx = with(LocalDensity.current) { PageGlassBlur.toPx() } * tuning.blur
    val size = glass.pageSize
    LaunchedEffect(glass, size, radiusPx, tuning.colour, *keys) {
        if (size.width <= 0 || size.height <= 0) return@LaunchedEffect
        val paint = painter() ?: return@LaunchedEffect
        val picture = withContext(Dispatchers.Default) {
            runCatching { paintedPicture(size.width, size.height, radiusPx, StillSaturation * tuning.colour, paint) }.getOrNull()
        } ?: return@LaunchedEffect
        glass.fadeTo(picture, tween(fadeMillis))
    }
}

/** All of a page of [width] by [height] as [paint] draws it, blurred by [radiusPx] for glass. */
@RequiresApi(Build.VERSION_CODES.S)
internal fun paintedPicture(
    width: Int,
    height: Int,
    radiusPx: Float,
    saturation: Float,
    paint: DrawScope.() -> Unit
): StillGlass.Picture {
    val shrink = (StillGlassWidth / maxOf(width, height).toFloat()).coerceAtMost(1f)
    val small = ImageBitmap(
        (width * shrink).roundToInt().coerceAtLeast(1),
        (height * shrink).roundToInt().coerceAtLeast(1)
    )
    CanvasDrawScope().draw(
        Density(1f),
        LayoutDirection.Ltr,
        androidx.compose.ui.graphics.Canvas(small),
        Size(small.width.toFloat(), small.height.toFloat()),
        paint
    )
    val pixels = GlassPixels(small.width, small.height, IntArray(small.width * small.height))
    small.asAndroidBitmap().copyPixelsToBuffer(IntBuffer.wrap(pixels.pixels))
    return bakedPicture(pixels, Rect(0f, 0f, width.toFloat(), height.toFloat()), radiusPx, saturation)
}

/**
 * Glass over the picture at [url], which fills [bounds] of the window, cropped, and enlarged by [zoom]. The
 * last picture stays until the next one is ready. Null where there is no glass; panels keep their plain look there.
 */
@Composable
internal fun rememberStillGlass(
    url: String?,
    bounds: Rect,
    zoom: Float,
    blurRadius: Dp,
    imageLoader: ImageLoader
): StillGlass? {
    val context = LocalContext.current
    if (url == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !isGlassAllowed(context)) return null
    val glass = remember { StillGlass() }
    val tuning = GlassTuning.current
    val radiusPx = with(LocalDensity.current) { blurRadius.toPx() } * tuning.blur
    LaunchedEffect(glass, url, bounds, zoom, radiusPx, tuning.colour, imageLoader) {
        if (bounds.isEmpty) return@LaunchedEffect
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(StillGlassWidth)
            .allowHardware(false)
            .build()
        val image = (imageLoader.execute(request) as? SuccessResult)?.image ?: return@LaunchedEffect
        val picture = withContext(Dispatchers.Default) {
            runCatching { pictureOf(image.toBitmap(), bounds, zoom, radiusPx, StillSaturation * tuning.colour) }.getOrNull()
        }
        if (picture != null) glass.picture = picture
    }
    return glass
}

@RequiresApi(Build.VERSION_CODES.S)
private fun pictureOf(
    source: Bitmap,
    bounds: Rect,
    zoom: Float,
    radiusPx: Float,
    saturation: Float
): StillGlass.Picture {
    val width = StillGlassWidth
    val height = (source.height * width / source.width.toFloat()).roundToInt().coerceAtLeast(1)
    val small = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    Canvas(small).drawBitmap(
        source,
        null,
        android.graphics.Rect(0, 0, width, height),
        Paint(Paint.FILTER_BITMAP_FLAG)
    )
    val pixels = GlassPixels(width, height, IntArray(width * height))
    small.copyPixelsToBuffer(IntBuffer.wrap(pixels.pixels))

    // Cropped to its bounds as the picture itself is, and past them by its zoom.
    val pointsPerPixel = zoom * maxOf(bounds.width / width, bounds.height / height)
    val covered = Size(width * pointsPerPixel, height * pointsPerPixel)
    val topLeft = Offset(bounds.center.x - covered.width / 2f, bounds.center.y - covered.height / 2f)

    return bakedPicture(pixels, Rect(topLeft, covered), radiusPx, saturation)
}

/** [pixels], which fill [bounds], blurred and with [saturation] times their colour. */
@RequiresApi(Build.VERSION_CODES.S)
private fun bakedPicture(pixels: GlassPixels, bounds: Rect, radiusPx: Float, saturation: Float): StillGlass.Picture {
    val scaleX = pixels.width / bounds.width
    val scaleY = pixels.height / bounds.height
    val baked = bakeGlass(richGlassPixels(pixels, saturation), glassBlurSigma(radiusPx) * scaleX)
    return pictureOf(baked, bounds, baked.scale * scaleX, baked.scale * scaleY)
}

@RequiresApi(Build.VERSION_CODES.S)
private fun pictureOf(baked: BakedGlassPixels, bounds: Rect, scaleX: Float, scaleY: Float): StillGlass.Picture {
    val drawn = Bitmap.createBitmap(baked.width, baked.height, Bitmap.Config.ARGB_8888)
    drawn.copyPixelsFromBuffer(IntBuffer.wrap(baked.pixels))
    // Uploaded here and now rather than by the next frame that draws it.
    val bitmap = drawn.copy(Bitmap.Config.HARDWARE, false) ?: drawn
    // The margin is transparent, and so is all that lies beyond it.
    val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        shader.filterMode = BitmapShader.FILTER_MODE_LINEAR
    }
    return StillGlass.Picture(
        bitmap = bitmap,
        shader = shader,
        bounds = bounds,
        scaleX = scaleX,
        scaleY = scaleY,
        margin = baked.margin.toFloat(),
        pixels = baked
    )
}

/** A pane of [glass], looking like one of [glassPane] does. Filled with [fallback] until there is a picture. */
internal fun Modifier.stillGlass(
    glass: StillGlass,
    shape: Shape,
    tint: Color,
    fallback: Color,
    refractionHeight: Dp,
    refractionAmount: Dp
): Modifier = this
    // The clip comes with a layer, so that a new picture doesn't redraw anything but the pane.
    .clip(shape)
    .then(StillGlassElement(glass, StillGlassStyle(shape, tint, fallback, refractionHeight, refractionAmount)))

private data class StillGlassStyle(
    val shape: Shape,
    val tint: Color,
    val fallback: Color,
    val refractionHeight: Dp,
    val refractionAmount: Dp
)

private data class StillGlassElement(
    val glass: StillGlass,
    val style: StillGlassStyle
) : ModifierNodeElement<StillGlassNode>() {
    override fun create() = StillGlassNode(glass, style)

    override fun update(node: StillGlassNode) {
        node.glass = glass
        node.style = style
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "stillGlass"
    }
}

private class StillGlassNode(
    var glass: StillGlass,
    var style: StillGlassStyle
) : LayoutModifierNode, DrawModifierNode, GlobalPositionAwareModifierNode, Modifier.Node() {

    override val shouldAutoInvalidate: Boolean
        get() = false

    private var origin = Offset.Unspecified

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            // In a layer of its own, content that changes leaves the glass alone, and the other way round.
            placeable.placeWithLayer(0, 0)
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        val at = coordinates.positionInRoot()
        if (origin.isSpecified && (at - origin).getDistanceSquared() < 0.25f) return
        origin = at
        invalidateDraw()
    }

    override fun onDetach() {
        origin = Offset.Unspecified
    }

    override fun ContentDrawScope.draw() {
        // Hardware bitmaps can't be drawn into a picture or a bitmap.
        val picture = glass.picture
            ?.takeIf { origin.isSpecified && drawContext.canvas.nativeCanvas.isHardwareAccelerated }
        val place = origin - glass.origin
        val earlier = glass.earlier
        val share = glass.share.coerceIn(0f, 1f)
        val tuning = GlassTuning.current
        when {
            picture == null -> {
                drawRect(style.fallback)
                drawContent()
            }

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                StillOptics.draw(this, picture, share, earlier ?: picture, place, style, tuning)
                drawContent()
            }

            else -> {
                if (earlier != null) drawPlain(earlier, 1f - share, place)
                drawPlain(picture, share, place)
                drawRect(tuning.tinted(style.tint))
                drawContent()
                drawOutline(
                    outline = style.shape.createOutline(size, layoutDirection, this),
                    color = Color.White.copy(alpha = (GlassLight * tuning.light).coerceAtMost(1f)),
                    style = Stroke(width = glassLightWidth(size, density) * 2f),
                    blendMode = BlendMode.Plus
                )
            }
        }
    }

    /** Android 12 has no shaders of its own to bend the picture with. */
    private fun DrawScope.drawPlain(picture: StillGlass.Picture, share: Float, origin: Offset) {
        val shader = BitmapShader(picture.bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shader.setLocalMatrix(
            Matrix().apply {
                setTranslate(-picture.margin, -picture.margin)
                postScale(1f / picture.scaleX, 1f / picture.scaleY)
                postTranslate(picture.bounds.left - origin.x, picture.bounds.top - origin.y)
            }
        )
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        paint.shader = shader
        paint.alpha = (share * 255f).roundToInt()
        drawContext.canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint)
    }
}

/** One program does for all of this glass: a display list keeps what the shader was given at the time. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object StillOptics {

    private val shader = RuntimeShader(StillShader)
    private val paint = Paint().also { it.shader = shader }
    private val corners = FloatArray(4)

    fun draw(
        scope: DrawScope,
        picture: StillGlass.Picture,
        /** How far [picture] has come in over [earlier]. */
        share: Float,
        earlier: StillGlass.Picture,
        origin: Offset,
        style: StillGlassStyle,
        tuning: GlassTuning
    ) = with(scope) {
        glassCorners(style.shape, size, layoutDirection, this, corners)
        shader.setPane(size, corners)
        shader.setOptics(
            size = size,
            density = density,
            bendDepthPx = style.refractionHeight.toPx() * tuning.edge,
            bendPx = style.refractionAmount.toPx() * tuning.bend,
            tint = tuning.tinted(style.tint),
            light = (GlassLight * tuning.light).coerceAtMost(1f)
        )
        shader.setInputShader("picture", picture.shader)
        shader.setFloatUniform("pictureScale", picture.scaleX, picture.scaleY)
        shader.setFloatUniform("pictureShift", picture.shiftX(origin), picture.shiftY(origin))
        shader.setInputShader("earlier", earlier.shader)
        shader.setFloatUniform("earlierScale", earlier.scaleX, earlier.scaleY)
        shader.setFloatUniform("earlierShift", earlier.shiftX(origin), earlier.shiftY(origin))
        shader.setFloatUniform("share", share)
        drawContext.canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint)
    }

    private fun StillGlass.Picture.shiftX(origin: Offset): Float = (origin.x - bounds.left) * scaleX + margin

    private fun StillGlass.Picture.shiftY(origin: Offset): Float = (origin.y - bounds.top) * scaleY + margin
}

/**
 * The glass of a pane over one picture, or on the way from an earlier one to it. Of the two, the earlier one is under
 * a page that fades along with it, and lets a little of that through.
 */
private const val StillShader = """
uniform shader picture;
uniform float2 pictureScale;
uniform float2 pictureShift;
uniform shader earlier;
uniform float2 earlierScale;
uniform float2 earlierShift;
uniform float share;
$GlassGeometry
$GlassOptics
half4 pictureAt(float2 at) {
    half4 now = picture.eval(at * pictureScale + pictureShift);
    if (share >= 1.0) {
        return now;
    }
    half4 before = earlier.eval(at * earlierScale + earlierShift);
    return now * half(share) + before * half((1.0 - share) * (1.0 - share));
}

half4 main(float2 at) {
    float2 fromMiddle = at - 0.5 * size;
    float depth = depthAt(fromMiddle);
    if (depth > max(bend.x, light.y + light.z)) {
        return half4(tint) + pictureAt(at) * half(1.0 - tint.a);
    }
    float2 edge = edgeFrom(fromMiddle);
    float2 bent = bentBy(depth, edge);
    half4 color = pictureAt(at + bent);
    if (rainbow > 0.0 && depth < bend.x) {
        color.r = pictureAt(at + bent * (1.0 - rainbow)).r;
        color.b = pictureAt(at + bent * (1.0 + rainbow)).b;
    }
    return finished(color, depth, edge);
}
"""
