@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.aiostreams.local.AioStreamsOption
import com.nuvio.tv.core.aiostreams.local.AioStreamsPresetInfo
import com.nuvio.tv.core.aiostreams.local.LocalAioStreams
import com.nuvio.tv.core.aiostreams.local.LocalAioStreamsConfigRepository
import com.nuvio.tv.core.aiostreams.local.LocalAioStreamsConfigState
import com.nuvio.tv.core.aiostreams.local.atPath
import com.nuvio.tv.core.aiostreams.local.bool
import com.nuvio.tv.core.aiostreams.local.defaultPresetOptions
import com.nuvio.tv.core.aiostreams.local.newPresetInstanceId
import com.nuvio.tv.core.aiostreams.local.plainDescription
import com.nuvio.tv.core.aiostreams.local.string
import com.nuvio.tv.core.aiostreams.local.stringArray
import com.nuvio.tv.core.aiostreams.local.stringList
import com.nuvio.tv.core.aiostreams.local.text
import com.nuvio.tv.core.aiostreams.local.withKey
import com.nuvio.tv.core.aiostreams.local.withPath
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.ui.screens.addon.QrCodeOverlay
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

// Dialogs the page opens, one at a time.

internal class CfgChoice(
    val title: String,
    val subtitle: String?,
    val options: List<SettingsPickerOption<Int>>,
    val selected: Int,
    val onSelect: (Int) -> Unit
)

internal class CfgMulti(
    val title: String,
    val subtitle: String?,
    val labels: List<String>,
    val selected: List<Int>,
    /** Whether the order of picking matters, as it does for preferred values. */
    val ordered: Boolean,
    val onDone: (List<Int>) -> Unit
)

internal class CfgUi {
    var choice by mutableStateOf<CfgChoice?>(null)
    var multi by mutableStateOf<CfgMulti?>(null)
    var text by mutableStateOf<AioTextInput?>(null)
    var catalogsBusy by mutableStateOf(false)
    var catalogsError by mutableStateOf<String?>(null)
    private val expanded = mutableStateMapOf<String, Boolean>()

    fun isOpen(key: String): Boolean = expanded[key] == true
    fun cfgToggle(key: String) {
        expanded[key] = !isOpen(key)
    }
    fun open(key: String) {
        expanded[key] = true
    }
}

internal fun cfgEdit(transform: (JsonObject) -> JsonObject) = LocalAioStreamsConfigRepository.edit(transform)

/**
 * Settings → Integrations → AIOStreams (On device) → Configure on TV: the on-device server's
 * configuration edited with the remote, as AIOMetadata's is, through the server's own API.
 * Addons and services are drawn from the option lists the server publishes. Anything not shown
 * stays as it is; the full configure page is a QR code away.
 */
