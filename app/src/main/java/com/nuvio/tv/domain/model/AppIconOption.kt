package com.nuvio.tv.domain.model

enum class AppIconOption(val key: String) {
    GRAPHITE("graphite"),
    ORIGINAL("original"),
    ARCTIC_BLUE("arctic_blue"),
    EMERALD("emerald"),
    ROSE_GOLD("rose_gold"),
    COPPER("copper");

    companion object {
        /** The icon whose launcher activity is enabled in AndroidManifest.xml. */
        val DEFAULT = GRAPHITE
    }
}
