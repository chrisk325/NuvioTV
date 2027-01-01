package com.nuvio.tv.ui.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RenderEffect as PlatformEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.util.Random
import kotlin.math.ceil
import kotlin.math.roundToInt

/*
 * What Nuvio's glass is made of: how strong a blur is, how far a picture can be shrunk before it, and the shader
 * that bends, tints and lights a pane in one go.
 */

/** Blurring what is on the screen needs the render effects of Android 12. */
@get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
internal val glassCanBlur: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** Bending it needs the shaders of Android 13. */
@get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
internal val glassCanBend: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

/** The standard deviation of the blur that the platform makes for a radius given in pixels. */
internal fun glassBlurSigma(radiusPx: Float): Float = if (radiusPx > 0f) 0.57735f * radiusPx + 0.5f else 0f

private fun glassBlurRadius(sigma: Float): Float = ((sigma - 0.5f) / 0.57735f).coerceAtLeast(0f)

/**
 * How many pixels of the screen go into one of the picture that is blurred, in each direction. The blur hides the
 * difference, and there is that much squared less to draw and to blur.
 */
internal fun glassShrink(sigma: Float, quality: GlassQuality = GlassTuning.current.quality): Int =
    (sigma / quality.sigmaPerPixel).roundToInt().coerceIn(1, quality.mostShrink)

