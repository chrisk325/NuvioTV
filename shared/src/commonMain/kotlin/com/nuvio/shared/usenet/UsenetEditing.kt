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
    var smallestFirst = s.smallestFirst
    var oldestFirst = s.oldestFirst
    /** Blank: the default, "{indexer.name}". */
    var addonNameFormat = s.addonNameFormat
    /** Blank: results are grouped by their labels. */
    var customAddonName = s.customAddonName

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
    var par2Repair = c.par2Repair
    var remuxDb = c.remuxDb
    /** Blank: the public RemuxDB server. */
    var remuxDbUrl = c.remuxDbUrl

    internal fun source(base: UsenetSourceConfiguration) = base.copy(enabled = enabled,
        sort = runCatching { UsenetSort.valueOf(sort) }.getOrDefault(UsenetSort.QUALITY), minResolution = minResolution,
        maxSizeGb = maxSizeGb, maxAgeDays = maxAgeDays, maxResults = maxResults, indexerResultsLimit = indexerResultsLimit,
        excludeLowQuality = excludeLowQuality, excludeFullDisc = excludeFullDisc, indexerFallback = indexerFallback,
        hideDuplicates = hideDuplicates, showReleaseNames = showReleaseNames, customFormat = customFormat,
        nameTemplate = nameTemplate.trim(), descriptionTemplate = descriptionTemplate.trim(), availableFirst = availableFirst,
        progressiveResults = progressiveResults, listFirst = listFirst, smallestFirst = smallestFirst, oldestFirst = oldestFirst,
        addonNameFormat = normalizeUsenetAddonNameFormat(addonNameFormat), customAddonName = customAddonName.trim())

    internal fun engine() = UsenetConfiguration(profile, readAhead, maxConnections, prewarmOnLaunch, fastMkvStartup,
        fastNzbFetch, prefetchResults, cacheNzb, allowPrivateNetwork, holeFilling, maxMissingArticles,
        maxConsecutiveMissing.coerceAtMost(maxMissingArticles), fallbackEnabled, fallbackMaxAttempts,
        searchUserAgent, downloadUserAgent, par2Repair, remuxDb,
        remuxDbUrl.trim().trimEnd('/').let { if (it == REMUXDB_DEFAULT_URL) "" else it })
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
    /** AUTO, FORCED_QUERY or BOTH. */
    var searchMode: String = i.searchMode.name
    var strictTitleMatching = i.strictTitleMatching
    var rejectConflictingIds = i.rejectConflictingIds
    /** Blank: the global Search/API User-Agent. */
    var searchUserAgent = i.searchUserAgent
    /** Blank: the global NZB download User-Agent. */
    var downloadUserAgent = i.downloadUserAgent
    /** Comma-separated Newznab categories; blank searches the defaults (2000 for movies, 5000 for TV). */
    var movieCategories = i.movieCategories
    var tvCategories = i.tvCategories
    /** -1: the default timeout. */
    var timeoutSeconds = i.timeoutSeconds ?: -1
    private val protocol = i.protocol
    /** A Torznab (torrent) indexer rather than a Newznab one. */
    val isTorznab: Boolean get() = protocol == IndexerProtocol.TORZNAB

    fun build() = UsenetIndexer(id, name.trim(), apiUrl.trim(), apiKey.trim(), enabled, priority, apiPath.trim(),
        fetchResultsLimit.takeIf { it >= 0 },
        UsenetSearchMode.entries.firstOrNull { it.name == searchMode } ?: UsenetSearchMode.AUTO,
        strictTitleMatching, rejectConflictingIds, protocol, searchUserAgent.trim(), downloadUserAgent.trim(),
        UsenetIndexer.normalizedCategories(movieCategories), UsenetIndexer.normalizedCategories(tvCategories),
        timeoutSeconds.takeIf { it > 0 })

    companion object {
        const val defaultMovieCategories = UsenetIndexer.DEFAULT_MOVIE_CATEGORIES
        const val defaultTvCategories = UsenetIndexer.DEFAULT_TV_CATEGORIES
        const val defaultTimeoutSeconds = UsenetIndexer.DEFAULT_TIMEOUT_SECONDS
        /** The timeouts offered, in seconds; -1 first, for the default. */
        val timeoutChoices: List<Int> = listOf(-1) + UsenetIndexer.TIMEOUT_CHOICES

        fun isValidUserAgent(value: String): Boolean = com.nuvio.shared.usenet.isValidUserAgent(value.trim())
        fun isValidCategories(value: String): Boolean = UsenetIndexer.isValidCategories(value)
    }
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
    (sources.indexers + sources.torznab.indexers).firstOrNull { it.id == id }?.let { UsenetIndexerDraft(it, false) }
        ?: UsenetIndexerDraft(newIndexer(), true)

