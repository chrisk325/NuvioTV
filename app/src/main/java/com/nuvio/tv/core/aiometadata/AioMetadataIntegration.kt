package com.nuvio.tv.core.aiometadata

import androidx.compose.runtime.collectAsState
import com.nuvio.tv.core.poster.AddonArtwork
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.core.util.parseEpisodeReleaseLocalDate
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaNextEpisode
import com.nuvio.tv.domain.model.PosterShape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * How the rest of the app defers to the built-in AIOMetadata engine. While it is on with
 * "use everywhere", every metadata lookup asks it first, its results are taken as they are, and
 * its artwork replaces the posters other catalogs carry.
 */
object AioMetadataIntegration {
    /** Whether AIOMetadata is the app-wide metadata and artwork source right now. */
    fun isActive(): Boolean {
        val settings = AioMetadataRepository.snapshot()
        return settings.enabled && settings.useEverywhere
    }

    /** [isActive], following changes to the settings. */
    val activeFlow: Flow<Boolean>
        get() = AioMetadataRepository.settings
            .map { it.enabled && it.useEverywhere }
            .distinctUntilChanged()

    /** Whether the built-in addon is placed before the installed ones. */
    fun isPrimary(settings: AioMetadataSettings = AioMetadataRepository.settings.value): Boolean =
        settings.useEverywhere || settings.placement == AioPlacement.PRIMARY

    fun isBuiltIn(addon: Addon?): Boolean = addon != null && AioMetadataAddon.isBuiltInUrl(addon.baseUrl)

    /** Whether [catalog] is a built-in catalog the user keeps off Home and only in Discover. */
    fun isDiscoverOnly(addon: Addon, catalog: CatalogDescriptor): Boolean =
        catalog.hasExplicitShowInHome && !catalog.showInHome && isBuiltIn(addon)

    fun isBuiltInUrl(url: String?): Boolean = url != null && AioMetadataAddon.isBuiltInUrl(url)

    /** The built-in addon's current base URL, or null while it is off. */
    fun builtInBaseUrl(): String? = AioMetadataRepository.addon.value?.baseUrl

    /** Whether the engine can answer a meta request for [id] (by its id prefix). */
    fun handlesMetaId(id: String): Boolean {
        val settings = AioMetadataRepository.snapshot()
        if (!settings.enabled) return false
        return AioMetadataAddon.metaIdPrefixes(settings).any { prefix -> id.startsWith(prefix, ignoreCase = true) }
    }

    /**
     * Whether posters from a catalog served by [sourceAddonBaseUrl] should take AIOMetadata's
     * artwork: everything but its own catalogs, which carry its art already.
     */
    fun takesAioArtwork(sourceAddonBaseUrl: String?): Boolean = !isBuiltInUrl(sourceAddonBaseUrl)

    private val artworkCache = LinkedHashMap<String, AddonArtwork>()

    fun clearCaches() {
        synchronized(artworkCache) { artworkCache.clear() }
    }

    /**
     * The artwork AIOMetadata picks for a title, without building its episode list. Returns null
     * when the engine has nothing for it.
     */
    suspend fun artwork(type: String, id: String): AddonArtwork? {
        val settings = AioMetadataRepository.snapshot()
        if (!settings.enabled) return null
        if (!handlesMetaId(id)) return null
        val engineType = when (type.trim().lowercase()) {
            "tv", "show", "shows", "series" -> "series"
            else -> type.trim().lowercase()
        }
        val key = "${AioMetadataAddon.manifestUrl(settings)}|$engineType|$id"
        synchronized(artworkCache) { artworkCache[key] }?.let { return it }
        val meta = try {
            AioMetaEngine.meta(settings, engineType, id, includeVideos = false)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            InAppLogger.warn("AIOMetadata", "artwork $engineType/$id failed: ${InAppLogger.throwableSummary(error)}")
            null
        } ?: return null
        val artwork = meta.toArtwork()
        if (artwork.hasArtwork) {
            synchronized(artworkCache) {
                artworkCache[key] = artwork
                while (artworkCache.size > ARTWORK_CACHE_SIZE) artworkCache.remove(artworkCache.keys.first())
            }
        }
        return artwork.takeIf { it.hasArtwork || it.background != null || it.logo != null }
    }

