package com.nuvio.tv.core.aiometadata

import kotlinx.serialization.Serializable

/**
 * Settings of the built-in AIOMetadata engine: an on-device port of the AIOMetadata Stremio
 * addon (github.com/cedya77/aiometadata), so nothing has to be self-hosted. Field names and
 * defaults follow AIOMetadata's own configuration where the feature exists on both.
 */
@Serializable
data class AioMetadataSettings(
    val enabled: Boolean = false,
    /** Where the built-in addon sits among the installed addons when the app looks up metadata. */
    val placement: AioPlacement = AioPlacement.PRIMARY,
    /**
     * Makes AIOMetadata the app-wide source while it is on: first for every meta lookup whatever
     * [placement] says, not overridden by TMDB enrichment, and its artwork used for posters from
     * any catalog.
     */
    val useEverywhere: Boolean = true,

    // General
    /** TMDB style language tag, e.g. "en-US" or "de-DE". */
    val language: String = "en-US",
    val includeAdult: Boolean = false,
    /** Hides episode stills (spoilers): unaired and aired episodes show the series background. */
    val blurThumbs: Boolean = false,
    /** Prefixes catalog names with "AIOMetadata - ". */
    val showPrefix: Boolean = false,
    /** Adds "[Meta provided by X]" to descriptions. */
    val showMetaProviderAttribution: Boolean = false,
    val castCount: Int = 10,
    /** Shows the age rating at the front of the description. */
    val displayAgeRating: Boolean = false,
    /** Country whose certification is shown; blank follows the language's region, then US. */
    val contentRatingCountry: String = "",
    /** Parental cap: titles rated above it are left out of catalogs and search. */
    val ageRating: AioAgeRating = AioAgeRating.NONE,
    /** Safe-for-work anime results (Jikan's sfw filter). */
    val sfw: Boolean = false,
    val hideUnreleasedDigital: Boolean = false,
    val hideUnreleasedShows: Boolean = false,

    // Providers
    val movieProvider: AioMovieProvider = AioMovieProvider.TMDB,
    val seriesProvider: AioSeriesProvider = AioSeriesProvider.TMDB,
    val animeProvider: AioAnimeProvider = AioAnimeProvider.MAL,
    /** The id stream addons get for anime episodes. */
    val animeIdProvider: AioAnimeIdProvider = AioAnimeIdProvider.IMDB,
    /** Uses the anime provider for IMDb/TMDB/TVDB titles that are known anime. */
    val forceAnimeForDetectedImdb: Boolean = false,
    val tvdbSeasonType: AioTvdbSeasonType = AioTvdbSeasonType.DEFAULT,
    val malSkipFiller: Boolean = false,
    val malSkipRecap: Boolean = false,
    /** With [malSkipFiller], also leaves out episodes that mix canon with filler. */
    val malSkipMixedFiller: Boolean = false,
    /** Puts [Filler], [Mixed] or [Recap] in front of those episodes' titles. */
    val malMarkEpisodes: Boolean = false,
    /** Anime catalogs and search give series their IMDb id when there is one. */
    val animeUseImdbIdForCatalogAndSearch: Boolean = false,
    val animeEpisodeDates: AioAnimeEpisodeDates = AioAnimeEpisodeDates.PROVIDER,
    /** Numbers TVDB's year seasons 1, 2, 3… instead of S2014, S2015…. */
    val tvdbNormalizeYearSeasons: Boolean = true,
    /** Per show (keyed by TVDB id): its own episode order. */
    val tvdbEpisodeOrders: Map<String, AioTvdbSeasonType> = emptyMap(),
    /** Per show (keyed by TVDB id): its own season numbering. */
    val tvdbShowSeasonNumbering: Map<String, AioSeasonNumbering> = emptyMap(),
    /** Display names of the shows above, as TVDB gave them when they were added. */
    val tvdbShowNames: Map<String, String> = emptyMap(),
    val trailerProvider: AioTrailerProvider = AioTrailerProvider.PROVIDER,
    /** Manifest URL of the trailer addon used with [AioTrailerProvider.ADDON]. */
    val trailerAddonUrl: String = "",
    /** Looks a title's IMDb id up on IMDb when TMDB has none. */
    val tmdbScrapeImdb: Boolean = false,
    /** Cast names from TMDB's English credits when the language is another one. */
    val tmdbForceLatinCastNames: Boolean = false,

    // Artwork, per content type and kind
    val movieArt: AioArtChoice = AioArtChoice(),
    val seriesArt: AioArtChoice = AioArtChoice(),
    val animeArt: AioArtChoice = AioArtChoice(
        poster = AioArtSource.META,
        background = AioArtSource.IMDB,
        logo = AioArtSource.IMDB,
    ),
    val englishArtOnly: Boolean = false,
    val originalLangFallback: Boolean = false,
    val posterRatingProvider: AioPosterRatingProvider = AioPosterRatingProvider.NONE,
    val customPosterUrlPattern: String = "",
    val customBackgroundUrlPattern: String = "",
    val customLandscapeUrlPattern: String = "",
    val customLogoUrlPattern: String = "",
    val customThumbnailUrlPattern: String = "",

    // Keys
    /** Blank uses the app's built-in TMDB key. */
    val tmdbApiKey: String = "",
    val tvdbApiKey: String = "",
    val fanartApiKey: String = "",
    val rpdbApiKey: String = "",
    val topPosterApiKey: String = "",
    val mdblistApiKey: String = "",
    val geminiApiKey: String = "",
    /**
     * Address of a self-hosted LumiereDB (AIOMetadata's LUMIERE_API_BASE). Blank hides the
     * LumiereDB catalogs, as AIOMetadata does when it is not set.
     */
    val lumiereApiBase: String = "",

    // Search
    val searchEnabled: Boolean = true,
    val movieSearch: AioSearchProvider = AioSearchProvider.TMDB,
    val seriesSearch: AioSearchProvider = AioSearchProvider.TMDB,
    /** Provider of the anime series search. */
    val animeSearch: AioAnimeSearchProvider = AioAnimeSearchProvider.MAL,
    /**
     * Provider of the anime movie search; until chosen it follows [animeSearch], so settings
     * saved before the split keep their provider for both.
     */
    val animeMovieSearch: AioAnimeSearchProvider? = null,
    val peopleSearch: Boolean = false,
    val peopleSearchProvider: AioPeopleSearchProvider = AioPeopleSearchProvider.TMDB,
    /** Gemini turns a described plot or mood into titles; needs a Gemini key. */
    val aiSearch: Boolean = false,
    val aiModel: String = "gemini-2.5-flash",

    // Catalogs
    /**
     * Keys of [AioCatalogDefinition]s, `id:type`, shown on Home as well as in Discover. The other
     * catalogs are only shown in Discover.
     */
    val enabledCatalogs: Set<String> = AioCatalogs.defaultEnabledKeys,
    /** Streaming service ids (AIOMetadata's, e.g. "nfx") whose movie and series catalogs are on. */
    val streamingServices: List<String> = emptyList(),
    /** Those of [streamingServices] whose catalogs are only shown in Discover, not on Home. */
    val discoverOnlyStreaming: Set<String> = emptySet(),
    /** Lists the user added as catalogs. */
    val customLists: List<AioCustomList> = emptyList(),
    /**
     * Names the user gave catalogs, by [AioCatalogs.nameKey] (`id:type`). A catalog without one
     * keeps its own name.
     */
    val catalogNames: Map<String, String> = emptyMap(),
    /**
     * After how many hours the built-in catalogs are fetched again on their own (AIOMetadata's
     * catalog cache lifetime). Replaces the app's general metadata refresh interval for them.
     */
    val catalogRefreshHours: Int = AioCatalogs.DEFAULT_REFRESH_HOURS,
) {
    /** AIOMetadata's anime_movie search provider. */
    val animeMovieSearchProvider: AioAnimeSearchProvider get() = animeMovieSearch ?: animeSearch

    /** Kept for older stored settings and the simple UI. */
    val animeMetadata: Boolean get() = animeProvider != AioAnimeProvider.OFF

    fun artFor(kind: AioContentKind): AioArtChoice = when (kind) {
        AioContentKind.MOVIE -> movieArt
        AioContentKind.SERIES -> seriesArt
        AioContentKind.ANIME -> animeArt
    }
}

