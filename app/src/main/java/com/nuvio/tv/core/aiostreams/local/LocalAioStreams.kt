package com.nuvio.tv.core.aiostreams.local

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.security.KeyStore
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AIOStreams running on this device: the server bundle that the Full build packs as an asset, run
 * by the Node it packs as `libaiostreams_node.so`, with AIOStreams' own engine
 * (`libaiostreams_engine.so`) for usenet and torrent streaming. It listens on loopback, and
 * [addonBaseUrl] is its addon while it runs, which the addon list adds as a built-in addon.
 *
 * It is one server per device, with one configuration of its own: created on first start, with a
 * password the configure page asks for. Nothing about it is synced: the addon URL only works here.
 * The server keeps its data in the app's files and its caches in the app's cache.
 *
 * Android 8 or later: [isAvailable] is false before it, which guards the Process APIs used here.
 */
@android.annotation.SuppressLint("NewApi")
object LocalAioStreams {
    private const val TAG = "LocalAioStreams"

    const val NODE_LIBRARY = "libaiostreams_node.so"
    const val ENGINE_LIBRARY = "libaiostreams_engine.so"
    const val IMPERSONATE_LIBRARY = "libaiostreams_impersonate.so"
    const val SERVER_ASSET = "aiostreams/aiostreams-server.zip"
    const val ADDON_NAME = "AIOStreams (On device)"

    /** The admin user, for the dashboard and the SABnzbd, qBittorrent, WebDAV and proxy APIs. */
    const val ADMIN_USER = "admin"

    private const val PREFS = "local_aiostreams"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_ALLOW_NETWORK = "allow_network"
    private const val KEY_PORT = "port"
    private const val KEY_BUNDLE_STAMP = "bundle_stamp"
    private const val KEY_SECRET = "secret_key"
    private const val KEY_UUID = "uuid"
    private const val KEY_PASSWORD = "password"
    private const val KEY_ENCRYPTED_PASSWORD = "encrypted_password"
    private const val KEY_ALIAS = "nuvio_local_aiostreams"

    private const val PREFERRED_PORT = 11470
    private const val READY_TIMEOUT_MS = 180_000L
    private const val STOP_TIMEOUT_MS = 6_000L
    private const val LOG_LIMIT_BYTES = 2L * 1024 * 1024
    private const val LOG_LINES = 300

    /** The smallest default configuration the server accepts; the configure page fills in the rest. */
    private val DEFAULT_CONFIG = JSONObject()
        .put("presets", JSONArray())
        .put("formatter", JSONObject().put("id", "gdrive"))
        .put("sortCriteria", JSONObject().put("global", JSONArray()))

    sealed interface State {
        /** This build has no runtime, or not for this device's processor. */
        data object Unavailable : State
        data object Stopped : State
        data class Starting(val step: String) : State
        /** [networkAddress] is set while other devices can reach it. */
        data class Running(val port: Int, val lanAccess: Boolean, val networkAddress: String? = null) : State
        data class Failed(val message: String) : State
    }

    /** The configuration the app uses, to sign in on the configure page. */
    data class Account(val uuid: String, val password: String, val encryptedPassword: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycle = Mutex()

    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences

    private val _state = MutableStateFlow<State>(State.Stopped)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _allowNetwork = MutableStateFlow(false)

    /** Whether other devices on the network can always reach it, as they can a hosted AIOStreams. */
    val allowNetwork: StateFlow<Boolean> = _allowNetwork.asStateFlow()

    private val _addonBaseUrl = MutableStateFlow<String?>(null)

    /** The addon's base URL (its manifest is `<url>/manifest.json`) while the server runs. */
    val addonBaseUrl: StateFlow<String?> = _addonBaseUrl.asStateFlow()

    private val _addonRevision = MutableStateFlow(0)

    /** Bumped when the configuration may have changed, so the addon list reads the manifest again. */
    val addonRevision: StateFlow<Int> = _addonRevision.asStateFlow()

    private val _account = MutableStateFlow<Account?>(null)
    val account: StateFlow<Account?> = _account.asStateFlow()

    private val recentLog = ArrayDeque<String>()
    private val _log = MutableStateFlow<List<String>>(emptyList())

    /** The server's last lines, for the settings screen. */
    val log: StateFlow<List<String>> = _log.asStateFlow()

    @Volatile private var process: Process? = null
    @Volatile private var lanAccess = false

    /** Once, from Application.onCreate: starts the server if it was left on. */
    fun initialize(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!isAvailable()) {
            _state.value = State.Unavailable
            return
        }
        _enabled.value = prefs.getBoolean(KEY_ENABLED, false)
        _allowNetwork.value = prefs.getBoolean(KEY_ALLOW_NETWORK, false)
        _account.value = readAccount()
        if (_enabled.value) scope.launch { start() }
    }

