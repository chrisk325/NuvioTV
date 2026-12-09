package com.nuvio.tv.core.vpn

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

enum class VpnStatus {
    /** Turned off, or no file saved. */
    OFF,

    /** On, but the system has not been allowed to let the app run a VPN. */
    NEEDS_PERMISSION,
    CONNECTING,
    CONNECTED,
    FAILED,
}

data class VpnStats(
    val receivedBytes: Long,
    val sentBytes: Long,
    /** When a peer last answered, or null before the first handshake. */
    val lastHandshakeEpochMs: Long?,
)

data class WireGuardVpnUiState(
    /** Whether this build can run the tunnel at all. */
    val supported: Boolean = false,
    val enabled: Boolean = false,
    val summary: WireGuardConfigText.Summary? = null,
    val bypassLocalNetwork: Boolean = true,
    val status: VpnStatus = VpnStatus.OFF,
    /** Why the tunnel is down, as the platform put it. */
    val failure: String? = null,
    val stats: VpnStats? = null,
)

sealed interface WireGuardSaveResult {
    data object Saved : WireGuardSaveResult

    /** Not a WireGuard file the app can use. */
    data class Invalid(val problem: WireGuardConfigText.Problem) : WireGuardSaveResult

    /** Shaped like one, but the tunnel library refused it, for [reason]. */
    data class Refused(val reason: String) : WireGuardSaveResult
}

/** How the torrent and Usenet engines may reach the internet right now. */
sealed interface EngineRoute {
    /** The VPN is off: straight out. */
    data object Direct : EngineRoute

    /** Through the tunnel; [generation] changes each time it is brought up. */
    data class Tunnel(val generation: Long) : EngineRoute

    /** The VPN is on but not connected: the engines must not start, or they would leak. */
    data object Blocked : EngineRoute
}

/** What a platform gives the VPN: on Android, VpnService through the WireGuard tunnel library. */
interface WireGuardVpnPlatform {
    fun loadEnabled(): Boolean
    fun saveEnabled(enabled: Boolean)
    fun loadConfig(): String?
    fun saveConfig(config: String?)
    fun loadBypassLocalNetwork(): Boolean
    fun saveBypassLocalNetwork(bypass: Boolean)

    /** Null when the tunnel library accepts [config], else why it does not. */
    fun validate(config: String): String?

    fun hasPermission(): Boolean

    /** Shows the system's VPN consent; [onResult] says whether it was given. */
    fun requestPermission(onResult: (Boolean) -> Unit)

    /** Brings the tunnel up with [config], replacing one that is up; throws with the reason it could not. */
    suspend fun up(config: String, bypassLocalNetwork: Boolean)

    suspend fun down()

    fun stats(): VpnStats?

    /** Set by [WireGuardVpn]: the platform calls it when the tunnel goes down without being asked to. */
    var onTunnelLost: (() -> Unit)?
}

/**
 * A WireGuard tunnel the app runs for its own traffic, as the AIOStreams apps do for their
 * torrent and Usenet engines. On Android it is a VPN that only this app's processes use, so the
 * torrent engine and the Usenet engine's child process both go through it, and nothing else on
 * the device does. While it is on but not connected, the engines refuse to start ([route]).
 */
object WireGuardVpn {
    private const val CONNECT_WAIT_MS = 20_000L

    private val _state = MutableStateFlow(WireGuardVpnUiState())
    val state: StateFlow<WireGuardVpnUiState> = _state.asStateFlow()

    private val _route = MutableStateFlow<EngineRoute>(EngineRoute.Direct)

    /** The engines restart when this changes, so no connection outlives the route it was opened on. */
    val route: StateFlow<EngineRoute> = _route.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private var platform: WireGuardVpnPlatform? = null
    private var config: String? = null
    private var generation = 0L
    private var connectJob: Job? = null

    val isSupported: Boolean
        get() = platform != null

    fun install(target: WireGuardVpnPlatform) {
        if (platform != null) return
        platform = target
        target.onTunnelLost = ::tunnelLost
        config = target.loadConfig()?.takeIf { it.isNotBlank() }
        val summary = config?.let { (WireGuardConfigText.check(it) as? WireGuardConfigText.Check.Valid)?.summary }
        if (summary == null) config = null
        val enabled = target.loadEnabled() && config != null
        _state.value = WireGuardVpnUiState(
            supported = true,
            enabled = enabled,
            summary = summary,
            bypassLocalNetwork = target.loadBypassLocalNetwork(),
        )
        if (enabled) {
            if (target.hasPermission()) connect() else publish(VpnStatus.NEEDS_PERMISSION)
        } else {
            publish(VpnStatus.OFF)
        }
    }

