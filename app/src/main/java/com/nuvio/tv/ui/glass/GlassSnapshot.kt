package com.nuvio.tv.ui.glass

import android.app.Activity
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.components.findActivity
import com.nuvio.tv.ui.theme.CinemaTokens
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private const val SNAPSHOT_DOWNSCALE = 8
// Three passes of this at an eighth of the screen come to a blur of about 38 dp.
private const val SNAPSHOT_BLUR_RADIUS = 9

/**
 * The glass itself: darker than the page behind it, and a little richer in colour. What the user sets as its tint is how
 * much darker, and as its colour how rich.
 */
private class GlassTone(val brightness: Float, val colour: Float) {
    companion object {
        private const val BRIGHTNESS = 0.57f
        private const val COLOUR = 0.73f
        const val LIFT = 7f

        fun of(tuning: GlassTuning) = GlassTone(
            brightness = (1f - (1f - BRIGHTNESS) * tuning.tint).coerceIn(0.1f, 1f),
            colour = COLOUR * tuning.colour
        )
    }
}

/** The same faint line all the way round. */
internal fun glassRim(): Color = Color.White.copy(alpha = 0.15f * GlassTuning.current.light)

/**
 * A blurred still of the screen, taken once when a panel opens. Every glass panel reads from a
 * tiny bitmap instead of blurring live, so the panel costs one textured draw per frame, and real
 * frosted glass also works on the Android 8 to 11 sticks that have no blur effect of their own.
 */
class GlassSnapshot internal constructor(
    internal val image: ImageBitmap,
    internal val screenWidth: Int,
    internal val screenHeight: Int
)

/**
 * Captures the screen when [active] turns true and clears it when it turns false. Returns null
 * until the picture is ready, and always on Android 7, where panels use a solid fill.
 */
@Composable
fun rememberGlassSnapshot(active: Boolean): State<GlassSnapshot?> {
    val context = LocalContext.current
    val snapshot = remember { mutableStateOf<GlassSnapshot?>(null) }
    val tuning = GlassTuning.current
    LaunchedEffect(active, tuning.enabled) {
        snapshot.value = if (active && tuning.enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.findActivity()?.let { captureGlass(it, tuning) }
        } else {
            null
        }
    }
    return snapshot
}

/** The large glass surface used by the sidebar, dialogs and option panels. */
fun Modifier.glassPanel(snapshot: State<GlassSnapshot?>, shape: Shape): Modifier = composed {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val reveal = animateFloatAsState(
        targetValue = if (snapshot.value != null) 1f else 0f,
        animationSpec = tween(160),
        label = "glassReveal"
    )
    this
        .onGloballyPositioned { origin = it.positionOnScreen() }
        .clip(shape)
        .drawBehind {
            val glass = snapshot.value
            val amount = reveal.value
            if (glass == null || amount < 1f) {
                drawRect(CinemaTokens.GlassPanelFallback)
            }
            if (glass != null && amount > 0f) {
                drawStill(glass, origin, amount)
            }
        }
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val edge = Stroke(1.5.dp.toPx())
            onDrawBehind { drawOutline(outline, glassRim(), style = edge) }
        }
}

/** The blurred page itself, filling a window that covers the screen. Nothing until it is ready. */
internal fun Modifier.pageStill(snapshot: State<GlassSnapshot?>): Modifier = drawBehind {
    snapshot.value?.let { drawStill(it, Offset.Zero, 1f) }
}

/** The part of the still that lies behind a surface at [origin] of the screen. */
internal fun DrawScope.drawStill(
    still: GlassSnapshot,
    origin: Offset,
    alpha: Float,
    colorFilter: ColorFilter? = null
) {
    if (alpha <= 0f) return
    drawImage(
        image = still.image,
        dstOffset = IntOffset(-origin.x.toInt(), -origin.y.toInt()),
        dstSize = IntSize(still.screenWidth, still.screenHeight),
        alpha = alpha,
        colorFilter = colorFilter,
        filterQuality = FilterQuality.Low
    )
}

