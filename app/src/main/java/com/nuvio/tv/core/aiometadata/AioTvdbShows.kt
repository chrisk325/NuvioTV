package com.nuvio.tv.core.aiometadata

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What TVDB offers for one show: its episode orders and whether its seasons are numbered by year. */
data class AioTvdbShowInfo(
    val tvdbId: String,
    val name: String,
    val year: String?,
    val orders: List<AioTvdbSeasonType>,
    val yearSeasons: Boolean,
) {
    val displayName: String get() = year?.let { "$name ($it)" } ?: name
}

/** The outcome of importing a per-show settings list. */
data class AioTvdbImportResult(val applied: Int, val skipped: List<String>)

/** AIOMetadata's per-show TVDB settings: one show's own episode order or season numbering. */
object AioTvdbShows {
    private val json = Json { prettyPrint = true }

    /** Looks a show up on TVDB, or null when TVDB has no such show (or no key is set). */
    suspend fun lookup(tvdbId: String): AioTvdbShowInfo? {
        val id = tvdbId.trim().removePrefix("tvdb:").takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: return null
        val settings = AioMetadataRepository.snapshot()
        if (settings.tvdbApiKey.isBlank()) return null
        val data = try {
            AioHttp.tvdbOrNull(settings, "/series/$id/extended?short=true")?.obj("data")
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        } ?: return null
        val seasons = data.objects("seasons")
        val types = seasons.mapNotNull { it.obj("type")?.str("type") }.toSet()
        val orders = AioTvdbSeasonType.entries.filter { it.apiValue in types || it == AioTvdbSeasonType.DEFAULT && "official" in types }
        return AioTvdbShowInfo(
            tvdbId = id,
            name = data.str("name") ?: "TVDB $id",
            year = data.str("year") ?: data.str("firstAired")?.take(4),
            orders = orders,
            yearSeasons = seasons.any { (it.int("number") ?: 0) > 1900 },
        )
    }

    fun setOrder(tvdbId: String, order: AioTvdbSeasonType?, name: String? = null) = AioMetadataRepository.update { settings ->
        settings.copy(
            tvdbEpisodeOrders = if (order == null) settings.tvdbEpisodeOrders - tvdbId else settings.tvdbEpisodeOrders + (tvdbId to order),
            tvdbShowNames = name?.let { settings.tvdbShowNames + (tvdbId to it) } ?: settings.tvdbShowNames,
        )
    }

    fun setNumbering(tvdbId: String, numbering: AioSeasonNumbering?, name: String? = null) = AioMetadataRepository.update { settings ->
        settings.copy(
            tvdbShowSeasonNumbering = if (numbering == null) {
                settings.tvdbShowSeasonNumbering - tvdbId
            } else {
                settings.tvdbShowSeasonNumbering + (tvdbId to numbering)
            },
            tvdbShowNames = name?.let { settings.tvdbShowNames + (tvdbId to it) } ?: settings.tvdbShowNames,
        )
    }

    fun remove(tvdbId: String) = AioMetadataRepository.update { settings ->
        settings.copy(
            tvdbEpisodeOrders = settings.tvdbEpisodeOrders - tvdbId,
            tvdbShowSeasonNumbering = settings.tvdbShowSeasonNumbering - tvdbId,
            tvdbShowNames = settings.tvdbShowNames - tvdbId,
        )
    }

    /** The shows that have their own settings, in TVDB id order. */
    fun shows(settings: AioMetadataSettings): List<String> =
        (settings.tvdbEpisodeOrders.keys + settings.tvdbShowSeasonNumbering.keys).distinct().sortedBy { it.toLongOrNull() ?: Long.MAX_VALUE }

    /** The list as AIOMetadata exports it: `[{ "tvdbId", "name", "order", "seasons" }]`. */
    fun exportJson(settings: AioMetadataSettings): String = json.encodeToString(
        JsonArray.serializer(),
        buildJsonArray {
            shows(settings).forEach { id ->
                add(
                    buildJsonObject {
                        put("tvdbId", id)
                        settings.tvdbShowNames[id]?.let { put("name", it) }
                        settings.tvdbEpisodeOrders[id]?.let { put("order", it.apiValue) }
                        settings.tvdbShowSeasonNumbering[id]?.let { put("seasons", it.name.lowercase()) }
                    },
                )
            }
        },
    )

    /** Imports a list in AIOMetadata's format, checking each show on TVDB as AIOMetadata does. */
    suspend fun importJson(text: String): AioTvdbImportResult {
        val parsed = try {
            Json.parseToJsonElement(text) as? JsonArray
        } catch (_: Throwable) {
            null
        } ?: throw IllegalArgumentException("expected a list of { \"tvdbId\", \"order\" or \"seasons\" } entries")
        val skipped = mutableListOf<String>()
        val gate = Semaphore(4)
        val accepted = coroutineScope {
            parsed.mapIndexed { index, raw ->
                async {
                    val entry = raw as? JsonObject
                    val tvdbId = entry?.let { (it["tvdbId"] as? JsonPrimitive)?.content?.trim()?.removePrefix("tvdb:") }
                    if (entry == null || tvdbId.isNullOrEmpty() || !tvdbId.all(Char::isDigit)) {
                        synchronizedAdd(skipped, "entry ${index + 1} (no tvdbId)")
                        return@async null
                    }
                    val order = entry.str("order")?.let { value -> AioTvdbSeasonType.entries.firstOrNull { it.apiValue == value } }
                    val seasons = entry.str("seasons")?.let { value -> AioSeasonNumbering.entries.firstOrNull { it.name.equals(value, true) } }
                    if (order == null && seasons == null) {
                        synchronizedAdd(skipped, "$tvdbId (no order or seasons)")
                        return@async null
                    }
                    val info = gate.withPermit { lookup(tvdbId) }
                    when {
                        info == null -> synchronizedAdd(skipped, "$tvdbId (not found on TVDB)").let { null }
                        order != null && order !in info.orders -> synchronizedAdd(skipped, "${info.displayName} (no ${order.apiValue})").let { null }
                        seasons != null && !info.yearSeasons -> synchronizedAdd(skipped, "${info.displayName} (no year seasons)").let { null }
                        else -> Triple(info, order, seasons)
                    }
                }
            }.awaitAll().filterNotNull()
        }
        if (accepted.isNotEmpty()) {
            AioMetadataRepository.update { settings ->
                var orders = settings.tvdbEpisodeOrders
                var numbering = settings.tvdbShowSeasonNumbering
                var names = settings.tvdbShowNames
                accepted.forEach { (info, order, seasons) ->
                    order?.let { orders = orders + (info.tvdbId to it) }
                    seasons?.let { numbering = numbering + (info.tvdbId to it) }
                    names = names + (info.tvdbId to info.displayName)
                }
                settings.copy(tvdbEpisodeOrders = orders, tvdbShowSeasonNumbering = numbering, tvdbShowNames = names)
            }
        }
        return AioTvdbImportResult(accepted.size, skipped)
    }

    private val skippedLock = Any()

    private fun synchronizedAdd(list: MutableList<String>, value: String) {
        synchronized(skippedLock) { list += value }
    }
}