@Serializable
enum class AioPlacement { PRIMARY, FALLBACK }

@Serializable
enum class AioMovieProvider { TMDB, TVDB, IMDB }

@Serializable
enum class AioSeriesProvider { TMDB, TVDB, TVMAZE, IMDB }

@Serializable
enum class AioAnimeProvider { MAL, KITSU, TMDB, TVDB, IMDB, OFF }

@Serializable
enum class AioAnimeIdProvider {
    IMDB, KITSU, MAL,

    /** Keeps the kind of id the title was asked for: IMDb for tt…, Kitsu for kitsu:…, MAL for mal:…. */
    RETAIN;

    /** The provider to use for a title asked for by [requestedId]. */
    fun resolveFor(requestedId: String): AioAnimeIdProvider = when {
        this != RETAIN -> this
        requestedId.startsWith("mal:") -> MAL
        requestedId.startsWith("kitsu:") -> KITSU
        else -> IMDB
    }
}

@Serializable
enum class AioTvdbSeasonType(val apiValue: String) {
    DEFAULT("default"),
    OFFICIAL("official"),
    DVD("dvd"),
    ABSOLUTE("absolute"),
    ALTERNATE("alternate"),
    REGIONAL("regional"),
    ALTERNATE_TWO("alttwo"),
    ALTERNATE_DVD("altdvd"),
    ;

