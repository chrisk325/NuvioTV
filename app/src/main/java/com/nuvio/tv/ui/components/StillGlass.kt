package com.nuvio.tv.ui.components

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
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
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
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.nuvio.tv.ui.theme.CinemaDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.IntBuffer
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Wide enough for what is left of a picture under the blur. */
private const val StillGlassWidth = 480

/**
 * Liquid glass over a picture that is blurred once, however much it drifts or how many panes lie over it.
 * [liquidGlass] has to blur for every pane in every frame in which anything behind it moves. Nothing here is
 * drawn again until there is another picture, or a pane changes or moves.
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
    val radiusPx = with(LocalDensity.current) { PageGlassBlur.toPx() }
    val size = glass.pageSize
    LaunchedEffect(glass, size, radiusPx, *keys) {
        if (size.width <= 0 || size.height <= 0) return@LaunchedEffect
        val paint = painter() ?: return@LaunchedEffect
        val picture = withContext(Dispatchers.Default) {
            runCatching { paintedPicture(size.width, size.height, radiusPx, paint) }.getOrNull()
        } ?: return@LaunchedEffect
        glass.fadeTo(picture, tween(fadeMillis))
    }
}

/** All of a page of [width] by [height] as [paint] draws it, blurred by [radiusPx] for glass. */
@RequiresApi(Build.VERSION_CODES.S)
internal fun paintedPicture(width: Int, height: Int, radiusPx: Float, paint: DrawScope.() -> Unit): StillGlass.Picture {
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
    return bakedPicture(pixels, Rect(0f, 0f, width.toFloat(), height.toFloat()), radiusPx)
}

/**
 * Glass over the picture at [url], which fills [bounds] of the window, cropped, and enlarged by [zoom]. The
 * last picture stays until the next one is ready. Null below Android 12 and on weak devices, as
 * [rememberLiquidGlassBackdrop] is; panels keep their plain look there.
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
    if (url == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S || CinemaDevice.isLowEnd(context)) return null
    val glass = remember { StillGlass() }
    val radiusPx = with(LocalDensity.current) { blurRadius.toPx() }
    LaunchedEffect(glass, url, bounds, zoom, radiusPx, imageLoader) {
        if (bounds.isEmpty) return@LaunchedEffect
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(StillGlassWidth)
            .allowHardware(false)
            .build()
        val image = (imageLoader.execute(request) as? SuccessResult)?.image ?: return@LaunchedEffect
        val picture = withContext(Dispatchers.Default) {
            runCatching { pictureOf(image.toBitmap(), bounds, zoom, radiusPx) }.getOrNull()
        }
        if (picture != null) glass.picture = picture
    }
    return glass
}

@RequiresApi(Build.VERSION_CODES.S)
private fun pictureOf(source: Bitmap, bounds: Rect, zoom: Float, radiusPx: Float): StillGlass.Picture {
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

    return bakedPicture(pixels, Rect(topLeft, covered), radiusPx)
}

/** [pixels], which fill [bounds], blurred and with richer colours. */
@RequiresApi(Build.VERSION_CODES.S)
private fun bakedPicture(pixels: GlassPixels, bounds: Rect, radiusPx: Float): StillGlass.Picture {
    val scaleX = pixels.width / bounds.width
    val scaleY = pixels.height / bounds.height
    val baked = bakeGlass(vibrantGlassPixels(pixels), glassBlurSigma(radiusPx) * scaleX)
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

/** A pane of [glass], looking like [liquidGlass]. Filled with [fallback] until there is a picture. */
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
        when {
            picture == null -> {
                drawRect(style.fallback)
                drawContent()
            }

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                GlassLens.draw(this, picture, share, earlier ?: picture, place, style)
                drawContent()
            }

            else -> {
                if (earlier != null) drawPlain(earlier, 1f - share, place)
                drawPlain(picture, share, place)
                drawRect(style.tint)
                drawContent()
                drawOutline(
                    outline = style.shape.createOutline(size, layoutDirection, this),
                    color = Color.White.copy(alpha = HighlightAlpha),
                    style = Stroke(width = highlightWidth() * 2f),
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

// What Kyant's default highlight comes down to.
private const val HighlightAlpha = 0.5f
private val HighlightWidth = 0.5.dp
private val HighlightBlur = 0.25.dp

private fun DrawScope.highlightWidth(): Float =
    ceil(HighlightWidth.toPx().coerceAtMost(size.minDimension / 2f))

/**
 * Bends the picture at the rim of a pane, tints it and lights its edge, all in one draw. One shader does for
 * all the glass: a display list keeps what it was given at the time.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object GlassLens {

    private val shader = RuntimeShader(GlassLensShader)
    private val paint = Paint().also { it.shader = shader }
    private val radii = FloatArray(4)

    fun draw(
        scope: DrawScope,
        picture: StillGlass.Picture,
        /** How far [picture] has come in over [earlier]. */
        share: Float,
        earlier: StillGlass.Picture,
        origin: Offset,
        style: StillGlassStyle
    ) = with(scope) {
        measureCorners(style.shape)
        shader.setInputShader("picture", picture.shader)
        shader.setFloatUniform("pictureScale", picture.scaleX, picture.scaleY)
        shader.setFloatUniform("pictureShift", picture.shiftX(origin), picture.shiftY(origin))
        shader.setFloatUniform("pictureShare", share)
        shader.setInputShader("earlier", earlier.shader)
        shader.setFloatUniform("earlierScale", earlier.scaleX, earlier.scaleY)
        shader.setFloatUniform("earlierShift", earlier.shiftX(origin), earlier.shiftY(origin))
        shader.setFloatUniform("size", size.width, size.height)
        shader.setFloatUniform("cornerRadii", radii)
        shader.setFloatUniform("refractionHeight", style.refractionHeight.toPx().coerceAtMost(size.minDimension / 2f))
        shader.setFloatUniform("refractionAmount", style.refractionAmount.toPx())
        shader.setColorUniform("tint", style.tint.toArgb())
        shader.setFloatUniform("highlight", HighlightAlpha)
        shader.setFloatUniform("highlightWidth", highlightWidth())
        shader.setFloatUniform("highlightSoftness", 1.6f * glassBlurSigma(HighlightBlur.toPx()))
        drawContext.canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint)
    }

    private fun StillGlass.Picture.shiftX(origin: Offset): Float = (origin.x - bounds.left) * scaleX + margin

    private fun StillGlass.Picture.shiftY(origin: Offset): Float = (origin.y - bounds.top) * scaleY + margin

    private fun DrawScope.measureCorners(shape: Shape) {
        val largest = size.minDimension / 2f
        when (val outline = shape.createOutline(size, layoutDirection, this)) {
            is Outline.Rectangle -> radii.fill(0f)
            is Outline.Rounded -> {
                radii[0] = outline.roundRect.topLeftCornerRadius.x.coerceAtMost(largest)
                radii[1] = outline.roundRect.topRightCornerRadius.x.coerceAtMost(largest)
                radii[2] = outline.roundRect.bottomRightCornerRadius.x.coerceAtMost(largest)
                radii[3] = outline.roundRect.bottomLeftCornerRadius.x.coerceAtMost(largest)
            }
            is Outline.Generic -> radii.fill(largest)
        }
    }
}

