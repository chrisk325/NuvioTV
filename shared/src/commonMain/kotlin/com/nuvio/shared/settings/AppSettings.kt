package com.nuvio.shared.settings

import com.nuvio.shared.storage.KeyValueStore
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * User settings as plain read/write properties (Swift sees `var`s). Defaults follow the Android
 * PlayerSettingsDataStore / SubtitleStyleSettings where an equivalent exists.
 */
class AppSettings(private val store: KeyValueStore) {

    private val listJson = Json { ignoreUnknownKeys = true }

    private fun str(key: String, default: String) = store.getString(key) ?: default
    private fun bool(key: String, default: Boolean) = store.getString(key)?.toBooleanStrictOrNull() ?: default
    private fun int(key: String, default: Int) = store.getString(key)?.toIntOrNull() ?: default
    private fun put(key: String, value: Any?) = store.putString(key, value?.toString())
    private fun list(key: String): List<String> = store.getString(key)?.let {
        runCatching { listJson.decodeFromString(ListSerializer(String.serializer()), it) }.getOrNull()
    }.orEmpty()
    private fun putList(key: String, value: List<String>) =
        store.putString(key, listJson.encodeToString(ListSerializer(String.serializer()), value))

    // --- Player ---------------------------------------------------------------------------

    /**
     * "mpv" (default: MKV, libass, every codec), "aether" (AetherEngine: Apple's own decoders and
     * HDR / Dolby Vision path, FFmpeg for the rest), "avplayer" (Apple's player, HLS/MP4 only), or
     * an external app ("infuse", "vlc").
     */
    var playerEngine: String
        get() = str("player.engine", ENGINE_MPV)
        set(value) = put("player.engine", value)

    // --- AetherEngine (only used while playerEngine is "aether") ------------------------------

    /**
     * TrueHD Atmos / DTS:X with heights rendered into this speaker layout ("5.1.2", "5.1.4",
     * "7.1.2", "7.1.4", "9.1.6"), or "off" for the lossless 7.1 channel bridge.
     */
    var aetherObjectAudio: String
        get() = str("aether.objectAudio", "off").takeIf { it in AETHER_OBJECT_AUDIO } ?: "off"
        set(value) = put("aether.objectAudio", value.takeIf { it in AETHER_OBJECT_AUDIO } ?: "off")

    /**
     * Experimental bitstream passthrough to an HDMI receiver: "off", "lossy" (AC-3, E-AC-3, DTS core)
     * or "lossless" (also TrueHD and DTS-HD MA / DTS:X whole).
     */
    var aetherPassthrough: String
        get() = str("aether.passthrough", "off").takeIf { it in AETHER_PASSTHROUGH } ?: "off"
        set(value) = put("aether.passthrough", value.takeIf { it in AETHER_PASSTHROUGH } ?: "off")

    /** "off", "sd" (SDR below 1080p to the display's size) or "hd" (1080p too, with Lanczos). */
    var aetherUpscale: String
        get() = str("aether.upscale", "off").takeIf { it in AETHER_UPSCALE } ?: "off"
        set(value) = put("aether.upscale", value.takeIf { it in AETHER_UPSCALE } ?: "off")

    /** Anime-tuned line-art scaler for the upscale stage instead of the automatic one. */
    var aetherLineArtUpscale: Boolean
        get() = bool("aether.lineArt", false)
        set(value) = put("aether.lineArt", value)

    /** Night mode: dynamic range compression, quiet parts louder and loud parts softer. */
    var aetherNightMode: Boolean
        get() = bool("aether.nightMode", false)
        set(value) = put("aether.nightMode", value)

    /** Downmix to stereo (0 keeps every channel), for TV speakers and soundbars without surround. */
    var aetherStereoDownmix: Boolean
        get() = bool("aether.stereo", false)
        set(value) = put("aether.stereo", value)

    /** Live TV rewind window in minutes (0: live only). */
    var aetherLiveTimeshiftMinutes: Int
        get() = int("aether.timeshift", 30)
        set(value) = put("aether.timeshift", value.coerceIn(0, 120))

