package com.nuvio.shared.usenet

import com.nuvio.shared.util.currentTimeMillis
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.takeFrom
import kotlinx.serialization.Serializable

data class UsenetSearchRequest(
    val imdbId: String? = null,
    val tmdbId: String? = null,
    val tvdbId: String? = null,
    val title: String? = null,
    /** Set when it differs from [title]: releases of foreign titles are often posted under it. */
    val originalTitle: String? = null,
    /** A movie's other names (alternative titles and translations); null when unknown. */
    val otherTitles: List<String>? = null,
    val year: Int? = null,
    val seasonYear: Int? = null,
    val lastYear: Int? = null,
    val countries: Set<String> = emptySet(),
    val namesakes: List<UsenetNamesake>? = null,
    val votes: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val series: Boolean = false,
    /** The title's original language (TMDB), for the "Original" language filter. */
    val originalLanguage: String? = null
)

/** Another series of a series' name: its first air year, origin countries and vote count. */
data class UsenetNamesake(val year: Int?, val countries: Set<String> = emptySet(), val votes: Int = 0)

@Serializable
data class NewznabCapabilities(
    val movieParams: Set<String> = setOf("imdbid"),
    val tvParams: Set<String> = setOf("imdbid", "season", "ep"),
    val searchAvailable: Boolean = true,
    val limit: Int = 100,
    /** What the indexer advertises (caps' <server>); null for capabilities saved before it was read. */
    val server: UsenetIndexerMetadata? = null
)

data class UsenetRelease(
    val title: String,
    val nzbUrl: String,
    val size: Long = 0,
    val publishedAt: Long = 0,
    val indexerId: String = "",
    val indexerName: String = "",
    val passworded: Boolean = false,
    /** Language codes the indexer reports for the audio and the subtitles (newznab:attr language / subs). */
    val audioLanguages: Set<String> = emptySet(),
    val subtitleLanguages: Set<String> = emptySet(),
    val originalLanguage: String? = null,
    val indexerMetadata: UsenetIndexerMetadata = UsenetIndexerMetadata(),
    /** Catalog ids the indexer reports for the release, for "Reject conflicting IDs". */
    val imdbId: Long? = null,
    val tmdbId: Long? = null,
    val tvdbId: Long? = null,
    /** Its file as RemuxDB probed it, when RemuxDB knows the release: it overrides what the name says. */
    val remuxDb: RemuxDbProbe? = null,
    /** A Torznab release's BitTorrent info hash, lowercase hex; null until known. [nzbUrl] is then its download link. */
    val infoHash: String? = null,
    /** A Torznab release's magnet link, when the indexer gave one. */
    val magnetUri: String? = null,
    val seeders: Int? = null
) {
    val resolution: Int = remuxDb?.resolution?.takeIf { it > 0 } ?: RESOLUTION.find(title)?.groupValues?.get(1)?.toInt()
        ?: if (FOUR_K.containsMatchIn(title)) 2160 else 0
    internal val facts: UsenetReleaseFacts by lazy { UsenetReleaseFacts.parse(title).let { remuxDb?.applyTo(it) ?: it } }
    internal val labels: UsenetReleaseLabels by lazy {
        UsenetReleaseLabels.parse(title).let { parsed ->
            val probe = remuxDb ?: return@let parsed
            parsed.copy(audio = probe.audioLabel ?: parsed.audio,
                languages = probe.audioLanguages.map { it.uppercase() }.ifEmpty { parsed.languages })
        }
    }

    /** This release with what RemuxDB probed of its file; its languages fill in what the indexer did not say. */
    fun withRemuxDb(probe: RemuxDbProbe): UsenetRelease = copy(remuxDb = probe,
        audioLanguages = audioLanguages.ifEmpty { probe.audioLanguages },
        subtitleLanguages = subtitleLanguages.ifEmpty { probe.subtitleLanguages })
    internal val audioTags: Set<String> by lazy { NewznabLanguages.releaseTags(this, subtitles = false) }
    internal val subtitleTags: Set<String> by lazy { NewznabLanguages.releaseTags(this, subtitles = true) }
    internal val filterTags: Map<UsenetCriterion, Set<String>> by lazy { UsenetReleaseLabels.filterTags(this) }
    val lowQuality: Boolean = LOW_QUALITY.containsMatchIn(title)
    /** The seasons of a whole-season release (S01, Season 2, S01-S03); empty for an episode or a movie. */
    val packSeasons: List<Int> = NewznabProtocol.packSeasons(title)

    /** One episode's share of a season pack, given each season's episode count; the release size otherwise. */
    fun episodeSize(seasonEpisodes: Map<Int, Int>?): Long {
        if (packSeasons.isEmpty() || seasonEpisodes == null || size <= 0) return size
        val episodes = packSeasons.sumOf { seasonEpisodes[it]?.takeIf { count -> count > 0 } ?: return size }
        return size / episodes
    }

    /** A whole Blu-ray or DVD (disc folder or ISO). */
    val fullDisc: Boolean = FULL_DISC.containsMatchIn(title) && !NOT_DISC.containsMatchIn(title)
    val blurayLabel: String? = if (!fullDisc || DVD.containsMatchIn(title)) null else {
        val uhd = resolution >= 2160 || UHD.containsMatchIn(title)
        (if (uhd) "UHD BLU-RAY" else "BLU-RAY") + if (ISO.containsMatchIn(title)) " ISO" else ""
    }

    private companion object {
        val RESOLUTION = Regex("(?i)(?<!\\d)(2160|1440|1080|720|576|480|360|240|144)p?(?!\\d)")
        val FOUR_K = Regex("(?i)\\b4k\\b")
        val LOW_QUALITY = Regex("(?i)(?:^|[ ._-])(?:cam|hdcam|telesync|telecine|hdts|ts|tc|scr|dvdscr)(?:$|[ ._-])")
        val FULL_DISC = Regex("(?i)(?:^|[ ._(\\[-])(?:complete[ ._-]+(?:uhd[ ._-]+)?(?:blu-?ray|bd|dvd|mpeg)|bd(?:25|50|66|100)|bdmv|dvd[59]|iso)(?:$|[ ._)\\]-])")
        val DVD = Regex("(?i)(?:^|[ ._(\\[-])(?:dvd[59r]?|complete[ ._-]+dvd)(?:$|[ ._)\\]-])")
        val ISO = Regex("(?i)(?:^|[ ._(\\[-])iso(?:$|[ ._)\\]-])")
        val UHD = Regex("(?i)(?:^|[ ._(\\[-])uhd(?:$|[ ._)\\]-])")
        val NOT_DISC = Regex("(?i)(?:^|[ ._-])(?:remux|[xh][ .]?26[45]|av1|re-?encode|[a-z]*rip|web-?dl)(?:$|[ ._-])")
    }
}