/**
 * Refraction and highlight as in Kyant's backdrop (Apache License 2.0, Copyright 2025 Kyant), brought together
 * with the tint. The highlight is light added to the glass, which for a premultiplied colour is a plain sum.
 */
private const val GlassLensShader = """
uniform shader picture;

uniform float2 pictureScale;
uniform float2 pictureShift;
uniform float pictureShare;
uniform shader earlier;
uniform float2 earlierScale;
uniform float2 earlierShift;
uniform float2 size;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
layout(color) uniform half4 tint;
uniform float highlight;
uniform float highlightWidth;
uniform float highlightSoftness;

float cornerRadiusAt(float2 centred) {
    if (centred.x >= 0.0) {
        return centred.y <= 0.0 ? cornerRadii.y : cornerRadii.z;
    }
    return centred.y <= 0.0 ? cornerRadii.x : cornerRadii.w;
}

float distanceToEdge(float2 centred, float2 halfSize, float radius) {
    float2 corner = abs(centred) - (halfSize - float2(radius));
    float outside = length(max(corner, float2(0.0))) - radius;
    float inside = min(max(corner.x, corner.y), 0.0);
    return outside + inside;
}

float2 directionToEdge(float2 centred, float2 halfSize, float radius) {
    float2 corner = abs(centred) - (halfSize - float2(radius));
    float2 side = float2(centred.x >= 0.0 ? 1.0 : -1.0, centred.y >= 0.0 ? 1.0 : -1.0);
    if (corner.x > 0.0 || corner.y > 0.0) {
        return side * normalize(max(corner, float2(0.0)));
    }
    return corner.x >= corner.y ? float2(side.x, 0.0) : float2(0.0, side.y);
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centred = coord - halfSize;
    float radius = cornerRadiusAt(centred);
    float depth = max(-distanceToEdge(centred, halfSize, radius), 0.0);
    float2 direction = directionToEdge(centred, halfSize, min(radius * 1.5, min(halfSize.x, halfSize.y)));

    float2 seen = coord;
    if (depth < refractionHeight) {
        float rim = 1.0 - depth / refractionHeight;
        seen -= (1.0 - sqrt(max(1.0 - rim * rim, 0.0))) * refractionAmount * direction;
    }
    half4 color = picture.eval(seen * pictureScale + pictureShift);
    if (pictureShare < 1.0) {
        half4 before = earlier.eval(seen * earlierScale + earlierShift);
        // As a Crossfade leaves it: the one under it is fading too, and lets a little of the page through.
        color = color * half(pictureShare) + before * half((1.0 - pictureShare) * (1.0 - pictureShare));
    }
    color = half4(tint.rgb * tint.a, tint.a) + color * (1.0 - tint.a);

    float edge = 1.0 - smoothstep(highlightWidth - highlightSoftness, highlightWidth + highlightSoftness, depth);
    float light = highlight * edge * abs(dot(direction, float2(0.70710678, 0.70710678)));
    return min(color + half4(half(light)), half4(1.0));
}
"""