    /**
     * Saves [text] as the tunnel's file if it is one; reconnects with it when the VPN is on.
     */
    fun saveConfig(text: String): WireGuardSaveResult {
        val target = platform ?: return WireGuardSaveResult.Refused("unsupported")
        val trimmed = text.trim()
        val summary = when (val check = WireGuardConfigText.check(trimmed)) {
            is WireGuardConfigText.Check.Invalid -> return WireGuardSaveResult.Invalid(check.problem)
            is WireGuardConfigText.Check.Valid -> check.summary
        }
        target.validate(trimmed)?.let { return WireGuardSaveResult.Refused(it) }
        config = trimmed
        target.saveConfig(trimmed)
        _state.update { it.copy(summary = summary) }
        if (_state.value.enabled) connect()
        return WireGuardSaveResult.Saved
    }

    fun removeConfig() {
        val target = platform ?: return
        config = null
        target.saveConfig(null)
        _state.update { it.copy(summary = null) }
        setEnabled(false)
    }

    fun setEnabled(enabled: Boolean) {
        val target = platform ?: return
        val allowed = enabled && config != null
        target.saveEnabled(allowed)
        _state.update { it.copy(enabled = allowed) }
        if (!allowed) {
            disconnect()
        } else if (target.hasPermission()) {
            connect()
        } else {
            publish(VpnStatus.NEEDS_PERMISSION)
            requestPermission()
        }
    }

    fun requestPermission() {
        val target = platform ?: return
        target.requestPermission { granted ->
            if (!_state.value.enabled) return@requestPermission
            if (granted) connect() else publish(VpnStatus.NEEDS_PERMISSION)
        }
    }

    fun setBypassLocalNetwork(bypass: Boolean) {
        val target = platform ?: return
        target.saveBypassLocalNetwork(bypass)
        _state.update { it.copy(bypassLocalNetwork = bypass) }
        if (_state.value.enabled) connect()
    }

    /** Tries again after a failure, such as no network when the app started. */
    fun retry() {
        val target = platform ?: return
        if (!_state.value.enabled) return
        if (target.hasPermission()) connect() else requestPermission()
    }

    fun refreshStats() {
        val target = platform ?: return
        if (_state.value.status != VpnStatus.CONNECTED) return
        val stats = runCatching { target.stats() }.getOrNull()
        _state.update { it.copy(stats = stats) }
    }

    /**
     * The route the engines may take, waiting for a tunnel that is coming up. A tunnel that
     * failed is tried once more first, as the network may have come back since.
     */
    suspend fun awaitEngineRoute(timeoutMs: Long = CONNECT_WAIT_MS): EngineRoute {
        val current = _state.value
        if (!current.enabled) return EngineRoute.Direct
        if (current.status == VpnStatus.FAILED && platform?.hasPermission() == true) connect()
        withTimeoutOrNull(timeoutMs) {
            _state.first { it.status != VpnStatus.CONNECTING }
        }
        return _route.value
    }

    private fun connect() {
        val target = platform ?: return
        val previous = connectJob
        publish(VpnStatus.CONNECTING)
        connectJob = scope.launch {
            previous?.join()
            mutex.withLock {
                val text = config
                if (!_state.value.enabled || text == null) return@withLock
                try {
                    target.up(text, _state.value.bypassLocalNetwork)
                    generation += 1
                    publish(VpnStatus.CONNECTED)
                } catch (error: Throwable) {
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    publish(VpnStatus.FAILED, failure = error.message ?: error::class.simpleName)
                }
            }
        }
    }

    private fun disconnect() {
        val target = platform ?: return
        val previous = connectJob
        publish(VpnStatus.OFF)
        connectJob = scope.launch {
            previous?.join()
            mutex.withLock {
                if (_state.value.enabled) return@withLock
                runCatching { target.down() }
                publish(VpnStatus.OFF)
            }
        }
    }

    private fun tunnelLost() {
        if (!_state.value.enabled || _state.value.status != VpnStatus.CONNECTED) return
        publish(VpnStatus.FAILED, failure = "lost")
    }

    private fun publish(status: VpnStatus, failure: String? = null) {
        _state.update {
            it.copy(
                status = status,
                failure = failure,
                stats = if (status == VpnStatus.CONNECTED) it.stats else null,
            )
        }
        _route.value = when {
            !_state.value.enabled -> EngineRoute.Direct
            status == VpnStatus.CONNECTED -> EngineRoute.Tunnel(generation)
            else -> EngineRoute.Blocked
        }
    }
}
