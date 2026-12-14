package com.nuvio.tv.core.aiometadata

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A value a catalog's genre extra offers, with the provider id behind it. */
internal data class AioOption(val id: String, val name: String)

/**
 * The option lists AIOMetadata fetches for its manifest: TMDB genres and languages, TVDB genres,
 * MyAnimeList genres, studios and seasons. They are fetched once per language and key; until then
 * the static fallbacks are offered.
 */
internal data class AioOptionLists(
    val signature: String = "",
    val tmdbMovieGenres: List<AioOption> = emptyList(),
    val tmdbSeriesGenres: List<AioOption> = emptyList(),
    val tmdbLanguages: List<AioOption> = emptyList(),
    val tvdbGenres: List<AioOption> = emptyList(),
    val malGenres: List<AioOption> = emptyList(),
    val malStudios: List<AioOption> = emptyList(),
    val malSeasons: List<String> = emptyList(),
    /** LumiereDB's genres, labelled as AIOMetadata shows them ("Sci-Fi"); lowercased they are its slugs. */
    val lumiereMovieGenres: List<String> = emptyList(),
    val lumiereSeriesGenres: List<String> = emptyList(),
) {
    val loadedCount: Int
        get() = tmdbMovieGenres.size + tmdbSeriesGenres.size + tmdbLanguages.size + tvdbGenres.size +
            malGenres.size + malStudios.size + malSeasons.size + lumiereMovieGenres.size + lumiereSeriesGenres.size
}

internal object AioOptions {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _lists = MutableStateFlow(AioOptionLists())
    val lists: StateFlow<AioOptionLists> = _lists.asStateFlow()
    private var job: Job? = null

    private fun signature(settings: AioMetadataSettings): String =
        listOf(settings.language, settings.tmdbApiKey, settings.tvdbApiKey, settings.sfw.toString(), settings.lumiereApiBase).joinToString("|")

    /** Fetches the lists for [settings] unless they are loaded or loading; [onLoaded] runs after. */
    fun prefetch(settings: AioMetadataSettings, onLoaded: () -> Unit) {
        val signature = signature(settings)
        if (_lists.value.signature == signature && _lists.value.loadedCount > 0) return
        if (job?.isActive == true && pendingSignature == signature) return
        pendingSignature = signature
        job?.cancel()
        job = scope.launch {
            val loaded = load(settings, signature)
            _lists.value = loaded
            onLoaded()
        }
    }

    private var pendingSignature: String? = null

    /** The lists for [settings], fetching them now when they are not loaded. */
    suspend fun current(settings: AioMetadataSettings): AioOptionLists {
        val signature = signature(settings)
        val loaded = _lists.value
        if (loaded.signature == signature && loaded.loadedCount > 0) return loaded
        return load(settings, signature).also { _lists.value = it }
    }

    private suspend fun load(settings: AioMetadataSettings, signature: String): AioOptionLists = coroutineScope {
        val movieGenres = async { attempt { tmdbGenres(settings, "movie") } }
        val seriesGenres = async { attempt { tmdbGenres(settings, "tv") } }
        val languages = async { attempt { tmdbLanguages(settings) } }
        val tvdbGenres = async { if (settings.tvdbApiKey.isBlank()) emptyList() else attempt { tvdbGenres(settings) } }
        val malGenres = async { attempt { malGenres(settings) } }
        val malStudios = async { attempt { malStudios() } }
        val malSeasons = async { attempt { malSeasons() } }
        val lumiereGenres = async {
            if (settings.lumiereApiBase.isBlank()) emptyMap() else attemptMap { lumiereGenres(settings) }
        }
        AioOptionLists(
            signature = signature,
            tmdbMovieGenres = movieGenres.await(),
            tmdbSeriesGenres = seriesGenres.await(),
            tmdbLanguages = languages.await(),
            tvdbGenres = tvdbGenres.await(),
            malGenres = malGenres.await(),
            malStudios = malStudios.await(),
            malSeasons = malSeasons.await(),
            lumiereMovieGenres = lumiereGenres.await()["movie"].orEmpty(),
            lumiereSeriesGenres = lumiereGenres.await()["series"].orEmpty(),
        )
    }

