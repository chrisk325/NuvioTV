package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.usenet.IndexerProxy
import com.nuvio.tv.core.usenet.UsenetConfiguration
import com.nuvio.tv.core.usenet.UsenetIndexer
import com.nuvio.tv.core.usenet.RemuxDb
import com.nuvio.tv.core.usenet.isValidRemuxDbUrl
import com.nuvio.tv.core.usenet.isValidUserAgent
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.launch

@Composable
internal fun UsenetSettingsCard(
    configuration: UsenetConfiguration,
    update: (UsenetConfiguration) -> Unit,
    /** The indexer whose host the proxy test reaches; null when there is none. */
    proxyTestIndexer: UsenetIndexer? = null,
    testProxy: suspend (IndexerProxy, UsenetIndexer) -> Boolean = { _, _ -> false },
    expanded: Boolean = true,
    onToggle: () -> Unit = {},
    initialFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier
) {
    var picker by remember { mutableStateOf<String?>(null) }
    val automatic = stringResource(R.string.usenet_automatic)
    val profiles = listOf(
        SettingsPickerOption("low-memory", stringResource(R.string.usenet_low_memory)),
        SettingsPickerOption("balanced", stringResource(R.string.usenet_balanced)),
        SettingsPickerOption("throughput", stringResource(R.string.usenet_throughput))
    )
    val section = UsenetSettingsSection.PLAYBACK
    SettingsCollapsibleSection(title = stringResource(section.title), description = stringResource(section.description),
        icon = section.icon, expanded = expanded, onToggle = onToggle, modifier = modifier, focusRequester = initialFocusRequester) {
        SettingsToggleRow(title = stringResource(R.string.usenet_self_hosted),
            subtitle = stringResource(R.string.usenet_self_hosted_description),
            checked = configuration.allowPrivateNetwork,
            onToggle = { update(configuration.copy(allowPrivateNetwork = !configuration.allowPrivateNetwork)) })
        SettingsActionRow(title = stringResource(R.string.usenet_search_user_agent),
            subtitle = stringResource(R.string.usenet_search_user_agent_description),
            value = if (configuration.searchUserAgent.isBlank()) stringResource(R.string.usenet_user_agent_default, configuration.searchAgent)
                else configuration.searchAgent,
            onClick = { picker = "searchUserAgent" })
        SettingsActionRow(title = stringResource(R.string.usenet_download_user_agent),
            subtitle = stringResource(R.string.usenet_download_user_agent_description),
            value = if (configuration.downloadUserAgent.isBlank()) stringResource(R.string.usenet_user_agent_default, configuration.downloadAgent)
                else configuration.downloadAgent,
            onClick = { picker = "downloadUserAgent" })
        SettingsActionRow(title = stringResource(R.string.usenet_indexer_proxy),
            subtitle = stringResource(R.string.usenet_indexer_proxy_description),
            value = when {
                configuration.proxyUnreadable -> stringResource(R.string.usenet_indexer_proxy_unreadable)
                else -> configuration.proxy?.displayName() ?: stringResource(R.string.usenet_indexer_proxy_off)
            },
            onClick = { picker = "indexerProxy" })
        SettingsToggleRow(title = stringResource(R.string.usenet_fallback),
            subtitle = stringResource(R.string.usenet_fallback_description),
            checked = configuration.fallbackEnabled,
            onToggle = { update(configuration.copy(fallbackEnabled = !configuration.fallbackEnabled)) })
        SettingsActionRow(title = stringResource(R.string.usenet_fallback_max_attempts),
            subtitle = stringResource(R.string.usenet_fallback_max_attempts_description),
            value = configuration.fallbackMaxAttempts.toString(), onClick = { picker = "fallbackAttempts" })
        SettingsToggleRow(title = stringResource(R.string.usenet_hole_filling),
            subtitle = stringResource(R.string.usenet_hole_filling_description),
            checked = configuration.holeFilling,
            onToggle = { update(configuration.copy(holeFilling = !configuration.holeFilling)) })
        SettingsToggleRow(title = stringResource(R.string.usenet_par2_repair),
            subtitle = stringResource(R.string.usenet_par2_repair_description),
            checked = configuration.par2Repair,
            onToggle = { update(configuration.copy(par2Repair = !configuration.par2Repair)) })
        SettingsToggleRow(title = stringResource(R.string.usenet_remuxdb),
            subtitle = stringResource(R.string.usenet_remuxdb_description),
            checked = configuration.remuxDb,
            onToggle = { update(configuration.copy(remuxDb = !configuration.remuxDb)) })
        if (configuration.remuxDb) {
            SettingsActionRow(title = stringResource(R.string.usenet_remuxdb_url),
                subtitle = stringResource(R.string.usenet_remuxdb_url_description),
                value = configuration.remuxDbUrl.ifBlank { RemuxDb.DEFAULT_URL },
                onClick = { picker = "remuxDbUrl" })
        }
        if (configuration.holeFilling) {
            SettingsActionRow(title = stringResource(R.string.usenet_max_missing_articles),
                subtitle = stringResource(R.string.usenet_max_missing_articles_description),
                value = configuration.maxMissingArticles.toString(), onClick = { picker = "missingArticles" })
            SettingsActionRow(title = stringResource(R.string.usenet_max_consecutive_missing),
                subtitle = stringResource(R.string.usenet_max_consecutive_missing_description),
                value = configuration.maxConsecutiveMissing.toString(), onClick = { picker = "consecutiveMissing" })
        }
        SettingsToggleRow(title = stringResource(R.string.usenet_prefetch_results),
            subtitle = stringResource(R.string.usenet_prefetch_results_description),
            checked = configuration.prefetchResults,
            onToggle = { update(configuration.copy(prefetchResults = !configuration.prefetchResults)) })
        SettingsToggleRow(title = stringResource(R.string.usenet_cache_nzb),
            subtitle = stringResource(R.string.usenet_cache_nzb_description),
            checked = configuration.cacheNzb,
            onToggle = { update(configuration.copy(cacheNzb = !configuration.cacheNzb)) })
        SettingsToggleRow(title = stringResource(R.string.usenet_fast_mkv),
            subtitle = stringResource(R.string.usenet_fast_mkv_description),
            checked = configuration.fastMkvStartup,
            onToggle = { update(configuration.copy(fastMkvStartup = !configuration.fastMkvStartup)) })
        SettingsToggleRow(title = stringResource(R.string.usenet_fast_nzb),
            subtitle = stringResource(R.string.usenet_fast_nzb_description),
            checked = configuration.fastNzbFetch,
            onToggle = { update(configuration.copy(fastNzbFetch = !configuration.fastNzbFetch)) })
        SettingsToggleRow(title = stringResource(R.string.usenet_prewarm),
            subtitle = stringResource(R.string.usenet_prewarm_description),
            checked = configuration.prewarmOnLaunch,
            onToggle = { update(configuration.copy(prewarmOnLaunch = !configuration.prewarmOnLaunch)) })
        SettingsActionRow(title = stringResource(R.string.usenet_profile),
            subtitle = stringResource(R.string.usenet_profile_description),
            value = profiles.first { it.value == configuration.profile }.title, onClick = { picker = "profile" })
        SettingsActionRow(title = stringResource(R.string.usenet_read_ahead),
            subtitle = stringResource(R.string.usenet_read_ahead_description),
            value = configuration.readAhead.takeIf { it > 0 }?.toString() ?: automatic, onClick = { picker = "ahead" })
        SettingsActionRow(title = stringResource(R.string.usenet_connections),
            subtitle = stringResource(R.string.usenet_connections_description),
            value = configuration.maxConnections.takeIf { it > 0 }?.toString() ?: automatic, onClick = { picker = "connections" })
    }
    when (picker) {
        "missingArticles" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_max_missing_articles),
            options = (1..50).map { SettingsPickerOption(it, it.toString()) },
            selectedValue = configuration.maxMissingArticles, onOptionSelected = {
                update(configuration.copy(maxMissingArticles = it, maxConsecutiveMissing = minOf(configuration.maxConsecutiveMissing, it)))
                picker = null
            }, onDismiss = { picker = null })
        "consecutiveMissing" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_max_consecutive_missing),
            options = (1..minOf(10, configuration.maxMissingArticles)).map { SettingsPickerOption(it, it.toString()) },
            selectedValue = configuration.maxConsecutiveMissing, onOptionSelected = {
                update(configuration.copy(maxConsecutiveMissing = it)); picker = null
            }, onDismiss = { picker = null })
        "fallbackAttempts" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_fallback_max_attempts),
            options = (1..50).map { SettingsPickerOption(it, it.toString()) },
            selectedValue = configuration.fallbackMaxAttempts, onOptionSelected = { update(configuration.copy(fallbackMaxAttempts = it)); picker = null }, onDismiss = { picker = null })
        "profile" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_profile), options = profiles,
            selectedValue = configuration.profile, onOptionSelected = { update(configuration.copy(profile = it)); picker = null }, onDismiss = { picker = null })
        "ahead" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_read_ahead),
            options = listOf(0, 2, 4, 8, 16, 24, 32, 48, 64, 96, 128, 256, 512).map { SettingsPickerOption(it, if (it == 0) automatic else it.toString()) },
            selectedValue = configuration.readAhead, onOptionSelected = { update(configuration.copy(readAhead = it)); picker = null }, onDismiss = { picker = null })
        "connections" -> SettingsSingleChoiceDialog(title = stringResource(R.string.usenet_connections),
            options = listOf(0, 4, 8, 12, 16, 20, 24, 32, 40, 50, 60, 80, 100, 150, 200, 300, 500).map { SettingsPickerOption(it, if (it == 0) automatic else it.toString()) },
            selectedValue = configuration.maxConnections, onOptionSelected = { update(configuration.copy(maxConnections = it)); picker = null }, onDismiss = { picker = null })
        "searchUserAgent" -> UserAgentEditor(
            title = stringResource(R.string.usenet_search_user_agent),
            description = stringResource(R.string.usenet_search_user_agent_description),
            agent = configuration.searchAgent,
            update = { update(configuration.copy(searchUserAgent = it)) }, onDismiss = { picker = null })
        "downloadUserAgent" -> UserAgentEditor(
            title = stringResource(R.string.usenet_download_user_agent),
            description = stringResource(R.string.usenet_download_user_agent_description),
            agent = configuration.downloadAgent,
            update = { update(configuration.copy(downloadUserAgent = it)) }, onDismiss = { picker = null })
        "remuxDbUrl" -> RemuxDbUrlEditor(
            url = configuration.remuxDbUrl.ifBlank { RemuxDb.DEFAULT_URL },
            update = { update(configuration.copy(remuxDbUrl = it)) }, onDismiss = { picker = null })
        "indexerProxy" -> IndexerProxyEditor(
            current = configuration.proxy,
            testIndexer = proxyTestIndexer,
            test = testProxy,
            save = { update(configuration.copy(indexerProxy = it, proxyUnreadable = false)) },
            onDismiss = { picker = null })
    }
}

