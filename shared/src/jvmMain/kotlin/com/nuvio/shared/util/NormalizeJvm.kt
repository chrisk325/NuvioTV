package com.nuvio.shared.util

internal actual fun decomposed(value: String): String =
    java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD)