/** What glass does to the colours behind it. */
@Immutable
internal data class GlassColors(val saturation: Float = 1f) {
    /** For red, green and blue, with the share each of them has in the brightness of a colour. */
    fun matrix(): FloatArray {
        val grey = 1f - saturation
        val red = 0.213f * grey
        val green = 0.715f * grey
        val blue = 0.072f * grey
        return floatArrayOf(
            red + saturation, green, blue, 0f, 0f,
            red, green + saturation, blue, 0f, 0f,
            red, green, blue + saturation, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
    }

    companion object {
        val Plain = GlassColors()
        val Vibrant = GlassColors(saturation = 1.5f)
    }
}

/** [colors] and then a blur of [sigma], for a picture that fills its layer. */
@RequiresApi(Build.VERSION_CODES.S)
internal fun glassBlurEffect(sigma: Float, colors: GlassColors): RenderEffect? {
    val coloured = if (colors == GlassColors.Plain) {
        null
    } else {
        PlatformEffect.createColorFilterEffect(ColorMatrixColorFilter(colors.matrix()))
    }
    val radius = glassBlurRadius(sigma)
    val blurred = when {
        radius <= 0f -> coloured
        coloured == null -> PlatformEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
        else -> PlatformEffect.createBlurEffect(radius, radius, coloured, Shader.TileMode.CLAMP)
    }
    return blurred?.asComposeRenderEffect()
}

/** The corners of a pane, clockwise from the top left. Any shape but a rounded rectangle counts as fully round. */
internal fun glassCorners(shape: Shape, size: Size, direction: LayoutDirection, density: Density, into: FloatArray) {
    val largest = size.minDimension / 2f
    when (val outline = shape.createOutline(size, direction, density)) {
        is Outline.Rectangle -> into.fill(0f)
        is Outline.Rounded -> {
            into[0] = outline.roundRect.topLeftCornerRadius.x.coerceAtMost(largest)
            into[1] = outline.roundRect.topRightCornerRadius.x.coerceAtMost(largest)
            into[2] = outline.roundRect.bottomRightCornerRadius.x.coerceAtMost(largest)
            into[3] = outline.roundRect.bottomLeftCornerRadius.x.coerceAtMost(largest)
        }
        is Outline.Generic -> into.fill(largest)
    }
}

/** How bright the edge of a pane is where the light falls on it, and how wide, in dp. */
internal const val GlassLight = 0.5f
private const val LightWidthDp = 0.5f
private const val LightBlurDp = 0.25f

internal fun glassLightWidth(size: Size, density: Float): Float =
    ceil((LightWidthDp * density).coerceAtMost(size.minDimension / 2f))

internal fun glassLightSoftness(density: Float): Float = 1.6f * glassBlurSigma(LightBlurDp * density)

/**
 * The geometry of a pane: how deep in it a point lies, and which way its nearest edge is. Around a corner that turns
 * more gently than the corner itself does, or the bend would show a crease there.
 */
internal const val GlassGeometry = """
uniform float2 size;
uniform float4 corners;

float cornerAt(float2 fromMiddle) {
    float2 pair = fromMiddle.y < 0.0 ? corners.xy : corners.wz;
    return fromMiddle.x < 0.0 ? pair.x : pair.y;
}

float depthAt(float2 fromMiddle) {
    float corner = cornerAt(fromMiddle);
    float2 past = abs(fromMiddle) - 0.5 * size + corner;
    return corner - length(max(past, 0.0)) - min(max(past.x, past.y), 0.0);
}

float2 edgeFrom(float2 fromMiddle) {
    float corner = min(1.5 * cornerAt(fromMiddle), 0.5 * min(size.x, size.y));
    float2 past = abs(fromMiddle) - 0.5 * size + corner;
    float2 way = max(past, 0.0);
    if (way.x + way.y <= 0.0) {
        way = past.x < past.y ? float2(0.0, 1.0) : float2(1.0, 0.0);
    }
    return normalize(way) * float2(fromMiddle.x < 0.0 ? -1.0 : 1.0, fromMiddle.y < 0.0 ? -1.0 : 1.0);
}
"""

/** The optics: a rim curved like a quarter of a circle, a tint, and light from the top left and the bottom right. */
internal const val GlassOptics = """
uniform float2 bend;
uniform float rainbow;
uniform float4 tint;
uniform float3 light;

float2 bentBy(float depth, float2 edge) {
    if (depth >= bend.x) {
        return float2(0.0);
    }
    float slope = 1.0 - max(depth, 0.0) / bend.x;
    return -bend.y * (1.0 - sqrt(max(1.0 - slope * slope, 0.0))) * edge;
}

half4 finished(half4 color, float depth, float2 edge) {
    color = half4(tint) + color * half(1.0 - tint.a);
    float rim = 1.0 - smoothstep(light.y - light.z, light.y + light.z, depth);
    return min(color + half4(half(light.x * rim * abs(edge.x + edge.y) * 0.70710678)), half4(1.0));
}
"""

/** Everything a pane does to what lies in its layer, in the one pass that the layer needs anyway. */
private const val PaneShader = """
uniform shader content;

// Richer colours can come in here brighter than there is, when no blur has been done to them in between.
half4 behind(float2 at) {
    return clamp(content.eval(at), 0.0, 1.0);
}
$GlassGeometry
$GlassOptics
half4 main(float2 at) {
    float2 fromMiddle = at - 0.5 * size;
    float depth = depthAt(fromMiddle);
    if (depth > max(bend.x, light.y + light.z)) {
        return half4(tint) + behind(at) * half(1.0 - tint.a);
    }
    float2 edge = edgeFrom(fromMiddle);
    float2 bent = bentBy(depth, edge);
    half4 color = behind(at + bent);
    if (rainbow > 0.0 && depth < bend.x) {
        color.r = behind(at + bent * (1.0 - rainbow)).r;
        color.b = behind(at + bent * (1.0 + rainbow)).b;
    }
    return finished(color, depth, edge);
}
"""

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun RuntimeShader.setPane(size: Size, corners: FloatArray) {
    setFloatUniform("size", size.width, size.height)
    setFloatUniform("corners", corners)
}

/** A [light] of 0 leaves the edge of the pane as it is. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun RuntimeShader.setOptics(
    size: Size,
    density: Float,
    bendDepthPx: Float,
    bendPx: Float,
    tint: Color,
    light: Float
) {
    val bends = bendDepthPx > 0f && bendPx > 0f
    setFloatUniform("bend", if (bends) bendDepthPx.coerceAtMost(size.minDimension / 2f) else 0f, if (bends) bendPx else 0f)
    setFloatUniform("rainbow", GlassTuning.current.rainbow * MostRainbow)
    setFloatUniform("tint", tint.red * tint.alpha, tint.green * tint.alpha, tint.blue * tint.alpha, tint.alpha)
    setFloatUniform("light", light, glassLightWidth(size, density), glassLightSoftness(density))
}

/** The light on the edge alone, to be added to what is there. */
private const val LightShader = """
$GlassGeometry
$GlassOptics
half4 main(float2 at) {
    float2 fromMiddle = at - 0.5 * size;
    return finished(half4(0.0), depthAt(fromMiddle), edgeFrom(fromMiddle));
}
"""

/** One program for all the panes: an effect keeps what the shader was given when it was made. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal object PaneOptics {
    private val shader = RuntimeShader(PaneShader)
    private val corners = FloatArray(4)
    private val lightShader by lazy(LazyThreadSafetyMode.NONE) { RuntimeShader(LightShader) }
    private val lightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        blendMode = BlendMode.PLUS
    }

    /** Draws the light on the edge of a pane by itself. Only the pixels of the edge are touched. */
    fun drawLight(scope: DrawScope, shape: Shape, light: Float) = with(scope) {
        val canvas = drawContext.canvas.nativeCanvas
        // Nothing else can draw with a shader of one's own.
        if (!canvas.isHardwareAccelerated) return@with
        val outline = shape.createOutline(size, layoutDirection, this)
        glassCorners(shape, size, layoutDirection, this, corners)
        lightShader.setPane(size, corners)
        lightShader.setOptics(size, density, 0f, 0f, Color.Transparent, light)
        lightPaint.shader = lightShader
        // The clip of the pane takes the outer half away.
        lightPaint.strokeWidth = 2f * (glassLightWidth(size, density) + glassLightSoftness(density))
        canvas.drawPath(Path().apply { addOutline(outline) }.asAndroidPath(), lightPaint)
    }

    /** For a layer in which the pane is [size] large, and [density] as much of a dp. */
    fun effect(
        shape: Shape,
        size: Size,
        direction: LayoutDirection,
        density: Density,
        bendDepthPx: Float,
        bendPx: Float,
        tint: Color,
        light: Float
    ): RenderEffect {
        glassCorners(shape, size, direction, density, corners)
        shader.setPane(size, corners)
        shader.setOptics(size, density.density, bendDepthPx, bendPx, tint, light)
        return PlatformEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
    }
}

/** A fine grain, which keeps wide, even blurs from showing bands. */
internal object GlassGrain {
    private const val Side = 64

    val paint: Paint by lazy(LazyThreadSafetyMode.NONE) {
        val random = Random(7)
        val pixels = IntArray(Side * Side) {
            val grey = random.nextInt(256)
            (random.nextInt(256) shl 24) or (grey shl 16) or (grey shl 8) or grey
        }
        val tile = Bitmap.createBitmap(pixels, Side, Side, Bitmap.Config.ARGB_8888)
        Paint().apply { shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
    }
}
