package com.nuvio.shared.usenet

/**
 * Mutable copies for the settings screens (Swift binds to the vars, then saves): Kotlin data
 * classes' defaults and copy() don't reach Swift.
 */
class UsenetOptions internal constructor(s: UsenetSourceConfiguration, c: UsenetConfiguration) {
    // Built-in source (profile)
    var enabled = s.enabled
    var sort: String = s.sort.name
    var minResolution = s.minResolution
    var maxSizeGb = s.maxSizeGb
    var maxAgeDays = s.maxAgeDays
    var maxResults = s.maxResults
    var indexerResultsLimit = s.indexerResultsLimit
    var excludeLowQuality = s.excludeLowQuality
    var excludeFullDisc = s.excludeFullDisc
    var indexerFallback = s.indexerFallback
    var hideDuplicates = s.hideDuplicates
    var showReleaseNames = s.showReleaseNames
    var customFormat = s.customFormat
    var nameTemplate = s.nameTemplate
    var descriptionTemplate = s.descriptionTemplate
    var availableFirst = s.availableFirst
    var progressiveResults = s.progressiveResults
    var listFirst = s.listFirst

    // Engine (device)
    var profile = c.profile
    var readAhead = c.readAhead
    var maxConnections = c.maxConnections
    var prewarmOnLaunch = c.prewarmOnLaunch
    var fastMkvStartup = c.fastMkvStartup
    var fastNzbFetch = c.fastNzbFetch
    var prefetchResults = c.prefetchResults
    var cacheNzb = c.cacheNzb
    var allowPrivateNetwork = c.allowPrivateNetwork
    var holeFilling = c.holeFilling
    var maxMissingArticles = c.maxMissingArticles
    var maxConsecutiveMissing = c.maxConsecutiveMissing
    var fallbackEnabled = c.fallbackEnabled
    var fallbackMaxAttempts = c.fallbackMaxAttempts
    var searchUserAgent = c.searchUserAgent
    var downloadUserAgent = c.downloadUserAgent

    internal fun source(base: UsenetSourceConfiguration) = base.copy(enabled = enabled,
        sort = runCatching { UsenetSort.valueOf(sort) }.getOrDefault(UsenetSort.QUALITY), minResolution = minResolution,
        maxSizeGb = maxSizeGb, maxAgeDays = maxAgeDays, maxResults = maxResults, indexerResultsLimit = indexerResultsLimit,
        excludeLowQuality = excludeLowQuality, excludeFullDisc = excludeFullDisc, indexerFallback = indexerFallback,
        hideDuplicates = hideDuplicates, showReleaseNames = showReleaseNames, customFormat = customFormat,
        nameTemplate = nameTemplate.trim(), descriptionTemplate = descriptionTemplate.trim(), availableFirst = availableFirst,
        progressiveResults = progressiveResults, listFirst = listFirst)

    internal fun engine() = UsenetConfiguration(profile, readAhead, maxConnections, prewarmOnLaunch, fastMkvStartup,
        fastNzbFetch, prefetchResults, cacheNzb, allowPrivateNetwork, holeFilling, maxMissingArticles,
        maxConsecutiveMissing.coerceAtMost(maxMissingArticles), fallbackEnabled, fallbackMaxAttempts,
        searchUserAgent, downloadUserAgent)
}

class UsenetProviderDraft internal constructor(p: UsenetProvider, val isNew: Boolean) {
    val id = p.id
    var name = p.name
    var host = p.host
    var port = p.port
    var tls = p.tls
    var username = p.username
    var password = p.password
    var connections = p.connections
    var enabled = p.enabled
    var priority = p.priority

    fun build() = UsenetProvider(id, name.trim(), host.trim(), port, tls, username.trim(), password, connections, enabled, priority)
}

class UsenetIndexerDraft internal constructor(i: UsenetIndexer, val isNew: Boolean) {
    val id = i.id
    var name = i.name
    var apiUrl = i.apiUrl
    var apiKey = i.apiKey
    var enabled = i.enabled
    var priority = i.priority
    var apiPath = i.apiPath
    /** -1: the global default; 0: unlimited. */
    var fetchResultsLimit = i.fetchResultsLimit ?: -1

    fun build() = UsenetIndexer(id, name.trim(), apiUrl.trim(), apiKey.trim(), enabled, priority, apiPath.trim(),
        fetchResultsLimit.takeIf { it >= 0 })
}

fun UsenetManager.options(): UsenetOptions = UsenetOptions(sources, settings)

/** Saves both parts; throws [IllegalArgumentException] with a message for invalid values. */
@Throws(Exception::class)
fun UsenetManager.saveOptions(options: UsenetOptions) {
    // The proxy is edited on its own screen: other settings keep it.
    updateSettings(options.engine().copy(indexerProxy = settings.indexerProxy, proxyUnreadable = settings.proxyUnreadable))
    updateSources(options.source(sources))
}

fun UsenetManager.providerDraft(id: String?): UsenetProviderDraft =
    sources.providers.firstOrNull { it.id == id }?.let { UsenetProviderDraft(it, false) } ?: UsenetProviderDraft(newProvider(), true)

fun UsenetManager.indexerDraft(id: String?): UsenetIndexerDraft =
    sources.indexers.firstOrNull { it.id == id }?.let { UsenetIndexerDraft(it, false) } ?: UsenetIndexerDraft(newIndexer(), true)

/** Sets a provider's port, TLS and connection allowance (Tune connections › Apply). */
@Throws(Exception::class)
fun UsenetManager.applyTuning(providerId: String, port: Int, tls: Boolean, connections: Int) {
    val provider = sources.providers.firstOrNull { it.id == providerId } ?: return
    saveProvider(provider.copy(port = port, tls = tls, connections = connections))
}

/** Turns the built-in source on (after the first-use notice was accepted) or off. */
@Throws(Exception::class)
fun UsenetManager.setEnabled(enabled: Boolean) {
    updateSources(sources.copy(enabled = enabled, firstUseAccepted = sources.firstUseAccepted || enabled))
}

/** Enables or disables a provider or indexer. */
@Throws(Exception::class)
fun UsenetManager.setSourceEnabled(id: String, enabled: Boolean) {
    updateSources(sources.copy(
        providers = sources.providers.map { if (it.id == id) it.copy(enabled = enabled) else it },
        indexers = sources.indexers.map { if (it.id == id) it.copy(enabled = enabled) else it }))
}

/**
 * Turns the custom formatter on or off. The first switch-on starts from the example templates
 * rather than empty fields.
 */
@Throws(Exception::class)
fun UsenetManager.setCustomFormat(on: Boolean) {
    val current = sources
    updateSources(if (on && current.nameTemplate.isBlank() && current.descriptionTemplate.isBlank()) {
        current.copy(customFormat = true, nameTemplate = UsenetStreamFormat.NAME_TEMPLATE,
            descriptionTemplate = UsenetStreamFormat.DESCRIPTION_TEMPLATE)
    } else current.copy(customFormat = on))
}

/** Saves the name (or description) template; blank keeps the built-in text. */
@Throws(Exception::class)
fun UsenetManager.saveTemplate(name: Boolean, template: String) {
    val text = template.trim()
    updateSources(if (name) sources.copy(nameTemplate = text) else sources.copy(descriptionTemplate = text))
}