data class NewznabPage(val releases: List<UsenetRelease>, val total: Int? = null, val items: Int = releases.size)

/** The indexer reported its request or download quota as spent (Newznab 429/500/501). */
class NewznabQuotaException : IllegalStateException("Indexer rate limit reached")
/** The indexer accepted the request but not its search parameters (Newznab 200-203). */
class NewznabUnsupportedSearchException : IllegalStateException("Indexer does not support this search")
/** The indexer rejected the API key or account (Newznab 100-102). */
class NewznabAuthException : IllegalStateException("Indexer authentication failed")

/** Newznab protocol: URLs, parsing, matching, filtering and sorting. Never includes credentials in errors. */
object NewznabProtocol {
    fun apiUrl(indexer: UsenetIndexer, action: String): URLBuilder = URLBuilder(indexer.endpoint).apply {
        parameters["apikey"] = indexer.apiKey
        parameters["t"] = action
        parameters["o"] = "xml"
    }

    /** [wholeSeason] drops the episode from an ID search so one request covers a season. */
    fun searchUrl(indexer: UsenetIndexer, request: UsenetSearchRequest, caps: NewznabCapabilities,
        offset: Int = 0, wholeSeason: Boolean = false): Url? {
        val params = if (request.series) caps.tvParams else caps.movieParams
        val builder = apiUrl(indexer, if (request.series) "tvsearch" else "movie")
        val idParam = when {
            request.series && !("season" in params && "ep" in params) -> null
            request.imdbId != null && "imdbid" in params -> "imdbid" to request.imdbId.removePrefix("tt")
            request.series && request.tvdbId != null && "tvdbid" in params -> "tvdbid" to request.tvdbId
            request.tmdbId != null && "tmdbid" in params -> "tmdbid" to request.tmdbId
            else -> null
        }
        if (wholeSeason && (!request.series || idParam == null)) return null
        if (request.series && (request.season == null || request.episode == null)) return null
        // Without an ID: general search when the indexer has it (it matches release names), else the
        // movie / TV search's own text query.
        val genericSearch = idParam == null && caps.searchAvailable
        val episodeFields = request.series && !genericSearch && "season" in params && "ep" in params
        if (idParam != null) {
            builder.parameters[idParam.first] = idParam.second
        } else {
            // Query the way release names are spelled: "Amélie" and "Marvel's" are posted as Amelie and Marvels.
            val title = request.title?.let { releaseSpelling(it).replace(NON_WORD, " ").trim() }
                ?.takeIf { it.isNotBlank() } ?: return null
            if (genericSearch) builder.parameters["t"] = "search"
            else if ("q" !in params) return null
            // General search matches release names; a structured TV search adds its own episode fields.
            val query = if (request.series && !episodeFields)
                "$title S${request.season.toString().padStart(2, '0')}E${request.episode.toString().padStart(2, '0')}"
            else title
            builder.parameters["q"] = query
            if (!genericSearch && !request.series && request.year != null && "year" in params) builder.parameters["year"] = request.year.toString()
        }
        if (request.series && idParam != null && !("season" in params && "ep" in params)) return null
        if (request.series && (idParam != null || episodeFields)) {
            builder.parameters["season"] = request.season.toString()
            if ("ep" in params && !wholeSeason) builder.parameters["ep"] = request.episode.toString()
        }
        builder.parameters["extended"] = "1"
        builder.parameters["cat"] = if (request.series) "5000" else "2000"
        builder.parameters["limit"] = caps.limit.coerceIn(1, 100).toString()
        builder.parameters["offset"] = offset.toString()
        return builder.build()
    }

