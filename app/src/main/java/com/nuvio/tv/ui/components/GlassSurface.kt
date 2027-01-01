package com.nuvio.tv.ui.components

import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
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
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.glass.GlassBlur
import com.nuvio.tv.ui.glass.GlassLook
import com.nuvio.tv.ui.glass.GlassSource
import com.nuvio.tv.ui.glass.GlassTuning
import com.nuvio.tv.ui.glass.PageGlassBlur
import com.nuvio.tv.ui.glass.glassPane
import com.nuvio.tv.ui.glass.liquidGlass
import com.nuvio.tv.ui.glass.rememberLiquidGlassSource
import com.nuvio.tv.ui.glass.stillGlass
import com.nuvio.tv.ui.glass.tinted
import com.nuvio.tv.ui.theme.CinemaTokens
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** The blur that all the buttons over a hero have in common. */
private val ButtonGlass = GlassBlur(24.dp)
private const val ButtonGrain = 0.15f

/** The artwork that the buttons over it show blurred. Null where they don't. */
internal val LocalButtonBackdrop = androidx.compose.runtime.compositionLocalOf<GlassSource?> { null }

@Composable
internal fun rememberButtonBackdrop(enabled: Boolean): GlassSource? =
    if (enabled) rememberLiquidGlassSource(shared = ButtonGlass) else null

/**
 * Blur just the artwork beneath a button. Its text and focus ring stay sharp. On an [ArtworkPage]
 * it is liquid glass.
 */
internal fun Modifier.buttonBlur(shape: Shape): Modifier = composed {
    val artwork = LocalArtworkPage.current
    val hasPicture by remember(artwork) { derivedStateOf { artwork?.still?.picture != null } }
    val still = artwork?.still
    if (still != null && hasPicture) {
        // The same glass as below over the same picture, which needs no blur of its own for every button.
        return@composed stillGlass(
            still, shape, tint = Color.Transparent, fallback = Color.Transparent,
            refractionHeight = 12.dp, refractionAmount = 26.dp
        )
    }
    val page = artwork?.source
    if (page != null) {
        return@composed liquidGlass(
            page, shape, tint = Color.Transparent,
            blurRadius = PageGlassBlur, refractionHeight = 12.dp, refractionAmount = 26.dp
        )
    }
    val source = LocalButtonBackdrop.current ?: return@composed this
    glassPane(source, GlassLook(shape, ButtonGlass, grain = ButtonGrain))
}

fun Modifier.glass(
    shape: Shape,
    fill: Color = CinemaTokens.GlassControl,
    focusAmount: () -> Float = { 0f }
): Modifier = this
    .buttonBlur(shape)
    .clip(shape)
    .drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        // Clipped to the shape, so only the inner half of the stroke shows: 0.75 dp.
        val edge = Stroke(1.5.dp.toPx())
        onDrawBehind {
            val amount = focusAmount().coerceIn(0f, 1f)
            if (amount < 1f) {
                drawOutline(outline, GlassTuning.current.tinted(fill))
                drawOutline(outline, glassRim(), alpha = 1f - amount, style = edge)
            }
            if (amount > 0f) drawOutline(outline, CinemaTokens.GlassFocused, alpha = amount)
        }
    }

/** The same faint line all the way round. */
private fun glassRim(): Color = Color.White.copy(alpha = 0.15f * GlassTuning.current.light)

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
            context.findActivity()?.let { captureGlass(it, (SNAPSHOT_BLUR_RADIUS * tuning.blur).roundToInt()) }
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
                // The still covers the whole screen, so shift it to line up with what is behind.
                drawImage(
                    image = glass.image,
                    dstOffset = IntOffset(-origin.x.toInt(), -origin.y.toInt()),
                    dstSize = IntSize(glass.screenWidth, glass.screenHeight),
                    alpha = amount,
                    filterQuality = FilterQuality.Low
                )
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
    val page = snapshot.value ?: return@drawBehind
    drawImage(
        image = page.image,
        dstSize = IntSize(page.screenWidth, page.screenHeight),
        filterQuality = FilterQuality.Low
    )
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private const val SNAPSHOT_DOWNSCALE = 8
// Three passes of this at an eighth of the screen come to a blur of about 38 dp.
private const val SNAPSHOT_BLUR_RADIUS = 9

// The glass itself: darker than the page behind it, and a little richer in colour.
private const val GLASS_BRIGHTNESS = 0.57f
private const val GLASS_COLOR = 0.73f
private const val GLASS_LIFT = 7f