/**
 * Edits the indexer proxy. The login has fields of its own, so the address shown never carries it;
 * a login written into the address is kept when the fields are left empty.
 */
@Composable
private fun IndexerProxyEditor(
    current: IndexerProxy?,
    testIndexer: UsenetIndexer?,
    test: suspend (IndexerProxy, UsenetIndexer) -> Boolean,
    save: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf(current?.displayName().orEmpty()) }
    var username by remember { mutableStateOf(current?.username.orEmpty()) }
    var password by remember { mutableStateOf(current?.password.orEmpty()) }
    var invalid by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    // Keyed by the tested proxy, so a result that arrives after an edit is not shown for the new values.
    var tested by remember { mutableStateOf<Pair<IndexerProxy, Boolean>?>(null) }

    fun entered(): IndexerProxy? {
        val parsed = IndexerProxy.parse(address) ?: return null
        return if (username.isBlank()) parsed else parsed.copy(username = username.trim(), password = password)
            .let { IndexerProxy.parse(it.url()) }
    }
    fun changed() { invalid = false }

    NuvioDialog(title = stringResource(R.string.usenet_indexer_proxy),
        subtitle = stringResource(R.string.usenet_indexer_proxy_description), onDismiss = onDismiss) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SourceField(stringResource(R.string.usenet_indexer_proxy_address), address, { address = it; changed() })
            SourceField(stringResource(R.string.usenet_indexer_proxy_username), username, { username = it; changed() })
            SourceField(stringResource(R.string.usenet_indexer_proxy_password), password, { password = it; changed() }, secret = true)
        }
        val host = testIndexer?.apiUrl?.substringAfter("://")?.substringBefore('/')?.substringBefore('?')?.substringAfter('@').orEmpty()
        val result = tested?.takeIf { it.first == entered() }?.second
        when {
            invalid -> Text(stringResource(R.string.usenet_indexer_proxy_invalid), color = NuvioTheme.colors.TextSecondary)
            testIndexer == null -> Text(stringResource(R.string.usenet_indexer_proxy_test_no_indexer), color = NuvioTheme.colors.TextSecondary)
            testing -> Text(stringResource(R.string.usenet_indexer_proxy_testing), color = NuvioTheme.colors.TextSecondary)
            result != null -> Text(stringResource(
                if (result) R.string.usenet_indexer_proxy_test_success else R.string.usenet_indexer_proxy_test_failed, host),
                color = NuvioTheme.colors.TextSecondary)
        }
        SettingsDialogActionRow {
            if (current != null) {
                SettingsDialogActionButton(text = stringResource(R.string.usenet_indexer_proxy_turn_off), onClick = { save(""); onDismiss() })
            }
            SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
            if (testIndexer != null) {
                SettingsDialogActionButton(text = stringResource(R.string.usenet_indexer_proxy_test), enabled = !testing, onClick = {
                    val proxy = entered()
                    if (proxy == null) invalid = true
                    else scope.launch {
                        testing = true; tested = null
                        try { tested = proxy to test(proxy, testIndexer) } finally { testing = false }
                    }
                })
            }
            SettingsDialogActionButton(text = stringResource(R.string.action_save), primary = true, onClick = {
                val proxy = entered()
                if (proxy == null) invalid = true else { save(proxy.url()); onDismiss() }
            })
        }
    }
}