    fun withLimit(url: Url, limit: Int): Url = URLBuilder(url).apply { parameters["limit"] = limit.toString() }.build()

    fun isIdSearch(url: Url) = ID_PARAMS.any { url.parameters[it] != null }
    private val ID_PARAMS = listOf("imdbid", "tvdbid", "tmdbid")

    fun capabilities(xml: String): NewznabCapabilities {
        val root = document(xml)
        require(root.localName == "caps") { "Invalid indexer capabilities response" }
        fun params(tag: String): Set<String> {
            val element = root.first(tag) ?: return emptySet()
            if (element.attr("available") != "yes") return emptySet()
            return element.attr("supportedParams").split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        }
        val limits = root.first("limits")
        val search = root.first("search")
        val server = root.first("server")
        return NewznabCapabilities(params("movie-search"), params("tv-search"),
            search?.attr("available") == "yes",
            limits?.attr("max")?.toIntOrNull()?.coerceIn(1, 100) ?: 100,
            server = UsenetIndexerMetadata(
                name = metadataText(server?.attr("title")),
                url = websiteUrl(server?.attr("url")),
                tagline = metadataText(server?.attr("strapline"))
            ))
    }

    fun releases(xml: String, indexer: UsenetIndexer, caps: NewznabCapabilities = NewznabCapabilities()): NewznabPage {
        val root = document(xml)
        require(root.localName == "rss") { "Invalid indexer search response" }
        val items = root.all("item")
        val base = runCatching { Url(indexer.endpoint) }.getOrNull()
        val channel = root.first("channel")
        val channelTitle = metadataText(channel?.directChildText("title"))
        val server = caps.server ?: UsenetIndexerMetadata()
        val website = server.url ?: websiteUrl(channel?.directChildText("link"))
        val directMetadata = server.copy(
            name = server.name ?: channelTitle,
            host = website?.let { runCatching { Url(it).host }.getOrNull() } ?: base?.host,
            url = website
        )
        val hydraFeed = listOf(server.name, channelTitle, channel?.directChildText("generator")).any {
            it?.filter(Char::isLetterOrDigit).equals("NZBHydra2", ignoreCase = true)
        }
        val results = items.mapNotNull { item ->
            val attributes = item.all("attr").groupBy({ it.attr("name").lowercase() }, { it.attr("value") })
            fun one(key: String) = attributes[key]?.lastOrNull()
            fun catalogId(key: String): Long? =
                (attributes[key].orEmpty() + attributes["${key}id"].orEmpty()).mapNotNull {
                    val value = it.trim()
                    (if (key == "imdb") value.removePrefix("tt") else value).toLongOrNull()?.takeIf { id -> id > 0 }
                }.distinct().singleOrNull()
            val enclosures = item.all("enclosure")
            val torrent = indexer.protocol == IndexerProtocol.TORZNAB
            val enclosure = enclosures.firstOrNull {
                if (torrent) TorznabProtocol.isTorrentEnclosure(it.attr("type"), it.attr("url"))
                else it.attr("type").contains("nzb", ignoreCase = true)
            }
            val title = item.childText("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val torrentLink = if (!torrent) null else TorznabProtocol.link(base, one("magneturl"), enclosure?.attr("url"),
                item.childText("link")) ?: return@mapNotNull null
            val url = torrentLink?.download ?: run {
                val download = enclosure?.attr("url")?.takeIf { it.isNotBlank() }
                    ?: item.childText("link").takeIf { it.isNotBlank() && enclosures.isEmpty() } ?: return@mapNotNull null
                TorznabProtocol.resolve(base, download) ?: return@mapNotNull null
            }
            val published = listOfNotNull(one("usenetdate"), item.childText("pubDate").takeIf { it.isNotEmpty() })
                .firstNotNullOfOrNull { UsenetDates.parse(it) } ?: 0
            val metadata = if (hydraFeed || "hydraindexername" in attributes || "hydraindexerhost" in attributes) {
                directMetadata.copy(name = metadataText(one("hydraindexername")), aggregator = "NZBHydra2", host = base?.host)
            } else directMetadata
            UsenetRelease(title, url,
                (one("size")?.toLongOrNull() ?: item.childText("size").toLongOrNull()
                    ?: enclosure?.attr("length")?.toLongOrNull() ?: 0).coerceAtLeast(0),
                published, indexer.id, indexer.name,
                passworded = one("password")?.lowercase() in setOf("1", "2", "true", "yes"),
                audioLanguages = NewznabLanguages.parse(attributes["language"].orEmpty()),
                subtitleLanguages = NewznabLanguages.parse(attributes["subs"].orEmpty()),
                indexerMetadata = metadata, imdbId = catalogId("imdb"), tmdbId = catalogId("tmdb"), tvdbId = catalogId("tvdb"),
                infoHash = torrentLink?.let { TorznabProtocol.infoHash(one("infohash")) ?: it.infoHash },
                magnetUri = torrentLink?.magnet,
                seeders = if (torrent) one("seeders")?.trim()?.toIntOrNull()?.coerceAtLeast(0) else null)
        }
        val response = root.first("response")
        return NewznabPage(results, response?.attr("total")?.toIntOrNull(), items.size)
    }

