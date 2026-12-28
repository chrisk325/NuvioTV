package com.nuvio.tv.ui.navigation

import android.content.Context
import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.BitmapImage
import coil3.Image
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.toBitmap
import com.nuvio.tv.core.cache.CacheType
import com.nuvio.tv.core.cache.ImageCache
import com.nuvio.tv.ui.screens.detail.detailsBackdropRequest
import com.nuvio.tv.ui.screens.detail.softBackdropRequest
import com.nuvio.tv.ui.util.smallArtworkUrl
import kotlin.math.roundToInt

/** The bitmap behind this picture. One held by the GPU is used as it is, as it cannot be copied. */
internal fun Image.shownBitmap(): ImageBitmap = ((this as? BitmapImage)?.bitmap ?: toBitmap()).asImageBitmap()

/**
 * What Home's hero has on screen for the title being opened. The card grows with that artwork from
 * its first frame, and the page finds its pictures in memory. Used on the main thread only.
 */
internal class HeroReuse(
    /** The hero's own picture, already decoded. Null if it still shows the title before. */
    val art: ImageBitmap?,
    /** The full artwork, which the page shows. */
    val artUrl: String?,
    val logoUrl: String?
) {
    /**
     * Loads what the page needs the way the page asks for it, while the card is still growing.
     * [onArt] gets the full-size artwork.
     */
    fun load(context: Context, onArt: (ImageBitmap) -> Unit) {
        val configuration = context.resources.configuration
        val density = context.resources.displayMetrics.density
        artUrl?.takeIf { it.isNotBlank() }?.let { url ->
            ImageCache.loaderFor(CacheType.Backgrounds, context).enqueue(
                detailsBackdropRequest(
                    context,
                    url,
                    (configuration.screenWidthDp * density).roundToInt(),
                    (configuration.screenHeightDp * density).roundToInt()
                ).newBuilder().target(onSuccess = { onArt(it.shownBitmap()) }).build()
            )
            context.imageLoader.enqueue(softBackdropRequest(context, url))
        }
        logoUrl?.takeIf { it.isNotBlank() }?.let { url ->
            context.imageLoader.enqueue(
                ImageRequest.Builder(context)
                    .data(url)
                    .size((LOGO_WIDTH_DP * density).roundToInt(), (LOGO_HEIGHT_DP * density).roundToInt())
                    .build()
            )
        }
    }

    companion object {
        /** The room a title's logo has on its page. */
        private const val LOGO_WIDTH_DP = 420
        private const val LOGO_HEIGHT_DP = 110

        /** The address of the picture the hero on screen is showing, and the picture. Set by the hero. */
        var shown: (() -> Pair<String, ImageBitmap>?)? = null

        private class Armed(val id: String, val reuse: HeroReuse, val at: Long)

        private var armed: Armed? = null

        /** Called just before [id] is opened, whose artwork is [url]; [pictures] is all that may stand for it. */
        fun arm(id: String, url: String?, pictures: List<String>, logo: String?) {
            // A press can be quicker than the hero, which then still has the title before.
            val own = shown?.invoke()?.takeIf { (address, _) ->
                pictures.any { it == address || smallArtworkUrl(it) == address }
            }
            armed = Armed(id, HeroReuse(own?.second, url, logo), SystemClock.uptimeMillis())
        }

        fun disarm() {
            armed = null
        }

        fun take(id: String?): HeroReuse? {
            val waiting = armed ?: return null
            armed = null
            return waiting.reuse.takeIf { waiting.id == id && SystemClock.uptimeMillis() - waiting.at < 1_500 }
        }
    }
}
