package com.nuvio.tv.core.aiostreams.local

import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import kotlin.random.Random

/**
 * One option of an AIOStreams preset or service, as the server's `/api/v1/status` describes it.
 * The app draws these the way the configure page does, so every addon the server knows can be
 * set up natively, including ones added after this app was built.
 */
data class AioStreamsOption(
    val id: String,
    val name: String,
    val description: String,
    val type: String,
    val required: Boolean = false,
    val advanced: Boolean = false,
    val default: JsonElement? = null,
    val forced: JsonElement? = null,
    val choices: List<Pair<JsonElement, String>> = emptyList(),
    val subOptions: List<AioStreamsOption> = emptyList(),
    val intent: String? = null,
    val min: Double? = null,
    val max: Double? = null,
) {
    /** Kinds the app edits itself; the rest stay as the configure page left them. */
    val isEditable: Boolean get() = type in EDITABLE_TYPES

    /** Notes rather than values. */
    val isNote: Boolean get() = type == "alert"

    companion object {
        val EDITABLE_TYPES = setOf(
            "string", "password", "number", "boolean", "select", "select-with-custom",
            "multi-select", "url", "oauth", "subsection",
        )
    }
}

data class AioStreamsPresetInfo(
    val id: String,
    val name: String,
    val description: String,
    val category: String?,
    val builtin: Boolean,
    val disabledReason: String?,
    val removed: Boolean,
    val resources: List<String>,
    val options: List<AioStreamsOption>,
)

data class AioStreamsServiceInfo(
    val id: String,
    val name: String,
    val signUpText: String?,
    val credentials: List<AioStreamsOption>,
)

/** What this server offers: its addons (presets) and services. */
data class AioStreamsCatalog(
    val version: String?,
    val presets: List<AioStreamsPresetInfo>,
    val services: List<AioStreamsServiceInfo>,
) {
    fun preset(id: String): AioStreamsPresetInfo? = presets.firstOrNull { it.id == id }
}

sealed interface LocalAioStreamsConfigState {
    /** The server is not running, so there is nothing to edit. */
    data object NotRunning : LocalAioStreamsConfigState
    data object Loading : LocalAioStreamsConfigState
    data class Failed(val message: String) : LocalAioStreamsConfigState

    /**
     * [draft] is [saved] with the edits made in the app; [save] sends it. Fields the app does not
     * show ride along untouched, so nothing set on the configure page is lost.
     */
    data class Ready(
        val catalog: AioStreamsCatalog,
        val saved: JsonObject,
        val draft: JsonObject,
        val saving: Boolean = false,
        val error: String? = null,
        val savedOnce: Boolean = false,
        /** Changes when the draft is replaced rather than edited, so text fields read it again. */
        val generation: Int = 0,
    ) : LocalAioStreamsConfigState {
        val dirty: Boolean get() = draft != saved
    }
}

/**
 * The on-device AIOStreams configuration, read and saved through the server's own API
 * (`GET`/`PUT /api/v1/user`, signed in with the app's configuration ID and password).
 */
object LocalAioStreamsConfigRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private var loadJob: Job? = null

    /** The server and configuration [state] was read from: another one means reading again. */
    private var loadedFrom: String? = null
    private var generations = 0

    private val _state = MutableStateFlow<LocalAioStreamsConfigState>(LocalAioStreamsConfigState.NotRunning)
    val state: StateFlow<LocalAioStreamsConfigState> = _state.asStateFlow()

    /** Reads the configuration, unless it is already loaded and [force] is false. */
    fun load(force: Boolean = false) {
        val current = _state.value
        val base = apiBase()
        val account = LocalAioStreams.account.value
        if (base == null || account == null) {
            loadJob?.cancel()
            loadedFrom = null
            _state.value = LocalAioStreamsConfigState.NotRunning
            return
        }
        val source = "$base|${account.uuid}"
        val loaded = current is LocalAioStreamsConfigState.Ready || current is LocalAioStreamsConfigState.Loading
        if (!force && loaded && loadedFrom == source) return
        loadedFrom = source
        loadJob?.cancel()
        _state.value = LocalAioStreamsConfigState.Loading
        loadJob = scope.launch {
            _state.value = runCatching {
                val catalog = parseCatalog(call("GET", "$base/status", null, null))
                val config = fetchConfig(base, account)
                LocalAioStreamsConfigState.Ready(catalog = catalog, saved = config, draft = config, generation = ++generations)
            }.getOrElse { LocalAioStreamsConfigState.Failed(it.message ?: it.toString()) }
        }
    }

    /** Applies an edit to the draft; nothing reaches the server until [save]. */
    fun edit(transform: (JsonObject) -> JsonObject) {
        _state.update { current ->
            if (current is LocalAioStreamsConfigState.Ready && !current.saving) {
                current.copy(draft = transform(current.draft), error = null, savedOnce = false)
            } else {
                current
            }
        }
    }

    fun discard() {
        _state.update { current ->
            if (current is LocalAioStreamsConfigState.Ready) current.copy(draft = current.saved, error = null, generation = ++generations) else current
        }
    }

    fun save() {
        val current = _state.value as? LocalAioStreamsConfigState.Ready ?: return
        if (current.saving) return
        val base = apiBase()
        val account = LocalAioStreams.account.value
        if (base == null || account == null) {
            _state.value = LocalAioStreamsConfigState.NotRunning
            return
        }
        _state.value = current.copy(saving = true, error = null)
        scope.launch {
            val result = runCatching {
                val body = buildJsonObject {
                    put("config", current.draft)
                    // Older servers read the sign-in from the body rather than the header.
                    put("uuid", account.uuid)
                    put("password", account.password)
                }
                call("PUT", "$base/user", body.toString(), account)
                fetchConfig(base, account)
            }
            _state.update { latest ->
                val ready = latest as? LocalAioStreamsConfigState.Ready ?: return@update latest
                result.fold(
                    onSuccess = { config ->
                        // Edits made while saving stay in the draft.
                        val replaced = ready.draft == current.draft
                        ready.copy(
                            saved = config,
                            draft = if (replaced) config else ready.draft,
                            saving = false,
                            savedOnce = true,
                            generation = if (replaced) ++generations else ready.generation,
                        )
                    },
                    onFailure = { ready.copy(saving = false, error = it.message ?: it.toString()) },
                )
            }
            if (result.isSuccess) LocalAioStreams.refreshAddon()
        }
    }

    /**
     * The catalogs the draft's addons offer, as the configure page lists them (`POST
     * /api/v1/catalogs`): objects with id, name, type, addonName, hideable, genreRequired and
     * searchable. The server asks each addon for its manifest, so this can take a while.
     */
    suspend fun fetchCatalogs(): List<JsonObject> {
        val current = _state.value as? LocalAioStreamsConfigState.Ready
            ?: throw IllegalStateException("The configuration is not loaded")
        val base = apiBase() ?: throw IllegalStateException("AIOStreams is not running")
        val body = buildJsonObject { put("userData", current.draft) }
        val data = call("POST", "$base/catalogs", body.toString(), LocalAioStreams.account.value)
        return (data as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    }

    /** Forgets what was read, for a server that stopped or a new configuration. */
    fun reset() {
        loadJob?.cancel()
        loadedFrom = null
        _state.value = LocalAioStreamsConfigState.NotRunning
    }

    private fun apiBase(): String? {
        val running = LocalAioStreams.state.value as? LocalAioStreams.State.Running ?: return null
        return "http://127.0.0.1:${running.port}/api/v1"
    }

    private suspend fun fetchConfig(base: String, account: LocalAioStreams.Account): JsonObject {
        val query = "raw=true&uuid=${encode(account.uuid)}&password=${encode(account.password)}"
        val data = call("GET", "$base/user?$query", null, account)
        return (data as? JsonObject)?.get("userData") as? JsonObject
            ?: throw IllegalStateException("The server sent no configuration")
    }

    /** One API call: the response's `data`, or its error message thrown. */
    private suspend fun call(method: String, url: String, body: String?, account: LocalAioStreams.Account?): JsonElement? {
        val (status, text) = withContext(Dispatchers.IO) {
            // Loopback only: the server is on this device.
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = 5_000
                connection.readTimeout = 60_000
                connection.setRequestProperty("Accept", "application/json")
                if (account != null) {
                    val token = Base64.encodeToString("${account.uuid}:${account.password}".toByteArray(), Base64.NO_WRAP)
                    connection.setRequestProperty("Authorization", "Basic $token")
                }
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = connection.responseCode
                val stream = if (code >= 400) connection.errorStream else connection.inputStream
                code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
            } finally {
                connection.disconnect()
            }
        }
        val parsed = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        val success = parsed?.get("success")?.let { (it as? JsonPrimitive)?.booleanOrNull }
        if (status !in 200..299 || success == false) {
            val error = parsed?.get("error") as? JsonObject
            val message = error?.string("message") ?: parsed?.string("detail") ?: "HTTP $status"
            throw IllegalStateException("AIOStreams answered $status: $message")
        }
        return parsed?.get("data")
    }

    private fun parseCatalog(data: JsonElement?): AioStreamsCatalog {
        val root = data as? JsonObject ?: throw IllegalStateException("The server sent no status")
        val settings = root["settings"] as? JsonObject
        val presets = (settings?.get("presets") as? JsonArray).orEmpty().mapNotNull { element ->
            val preset = element as? JsonObject ?: return@mapNotNull null
            val id = preset.string("ID") ?: return@mapNotNull null
            val disabled = preset["DISABLED"] as? JsonObject
            AioStreamsPresetInfo(
                id = id,
                name = preset.string("NAME") ?: id,
                description = preset.string("DESCRIPTION").orEmpty(),
                category = preset.string("CATEGORY"),
                builtin = preset.bool("BUILTIN") == true,
                disabledReason = disabled?.takeIf { it.bool("disabled") == true }?.string("reason"),
                removed = disabled?.bool("removed") == true,
                resources = (preset["SUPPORTED_RESOURCES"] as? JsonArray).orEmpty().mapNotNull { it.text() },
                options = parseOptions(preset["OPTIONS"]),
            )
        }
        val services = when (val raw = settings?.get("services")) {
            is JsonObject -> raw.values.toList()
            is JsonArray -> raw.toList()
            else -> emptyList()
        }.mapNotNull { element ->
            val service = element as? JsonObject ?: return@mapNotNull null
            val id = service.string("id") ?: return@mapNotNull null
            AioStreamsServiceInfo(
                id = id,
                name = service.string("name") ?: id,
                signUpText = service.string("signUpText"),
                credentials = parseOptions(service["credentials"]),
            )
        }
        return AioStreamsCatalog(version = root.string("version"), presets = presets, services = services)
    }

    private fun parseOptions(element: JsonElement?): List<AioStreamsOption> =
        (element as? JsonArray).orEmpty().mapNotNull { item ->
            val option = item as? JsonObject ?: return@mapNotNull null
            val id = option.string("id") ?: return@mapNotNull null
            val constraints = option["constraints"] as? JsonObject
            AioStreamsOption(
                id = id,
                name = option.string("name").orEmpty(),
                description = option.string("description").orEmpty(),
                type = option.string("type") ?: "string",
                required = option.bool("required") == true,
                advanced = option.bool("advanced") == true,
                default = option["default"]?.takeUnless { it is JsonNull },
                forced = option["forced"]?.takeUnless { it is JsonNull },
                choices = (option["options"] as? JsonArray).orEmpty().mapNotNull { choice ->
                    val entry = choice as? JsonObject ?: return@mapNotNull null
                    val value = entry["value"] ?: return@mapNotNull null
                    value to (entry.string("label") ?: value.text().orEmpty())
                },
                subOptions = parseOptions(option["subOptions"]),
                intent = option.string("intent"),
                min = (constraints?.get("min") as? JsonPrimitive)?.doubleOrNull,
                max = (constraints?.get("max") as? JsonPrimitive)?.doubleOrNull,
            )
        }

    private fun encode(value: String): String = buildString {
        value.encodeToByteArray().forEach { byte ->
            val c = byte.toInt().toChar()
            if (c.isLetterOrDigit() && c.code < 128 || c in "-_.~") append(c)
            else append('%').append((byte.toInt() and 0xff).toString(16).uppercase().padStart(2, '0'))
        }
    }
}