    private fun XmlElement.directChildText(tag: String): String? = children.firstOrNull { it.name == tag }?.textContent()

    private fun metadataText(value: String?): String? = value?.trim()?.take(256)?.takeIf { it.isNotEmpty() }

    /** Advertised website links may contain feed credentials: only the public URL is kept. */
    private fun websiteUrl(value: String?): String? {
        val text = value?.trim()?.takeIf { it.length <= 2048 && (it.startsWith("http://", true) || it.startsWith("https://", true)) } ?: return null
        val url = runCatching { Url(text) }.getOrNull() ?: return null
        return io.ktor.http.URLBuilder(url).apply {
            user = null; password = null; parameters.clear(); fragment = ""
        }.buildString()
    }

    private fun contradictsYear(release: String, year: Int, titleWords: Collection<String>): Boolean {
        val years = RELEASE_YEAR.findAll(release).map { it.groupValues[1] }.toList()
        return years.none { it.toInt() in year - 1..year + 1 } && years.any { it !in titleWords }
    }

    fun matches(release: UsenetRelease, request: UsenetSearchRequest, idSearch: Boolean, requireNumbering: Boolean = false): Boolean {
        val titles = titleVariants(listOfNotNull(request.title, request.originalTitle))
        if (!idSearch) {
            val name = words(release.title).split(' ')
            val title = titles.firstOrNull { isNamedAs(name, it, request.series) } ?: return false
            if (!request.series && request.year != null && contradictsYear(release.title, request.year, title)) return false
        } else if (!request.series && request.year != null && contradictsYear(release.title, request.year, titles.flatten())) return false
        if (request.series) {
            val episodes = EPISODES.flatMap { it.findAll(release.title).toList() }
            if (episodes.isNotEmpty()) return episodes.any {
                it.groupValues[1].toInt() == request.season && request.episode != null && names(request.episode, it, release.title)
            }
            val seasons = release.packSeasons
            if (seasons.isNotEmpty()) return request.season in seasons
            return idSearch && !requireNumbering
        }
        return true
    }

    /** More evidence for title-search results that already passed the title, year and episode checks. */
    fun filterQueryResults(request: UsenetSearchRequest, releases: List<UsenetRelease>,
        rejectConflictingIds: Boolean, strictTitleMatching: Boolean): List<UsenetRelease> {
        if (releases.isEmpty() || (!rejectConflictingIds && !strictTitleMatching)) return releases
        val titles = if (strictTitleMatching)
            titleVariants(listOfNotNull(request.title, request.originalTitle) + request.otherTitles.orEmpty())
        else emptyList()
        val imdb = request.imdbId?.removePrefix("tt")?.toLongOrNull()
        val tmdb = request.tmdbId?.toLongOrNull()
        val tvdb = request.tvdbId?.toLongOrNull()
        fun agrees(expected: Long?, reported: Long?): Boolean? =
            if (expected != null && reported != null) expected == reported else null
        return releases.filter { release ->
            val agreements = listOfNotNull(agrees(imdb, release.imdbId), agrees(tmdb, release.tmdbId), agrees(tvdb, release.tvdbId))
            val conflict = false in agreements
            if (rejectConflictingIds && conflict) return@filter false
            if (!strictTitleMatching || (!conflict && true in agreements)) return@filter true
            val name = words(release.title).split(' ')
            titles.any { isNamedAs(name, it, request.series, strict = true) }
        }
    }