    private suspend fun attemptMap(block: suspend () -> Map<String, List<String>>): Map<String, List<String>> = try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        InAppLogger.warn("AIOMetadata", "LumiereDB genres failed: ${InAppLogger.throwableSummary(error)}")
        emptyMap()
    }

    /** AIOMetadata's fetchLumiereGenres: each type's genre slugs, sorted, as labels. */
    private suspend fun lumiereGenres(settings: AioMetadataSettings): Map<String, List<String>> {
        val types = AioHttp.getObject("${AioLumiere.base(settings)}/discover/options").obj("types")
            ?: error("LumiereDB returned no discover options")
        fun values(key: String): List<String> =
            types.obj(key)?.objects("genres").orEmpty().mapNotNull { it.str("value")?.takeIf(String::isNotEmpty) }
                .sorted().map(AioLumiere::genreLabel)
        return mapOf("movie" to values("movies"), "series" to values("series"))
    }

    private suspend fun <T> attempt(block: suspend () -> List<T>): List<T> = try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        InAppLogger.warn("AIOMetadata", "option list failed: ${InAppLogger.throwableSummary(error)}")
        emptyList()
    }

    private suspend fun tmdbGenres(settings: AioMetadataSettings, media: String): List<AioOption> =
        AioHttp.tmdb(settings, "/genre/$media/list").objects("genres").mapNotNull { genre ->
            val id = genre.int("id") ?: return@mapNotNull null
            AioOption(id.toString(), genre.str("name") ?: return@mapNotNull null)
        }.sortedBy { it.name }

    /** AIOMetadata's setOrderLanguage: by English name, the user's language first. */
    private suspend fun tmdbLanguages(settings: AioMetadataSettings): List<AioOption> {
        val element = AioHttp.getJson(
            "${AioHttp.TMDB_BASE}/configuration/languages?api_key=${AioHttp.tmdbKey(settings).aioPercentEncode()}",
        )
        val sorted = (element as? kotlinx.serialization.json.JsonArray)?.objects().orEmpty().mapNotNull { language ->
            val code = language.str("iso_639_1") ?: return@mapNotNull null
            val name = language.str("english_name") ?: return@mapNotNull null
            AioOption(code, name)
        }.sortedBy { it.name }.toMutableList()
        val index = sorted.indexOfFirst { it.id == settings.lang2() }
        if (index > 0) sorted.add(0, sorted.removeAt(index))
        return sorted.distinctBy { it.name }
    }

    private suspend fun tvdbGenres(settings: AioMetadataSettings): List<AioOption> =
        AioHttp.tvdb(settings, "/genres").objects("data").mapNotNull { genre ->
            val id = genre.int("id") ?: return@mapNotNull null
            AioOption(id.toString(), genre.str("name") ?: return@mapNotNull null)
        }.sortedBy { it.name }

    private suspend fun malGenres(settings: AioMetadataSettings): List<AioOption> {
        val explicit = setOf("Hentai", "Erotica")
        return AioHttp.jikan("/genres/anime").objects("data").mapNotNull { genre ->
            val id = genre.int("mal_id") ?: return@mapNotNull null
            val name = genre.str("name") ?: return@mapNotNull null
            if (settings.sfw && name in explicit) return@mapNotNull null
            AioOption(id.toString(), name)
        }.distinctBy { it.id }.sortedBy { it.name }
    }

    /** AIOMetadata lists studios by MyAnimeList favorites. */
    private suspend fun malStudios(): List<AioOption> {
        val studios = mutableListOf<AioOption>()
        for (page in 1..4) {
            val response = AioHttp.jikan("/producers?order_by=favorites&sort=desc&page=$page&limit=25")
            studios += response.objects("data").mapNotNull { producer ->
                val id = producer.int("mal_id") ?: return@mapNotNull null
                val name = producer.objects("titles").firstOrNull { it.str("type") == "Default" }?.str("title")
                    ?: producer.objects("titles").firstNotNullOfOrNull { it.str("title") }
                    ?: return@mapNotNull null
                AioOption(id.toString(), name)
            }
            if (response.obj("pagination")?.bool("has_next_page") != true) break
        }
        return studios.distinctBy { it.id }
    }

    /** Past and current seasons newest first, then upcoming ones, as "Fall 2026". */
    private suspend fun malSeasons(): List<String> {
        val names = listOf("Winter", "Spring", "Summer", "Fall")
        val today = aioToday()
        val currentYear = today.take(4).toInt()
        val month = today.substring(5, 7).toInt() - 1
        val currentRank = currentYear * 4 + month / 3
        val entries = AioHttp.jikan("/seasons").objects("data").flatMap { yearData ->
            val year = yearData.int("year") ?: return@flatMap emptyList()
            yearData.strings("seasons").mapNotNull { season ->
                val index = names.indexOfFirst { it.equals(season, ignoreCase = true) }.takeIf { it >= 0 }
                    ?: return@mapNotNull null
                Triple(year, index, year * 4 + index)
            }
        }
        val past = entries.filter { it.third <= currentRank }.sortedByDescending { it.third }
        val future = entries.filter { it.third > currentRank }.sortedBy { it.third }
        return (past + future).map { "${names[it.second]} ${it.first}" }.distinct()
    }

    // region Static option lists

    /** Years offered by "By Year" catalogs: this year back to 1900, as AIOMetadata. */
    fun years(): List<String> {
        val current = aioCurrentYear()
        return (current downTo 1900).map(Int::toString)
    }

    val trendingWindows = listOf("Day", "Week")

    /** AIOMetadata's airing-today countries. */
    val airingCountries = listOf("AU", "BR", "CA", "DE", "FR", "GB", "IN", "NL", "PL", "PT", "SE", "US")

    val weekdays = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

    fun currentMalSeason(): String {
        val today = aioToday()
        val month = today.substring(5, 7).toInt() - 1
        return "${listOf("Winter", "Spring", "Summer", "Fall")[month / 3]} ${today.take(4)}"
    }

    // endregion
}
