@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import android.util.Base64
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.nuvio.tv.R
import com.nuvio.tv.core.aiostreams.local.AioStreamsOption
import com.nuvio.tv.core.aiostreams.local.LocalAioStreams
import com.nuvio.tv.core.aiostreams.local.LocalAioStreamsConfigRepository
import com.nuvio.tv.core.aiostreams.local.LocalAioStreamsConfigState
import com.nuvio.tv.core.aiostreams.local.atPath
import com.nuvio.tv.core.aiostreams.local.bool
import com.nuvio.tv.core.aiostreams.local.plainDescription
import com.nuvio.tv.core.aiostreams.local.string
import com.nuvio.tv.core.aiostreams.local.stringArray
import com.nuvio.tv.core.aiostreams.local.stringList
import com.nuvio.tv.core.aiostreams.local.text
import com.nuvio.tv.core.aiostreams.local.withKey
import com.nuvio.tv.core.aiostreams.local.withPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/*
 * The rest of the AIOStreams configuration on TV: addon fetching and groups, stream expressions,
 * regex, result limits, the proxy, catalogs, and the NNTP server lists inside addon and service
 * options. Each list opens under its row; selecting an entry offers what can be done with it.
 */

private fun JsonObject.objects(key: String): List<JsonObject> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

private fun JsonElement?.number(): Double? = (this as? JsonPrimitive)?.doubleOrNull

private fun numberText(value: Double?): String = when {
    value == null -> ""
    value == kotlin.math.floor(value) -> value.toLong().toString()
    else -> value.toString()
}

private fun parseNumber(text: String): JsonPrimitive? {
    val trimmed = text.trim()
    return trimmed.toLongOrNull()?.let { JsonPrimitive(it) } ?: trimmed.toDoubleOrNull()?.let { JsonPrimitive(it) }
}

private fun <T> List<T>.cfgMoved(index: Int, by: Int): List<T> {
    val target = index + by
    if (index !in indices || target !in indices) return this
    return toMutableList().apply { add(target, removeAt(index)) }
}

private fun cfgShort(text: String, max: Int = 60): String {
    val line = text.replace('\n', ' ').trim()
    return if (line.length > max) line.take(max - 1) + "…" else line
}

/** The draft's addons, as `instanceId` to name, for groups and the proxy. */
private fun presetNames(config: JsonObject, catalogNames: Map<String, String>): List<Pair<String, String>> =
    config.objects("presets").mapNotNull { preset ->
        val id = preset.string("instanceId") ?: return@mapNotNull null
        val options = preset["options"] as? JsonObject
        val name = options?.string("name")?.takeIf { it.isNotBlank() }
            ?: catalogNames[preset.string("type").orEmpty()] ?: preset.string("type") ?: id
        id to name
    }

private fun LocalAioStreamsConfigState.Ready.presetNames(): List<Pair<String, String>> =
    presetNames(draft, catalog.presets.associate { it.id to it.name })

// ---------------------------------------------------------------------------------------------
// Addon fetching: all at once, in groups, or until a condition is met

private const val FIRST_GROUP_CONDITION = "true"

