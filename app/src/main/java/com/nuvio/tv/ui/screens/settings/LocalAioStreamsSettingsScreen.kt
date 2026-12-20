@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.nuvio.tv.ui.components.tv.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.aiostreams.local.LocalAioStreams
import com.nuvio.tv.core.aiostreams.local.LocalAioStreamsConfigRepository
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.addon.QrCodeOverlay
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Settings → Integrations → AIOStreams (On device): runs AIOStreams and its engine locally. */
@Composable
fun LocalAioStreamsSettingsContent(
    initialFocusRequester: FocusRequester? = null
) {
    var showConfig by remember { mutableStateOf(false) }
    var backFromConfig by remember { mutableStateOf(false) }
    val configRowFocusRequester = remember { FocusRequester() }
    if (showConfig) {
        val configFocusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { configFocusRequester.requestFocus() } }
        LocalAioStreamsConfigContent(
            onBack = {
                showConfig = false
                backFromConfig = true
            },
            initialFocusRequester = configFocusRequester
        )
        return
    }
    LaunchedEffect(backFromConfig) {
        // Back from the TV configuration: focus returns to its row.
        if (backFromConfig) {
            backFromConfig = false
            runCatching { configRowFocusRequester.requestFocus() }
        }
    }
    val context = LocalContext.current
    val state by LocalAioStreams.state.collectAsStateWithLifecycle()
    val enabled by LocalAioStreams.enabled.collectAsStateWithLifecycle()
    val account by LocalAioStreams.account.collectAsStateWithLifecycle()
    val log by LocalAioStreams.log.collectAsStateWithLifecycle()
    val allowNetwork by LocalAioStreams.allowNetwork.collectAsStateWithLifecycle()
    val available = state !is LocalAioStreams.State.Unavailable
    val running = state as? LocalAioStreams.State.Running

    // What the phone opens: the configure page, or the dashboard.
    var phoneTarget by remember { mutableStateOf<PhoneTarget?>(null) }
    val phoneSetup = phoneTarget != null
    var showReset by remember { mutableStateOf(false) }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var qrUrl by remember { mutableStateOf<String?>(null) }
    val configureFocusRequester = remember { FocusRequester() }
    val noNetwork = stringResource(R.string.local_aiostreams_no_network)

    // Open to the network only while the code is shown; the addon is read again on closing.
    DisposableEffect(phoneSetup) {
        if (phoneSetup) LocalAioStreams.setLanAccess(true)
        onDispose {
            if (phoneSetup) {
                LocalAioStreams.setLanAccess(false)
                LocalAioStreams.refreshAddon()
            }
        }
    }
    LaunchedEffect(phoneTarget, running?.lanAccess) {
        qrBitmap = null
        qrUrl = null
        if (!phoneSetup || running?.lanAccess != true) return@LaunchedEffect
        val ip = DeviceIpAddress.get(context)
        val url = ip?.let {
            if (phoneTarget == PhoneTarget.Dashboard) LocalAioStreams.dashboardUrl(it) else LocalAioStreams.configureUrl(it)
        }
        qrUrl = url ?: noNetwork
        qrBitmap = url?.let { withContext(Dispatchers.Default) { QrCodeGenerator.generate(it) } }
    }

    val statusText = when (val current = state) {
        LocalAioStreams.State.Unavailable -> stringResource(R.string.local_aiostreams_status_unavailable)
        LocalAioStreams.State.Stopped -> stringResource(R.string.local_aiostreams_status_stopped)
        is LocalAioStreams.State.Starting -> current.step
        is LocalAioStreams.State.Running -> if (current.networkAddress != null) {
            stringResource(R.string.local_aiostreams_status_running_network, current.networkAddress, current.port)
        } else if (current.lanAccess) {
            stringResource(R.string.local_aiostreams_status_running_lan, current.port)
        } else {
            stringResource(R.string.local_aiostreams_status_running, current.port)
        }
        is LocalAioStreams.State.Failed -> stringResource(R.string.local_aiostreams_status_failed, current.message)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SettingsDetailHeader(
                title = stringResource(R.string.local_aiostreams_title),
                subtitle = stringResource(R.string.local_aiostreams_subtitle)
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
                        item(key = "local_aiostreams_enabled") {
                            SettingsToggleRow(
                                title = stringResource(R.string.local_aiostreams_enable_title),
                                subtitle = stringResource(R.string.local_aiostreams_enable_subtitle),
                                checked = enabled,
                                enabled = available,
                                onToggle = { LocalAioStreams.setEnabled(!enabled) },
                                modifier = if (initialFocusRequester != null) {
                                    Modifier.focusRequester(initialFocusRequester)
                                } else {
                                    Modifier
                                }
                            )
                        }
                        item(key = "local_aiostreams_status") {
                            SettingsActionRow(
                                title = stringResource(R.string.local_aiostreams_status_title),
                                subtitle = stringResource(R.string.local_aiostreams_status_subtitle),
                                value = statusText,
                                enabled = available && enabled,
                                onClick = { LocalAioStreams.restart() }
                            )
                        }
                        item(key = "local_aiostreams_network") {
                            SettingsToggleRow(
                                title = stringResource(R.string.local_aiostreams_network_title),
                                subtitle = stringResource(R.string.local_aiostreams_network_subtitle),
                                checked = allowNetwork,
                                enabled = available,
                                onToggle = { LocalAioStreams.setAllowNetwork(!allowNetwork) }
                            )
                        }
                        account?.let { current ->
                            item(key = "local_aiostreams_uuid") {
                                SettingsActionRow(
                                    title = stringResource(R.string.local_aiostreams_uuid_title),
                                    subtitle = stringResource(R.string.local_aiostreams_account_subtitle),
                                    value = current.uuid,
                                    onClick = {}
                                )
                            }
                            item(key = "local_aiostreams_password") {
                                SettingsActionRow(
                                    title = stringResource(R.string.local_aiostreams_password_title),
                                    subtitle = stringResource(R.string.local_aiostreams_account_subtitle),
                                    value = current.password,
                                    onClick = {}
                                )
                            }
                            item(key = "local_aiostreams_admin") {
                                SettingsActionRow(
                                    title = stringResource(R.string.local_aiostreams_admin_title),
                                    subtitle = stringResource(R.string.local_aiostreams_admin_subtitle),
                                    value = "${LocalAioStreams.ADMIN_USER} / ${current.password}",
                                    onClick = {}
                                )
                            }
                        }
                        item(key = "local_aiostreams_configure_tv") {
                            SettingsActionRow(
                                title = stringResource(R.string.local_aiostreams_config_title),
                                subtitle = stringResource(R.string.local_aiostreams_config_subtitle),
                                enabled = running != null,
                                onClick = { showConfig = true },
                                modifier = Modifier.focusRequester(configRowFocusRequester)
                            )
                        }
                        item(key = "local_aiostreams_configure") {
                            SettingsActionRow(
                                title = stringResource(R.string.local_aiostreams_configure_title),
                                subtitle = stringResource(R.string.local_aiostreams_configure_subtitle),
                                enabled = running != null,
                                onClick = { phoneTarget = PhoneTarget.Configure },
                                modifier = Modifier.focusRequester(configureFocusRequester)
                            )
                        }
                        item(key = "local_aiostreams_dashboard") {
                            SettingsActionRow(
                                title = stringResource(R.string.local_aiostreams_dashboard_title),
                                subtitle = stringResource(R.string.local_aiostreams_dashboard_subtitle),
                                enabled = running != null,
                                onClick = { phoneTarget = PhoneTarget.Dashboard }
                            )
                        }
                        item(key = "local_aiostreams_refresh") {
                            SettingsActionRow(
                                title = stringResource(R.string.local_aiostreams_refresh_title),
                                subtitle = stringResource(R.string.local_aiostreams_refresh_subtitle),
                                enabled = running != null,
                                onClick = { LocalAioStreams.refreshAddon() }
                            )
                        }
                        item(key = "local_aiostreams_reset") {
                            SettingsActionRow(
                                title = stringResource(R.string.local_aiostreams_reset_title),
                                subtitle = stringResource(R.string.local_aiostreams_reset_subtitle),
                                enabled = running != null,
                                onClick = { showReset = true }
                            )
                        }
                        if (log.isNotEmpty()) {
                            item(key = "local_aiostreams_log_title") {
                                Text(
                                    text = stringResource(R.string.local_aiostreams_log_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = NuvioTheme.colors.TextSecondary
                                )
                            }
                            items(log.takeLast(40)) { line ->
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NuvioTheme.colors.TextTertiary,
                                    maxLines = 3
                                )
                            }
                        }
                    }
                    SettingsVerticalScrollIndicators(state = listState)
                }
            }
        }

        if (phoneSetup) {
            QrCodeOverlay(
                qrBitmap = qrBitmap,
                serverUrl = qrUrl,
                instruction = if (phoneTarget == PhoneTarget.Dashboard) {
                    stringResource(
                        R.string.local_aiostreams_dashboard_instruction,
                        LocalAioStreams.ADMIN_USER,
                        account?.password.orEmpty()
                    )
                } else {
                    stringResource(R.string.local_aiostreams_configure_instruction, account?.password.orEmpty())
                },
                status = if (running?.lanAccess == true) null else statusText,
                onClose = {
                    phoneTarget = null
                    runCatching { configureFocusRequester.requestFocus() }
                },
                modifier = Modifier.clip(settingsGroupShape())
            )
        }
    }

    if (showReset) {
        NuvioDialog(
            onDismiss = { showReset = false },
            title = stringResource(R.string.local_aiostreams_reset_title),
            subtitle = stringResource(R.string.local_aiostreams_reset_confirm)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)) {
                Button(onClick = {
                    showReset = false
                    LocalAioStreams.resetConfiguration()
                    LocalAioStreamsConfigRepository.reset()
                }) {
                    Text(stringResource(R.string.local_aiostreams_reset_action))
                }
                Button(onClick = { showReset = false }) {
                    Text(stringResource(R.string.local_aiostreams_cancel))
                }
            }
        }
    }
}

private enum class PhoneTarget { Configure, Dashboard }