    fun idResultsOf(movie: UsenetSearchRequest, releases: List<UsenetRelease>): List<UsenetRelease> {
        val ofYear = releases.filter { matches(it, movie, idSearch = true) }
        val others = movie.otherTitles ?: return ofYear
        val own = nameWords(listOfNotNull(movie.title, movie.originalTitle)).ifEmpty { return ofYear }
        val names = (own + nameWords(others)).distinct()
        return ofYear.filter { release ->
            val title = titleWords(release.title)
            title.isEmpty() || names.any { name -> title.count { it in name } * 2 > name.size } ||
                own.any { name -> title.count { it in name } * 2 > title.size }
        }
    }

    fun seriesResultsOf(show: UsenetSearchRequest, releases: List<UsenetRelease>): List<UsenetRelease> {
        if (show.year == null) return releases
        val titles = seriesTitles(show)
        return releases.filter { seriesName(it, show, titles) != SeriesName.ANOTHER }
    }

    fun withoutNamesakeReleases(show: UsenetSearchRequest, releases: List<UsenetRelease>): List<UsenetRelease> {
        val year = show.year ?: return releases
        val votes = show.votes ?: return releases
        val newer = show.namesakes.orEmpty().any {
            it.year != null && it.year < year && it.votes >= MIN_NAMESAKE_VOTES && it.votes >= votes.toLong() * NAMESAKE_VOTE_RATIO
        }
        if (!newer) return releases
        val titles = seriesTitles(show)
        val names = releases.associate { it.nzbUrl to seriesName(it, show, titles) }
        if (names.values.none { it == SeriesName.OWN }) return releases
        return releases.filter { names[it.nzbUrl] != SeriesName.BARE }
    }

    fun sameName(name: String?, title: String): Boolean = name != null && words(name).let { it.isNotEmpty() && it == words(title) }

    private enum class SeriesName { OWN, DATED, BARE, ANOTHER, UNKNOWN }

    private fun seriesTitles(show: UsenetSearchRequest): List<List<String>> =
        titleVariants(listOfNotNull(show.title, show.originalTitle))

    private fun titleVariants(names: List<String>): List<List<String>> =
        names.flatMap { listOf(words(it), words(it, umlauts = false)) }
            .filter { it.isNotEmpty() }.distinct().map { it.split(' ') }

    private fun seriesName(release: UsenetRelease, show: UsenetSearchRequest, titles: List<List<String>>): SeriesName {
        val name = words(release.title).split(' ').filter { it.isNotEmpty() }
        val own = titles.flatten().toSet()
        val marker = name.indexOfFirst { EPISODE_NUMBER.matches(it) || it == "season" }
        val head = if (marker >= 0) name.subList(0, marker) else name.takeWhile { it !in RELEASE_TAGS && !RESOLUTION_WORD.matches(it) }
        fun yearAt(i: Int): Int? {
            val word = name.getOrNull(i)?.takeIf { YEAR.matches(it) && it !in own } ?: return null
            val next = name.getOrNull(i + 1)
            if (next != null && YEAR.matches(next)) return null
            if (i > 0 && YEAR.matches(name[i - 1]) && name[i - 1] !in own) return null
            val date = next?.let { DAY_OR_MONTH.matches(it) } == true && name.getOrNull(i + 2)?.let { DAY_OR_MONTH.matches(it) } == true
            return if (date) null else word.toInt()
        }
        val titleYears = head.indices.mapNotNull(::yearAt)
        val years = titleYears.toMutableList()
        if (marker >= 0) {
            var next = marker
            while (next < name.size && EPISODE_NUMBER.matches(name[next])) next++
            yearAt(next)?.let { years += it }
        }
        val countries = head.filter { it !in own }.mapNotNull { COUNTRY_TAGS[it] }
        val first = show.year
        val fits = { year: Int ->
            when {
                first == null -> true
                show.seasonYear != null -> listOf(first, show.seasonYear).any { kotlin.math.abs(year - it) <= 1 }
                else -> year >= first - 1 && show.lastYear.let { last -> last == null || year <= maxOf(last, first) + 1 }
            }
        }
        val countryOwn = countries.any { it in show.countries }
        val anotherYear = years.isNotEmpty() && years.none(fits) && release.packSeasons.size <= 1
        val anotherCountry = countries.isNotEmpty() && !countryOwn && show.countries.isNotEmpty() && !show.namesakes.isNullOrEmpty()
        return when {
            anotherYear || anotherCountry -> SeriesName.ANOTHER
            titles.none { isNamedAs(name, it, series = true) } -> SeriesName.UNKNOWN
            titleYears.any(fits) || countryOwn -> SeriesName.OWN
            years.isNotEmpty() -> SeriesName.DATED
            else -> SeriesName.BARE
        }
    }

    private fun nameWords(names: List<String>): List<Set<String>> = names.flatMap { name ->
        listOf(words(name), words(name, umlauts = false), words(name.filter { it.code < 128 || !it.isLetter() }))
    }.map { name -> name.split(' ').filter { it.isNotEmpty() && it !in ARTICLES }.toSet() }
        .filter { name -> name.any { word -> word.any(Char::isLetter) } }.distinct()

