package com.nuvio.tv.core.xray

import com.nuvio.tv.LocaleCache
import java.util.Locale

/** The app's language in two letters. The server falls back to English. */
internal fun xrayLanguage(): String {
    val tag = LocaleCache.localeTag.takeIf { it != LocaleCache.UNSET && it.isNotBlank() }
    val locale = tag?.let(Locale::forLanguageTag) ?: Locale.getDefault()
    return locale.language.lowercase().ifBlank { "en" }
}
