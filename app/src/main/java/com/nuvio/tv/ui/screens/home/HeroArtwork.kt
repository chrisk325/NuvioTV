package com.nuvio.tv.ui.screens.home

import android.os.SystemClock
import androidx.compose.runtime.Immutable
import coil3.ImageLoader
import coil3.request.ImageRequest
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.components.AmbientArt
import com.nuvio.tv.ui.components.AmbientBackdropState
import com.nuvio.tv.ui.util.metahubBackground
import com.nuvio.tv.ui.util.smallArtworkUrl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How long artwork that should be in memory gets before a small copy is shown first. */
private const val HERO_READY_GRACE_MS = 80L

/** How long a title's artwork may take before its next source is asked as well. */
private const val HERO_NEXT_SOURCE_MS = 350L

/** How long a small copy stays before the sharp one takes over, so that its fade is not cut short. */
private const val HERO_SHARPEN_AFTER_MS = 450L

/** How long artwork that could not be loaded is not waited for again. */
private const val HERO_FAILURE_MS = 2 * 60_000L

/** How long one picture made ready ahead of time may hold up the next one. */
private const val HERO_AHEAD_MS = 4_000L

/**
 * The pictures of one title, best first. [artwork] is real background artwork. [lastResort] are its
 * landscape poster and its poster, with a title and badges on them, for when there is nothing else.
 */
@Immutable
internal data class HeroPictures(val artwork: List<String>, val lastResort: List<String>) {
    val first: String? get() = artwork.firstOrNull() ?: lastResort.firstOrNull()
}

/** The pictures the hero may show for [item], whose details, once looked up, are [enriched]. */
internal fun heroPicturesOf(item: ModernCarouselItem, enriched: MetaPreview?): HeroPictures {
    val hero = item.heroPreview
    val payload = item.payload
    val meta = item.metaPreview
    if (payload is ModernPayload.ContinueWatching) {
        val continued = payload.item
        val posters = when (continued) {
            is ContinueWatchingItem.InProgress -> listOf(continued.customLandscapePoster, continued.originalPoster)
            is ContinueWatchingItem.NextUp -> listOf(continued.customLandscapePoster, continued.originalPoster)
        } + hero.poster
        val ids = when (continued) {
            is ContinueWatchingItem.InProgress -> listOf(continued.progress.contentId, continued.progress.videoId)
            is ContinueWatchingItem.NextUp -> listOf(continued.info.contentId, continued.info.videoId)
        }
        // Titles without a background carry one of their posters in its place.
        val background = hero.backdrop?.takeIf { it !in posters }
        return heroPictures(
            artwork = listOf(background, metahubBackground(ids)),
            lastResort = listOf(hero.backdrop, hero.imageUrl, hero.poster)
        )
    }
    if (payload is ModernPayload.Catalog && meta != null) {
        val title = enriched ?: meta
        return heroPictures(
            artwork = listOf(
                title.background,
                meta.background,
                metahubBackground(listOf(title.imdbId, meta.imdbId, meta.id))
            ),
            lastResort = listOf(title.landscapePoster, meta.landscapePoster, hero.imageUrl, title.poster, meta.poster)
        )
    }
    // A collection's own picture is meant for the hero.
    return heroPictures(artwork = listOf(hero.backdrop, hero.imageUrl, hero.poster), lastResort = emptyList())
}

internal fun heroPictures(artwork: List<String?>, lastResort: List<String?>): HeroPictures {
    fun clean(urls: List<String?>) = urls.mapNotNull { url -> url?.trim()?.takeIf { it.isNotEmpty() } }.distinct()
    val real = clean(artwork)
    return HeroPictures(real, clean(lastResort) - real.toSet())
}

/** What the hero is to show: [artwork] or, if that does not come, one of the other [pictures]. */
internal class HeroArtworkTarget(val artwork: ImageRequest, pictures: HeroPictures?) {
    private val address = artwork.data.toString()

    /** The sources of the title's artwork, in the order they are asked. */
    val sources: List<ImageRequest> = listOf(artwork) + requests(pictures?.artwork)
    val lastResort: List<ImageRequest> = requests(pictures?.lastResort)

    /** Whether [source] is shown for this title in place of its [artwork]. */
    fun hasSubstitute(source: ImageRequest): Boolean =
        source != artwork && (source in sources || source in lastResort)

    private fun requests(urls: List<String>?): List<ImageRequest> =
        urls.orEmpty().filter { it != address }.map { artwork.at(it) }
}

/**
 * A picture that is loaded: [request] is what to draw, [source] the full picture it is a copy of.
 * [art] is the blurred page made from it, or null if the page stays as it is.
 */
internal class HeroArtwork(val request: ImageRequest, val source: ImageRequest, val art: AmbientArt?)