    /**
     * Fills what the details screen needs and the provider AIOMetadata picked may leave out: a
     * poster for each season and the TMDB id of each cast member, which opens their page. What the
     * meta already has is kept; the rest comes from TMDB, asked with AIOMetadata's own key.
     */
    suspend fun fillDetailGaps(meta: Meta, fallbackId: String): Meta {
        val settings = AioMetadataRepository.snapshot()
        if (!settings.enabled) return meta
        val isMovie = meta.apiType.equals("movie", ignoreCase = true)
        val seasons = if (isMovie) emptyList() else meta.videos.mapNotNull { it.season }.distinct()
        val postered = meta.videos.filter { !it.seasonPoster.isNullOrBlank() }.mapNotNull { it.season }.toSet() +
            meta.seasonPosters.filterValues { it.isNotBlank() }.keys
        val needsPosters = seasons.size > 1 && seasons.any { it !in postered }
        val needsCastIds = meta.castMembers.any { it.tmdbId == null }
        val needsCrewPhotos = meta.castMembers.any { isCrewCredit(it.character) && it.photo.isNullOrBlank() }
        val needsTagline = meta.tagline.isNullOrBlank()
        val needsReleaseDate = parseEpisodeReleaseLocalDate(meta.released) == null
        val needsNextEpisode = !isMovie && meta.nextEpisodeToAir == null
        // TVDB and some anime metas carry no age rating; TMDB's fills it for the details screen.
        val needsAgeRating = meta.ageRating.isNullOrBlank()
        val needsStatus = meta.status.isNullOrBlank()
        val needsBoxOffice = isMovie && (meta.budget == null || meta.revenue == null)
        if (!needsPosters && !needsCastIds && !needsCrewPhotos && !needsTagline && !needsReleaseDate &&
            !needsNextEpisode && !needsAgeRating && !needsStatus && !needsBoxOffice
        ) {
            return meta
        }
        return try {
            val tmdbId = listOfNotNull(meta.id, meta.imdbId, fallbackId).distinct().firstNotNullOfOrNull { id ->
                try {
                    AioMetaEngine.tmdbIdFor(settings, isMovie, id)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Throwable) {
                    null
                }
            } ?: return meta
            val details = AioHttp.tmdb(
                settings,
                if (isMovie) "/movie/$tmdbId" else "/tv/$tmdbId",
                mapOf(
                    "append_to_response" to when {
                        !needsAgeRating -> "credits"
                        isMovie -> "credits,release_dates"
                        else -> "credits,content_ratings"
                    },
                ),
            )
            var updated = meta
            if (needsPosters) {
                val posters = details.objects("seasons").mapNotNull { season ->
                    val number = season.int("season_number") ?: return@mapNotNull null
                    season.str("poster_path")?.let { number to tmdbImage(it, "w500") }
                }.toMap()
                updated = updated.copy(seasonPosters = posters + meta.seasonPosters.filterValues { it.isNotBlank() })
            }
            if (needsAgeRating) {
                AioMetaEngine.tmdbCertification(settings, details, isMovie)
                    ?.let { updated = updated.copy(ageRating = it) }
            }
            if (needsTagline) {
                details.str("tagline")?.trim()?.takeIf { it.isNotBlank() }?.let { updated = updated.copy(tagline = it) }
            }
            if (needsReleaseDate) {
                (details.str("release_date") ?: details.str("first_air_date"))
                    ?.trim()?.takeIf { it.isNotBlank() }
                    ?.let { updated = updated.copy(released = it) }
            }
            if (needsStatus) {
                details.str("status")?.trim()?.takeIf { it.isNotBlank() }?.let { updated = updated.copy(status = it) }
            }
            if (needsBoxOffice) {
                updated = updated.copy(
                    budget = updated.budget ?: details.long("budget")?.takeIf { it > 0L },
                    revenue = updated.revenue ?: details.long("revenue")?.takeIf { it > 0L },
                )
            }
            if (needsNextEpisode) {
                details.obj("next_episode_to_air")?.let { next ->
                    val season = next.int("season_number")
                    val episode = next.int("episode_number")
                    val airDate = next.str("air_date")?.trim()?.takeIf { it.isNotBlank() }
                    if (season != null && episode != null && airDate != null) {
                        updated = updated.copy(
                            nextEpisodeToAir = MetaNextEpisode(
                                season = season,
                                episode = episode,
                                airDate = airDate,
                                title = next.str("name")?.trim()?.takeIf { it.isNotBlank() },
                            ),
                        )
                    }
                }
            }
            if (needsCrewPhotos) {
                val crewByName = (details.obj("credits")?.objects("crew").orEmpty() + details.objects("created_by"))
                    .mapNotNull { person ->
                        val name = person.str("name")?.trim()?.lowercase() ?: return@mapNotNull null
                        if (person.str("profile_path").isNullOrBlank()) return@mapNotNull null
                        name to person
                    }
                    .reversed()
                    .toMap()
                updated = updated.copy(
                    castMembers = updated.castMembers.map { member ->
                        if (!isCrewCredit(member.character) || !member.photo.isNullOrBlank()) return@map member
                        val match = crewByName[member.name.trim().lowercase()] ?: return@map member
                        member.copy(
                            tmdbId = member.tmdbId ?: match.int("id")?.takeIf { it > 0 },
                            photo = match.str("profile_path")?.let { tmdbImage(it, "w500") },
                        )
                    },
                )
            }
            if (needsCastIds) {
                val credits = details.obj("credits")
                val people = credits?.objects("cast").orEmpty() + credits?.objects("crew").orEmpty()
                val idsByName = people.flatMap { person ->
                    val id = person.int("id")?.takeIf { it > 0 } ?: return@flatMap emptyList<Pair<String, Int>>()
                    listOfNotNull(person.str("name"), person.str("original_name")).map { it.trim().lowercase() to id }
                }.reversed().toMap()
                updated = updated.copy(
                    castMembers = updated.castMembers.map { member ->
                        if (member.tmdbId != null) member
                        else idsByName[member.name.trim().lowercase()]?.let { member.copy(tmdbId = it) } ?: member
                    },
                )
            }
            updated
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            InAppLogger.warn("AIOMetadata", "detail gaps for ${meta.id} failed: ${InAppLogger.throwableSummary(error)}")
            meta
        }
    }