    private fun titleWords(release: String): Set<String> =
        if (!RELEASE_YEAR.containsMatchIn(release)) emptySet() else words(release).split(' ')
            .takeWhile { it.isNotEmpty() && it !in RELEASE_TAGS && !RELEASE_MARKER.matches(it) }
            .filter { it !in ARTICLES }.toSet()

    private fun isNamedAs(name: List<String>, title: List<String>, series: Boolean, strict: Boolean = false): Boolean =
        (0..name.size - title.size).any { i ->
            if (name.subList(i, i + title.size) != title) return@any false
            if (series && title.size == 1 && name.subList(0, i).filterNot { word -> word.all(Char::isDigit) }
                    .let { prefix -> prefix.size > 1 || prefix.size == 1 && prefix[0] in ARTICLES }) return@any false
            val before = name.subList(0, i)
            val leading = if (series && !strict) before.none { EPISODE_NUMBER.matches(it) } &&
                (title.size > 1 || before.isEmpty() || before.any { it !in ARTICLES })
                else before.all { it in ARTICLES }
            val after = name.subList(i + title.size, name.size)
            val marker = after.indexOfFirst { it in RELEASE_TAGS || RELEASE_MARKER.matches(it) }
            val trailing = marker == 0 || after.isEmpty() || (!strict && !series && marker > 0 && YEAR.matches(after[marker]))
            leading && trailing
        }

    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val APOSTROPHES = Regex("['’‘`´ʼ]")
    private val RELEASE_YEAR = Regex("(?<![\\p{L}\\p{N}])((?:19|20)\\d{2})(?![\\p{L}\\p{N}])")
    private const val EPISODE_LABEL = "(?:Episodes?|Eps?|E)[ ._-]*"
    private const val EPISODE_SEPARATOR = "[ ._]*(?:(?:-|to|,|&|and|[+])[ ._]*(?:$EPISODE_LABEL)?|$EPISODE_LABEL)"
    private const val MORE_EPISODES = "((?:$EPISODE_SEPARATOR\\d{1,3})+(?=$|[ ._-]))?"
    private val EPISODES = listOf(
        Regex("(?i)(?:S|(?<![\\p{L}\\p{N}])Season[ ._-]*)(\\d{1,3})[ ._-]*$EPISODE_LABEL(\\d{1,3})(?!\\d)$MORE_EPISODES"),
        Regex("(?i)(?<!\\d)(\\d{1,2})x(\\d{1,3})(?!\\d)$MORE_EPISODES")
    )
    private val RELEASE_TAG = Regex("(?i)(?:^|[ ._-])(?:(?:2160|1080|720|576|480)[pi]|4k|uhd|web-?dl|web-?rip|blu-?ray|bdrip|hdtv|remux|" +
        "[xh][ .]?26[45]|hevc|proper|repack)(?=$|[ ._-])")
    private val NEXT_EPISODE = Regex("(?i)($EPISODE_SEPARATOR)(\\d{1,3})")
    private val CLOCK_NAME = Regex("(?i)^[ ._-]*\\d{1,2}[ ._:-]\\d{2}[ ._-]*[AP]\\.?M(?![A-Z])")
    private val SEASON = Regex("(?i)(?:^|[ ._-])(?:S|Season[ ._-]*)(\\d{1,3})(?=$|[ ._-])")
    private val SEASON_RANGE = Regex("(?i)(?:^|[ ._-])(?:S|Season[ ._-]*)(\\d{1,3})[ ._]*-[ ._]*(?:S|Season[ ._-]*)?(\\d{1,3})(?=$|[ ._-])")
    private const val MAX_SEASON_SPAN = 50

    /** A one-episode title with its episode left out, and that episode: an upload's other episodes share the first. */
    fun episodeTemplate(title: String): Pair<String, Int>? {
        val matches = EPISODES.flatMap { it.findAll(title).toList() }
        val match = matches.singleOrNull()?.takeIf { moreEpisodes(it, title).isEmpty() } ?: return null
        val rest = title.substring(match.range.last + 1)
        val tags = RELEASE_TAG.find(rest)?.let { rest.substring(it.range.first) } ?: rest
        return title.substring(0, match.range.first) + "S${match.groupValues[1].toInt()}E?" + tags to match.groupValues[2].toInt()
    }

    /** The seasons a release title names without naming an episode: a season pack. */
    fun packSeasons(title: String): List<Int> {
        if (EPISODES.any { it.containsMatchIn(title) }) return emptyList()
        val spanned = SEASON_RANGE.findAll(title).flatMap {
            val first = it.groupValues[1].toInt()
            val last = it.groupValues[2].toInt()
            if (last > first && last - first < MAX_SEASON_SPAN) (first..last).asSequence() else sequenceOf(first, last)
        }
        return (spanned + SEASON.findAll(title).map { it.groupValues[1].toInt() }).distinct().toList()
    }

