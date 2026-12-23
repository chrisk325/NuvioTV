package com.nuvio.shared.util

import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCanonicalMapping

@Suppress("CAST_NEVER_SUCCEEDS")
internal actual fun decomposed(value: String): String =
    (value as NSString).decomposedStringWithCanonicalMapping