    /** TVDB's episodes endpoint answers these orders with no episodes; only their seasons hold them. */
    val readsBySeason: Boolean get() = this == ALTERNATE_TWO || this == ALTERNATE_DVD
}

/** How TVDB's year-numbered seasons (S2014…) are numbered. */
@Serializable
enum class AioSeasonNumbering { SEQUENTIAL, YEARS }

/** Where a title's trailer comes from. */
@Serializable
enum class AioTrailerProvider { PROVIDER, ADDON }

/** When an anime episode counts as out. */
@Serializable
enum class AioAnimeEpisodeDates { PROVIDER, EARLIEST, DUB }

/** Where one kind of artwork comes from. META keeps the metadata provider's own. */
@Serializable
enum class AioArtSource { META, TMDB, TVDB, FANART, IMDB, MAL, ANILIST, KITSU }

@Serializable
data class AioArtChoice(
    val poster: AioArtSource = AioArtSource.META,
    val background: AioArtSource = AioArtSource.META,
    val logo: AioArtSource = AioArtSource.META,
)

@Serializable
enum class AioPosterRatingProvider { NONE, RPDB, TOP, CUSTOM }

@Serializable
enum class AioSearchProvider { TMDB, TVDB, TVMAZE, IMDB, LUMIERE }

/** Who answers people search: TMDB, or a LumiereDB given in [AioMetadataSettings.lumiereApiBase]. */
@Serializable
enum class AioPeopleSearchProvider { TMDB, LUMIERE }

@Serializable
enum class AioAnimeSearchProvider { MAL, KITSU, SIMKL }

@Serializable
enum class AioAgeRating(val label: String, val usMovieCert: String?, val rank: Int) {
    NONE("None", null, Int.MAX_VALUE),
    G("G", "G", 0),
    PG("PG", "PG", 1),
    PG13("PG-13", "PG-13", 2),
    R("R", "R", 3),
    NC17("NC-17", "NC-17", 4),
}

enum class AioContentKind { MOVIE, SERIES, ANIME }

@Serializable
enum class AioListSource { MDBLIST, TMDB, TRAKT, LETTERBOXD }

/** A list the user added as a catalog. [reference] is the list's URL or id as typed. */
@Serializable
data class AioCustomList(
    val id: String,
    val source: AioListSource,
    val reference: String,
    val name: String,
    /** "movie", "series" or "all": an MDBList or Trakt list can hold both. */
    val type: String = "all",
    val enabled: Boolean = true,
    /** False for a list that is only shown in Discover. */
    val showInHome: Boolean = true,
) {
    val place: AioCatalogPlace
        get() = when {
            !enabled -> AioCatalogPlace.OFF
            showInHome -> AioCatalogPlace.HOME
            else -> AioCatalogPlace.DISCOVER
        }
}

/** Where a streaming service's or custom list's catalogs show. HOME ones are in Discover too. */
enum class AioCatalogPlace { HOME, DISCOVER, OFF }