    /** Experimental: Dolby Vision Profile 8.1 served as Profile 5 to a TV without Dolby Vision. */
    var aetherForceDolbyVision: Boolean
        get() = bool("aether.forceDv", false)
        set(value) = put("aether.forceDv", value)

    /** Compose Dolby Vision Profile 7 FEL (dual layer) on the GPU instead of the base layer. */
    var aetherDualLayerDolbyVision: Boolean
        get() = bool("aether.dualLayerDv", false)
        set(value) = put("aether.dualLayerDv", value)

    /** Tone map HDR10 titles brighter than the TV down to its peak. */
    var aetherToneMap: Boolean
        get() = bool("aether.toneMap", false)
        set(value) = put("aether.toneMap", value)

    /** Paused for ten seconds: the pause screen with what is being watched (Android pause_overlay_enabled). */
    var pauseOverlay: Boolean
        get() = bool("player.pauseOverlay", true)
        set(value) = put("player.pauseOverlay", value)

    /** The pause screen shows slow scenes from the title instead of the still picture (Android pause_scenes_enabled). */
    var pauseScenes: Boolean
        get() = bool("player.pauseScenes", true)
        set(value) = put("player.pauseScenes", value)

    /**
     * The player's controls and the pause screen show who is in the paused scene (Android pause_scene_cast_enabled), which
     * tells the XrayDB server what starts and sends it pictures of the scene. Only while [pauseOverlay] is on.
     */
    var pauseSceneCast: Boolean
        get() = bool("player.pauseSceneCast", true)
        set(value) = put("player.pauseSceneCast", value)

    /** A small picture of the spot being sought, above the time line. */
    var seekPreviews: Boolean
        get() = bool("player.seekPreviews", true)
        set(value) = put("player.seekPreviews", value)

    var hardwareDecoding: Boolean
        get() = bool("player.hwdec", true)
        set(value) = put("player.hwdec", value)

    /** Pass HDR/Dolby Vision to the TV (mpv target-colorspace-hint) instead of tone mapping. */
    var hdrPassthrough: Boolean
        get() = bool("player.hdrPassthrough", true)
        set(value) = put("player.hdrPassthrough", value)

    /** Forward-buffer size in seconds for network streams. */
    var cacheSeconds: Int
        get() = int("player.cacheSeconds", 120)
        set(value) = put("player.cacheSeconds", value.coerceIn(10, 600))

    var seekStepSeconds: Int
        get() = int("player.seekStep", 10)
        set(value) = put("player.seekStep", value.coerceIn(5, 60))

    /** ISO 639-1/2 code, or "" for the stream default. */
    var preferredAudioLanguage: String
        get() = str("player.audioLang", "")
        set(value) = put("player.audioLang", value)

    var secondaryAudioLanguage: String
        get() = str("player.audioLang2", "")
        set(value) = put("player.audioLang2", value)

    var audioDelayMs: Int
        get() = int("player.audioDelayMs", 0)
        set(value) = put("player.audioDelayMs", value.coerceIn(-60_000, 60_000))

    /** Percent of a movie or episode played before it is marked watched (50–100, Android's fixed 90 by default). */
    var watchedThresholdPercent: Int
        get() = int("player.watchedPercent", 90).coerceIn(50, 100)
        set(value) = put("player.watchedPercent", value.coerceIn(50, 100))

    var autoPlayNextEpisode: Boolean
        get() = bool("player.autoNext", true)
        set(value) = put("player.autoNext", value)

    /** Seconds before the end at which the "Next episode" prompt appears. */
    var nextEpisodePromptSeconds: Int
        get() = int("player.nextPromptSec", 30)
        set(value) = put("player.nextPromptSec", value.coerceIn(5, 180))

    /** Auto-select the first stream whose name matches this regex (Android `streamAutoPlayRegex`). */
    var streamAutoPlayRegex: String
        get() = str("player.autoPlayRegex", "")
        set(value) = put("player.autoPlayRegex", value)

    /** Dialogue enhancer in the mpv player: 0 off, 1 low, 2 medium, 3 high. */
    var dialogueBoost: Int
        get() = int("player.dialogueBoost", 0)
        set(value) = put("player.dialogueBoost", value.coerceIn(0, 3))

    var skipIntroEnabled: Boolean
        get() = bool("player.skipIntro", true)
        set(value) = put("player.skipIntro", value)