    /** Whether this build carries the runtime for this device. */
    fun isAvailable(): Boolean {
        if (!::appContext.isInitialized) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val libs = File(appContext.applicationInfo.nativeLibraryDir)
        if (!File(libs, NODE_LIBRARY).isFile || !File(libs, ENGINE_LIBRARY).isFile) return false
        return runCatching { appContext.assets.open(SERVER_ASSET).close() }.isSuccess
    }

    fun setEnabled(value: Boolean) {
        if (!isAvailable()) return
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        _enabled.value = value
        scope.launch { if (value) start() else stop() }
    }

    /**
     * Lets other devices reach it: Jellyfin clients, Stremio elsewhere, the dashboard, the
     * SABnzbd/qBittorrent APIs and shares. Its address then becomes the network one.
     */
    fun setAllowNetwork(value: Boolean) {
        if (_allowNetwork.value == value) return
        prefs.edit().putBoolean(KEY_ALLOW_NETWORK, value).apply()
        _allowNetwork.value = value
        if (_enabled.value) restart()
    }

    /**
     * Opens the server to the local network, so a phone can reach the configure page, or closes it
     * again. Either restarts it, since the server binds once.
     */
    fun setLanAccess(value: Boolean) {
        if (lanAccess == value) return
        lanAccess = value
        // Already open while other devices are allowed.
        if (_enabled.value && !_allowNetwork.value) restart()
    }

    /** After the configure page: the manifest lists what the configuration now provides. */
    fun refreshAddon() {
        _addonRevision.update { it + 1 }
    }

    fun restart() {
        scope.launch {
            stop()
            if (_enabled.value) start()
        }
    }

    /** Whether [url] is this device's AIOStreams addon, as it is while the server runs. */
    fun isLocalUrl(url: String?): Boolean {
        val base = _addonBaseUrl.value ?: return false
        return url != null && url.trimEnd('/').startsWith(base.trimEnd('/'), ignoreCase = true)
    }

    /** The configure page for [host], signed in by UUID; the password is [account]'s. */
    fun configureUrl(host: String = "127.0.0.1"): String? {
        val running = _state.value as? State.Running ?: return null
        val account = _account.value ?: return "http://$host:${running.port}/stremio/configure"
        return "http://$host:${running.port}/stremio/${account.uuid}/${account.encryptedPassword}/configure"
    }

    /** The dashboard, where the admin user signs in to change the server's settings. */
    fun dashboardUrl(host: String = "127.0.0.1"): String? {
        val running = _state.value as? State.Running ?: return null
        return "http://$host:${running.port}/dashboard"
    }

    /**
     * Forgets the app's configuration and makes a new, empty one: for a configuration that is
     * gone or whose password was changed on the configure page.
     */
    fun resetConfiguration() {
        scope.launch {
            // A new password too, which the admin user shares.
            prefs.edit().remove(KEY_UUID).remove(KEY_PASSWORD).remove(KEY_ENCRYPTED_PASSWORD).apply()
            _account.value = null
            restart()
        }
    }