fun UsenetManager.torznabIndexerDraft(id: String?): UsenetIndexerDraft =
    sources.torznab.indexers.firstOrNull { it.id == id }?.let { UsenetIndexerDraft(it, false) }
        ?: UsenetIndexerDraft(newTorznabIndexer(), true)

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


// --- Filters and sort priority (Settings › Usenet › Search results) -----------------------------

fun UsenetManager.filterRules(criterion: UsenetCriterion): UsenetFilterRules = sources.rules(criterion)

fun UsenetManager.filterOptions(criterion: UsenetCriterion): List<UsenetFilterOption> = criterion.options(sources)

/** The values of one of [criterion]'s lists. */
fun UsenetFilterRules.values(list: UsenetFilterList): List<String> = when (list) {
    UsenetFilterList.REQUIRED -> required
    UsenetFilterList.EXCLUDED -> excluded
    UsenetFilterList.INCLUDED -> included
    UsenetFilterList.PREFERRED -> preferred
}

/** Adds [value] to, or removes it from, one of [criterion]'s lists (a preferred value joins the end). */
@Throws(Exception::class)
fun UsenetManager.toggleFilterValue(criterion: UsenetCriterion, list: UsenetFilterList, value: String) {
    val rules = sources.rules(criterion)
    val current = rules.values(list)
    val values = if (value in current) current - value else current + value
    val updated = when (list) {
        UsenetFilterList.REQUIRED -> rules.copy(required = values)
        UsenetFilterList.EXCLUDED -> rules.copy(excluded = values)
        UsenetFilterList.INCLUDED -> rules.copy(included = values)
        UsenetFilterList.PREFERRED -> rules.copy(preferred = values)
    }
    updateSources(sources.withRules(criterion, updated))
}

/** Moves a preferred value up (-1) or down (+1). */
@Throws(Exception::class)
fun UsenetManager.movePreferred(criterion: UsenetCriterion, value: String, offset: Int) {
    val rules = sources.rules(criterion)
    updateSources(sources.withRules(criterion, rules.copy(preferred = moved(rules.preferred, value, offset))))
}

/** Clears every list of [criterion]. */
@Throws(Exception::class)
fun UsenetManager.clearFilters(criterion: UsenetCriterion) = updateSources(sources.withRules(criterion, UsenetFilterRules()))

/** The categories deciding the order, first to last. */
fun UsenetManager.sortPriority(): List<UsenetCriterion> = sources.effectivePriority

/** Categories that can join the sort priority: size, age, indexer priority and those with preferred values. */
fun UsenetManager.sortCandidates(): List<UsenetCriterion> {
    val order = sources.effectivePriority
    return UsenetCriterion.entries.filter { (!it.categorical || sources.rules(it).preferred.isNotEmpty()) && it !in order }
}

@Throws(Exception::class)
fun UsenetManager.addToSortPriority(criterion: UsenetCriterion) =
    updateSources(sources.copy(sortPriority = sources.effectivePriority + criterion))

@Throws(Exception::class)
fun UsenetManager.removeFromSortPriority(criterion: UsenetCriterion) =
    updateSources(sources.copy(sortPriority = sources.effectivePriority - criterion))

@Throws(Exception::class)
fun UsenetManager.moveSortPriority(criterion: UsenetCriterion, offset: Int) =
    updateSources(sources.copy(sortPriority = moved(sources.effectivePriority, criterion, offset)))

private fun <T> moved(values: List<T>, item: T, offset: Int): List<T> {
    val index = values.indexOf(item)
    val target = index + offset
    if (index < 0 || target !in values.indices) return values
    return values.toMutableList().apply { removeAt(index); add(target, item) }
}