    /** Skip intros and recaps automatically instead of showing the Skip button for them. */
    var autoSkipIntro: Boolean
        get() = bool("player.autoSkipIntro", false)
        set(value) = put("player.autoSkipIntro", value)

    /**
     * Skip end credits automatically: episodes jump to the end (the next one starts when auto-play
     * is on), movies to their post-credits scene when there is one.
     */
    var autoSkipCredits: Boolean
        get() = bool("player.autoSkipCredits", false)
        set(value) = put("player.autoSkipCredits", value)

    // --- Subtitles ------------------------------------------------------------------------

    var subtitleLanguage: String
        get() = str("subs.lang", "en")
        set(value) = put("subs.lang", value)

    var secondarySubtitleLanguage: String
        get() = str("subs.lang2", "")
        set(value) = put("subs.lang2", value)

    var subtitlesEnabled: Boolean
        get() = bool("subs.enabled", true)
        set(value) = put("subs.enabled", value)

    var useForcedSubtitles: Boolean
        get() = bool("subs.forced", true)
        set(value) = put("subs.forced", value)

    /** Load add-on (OpenSubtitles, …) subtitles alongside embedded tracks. */
    var loadAddonSubtitles: Boolean
        get() = bool("subs.addons", true)
        set(value) = put("subs.addons", value)

    /** Percent, 50–200 (Android default 120 maps to mpv sub-scale 1.0 on a 1080p canvas). */
    var subtitleSize: Int
        get() = int("subs.size", 100)
        set(value) = put("subs.size", value.coerceIn(50, 200))

    /** Percent from the bottom, 0–50. */
    var subtitleVerticalOffset: Int
        get() = int("subs.offset", 5)
        set(value) = put("subs.offset", value.coerceIn(0, 50))

    var subtitleBold: Boolean
        get() = bool("subs.bold", false)
        set(value) = put("subs.bold", value)

    /** "#RRGGBB" or "#AARRGGBB". */
    var subtitleTextColor: String
        get() = str("subs.color", "#FFFFFF")
        set(value) = put("subs.color", value)

    /** Remember the subtitle picked for each series / movie and pick the same kind next time. */
    var rememberSubtitlePerTitle: Boolean
        get() = bool("subs.rememberPerTitle", true)
        set(value) = put("subs.rememberPerTitle", value)

    /** Subtitle text brightness, 0–100 % of the text colour (dims bright subtitles, e.g. on HDR). */
    var subtitleBrightness: Int
        get() = int("subs.brightness", 100)
        set(value) = put("subs.brightness", value.coerceIn(0, 100))

    var subtitleOutlineColor: String
        get() = str("subs.outlineColor", "#000000")
        set(value) = put("subs.outlineColor", value)

    var subtitleOutlineWidth: Int
        get() = int("subs.outline", 2)
        set(value) = put("subs.outline", value.coerceIn(0, 5))

    var subtitleBackgroundColor: String
        get() = str("subs.bg", "#00000000")
        set(value) = put("subs.bg", value)

    /** Apply the style above to ASS/SSA too (mpv sub-ass-override=force). Off keeps typesetting. */
    var overrideAssStyle: Boolean
        get() = bool("subs.assOverride", false)
        set(value) = put("subs.assOverride", value)

    var subtitleDelayMs: Int
        get() = int("subs.delayMs", 0)
        set(value) = put("subs.delayMs", value.coerceIn(-60_000, 60_000))

    // --- Home / content -------------------------------------------------------------------

    /** Android HomeLayout: "cinema", "modern", "classic" or "grid". */
    var homeLayout: String
        get() = str("home.layout", LAYOUT_CINEMA)
        set(value) = put("home.layout", value)

    var showHero: Boolean
        get() = bool("home.hero", true)
        set(value) = put("home.hero", value)

    /** Home > Hero trailers: the hero title's trailer plays silently over its artwork. */
    var heroTrailers: Boolean
        get() = bool("home.heroTrailers", true)
        set(value) = put("home.heroTrailers", value)

    /** CatalogSlot.key values feeding the hero; empty = every row (Android fallback). */
    var heroCatalogKeys: List<String>
        get() = list("home.heroCatalogs")
        set(value) = putList("home.heroCatalogs", value.distinct())