private fun ImageRequest.at(url: String): ImageRequest = newBuilder().data(url).build()

private fun ImageRequest.smallCopy(): ImageRequest? = smallArtworkUrl(data.toString())?.let { at(it) }

/** Artwork that failed a moment ago. Used on the main thread only. */
private object FailedArtwork {
    private val failedAt = HashMap<String, Long>()

    operator fun contains(request: ImageRequest): Boolean {
        val at = failedAt[request.data.toString()] ?: return false
        return SystemClock.elapsedRealtime() - at < HERO_FAILURE_MS
    }

    fun note(request: ImageRequest, loaded: Boolean) {
        val url = request.data.toString()
        if (loaded) failedAt.remove(url) else failedAt[url] = SystemClock.elapsedRealtime()
    }
}

/**
 * The pictures to show for [target], each once it is ready: a small copy of its artwork first if
 * the artwork itself has to be waited for. Another source steps in for one that is slow or fails, so
 * the hero does not keep the picture of the title before.
 */
internal fun heroArtwork(
    ambient: AmbientBackdropState,
    loader: ImageLoader,
    target: HeroArtworkTarget
): Flow<HeroArtwork> = flow {
    val artwork = target.artwork
    if (ambient.isReady(artwork)) {
        val art = withTimeoutOrNull(HERO_READY_GRACE_MS) { ambient.prepare(loader, artwork) }
        if (art != null) {
            emit(HeroArtwork(artwork, artwork, art))
            return@flow
        }
    }
    val first = firstPicture(ambient, loader, target.sources)
    if (first != null) {
        emit(first)
        if (first.request != first.source) {
            val shownAt = SystemClock.elapsedRealtime()
            val sharp = ambient.prepare(loader, first.source)
            FailedArtwork.note(first.source, loaded = sharp != null)
            if (sharp != null) {
                delay(HERO_SHARPEN_AFTER_MS - (SystemClock.elapsedRealtime() - shownAt))
                // The same picture, so the blurred page already has its colours.
                emit(HeroArtwork(first.source, first.source, art = null))
            }
        }
        return@flow
    }
    for (request in target.lastResort) {
        val art = ambient.prepare(loader, request) ?: continue
        emit(HeroArtwork(request, request, art))
        return@flow
    }
    emit(HeroArtwork(artwork, artwork, art = null))
}

/**
 * The first of [sources] to be ready, in full or as a small copy. Each is asked once the one before
 * it has failed or is taking long. Null if none can be loaded.
 */
private suspend fun firstPicture(
    ambient: AmbientBackdropState,
    loader: ImageLoader,
    sources: List<ImageRequest>
): HeroArtwork? = coroutineScope {
    val working = sources.filter { it !in FailedArtwork }.ifEmpty { sources }
    val first = CompletableDeferred<HeroArtwork?>()
    val race = launch {
        coroutineScope {
            var previous: CompletableDeferred<Unit>? = null
            for (source in working) {
                previous?.let { failed -> withTimeoutOrNull(HERO_NEXT_SOURCE_MS) { failed.await() } }
                val failed = CompletableDeferred<Unit>()
                previous = failed
                launch {
                    val small = launch {
                        val copy = source.smallCopy() ?: return@launch
                        ambient.prepare(loader, copy)?.let { first.complete(HeroArtwork(copy, source, it)) }
                    }
                    val art = ambient.prepare(loader, source)
                    FailedArtwork.note(source, loaded = art != null)
                    if (art != null) {
                        first.complete(HeroArtwork(source, source, art))
                    } else {
                        small.join()
                        failed.complete(Unit)
                    }
                }
            }
        }
        first.complete(null)
    }
    first.await().also { race.cancel() }
}

/**
 * Makes the artwork of [titles] ready, the nearest first: small copies of all of them, which come
 * quickly, and then the artwork itself one by one, so that it does not hold up the focused title's.
 *
 * [rest] is waited for in between: decoding, blurring and handing full pictures to the GPU takes the
 * time that a row on the move needs for its frames.
 */
internal suspend fun prepareHeroArtwork(
    ambient: AmbientBackdropState,
    loader: ImageLoader,
    titles: List<HeroArtworkTarget>,
    rest: suspend () -> Unit
) {
    coroutineScope {
        titles.forEach { title ->
            title.sources.forEach { source ->
                val copy = source.smallCopy()
                if (copy != null && !ambient.isReady(copy)) launch { ambient.prepare(loader, copy) }
            }
        }
    }
    rest()
    titles.forEach { title ->
        if (title.artwork !in FailedArtwork) {
            withTimeoutOrNull(HERO_AHEAD_MS) {
                FailedArtwork.note(title.artwork, loaded = ambient.prepare(loader, title.artwork) != null)
            }
        }
    }
}