    private suspend fun start() = lifecycle.withLock {
        if (process?.isAlive == true) return@withLock
        try {
            _state.value = State.Starting("Preparing")
            val root = File(appContext.filesDir, "aiostreams")
            val app = File(root, "app")
            val data = File(root, "data").apply { mkdirs() }
            val cache = File(appContext.cacheDir, "aiostreams").apply { mkdirs() }
            val tmp = File(cache, "tmp").apply { mkdirs() }
            extractBundle(app)

            val libs = File(appContext.applicationInfo.nativeLibraryDir)
            val port = choosePort()
            val open = lanAccess || _allowNetwork.value
            // Addresses the server hands out must work for whoever asks: on the network, the device's.
            val networkAddress = if (_allowNetwork.value) networkAddress() else null
            val env = mutableMapOf(
                "AIOSTREAMS_ROOT" to app.absolutePath,
                "AIOSTREAMS_HOST" to if (open) "0.0.0.0" else "127.0.0.1",
                "PORT" to port.toString(),
                "BASE_URL" to "http://${networkAddress ?: "127.0.0.1"}:$port",
                "AIOSTREAMS_AUTH" to "$ADMIN_USER:${password()}",
                // Android has no /etc/localtime, so Node would otherwise run in UTC.
                "TZ" to java.util.TimeZone.getDefault().id,
                "SECRET_KEY" to secretKey(),
                "DATABASE_URI" to "sqlite://${File(data, "db.sqlite").absolutePath}",
                "DISK_CACHE_DIR" to cache.absolutePath,
                "ENGINE_PATH" to File(libs, ENGINE_LIBRARY).absolutePath,
                "HOME" to root.absolutePath,
                "TMPDIR" to tmp.absolutePath,
                "NODE_ENV" to "production",
                "LOG_FORMAT" to "text",
            )
            File(libs, IMPERSONATE_LIBRARY).takeIf { it.isFile }?.let {
                env["IMPERSONATION_PATH"] = it.absolutePath
            }

            _state.value = State.Starting("Starting AIOStreams")
            val heap = if (Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()) 384 else 256
            val builder = ProcessBuilder(
                File(libs, NODE_LIBRARY).absolutePath,
                "--max-old-space-size=$heap",
                "--max-semi-space-size=8",
                File(app, "server.mjs").absolutePath,
            ).directory(app).redirectErrorStream(true)
            builder.environment().putAll(env)
            val started = builder.start()
            process = started
            pipeLog(started, File(root, "server.log"))

            waitUntilReady(started, port)
            _state.value = State.Starting("Preparing configuration")
            val account = ensureAccount(port)
            _account.value = account
            _addonBaseUrl.value = "http://127.0.0.1:$port/stremio/${account.uuid}/${account.encryptedPassword}"
            _state.value = State.Running(port, open, networkAddress)
            LocalAioStreamsService.start(appContext)
            Log.i(TAG, "running on port $port")
            watchExit(started)
        } catch (e: Exception) {
            Log.w(TAG, "start failed", e)
            stopProcess()
            _addonBaseUrl.value = null
            _state.value = State.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun stop() = lifecycle.withLock {
        stopProcess()
        if (!_enabled.value) LocalAioStreamsService.stop(appContext)
        _addonBaseUrl.value = null
        _state.value = if (isAvailable()) State.Stopped else State.Unavailable
    }

    private fun stopProcess() {
        val running = process ?: return
        process = null
        // SIGTERM: the server shuts down cleanly and stops its engine.
        running.destroy()
        if (!running.waitFor(STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS)) running.destroyForcibly()
    }

    private fun watchExit(started: Process) {
        scope.launch {
            val code = runCatching { started.waitFor() }.getOrNull()
            if (process !== started) return@launch
            process = null
            _addonBaseUrl.value = null
            _state.value = State.Failed("AIOStreams stopped (exit $code)${lastLine()?.let { ": $it" } ?: ""}")
        }
    }

    /** Unpacks the bundle once per installed build, so an app update brings its server along. */
    private fun extractBundle(app: File) {
        val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        val stamp = "${info.lastUpdateTime}"
        if (prefs.getString(KEY_BUNDLE_STAMP, null) == stamp && File(app, "server.mjs").isFile) return
        _state.value = State.Starting("Unpacking AIOStreams")
        app.deleteRecursively()
        app.mkdirs()
        val canonicalRoot = app.canonicalPath + File.separator
        ZipInputStream(appContext.assets.open(SERVER_ASSET).buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val target = File(app, entry.name)
                if (!target.canonicalPath.startsWith(canonicalRoot)) throw IOException("bad entry ${entry.name}")
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    target.outputStream().use { zip.copyTo(it) }
                }
            }
        }
        prefs.edit().putString(KEY_BUNDLE_STAMP, stamp).apply()
    }

    /** The port used before, so the addon keeps its URL, unless something else took it. */
    private fun choosePort(): Int {
        val saved = prefs.getInt(KEY_PORT, PREFERRED_PORT)
        val port = if (portFree(saved)) saved else ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        if (port != saved) prefs.edit().putInt(KEY_PORT, port).apply()
        return port
    }

    private fun portFree(port: Int): Boolean =
        runCatching { ServerSocket(port, 1, InetAddress.getByName("0.0.0.0")).use { } }.isSuccess