    fun isHeroCatalog(key: String): Boolean = key in heroCatalogKeys

    fun setHeroCatalog(key: String, enabled: Boolean) {
        heroCatalogKeys = if (enabled) heroCatalogKeys + key else heroCatalogKeys - key
    }

    /** Android landscapePosterMode (default off): every poster card becomes a 16:9 card with the add-on's landscape art. */
    var modernLandscapePosters: Boolean
        get() = bool("home.modernLandscape", false)
        set(value) = put("home.modernLandscape", value)

    /** Hide Up next episodes that haven't aired yet (Android showUnairedNextUp, inverted; default shows them). */
    var hideUnreleasedUpNext: Boolean
        get() = bool("home.hideUnairedNextUp", false)
        set(value) = put("home.hideUnairedNextUp", value)

    /**
     * Android's "Separate Upcoming Row" (Continue Watching sort SPLIT_UPCOMING): next episodes
     * that haven't aired yet move to their own Upcoming row, soonest first, with everything in
     * the library that is still to come.
     */
    var separateUpcomingRow: Boolean
        get() = bool("home.splitUpcoming", true)
        set(value) = put("home.splitUpcoming", value)

    /**
     * Home: a Continue Watching or Next Up card opens the details page, which looks for the episode's
     * streams right away and goes on to them; off, it opens on the episode's card.
     */
    var autoFetchResume: Boolean
        get() = bool("home.autoFetchResume", true)
        set(value) = put("home.autoFetchResume", value)

    /** Home: the Upcoming row right under Continue Watching, above Next Up (default: Next Up first). */
    var upcomingAboveNextUp: Boolean
        get() = bool("home.upcomingFirst", false)
        set(value) = put("home.upcomingFirst", value)

    var showContinueWatching: Boolean
        get() = bool("home.continueWatching", true)
        set(value) = put("home.continueWatching", value)

    /** CatalogSlot.key values the user hid from Home. */
    /** Latest searches first, at most eight. */
    val recentSearches: List<String>
        get() = list("search.recent")

    /** Queries that were only the beginning of this one are replaced by it. */
    fun rememberSearch(query: String) {
        val text = query.trim()
        if (text.isEmpty()) return
        putList("search.recent", (listOf(text) + recentSearches.filterNot { text.startsWith(it, ignoreCase = true) }).take(8))
    }

    fun forgetSearch(query: String) =
        putList("search.recent", recentSearches.filterNot { it.equals(query.trim(), ignoreCase = true) })

    fun forgetAllSearches() = putList("search.recent", emptyList())

    /** Top bar tabs turned off in Settings > Appearance ("search", "livetv", "library", "addons"). */
    var hiddenTabs: List<String>
        get() = list("ui.hiddenTabs")
        set(value) = putList("ui.hiddenTabs", value.distinct())

    fun isTabHidden(tab: String): Boolean = tab in hiddenTabs

    fun setTabHidden(tab: String, hidden: Boolean) {
        hiddenTabs = if (hidden) hiddenTabs + tab else hiddenTabs - tab
    }

    var hiddenCatalogKeys: List<String>
        get() = list("home.hiddenCatalogs")
        set(value) = putList("home.hiddenCatalogs", value.distinct())

    fun isCatalogHidden(key: String): Boolean = key in hiddenCatalogKeys

    fun setCatalogHidden(key: String, hidden: Boolean) {
        hiddenCatalogKeys = if (hidden) hiddenCatalogKeys + key else hiddenCatalogKeys - key
    }

    /**
     * Enrich add-on metadata with TMDB (needs a TMDB key). Off by default, like Android's
     * TmdbSettings; when off — or a group below is off — the add-on's own data is shown.
     */
    var tmdbEnrichment: Boolean
        get() = bool("tmdb.enabled", false)
        set(value) = put("tmdb.enabled", value)

    /** Logo and backdrop. */
    var tmdbUseArtwork: Boolean
        get() = bool("tmdb.artwork", true)
        set(value) = put("tmdb.artwork", value)