    private fun isCrewCredit(role: String?): Boolean =
        role?.trim()?.lowercase() in setOf("creator", "director", "writer")

    private fun JsonObject.toArtwork(): AddonArtwork {
        fun field(name: String): String? =
            (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
        return AddonArtwork(
            poster = field("poster"),
            posterShape = PosterShape.fromString(field("posterShape")),
            landscapePoster = field("landscapePoster"),
            background = field("background"),
            logo = field("logo"),
        )
    }

    private const val ARTWORK_CACHE_SIZE = 600
}

/** The id metadata addons look a title up by: IMDb first, then TMDB, then TVDB. */
fun metadataLookupId(imdb: String?, tmdb: String?, tvdb: String?): String? =
    imdb?.trim()?.takeIf { it.startsWith("tt") }
        ?: tmdb?.trim()?.takeIf { it.isNotBlank() }?.let { "tmdb:$it" }
        ?: tvdb?.trim()?.takeIf { it.isNotBlank() }?.let { "tvdb:$it" }

/** [metadataLookupId] for a media server title's external ids. */
fun com.nuvio.tv.core.tracking.TrackingExternalIds.metadataLookupId(): String? =
    metadataLookupId(imdb, tmdb?.toString(), tvdb)

/** Whether AIOMetadata is on and used everywhere, following changes to its settings. */
@androidx.compose.runtime.Composable
fun rememberAioMetadataEverywhere(): Boolean {
    val flow = androidx.compose.runtime.remember {
        AioMetadataRepository.ensureLoaded()
        AioMetadataRepository.settings
    }
    val settings = flow.collectAsState().value
    return settings.enabled && settings.useEverywhere
}