    private suspend fun waitUntilReady(started: Process, port: Int) {
        val deadline = System.currentTimeMillis() + READY_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (!started.isAlive) {
                throw IOException("AIOStreams exited (${started.exitValue()})${lastLine()?.let { ": $it" } ?: ""}")
            }
            if (runCatching { request("GET", port, "/api/v1/health").first == 200 }.getOrDefault(false)) return
            delay(500)
        }
        throw IOException("AIOStreams did not start within ${READY_TIMEOUT_MS / 1000} s")
    }

    /** The saved configuration if the server still has it, otherwise a new one. */
    private fun ensureAccount(port: Int): Account {
        readAccount()?.let { saved ->
            val (code, _) = request("GET", port, "/stremio/${saved.uuid}/${saved.encryptedPassword}/manifest.json")
            if (code == 200) return saved
            Log.w(TAG, "saved configuration answered $code; creating a new one")
        }
        val password = password()
        val body = JSONObject().put("config", DEFAULT_CONFIG).put("password", password)
        val (code, text) = request("POST", port, "/api/v1/user", body.toString())
        val json = runCatching { JSONObject(text) }.getOrNull()
        val created = json?.optJSONObject("data")
        if (code !in 200..299 || created == null) {
            val message = json?.optJSONObject("error")?.optString("message").orEmpty()
            throw IOException("could not create the configuration ($code) $message".trim())
        }
        val account = Account(created.getString("uuid"), password, created.getString("encryptedPassword"))
        prefs.edit()
            .putString(KEY_UUID, account.uuid)
            .putString(KEY_PASSWORD, encrypt(account.password))
            .putString(KEY_ENCRYPTED_PASSWORD, account.encryptedPassword)
            .apply()
        return account
    }

    /** The configuration's password, which the admin user shares: made before the first start. */
    private fun password(): String {
        prefs.getString(KEY_PASSWORD, null)?.let { stored -> decrypt(stored)?.let { return it } }
        val password = readablePassword()
        prefs.edit().putString(KEY_PASSWORD, encrypt(password)).apply()
        return password
    }

    /** The device's address on the local network, IPv4, if it has one. */
    fun networkAddress(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is java.net.Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?.hostAddress
    }.getOrNull()

    private fun readAccount(): Account? {
        val uuid = prefs.getString(KEY_UUID, null) ?: return null
        val password = prefs.getString(KEY_PASSWORD, null)?.let { decrypt(it) } ?: return null
        val encrypted = prefs.getString(KEY_ENCRYPTED_PASSWORD, null) ?: return null
        return Account(uuid, password, encrypted)
    }

    private fun request(method: String, port: Int, path: String, body: String? = null): Pair<Int, String> {
        val connection = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 2_000
            connection.readTimeout = 30_000
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = connection.responseCode
            val stream = if (code >= 400) connection.errorStream else connection.inputStream
            return code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
        } finally {
            connection.disconnect()
        }
    }

    /** Copies the server's output to a capped log file and keeps its last lines. */
    private fun pipeLog(started: Process, file: File) {
        synchronized(recentLog) { recentLog.clear() }
        _log.value = emptyList()
        Thread({
            runCatching {
                if (file.length() > LOG_LIMIT_BYTES) file.delete()
                file.appendText("\n--- started ${java.util.Date()} ---\n")
                java.io.FileWriter(file, true).buffered().use { writer ->
                    started.inputStream.bufferedReader().forEachLine { line ->
                        writer.write(line)
                        writer.newLine()
                        writer.flush()
                        val snapshot = synchronized(recentLog) {
                            recentLog.addLast(line)
                            while (recentLog.size > LOG_LINES) recentLog.removeFirst()
                            recentLog.toList()
                        }
                        _log.update { snapshot }
                    }
                }
            }
        }, "local-aiostreams-log").apply { isDaemon = true }.start()
    }

    private fun lastLine(): String? = synchronized(recentLog) { recentLog.lastOrNull() }

    private fun secretKey(): String {
        prefs.getString(KEY_SECRET, null)?.let { stored -> decrypt(stored)?.let { return it } }
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val key = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(KEY_SECRET, encrypt(key)).apply()
        return key
    }

    /** Easy to type on a phone: four groups of four, without look-alike characters. */
    private fun readablePassword(): String {
        val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
        val random = SecureRandom()
        return (0 until 4).joinToString("-") {
            (0 until 4).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        }
    }

    // The secret key and password, encrypted with a key that never leaves the Keystore.

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey())
        val sealed = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(sealed, Base64.NO_WRAP)
    }

    private fun decrypt(value: String): String? = runCatching {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, bytes, 0, 12))
        cipher.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8)
    }.getOrNull()

    @Synchronized
    private fun keystoreKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
        }.generateKey()
    }
}
