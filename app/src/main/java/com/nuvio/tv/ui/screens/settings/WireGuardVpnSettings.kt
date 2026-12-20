package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.R
import com.nuvio.tv.core.vpn.VpnStats
import com.nuvio.tv.core.vpn.VpnStatus
import com.nuvio.tv.core.vpn.WireGuardVpnUiState
import com.nuvio.tv.ui.screens.addon.QrCodeOverlay

/**
 * The app's own WireGuard tunnel, like the AIOStreams apps' VPN setting. The `.conf` file comes
 * from a phone, by QR code. Shown only in builds that can run it (the full build).
 */
@Composable
internal fun WireGuardVpnSettingsRows(
    viewModel: WireGuardVpnViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    if (!state.supported) return

    SettingsToggleRow(
        title = stringResource(R.string.settings_vpn_enable),
        subtitle = vpnStatusText(state),
        checked = state.enabled,
        enabled = state.summary != null,
        onToggle = { viewModel.setEnabled(!state.enabled) }
    )
    if (state.enabled && state.status == VpnStatus.NEEDS_PERMISSION) {
        SettingsActionRow(
            title = stringResource(R.string.settings_vpn_allow),
            subtitle = stringResource(R.string.settings_vpn_allow_description),
            onClick = viewModel::requestPermission
        )
    }
    if (state.enabled && state.status == VpnStatus.FAILED) {
        SettingsActionRow(
            title = stringResource(R.string.settings_vpn_retry),
            subtitle = null,
            onClick = viewModel::retry
        )
    }
    SettingsActionRow(
        title = stringResource(R.string.settings_vpn_file),
        subtitle = state.summary?.let { stringResource(R.string.settings_vpn_file_saved, it.endpoint) }
            ?: stringResource(R.string.settings_vpn_file_missing_tv),
        value = stringResource(if (state.summary == null) R.string.settings_vpn_file_add else R.string.settings_vpn_file_replace),
        onClick = viewModel::startImport
    )
    SettingsToggleRow(
        title = stringResource(R.string.settings_vpn_bypass_lan),
        subtitle = stringResource(R.string.settings_vpn_bypass_lan_description),
        checked = state.bypassLocalNetwork,
        onToggle = { viewModel.setBypassLocalNetwork(!state.bypassLocalNetwork) }
    )
    if (state.summary != null) {
        SettingsActionRow(
            title = stringResource(R.string.settings_vpn_remove),
            subtitle = stringResource(R.string.settings_vpn_remove_description),
            onClick = viewModel::removeConfig
        )
    }

    if (importState.isActive) {
        Dialog(
            onDismissRequest = viewModel::stopImport,
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            com.nuvio.tv.ui.components.CinemaFocusOutlineEffect()
            QrCodeOverlay(
                qrBitmap = importState.qrCodeBitmap,
                serverUrl = importState.serverUrl,
                instruction = importState.error ?: stringResource(R.string.settings_vpn_qr_instruction),
                status = if (importState.received) stringResource(R.string.settings_vpn_qr_received) else null,
                onClose = viewModel::stopImport
            )
        }
    }
}

@Composable
private fun vpnStatusText(state: WireGuardVpnUiState): String {
    val status = when {
        state.summary == null -> stringResource(R.string.settings_vpn_status_no_file)
        !state.enabled -> stringResource(R.string.settings_vpn_status_off)
        else -> when (state.status) {
            VpnStatus.OFF, VpnStatus.CONNECTING -> stringResource(R.string.settings_vpn_status_connecting)
            VpnStatus.NEEDS_PERMISSION -> stringResource(R.string.settings_vpn_status_permission)
            VpnStatus.CONNECTED -> stringResource(R.string.settings_vpn_status_connected)
            VpnStatus.FAILED -> stringResource(
                R.string.settings_vpn_status_failed,
                when (state.failure) {
                    "lost" -> stringResource(R.string.settings_vpn_failure_lost)
                    null -> "?"
                    else -> state.failure
                }
            )
        }
    }
    val stats = state.stats?.takeIf { state.status == VpnStatus.CONNECTED }?.let { vpnStatsText(it) }
    return if (stats == null) status else "$status\n$stats"
}

@Composable
private fun vpnStatsText(stats: VpnStats): String {
    val down = formatVpnBytes(stats.receivedBytes)
    val up = formatVpnBytes(stats.sentBytes)
    val handshake = stats.lastHandshakeEpochMs
        ?: return stringResource(R.string.settings_vpn_stats_no_handshake, down, up)
    val seconds = ((System.currentTimeMillis() - handshake) / 1000L).coerceAtLeast(0L)
    val ago = if (seconds < 120) "${seconds}s" else "${seconds / 60}m"
    return stringResource(R.string.settings_vpn_stats, ago, down, up)
}

private fun formatVpnBytes(bytes: Long): String {
    val kib = 1024.0
    val mib = kib * 1024.0
    val gib = mib * 1024.0
    return when {
        bytes >= gib -> "%.1f GB".format(bytes / gib)
        bytes >= mib -> "%.1f MB".format(bytes / mib)
        else -> "%.1f KB".format(bytes / kib)
    }
}