    /** Title, description, genres, TMDB rating. */
    var tmdbUseBasicInfo: Boolean
        get() = bool("tmdb.basic", true)
        set(value) = put("tmdb.basic", value)

    /** Runtime, status, age rating, country, language. */
    var tmdbUseDetails: Boolean
        get() = bool("tmdb.details", true)
        set(value) = put("tmdb.details", value)

    /** Cast with photos, director, writer. */
    var tmdbUseCredits: Boolean
        get() = bool("tmdb.credits", true)
        set(value) = put("tmdb.credits", value)

    var tmdbUseProductions: Boolean
        get() = bool("tmdb.productions", true)
        set(value) = put("tmdb.productions", value)

    var tmdbUseNetworks: Boolean
        get() = bool("tmdb.networks", true)
        set(value) = put("tmdb.networks", value)

    /** Episode titles, overviews, thumbnails, runtimes. */
    var tmdbUseEpisodes: Boolean
        get() = bool("tmdb.episodes", true)
        set(value) = put("tmdb.episodes", value)

    /** Details page: a title's theme or soundtrack plays, over and over, while it is open (Android detail_theme_music). */
    var themeMusic: Boolean
        get() = bool("detail.themeMusic", true)
        set(value) = put("detail.themeMusic", value)

    /** Details page: the title's trailer plays over its artwork, silent until unmuted (Android trailer_enabled). */
    var detailTrailers: Boolean
        get() = bool("detail.trailers", true)
        set(value) = put("detail.trailers", value)

    /** Details page: Trakt comments, while signed in to Trakt (Android show_meta_comments). */
    var traktComments: Boolean
        get() = bool("detail.traktComments", true)
        set(value) = put("detail.traktComments", value)

    /** Season posters from TMDB for the season tabs on the details page (Android useSeasonPosters, default off). */
    var tmdbUseSeasonPosters: Boolean
        get() = bool("tmdb.seasonPosters", false)
        set(value) = put("tmdb.seasonPosters", value)

    /** Layout > Details "Season Posters": seasons as posters instead of text tabs when available (default off). */
    var detailSeasonPosters: Boolean
        get() = bool("detail.seasonPosters", false)
        set(value) = put("detail.seasonPosters", value)

    var tmdbUseTrailers: Boolean
        get() = bool("tmdb.trailers", true)
        set(value) = put("tmdb.trailers", value)

    var tmdbUseMoreLikeThis: Boolean
        get() = bool("tmdb.moreLikeThis", true)
        set(value) = put("tmdb.moreLikeThis", value)

    var tmdbUseCollections: Boolean
        get() = bool("tmdb.collections", true)
        set(value) = put("tmdb.collections", value)

    /** TMDB language, e.g. "en-US". */
    var tmdbLanguage: String
        get() = str("tmdb.language", "en-US")
        set(value) = put("tmdb.language", value)

    var showMdbListRatings: Boolean
        get() = bool("mdblist.enabled", true)
        set(value) = put("mdblist.enabled", value)

    /** Android mdbListShowOnHero: rating logos on the Home hero. */
    var showMdbListOnHero: Boolean
        get() = bool("mdblist.hero", true)
        set(value) = put("mdblist.hero", value)

    var mdbListApiKey: String
        get() = str("mdblist.apiKey", "")
        set(value) = put("mdblist.apiKey", value.trim())

    companion object {
        const val ENGINE_MPV = "mpv"
        const val ENGINE_AVPLAYER = "avplayer"
        /** AetherEngine (built-in, like mpv). */
        const val ENGINE_AETHER = "aether"
        val AETHER_OBJECT_AUDIO = listOf("off", "5.1.2", "5.1.4", "7.1.2", "7.1.4", "9.1.6")
        val AETHER_PASSTHROUGH = listOf("off", "lossy", "lossless")
        val AETHER_UPSCALE = listOf("off", "sd", "hd")
        /** External players: the stream URL is handed to the app by its URL scheme. */
        const val ENGINE_INFUSE = "infuse"
        const val ENGINE_VLC = "vlc"
        const val LAYOUT_CINEMA = "cinema"
        const val LAYOUT_CLASSIC = "classic"
        const val LAYOUT_GRID = "grid"
        const val LAYOUT_MODERN = "modern"
    }
}