/**
 * The page behind a menu as it goes out of focus: as much of the blurred [still] as [blurred] says, and darkened by
 * [dim]. It looks like one drawn over the other, but covers the screen only once, which is what an opening menu
 * spends most of a frame on.
 */
internal fun DrawScope.drawPageBehindMenu(still: GlassSnapshot?, blurred: Float, dim: Float) {
    val veil = pageVeil(if (still == null) 0f else blurred, dim)
    if (still == null || veil.light <= 0f) {
        if (veil.alpha > 0f) drawRect(Color.Black, alpha = veil.alpha)
        return
    }
    val light = Color(veil.light, veil.light, veil.light)
    drawStill(still, Offset.Zero, veil.alpha, ColorFilter.tint(light, BlendMode.Modulate))
}

/** How much of the page a veil hides, and how bright the picture is that it shows in its place. */
internal class PageVeil(val alpha: Float, val light: Float)

/** A picture that is there by [blurred], under black that is there by [dim], as a single layer. */
internal fun pageVeil(blurred: Float, dim: Float): PageVeil {
    val shown = blurred.coerceIn(0f, 1f) * (1f - dim.coerceIn(0f, 1f))
    val alpha = 1f - (1f - blurred.coerceIn(0f, 1f)) * (1f - dim.coerceIn(0f, 1f))
    return PageVeil(alpha, if (alpha > 0f) shown / alpha else 0f)
}

@RequiresApi(Build.VERSION_CODES.O)
private suspend fun captureGlass(activity: Activity, tuning: GlassTuning): GlassSnapshot? {
    val view = activity.window?.peekDecorView() ?: return null
    val width = view.width
    val height = view.height
    if (width <= 0 || height <= 0 || !view.isAttachedToWindow) return null
    val small = Bitmap.createBitmap(
        (width / SNAPSHOT_DOWNSCALE).coerceAtLeast(1),
        (height / SNAPSHOT_DOWNSCALE).coerceAtLeast(1),
        Bitmap.Config.ARGB_8888
    )
    val copied = suspendCancellableCoroutine { continuation ->
        // Throws if the window has no surface yet; the panel then keeps its plain fill.
        runCatching {
            PixelCopy.request(
                activity.window,
                small,
                { result -> if (continuation.isActive) continuation.resume(result == PixelCopy.SUCCESS) },
                Handler(Looper.getMainLooper())
            )
        }.onFailure { if (continuation.isActive) continuation.resume(false) }
    }
    if (!copied) return null
    return withContext(Dispatchers.Default) {
        blurInPlace(small, (SNAPSHOT_BLUR_RADIUS * tuning.blur).roundToInt(), GlassTone.of(tuning))
        GlassSnapshot(small.asImageBitmap(), width, height)
    }
}

/** Blurs [bitmap] and gives it the colours of the glass. */
private fun blurInPlace(bitmap: Bitmap, radius: Int, tone: GlassTone) {
    val width = bitmap.width
    val height = bitmap.height
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    PictureBlur.softenEvenly(pixels, width, height, radius)
    for (index in pixels.indices) pixels[index] = glassTone(pixels[index], tone)
    bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
}

/** Toned once here, so a panel stays one textured draw with no tint layer over it. */
private fun glassTone(pixel: Int, tone: GlassTone): Int {
    val red = pixel shr 16 and 0xFF
    val green = pixel shr 8 and 0xFF
    val blue = pixel and 0xFF
    val light = 0.2126f * red + 0.7152f * green + 0.0722f * blue
    val base = tone.brightness * light + GlassTone.LIFT
    fun toned(channel: Int) = (base + tone.colour * (channel - light)).toInt().coerceIn(0, 255)
    return (0xFF shl 24) or (toned(red) shl 16) or (toned(green) shl 8) or toned(blue)
}
