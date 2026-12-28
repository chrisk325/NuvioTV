package com.nuvio.tv.ui.screens.detail

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.nuvio.tv.data.mediaserver.ServerCatalog
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.ui.components.LocalCinemaLandscapePosters
import com.nuvio.tv.ui.components.NuvioScrollDefaults
import com.nuvio.tv.ui.screens.home.ContinueWatchingItem
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged

/** The row or grid a title was opened from, each title once. */
@Immutable
internal class CinemaTitles(
    val titles: List<MetaPreview>,
    private val source: String?,
    val feed: CinemaFeed? = null
) {
    fun holds(id: String?): Boolean = titles.any { it.id == id }

    fun sourceOf(item: MetaPreview): String? =
        item.sourceAddonBaseUrl?.takeIf { it.isNotBlank() } ?: source?.takeIf { it.isNotBlank() }

    fun around(id: String?): CinemaNeighbours? {
        val at = titles.indexOfFirst { it.id == id }
        if (at < 0 || titles.size < 2) return null
        // As in the row itself: nothing before its first title or after its last.
        fun title(step: Int) = titles.getOrNull(at + step)
        return CinemaNeighbours(title(-2), title(-1), title(1), title(2))
    }

    /** The same row as its catalog has it now. Titles already here stay as they are, so no picture changes. */
    fun grownTo(live: List<MetaPreview>): CinemaTitles {
        val known = titles.associateBy { it.id }
        return CinemaTitles(live.openable().map { known[it.id] ?: it }, source, feed)
    }
}

/** What can be opened from a row, each title once. */
private fun List<MetaPreview>.openable() =
    filterNot { it.id.startsWith("__placeholder_") || ServerCatalog.isCollection(it.id, it.apiType) }
        .distinctBy { it.id }

/** How a row goes on while a page is open over it: its [titles] as they load, and a way to ask for [more]. */
internal class CinemaFeed(val titles: Flow<List<MetaPreview>>, val more: () -> Unit)

/** Finds the feed of a catalog on the screen that shows it. Must not hold on to anything that is redrawn. */
internal fun interface CinemaFeeds {
    fun of(catalogId: String, addonId: String, apiType: String): CinemaFeed?
}

internal val LocalCinemaFeeds = staticCompositionLocalOf<CinemaFeeds?> { null }

/** The titles either side of the one that was opened, so Left and Right can page between them. */
@Immutable
internal data class CinemaNeighbours(
    val beforePrevious: MetaPreview?,
    val previous: MetaPreview?,
    val next: MetaPreview?,
    val afterNext: MetaPreview?
)

/** The row a title was opened from. Held in memory only; a title opened another way has no neighbours. */
internal object CinemaShelf {
    private const val MAX_HELD = 32

    /** With fewer titles than this left ahead, the row is asked for more. */
    private const val AHEAD = 6

    private var current = CinemaTitles(emptyList(), null)

    /** The row each open page came from: a page opened over it brings its own. */
    private val held = LinkedHashMap<String, CinemaTitles>()

    /** True from the moment a neighbour slides in until its page has taken over. */
    var paging = false

    /** A press made during a slide, which the page that is arriving goes on with: -1, 1 or 0. */
    var queued = 0

    fun set(items: List<MetaPreview>, addonBaseUrl: String?, feed: CinemaFeed? = null) {
        current = CinemaTitles(items.openable(), addonBaseUrl, feed)
        stopPaging()
    }

    /** The row is one of Continue Watching's. */
    fun setWatching(items: List<ContinueWatchingItem>) = set(
        items.map {
            when (it) {
                is ContinueWatchingItem.InProgress -> watched(it.progress)
                is ContinueWatchingItem.NextUp -> with(it.info) { card(contentId, contentType, name, poster, backdrop, logo) }
            }
        },
        null
    )

    /** The row is made of what was watched. */
    fun setWatched(items: List<WatchProgress>) = set(items.map(::watched), null)

    private fun watched(item: WatchProgress) = with(item) {
        card(contentId, contentType, name, poster, backdrop, logo, addonBaseUrl)
    }

    private fun card(
        id: String, type: String, name: String, poster: String?, backdrop: String?, logo: String?, source: String? = null
    ) = MetaPreview(
        id = id, type = ContentType.fromString(type), rawType = type, name = name, poster = poster,
        posterShape = PosterShape.POSTER, background = backdrop, logo = logo, description = null,
        releaseInfo = null, imdbRating = null, genres = emptyList(), sourceAddonBaseUrl = source
    )

    /** The page [entry] gives way to [title] of its own row. Returns the add-on the title is from. */
    fun turnTo(entry: String, title: MetaPreview): String? {
        held[entry]?.let { current = it }
        return current.sourceOf(title)
    }

    fun stopPaging() {
        paging = false
        queued = 0
    }

    /** The title [id] as the row it was opened from lists it. */
    fun titleOf(id: String?): MetaPreview? =
        current.titles.firstOrNull { it.id == id }
            ?: held.values.firstNotNullOfOrNull { shelf -> shelf.titles.firstOrNull { it.id == id } }

    fun backdropOf(id: String?): String? = current.titles.firstOrNull { it.id == id }?.backdropUrl

    /** The titles beside [id] on the page [entry]; the page keeps them however often it is rebuilt. */
    fun around(entry: String, id: String?): CinemaNeighbours? {
        val shelf = held[entry] ?: current.takeIf { it.holds(id) } ?: return null
        held.remove(entry)
        held[entry] = shelf
        while (held.size > MAX_HELD) held.remove(held.keys.first())
        return shelf.around(id)
    }

    /** Takes in what the row of the page [entry] has become. A row that has lost [id] is left as it was. */
    fun grow(entry: String, id: String?, live: List<MetaPreview>): CinemaNeighbours? {
        val shelf = held[entry] ?: return null
        val grown = shelf.grownTo(live)
        if (grown.holds(id)) held[entry] = grown
        return held[entry]?.around(id)
    }

    /** Keeps the page [entry] up with its row as it loads, and has it load more when [id] is near its end. */
    suspend fun follow(entry: String, id: String?, onChange: (CinemaNeighbours?) -> Unit) {
        val feed = held[entry]?.feed ?: return
        var askedAt = -1
        feed.titles.distinctUntilChanged().collect { live ->
            // A card that joins during a slide would make it stutter.
            while (paging) delay(50)
            onChange(grow(entry, id, live))
            val titles = held[entry]?.titles.orEmpty()
            val left = titles.lastIndex - titles.indexOfFirst { it.id == id }
            if (left < AHEAD && askedAt != titles.size) {
                askedAt = titles.size
                feed.more()
            }
        }
    }
}

/** The titles beside [id] on the page [entry], which follow the row as it loads. */
@Composable
internal fun rememberCinemaNeighbours(entry: String, id: String?): CinemaNeighbours? {
    var neighbours by remember(entry, id) { mutableStateOf(CinemaShelf.around(entry, id)) }
    LaunchedEffect(entry, id) { CinemaShelf.follow(entry, id) { neighbours = it } }
    return neighbours
}

/** The details page looks the same in every home layout: a card between its neighbours. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CinemaDetailLook(content: @Composable () -> Unit) {
    val landscape = LocalCinemaLandscapePosters.current ||
        com.nuvio.tv.ui.components.LocalLandscapePosterMode.current
    CompositionLocalProvider(
        LocalCinemaStyle provides true,
        LocalBringIntoViewSpec provides NuvioScrollDefaults.cinemaScrollSpec,
        com.nuvio.tv.ui.components.LocalLandscapePosterMode provides false,
        LocalCinemaLandscapePosters provides landscape,
        content = content
    )
}