internal fun LazyListScope.fetchingItems(ready: LocalAioStreamsConfigState.Ready, ui: CfgUi) {
    val config = ready.draft
    val groupsOn = config.cfgPathBool("groups", "enabled")
    val dynamicOn = !groupsOn && config.cfgPathBool("dynamicAddonFetching", "enabled")
    val mode = when {
        groupsOn -> 1
        dynamicOn -> 2
        else -> 0
    }
    item(key = "cfg_fetching_mode") {
        val title = stringResource(R.string.aiostreams_config_fetching)
        val subtitle = stringResource(R.string.aiostreams_config_fetching_description)
        val labels = listOf(
            stringResource(R.string.aiostreams_config_fetching_default),
            stringResource(R.string.aiostreams_config_fetching_groups),
            stringResource(R.string.aiostreams_config_fetching_dynamic),
        )
        SettingsActionRow(
            title = title,
            subtitle = subtitle,
            value = labels[mode],
            onClick = {
                ui.choice = CfgChoice(title, subtitle, labels.mapIndexed { i, l -> SettingsPickerOption(i, l) }, mode) { picked ->
                    cfgEdit {
                        it.withPath(listOf("groups", "enabled"), JsonPrimitive(picked == 1))
                            .withPath(listOf("dynamicAddonFetching", "enabled"), JsonPrimitive(picked == 2))
                    }
                }
            }
        )
    }
    if (dynamicOn) {
        val path = listOf("dynamicAddonFetching", "condition")
        item(key = "cfg_dynamic_condition") {
            CfgTextRow(
                ui = ui,
                title = stringResource(R.string.aiostreams_config_fetching_condition),
                subtitle = stringResource(R.string.aiostreams_config_fetching_condition_description),
                value = config.atPath(path).text().orEmpty(),
                multiline = true,
                onCommit = { value -> cfgEdit { it.withPath(path, value.ifBlank { null }?.let { v -> JsonPrimitive(v) }) } }
            )
        }
    }
    if (!groupsOn) return

    val behaviour = config.atPath(listOf("groups", "behaviour")).text() ?: "parallel"
    item(key = "cfg_groups_behaviour") {
        val title = stringResource(R.string.aiostreams_config_groups_behaviour)
        val values = listOf("parallel", "sequential")
        val labels = listOf(
            stringResource(R.string.aiostreams_config_groups_parallel),
            stringResource(R.string.aiostreams_config_groups_sequential),
        )
        val selected = values.indexOf(behaviour).coerceAtLeast(0)
        SettingsActionRow(
            title = title,
            subtitle = null,
            value = labels[selected],
            onClick = {
                ui.choice = CfgChoice(title, null, labels.mapIndexed { i, l -> SettingsPickerOption(i, l) }, selected) { i ->
                    cfgEdit { it.withPath(listOf("groups", "behaviour"), JsonPrimitive(values[i])) }
                }
            }
        )
    }
    if (behaviour != "sequential") {
        item(key = "cfg_groups_failure") {
            val title = stringResource(R.string.aiostreams_config_groups_failure)
            val values = listOf("stop", "skip", "includeFinished")
            val labels = listOf(
                stringResource(R.string.aiostreams_config_groups_failure_stop),
                stringResource(R.string.aiostreams_config_groups_failure_skip),
                stringResource(R.string.aiostreams_config_groups_failure_finished),
            )
            val current = config.atPath(listOf("groups", "onConditionFailure")).text() ?: "stop"
            val selected = values.indexOf(current).coerceAtLeast(0)
            SettingsActionRow(
                title = title,
                subtitle = null,
                value = labels[selected],
                onClick = {
                    ui.choice = CfgChoice(title, null, labels.mapIndexed { i, l -> SettingsPickerOption(i, l) }, selected) { i ->
                        cfgEdit { it.withPath(listOf("groups", "onConditionFailure"), JsonPrimitive(values[i])) }
                    }
                }
            )
        }
    }

    val groupingsPath = listOf("groups", "groupings")
    val groupings = (config.atPath(groupingsPath) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val names = ready.presetNames()
    fun write(next: List<JsonElement>) = cfgEdit { it.withPath(groupingsPath, JsonArray(next)) }

    groupings.forEachIndexed { index, group ->
        val addons = group.stringList("addons")
        val condition = group.string("condition").orEmpty()
        item(key = "cfg_group_$index") {
            val title = stringResource(R.string.aiostreams_config_group, index + 1)
            val addonNames = addons.map { id -> names.firstOrNull { it.first == id }?.second ?: id }
            val actions = listOf(
                stringResource(R.string.aiostreams_config_group_addons),
                stringResource(R.string.aiostreams_config_group_condition),
                stringResource(R.string.aiostreams_config_move_up),
                stringResource(R.string.aiostreams_config_move_down),
                stringResource(R.string.aiostreams_config_remove),
            )
            val conditionTitle = stringResource(R.string.aiostreams_config_group_condition)
            val conditionHint = stringResource(R.string.aiostreams_config_group_condition_description)
            SettingsActionRow(
                title = title,
                subtitle = addonNames.joinToString(", ").ifBlank { stringResource(R.string.aiostreams_config_group_no_addons) },
                value = cfgShort(condition, 28),
                onClick = {
                    ui.choice = CfgChoice(title, null, actions.mapIndexed { i, l -> SettingsPickerOption(i, l) }, -1) { action ->
                        when (action) {
                            0 -> {
                                // An addon belongs to one group at most.
                                val taken = groupings.filterIndexed { i, _ -> i != index }.flatMap { it.stringList("addons") }.toSet()
                                val choices = names.filter { it.first !in taken }
                                ui.multi = CfgMulti(
                                    title = title,
                                    subtitle = null,
                                    labels = choices.map { it.second },
                                    selected = choices.indices.filter { choices[it].first in addons },
                                    ordered = false
                                ) { picked ->
                                    val next = groupings.toMutableList<JsonElement>()
                                    next[index] = group.withKey("addons", JsonArray(picked.map { JsonPrimitive(choices[it].first) }))
                                    write(next)
                                }
                            }
                            1 -> ui.text = AioTextInput(conditionTitle, conditionHint, condition, false) { value ->
                                val next = groupings.toMutableList<JsonElement>()
                                next[index] = group.withKey("condition", JsonPrimitive(value.ifBlank { FIRST_GROUP_CONDITION }))
                                write(next)
                            }.also { it.multiline = true }
                            2 -> write(groupings.cfgMoved(index, -1))
                            3 -> write(groupings.cfgMoved(index, 1))
                            else -> write(groupings.filterIndexed { i, _ -> i != index })
                        }
                    }
                }
            )
        }
    }
    item(key = "cfg_group_add") {
        SettingsActionRow(
            title = stringResource(R.string.aiostreams_config_group_add),
            subtitle = stringResource(R.string.aiostreams_config_group_add_description),
            onClick = {
                val entry = JsonObject(
                    mapOf(
                        "addons" to JsonArray(emptyList()),
                        "condition" to JsonPrimitive(FIRST_GROUP_CONDITION)
                    )
                )
                write(groupings + entry)
            }
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Stream expressions and regex: lists of entries of a few shapes

private enum class EntryShape { TEXT, EXPRESSION, RANKED_EXPRESSION, NAMED_REGEX, RANKED_REGEX }

private class ListSpec(val field: String, val label: Int, val shape: EntryShape, val multiline: Boolean = false)

private val EXPRESSION_LISTS = listOf(
    ListSpec("excludedStreamExpressions", R.string.aiostreams_config_filter_excluded, EntryShape.EXPRESSION, true),
    ListSpec("requiredStreamExpressions", R.string.aiostreams_config_filter_required, EntryShape.EXPRESSION, true),
    ListSpec("includedStreamExpressions", R.string.aiostreams_config_filter_included, EntryShape.EXPRESSION, true),
    ListSpec("preferredStreamExpressions", R.string.aiostreams_config_filter_preferred, EntryShape.EXPRESSION, true),
    ListSpec("rankedStreamExpressions", R.string.aiostreams_config_ranked, EntryShape.RANKED_EXPRESSION, true),
)

private val EXPRESSION_SYNC_LISTS = listOf(
    ListSpec("syncedExcludedStreamExpressionUrls", R.string.aiostreams_config_synced_excluded, EntryShape.TEXT),
    ListSpec("syncedRequiredStreamExpressionUrls", R.string.aiostreams_config_synced_required, EntryShape.TEXT),
    ListSpec("syncedIncludedStreamExpressionUrls", R.string.aiostreams_config_synced_included, EntryShape.TEXT),
    ListSpec("syncedPreferredStreamExpressionUrls", R.string.aiostreams_config_synced_preferred, EntryShape.TEXT),
    ListSpec("syncedRankedStreamExpressionUrls", R.string.aiostreams_config_synced_ranked, EntryShape.TEXT),
)

private val REGEX_LISTS = listOf(
    ListSpec("excludedRegexPatterns", R.string.aiostreams_config_filter_excluded, EntryShape.TEXT),
    ListSpec("requiredRegexPatterns", R.string.aiostreams_config_filter_required, EntryShape.TEXT),
    ListSpec("includedRegexPatterns", R.string.aiostreams_config_filter_included, EntryShape.TEXT),
    ListSpec("preferredRegexPatterns", R.string.aiostreams_config_filter_preferred, EntryShape.NAMED_REGEX),
    ListSpec("rankedRegexPatterns", R.string.aiostreams_config_ranked, EntryShape.RANKED_REGEX),
)

private val REGEX_SYNC_LISTS = listOf(
    ListSpec("syncedExcludedRegexUrls", R.string.aiostreams_config_synced_excluded, EntryShape.TEXT),
    ListSpec("syncedRequiredRegexUrls", R.string.aiostreams_config_synced_required, EntryShape.TEXT),
    ListSpec("syncedIncludedRegexUrls", R.string.aiostreams_config_synced_included, EntryShape.TEXT),
    ListSpec("syncedPreferredRegexUrls", R.string.aiostreams_config_synced_preferred, EntryShape.TEXT),
    ListSpec("syncedRankedRegexUrls", R.string.aiostreams_config_synced_ranked, EntryShape.TEXT),
)

private fun mainField(shape: EntryShape): String? = when (shape) {
    EntryShape.TEXT -> null
    EntryShape.EXPRESSION, EntryShape.RANKED_EXPRESSION -> "expression"
    EntryShape.NAMED_REGEX, EntryShape.RANKED_REGEX -> "pattern"
}

private fun newEntry(shape: EntryShape, main: String): JsonElement = when (shape) {
    EntryShape.TEXT -> JsonPrimitive(main)
    EntryShape.EXPRESSION -> JsonObject(mapOf("expression" to JsonPrimitive(main), "enabled" to JsonPrimitive(true)))
    EntryShape.RANKED_EXPRESSION -> JsonObject(
        mapOf("expression" to JsonPrimitive(main), "score" to JsonPrimitive(0), "enabled" to JsonPrimitive(true))
    )
    EntryShape.NAMED_REGEX -> JsonObject(mapOf("name" to JsonPrimitive(""), "pattern" to JsonPrimitive(main)))
    EntryShape.RANKED_REGEX -> JsonObject(
        mapOf("pattern" to JsonPrimitive(main), "name" to JsonPrimitive(""), "score" to JsonPrimitive(0))
    )
}

internal fun LazyListScope.expressionItems(ready: LocalAioStreamsConfigState.Ready, ui: CfgUi) {
    cfgHeader("cfg_h_expressions", R.string.aiostreams_config_section_expressions)
    item(key = "cfg_expressions_note") { CfgNote(null, stringResource(R.string.aiostreams_config_expressions_note)) }
    EXPRESSION_LISTS.forEach { entryListItems(ready.draft, ui, it, "expr") }
    EXPRESSION_SYNC_LISTS.forEach { entryListItems(ready.draft, ui, it, "expr") }
}

internal fun LazyListScope.regexItems(ready: LocalAioStreamsConfigState.Ready, ui: CfgUi) {
    cfgHeader("cfg_h_regex", R.string.aiostreams_config_section_regex)
    item(key = "cfg_regex_note") { CfgNote(null, stringResource(R.string.aiostreams_config_regex_note)) }
    REGEX_LISTS.forEach { entryListItems(ready.draft, ui, it, "regex") }
    REGEX_SYNC_LISTS.forEach { entryListItems(ready.draft, ui, it, "regex") }
}

private fun LazyListScope.entryListItems(config: JsonObject, ui: CfgUi, spec: ListSpec, group: String) {
    val entries = (config[spec.field] as? JsonArray).orEmpty().toList()
    val expandKey = "$group:${spec.field}"
    fun write(next: List<JsonElement>) = cfgEdit { it.withKey(spec.field, JsonArray(next).takeIf { a -> a.isNotEmpty() }) }

    item(key = "cfg_$expandKey") {
        SettingsActionRow(
            title = stringResource(spec.label),
            subtitle = null,
            value = if (entries.isEmpty()) {
                stringResource(R.string.aiostreams_config_filter_none)
            } else {
                stringResource(R.string.aiostreams_config_entry_count, entries.size)
            },
            onClick = { ui.toggle(expandKey) }
        )
    }
    if (!ui.isOpen(expandKey)) return
    val main = mainField(spec.shape)
    entries.forEachIndexed { index, entry ->
        val obj = entry as? JsonObject
        val text = if (main == null) entry.text().orEmpty() else obj?.string(main).orEmpty()
        val name = obj?.string("name")?.takeIf { it.isNotBlank() }
        val score = obj?.get("score").number()
        val enabled = obj?.bool("enabled") != false
        item(key = "cfg_${expandKey}_$index") {
            val labels = buildList {
                add(0 to stringResource(R.string.aiostreams_config_entry_edit))
                if (spec.shape == EntryShape.NAMED_REGEX || spec.shape == EntryShape.RANKED_REGEX) {
                    add(1 to stringResource(R.string.aiostreams_config_entry_name))
                }
                if (spec.shape == EntryShape.RANKED_EXPRESSION || spec.shape == EntryShape.RANKED_REGEX) {
                    add(2 to stringResource(R.string.aiostreams_config_entry_score))
                }
                if (spec.shape == EntryShape.EXPRESSION || spec.shape == EntryShape.RANKED_EXPRESSION) {
                    add(3 to stringResource(if (enabled) R.string.aiostreams_config_entry_turn_off else R.string.aiostreams_config_entry_turn_on))
                }
                add(4 to stringResource(R.string.aiostreams_config_move_up))
                add(5 to stringResource(R.string.aiostreams_config_move_down))
                add(6 to stringResource(R.string.aiostreams_config_remove))
            }
            val editTitle = stringResource(spec.label)
            val nameTitle = stringResource(R.string.aiostreams_config_entry_name)
            val scoreTitle = stringResource(R.string.aiostreams_config_entry_score)
            val scoreHint = stringResource(R.string.aiostreams_config_entry_score_description)
            val value = when {
                score != null -> numberText(score)
                spec.shape == EntryShape.EXPRESSION || spec.shape == EntryShape.RANKED_EXPRESSION ->
                    stringResource(if (enabled) R.string.aiostreams_config_on else R.string.aiostreams_config_off)
                else -> null
            }
            SettingsActionRow(
                title = name ?: cfgShort(text).ifBlank { "—" },
                subtitle = if (name != null) cfgShort(text, 90) else null,
                value = value,
                onClick = {
                    ui.choice = CfgChoice(editTitle, cfgShort(text, 90), labels.map { SettingsPickerOption(it.first, it.second) }, -1) { action ->
                        fun replace(next: JsonElement) = write(entries.toMutableList().also { it[index] = next })
                        when (action) {
                            0 -> ui.text = AioTextInput(editTitle, null, text, false) { typed ->
                                if (typed.isNotBlank()) {
                                    replace(if (main == null || obj == null) JsonPrimitive(typed) else obj.withKey(main, JsonPrimitive(typed)))
                                }
                            }.also { it.multiline = spec.multiline }
                            1 -> ui.text = AioTextInput(nameTitle, null, name.orEmpty(), false) { typed ->
                                obj?.let { replace(it.withKey("name", JsonPrimitive(typed))) }
                            }
                            2 -> ui.text = AioTextInput(scoreTitle, scoreHint, numberText(score), false) { typed ->
                                val parsed = parseNumber(typed) ?: JsonPrimitive(0)
                                obj?.let { replace(it.withKey("score", parsed)) }
                            }
                            3 -> obj?.let { replace(it.withKey("enabled", JsonPrimitive(!enabled))) }
                            4 -> write(entries.cfgMoved(index, -1))
                            5 -> write(entries.cfgMoved(index, 1))
                            else -> write(entries.filterIndexed { i, _ -> i != index })
                        }
                    }
                }
            )
        }
    }
    item(key = "cfg_${expandKey}_add") {
        val title = stringResource(spec.label)
        SettingsActionRow(
            title = stringResource(R.string.aiostreams_config_entry_add),
            subtitle = null,
            onClick = {
                ui.text = AioTextInput(title, null, "", false) { typed ->
                    if (typed.isNotBlank()) write(entries + newEntry(spec.shape, typed))
                }.also { it.multiline = spec.multiline }
            }
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Result limits

private val LIMIT_FIELDS = listOf(
    "global" to R.string.aiostreams_config_limit_global,
    "service" to R.string.aiostreams_config_limit_service,
    "addon" to R.string.aiostreams_config_limit_addon,
    "resolution" to R.string.aiostreams_config_limit_resolution,
    "quality" to R.string.aiostreams_config_limit_quality,
    "streamType" to R.string.aiostreams_config_limit_stream_type,
    "indexer" to R.string.aiostreams_config_limit_indexer,
    "releaseGroup" to R.string.aiostreams_config_limit_release_group,
)

internal fun LazyListScope.limitItems(ready: LocalAioStreamsConfigState.Ready, ui: CfgUi) {
    val config = ready.draft
    cfgHeader("cfg_h_limits", R.string.aiostreams_config_section_limits)
    item(key = "cfg_limits_note") { CfgNote(null, stringResource(R.string.aiostreams_config_limits_note)) }
    LIMIT_FIELDS.forEach { (field, label) ->
        val path = listOf("resultLimits", field)
        item(key = "cfg_limit_$field") {
            CfgTextRow(
                ui = ui,
                title = stringResource(label),
                subtitle = null,
                value = numberText(config.atPath(path).number()),
                onCommit = { text ->
                    val value = text.trim().toIntOrNull()?.takeIf { it >= 1 }?.let { JsonPrimitive(it) }
                    cfgEdit { it.withPath(path, value) }
                }
            )
        }
    }
    item(key = "cfg_limit_mode") {
        val title = stringResource(R.string.aiostreams_config_limit_mode)
        val values = listOf("independent", "conjunctive")
        val labels = listOf(
            stringResource(R.string.aiostreams_config_limit_independent),
            stringResource(R.string.aiostreams_config_limit_conjunctive),
        )
        val selected = values.indexOf(config.atPath(listOf("resultLimits", "mode")).text() ?: "independent").coerceAtLeast(0)
        SettingsActionRow(
            title = title,
            subtitle = stringResource(R.string.aiostreams_config_limit_mode_description),
            value = labels[selected],
            onClick = {
                ui.choice = CfgChoice(title, null, labels.mapIndexed { i, l -> SettingsPickerOption(i, l) }, selected) { i ->
                    cfgEdit { it.withPath(listOf("resultLimits", "mode"), JsonPrimitive(values[i])) }
                }
            }
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Proxy

private val PROXY_SERVICES = listOf(
    "builtin" to "Built-in proxy",
    "stremthru" to "StremThru",
    "mediaflow" to "MediaFlow Proxy",
)

internal fun LazyListScope.proxyItems(ready: LocalAioStreamsConfigState.Ready, ui: CfgUi) {
    val config = ready.draft
    val proxy = config["proxy"] as? JsonObject ?: JsonObject(emptyMap())
    val enabled = proxy.bool("enabled") == true
    fun setProxy(field: String, value: JsonElement?) = cfgEdit { it.withPath(listOf("proxy", field), value) }

    cfgHeader("cfg_h_proxy", R.string.aiostreams_config_section_proxy)
    cfgToggle("cfg_proxy_enabled", R.string.aiostreams_config_proxy_enabled, R.string.aiostreams_config_proxy_enabled_description, enabled) {
        setProxy("enabled", JsonPrimitive(it))
    }
    if (!enabled) return
    val serviceId = proxy.string("id")
    item(key = "cfg_proxy_service") {
        val title = stringResource(R.string.aiostreams_config_proxy_service)
        val selected = PROXY_SERVICES.indexOfFirst { it.first == serviceId }
        SettingsActionRow(
            title = title,
            subtitle = null,
            value = PROXY_SERVICES.getOrNull(selected)?.second ?: stringResource(R.string.aiostreams_config_not_set),
            onClick = {
                ui.choice = CfgChoice(title, null, PROXY_SERVICES.mapIndexed { i, (_, l) -> SettingsPickerOption(i, l) }, selected) { i ->
                    setProxy("id", JsonPrimitive(PROXY_SERVICES[i].first))
                }
            }
        )
    }
    if (serviceId == "builtin") {
        item(key = "cfg_proxy_builtin") {
            SettingsActionRow(
                title = stringResource(R.string.aiostreams_config_proxy_use_device),
                subtitle = stringResource(R.string.aiostreams_config_proxy_use_device_description),
                onClick = {
                    LocalAioStreams.account.value?.let { account ->
                        setProxy("credentials", JsonPrimitive("${LocalAioStreams.ADMIN_USER}:${account.password}"))
                    }
                }
            )
        }
    }
    listOf(
        Triple("url", R.string.aiostreams_config_proxy_url, false),
        Triple("publicUrl", R.string.aiostreams_config_proxy_public_url, false),
        Triple("credentials", R.string.aiostreams_config_proxy_credentials, true),
        Triple("publicIp", R.string.aiostreams_config_proxy_public_ip, false),
    ).forEach { (field, label, secret) ->
        item(key = "cfg_proxy_$field") {
            CfgTextRow(
                ui = ui,
                title = stringResource(label),
                subtitle = null,
                value = proxy.string(field).orEmpty(),
                secret = secret,
                onCommit = { value -> setProxy(field, value.ifBlank { null }?.let { JsonPrimitive(it) }) }
            )
        }
    }
    item(key = "cfg_proxy_services") {
        val title = stringResource(R.string.aiostreams_config_proxy_services)
        val services = ready.catalog.services
        val chosen = proxy.stringList("proxiedServices")
        SettingsActionRow(
            title = title,
            subtitle = stringResource(R.string.aiostreams_config_proxy_services_description),
            value = if (chosen.isEmpty()) stringResource(R.string.aiostreams_config_proxy_all)
            else stringResource(R.string.aiostreams_config_selected_count, chosen.size),
            onClick = {
                ui.multi = CfgMulti(title, null, services.map { it.name }, services.indices.filter { services[it].id in chosen }, false) { picked ->
                    setProxy("proxiedServices", stringArray(picked.map { services[it].id }))
                }
            }
        )
    }
    item(key = "cfg_proxy_addons") {
        val title = stringResource(R.string.aiostreams_config_proxy_addons)
        val names = ready.presetNames()
        val chosen = proxy.stringList("proxiedAddons")
        SettingsActionRow(
            title = title,
            subtitle = stringResource(R.string.aiostreams_config_proxy_addons_description),
            value = if (chosen.isEmpty()) stringResource(R.string.aiostreams_config_proxy_all)
            else stringResource(R.string.aiostreams_config_selected_count, chosen.size),
            onClick = {
                ui.multi = CfgMulti(title, null, names.map { it.second }, names.indices.filter { names[it].first in chosen }, false) { picked ->
                    setProxy("proxiedAddons", stringArray(picked.map { names[it].first }))
                }
            }
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Catalogs

private fun catalogKey(catalog: JsonObject): String = "${catalog.string("id")}|${catalog.string("type")}"

private fun urlEncode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

/** How a merged catalog names its sources, as the configure page writes them. */
private fun mergedSourceId(catalog: JsonObject): String =
    "id=${urlEncode(catalog.string("id").orEmpty())}&type=${urlEncode(catalog.string("type").orEmpty())}"

internal fun LazyListScope.catalogItems(ready: LocalAioStreamsConfigState.Ready, ui: CfgUi) {
    val config = ready.draft
    val catalogs = config.objects("catalogModifications")
    fun write(next: List<JsonElement>) = cfgEdit { it.withKey("catalogModifications", JsonArray(next)) }

    cfgHeader("cfg_h_catalogs", R.string.aiostreams_config_section_catalogs)
    item(key = "cfg_catalogs_fetch") {
        val scope = rememberCoroutineScope()
        val error = ui.catalogsError
        SettingsActionRow(
            title = stringResource(R.string.aiostreams_config_catalogs_fetch),
            subtitle = when {
                ui.catalogsBusy -> stringResource(R.string.aiostreams_config_catalogs_fetching)
                error != null -> stringResource(R.string.aiostreams_config_catalogs_failed, error)
                else -> stringResource(R.string.aiostreams_config_catalogs_fetch_description)
            },
            enabled = !ui.catalogsBusy,
            onClick = {
                ui.catalogsBusy = true
                ui.catalogsError = null
                scope.launch {
                    try {
                        val found = LocalAioStreamsConfigRepository.fetchCatalogs()
                        cfgEdit { current -> current.withKey("catalogModifications", mergeCatalogs(current.objects("catalogModifications"), found)) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ui.catalogsError = e.message ?: e.toString()
                    } finally {
                        ui.catalogsBusy = false
                    }
                }
            }
        )
    }
    if (catalogs.isEmpty()) {
        item(key = "cfg_catalogs_empty") { CfgNote(null, stringResource(R.string.aiostreams_config_catalogs_empty)) }
    }
    catalogs.forEachIndexed { index, catalog ->
        val enabled = catalog.bool("enabled") != false
        val key = catalogKey(catalog)
        item(key = "cfg_catalog_$key") {
            val name = catalog.string("name")?.takeIf { it.isNotBlank() } ?: catalog.string("id").orEmpty()
            val type = catalog.string("overrideType") ?: catalog.string("type").orEmpty()
            val flags = listOf(
                "shuffle" to R.string.aiostreams_config_catalog_shuffle,
                "reverse" to R.string.aiostreams_config_catalog_reverse,
                "onlyOnDiscover" to R.string.aiostreams_config_catalog_discover_only,
                "onlyOnSearch" to R.string.aiostreams_config_catalog_search_only,
                "disableSearch" to R.string.aiostreams_config_catalog_no_search,
                "usePosterService" to R.string.aiostreams_config_catalog_posters,
            )
            val flagLabels = flags.map { (field, label) ->
                val on = catalog.bool(field) == true
                "${stringResource(label)}: ${stringResource(if (on) R.string.aiostreams_config_on else R.string.aiostreams_config_off)}"
            }
            val actions = listOf(
                stringResource(if (enabled) R.string.aiostreams_config_entry_turn_off else R.string.aiostreams_config_entry_turn_on),
                stringResource(R.string.aiostreams_config_catalog_rename),
            ) + flagLabels + listOf(
                stringResource(R.string.aiostreams_config_move_up),
                stringResource(R.string.aiostreams_config_move_down),
            )
            val renameTitle = stringResource(R.string.aiostreams_config_catalog_rename)
            SettingsActionRow(
                title = "$name · $type",
                subtitle = catalog.string("addonName"),
                value = stringResource(if (enabled) R.string.aiostreams_config_on else R.string.aiostreams_config_off),
                onClick = {
                    ui.choice = CfgChoice(name, catalog.string("addonName"), actions.mapIndexed { i, l -> SettingsPickerOption(i, l) }, -1) { action ->
                        fun replace(next: JsonObject) = write(catalogs.toMutableList<JsonElement>().also { it[index] = next })
                        when {
                            action == 0 -> replace(catalog.withKey("enabled", JsonPrimitive(!enabled)))
                            action == 1 -> ui.text = AioTextInput(renameTitle, null, catalog.string("name").orEmpty(), false) { typed ->
                                replace(catalog.withKey("name", typed.ifBlank { null }?.let { JsonPrimitive(it) }))
                            }
                            action - 2 in flags.indices -> {
                                val field = flags[action - 2].first
                                var next = catalog.withKey(field, JsonPrimitive(catalog.bool(field) != true))
                                // Discover only and search only exclude each other.
                                if (field == "onlyOnDiscover" && next.bool(field) == true) next = next.withKey("onlyOnSearch", JsonPrimitive(false))
                                if (field == "onlyOnSearch" && next.bool(field) == true) next = next.withKey("onlyOnDiscover", JsonPrimitive(false))
                                replace(next)
                            }
                            action == flags.size + 2 -> write(catalogs.cfgMoved(index, -1))
                            else -> write(catalogs.cfgMoved(index, 1))
                        }
                    }
                }
            )
        }
    }
    mergedCatalogItems(ready, ui, catalogs)
}

/** The catalogs found, kept in the configuration's order, with new ones added at the end. */
private fun mergeCatalogs(existing: List<JsonObject>, found: List<JsonObject>): JsonArray {
    val known = existing.associateBy { catalogKey(it) }
    val fresh = found.filter { catalogKey(it) !in known }.map { catalog ->
        JsonObject(
            buildMap {
                put("id", catalog["id"] ?: JsonPrimitive(""))
                put("type", catalog["type"] ?: JsonPrimitive(""))
                put("enabled", JsonPrimitive(true))
                listOf("name", "addonName", "hideable", "genreRequired", "searchable").forEach { field ->
                    catalog[field]?.let { put(field, it) }
                }
            }
        )
    }
    // Refresh what the addons say about the ones already listed; the user's choices stay.
    val refreshed = existing.map { current ->
        val match = found.firstOrNull { catalogKey(it) == catalogKey(current) } ?: return@map current
        listOf("addonName", "hideable", "genreRequired", "searchable").fold(current) { acc, field ->
            match[field]?.let { acc.withKey(field, it) } ?: acc
        }
    }
    return JsonArray(refreshed + fresh)
}

private val MERGE_METHODS = listOf(
    "sequential" to R.string.aiostreams_config_merge_sequential,
    "interleave" to R.string.aiostreams_config_merge_interleave,
    "imdbRating" to R.string.aiostreams_config_merge_rating,
    "releaseDateDesc" to R.string.aiostreams_config_merge_newest,
    "releaseDateAsc" to R.string.aiostreams_config_merge_oldest,
)

private fun LazyListScope.mergedCatalogItems(ready: LocalAioStreamsConfigState.Ready, ui: CfgUi, catalogs: List<JsonObject>) {
    val merged = ready.draft.objects("mergedCatalogs")
    fun write(next: List<JsonElement>) = cfgEdit { it.withKey("mergedCatalogs", JsonArray(next).takeIf { a -> a.isNotEmpty() }) }

    merged.forEachIndexed { index, entry ->
        val enabled = entry.bool("enabled") != false
        val sources = entry.stringList("catalogIds")
        item(key = "cfg_merged_${entry.string("id")}") {
            val name = entry.string("name").orEmpty()
            val methodValue = entry.string("mergeMethod") ?: "sequential"
            val methodLabels = MERGE_METHODS.map { stringResource(it.second) }
            val actions = listOf(
                stringResource(if (enabled) R.string.aiostreams_config_entry_turn_off else R.string.aiostreams_config_entry_turn_on),
                stringResource(R.string.aiostreams_config_catalog_rename),
                stringResource(R.string.aiostreams_config_merged_sources),
                stringResource(R.string.aiostreams_config_merged_method),
                stringResource(R.string.aiostreams_config_remove),
            )
            val renameTitle = stringResource(R.string.aiostreams_config_catalog_rename)
            val sourcesTitle = stringResource(R.string.aiostreams_config_merged_sources)
            val methodTitle = stringResource(R.string.aiostreams_config_merged_method)
            SettingsActionRow(
                title = stringResource(R.string.aiostreams_config_merged_title, name),
                subtitle = stringResource(R.string.aiostreams_config_merged_subtitle, sources.size,
                    methodLabels[MERGE_METHODS.indexOfFirst { it.first == methodValue }.coerceAtLeast(0)]),
                value = stringResource(if (enabled) R.string.aiostreams_config_on else R.string.aiostreams_config_off),
                onClick = {
                    ui.choice = CfgChoice(name, null, actions.mapIndexed { i, l -> SettingsPickerOption(i, l) }, -1) { action ->
                        fun replace(next: JsonObject) = write(merged.toMutableList<JsonElement>().also { it[index] = next })
                        when (action) {
                            0 -> replace(entry.withKey("enabled", JsonPrimitive(!enabled)))
                            1 -> ui.text = AioTextInput(renameTitle, null, name, false) { typed ->
                                if (typed.isNotBlank()) replace(entry.withKey("name", JsonPrimitive(typed)))
                            }
                            2 -> {
                                val labels = catalogs.map { "${it.string("name") ?: it.string("id")} · ${it.string("type")}" }
                                val ids = catalogs.map(::mergedSourceId)
                                ui.multi = CfgMulti(sourcesTitle, null, labels, sources.mapNotNull { s -> ids.indexOf(s).takeIf { it >= 0 } }, true) { picked ->
                                    replace(entry.withKey("catalogIds", JsonArray(picked.map { JsonPrimitive(ids[it]) })))
                                }
                            }
                            3 -> ui.choice = CfgChoice(methodTitle, null, methodLabels.mapIndexed { i, l -> SettingsPickerOption(i, l) },
                                MERGE_METHODS.indexOfFirst { it.first == methodValue }) { i ->
                                replace(entry.withKey("mergeMethod", JsonPrimitive(MERGE_METHODS[i].first)))
                            }
                            else -> write(merged.filterIndexed { i, _ -> i != index })
                        }
                    }
                }
            )
        }
    }
    if (catalogs.isEmpty()) return
    item(key = "cfg_merged_add") {
        val title = stringResource(R.string.aiostreams_config_merged_add)
        val hint = stringResource(R.string.aiostreams_config_merged_add_description)
        SettingsActionRow(
            title = title,
            subtitle = hint,
            onClick = {
                // Named first; the type is the first source's, and sources are picked next.
                ui.text = AioTextInput(title, hint, "", false) { typed ->
                    if (typed.isNotBlank()) mergedPicker(ui, typed, catalogs) { entry -> write(merged + entry) }
                }
            }
        )
    }
}

private fun mergedPicker(ui: CfgUi, name: String, catalogs: List<JsonObject>, onCreate: (JsonObject) -> Unit) {
    val labels = catalogs.map { "${it.string("name") ?: it.string("id")} · ${it.string("type")}" }
    ui.multi = CfgMulti(name, null, labels, emptyList(), true) { picked ->
        if (picked.isNotEmpty()) {
            val first = catalogs[picked.first()]
            onCreate(
                JsonObject(
                    mapOf(
                        "id" to JsonPrimitive("merged." + java.util.UUID.randomUUID().toString().take(8)),
                        "name" to JsonPrimitive(name),
                        "type" to JsonPrimitive(first.string("type").orEmpty()),
                        "catalogIds" to JsonArray(picked.map { JsonPrimitive(mergedSourceId(catalogs[it])) }),
                        "enabled" to JsonPrimitive(true),
                        "mergeMethod" to JsonPrimitive("sequential"),
                    )
                )
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// NNTP servers, kept as base64 JSON the way the configure page writes them

private val nntpJson = Json { ignoreUnknownKeys = true }

private fun decodeServers(value: JsonElement?): List<JsonObject> {
    val encoded = value.text()?.takeIf { it.isNotBlank() } ?: return emptyList()
    return runCatching {
        val decoded = String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
        (nntpJson.parseToJsonElement(decoded) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    }.getOrDefault(emptyList())
}

private fun encodeServers(servers: List<JsonObject>): JsonElement? {
    val valid = servers.filter { it.string("host").orEmpty().isNotBlank() }
    if (valid.isEmpty()) return null
    return JsonPrimitive(Base64.encodeToString(JsonArray(valid).toString().toByteArray(), Base64.NO_WRAP))
}

private val NEW_SERVER = JsonObject(
    mapOf(
        "host" to JsonPrimitive(""),
        "port" to JsonPrimitive(563),
        "ssl" to JsonPrimitive(true),
        "username" to JsonPrimitive(""),
        "password" to JsonPrimitive(""),
        "connections" to JsonPrimitive(10),
    )
)

internal fun LazyListScope.nntpServerItems(
    ui: CfgUi,
    key: String,
    option: AioStreamsOption,
    value: JsonElement?,
    onChange: (JsonElement?) -> Unit
) {
    val servers = decodeServers(value)
    val expandKey = "$key:servers"
    fun write(next: List<JsonObject>) = onChange(encodeServers(next))

    item(key = expandKey) {
        SettingsActionRow(
            title = option.name.ifBlank { option.id },
            subtitle = plainDescription(option.description).ifBlank { null },
            value = if (servers.isEmpty()) stringResource(R.string.aiostreams_config_not_set)
            else stringResource(R.string.aiostreams_config_nntp_count, servers.size),
            onClick = { ui.toggle(expandKey) }
        )
    }
    if (!ui.isOpen(expandKey)) return
    servers.forEachIndexed { index, server ->
        item(key = "$expandKey:$index") {
            val host = server.string("host").orEmpty()
            val port = (server["port"] as? JsonPrimitive)?.intOrNull ?: 563
            val ssl = (server["ssl"] as? JsonPrimitive)?.booleanOrNull != false
            val connections = (server["connections"] as? JsonPrimitive)?.longOrNull ?: 10
            val user = server.string("username").orEmpty()
            val fields = listOf(
                Triple("host", stringResource(R.string.aiostreams_config_nntp_host), host),
                Triple("port", stringResource(R.string.aiostreams_config_nntp_port), port.toString()),
                Triple("username", stringResource(R.string.aiostreams_config_nntp_username), user),
                Triple("password", stringResource(R.string.aiostreams_config_nntp_password), ""),
                Triple("connections", stringResource(R.string.aiostreams_config_nntp_connections), connections.toString()),
            )
            val sslLabel = "${stringResource(R.string.aiostreams_config_nntp_ssl)}: " +
                stringResource(if (ssl) R.string.aiostreams_config_on else R.string.aiostreams_config_off)
            val actions = fields.map { "${it.second}: ${if (it.first == "password") "••••" else it.third}" } +
                listOf(sslLabel, stringResource(R.string.aiostreams_config_remove))
            SettingsActionRow(
                title = host.ifBlank { "—" },
                subtitle = "$port · ${if (ssl) "SSL" else "plain"} · $connections · ${user.ifBlank { "—" }}",
                onClick = {
                    ui.choice = CfgChoice(host, null, actions.mapIndexed { i, l -> SettingsPickerOption(i, l) }, -1) { action ->
                        fun replace(next: JsonObject) = write(servers.toMutableList().also { it[index] = next })
                        when {
                            action < fields.size -> {
                                val (field, title, current) = fields[action]
                                ui.text = AioTextInput(title, null, current, field == "password") { typed ->
                                    val newValue: JsonElement? = when (field) {
                                        "port", "connections" -> typed.trim().toIntOrNull()?.let { JsonPrimitive(it) }
                                        else -> JsonPrimitive(typed)
                                    }
                                    if (newValue != null) replace(server.withKey(field, newValue))
                                }
                            }
                            action == fields.size -> replace(server.withKey("ssl", JsonPrimitive(!ssl)))
                            else -> write(servers.filterIndexed { i, _ -> i != index })
                        }
                    }
                }
            )
        }
    }
    item(key = "$expandKey:add") {
        val title = stringResource(R.string.aiostreams_config_nntp_host)
        SettingsActionRow(
            title = stringResource(R.string.aiostreams_config_nntp_add),
            subtitle = null,
            onClick = {
                ui.text = AioTextInput(title, null, "", false) { typed ->
                    if (typed.isNotBlank()) write(servers + NEW_SERVER.withKey("host", JsonPrimitive(typed.trim())))
                }
            }
        )
    }
}