    private fun names(episode: Int, match: MatchResult, title: String): Boolean {
        var previous = match.groupValues[2].toInt()
        if (episode == previous) return true
        for ((number, ranged) in moreEpisodes(match, title)) {
            if (episode == number || ranged && episode in previous..number) return true
            previous = number
        }
        return false
    }

    private fun moreEpisodes(match: MatchResult, title: String): List<Pair<Int, Boolean>> {
        val first = match.groupValues[2]
        val more = match.groupValues[3]
        val after = match.groups[2]?.range?.last ?: return emptyList()
        if (CLOCK_NAME.containsMatchIn(title.substring(after + 1))) return emptyList()
        var previous = first.toInt()
        val episodes = mutableListOf<Pair<Int, Boolean>>()
        for (next in NEXT_EPISODE.findAll(more)) {
            val separator = next.groupValues[1]
            val number = next.groupValues[2].toInt()
            val marked = separator.contains('E', ignoreCase = true)
            if (number <= previous || !marked && next.groupValues[2].length < first.length) break
            val delimiter = separator.trimStart(' ', '.', '_')
            episodes += number to (delimiter.startsWith('-') || delimiter.startsWith("to", ignoreCase = true))
            previous = number
        }
        return episodes
    }

    private val ARTICLES = setOf("the", "a", "an")
    private val YEAR = Regex("(?:19|20)\\d{2}")
    private val EPISODE_NUMBER = Regex("s\\d{1,3}(?:e\\d{1,4})*|e\\d{1,4}|ep\\d{1,4}|\\d{1,2}x\\d{1,3}")
    private val RESOLUTION_WORD = Regex("\\d{3,4}[pi]|[48]k")
    private val DAY_OR_MONTH = Regex("\\d{1,2}")
    private val COUNTRY_TAGS = mapOf("us" to "US", "uk" to "GB", "au" to "AU", "ca" to "CA", "nz" to "NZ")
    const val MIN_NAMESAKE_VOTES = 10
    const val NAMESAKE_VOTE_RATIO = 10
    private val RELEASE_MARKER = Regex("(?:19|20)\\d{2}|s\\d{1,3}(?:e\\d{1,4})*|e\\d{1,4}|\\d{1,2}x\\d{1,3}|" +
        "\\d{3,4}[pi]|[48]k|\\d{1,2}bit|season|complete")
    private val RELEASE_TAGS = setOf("german", "french", "truefrench", "vostfr", "ita", "italian", "spanish",
        "castellano", "latino", "multi", "dl", "dual", "dubbed", "subbed", "nordic", "dutch", "polish", "russian",
        "hindi", "korean", "japanese", "bluray", "bdrip", "brrip", "webrip", "web", "webdl", "hdtv", "hdrip",
        "dvdrip", "dvd", "remux", "uhd", "hdr", "hdr10", "dv", "dovi", "sdr", "x264", "x265", "h264", "h265",
        "hevc", "avc", "xvid", "av1", "imax", "extended", "unrated", "remastered", "proper", "repack", "internal",
        "limited", "directors", "uncut", "theatrical", "cam", "ts", "telesync", "hdcam", "dvdscr", "screener",
        "3d", "amzn", "nf", "dsnp", "hmax", "atvp", "us", "uk", "au", "ca", "nz")

    /** Spells [value] the way release names do: Latin letters without accents and no apostrophes. */
    fun releaseSpelling(value: String, umlauts: Boolean = true): String {
        val letters = buildString {
            for (c in value) {
                val lower = c.lowercaseChar()
                val spelled = (if (umlauts) UMLAUTS[lower] else null) ?: LETTERS[lower]
                if (spelled == null) append(c)
                else append(if (c.isUpperCase()) spelled.replaceFirstChar { it.uppercaseChar() } else spelled)
            }
        }
        return LatinText.withoutAccents(letters).replace(APOSTROPHES, "")
    }

    private fun words(value: String, umlauts: Boolean = true) = releaseSpelling(value, umlauts).lowercase()
        .replace("&", " and ").replace(NON_WORD, " ").trim()

    fun hasLatinLetter(value: String) = value.any { LatinText.isLatinLetter(it) }

    private val UMLAUTS = mapOf('ä' to "ae", 'ö' to "oe", 'ü' to "ue", 'ø' to "oe")
    private val LETTERS = mapOf('ß' to "ss", 'æ' to "ae", 'œ' to "oe", 'ø' to "o", 'đ' to "d", 'ð' to "d",
        'ł' to "l", 'þ' to "th", 'ı' to "i")