@Composable
fun LocalAioStreamsConfigContent(
    onBack: () -> Unit,
    initialFocusRequester: FocusRequester? = null
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val server by LocalAioStreams.state.collectAsStateWithLifecycle()
    val account by LocalAioStreams.account.collectAsStateWithLifecycle()
    val allowNetwork by LocalAioStreams.allowNetwork.collectAsStateWithLifecycle()
    val state by LocalAioStreamsConfigRepository.state.collectAsStateWithLifecycle()
    val running = server as? LocalAioStreams.State.Running
    val ui = remember { CfgUi() }

    var phoneOpen by remember { mutableStateOf(false) }
    var reloadAfterPhone by remember { mutableStateOf(false) }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var qrUrl by remember { mutableStateOf<String?>(null) }
    val phoneFocusRequester = remember { FocusRequester() }
    val noNetwork = stringResource(R.string.local_aiostreams_no_network)

    // Open to the network only while the code is shown, as on the AIOStreams page.
    DisposableEffect(phoneOpen) {
        if (phoneOpen) LocalAioStreams.setLanAccess(true)
        onDispose {
            if (phoneOpen) {
                LocalAioStreams.setLanAccess(false)
                LocalAioStreams.refreshAddon()
            }
        }
    }
    LaunchedEffect(phoneOpen, running?.lanAccess) {
        qrBitmap = null
        qrUrl = null
        if (!phoneOpen || running?.lanAccess != true) return@LaunchedEffect
        val url = DeviceIpAddress.get(context)?.let { LocalAioStreams.configureUrl(it) }
        qrUrl = url ?: noNetwork
        qrBitmap = url?.let { withContext(Dispatchers.Default) { QrCodeGenerator.generate(it) } }
    }
    // Read the configuration when the server is up, and again once the phone has changed it
    // and the server has closed to the network again.
    LaunchedEffect(running, account?.uuid, reloadAfterPhone, phoneOpen) {
        if (phoneOpen) return@LaunchedEffect
        if (reloadAfterPhone) {
            if (running == null || (running.lanAccess && !allowNetwork)) return@LaunchedEffect
            reloadAfterPhone = false
            LocalAioStreamsConfigRepository.load(force = true)
        } else {
            LocalAioStreamsConfigRepository.load()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SettingsDetailHeader(
                title = stringResource(R.string.aiostreams_config_header),
                subtitle = stringResource(R.string.aiostreams_config_header_subtitle)
            )
            SettingsGroupCard(modifier = Modifier.fillMaxWidth().weight(1f)) {
                val listState = rememberLazyListState()
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = NuvioTheme.spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        changesItems(
                            state = state,
                            running = running != null,
                            initialFocusRequester = initialFocusRequester,
                            phoneFocusRequester = phoneFocusRequester,
                            onPhone = { phoneOpen = true }
                        )
                        val ready = state as? LocalAioStreamsConfigState.Ready
                        if (ready != null) {
                            generalItems(ready, ui)
                            serviceItems(ready, ui)
                            addonItems(ready, ui)
                            fetchingItems(ready, ui)
                            catalogItems(ready, ui)
                            filterItems(ready, ui)
                            expressionItems(ready, ui)
                            regexItems(ready, ui)
                            sortingItems(ready, ui)
                            limitItems(ready, ui)
                            formatterItems(ready, ui)
                            proxyItems(ready, ui)
                        }
                    }
                    SettingsVerticalScrollIndicators(state = listState)
                }
            }
        }

        if (phoneOpen) {
            QrCodeOverlay(
                qrBitmap = qrBitmap,
                serverUrl = qrUrl,
                instruction = stringResource(R.string.local_aiostreams_configure_instruction, account?.password.orEmpty()),
                status = if (running?.lanAccess == true) null else stringResource(R.string.aiostreams_config_loading),
                onClose = {
                    phoneOpen = false
                    reloadAfterPhone = true
                    runCatching { phoneFocusRequester.requestFocus() }
                },
                modifier = Modifier.clip(settingsGroupShape())
            )
        }
    }

    ui.choice?.let { choice ->
        SettingsSingleChoiceDialog(
            title = choice.title,
            subtitle = choice.subtitle,
            options = choice.options,
            selectedValue = choice.selected,
            onOptionSelected = { index ->
                ui.choice = null
                choice.onSelect(index)
            },
            onDismiss = { ui.choice = null },
            width = 560.dp,
            maxHeight = 460.dp
        )
    }
    ui.multi?.let { multi ->
        SettingsMultiChoiceDialog(
            title = multi.title,
            subtitle = multi.subtitle,
            options = multi.labels.mapIndexed { index, label -> SettingsPickerOption(index, label) },
            selectedValues = multi.selected,
            onValuesSelected = { values ->
                ui.multi = null
                multi.onDone(values)
            },
            onDismiss = { ui.multi = null },
            maxHeight = 460.dp,
            preserveSelectionOrder = multi.ordered
        )
    }
    ui.text?.let { input ->
        AioTextDialog(
            input = input,
            onDismiss = { ui.text = null },
            onCommit = { value ->
                ui.text = null
                input.onCommit(value)
            }
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Load, save and the phone

private fun LazyListScope.changesItems(
    state: LocalAioStreamsConfigState,
    running: Boolean,
    initialFocusRequester: FocusRequester?,
    phoneFocusRequester: FocusRequester,
    onPhone: () -> Unit
) {
    val ready = state as? LocalAioStreamsConfigState.Ready
    item(key = "cfg_save") {
        val status = when (state) {
            LocalAioStreamsConfigState.NotRunning -> stringResource(R.string.aiostreams_config_not_running)
            LocalAioStreamsConfigState.Loading -> stringResource(R.string.aiostreams_config_loading)
            is LocalAioStreamsConfigState.Failed -> stringResource(R.string.aiostreams_config_failed, state.message)
            is LocalAioStreamsConfigState.Ready -> when {
                state.error != null -> stringResource(R.string.aiostreams_config_save_failed, state.error)
                state.saving -> stringResource(R.string.aiostreams_config_saving)
                state.dirty -> stringResource(R.string.aiostreams_config_unsaved)
                state.savedOnce -> stringResource(R.string.aiostreams_config_saved)
                else -> stringResource(R.string.aiostreams_config_up_to_date, state.catalog.version ?: "?")
            }
        }
        SettingsActionRow(
            title = stringResource(R.string.aiostreams_config_save),
            subtitle = status,
            enabled = ready?.dirty == true && !ready.saving,
            onClick = LocalAioStreamsConfigRepository::save,
            modifier = initialFocusRequester?.let { Modifier.focusRequester(it) } ?: Modifier
        )
    }
    if (ready?.dirty == true) {
        item(key = "cfg_discard") {
            SettingsActionRow(
                title = stringResource(R.string.aiostreams_config_discard),
                subtitle = stringResource(R.string.aiostreams_config_discard_subtitle),
                enabled = !ready.saving,
                onClick = LocalAioStreamsConfigRepository::discard
            )
        }
    }
    item(key = "cfg_reload") {
        SettingsActionRow(
            title = stringResource(R.string.aiostreams_config_reload),
            subtitle = stringResource(R.string.aiostreams_config_reload_subtitle),
            enabled = running && ready?.saving != true,
            onClick = { LocalAioStreamsConfigRepository.load(force = true) }
        )
    }
    item(key = "cfg_phone") {
        val dirty = ready?.dirty == true
        SettingsActionRow(
            title = stringResource(R.string.aiostreams_config_phone),
            subtitle = stringResource(
                if (dirty) R.string.aiostreams_config_phone_unsaved else R.string.aiostreams_config_phone_subtitle
            ),
            enabled = running && !dirty,
            onClick = onPhone,
            modifier = Modifier.focusRequester(phoneFocusRequester)
        )
    }
}

// ---------------------------------------------------------------------------------------------
// General

private fun LazyListScope.generalItems(ready: LocalAioStreamsConfigState.Ready, ui: CfgUi) {
    val config = ready.draft
    cfgHeader("cfg_h_general", R.string.aiostreams_config_section_general)
    item(key = "cfg_addon_name") {
        CfgTextRow(
            ui = ui,
            title = stringResource(R.string.aiostreams_config_addon_name),
            subtitle = stringResource(R.string.aiostreams_config_addon_name_description),
            value = config.string("addonName").orEmpty(),
            onCommit = { value -> cfgEdit { it.withKey("addonName", value.ifBlank { null }?.let { v -> JsonPrimitive(v) }) } }
        )
    }
    cfgToggle("cfg_hide_errors", R.string.aiostreams_config_hide_errors, R.string.aiostreams_config_hide_errors_description,
        config.bool("hideErrors") == true) { v -> cfgEdit { it.withKey("hideErrors", JsonPrimitive(v)) } }
    cfgToggle("cfg_statistics", R.string.aiostreams_config_statistics, R.string.aiostreams_config_statistics_description,
        config.cfgPathBool("statistics", "enabled")) { v -> cfgEdit { it.withPath(listOf("statistics", "enabled"), JsonPrimitive(v)) } }
    cfgToggle("cfg_precache", R.string.aiostreams_config_precache, R.string.aiostreams_config_precache_description,
        config.bool("precacheNextEpisode") == true) { v -> cfgEdit { it.withKey("precacheNextEpisode", JsonPrimitive(v)) } }
    listOf(
        Triple("tmdbAccessToken", R.string.aiostreams_config_tmdb_token, R.string.aiostreams_config_tmdb_token_description),
        Triple("tvdbApiKey", R.string.aiostreams_config_tvdb_key, R.string.aiostreams_config_tvdb_key_description),
    ).forEach { (field, title, description) ->
        item(key = "cfg_$field") {
            CfgTextRow(
                ui = ui,
                title = stringResource(title),
                subtitle = stringResource(description),
                value = config.string(field).orEmpty(),
                secret = true,
                onCommit = { value -> cfgEdit { it.withKey(field, value.ifBlank { null }?.let { v -> JsonPrimitive(v) }) } }
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Services

private fun LazyListScope.serviceItems(ready: LocalAioStreamsConfigState.Ready, ui: CfgUi) {
    val services = ready.catalog.services
    if (services.isEmpty()) return
    val configured = (ready.draft["services"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    cfgHeader("cfg_h_services", R.string.aiostreams_config_section_services)
    services.forEach { service ->
        val entry = configured.firstOrNull { it.string("id") == service.id }
        val expandKey = "service:${service.id}"
        val enabled = entry != null && entry.bool("enabled") != false
        item(key = "cfg_$expandKey") {
            SettingsActionRow(
                title = service.name,
                subtitle = null,
                value = when {
                    entry == null -> stringResource(R.string.aiostreams_config_service_unset)
                    enabled -> stringResource(R.string.aiostreams_config_on)
                    else -> stringResource(R.string.aiostreams_config_off)
                },
                onClick = { ui.toggle(expandKey) }
            )
        }
        if (!ui.isOpen(expandKey)) return@forEach
        cfgToggle("cfg_${expandKey}_enabled", R.string.aiostreams_config_service_enabled,
            R.string.aiostreams_config_service_enabled_description, enabled) { value ->
            cfgEdit { config -> updateService(config, service.id) { it.withKey("enabled", JsonPrimitive(value)) } }
        }
        service.signUpText?.takeIf { it.isNotBlank() }?.let { text ->
            item(key = "cfg_${expandKey}_signup") { CfgNote(null, plainDescription(text)) }
        }
        val credentials = entry?.get("credentials") as? JsonObject ?: JsonObject(emptyMap())
        optionItems(ui, expandKey, service.credentials, credentials, showAdvanced = true) { id, value ->
            cfgEdit { config ->
                updateService(config, service.id) { current ->
                    val creds = current["credentials"] as? JsonObject ?: JsonObject(emptyMap())
                    current.withKey("credentials", creds.withKey(id, value))
                }
            }
        }
    }
}

/** Changes one service's entry, adding it (switched on) if the configuration has none yet. */
private fun updateService(config: JsonObject, id: String, transform: (JsonObject) -> JsonObject): JsonObject {
    val services = (config["services"] as? JsonArray).orEmpty().toMutableList()
    val index = services.indexOfFirst { (it as? JsonObject)?.string("id") == id }
    if (index >= 0) {
        services[index] = transform(services[index] as JsonObject)
    } else {
        val fresh = JsonObject(
            mapOf("id" to JsonPrimitive(id), "enabled" to JsonPrimitive(true), "credentials" to JsonObject(emptyMap()))
        )
        services += transform(fresh)
    }
    return config.withKey("services", JsonArray(services))
}

// ---------------------------------------------------------------------------------------------
// Addons

private fun LazyListScope.addonItems(ready: LocalAioStreamsConfigState.Ready, ui: CfgUi) {
    val presets = (ready.draft["presets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val available = ready.catalog.presets.filter { !it.removed && it.disabledReason == null }
        .sortedWith(compareBy({ it.category.orEmpty() }, { it.name.lowercase() }))
    cfgHeader("cfg_h_addons", R.string.aiostreams_config_section_addons)
    if (presets.isEmpty()) {
        item(key = "cfg_addons_empty") { CfgNote(null, stringResource(R.string.aiostreams_config_addons_empty)) }
    }
    presets.forEachIndexed { index, preset ->
        val instanceId = preset.string("instanceId").orEmpty()
        val type = preset.string("type").orEmpty()
        val info = ready.catalog.preset(type)
        val expandKey = "preset:$instanceId"
        val advancedKey = "$expandKey:advanced"
        val options = preset["options"] as? JsonObject ?: JsonObject(emptyMap())
        val enabled = preset.bool("enabled") != false
        item(key = "cfg_$expandKey") {
            val name = options.string("name")?.takeIf { it.isNotBlank() } ?: info?.name
                ?: stringResource(R.string.aiostreams_config_unknown_addon, type)
            val subtitle = when {
                info?.disabledReason != null -> stringResource(R.string.aiostreams_config_unavailable, info.disabledReason)
                info != null && info.name != name -> info.name
                else -> info?.description?.let(::plainDescription)?.lineSequence()?.firstOrNull()
            }
            SettingsActionRow(
                title = "${index + 1}. $name",
                subtitle = subtitle,
                value = stringResource(if (enabled) R.string.aiostreams_config_on else R.string.aiostreams_config_off),
                onClick = { ui.toggle(expandKey) }
            )
        }
        if (!ui.isOpen(expandKey)) return@forEachIndexed
        cfgToggle("cfg_${expandKey}_enabled", R.string.aiostreams_config_addon_enabled,
            R.string.aiostreams_config_addon_enabled_description, enabled) { value ->
            cfgEdit { updatePreset(it, instanceId) { p -> p.withKey("enabled", JsonPrimitive(value)) } }
        }
        if (index > 0) {
            item(key = "cfg_${expandKey}_up") {
                SettingsActionRow(
                    title = stringResource(R.string.aiostreams_config_move_up),
                    subtitle = null,
                    onClick = { cfgEdit { movePreset(it, index, -1) } }
                )
            }
        }
        if (index < presets.size - 1) {
            item(key = "cfg_${expandKey}_down") {
                SettingsActionRow(
                    title = stringResource(R.string.aiostreams_config_move_down),
                    subtitle = null,
                    onClick = { cfgEdit { movePreset(it, index, 1) } }
                )
            }
        }
        item(key = "cfg_${expandKey}_remove") {
            SettingsActionRow(
                title = stringResource(R.string.aiostreams_config_remove),
                subtitle = null,
                onClick = { cfgEdit { removePreset(it, instanceId) } }
            )
        }
        if (info == null) return@forEachIndexed
        val showAdvanced = ui.isOpen(advancedKey)
        if (info.options.any { it.advanced }) {
            cfgToggle("cfg_$advancedKey", R.string.aiostreams_config_show_advanced,
                R.string.aiostreams_config_show_advanced_description, showAdvanced) { ui.toggle(advancedKey) }
        }
        optionItems(ui, expandKey, info.options, options, showAdvanced) { id, value ->
            cfgEdit { config ->
                updatePreset(config, instanceId) { p ->
                    val current = p["options"] as? JsonObject ?: JsonObject(emptyMap())
                    p.withKey("options", current.withKey(id, value))
                }
            }
        }
    }
    item(key = "cfg_add_addon") {
        val title = stringResource(R.string.aiostreams_config_add_addon)
        SettingsActionRow(
            title = title,
            subtitle = stringResource(R.string.aiostreams_config_add_addon_description, available.size),
            onClick = {
                ui.choice = CfgChoice(
                    title = title,
                    subtitle = null,
                    options = available.mapIndexed { index, preset ->
                        SettingsPickerOption(
                            value = index,
                            title = preset.name,
                            description = plainDescription(preset.description).lineSequence().firstOrNull(),
                            trailing = preset.category?.let(::categoryLabel)
                        )
                    },
                    selected = -1
                ) { index -> addPreset(available[index], ui) }
            }
        )
    }
}

private fun addPreset(info: AioStreamsPresetInfo, ui: CfgUi) {
    var added: String? = null
    cfgEdit { config ->
        val instanceId = newPresetInstanceId(config)
        added = instanceId
        val entry = JsonObject(
            mapOf(
                "type" to JsonPrimitive(info.id),
                "instanceId" to JsonPrimitive(instanceId),
                "enabled" to JsonPrimitive(true),
                "options" to defaultPresetOptions(info)
            )
        )
        config.withKey("presets", JsonArray((config["presets"] as? JsonArray).orEmpty() + entry))
    }
    added?.let { ui.open("preset:$it") }
}

internal fun cfgPresetList(config: JsonObject): MutableList<JsonElement> =
    (config["presets"] as? JsonArray).orEmpty().toMutableList()

private fun updatePreset(config: JsonObject, instanceId: String, transform: (JsonObject) -> JsonObject): JsonObject {
    val presets = cfgPresetList(config)
    val index = presets.indexOfFirst { (it as? JsonObject)?.string("instanceId") == instanceId }
    if (index < 0) return config
    presets[index] = transform(presets[index] as JsonObject)
    return config.withKey("presets", JsonArray(presets))
}

private fun movePreset(config: JsonObject, index: Int, by: Int): JsonObject {
    val presets = cfgPresetList(config)
    val target = index + by
    if (index !in presets.indices || target !in presets.indices) return config
    presets.add(target, presets.removeAt(index))
    return config.withKey("presets", JsonArray(presets))
}

private fun removePreset(config: JsonObject, instanceId: String): JsonObject =
    config.withKey(
        "presets",
        JsonArray(cfgPresetList(config).filterNot { (it as? JsonObject)?.string("instanceId") == instanceId })
    )

private fun categoryLabel(value: String): String =
    value.split('_', '-', ' ').filter { it.isNotBlank() }.joinToString(" ") { part ->
        part.lowercase().replaceFirstChar { it.uppercase() }
    }

// ---------------------------------------------------------------------------------------------
// Options, drawn from the server's descriptions

internal fun LazyListScope.optionItems(
    ui: CfgUi,
    keyPrefix: String,
    options: List<AioStreamsOption>,
    values: JsonObject,
    showAdvanced: Boolean,
    onChange: (String, JsonElement?) -> Unit
) {
    options
        .filter { it.forced == null && (showAdvanced || !it.advanced) }
        .forEach { option ->
            val key = "cfg_$keyPrefix:${option.id}"
            when (option.type) {
                // Socials are links only.
                "socials" -> Unit
                "custom-nntp-servers" -> nntpServerItems(ui, key, option, values[option.id] ?: option.default) {
                    onChange(option.id, it)
                }
                // An endpoint is a group of text fields, as a subsection is.
                "subsection", "nab-endpoint", "endpoint" -> {
                    val inner = (values[option.id] ?: option.default) as? JsonObject ?: JsonObject(emptyMap())
                    item(key = key) {
                        CfgNote(option.name.ifBlank { option.id }, plainDescription(option.description).ifBlank { null })
                    }
                    optionItems(ui, "$keyPrefix:${option.id}", option.subOptions, inner, showAdvanced) { id, value ->
                        onChange(option.id, inner.withKey(id, value))
                    }
                }
                else -> item(key = key) {
                    OptionRow(ui, option, values[option.id]) { onChange(option.id, it) }
                }
            }
        }
}

@Composable
private fun OptionRow(ui: CfgUi, option: AioStreamsOption, value: JsonElement?, onChange: (JsonElement?) -> Unit) {
    val current = value ?: option.default
    val title = option.name.ifBlank { option.id }
    val subtitle = plainDescription(option.description).ifBlank { null }
    when (option.type) {
        "alert" -> if (subtitle != null) CfgNote(null, subtitle)
        "boolean" -> {
            val checked = (current as? JsonPrimitive)?.booleanOrNull == true
            SettingsToggleRow(
                title = title,
                subtitle = subtitle,
                checked = checked,
                expandSubtitleOnFocus = true,
                onToggle = { onChange(JsonPrimitive(!checked)) }
            )
        }
        "select", "select-with-custom" -> {
            val custom = option.type == "select-with-custom"
            val selected = option.choices.indexOfFirst { it.first == current }
            val customLabel = stringResource(R.string.aiostreams_config_custom_value)
            val shown = option.choices.getOrNull(selected)?.second ?: current.text()
            SettingsActionRow(
                title = title,
                subtitle = subtitle,
                value = shown ?: stringResource(R.string.aiostreams_config_not_set),
                onClick = {
                    val labels = option.choices.map { it.second } + if (custom) listOf(customLabel) else emptyList()
                    ui.choice = CfgChoice(
                        title = title,
                        subtitle = subtitle,
                        options = labels.mapIndexed { index, label -> SettingsPickerOption(index, label) },
                        selected = if (selected >= 0) selected else if (custom && current != null) labels.lastIndex else -1
                    ) { index ->
                        if (index < option.choices.size) {
                            onChange(option.choices[index].first)
                        } else {
                            ui.text = AioTextInput(title, subtitle, if (selected < 0) current.text().orEmpty() else "", false) { text ->
                                onChange(text.ifBlank { null }?.let { JsonPrimitive(it) })
                            }
                        }
                    }
                }
            )
        }
        "multi-select" -> {
            val chosen = (current as? JsonArray).orEmpty()
            val indices = option.choices.indices.filter { option.choices[it].first in chosen }
            SettingsActionRow(
                title = title,
                subtitle = subtitle,
                value = if (indices.isEmpty()) {
                    stringResource(R.string.aiostreams_config_not_set)
                } else {
                    stringResource(R.string.aiostreams_config_selected_count, indices.size)
                },
                onClick = {
                    ui.multi = CfgMulti(title, subtitle, option.choices.map { it.second }, indices, ordered = false) { picked ->
                        onChange(JsonArray(picked.map { option.choices[it].first }))
                    }
                }
            )
        }
        "number" -> CfgTextRow(
            ui = ui,
            title = title,
            subtitle = subtitle,
            value = (current as? JsonPrimitive)?.let { it.longOrNull?.toString() ?: it.doubleOrNull?.toString() }.orEmpty(),
            onCommit = { text ->
                val trimmed = text.trim()
                onChange(trimmed.toLongOrNull()?.let { JsonPrimitive(it) } ?: trimmed.toDoubleOrNull()?.let { JsonPrimitive(it) })
            }
        )
        "string", "password", "url", "oauth" -> CfgTextRow(
            ui = ui,
            title = title,
            subtitle = subtitle,
            value = current.text().orEmpty(),
            secret = option.type == "password",
            onCommit = { text -> onChange(text.ifBlank { null }?.let { JsonPrimitive(it) }) }
        )
        // Kinds this app has no editor for, should the server add new ones.
        else -> CfgNote(null, stringResource(R.string.aiostreams_config_web_only, title))
    }
}

// ---------------------------------------------------------------------------------------------
// Filters

private data class FilterKind(val label: Int, val suffix: String, val values: List<String>)

private val FILTER_KINDS = listOf(
    FilterKind(R.string.aiostreams_config_resolutions, "Resolutions",
        listOf("2160p", "1440p", "1080p", "720p", "576p", "480p", "360p", "240p", "144p", "Unknown")),
    FilterKind(R.string.aiostreams_config_qualities, "Qualities",
        listOf("BluRay REMUX", "BluRay", "WEB-DL", "WEBRip", "HDRip", "HC HD-Rip", "DVD REMUX", "DVDRip", "HDTV",
            "CAM", "TS", "TC", "SCR", "Unknown")),
    FilterKind(R.string.aiostreams_config_languages, "Languages", AIOSTREAMS_LANGUAGES),
    FilterKind(R.string.aiostreams_config_subtitles, "Subtitles", AIOSTREAMS_LANGUAGES),
    FilterKind(R.string.aiostreams_config_visual_tags, "VisualTags",
        listOf("HDR+DV", "DV Only", "HDR Only", "HDR10+", "HDR10", "DV", "HDR", "HLG", "10bit", "3D", "IMAX", "AI",
            "Upscaled", "SDR", "H-OU", "H-SBS", "Unknown")),
    FilterKind(R.string.aiostreams_config_audio_tags, "AudioTags",
        listOf("Atmos", "DD+", "DD", "DTS:X", "DTS-HD MA", "DTS-HD", "DTS-ES", "DTS", "TrueHD", "PCM", "OPUS", "FLAC",
            "AAC", "Unknown")),
    FilterKind(R.string.aiostreams_config_audio_channels, "AudioChannels", listOf("2.0", "5.1", "6.1", "7.1", "Unknown")),
    FilterKind(R.string.aiostreams_config_encodes, "Encodes",
        listOf("AV1", "HEVC", "AVC", "VC-1", "XviD", "DivX", "MPEG-4", "Unknown")),
    FilterKind(R.string.aiostreams_config_stream_types, "StreamTypes",
        listOf("p2p", "live", "stremio-usenet", "archive", "usenet", "debrid", "http", "external", "youtube", "error",
            "statistic", "info")),
)

private val AIOSTREAMS_LANGUAGES get() = listOf(
    "English", "Japanese", "Chinese", "Russian", "Arabic", "Portuguese", "Portuguese (Brazil)", "Spanish", "French",
    "German", "Italian", "Korean", "Hindi", "Bengali", "Punjabi", "Marathi", "Gujarati", "Tamil", "Telugu", "Kannada",
    "Malayalam", "Thai", "Vietnamese", "Indonesian", "Turkish", "Hebrew", "Persian", "Ukrainian", "Greek", "Lithuanian",
    "Latvian", "Estonian", "Polish", "Czech", "Slovak", "Hungarian", "Romanian", "Bulgarian", "Serbian", "Croatian",
    "Slovenian", "Dutch", "Danish", "Finnish", "Swedish", "Norwegian", "Malay", "Latino", "Dual Audio", "Dubbed",
    "Multi", "Original", "Unknown",
)

private enum class FilterMode(val prefix: String, val label: Int) {
    PREFERRED("preferred", R.string.aiostreams_config_filter_preferred),
    REQUIRED("required", R.string.aiostreams_config_filter_required),
    EXCLUDED("excluded", R.string.aiostreams_config_filter_excluded),
    INCLUDED("included", R.string.aiostreams_config_filter_included),
}

private const val BYTES_PER_GB = 1_000_000_000.0

private fun LazyListScope.filterItems(ready: LocalAioStreamsConfigState.Ready, ui: CfgUi) {
    val config = ready.draft
    cfgHeader("cfg_h_filters", R.string.aiostreams_config_section_filters)
    item(key = "cfg_filters_note") { CfgNote(null, stringResource(R.string.aiostreams_config_filters_note)) }

    FILTER_KINDS.forEach { kind ->
        val expandKey = "filter:${kind.suffix}"
        item(key = "cfg_$expandKey") {
            FilterSummaryRow(stringResource(kind.label), kind.suffix, config) { ui.toggle(expandKey) }
        }
        if (!ui.isOpen(expandKey)) return@forEach
        FilterMode.entries.forEach { mode ->
            val field = mode.prefix + kind.suffix
            val selected = config.stringList(field)
            item(key = "cfg_$field") {
                val title = "${stringResource(kind.label)}: ${stringResource(mode.label)}"
                SettingsActionRow(
                    title = stringResource(mode.label),
                    subtitle = null,
                    value = selected.joinToString(", ").ifBlank { stringResource(R.string.aiostreams_config_filter_none) },
                    onClick = {
                        // Preferred values rank in the order picked, so they come first, in order.
                        val ordered = mode == FilterMode.PREFERRED
                        val labels = if (ordered) selected + (kind.values - selected.toSet()) else kind.values
                        ui.multi = CfgMulti(
                            title = title,
                            subtitle = null,
                            labels = labels,
                            selected = selected.map { labels.indexOf(it) }.filter { it >= 0 },
                            ordered = ordered
                        ) { picked -> cfgEdit { it.withKey(field, stringArray(picked.map { index -> labels[index] })) } }
                    }
                )
            }
        }
    }

    listOf(
        R.string.aiostreams_config_keywords to "Keywords",
        R.string.aiostreams_config_release_groups to "ReleaseGroups",
    ).forEach { (label, suffix) ->
        val expandKey = "filter:$suffix"
        item(key = "cfg_$expandKey") {
            FilterSummaryRow(stringResource(label), suffix, config) { ui.toggle(expandKey) }
        }
        if (!ui.isOpen(expandKey)) return@forEach
        FilterMode.entries.forEach { mode ->
            val field = mode.prefix + suffix
            item(key = "cfg_$field") {
                CfgTextRow(
                    ui = ui,
                    title = stringResource(mode.label),
                    subtitle = stringResource(R.string.aiostreams_config_keywords_description),
                    value = config.stringList(field).joinToString(", "),
                    onCommit = { text ->
                        val values = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        cfgEdit { it.withKey(field, stringArray(values)) }
                    }
                )
            }
        }
    }

    listOf(
        Triple("movies", 0, R.string.aiostreams_config_size_movies_min),
        Triple("movies", 1, R.string.aiostreams_config_size_movies_max),
        Triple("series", 0, R.string.aiostreams_config_size_series_min),
        Triple("series", 1, R.string.aiostreams_config_size_series_max),
    ).forEach { (kind, end, label) ->
        val path = listOf("size", "global", kind)
        val range = (config.atPath(path) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }
        val min = range?.getOrNull(0)?.takeIf { it > 0 }
        val max = range?.getOrNull(1)?.takeIf { it > 0 }
        item(key = "cfg_size_${kind}_$end") {
            CfgTextRow(
                ui = ui,
                title = stringResource(label),
                subtitle = stringResource(R.string.aiostreams_config_size_description),
                value = (if (end == 0) min else max)?.let { formatGb(it / BYTES_PER_GB) }.orEmpty(),
                onCommit = { text ->
                    val bytes = text.trim().replace(',', '.').toDoubleOrNull()?.let { it * BYTES_PER_GB }
                    val newMin = if (end == 0) bytes else min
                    val newMax = if (end == 1) bytes else max
                    cfgEdit { current ->
                        val value = if (newMin == null && newMax == null) {
                            null
                        } else {
                            // The server reads [min, max]; 0 as max means no limit there too.
                            JsonArray(listOf(JsonPrimitive((newMin ?: 0.0).toLong()), JsonPrimitive((newMax ?: 0.0).toLong())))
                        }
                        current.withPath(path, value)
                    }
                }
            )
        }
    }

    cfgToggle("cfg_exclude_uncached", R.string.aiostreams_config_exclude_uncached, R.string.aiostreams_config_exclude_uncached_description,
        config.bool("excludeUncached") == true) { v -> cfgEdit { it.withKey("excludeUncached", JsonPrimitive(v)) } }
    cfgToggle("cfg_exclude_cached", R.string.aiostreams_config_exclude_cached, R.string.aiostreams_config_exclude_cached_description,
        config.bool("excludeCached") == true) { v -> cfgEdit { it.withKey("excludeCached", JsonPrimitive(v)) } }
    cfgToggle("cfg_exclude_packs", R.string.aiostreams_config_exclude_season_packs, R.string.aiostreams_config_exclude_season_packs_description,
        config.bool("excludeSeasonPacks") == true) { v -> cfgEdit { it.withKey("excludeSeasonPacks", JsonPrimitive(v)) } }
    listOf(
        Triple("titleMatching", R.string.aiostreams_config_title_matching, R.string.aiostreams_config_title_matching_description),
        Triple("yearMatching", R.string.aiostreams_config_year_matching, R.string.aiostreams_config_year_matching_description),
        Triple("seasonEpisodeMatching", R.string.aiostreams_config_episode_matching, R.string.aiostreams_config_episode_matching_description),
        Triple("deduplicator", R.string.aiostreams_config_deduplicate, R.string.aiostreams_config_deduplicate_description),
    ).forEach { (field, title, description) ->
        cfgToggle("cfg_$field", title, description, config.cfgPathBool(field, "enabled")) { v ->
            cfgEdit { it.withPath(listOf(field, "enabled"), JsonPrimitive(v)) }
        }
    }
}

@Composable
private fun FilterSummaryRow(title: String, suffix: String, config: JsonObject, onClick: () -> Unit) {
    val summary = FilterMode.entries
        .filter { config.stringList(it.prefix + suffix).isNotEmpty() }
        .map { "${stringResource(it.label)} ${config.stringList(it.prefix + suffix).size}" }
    SettingsActionRow(
        title = title,
        subtitle = null,
        value = summary.joinToString(" · ").ifBlank { stringResource(R.string.aiostreams_config_filter_none) },
        onClick = onClick
    )
}

private fun formatGb(value: Double): String {
    val rounded = kotlin.math.round(value * 100) / 100
    return if (rounded == kotlin.math.floor(rounded)) rounded.toLong().toString() else rounded.toString()
}

// ---------------------------------------------------------------------------------------------
// Sorting

private val SORT_KEYS = listOf(
    "cached", "library", "resolution", "quality", "streamExpressionScore", "streamExpressionMatched", "regexScore",
    "regexPatterns", "language", "subtitle", "visualTag", "audioTag", "audioChannel", "streamType", "encode", "size",
    "bitrate", "service", "seeders", "private", "age", "addon", "keyword", "seadex", "releaseGroup",
)

private fun sortKeyLabel(key: String): String = when (key) {
    "streamExpressionScore" -> "Stream expression score"
    "streamExpressionMatched" -> "Stream expression matched"
    "regexScore" -> "Regex score"
    "regexPatterns" -> "Regex patterns"
    "visualTag" -> "Visual tag"
    "audioTag" -> "Audio tag"
    "audioChannel" -> "Audio channels"
    "streamType" -> "Stream type"
    "releaseGroup" -> "Release group"
    "seadex" -> "SeaDex"
    else -> key.replaceFirstChar { it.uppercase() }
}

private fun LazyListScope.sortingItems(ready: LocalAioStreamsConfigState.Ready, ui: CfgUi) {
    val path = listOf("sortCriteria", "global")
    val criteria = (ready.draft.atPath(path) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val used = criteria.mapNotNull { it.string("key") }.toSet()
    fun write(next: List<JsonElement>) = cfgEdit { it.withPath(path, JsonArray(next)) }

    cfgHeader("cfg_h_sorting", R.string.aiostreams_config_section_sorting)
    item(key = "cfg_sorting_note") {
        CfgNote(null, stringResource(
            if (criteria.isEmpty()) R.string.aiostreams_config_sorting_empty else R.string.aiostreams_config_sorting_note
        ))
    }
    criteria.forEachIndexed { index, criterion ->
        val key = criterion.string("key").orEmpty()
        val descending = criterion.string("direction") != "asc"
        item(key = "cfg_sort_$index:$key") {
            val title = "${index + 1}. ${sortKeyLabel(key)}"
            val actions = listOf(
                stringResource(R.string.aiostreams_config_sort_flip),
                stringResource(R.string.aiostreams_config_move_up),
                stringResource(R.string.aiostreams_config_move_down),
                stringResource(R.string.aiostreams_config_remove),
            )
            SettingsActionRow(
                title = title,
                subtitle = null,
                value = stringResource(if (descending) R.string.aiostreams_config_sort_desc else R.string.aiostreams_config_sort_asc),
                onClick = {
                    ui.choice = CfgChoice(
                        title = title,
                        subtitle = null,
                        options = actions.mapIndexed { i, label -> SettingsPickerOption(i, label) },
                        selected = -1
                    ) { action ->
                        val next = criteria.toMutableList<JsonElement>()
                        when (action) {
                            0 -> next[index] = criterion.withKey("direction", JsonPrimitive(if (descending) "asc" else "desc"))
                            1 -> if (index > 0) next.add(index - 1, next.removeAt(index))
                            2 -> if (index < next.size - 1) next.add(index + 1, next.removeAt(index))
                            else -> next.removeAt(index)
                        }
                        write(next)
                    }
                }
            )
        }
    }
    val unused = SORT_KEYS.filter { it !in used }
    if (unused.isNotEmpty()) {
        item(key = "cfg_sort_add") {
            val title = stringResource(R.string.aiostreams_config_sort_add)
            SettingsActionRow(
                title = title,
                subtitle = null,
                onClick = {
                    ui.choice = CfgChoice(
                        title = title,
                        subtitle = null,
                        options = unused.mapIndexed { i, key -> SettingsPickerOption(i, sortKeyLabel(key)) },
                        selected = -1
                    ) { i ->
                        val entry = JsonObject(mapOf("key" to JsonPrimitive(unused[i]), "direction" to JsonPrimitive("desc")))
                        write(criteria + entry)
                    }
                }
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Formatting

private val FORMATTERS = listOf(
    "gdrive" to "Google Drive",
    "prism" to "Prism",
    "tamtaro" to "Tamtaro",
    "lightgdrive" to "Light Google Drive",
    "minimalisticgdrive" to "Minimalistic Google Drive",
    "torrentio" to "Torrentio",
    "torbox" to "TorBox",
    "custom" to "Custom",
)

private fun LazyListScope.formatterItems(ready: LocalAioStreamsConfigState.Ready, ui: CfgUi) {
    val current = ready.draft.atPath(listOf("formatter", "id")).text()
    cfgHeader("cfg_h_formatter", R.string.aiostreams_config_section_formatter)
    item(key = "cfg_formatter") {
        val title = stringResource(R.string.aiostreams_config_formatter)
        val subtitle = stringResource(R.string.aiostreams_config_formatter_description)
        val selected = FORMATTERS.indexOfFirst { it.first == current }
        SettingsActionRow(
            title = title,
            subtitle = subtitle,
            value = FORMATTERS.getOrNull(selected)?.second ?: current,
            onClick = {
                ui.choice = CfgChoice(
                    title = title,
                    subtitle = subtitle,
                    options = FORMATTERS.mapIndexed { i, (_, label) -> SettingsPickerOption(i, label) },
                    selected = selected
                ) { i ->
                    // Only the id changes, so a custom template stays for switching back.
                    cfgEdit { it.withPath(listOf("formatter", "id"), JsonPrimitive(FORMATTERS[i].first)) }
                }
            }
        )
    }
    if (current == "custom") {
        listOf(
            Triple("name", R.string.aiostreams_config_formatter_name, R.string.aiostreams_config_formatter_name_description),
            Triple("description", R.string.aiostreams_config_formatter_desc, R.string.aiostreams_config_formatter_desc_description),
        ).forEach { (field, title, description) ->
            val path = listOf("formatter", "definitions", "custom", field)
            item(key = "cfg_formatter_custom_$field") {
                CfgTextRow(
                    ui = ui,
                    title = stringResource(title),
                    subtitle = stringResource(description),
                    value = ready.draft.atPath(path).text().orEmpty(),
                    multiline = true,
                    onCommit = { value -> cfgEdit { it.withPath(path, JsonPrimitive(value)) } }
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Building blocks

internal fun JsonObject.cfgPathBool(vararg path: String): Boolean =
    (atPath(path.toList()) as? JsonPrimitive)?.booleanOrNull == true

internal fun LazyListScope.cfgHeader(key: String, titleRes: Int) {
    item(key = key) {
        Text(
            text = stringResource(titleRes).uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = NuvioTheme.colors.TextTertiary,
            modifier = Modifier.padding(start = NuvioTheme.spacing.sm, top = NuvioTheme.spacing.md)
        )
    }
}

internal fun LazyListScope.cfgToggle(
    key: String,
    titleRes: Int,
    descriptionRes: Int,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    item(key = key) {
        SettingsToggleRow(
            title = stringResource(titleRes),
            subtitle = stringResource(descriptionRes),
            checked = checked,
            expandSubtitleOnFocus = true,
            onToggle = { onChange(!checked) }
        )
    }
}

@Composable
internal fun CfgNote(title: String?, text: String?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xs),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (title != null) {
            Text(text = title, style = MaterialTheme.typography.titleSmall, color = NuvioTheme.colors.TextPrimary)
        }
        if (text != null) {
            Text(text = text, style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextSecondary)
        }
    }
}

/** A text value shown in its row, typed in a dialog. */
@Composable
internal fun CfgTextRow(
    ui: CfgUi,
    title: String,
    subtitle: String?,
    value: String,
    secret: Boolean = false,
    multiline: Boolean = false,
    onCommit: (String) -> Unit
) {
    val trimmed = value.trim().replace('\n', ' ')
    val shown = when {
        trimmed.isBlank() -> stringResource(R.string.aiostreams_config_not_set)
        secret -> if (trimmed.length <= 4) "••••" else "••••••${trimmed.takeLast(4)}"
        trimmed.length > 28 -> trimmed.take(27) + "…"
        else -> trimmed
    }
    SettingsActionRow(
        title = title,
        subtitle = subtitle,
        value = shown,
        onClick = { ui.text = AioTextInput(title, subtitle, value, secret, onCommit).also { it.multiline = multiline } }
    )
}
