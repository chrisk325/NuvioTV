package com.nuvio.tv.ui.screens.home

import coil3.ImageLoader
import coil3.request.ImageRequest
import com.nuvio.tv.ui.components.AmbientArt
import com.nuvio.tv.ui.components.AmbientBackdropState
import com.nuvio.tv.ui.util.smallArtworkUrl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How long artwork that should be in memory gets before something else is shown in its place. */
private const val HERO_READY_GRACE_MS = 80L

/** How long the hero waits for real artwork before it makes do with an upright poster. */
private const val HERO_POSTER_WAIT_MS = 300L

/** The picture on the card of a title. [landscape] is false for an upright poster. */
internal data class HeroStandIn(val request: ImageRequest, val landscape: Boolean)

/**
 * The picture on the card that has focus. It is already loaded, so the hero can show the title at
 * once while its own artwork is still on its way. Used on the main thread only.
 */
internal object FocusedCardPicture {
    private var itemKey: String? = null
    private var picture: HeroStandIn? = null

    fun show(itemKey: String, picture: HeroStandIn?) {
        this.itemKey = itemKey
        this.picture = picture
    }

    fun of(itemKey: String): HeroStandIn? = picture.takeIf { this.itemKey == itemKey }
}

/** What the hero is to show: a title's [artwork], and the picture that may stand in for it. */
internal data class HeroArtworkTarget(val artwork: ImageRequest, val standIn: HeroStandIn?)

/** A picture that is loaded, and the blurred page made from it. */
internal class HeroArtwork(val request: ImageRequest, val art: AmbientArt?)

/**
 * The pictures to show for [target], each once it is ready: its artwork, and before that a stand-in
 * if the artwork has to be waited for. The hero so never keeps the picture of the title before.
 */
internal fun heroArtwork(
    ambient: AmbientBackdropState,
    loader: ImageLoader,
    target: HeroArtworkTarget
): Flow<HeroArtwork> = flow {
    coroutineScope {
        val artwork = async { ambient.prepare(loader, target.artwork) }
        val atOnce = ambient.isReady(target.artwork) &&
            withTimeoutOrNull(HERO_READY_GRACE_MS) { artwork.join() } != null
        val early = if (atOnce) null else firstStandIn(ambient, loader, target) { artwork.await() != null }
        if (early != null) emit(early)
        val art = artwork.await()
        // Artwork that cannot be loaded does not take the stand-in away.
        if (art != null || early == null) emit(HeroArtwork(target.artwork, art))
    }
}

/** The first stand-in to be ready, or null if there is none or [artworkLoaded] comes true before it. */
private suspend fun firstStandIn(
    ambient: AmbientBackdropState,
    loader: ImageLoader,
    target: HeroArtworkTarget,
    artworkLoaded: suspend () -> Boolean
): HeroArtwork? = coroutineScope {
    val first = CompletableDeferred<HeroArtwork?>()
    suspend fun offer(request: ImageRequest) {
        ambient.prepare(loader, request)?.let { first.complete(HeroArtwork(request, it)) }
    }
    val race = launch {
        coroutineScope {
            launch { if (artworkLoaded()) first.complete(null) }
            target.standIn?.let { card ->
                launch {
                    if (!card.landscape) delay(HERO_POSTER_WAIT_MS)
                    offer(card.request)
                }
            }
            smallArtworkUrl(target.artwork.data.toString())?.let { url ->
                launch { offer(target.artwork.newBuilder().data(url).build()) }
            }
        }
        first.complete(null)
    }
    first.await().also { race.cancel() }
}