// Small JSON helpers for the configuration, which the app edits as plain JSON.

internal fun JsonObject.string(key: String): String? = this[key].text()

internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull

/** This object with [key] set to [value], or removed when [value] is null. */
internal fun JsonObject.withKey(key: String, value: JsonElement?): JsonObject =
    JsonObject(if (value == null || value is JsonNull) this - key else this + (key to value))

/** This object with the value at [path] set, making the objects on the way. */
internal fun JsonObject.withPath(path: List<String>, value: JsonElement?): JsonObject {
    if (path.size == 1) return withKey(path[0], value)
    val child = this[path[0]] as? JsonObject ?: JsonObject(emptyMap())
    return withKey(path[0], child.withPath(path.drop(1), value))
}

internal fun JsonObject.atPath(path: List<String>): JsonElement? {
    var current: JsonElement? = this
    for (key in path) current = (current as? JsonObject)?.get(key) ?: return null
    return current
}

internal fun JsonObject.stringList(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { it.text() }

internal fun stringArray(values: List<String>): JsonArray? =
    values.takeIf { it.isNotEmpty() }?.let { list -> JsonArray(list.map { JsonPrimitive(it) }) }

/** A preset instance ID the configuration does not use yet, as the configure page makes them. */
internal fun newPresetInstanceId(config: JsonObject): String {
    val taken = (config["presets"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonObject)?.string("instanceId") }.toSet()
    while (true) {
        val id = Random.nextInt(0xfff).toString(16).padStart(3, '0')
        if (id !in taken) return id
    }
}

/** A new preset's options: each option's forced value, else its default, as the configure page does. */
internal fun defaultPresetOptions(preset: AioStreamsPresetInfo): JsonObject = JsonObject(
    preset.options.mapNotNull { option ->
        (option.forced ?: option.default)?.let { option.id to it }
    }.toMap(),
)

/** Markdown links and emphasis as plain text, for descriptions written for the configure page. */
internal fun plainDescription(markdown: String): String = markdown
    .replace(Regex("""\[([^\]]+)]\(([^)]+)\)"""), "$1")
    .replace(Regex("""\*\*([^*]+)\*\*"""), "$1")
    .replace(Regex("""`([^`]+)`"""), "$1")
    .trim()

/** The first link in a description, to open from the row. */
internal fun firstLink(markdown: String?): String? =
    markdown?.let { Regex("""\[[^\]]+]\((https?://[^)]+)\)""").find(it)?.groupValues?.get(1) }
