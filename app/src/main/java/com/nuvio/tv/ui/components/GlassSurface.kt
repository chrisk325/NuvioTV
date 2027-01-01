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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.glass.GlassBlur
import com.nuvio.tv.ui.glass.GlassLook
import com.nuvio.tv.ui.glass.GlassSource
import com.nuvio.tv.ui.glass.GlassTuning
import com.nuvio.tv.ui.glass.PageGlassBlur
import com.nuvio.tv.ui.glass.glassPane
import com.nuvio.tv.ui.glass.glassRim
import com.nuvio.tv.ui.glass.liquidGlass
import com.nuvio.tv.ui.glass.rememberLiquidGlassSource
import com.nuvio.tv.ui.glass.stillGlass
import com.nuvio.tv.ui.glass.tinted
import com.nuvio.tv.ui.theme.CinemaTokens
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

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

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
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
