@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.core.usenet.DEFAULT_API_PATH
import com.nuvio.tv.core.usenet.IndexerProtocol
import com.nuvio.tv.core.usenet.IndexerStatus
import com.nuvio.tv.core.usenet.NUVIO_USER_AGENT
import com.nuvio.tv.core.usenet.TorznabConfiguration
import com.nuvio.tv.core.usenet.UsenetIndexer
import com.nuvio.tv.core.usenet.UsenetSourceConfiguration
import com.nuvio.tv.core.usenet.replaceOrAdd
import com.nuvio.tv.ui.components.NuvioDialog

/**
 * Torznab indexers, a source of its own beside Usenet: their torrents play through the debrid
 * service in Integrations, so nothing here depends on Usenet providers.
 */
@Composable
internal fun TorznabSourcesCard(
    configuration: UsenetSourceConfiguration,
    update: (UsenetSourceConfiguration) -> Unit,
    testIndexer: suspend (UsenetIndexer) -> Boolean,
    debridReady: Boolean,
    indexerStatuses: Map<String, IndexerStatus> = emptyMap(),
    /** The search User-Agent an indexer without its own sends, shown in its editor. */
    globalSearchAgent: String = NUVIO_USER_AGENT
) {
    val torznab = configuration.torznab
    fun change(value: TorznabConfiguration) = update(configuration.copy(torznab = value))
    var editing by remember { mutableStateOf<UsenetIndexer?>(null) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var picker by remember { mutableStateOf<String?>(null) }
    val now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val unlimited = stringResource(R.string.usenet_no_limit)

    SettingsGroupCard(title = stringResource(R.string.torznab_title)) {
        SettingsToggleRow(title = stringResource(R.string.torznab_enabled),
            subtitle = stringResource(R.string.torznab_enabled_description), checked = torznab.enabled,
            onToggle = { change(torznab.copy(enabled = !torznab.enabled)) })
        if (!debridReady) SettingsNote(stringResource(R.string.torznab_debrid_needed), tone = SettingsNoteTone.Warning)
        else if (torznab.enabled && !torznab.ready) {
            SettingsNote(stringResource(R.string.torznab_indexers_needed), tone = SettingsNoteTone.Warning)
        }
        torznab.indexers.forEachIndexed { i, item ->
            SettingsActionRow(title = item.name, subtitle = listOfNotNull("${i + 1}. ${item.endpoint.substringBefore('?')}",
                indexerStatusLabel(indexerStatuses[item.id], now)).joinToString(" • "),
                value = stringResource(if (item.enabled) R.string.usenet_source_enabled else R.string.usenet_source_disabled),
                onClick = { selectedId = item.id; picker = "indexer" })
        }
        SettingsActionRow(title = stringResource(R.string.torznab_add_indexer),
            subtitle = stringResource(R.string.torznab_indexer_hint),
            onClick = { editing = UsenetIndexer(apiPath = DEFAULT_API_PATH, protocol = IndexerProtocol.TORZNAB) })
        SettingsToggleRow(title = stringResource(R.string.torznab_only_cached),
            subtitle = stringResource(R.string.torznab_only_cached_description), checked = torznab.onlyCached,
            onToggle = { change(torznab.copy(onlyCached = !torznab.onlyCached)) })
        SettingsActionRow(title = stringResource(R.string.usenet_result_limit),
            subtitle = stringResource(R.string.torznab_result_limit_description),
            value = if (torznab.maxResults == UsenetSourceConfiguration.UNLIMITED_RESULTS) unlimited else torznab.maxResults.toString(),
            onClick = { picker = "limit" })
    }

    when (picker) {
        "indexer" -> {
            val item = torznab.indexers.find { it.id == selectedId }
            if (item != null) NuvioDialog(title = item.name, onDismiss = { picker = null }) {
                val position = torznab.indexers.indexOf(item)
                SettingsActionRow(title = stringResource(R.string.usenet_source_edit), subtitle = null, onClick = {
                    editing = item
                    picker = null
                })
                SettingsToggleRow(title = stringResource(R.string.usenet_source_enabled), subtitle = null, checked = item.enabled,
                    onToggle = {
                        change(torznab.copy(indexers = torznab.indexers.map {
                            if (it.id == item.id) it.copy(enabled = !it.enabled) else it
                        }))
                        picker = null
                    })
                if (position > 0) SettingsActionRow(title = stringResource(R.string.usenet_move_up), subtitle = null, onClick = {
                    change(torznab.copy(indexers = torznab.indexers.moved(position, -1))); picker = null
                })
                if (position < torznab.indexers.lastIndex) SettingsActionRow(title = stringResource(R.string.usenet_move_down),
                    subtitle = null, onClick = {
                        change(torznab.copy(indexers = torznab.indexers.moved(position, 1))); picker = null
                    })
                SettingsActionRow(title = stringResource(R.string.usenet_source_delete), subtitle = null, onClick = {
                    picker = "delete"
                })
            }
        }
        "delete" -> NuvioDialog(title = stringResource(R.string.usenet_source_delete),
            subtitle = stringResource(R.string.usenet_delete_confirm), onDismiss = { picker = null }) {
            SettingsDialogActionRow {
                SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = { picker = null })
                SettingsDialogActionButton(text = stringResource(R.string.usenet_source_delete), onClick = {
                    change(torznab.copy(indexers = torznab.indexers.filterNot { it.id == selectedId }))
                    picker = null
                })
            }
        }
        "limit" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_result_limit),
            subtitle = stringResource(R.string.torznab_result_limit_description),
            options = (RESULT_LIMITS.map { SettingsPickerOption(it, it.toString()) } +
                SettingsPickerOption(UsenetSourceConfiguration.UNLIMITED_RESULTS, unlimited)),
            selectedValue = torznab.maxResults,
            onOptionSelected = { change(torznab.copy(maxResults = it)); picker = null },
            onDismiss = { picker = null })
    }

    editing?.let { item ->
        IndexerEditor(item, isNew = torznab.indexers.none { it.id == item.id }, testIndexer,
            globalSearchAgent = globalSearchAgent,
            onDismiss = { editing = null }, onSetUpFromPhone = null,
            onSave = {
                change(torznab.copy(indexers = torznab.indexers.replaceOrAdd(it.copy(protocol = IndexerProtocol.TORZNAB)) { p -> p.id }))
                editing = null
            },
            addTitle = R.string.torznab_add_indexer, editTitle = R.string.torznab_edit_indexer,
            hint = R.string.torznab_indexer_hint)
    }
}

private val RESULT_LIMITS = listOf(10, 25, 50, 100, 200)
