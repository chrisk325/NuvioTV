package com.nuvio.shared.util

/** Canonical decomposition (NFD): "é" becomes "e" followed by its accent. */
internal expect fun decomposed(value: String): String
