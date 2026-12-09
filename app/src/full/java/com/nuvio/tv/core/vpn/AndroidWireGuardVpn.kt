package com.nuvio.tv.core.vpn

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.SharedPreferences
import android.net.VpnService
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.wireguard.android.backend.BackendException
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.BadConfigException
import com.wireguard.config.Config
import java.io.BufferedReader
import java.io.StringReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "WireGuardVpn"

/**
 * The tunnel on Android: the WireGuard project's own userspace implementation (GoBackend)
 * behind a VpnService that only this app's package is allowed into. The Usenet engine runs as
 * a child process of the app, under the same user, so its traffic is the app's traffic.
 */
internal class AndroidWireGuardVpn(context: Context) : WireGuardVpnPlatform {
    private val appContext = context.applicationContext
    private val preferences: SharedPreferences =
        appContext.getSharedPreferences("wireguard_vpn", Context.MODE_PRIVATE)
    private val backend by lazy { GoBackend(appContext) }

    @Volatile
    private var changing = false
    private var launcher: ActivityResultLauncher<android.content.Intent>? = null
    private var pendingPermission: ((Boolean) -> Unit)? = null

    override var onTunnelLost: (() -> Unit)? = null

    private val tunnel = object : Tunnel {
        override fun getName(): String = "nuvio"

        override fun onStateChange(newState: Tunnel.State) {
            // Our own changes report here too; only a tunnel stopped from outside, such as by
            // another VPN app taking over or the user revoking it, is a loss.
            if (newState == Tunnel.State.DOWN && !changing) {
                Log.w(TAG, "tunnel went down without being asked to")
                onTunnelLost?.invoke()
            }
        }
    }

    /** Lets [activity] show the system's VPN consent; called each time it is created. */
    fun attach(activity: ComponentActivity) {
        val registered = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = pendingPermission
            pendingPermission = null
            callback?.invoke(result.resultCode == Activity.RESULT_OK || hasPermission())
        }
        launcher = registered
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (launcher === registered) launcher = null
            }
        })
    }

    override fun loadEnabled(): Boolean = preferences.getBoolean(KEY_ENABLED, false)

    override fun saveEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    override fun loadConfig(): String? = preferences.getString(KEY_CONFIG, null)

    override fun saveConfig(config: String?) {
        preferences.edit().apply { if (config == null) remove(KEY_CONFIG) else putString(KEY_CONFIG, config) }.apply()
    }

    override fun loadBypassLocalNetwork(): Boolean = preferences.getBoolean(KEY_BYPASS_LAN, true)

    override fun saveBypassLocalNetwork(bypass: Boolean) {
        preferences.edit().putBoolean(KEY_BYPASS_LAN, bypass).apply()
    }

    override fun validate(config: String): String? =
        try {
            parse(config, bypassLocalNetwork = true)
            null
        } catch (error: Exception) {
            describe(error)
        }

    override fun hasPermission(): Boolean = VpnService.prepare(appContext) == null

    override fun requestPermission(onResult: (Boolean) -> Unit) {
        val intent = VpnService.prepare(appContext) ?: return onResult(true)
        val target = launcher ?: return onResult(false)
        pendingPermission = onResult
        try {
            target.launch(intent)
        } catch (_: ActivityNotFoundException) {
            // Some TV builds ship without the consent screen; a VPN cannot be started there.
            pendingPermission = null
            onResult(false)
        }
    }

    override suspend fun up(config: String, bypassLocalNetwork: Boolean) = withContext(Dispatchers.IO) {
        val parsed = try {
            parse(config, bypassLocalNetwork)
        } catch (error: Exception) {
            throw IllegalStateException(describe(error), error)
        }
        changing = true
        try {
            backend.setState(tunnel, Tunnel.State.UP, parsed)
            Log.i(TAG, "tunnel up")
        } catch (error: Exception) {
            runCatching { backend.setState(tunnel, Tunnel.State.DOWN, null) }
            throw IllegalStateException(describe(error), error)
        } finally {
            changing = false
        }
        Unit
    }

    override suspend fun down() = withContext(Dispatchers.IO) {
        changing = true
        try {
            backend.setState(tunnel, Tunnel.State.DOWN, null)
            Log.i(TAG, "tunnel down")
        } finally {
            changing = false
        }
        Unit
    }

    override fun stats(): VpnStats? {
        val statistics = backend.getStatistics(tunnel)
        val handshake = statistics.peers()
            .mapNotNull { statistics.peer(it)?.latestHandshakeEpochMillis() }
            .filter { it > 0L }
            .maxOrNull()
        return VpnStats(
            receivedBytes = statistics.totalRx(),
            sentBytes = statistics.totalTx(),
            lastHandshakeEpochMs = handshake,
        )
    }

    private fun parse(config: String, bypassLocalNetwork: Boolean): Config =
        Config.parse(
            BufferedReader(
                StringReader(WireGuardConfigText.forApp(config, appContext.packageName, bypassLocalNetwork)),
            ),
        )

    private fun describe(error: Throwable): String = when (error) {
        is BadConfigException -> buildString {
            append(error.section.name.lowercase().replaceFirstChar(Char::uppercase))
            append(' ')
            append(error.location.getName())
            append(": ")
            append(error.reason.name.lowercase().replace('_', ' '))
            error.text?.toString()?.takeIf { it.isNotBlank() && !error.location.getName().endsWith("Key") }
                ?.let { append(" (").append(it).append(')') }
        }
        is BackendException -> when (error.reason) {
            BackendException.Reason.VPN_NOT_AUTHORIZED -> "Android has not allowed the app to run a VPN."
            BackendException.Reason.DNS_RESOLUTION_FAILURE -> "The server's name could not be looked up."
            BackendException.Reason.UNABLE_TO_START_VPN -> "Android did not start the VPN."
            BackendException.Reason.TUN_CREATION_ERROR -> "Android refused to create the VPN interface."
            else -> "The tunnel did not start (${error.reason.name.lowercase().replace('_', ' ')})."
        }
        else -> error.message ?: error::class.java.simpleName
    }

    private companion object {
        const val KEY_ENABLED = "enabled"
        const val KEY_CONFIG = "config"
        const val KEY_BYPASS_LAN = "bypass_local_network"
    }
}

/** Installs the VPN in builds that have it. */
internal object WireGuardVpnInstaller {
    private var platform: AndroidWireGuardVpn? = null

    fun install(activity: ComponentActivity) {
        val current = platform ?: AndroidWireGuardVpn(activity).also { platform = it }
        current.attach(activity)
        WireGuardVpn.install(current)
    }
}