@RequiresApi(Build.VERSION_CODES.O)
private suspend fun captureGlass(activity: Activity, blurRadius: Int): GlassSnapshot? {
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
        blurInPlace(small, blurRadius)
        GlassSnapshot(small.asImageBitmap(), width, height)
    }
}

/** Copies [bounds] of the activity's window as it is on screen, or null where that is not possible. */
internal suspend fun captureRegion(activity: Activity, bounds: Rect): ImageBitmap? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
    val view = activity.window?.peekDecorView()?.takeIf { it.isAttachedToWindow } ?: return null
    val source = android.graphics.Rect(
        bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt()
    )
    if (!source.intersect(0, 0, view.width, view.height) || source.isEmpty) return null
    val bitmap = Bitmap.createBitmap(source.width(), source.height(), Bitmap.Config.ARGB_8888)
    val copied = suspendCancellableCoroutine { continuation ->
        runCatching {
            PixelCopy.request(
                activity.window,
                source,
                bitmap,
                { result -> if (continuation.isActive) continuation.resume(result == PixelCopy.SUCCESS) },
                Handler(Looper.getMainLooper())
            )
        }.onFailure { if (continuation.isActive) continuation.resume(false) }
    }
    return if (copied) bitmap.asImageBitmap() else null
}

/** The radius of [shape]'s corners when drawn at [size]. */
internal fun Density.cornerRadiusOf(shape: Shape, size: Size): Float =
    when (val outline = shape.createOutline(size, LayoutDirection.Ltr, this)) {
        is Outline.Rounded -> outline.roundRect.topLeftCornerRadius.x
        else -> 0f
    }

/** Three box passes in each direction, which is visually the same as a Gaussian blur. */
private fun blurInPlace(bitmap: Bitmap, radius: Int) {
    val width = bitmap.width
    val height = bitmap.height
    var source = IntArray(width * height)
    var target = IntArray(width * height)
    bitmap.getPixels(source, 0, width, 0, 0, width, height)
    repeat(3) {
        boxPass(source, target, width, height, 1, width, radius)
        boxPass(target, source, height, width, width, 1, radius)
    }
    for (index in source.indices) source[index] = glassTone(source[index])
    bitmap.setPixels(source, 0, width, 0, 0, width, height)
}

/** Toned once here, so a panel stays one textured draw with no tint layer over it. */
private fun glassTone(pixel: Int): Int {
    val red = pixel shr 16 and 0xFF
    val green = pixel shr 8 and 0xFF
    val blue = pixel and 0xFF
    val light = 0.2126f * red + 0.7152f * green + 0.0722f * blue
    val base = GLASS_BRIGHTNESS * light + GLASS_LIFT
    fun tone(channel: Int) = (base + GLASS_COLOR * (channel - light)).toInt().coerceIn(0, 255)
    return (0xFF shl 24) or (tone(red) shl 16) or (tone(green) shl 8) or tone(blue)
}

/** Blurs [lines] runs of [length] pixels, [step] apart within a run and [lineStep] between runs. */
private fun boxPass(
    source: IntArray,
    target: IntArray,
    length: Int,
    lines: Int,
    step: Int,
    lineStep: Int,
    radius: Int
) {
    val window = radius * 2 + 1
    for (line in 0 until lines) {
        val start = line * lineStep
        var red = 0
        var green = 0
        var blue = 0
        for (offset in -radius..radius) {
            val pixel = source[start + offset.coerceIn(0, length - 1) * step]
            red += pixel shr 16 and 0xFF
            green += pixel shr 8 and 0xFF
            blue += pixel and 0xFF
        }
        for (position in 0 until length) {
            target[start + position * step] = (0xFF shl 24) or
                ((red / window) shl 16) or ((green / window) shl 8) or (blue / window)
            val leaving = source[start + (position - radius).coerceAtLeast(0) * step]
            val entering = source[start + (position + radius + 1).coerceAtMost(length - 1) * step]
            red += (entering shr 16 and 0xFF) - (leaving shr 16 and 0xFF)
            green += (entering shr 8 and 0xFF) - (leaving shr 8 and 0xFF)
            blue += (entering and 0xFF) - (leaving and 0xFF)
        }
    }
}

/** The top part of a rounded panel, used while it unfolds downward. */
internal class UnfoldShape(private val fraction: Float, private val corner: androidx.compose.ui.unit.Dp) : Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density
    ) = androidx.compose.ui.graphics.Outline.Rounded(
        androidx.compose.ui.geometry.RoundRect(
            0f, 0f, size.width, size.height * fraction,
            androidx.compose.ui.geometry.CornerRadius(with(density) { corner.toPx() })
        )
    )
}
