package com.nuvio.tv.core.aiometadata

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.math.round

// Small readers over provider JSON: every one returns null or empty instead of throwing.

internal fun JsonElement?.asObj(): JsonObject? = this as? JsonObject

internal fun JsonElement?.asArr(): JsonArray? = this as? JsonArray

internal fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

internal fun JsonObject.arr(name: String): JsonArray? = this[name] as? JsonArray

internal fun JsonObject.str(name: String): String? {
    val primitive = this[name] as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    return primitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}

internal fun JsonObject.int(name: String): Int? {
    val primitive = this[name] as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    return primitive.intOrNull ?: primitive.contentOrNull?.trim()?.toDoubleOrNull()?.toInt()
}

internal fun JsonObject.long(name: String): Long? {
    val primitive = this[name] as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    return primitive.longOrNull ?: primitive.contentOrNull?.trim()?.toDoubleOrNull()?.toLong()
}

internal fun JsonObject.double(name: String): Double? {
    val primitive = this[name] as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    return primitive.doubleOrNull ?: primitive.contentOrNull?.trim()?.toDoubleOrNull()
}

internal fun JsonObject.bool(name: String): Boolean? {
    val primitive = this[name] as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    return primitive.contentOrNull?.toBooleanStrictOrNull()
}

internal fun JsonObject.objects(name: String): List<JsonObject> =
    arr(name)?.mapNotNull { it as? JsonObject }.orEmpty()

internal fun JsonArray.objects(): List<JsonObject> = mapNotNull { it as? JsonObject }

internal fun JsonObject.ints(name: String): List<Int> =
    arr(name)?.mapNotNull { (it as? JsonPrimitive)?.takeUnless { p -> p is JsonNull }?.intOrNull }.orEmpty()

internal fun JsonObject.strings(name: String): List<String> =
    arr(name)?.mapNotNull {
        (it as? JsonPrimitive)?.takeUnless { p -> p is JsonNull }?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
    }.orEmpty()

internal fun JsonObjectBuilder.putIfNotNull(key: String, value: String?) {
    if (!value.isNullOrBlank()) put(key, value)
}

internal fun JsonObjectBuilder.putStrings(key: String, values: List<String>) {
    if (values.isEmpty()) return
    putJsonArray(key) { values.forEach { add(it) } }
}

internal fun Double.oneDecimal(): String {
    val tenths = round(this * 10).toLong()
    val whole = tenths / 10
    val fraction = kotlin.math.abs(tenths % 10)
    return "$whole.$fraction"
}

internal fun String.stripHtml(): String =
    replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
        .trim()

/** "2008-01-20" → "2008-01-20T00:00:00.000Z"; a full timestamp is kept. */
internal fun String.toIsoDate(): String = if (length == 10) "${this}T00:00:00.000Z" else this

internal fun String.idNumber(prefix: String): Int =
    removePrefix(prefix).substringBefore(':').toIntOrNull() ?: error("Bad id $this")