fun AioMetadataSettings.streamingPlace(serviceId: String): AioCatalogPlace = when (serviceId) {
    !in streamingServices -> AioCatalogPlace.OFF
    in discoverOnlyStreaming -> AioCatalogPlace.DISCOVER
    else -> AioCatalogPlace.HOME
}

/** One catalog the built-in addon can offer. */
data class AioCatalogDefinition(
    val id: String,
    val type: String,
    val name: String,
    val defaultEnabled: Boolean,
    /** Values a client can pick in the catalog's `genre` extra; null when it has none. */
    val genreKind: AioGenreKind? = null,
    val supportsSkip: Boolean = true,
    val needsKey: AioKeyKind? = null,
) {
    val key: String get() = "$id:$type"
}

enum class AioGenreKind { TMDB_GENRE, YEAR, LANGUAGE, COUNTRY, TRENDING_WINDOW, TVDB_GENRE, MAL_GENRE, MAL_STUDIO, WEEKDAY, MAL_SEASON, LUMIERE_GENRE }

enum class AioKeyKind { TVDB, LUMIERE }

/** Whether the key or address a catalog needs is set. */
fun AioMetadataSettings.hasKeyFor(kind: AioKeyKind?): Boolean = when (kind) {
    null -> true
    AioKeyKind.TVDB -> tvdbApiKey.isNotBlank()
    AioKeyKind.LUMIERE -> lumiereApiBase.isNotBlank()
}

object AioCatalogs {
    const val SEARCH = "aiom.search"
    const val SEARCH_ANIME = "aiom.search.anime"
    const val SEARCH_ANIME_MOVIE = "aiom.search.anime.movie"

    /** The key a catalog's custom name is kept under in [AioMetadataSettings.catalogNames]. */
    fun nameKey(id: String, type: String): String = "$id:$type"

    /** The longest catalog name kept. */
    const val MAX_NAME_LENGTH = 80

    /** AIOMetadata's default catalog cache lifetime (CATALOG_TTL): a day. */
    const val DEFAULT_REFRESH_HOURS = 24

    /** Choices for [AioMetadataSettings.catalogRefreshHours]. */
    val refreshHourOptions = listOf(1, 2, 3, 6, 12, 24, 48, 72, 168)
    const val SEARCH_PEOPLE = "aiom.search.people"
    const val SEARCH_AI = "aiom.search.ai"