@Composable
private fun RemuxDbUrlEditor(url: String, update: (String) -> Unit, onDismiss: () -> Unit) {
    var value by remember { mutableStateOf(url) }
    var error by remember { mutableStateOf(false) }
    // Blank, or the default unchanged, keeps the default.
    fun save(url: String) {
        val trimmed = url.trim().trimEnd('/')
        update(if (trimmed == RemuxDb.DEFAULT_URL) "" else trimmed); onDismiss()
    }
    NuvioDialog(title = stringResource(R.string.usenet_remuxdb_url), subtitle = stringResource(R.string.usenet_remuxdb_url_description), onDismiss = onDismiss) {
        SourceField(stringResource(R.string.usenet_remuxdb_url), value, { value = it; error = false })
        if (error) Text(stringResource(R.string.usenet_remuxdb_url_invalid), color = NuvioTheme.colors.TextSecondary)
        SettingsDialogActionRow {
            SettingsDialogActionButton(text = stringResource(R.string.usenet_user_agent_reset), onClick = { save("") })
            SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
            SettingsDialogActionButton(text = stringResource(R.string.action_save), primary = true, onClick = {
                if (isValidRemuxDbUrl(value.trim().trimEnd('/'))) save(value) else error = true
            })
        }
    }
}

/** Edits a User-Agent as free text; [resetLabel] names the button that clears it. */
@Composable
internal fun UserAgentEditor(title: String, description: String, agent: String,
    update: (String) -> Unit, onDismiss: () -> Unit,
    resetLabel: String = stringResource(R.string.usenet_user_agent_reset)) {
    // Opens with the User-Agent being sent, so Nuvio's default can be read and edited.
    var value by remember(title) { mutableStateOf(agent) }
    var error by remember(title) { mutableStateOf(false) }
    // Blank, or Nuvio's own unchanged, keeps the automatic one that follows app updates.
    fun save(agent: String) { update(agent.trim()); onDismiss() }
    NuvioDialog(title = title, subtitle = description, onDismiss = onDismiss) {
        SourceField(stringResource(R.string.usenet_user_agent), value, { value = it; error = false })
        if (error) Text(stringResource(R.string.usenet_user_agent_invalid), color = NuvioTheme.colors.TextSecondary)
        SettingsDialogActionRow {
            SettingsDialogActionButton(text = resetLabel, onClick = { save("") })
            SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
            SettingsDialogActionButton(text = stringResource(R.string.action_save), primary = true, onClick = {
                if (isValidUserAgent(value.trim())) save(value) else error = true
            })
        }
    }
}
