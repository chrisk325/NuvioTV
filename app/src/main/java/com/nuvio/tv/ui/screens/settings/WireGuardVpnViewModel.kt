package com.nuvio.tv.ui.screens.settings

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.core.server.WireGuardConfigServer
import com.nuvio.tv.core.util.readAppLogoBytes
import com.nuvio.tv.core.util.withAppLocale
import com.nuvio.tv.core.vpn.WireGuardConfigText
import com.nuvio.tv.core.vpn.WireGuardSaveResult
import com.nuvio.tv.core.vpn.WireGuardVpn
import com.nuvio.tv.core.vpn.WireGuardVpnUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.SecureRandom
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class WireGuardImportState(
    val isActive: Boolean = false,
    val qrCodeBitmap: Bitmap? = null,
    val serverUrl: String? = null,
    val error: String? = null,
    val received: Boolean = false
)

@HiltViewModel
class WireGuardVpnViewModel @Inject constructor(
    @ApplicationContext private val context: Context
) : ViewModel() {

    val state: StateFlow<WireGuardVpnUiState> = WireGuardVpn.state

    private val mutableImportState = MutableStateFlow(WireGuardImportState())
    val importState: StateFlow<WireGuardImportState> = mutableImportState.asStateFlow()
    private val logoBytes: ByteArray? by lazy { context.readAppLogoBytes() }
    private var server: WireGuardConfigServer? = null

    init {
        viewModelScope.launch {
            while (isActive) {
                WireGuardVpn.refreshStats()
                delay(2_000)
            }
        }
    }

    fun setEnabled(enabled: Boolean) = WireGuardVpn.setEnabled(enabled)

    fun setBypassLocalNetwork(bypass: Boolean) = WireGuardVpn.setBypassLocalNetwork(bypass)

    fun requestPermission() = WireGuardVpn.requestPermission()

    fun retry() = WireGuardVpn.retry()

    fun removeConfig() = WireGuardVpn.removeConfig()

    fun startImport() {
        stopServer()
        val ip = DeviceIpAddress.get(context)
        if (ip == null) {
            showImportError(R.string.error_network_required)
            return
        }
        val token = ByteArray(12).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val startedServer = WireGuardConfigServer.startOnAvailablePort(
            context = context,
            token = token,
            onConfigReceived = ::receive,
            logoProvider = { logoBytes }
        )
        if (startedServer == null) {
            showImportError(R.string.error_server_ports_unavailable)
            return
        }
        server = startedServer
        val url = "http://$ip:${startedServer.listeningPort}/$token"
        mutableImportState.value = WireGuardImportState(
            isActive = true,
            qrCodeBitmap = QrCodeGenerator.generate(url, 512),
            serverUrl = url
        )
    }

    fun stopImport() {
        stopServer()
        mutableImportState.value = WireGuardImportState()
    }

    /** Called on the server's thread; the answer goes back to the phone. */
    private fun receive(text: String): String? {
        val localized = context.withAppLocale()
        val refused = when (val result = WireGuardVpn.saveConfig(text)) {
            WireGuardSaveResult.Saved -> null
            is WireGuardSaveResult.Invalid -> localized.getString(problemText(result.problem))
            is WireGuardSaveResult.Refused -> localized.getString(R.string.settings_vpn_problem_refused, result.reason)
        }
        if (refused == null) {
            mutableImportState.value = mutableImportState.value.copy(received = true)
            viewModelScope.launch {
                delay(IMPORT_CLOSE_DELAY_MS)
                stopImport()
            }
        }
        return refused
    }

    private fun showImportError(message: Int) {
        mutableImportState.value = WireGuardImportState(
            isActive = true,
            error = context.withAppLocale().getString(message)
        )
    }

    private fun stopServer() {
        server?.stop()
        server = null
    }

    override fun onCleared() {
        stopServer()
        super.onCleared()
    }

    private companion object {
        const val IMPORT_CLOSE_DELAY_MS = 1_500L
    }
}

internal fun problemText(problem: WireGuardConfigText.Problem): Int = when (problem) {
    WireGuardConfigText.Problem.EMPTY -> R.string.settings_vpn_problem_empty
    WireGuardConfigText.Problem.TOO_LONG -> R.string.settings_vpn_problem_too_long
    WireGuardConfigText.Problem.NO_INTERFACE -> R.string.settings_vpn_problem_no_interface
    WireGuardConfigText.Problem.NO_PRIVATE_KEY -> R.string.settings_vpn_problem_no_private_key
    WireGuardConfigText.Problem.NO_ADDRESS -> R.string.settings_vpn_problem_no_address
    WireGuardConfigText.Problem.NO_PEER -> R.string.settings_vpn_problem_no_peer
    WireGuardConfigText.Problem.NO_PUBLIC_KEY -> R.string.settings_vpn_problem_no_public_key
    WireGuardConfigText.Problem.NO_ENDPOINT -> R.string.settings_vpn_problem_no_endpoint
    WireGuardConfigText.Problem.NO_ALLOWED_IPS -> R.string.settings_vpn_problem_no_allowed_ips
}
