package com.nuvio.tv.ui.screens.home.cinema

import android.content.Context
import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.transformations
import coil3.size.Size
import coil3.transform.Transformation
import com.nuvio.tv.core.cache.ImageCacheTarget
import com.nuvio.tv.core.cache.posterCacheTarget
import com.nuvio.tv.core.image.CustomPosterFallbackInterceptor
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import kotlin.math.roundToInt

/**
 * Crops a picture to the card it is shown on and paints the shade its text sits on, once, off the
 * main thread. The card then costs one opaque textured draw, and a wide backdrop takes no more
 * memory than the part of it that is visible.
 */
internal class CardArt(
    private val width: Int,
    private val height: Int,
    /** Where the shade begins, as a fraction of the height; 1 paints none. */
    private val shadeFrom: Float,
    private val shadeTo: Float,
    /** Softens the picture under the words, as their trailer cards do. */
    private val frost: Boolean = false
) : Transformation() {
    override val cacheKey = "cardArt-$width-$height-$shadeFrom-$shadeTo-$frost"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(output)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        val scale = maxOf(width / input.width.toFloat(), height / input.height.toFloat())
        val w = input.width * scale
        val h = input.height * scale
        val left = (width - w) / 2f
        // Faces sit in the upper part of most pictures, so a tall one loses more from the bottom.
        val top = (height - h) * 0.3f
        canvas.drawBitmap(input, null, RectF(left, top, left + w, top + h), paint)
        if (frost) {
            val from = (height * 0.55f).toInt()
            val strip = Bitmap.createBitmap(output, 0, from, width, height - from)
            val tiny = Bitmap.createScaledBitmap(strip, width / 16, (height - from) / 16, true)
            val soft = Bitmap.createScaledBitmap(tiny, width / 4, (height - from) / 4, true)
            val layer = canvas.saveLayer(0f, from.toFloat(), width.toFloat(), height.toFloat(), null)
            canvas.drawBitmap(soft, null, RectF(0f, from.toFloat(), width.toFloat(), height.toFloat()), paint)
            val mask = Paint()
            mask.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
            mask.shader = LinearGradient(
                0f, from.toFloat(), 0f, height * 0.8f, 0, -0x1000000, Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, from.toFloat(), width.toFloat(), height.toFloat(), mask)
            canvas.restoreToCount(layer)
        }
        if (frost) {
            // The shade their own lockup draws over the picture: dark grey, from just past halfway.
            fun grey(alpha: Float) = ((alpha * 255).roundToInt() shl 24) or 0x282828
            paint.shader = LinearGradient(
                0f, 0f, 0f, height.toFloat(),
                intArrayOf(0, 0, grey(.0832f), grey(.2688f), grey(.4736f), grey(.6144f), grey(.64f)),
                floatArrayOf(0f, .53f, .65f, .74f, .83f, .91f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, height * .53f, width.toFloat(), height.toFloat(), paint)
        } else if (shadeFrom < 1f) {
            fun dark(alpha: Float) = (alpha * 255).roundToInt() shl 24
            paint.shader = LinearGradient(
                0f, height * shadeFrom, 0f, height.toFloat(),
                intArrayOf(0, dark(shadeTo * 0.72f), dark(shadeTo)),
                floatArrayOf(0f, 0.6f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, height * shadeFrom, width.toFloat(), height.toFloat(), paint)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            output.copy(Bitmap.Config.HARDWARE, false)?.let { output.recycle(); return it }
        }
        return output
    }
}

internal fun cardArtRequest(
    context: Context,
    url: String?,
    width: Int,
    height: Int,
    shadeFrom: Float = 1f,
    shadeTo: Float = 0.85f,
    frost: Boolean = false
): ImageRequest = ImageRequest.Builder(context)
    .data(url)
    .crossfade(false)
    .size(width, height)
    // YouTube's hqdefault is a 16:9 picture inside a 4:3 one: the black bars are cut off first.
    .transformations(
        listOfNotNull(
            Unbar.takeIf { url?.endsWith("/hqdefault.jpg") == true },
            CardArt(width, height, shadeFrom, shadeTo, frost)
        )
    )
    .build()

private object Unbar : coil3.transform.Transformation() {
    override val cacheKey = "unbar16x9"

    override suspend fun transform(
        input: android.graphics.Bitmap,
        size: coil3.size.Size
    ): android.graphics.Bitmap {
        val height = input.width * 9 / 16
        if (height >= input.height) return input
        return android.graphics.Bitmap.createBitmap(input, 0, (input.height - height) / 2, input.width, height)
    }
}

/** The picture a poster card of [kind] loads for [item]; null for the kinds that show wide artwork. */
internal fun cinemaPosterTarget(item: MetaPreview, kind: CinemaRowKind?): ImageCacheTarget? {
    if (kind == CinemaRowKind.WIDE || kind == CinemaRowKind.FEATURE) return null
    if (item.posterShape != PosterShape.POSTER) return null
    return item.posterCacheTarget(landscapeMode = false, alwaysBackdropWithLogo = false)
}

/**
 * A poster as Home shows it, decoded at the size it has under focus so it stays sharp when it
 * grows. Rows and their prefetch both use this, so they share one memory cache entry.
 */
internal fun posterRequest(
    context: Context,
    item: MetaPreview,
    width: Int,
    height: Int,
    revision: Int = 0
): ImageRequest = ImageRequest.Builder(context)
    .data(item.poster)
    .crossfade(false)
    .memoryCacheKey("${item.poster}_${width}x${height}_v$revision")
    .size(width, height)
    .apply {
        val fallback = item.rawPosterUrl
        if (!fallback.isNullOrBlank() && fallback != item.poster) {
            memoryCacheKeyExtras(mapOf(CustomPosterFallbackInterceptor.FALLBACK_URL_KEY to fallback))
        }
    }
    .build()