    fun withoutDuplicates(releases: List<UsenetRelease>, config: UsenetSourceConfiguration, now: Long = currentTimeMillis(),
        seasonEpisodes: Map<Int, Int>? = null): List<UsenetRelease> {
        val order = config.indexers.mapIndexed { i, indexer -> indexer.id to i }.toMap()
        fun name(release: UsenetRelease) = release.title.lowercase().replace(NON_WORD, " ").trim()
        // Preferred languages and categories first, then indexer priority and list order.
        val byIndexer = compareBy<UsenetRelease> { order[it.indexerId] ?: Int.MAX_VALUE }
        val copyOrder = UsenetResultOrder(config, seasonEpisodes).comparator?.then(byIndexer) ?: byIndexer
        return releases.groupBy(::name).values.map { copies ->
            if (copies.size == 1) return@map copies.first()
            copies.filter { arrange(listOf(it), config, now, seasonEpisodes).isNotEmpty() }.ifEmpty { copies }
                .minWith(copyOrder)
        }
    }

    /** Sizes compare as shown (two decimals of GB), so a tie in the list is a tie in the sort. */
    private fun sizeAsShown(bytes: Long): Long = if (bytes <= 0) 0 else (bytes * 100.0 / (1024.0 * 1024 * 1024)).toLong()

    /** Filters and sorts; [rank] orders before the sort and before the result limit. */
    fun arrange(releases: List<UsenetRelease>, config: UsenetSourceConfiguration, now: Long = currentTimeMillis(),
        seasonEpisodes: Map<Int, Int>? = null, rank: (UsenetRelease) -> Int = { 0 }): List<UsenetRelease> {
        val priority = config.indexers.associate { it.id to it.priority }
        val preferences = UsenetResultOrder(config, seasonEpisodes)
        val filtered = releases.filter {
            if (it.passworded) return@filter false
            // Included values keep a release through the other rules and limits; filters hide the rest.
            if (preferences.includes(it)) return@filter true
            if (!preferences.allows(it)) return@filter false
            (!config.excludeLowQuality || !it.lowQuality) && (!config.excludeFullDisc || !it.fullDisc) &&
                (config.minResolution == 0 || it.resolution >= config.minResolution) &&
                (config.maxSizeGb == 0 || it.episodeSize(seasonEpisodes) in 1..config.maxSizeGb.toLong() * 1024 * 1024 * 1024) &&
                (config.maxAgeDays == 0 || it.publishedAt > 0 && now - it.publishedAt <= config.maxAgeDays.toLong() * 86400000)
        }
        fun shownSize(release: UsenetRelease) = sizeAsShown(release.episodeSize(seasonEpisodes))
        val primary: Comparator<UsenetRelease> = when (config.sort) {
            UsenetSort.QUALITY -> compareByDescending<UsenetRelease> { it.resolution }.thenByDescending(::shownSize)
            UsenetSort.LARGEST -> compareByDescending(::shownSize)
            UsenetSort.SMALLEST -> compareBy { if (it.episodeSize(seasonEpisodes) > 0) shownSize(it) else Long.MAX_VALUE }
            UsenetSort.NEWEST -> compareByDescending { it.publishedAt }
            UsenetSort.INDEXER -> compareBy { priority[it.indexerId] ?: Int.MAX_VALUE }
        }
        return filtered.sortedWith(compareBy(rank).then(preferences.comparator?.then(primary) ?: primary).thenBy { priority[it.indexerId] ?: Int.MAX_VALUE }
            .thenByDescending { it.resolution }.thenByDescending { it.episodeSize(seasonEpisodes) }.thenBy { it.title }.thenBy { it.nzbUrl })
            .distinctBy { it.nzbUrl }.take(config.resultLimit)
    }

    private fun document(xml: String): XmlElement {
        val root = MiniXml.parse(xml)
        if (root.localName == "error") {
            val code = root.attr("code")
            if (code in setOf("429", "500", "501")) throw NewznabQuotaException()
            if (code in setOf("100", "101", "102")) throw NewznabAuthException()
            if (code in setOf("200", "201", "202", "203")) throw NewznabUnsupportedSearchException()
            error("Indexer returned an API error")
        }
        return root
    }

    /** A key check's search: results, or a search refused only for its parameters, accept the key. */
    fun requireSearchAnswer(xml: String) {
        val root = try { document(xml) } catch (_: NewznabUnsupportedSearchException) { return }
        require(root.localName == "rss") { "Invalid indexer search response" }
    }

    /** Some indexers pair an HTTP error status with a Newznab quota or authentication error document. */
    fun throwIfKnownError(xml: String) {
        try { document(xml) }
        catch (e: NewznabQuotaException) { throw e }
        catch (e: NewznabAuthException) { throw e }
        catch (_: Exception) { }
    }
}