    val all: List<AioCatalogDefinition> = listOf(
        AioCatalogDefinition("tmdb.top", "movie", "TMDB Popular", true, AioGenreKind.TMDB_GENRE),
        AioCatalogDefinition("tmdb.top", "series", "TMDB Popular", true, AioGenreKind.TMDB_GENRE),
        AioCatalogDefinition("tmdb.trending", "movie", "TMDB Trending", true, AioGenreKind.TRENDING_WINDOW),
        AioCatalogDefinition("tmdb.trending", "series", "TMDB Trending", true, AioGenreKind.TRENDING_WINDOW),
        AioCatalogDefinition("tmdb.top_rated", "movie", "TMDB Top Rated", true, AioGenreKind.TMDB_GENRE),
        AioCatalogDefinition("tmdb.top_rated", "series", "TMDB Top Rated", true, AioGenreKind.TMDB_GENRE),
        AioCatalogDefinition("tmdb.airing_today", "series", "TMDB Airing Today", true, AioGenreKind.COUNTRY),
        AioCatalogDefinition("tmdb.year", "movie", "TMDB By Year", true, AioGenreKind.YEAR),
        AioCatalogDefinition("tmdb.year", "series", "TMDB By Year", true, AioGenreKind.YEAR),
        AioCatalogDefinition("tmdb.language", "movie", "TMDB By Language", true, AioGenreKind.LANGUAGE),
        AioCatalogDefinition("tmdb.language", "series", "TMDB By Language", true, AioGenreKind.LANGUAGE),
        AioCatalogDefinition("tvdb.trending", "movie", "TVDB Trending", true, AioGenreKind.TVDB_GENRE, needsKey = AioKeyKind.TVDB),
        AioCatalogDefinition("tvdb.trending", "series", "TVDB Trending", true, AioGenreKind.TVDB_GENRE, needsKey = AioKeyKind.TVDB),
        AioCatalogDefinition("tvdb.genres", "movie", "TVDB Genres", true, AioGenreKind.TVDB_GENRE, needsKey = AioKeyKind.TVDB),
        AioCatalogDefinition("tvdb.genres", "series", "TVDB Genres", true, AioGenreKind.TVDB_GENRE, needsKey = AioKeyKind.TVDB),
        AioCatalogDefinition("tvdb.collections", "movie", "TVDB Collections", true, needsKey = AioKeyKind.TVDB),
        AioCatalogDefinition("tvmaze.schedule", "series", "TVmaze Daily Schedule", true, AioGenreKind.COUNTRY),
        AioCatalogDefinition("lumiere.popular", "movie", "LumiereDB Popular", true, AioGenreKind.LUMIERE_GENRE, needsKey = AioKeyKind.LUMIERE),
        AioCatalogDefinition("lumiere.popular", "series", "LumiereDB Popular", true, AioGenreKind.LUMIERE_GENRE, needsKey = AioKeyKind.LUMIERE),
        AioCatalogDefinition("lumiere.trending", "movie", "LumiereDB Trending", true, AioGenreKind.LUMIERE_GENRE, needsKey = AioKeyKind.LUMIERE),
        AioCatalogDefinition("lumiere.trending", "series", "LumiereDB Trending", true, AioGenreKind.LUMIERE_GENRE, needsKey = AioKeyKind.LUMIERE),
        AioCatalogDefinition("mal.airing", "anime", "MAL Airing Now", true),
        AioCatalogDefinition("mal.upcoming", "anime", "MAL Upcoming Season", false),
        AioCatalogDefinition("mal.schedule", "anime", "MAL Airing Schedule", true, AioGenreKind.WEEKDAY),
        AioCatalogDefinition("mal.seasons", "anime", "MAL Seasons", true, AioGenreKind.MAL_SEASON),
        AioCatalogDefinition("mal.80sDecade", "anime", "MAL Best of 80s", false, AioGenreKind.MAL_GENRE),
        AioCatalogDefinition("mal.90sDecade", "anime", "MAL Best of 90s", false, AioGenreKind.MAL_GENRE),
        AioCatalogDefinition("mal.00sDecade", "anime", "MAL Best of 2000s", false, AioGenreKind.MAL_GENRE),
        AioCatalogDefinition("mal.10sDecade", "anime", "MAL Best of 2010s", false, AioGenreKind.MAL_GENRE),
        AioCatalogDefinition("mal.20sDecade", "anime", "MAL Best of 2020s", false, AioGenreKind.MAL_GENRE),
        AioCatalogDefinition("mal.genres", "anime", "MAL Genres", true, AioGenreKind.MAL_GENRE),
        AioCatalogDefinition("mal.studios", "anime", "MAL By Studio", true, AioGenreKind.MAL_STUDIO),
        AioCatalogDefinition("mal.top_movies", "anime", "MAL Top Movies", false),
        AioCatalogDefinition("mal.top_series", "anime", "MAL Top Series", false),
        AioCatalogDefinition("mal.most_favorites", "anime", "MAL Most Favorites", false),
        AioCatalogDefinition("mal.most_popular", "anime", "MAL Most Popular", false),
        AioCatalogDefinition("mal.top_anime", "anime", "MAL Top Anime", true),
        AioCatalogDefinition("mal.season_top", "anime", "MAL Top Rated This Week", false),
        AioCatalogDefinition("mal.season_top_new", "anime", "MAL Top New This Week", false),
    )

    val defaultEnabledKeys: Set<String> = all.filter { it.defaultEnabled }.mapTo(linkedSetOf()) { it.key }

    fun definition(id: String, type: String): AioCatalogDefinition? = all.firstOrNull { it.id == id && it.type == type }
}

/** The episode order for one show: its own when set, otherwise the general one. */
fun AioMetadataSettings.episodeOrderFor(tvdbId: Int): AioTvdbSeasonType =
    tvdbEpisodeOrders[tvdbId.toString()] ?: tvdbSeasonType

/** The season numbering for one show: its own when set, otherwise the general one. */
fun AioMetadataSettings.seasonNumberingFor(tvdbId: Int): AioSeasonNumbering =
    tvdbShowSeasonNumbering[tvdbId.toString()]
        ?: if (tvdbNormalizeYearSeasons) AioSeasonNumbering.SEQUENTIAL else AioSeasonNumbering.YEARS
