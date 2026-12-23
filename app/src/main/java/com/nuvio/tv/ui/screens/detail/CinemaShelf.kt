package com.nuvio.tv.ui.screens.detail

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import com.nuvio.tv.data.mediaserver.ServerCatalog
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.ui.components.LocalCinemaLandscapePosters
import com.nuvio.tv.ui.components.NuvioScrollDefaults
import com.nuvio.tv.ui.screens.home.ContinueWatchingItem
import com.nuvio.tv.ui.theme.LocalCinemaStyle

/** The row or grid a title was opened from, each title once. */
@Immutable
internal class CinemaTitles(val titles: List<MetaPreview>, private val source: String?) {
    fun holds(id: String?): Boolean = titles.any { it.id == id }

    fun sourceOf(item: MetaPreview): String? =
        item.sourceAddonBaseUrl?.takeIf { it.isNotBlank() } ?: source?.takeIf { it.isNotBlank() }

    fun around(id: String?): CinemaNeighbours? {
        val at = titles.indexOfFirst { it.id == id }
        if (at < 0 || titles.size < 2) return null
        fun title(step: Int) = neighbourIndex(at, step, titles.size)?.let(titles::get)
        return CinemaNeighbours(title(-2), title(-1), title(1), title(2), this)
    }
}

/** The place [step] along from [at]. It goes round at the ends when there are more than two titles. */
internal fun neighbourIndex(at: Int, step: Int, size: Int): Int? {
    val target = at + step
    return if (target in 0 until size) target else if (size > 2) target.mod(size) else null
}

/** The titles either side of the one that was opened, so Left and Right can page between them. */
@Immutable
internal class CinemaNeighbours(
    val beforePrevious: MetaPreview?,
    val previous: MetaPreview?,
    val next: MetaPreview?,
    val afterNext: MetaPreview?,
    val shelf: CinemaTitles
)

/** The row a title was opened from. Held in memory only; a title opened another way has no neighbours. */
internal object CinemaShelf {
    private const val MAX_HELD = 32

    private var current = CinemaTitles(emptyList(), null)

    /** The row each open page came from: a page opened over it brings its own. */
    private val held = LinkedHashMap<String, CinemaTitles>()

    /** True from the moment a neighbour slides in until its page has taken over. */
    var paging = false

    /** A press made during a slide, which the page that is arriving goes on with: -1, 1 or 0. */
    var queued = 0

    fun set(items: List<MetaPreview>, addonBaseUrl: String?) {
        val titles = items
            .filterNot { it.id.startsWith("__placeholder_") || ServerCatalog.isCollection(it.id, it.apiType) }
            .distinctBy { it.id }
        use(CinemaTitles(titles, addonBaseUrl))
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

    /** [shelf] is the row of the page about to open. */
    fun use(shelf: CinemaTitles) {
        current = shelf
    }

    fun stopPaging() {
        paging = false
        queued = 0
    }

    fun backdropOf(id: String?): String? = current.titles.firstOrNull { it.id == id }?.backdropUrl

    /** The titles beside [id] on the page [entry]; the page keeps them however often it is rebuilt. */
    fun around(entry: String, id: String?): CinemaNeighbours? {
        val shelf = held[entry] ?: current.takeIf { it.holds(id) } ?: return null
        held.remove(entry)
        held[entry] = shelf
        while (held.size > MAX_HELD) held.remove(held.keys.first())
        return shelf.around(id)
    }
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
