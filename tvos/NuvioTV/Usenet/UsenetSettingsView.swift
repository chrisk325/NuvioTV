import SwiftUI
import NuvioShared

/// Settings › Usenet: the built-in source (providers and indexers), its results, the engine's
/// playback and performance settings, User-Agents and diagnostics (Android's Usenet streaming settings).
struct UsenetSettingsView: View {
    @EnvironmentObject private var app: AppModel
    @State private var revision = 0
    @State private var error: String?
    @State private var showNotice = false
    @State private var showPhone = false
    @State private var editingProvider: EditTarget?
    @State private var editingIndexer: EditTarget?

    private var usenet: UsenetManager { app.core.usenet }

    struct EditTarget: Identifiable {
        let id: String
        let existing: String?
        var torznab = false
    }

    var body: some View {
        let options = usenet.options()
        let sources = usenet.sources
        GlassList {
            Section {
                Toggle("Search built-in indexers", isOn: Binding(
                    get: { sources.enabled },
                    set: { on in
                        if on && !sources.firstUseAccepted { showNotice = true } else { save { try usenet.setEnabled(enabled: on) } }
                    }
                ))
                Text(statusLine(sources))
                    .font(.caption).foregroundStyle(.secondary)
                    .glassRow()
                if !usenet.engine.isAvailable {
                    Label("This build doesn't include the Usenet engine, so Usenet streams can't play.", systemImage: "exclamationmark.triangle")
                        .font(.caption).foregroundStyle(.orange)
                    .glassRow()
                }
                Button {
                    showPhone = true
                } label: {
                    Label("Set up from phone", systemImage: "qrcode")
                }
            } header: {
                Text("Built-in Usenet")
            } footer: {
                Text("Searches your Newznab indexers and streams releases from your Usenet providers, without an add-on. Streams that add-ons give with an NZB play through the same engine.")
            }

            Section("Providers") {
                ForEach(sources.providers, id: \.id) { provider in
                    Button {
                        editingProvider = EditTarget(id: provider.id, existing: provider.id)
                    } label: {
                        SourceRow(
                            title: provider.name,
                            detail: "\(provider.host):\(provider.port)\(provider.tls ? " · TLS" : "") · \(provider.connections) connections · priority \(provider.priority)",
                            status: providerStats(provider.id),
                            enabled: provider.enabled
                        )
                    }
                }
                Button {
                    editingProvider = EditTarget(id: UUID().uuidString, existing: nil)
                } label: {
                    Label("Add provider", systemImage: "plus")
                }
            }

            Section {
                ForEach(sources.indexers, id: \.id) { indexer in
                    Button {
                        editingIndexer = EditTarget(id: indexer.id, existing: indexer.id)
                    } label: {
                        SourceRow(
                            title: indexer.name,
                            detail: "\(indexer.endpoint.components(separatedBy: "?").first ?? "") · priority \(indexer.priority)",
                            status: indexerStatus(indexer),
                            enabled: indexer.enabled
                        )
                    }
                }
                Button {
                    editingIndexer = EditTarget(id: UUID().uuidString, existing: nil)
                } label: {
                    Label("Add indexer", systemImage: "plus")
                }
            } header: {
                Text("Indexers")
            } footer: {
                Text("Every enabled indexer is searched and the results merged. Equal priorities share the work; with fallback search, lower priorities are only searched when higher ones find nothing.")
            }

            torznabSection

            Section("Search results") {
                NavigationLink {
                    UsenetFiltersView { revision += 1 }
                } label: {
                    LabeledContent("Filters", value: filtersSummary)
                }
                NavigationLink {
                    UsenetSortPriorityView { revision += 1 }
                } label: {
                    LabeledContent("Sort priority", value: usenet.sortPriority().map(\.title).joined(separator: ", ").ifEmpty("Default"))
                }
                NavigationLink {
                    UsenetNameFormatView(isGroupName: true) { revision += 1 }
                } label: {
                    LabeledContent("Usenet addon name", value: sources.customAddonName.isEmpty ? "By result label" : sources.customAddonName)
                }
                NavigationLink {
                    UsenetNameFormatView(isGroupName: false) { revision += 1 }
                } label: {
                    LabeledContent("Result label format", value: sources.addonNameFormat)
                }
                ChoiceRow(title: "Sort", options: [("QUALITY", "Best quality"), ("LARGEST", "Largest first"), ("SMALLEST", "Smallest first"),
                                                   ("NEWEST", "Newest first"), ("INDEXER", "Indexer priority")],
                          selection: string(options, \.sort) { $0.sort = $1 })
                ChoiceRow(title: "Minimum resolution", options: [("0", "Any"), ("480", "480p"), ("720", "720p"), ("1080", "1080p"), ("2160", "4K")],
                          selection: intChoice(options, \.minResolution) { $0.minResolution = $1 })
                ChoiceRow(title: "Maximum size", options: [("0", "No limit")] + [2, 5, 10, 15, 20, 30, 40, 60, 80, 100].map { ("\($0)", "\($0) GB") },
                          selection: intChoice(options, \.maxSizeGb) { $0.maxSizeGb = $1 })
                ChoiceRow(title: "Maximum age", options: [("0", "No limit"), ("7", "1 week"), ("30", "1 month"), ("90", "3 months"),
                                                          ("365", "1 year"), ("1095", "3 years"), ("3650", "10 years")],
                          selection: intChoice(options, \.maxAgeDays) { $0.maxAgeDays = $1 })
                ChoiceRow(title: "Maximum results", options: [("10", "10"), ("25", "25"), ("50", "50"), ("100", "100"), ("200", "200"),
                                                              ("500", "500"), ("0", "No limit")],
                          selection: intChoice(options, \.maxResults) { $0.maxResults = $1 })
                ChoiceRow(title: "Default fetch limit", options: [("0", "Auto"), ("100", "100"), ("200", "200"), ("500", "500"), ("1000", "1000")],
                          selection: intChoice(options, \.indexerResultsLimit) { $0.indexerResultsLimit = $1 })
                toggle("Hide CAM and screener releases", options, \.excludeLowQuality) { $0.excludeLowQuality = $1 }
                toggle("Hide full Blu-ray and DVD discs", options, \.excludeFullDisc) { $0.excludeFullDisc = $1 }
                toggle("Hide repeated releases", options, \.hideDuplicates) { $0.hideDuplicates = $1 }
                toggle("Search lower priorities only as fallback", options, \.indexerFallback) { $0.indexerFallback = $1 }
                toggle("Show release names", options, \.showReleaseNames) { $0.showReleaseNames = $1 }
                Toggle("Custom formatter", isOn: Binding(
                    get: { sources.customFormat },
                    set: { on in save { try usenet.setCustomFormat(on: on) } }
                ))
                if sources.customFormat {
                    NavigationLink {
                        UsenetTemplateEditor(isName: true, initial: sources.nameTemplate) { revision += 1 }
                    } label: {
                        LabeledContent("Name template", value: UsenetStreamFormat.shared.label(template: sources.nameTemplate))
                    }
                    NavigationLink {
                        UsenetTemplateEditor(isName: false, initial: sources.descriptionTemplate) { revision += 1 }
                    } label: {
                        LabeledContent("Description template", value: UsenetStreamFormat.shared.label(template: sources.descriptionTemplate))
                    }
                }
                toggle("Show available releases first", options, \.availableFirst) { $0.availableFirst = $1 }
                toggle("Show results as each indexer answers", options, \.progressiveResults) { $0.progressiveResults = $1 }
                toggle("List before add-on streams", options, \.listFirst) { $0.listFirst = $1 }
                toggle("RemuxDB media info", options, \.remuxDb) { $0.remuxDb = $1 }
                if options.remuxDb {
                    NavigationLink {
                        UsenetRemuxDbUrlView { revision += 1 }
                    } label: {
                        LabeledContent("RemuxDB URL", value: options.remuxDbUrl.isEmpty ? RemuxDbKt.REMUXDB_DEFAULT_URL : options.remuxDbUrl)
                    }
                }
            }

            Section {
                toggle("Automatic fallback", options, \.fallbackEnabled) { $0.fallbackEnabled = $1 }
                if options.fallbackEnabled {
                    NumberRow(title: "Fallback attempts", unit: "", step: 1, range: 1...50,
                              value: int(options, \.fallbackMaxAttempts) { $0.fallbackMaxAttempts = $1 })
                }
                toggle("Prepare first result", options, \.prefetchResults) { $0.prefetchResults = $1 }
                toggle("Start engine at launch", options, \.prewarmOnLaunch) { $0.prewarmOnLaunch = $1 }
                toggle("Fill missing articles", options, \.holeFilling) { $0.holeFilling = $1 }
                if options.holeFilling {
                    NumberRow(title: "Missing articles allowed", unit: "", step: 1, range: 1...50,
                              value: int(options, \.maxMissingArticles) { $0.maxMissingArticles = $1 })
                    NumberRow(title: "In a row", unit: "", step: 1, range: 1...10,
                              value: int(options, \.maxConsecutiveMissing) { $0.maxConsecutiveMissing = $1 })
                }
                toggle("Rebuild from PAR2", options, \.par2Repair) { $0.par2Repair = $1 }
                toggle("Cache NZBs (14 days)", options, \.cacheNzb) { $0.cacheNzb = $1 }
                Button("Clear NZB cache (\(ByteCountFormatter.string(fromByteCount: UsenetEngineBridge.nzbCacheSize(), countStyle: .file)))") {
                    UsenetEngineBridge.clearNzbCache()
                    revision += 1
                }
                toggle("Allow self-hosted servers", options, \.allowPrivateNetwork) { $0.allowPrivateNetwork = $1 }
            } header: {
                Text("Playback")
            } footer: {
                Text("Automatic fallback tries the next Usenet release in the list when one fails to open or play. Fill missing articles plays a release with a few missing articles as a short glitch instead of failing. Rebuild from PAR2 rebuilds missing articles in the background from the release's PAR2 recovery files and keeps them, so it plays whole next time; playback waits for the repair. It uses download bandwidth and disk space while it runs.")
            }

            Section {
                ChoiceRow(title: "Performance profile", options: [("low-memory", "Low memory"), ("balanced", "Balanced"), ("throughput", "Throughput")],
                          selection: string(options, \.profile) { $0.profile = $1 })
                NumberRow(title: "Read-ahead segments (0 = auto)", unit: "", step: 4, range: 0...512,
                          value: int(options, \.readAhead) { $0.readAhead = $1 })
                NumberRow(title: "Maximum connections (0 = auto)", unit: "", step: 4, range: 0...4096,
                          value: int(options, \.maxConnections) { $0.maxConnections = $1 })
                toggle("Fast MKV startup", options, \.fastMkvStartup) { $0.fastMkvStartup = $1 }
                toggle("Fast NZB fetch", options, \.fastNzbFetch) { $0.fastNzbFetch = $1 }
            } header: {
                Text("Performance")
            } footer: {
                Text(startupLine)
            }

            Section {
                NavigationLink {
                    UsenetIndexerProxyView { revision += 1 }
                } label: {
                    LabeledContent("Indexer proxy", value: usenet.indexerProxyUnreadable
                                   ? "Couldn't be read: set it again"
                                   : (usenet.indexerProxyDisplay ?? "Off"))
                }
            } header: {
                Text("Privacy")
            } footer: {
                Text("Indexer searches and NZB downloads go through this proxy, so indexers always see its address, as with a hosted add-on. Usenet providers are still reached directly. If the proxy can't be reached, indexer requests fail rather than going direct.")
            }

            Section {
                NavigationLink {
                    UsenetUserAgentView(kind: .search) { revision += 1 }
                } label: {
                    LabeledContent("Search/API User-Agent", value: usenet.settings.searchAgent)
                }
                NavigationLink {
                    UsenetUserAgentView(kind: .download) { revision += 1 }
                } label: {
                    LabeledContent("NZB download User-Agent", value: usenet.settings.downloadAgent)
                }
            } header: {
                Text("User-Agent")
            } footer: {
                Text("Both follow the app-wide User-Agent unless you set one here, for an indexer that asks for one.")
            }

            Section("Statistics") {
                ChoiceRow(title: "Period", options: [("LAST_7_DAYS", "Last 7 days"), ("LAST_30_DAYS", "Last 30 days"), ("ALL_TIME", "All time")],
                          selection: Binding(get: { usenet.stats.periodKey }, set: { value in
                              usenet.stats.periodKey = value
                              revision += 1
                          }))
                ForEach(sources.indexers, id: \.id) { indexer in
                    let counts = usenet.stats.indexerCounts(id: indexer.id)
                    LabeledContent(indexer.name, value: "\(counts.searches) searches · \(counts.requests) requests · \(counts.grabs) NZBs · \(counts.played) played · \(counts.unavailable) unavailable" +
                                   (counts.answered > 0 ? " · \(counts.averageResponseMs) ms" : "")).glassRow()
                }
                ForEach(sources.providers, id: \.id) { provider in
                    let counts = usenet.stats.providerCounts(id: provider.id)
                    LabeledContent(provider.name, value: providerSummary(counts)).glassRow()
                }
                Button("Reset statistics", role: .destructive) {
                    usenet.stats.reset()
                    revision += 1
                }
                Button("Forget unplayable and available releases", role: .destructive) {
                    usenet.unplayable.clear()
                    revision += 1
                }
            }

            if let error {
                Section { Text(error).foregroundStyle(.red).glassRow() }
            }
        }
        .id(revision)
        .alert("Built-in Usenet", isPresented: $showNotice) {
            Button("Turn on") { save { try usenet.setEnabled(enabled: true) } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Searches and downloads go directly from this Apple TV with your own accounts: your indexers and providers see its IP address. Keys and logins stay on this device, in this profile. Every search uses API hits on each enabled indexer.")
        }
        .sheet(isPresented: $showPhone) {
            UsenetPhoneSetupSheet(usenet: usenet, profileIndex: app.core.profileIndex,
                                  currentProfile: { app.core.profileIndex }) { revision += 1 }
        }
        .sheet(item: $editingProvider) { target in
            UsenetProviderEditor(draft: usenet.providerDraft(id: target.existing)) {
                editingProvider = nil
                revision += 1
            }
        }
        .sheet(item: $editingIndexer) { target in
            UsenetIndexerEditor(draft: target.torznab ? usenet.torznabIndexerDraft(id: target.existing)
                                                      : usenet.indexerDraft(id: target.existing)) {
                editingIndexer = nil
                revision += 1
            }
        }
    }

    // MARK: Torznab

    /// Torrent indexers (Jackett, Prowlarr), a source of their own: their torrents play through the
    /// debrid service, so nothing here depends on Usenet providers.
    @ViewBuilder private var torznabSection: some View {
        let torznab = usenet.torznabSettings
        Section {
            Toggle("Torznab sources", isOn: Binding(get: { torznab.enabled },
                                                    set: { on in save { try usenet.setTorznabEnabled(enabled: on) } }))
            if !app.core.debrid.hasAnyProvider {
                Label("Connect TorBox, Premiumize or Real-Debrid in Settings ▸ Debrid to play torrents. Torznab isn't searched until then.",
                      systemImage: "exclamationmark.triangle")
                    .font(.caption).foregroundStyle(.orange)
                    .glassRow()
            } else if torznab.enabled && !torznab.ready {
                Label("Add and switch on a Torznab indexer.", systemImage: "exclamationmark.triangle")
                    .font(.caption).foregroundStyle(.orange)
                    .glassRow()
            }
            ForEach(torznab.indexers, id: \.id) { indexer in
                Button {
                    editingIndexer = EditTarget(id: indexer.id, existing: indexer.id, torznab: true)
                } label: {
                    SourceRow(
                        title: indexer.name,
                        detail: "\(indexer.endpoint.components(separatedBy: "?").first ?? "") · priority \(indexer.priority)",
                        status: indexerStatus(indexer),
                        enabled: indexer.enabled
                    )
                }
            }
            Button {
                editingIndexer = EditTarget(id: UUID().uuidString, existing: nil, torznab: true)
            } label: {
                Label("Add Torznab indexer", systemImage: "plus")
            }
            Toggle("Only cached torrents", isOn: Binding(get: { torznab.onlyCached },
                                                         set: { on in save { try usenet.setTorznabOnlyCached(onlyCached: on) } }))
            ChoiceRow(title: "Result limit",
                      options: [("10", "10"), ("25", "25"), ("50", "50"), ("100", "100"), ("200", "200"), ("0", "No limit")],
                      selection: Binding(get: { String(torznab.maxResults) },
                                         set: { value in save { try usenet.setTorznabMaxResults(maxResults: Int32(value) ?? 50) } }))
        } header: {
            Text("Torznab (torrents)")
        } footer: {
            Text("Searches torrent indexers such as Jackett or Prowlarr, using the same filters and sorting as Usenet results. Torrents play through your debrid service. Only cached torrents hides those your debrid service hasn't cached, since they can't play right away.")
        }
    }

    // MARK: Bindings over UsenetOptions (saved at once)

    private func apply(_ options: UsenetOptions, _ change: (UsenetOptions) -> Void) {
        change(options)
        save { try usenet.saveOptions(options: options) }
    }

    private func save(_ action: () throws -> Void) {
        do {
            try action()
            error = nil
        } catch {
            self.error = (error as NSError).localizedDescription
        }
        revision += 1
    }

    private func toggle(_ title: String, _ options: UsenetOptions, _ key: KeyPath<UsenetOptions, Bool>,
                        _ set: @escaping (UsenetOptions, Bool) -> Void) -> some View {
        Toggle(title, isOn: Binding(get: { options[keyPath: key] }, set: { value in apply(options) { set($0, value) } }))
    }

    private func int(_ options: UsenetOptions, _ key: KeyPath<UsenetOptions, Int32>,
                     _ set: @escaping (UsenetOptions, Int32) -> Void) -> Binding<Int> {
        Binding(get: { Int(options[keyPath: key]) }, set: { value in apply(options) { set($0, Int32(value)) } })
    }

    private func intChoice(_ options: UsenetOptions, _ key: KeyPath<UsenetOptions, Int32>,
                           _ set: @escaping (UsenetOptions, Int32) -> Void) -> Binding<String> {
        Binding(get: { String(options[keyPath: key]) }, set: { value in apply(options) { set($0, Int32(value) ?? 0) } })
    }

    private func string(_ options: UsenetOptions, _ key: KeyPath<UsenetOptions, String>,
                        _ set: @escaping (UsenetOptions, String) -> Void) -> Binding<String> {
        Binding(get: { options[keyPath: key] }, set: { value in apply(options) { set($0, value) } })
    }

    // MARK: Text

    private var filtersSummary: String {
        let count = UsenetCriterion.companion.filterable.filter { !usenet.filterRules(criterion: $0).isEmpty }.count
        return count == 0 ? "None" : "\(count) categories"
    }

    private func statusLine(_ sources: UsenetSourceConfiguration) -> String {
        if sources.providers.isEmpty || sources.indexers.isEmpty {
            return "Add a provider and an indexer to search for releases."
        }
        if !sources.enabled { return "Off." }
        if !sources.ready { return "Enable at least one provider and one indexer." }
        return "On: \(sources.providers.filter(\.enabled).count) providers, \(sources.indexers.filter(\.enabled).count) indexers."
    }

    private var startupLine: String {
        guard let report = usenet.engine.lastStartup else {
            return "The latest startup timings show here after a Usenet release plays."
        }
        let first = report.firstFrameMs.map { String(format: "%.1f s", Double(truncating: $0) / 1000) } ?? "–"
        let cache = report.nzbCache.map { " · NZB cache: \($0)" } ?? ""
        return "Last start: first frame after \(first)\(cache) · Fast MKV startup \(report.fastMkvStartup ? "on" : "off")"
    }

    private func indexerStatus(_ indexer: UsenetIndexer) -> String? {
        let status = usenet.indexerStatus(indexer: indexer)
        if status.pausedUntil > 0 {
            let date = Date(timeIntervalSince1970: Double(status.pausedUntil) / 1000)
            return "Paused until \(date.formatted(date: .omitted, time: .shortened))"
        }
        if let problem = status.problem {
            if problem == IndexerProblem.auth { return "API key rejected" }
            if problem == IndexerProblem.unreachable { return "Could not reach the indexer" }
            if problem == IndexerProblem.proxy { return "Could not reach the indexer through the proxy" }
            return "Unexpected response"
        }
        var parts: [String] = []
        if let hits = status.apiHitsLeft { parts.append("\(hits) API hits left") }
        if let grabs = status.grabsLeft { parts.append("\(grabs) grabs left") }
        guard !parts.isEmpty else { return nil }
        let at = Date(timeIntervalSince1970: Double(status.leftAt) / 1000).formatted(date: .omitted, time: .shortened)
        return parts.joined(separator: ", ") + " (as of \(at))"
    }

    private func providerStats(_ id: String) -> String? {
        let counts = usenet.stats.providerCounts(id: id)
        return counts.sessions > 0 ? providerSummary(counts) : nil
    }

    private func providerSummary(_ counts: ProviderCounts) -> String {
        var parts = ["\(counts.sessions) sessions", "\(counts.articles) articles",
                     ByteCountFormatter.string(fromByteCount: counts.bytes, countStyle: .file)]
        if let completion = counts.completion { parts.append(String(format: "%.1f%% complete", completion.doubleValue)) }
        if counts.missing > 0 { parts.append("\(counts.missing) missing") }
        if counts.failedOpens > 0 { parts.append("\(counts.failedOpens) failed opens") }
        return parts.joined(separator: " · ")
    }
}

private struct SourceRow: View {
    let title: String
    let detail: String
    let status: String?
    let enabled: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(title).font(.headline)
                if !enabled { Text("Off").font(.caption).glassBadge() }
            }
            Text(detail).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            if let status { Text(status).font(.caption2).foregroundStyle(.secondary) }
        }
        .opacity(enabled ? 1 : 0.6)
    }
}

/// Add or edit an NNTP provider; test it, tune its connections, reorder or delete it.
struct UsenetProviderEditor: View {
    @EnvironmentObject private var app: AppModel
    let draft: UsenetProviderDraft
    let onDone: () -> Void
    @State private var revision = 0
    @State private var message: String?
    @State private var failed = false
    @State private var testing = false
    @State private var tuning = false

    private var usenet: UsenetManager { app.core.usenet }

    var body: some View {
        NavigationStack {
            GlassList {
                Section(draft.isNew ? "New provider" : draft.name) {
                    TextField("Name", text: text(\.name) { $0.name = $1 })
                    TextField("Server host (news.example.com)", text: text(\.host) { $0.host = $1 })
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    NumberRow(title: "Port", unit: "", step: 1, range: 1...65535, value: number(\.port) { $0.port = $1 })
                    Toggle("Use TLS (SSL)", isOn: Binding(get: { draft.tls }, set: {
                        draft.tls = $0
                        if $0 && draft.port == 119 { draft.port = 563 }
                        if !$0 && draft.port == 563 { draft.port = 119 }
                        revision += 1
                    }))
                    TextField("Username", text: text(\.username) { $0.username = $1 })
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    SecureField("Password", text: text(\.password) { $0.password = $1 })
                    NumberRow(title: "Connections", unit: "", step: 1, range: 1...200, value: number(\.connections) { $0.connections = $1 })
                    NumberRow(title: "Priority (1 = highest)", unit: "", step: 1, range: 1...5, value: number(\.priority) { $0.priority = $1 })
                    Toggle("Enabled", isOn: Binding(get: { draft.enabled }, set: { draft.enabled = $0; revision += 1 }))
                }
                Section {
                    Button("Save") { save() }
                    Button(testing ? "Testing…" : "Test provider") { test() }.disabled(testing)
                    if !draft.isNew {
                        Button("Tune connections") { tuning = true }
                        Button("Move up") { move(-1) }
                        Button("Move down") { move(1) }
                        Button("Delete", role: .destructive) {
                            try? usenet.removeProvider(id: draft.id)
                            onDone()
                        }
                    }
                    Button("Cancel", role: .cancel) { onDone() }
                } footer: {
                    Text("Providers with the same priority share the traffic; lower priorities only fill in articles the higher ones are missing.")
                }
                if let message {
                    Section { Text(message).foregroundStyle(failed ? .red : .green).glassRow() }
                }
            }
            .id(revision)
            .frame(maxWidth: 1300)
            .sheet(isPresented: $tuning) {
                UsenetTuneView(provider: draft.build(), allowPrivate: usenet.settings.allowPrivateNetwork,
                               pipeline: usenet.settings.profile == "low-memory" ? 2 : 4) { result in
                    if let result {
                        do {
                            try usenet.applyTuning(providerId: draft.id, port: Int32(result.port), tls: result.tls, connections: Int32(result.connections))
                            draft.port = Int32(result.port)
                            draft.tls = result.tls
                            draft.connections = Int32(result.connections)
                        } catch {
                            message = (error as NSError).localizedDescription
                            failed = true
                        }
                    }
                    tuning = false
                    revision += 1
                }
            }
        }
    }

    private func text(_ key: KeyPath<UsenetProviderDraft, String>, _ set: @escaping (UsenetProviderDraft, String) -> Void) -> Binding<String> {
        Binding(get: { draft[keyPath: key] }, set: { set(draft, $0) })
    }

    private func number(_ key: KeyPath<UsenetProviderDraft, Int32>, _ set: @escaping (UsenetProviderDraft, Int32) -> Void) -> Binding<Int> {
        Binding(get: { Int(draft[keyPath: key]) }, set: { set(draft, Int32($0)); revision += 1 })
    }

    private func save() {
        do {
            try usenet.saveProvider(provider: draft.build())
            onDone()
        } catch {
            message = (error as NSError).localizedDescription
            failed = true
        }
    }

    private func test() {
        testing = true
        message = nil
        let provider = draft.build()
        let allowPrivate = usenet.settings.allowPrivateNetwork
        Task { @MainActor in
            let result = await NntpProviderTester.test(provider, allowPrivate: allowPrivate)
            testing = false
            failed = result != nil
            message = result ?? "Signed in to \(provider.host)."
        }
    }

    private func move(_ offset: Int32) {
        try? usenet.moveProvider(id: draft.id, offset: offset)
        onDone()
    }
}

/// Add or edit a Newznab indexer; test it, reorder or delete it.
struct UsenetIndexerEditor: View {
    @EnvironmentObject private var app: AppModel
    let draft: UsenetIndexerDraft
    let onDone: () -> Void
    @State private var revision = 0
    @State private var message: String?
    @State private var failed = false
    @State private var testing = false

    private var usenet: UsenetManager { app.core.usenet }

    var body: some View {
        NavigationStack {
            GlassList {
                Section {
                    TextField("Name", text: text(\.name) { $0.name = $1 })
                    TextField(draft.isTorznab ? "Torznab feed URL" : "URL (https://api.nzbgeek.info/)", text: text(\.apiUrl) { $0.apiUrl = $1 })
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    TextField("API path (/api)", text: text(\.apiPath) { $0.apiPath = $1 })
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    SecureField("API key", text: text(\.apiKey) { $0.apiKey = $1 })
                    NumberRow(title: "Priority (1 = highest)", unit: "", step: 1, range: 1...5,
                              value: Binding(get: { Int(draft.priority) }, set: { draft.priority = Int32($0); revision += 1 }))
                    ChoiceRow(title: "Fetch limit", options: [("-1", "Default"), ("100", "100"), ("200", "200"), ("500", "500"),
                                                              ("1000", "1000"), ("0", "Unlimited")],
                              selection: Binding(get: { String(draft.fetchResultsLimit) },
                                                 set: { draft.fetchResultsLimit = Int32($0) ?? -1; revision += 1 }))
                    Toggle("Enabled", isOn: Binding(get: { draft.enabled }, set: { draft.enabled = $0; revision += 1 }))
                    ChoiceRow(title: "Search mode", options: [("AUTO", "Automatic"), ("FORCED_QUERY", "Forced query"), ("BOTH", "Both")],
                              selection: Binding(get: { draft.searchMode }, set: { draft.searchMode = $0; revision += 1 }))
                } header: {
                    Text(draft.isNew ? (draft.isTorznab ? "New Torznab indexer" : "New indexer") : draft.name)
                } footer: {
                    Text(draft.isTorznab
                         ? "The Torznab feed URL from Jackett or Prowlarr, such as http://192.168.1.10:9117/api/v2.0/indexers/all/results/torznab, and its API key. The API path is appended to the URL; leave it empty when the URL already is the complete endpoint."
                         : "The API path is appended to the URL. Leave it empty when the URL already is the complete Newznab endpoint (e.g. Prowlarr's /1/api).")
                }
                Section {
                    Toggle("Reject conflicting IDs", isOn: Binding(get: { draft.rejectConflictingIds },
                                                                   set: { draft.rejectConflictingIds = $0; revision += 1 }))
                    Toggle("Hide ambiguous title matches", isOn: Binding(get: { draft.strictTitleMatching },
                                                                         set: { draft.strictTitleMatching = $0; revision += 1 }))
                } header: {
                    Text("Advanced")
                } footer: {
                    Text("Search mode: Automatic searches by ID and tries the title when the ID finds nothing; Forced query always searches by title; Both adds the title matches to the ID matches. Reject conflicting IDs drops a title-search release whose IMDb, TMDB or TVDB ID disagrees with the title's. Hide ambiguous title matches drops releases whose name adds words to the title (House → Full House) unless an ID confirms them; indexers sometimes leave IDs out, so this can hide valid releases.")
                }
                Section {
                    TextField("Movie categories (\(UsenetIndexerDraft.companion.defaultMovieCategories))",
                              text: text(\.movieCategories) { $0.movieCategories = $1 })
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    TextField("TV categories (\(UsenetIndexerDraft.companion.defaultTvCategories))",
                              text: text(\.tvCategories) { $0.tvCategories = $1 })
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    ChoiceRow(title: "Request timeout", options: timeoutOptions,
                              selection: Binding(get: { String(draft.timeoutSeconds) },
                                                 set: { draft.timeoutSeconds = Int32($0) ?? -1; revision += 1 }))
                    TextField("Search/API User-Agent (global: \(usenet.settings.searchAgent))",
                              text: text(\.searchUserAgent) { $0.searchUserAgent = $1 })
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                    // Torznab results play through debrid: no NZB is downloaded from the indexer.
                    if !draft.isTorznab {
                        TextField("NZB download User-Agent (global: \(usenet.settings.downloadAgent))",
                                  text: text(\.downloadUserAgent) { $0.downloadUserAgent = $1 })
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                    }
                } header: {
                    Text("Categories, timeout and User-Agents")
                } footer: {
                    Text("Categories are Newznab category numbers separated by commas. Leave them blank to search \(UsenetIndexerDraft.companion.defaultMovieCategories) for movies and \(UsenetIndexerDraft.companion.defaultTvCategories) for TV; add an indexer's own categories when it files some releases outside them. The timeout is how long each request to this indexer may take before it counts as failed. Leave a User-Agent blank to use the global setting; set one only if this indexer asks for a different one.\(draft.isTorznab ? "" : " The NZB download User-Agent is sent when the engine downloads this indexer's NZBs.")")
                }
                Section {
                    Button("Save") { save() }
                    Button(testing ? "Testing…" : "Test indexer") { test() }.disabled(testing)
                    if !draft.isNew {
                        Button("Move up") { move(-1) }
                        Button("Move down") { move(1) }
                        Button("Delete", role: .destructive) {
                            try? usenet.removeIndexer(id: draft.id)
                            onDone()
                        }
                    }
                    Button("Cancel", role: .cancel) { onDone() }
                } footer: {
                    Text("Test checks the capabilities and the API key with a one-result search (one API hit).")
                }
                if let message {
                    Section { Text(message).foregroundStyle(failed ? .red : .green).glassRow() }
                }
            }
            .id(revision)
            .frame(maxWidth: 1300)
        }
    }

    private func text(_ key: KeyPath<UsenetIndexerDraft, String>, _ set: @escaping (UsenetIndexerDraft, String) -> Void) -> Binding<String> {
        Binding(get: { draft[keyPath: key] }, set: { set(draft, $0) })
    }

    private var timeoutOptions: [(String, String)] {
        var seconds = UsenetIndexerDraft.companion.timeoutChoices.map { $0.int32Value }
        // A value set elsewhere (the phone page) stays selectable.
        if draft.timeoutSeconds > 0 && !seconds.contains(draft.timeoutSeconds) { seconds.append(draft.timeoutSeconds) }
        return seconds.sorted().map { value in
            (String(value), value < 0 ? "Default (\(UsenetIndexerDraft.companion.defaultTimeoutSeconds) s)" : "\(value) s")
        }
    }

    private func save() {
        do {
            try usenet.saveIndexer(indexer: draft.build())
            onDone()
        } catch {
            message = (error as NSError).localizedDescription
            failed = true
        }
    }

    private func test() {
        testing = true
        message = nil
        let indexer = draft.build()
        Task { @MainActor in
            let result = try? await usenet.testIndexer(indexer: indexer)
            testing = false
            let problem = result.flatMap { $0 }
            failed = problem != nil
            message = problem ?? "The indexer works."
        }
    }

    private func move(_ offset: Int32) {
        try? usenet.moveIndexer(id: draft.id, offset: offset)
        onDone()
    }
}

/// Edits a custom-formatter template (Usenet › Search results › Custom formatter). The name is one
/// line; the description is edited line by line (tvOS has no multi-line text field), and empty lines
/// are left out of results. A blank template keeps the built-in text. The preview renders a sample release.
struct UsenetTemplateEditor: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let isName: Bool
    let initial: String
    let onChange: () -> Void

    private struct Line: Identifiable {
        let id = UUID()
        var text: String
    }

    @State private var lines: [Line] = []
    @State private var error: String?

    private var template: String { lines.map(\.text).joined(separator: "\n") }

    var body: some View {
        GlassList {
            Section {
                ForEach($lines) { $line in
                    HStack(spacing: 20) {
                        TextField(isName ? "Name template" : "Line", text: $line.text)
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                        if !isName && lines.count > 1 {
                            Button {
                                lines.removeAll { $0.id == line.id }
                            } label: {
                                Image(systemName: "minus")
                            }
                            .buttonStyle(StepButtonStyle())
                        }
                    }
                }
                if !isName {
                    Button {
                        lines.append(Line(text: ""))
                    } label: {
                        Label("Add line", systemImage: "plus")
                    }
                }
            } header: {
                Text(isName ? "Name template" : "Description template")
            } footer: {
                Text((isName ? "The name of each result, on one line." : "The description of each result; empty lines are left out.") +
                     " Write {field}, or {field::exists[\"shown\"||\"otherwise\"]} for text that depends on it. Leave it blank for the built-in text. Fields: " +
                     UsenetStreamFormat.shared.fieldsHint)
            }
            Section("Preview") {
                let preview = UsenetStreamFormat.shared.preview(name: isName, template: template)
                Text(preview.isEmpty ? "Built-in text" : preview)
                    .font(isName ? .headline : .callout)
                    .foregroundStyle(preview.isEmpty ? .secondary : .primary)
            }
            Section {
                Button("Save") { save() }
                Button("Example") { load(UsenetStreamFormat.shared.example(name: isName)) }
                Button("Clear", role: .destructive) { load("") }
                Button("Cancel", role: .cancel) { dismiss() }
            }
            if let error {
                Section { Text(error).foregroundStyle(.red).glassRow() }
            }
        }
        .frame(maxWidth: 1400)
        .onAppear { if lines.isEmpty { load(initial) } }
    }

    private func load(_ text: String) {
        let parts = isName ? [text.replacingOccurrences(of: "\n", with: " ")] : text.components(separatedBy: "\n")
        lines = parts.map { Line(text: $0) }
        if lines.isEmpty { lines = [Line(text: "")] }
    }

    private func save() {
        do {
            try app.core.usenet.saveTemplate(name: isName, template: template)
            onChange()
            dismiss()
        } catch {
            self.error = (error as NSError).localizedDescription
        }
    }
}

/// Usenet › Indexer proxy: an http:// or socks5:// proxy for indexer searches and NZB downloads.
/// The login has fields of its own, so the address shown never carries it.
struct UsenetIndexerProxyView: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let onChange: () -> Void
    @State private var address = ""
    @State private var username = ""
    @State private var password = ""
    @State private var message: String?
    @State private var failed = false
    @State private var testing = false

    private var usenet: UsenetManager { app.core.usenet }

    var body: some View {
        GlassList {
            Section {
                TextField("Proxy address (socks5://host:1080 or http://host:3128)", text: $address)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                TextField("Username (optional)", text: $username)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                SecureField(usenet.indexerProxyHasPassword ? "Password (saved – leave blank to keep)" : "Password (optional)",
                            text: $password)
            } header: {
                Text("Indexer proxy")
            } footer: {
                Text(usenet.indexerProxyUnreadable
                     ? "The saved proxy couldn't be read. Set it again; indexer requests are paused until then."
                     : "Indexer searches and NZB downloads go through this proxy, so indexers always see its address. Usenet providers are still reached directly. If the proxy can't be reached, indexer requests fail rather than going direct.")
            }
            Section {
                Button("Save") { save() }
                Button(testing ? "Connecting through the proxy…" : "Test proxy") { test() }
                    .disabled(testing || usenet.proxyTestHost == nil)
                if usenet.indexerProxyDisplay != nil || usenet.indexerProxyUnreadable {
                    Button("Turn off", role: .destructive) {
                        do {
                            try usenet.turnOffIndexerProxy()
                            onChange()
                            dismiss()
                        } catch {
                            show((error as NSError).localizedDescription, failed: true)
                        }
                    }
                }
            } footer: {
                if usenet.proxyTestHost == nil {
                    Text("Add an indexer to test the proxy.")
                } else {
                    Text("Test reaches \(usenet.proxyTestHost ?? "") through the proxy, without your API key.")
                }
            }
            if let message {
                Section { Text(message).foregroundStyle(failed ? .red : .green).glassRow() }
            }
        }
        .frame(maxWidth: 1300)
        .onAppear {
            address = usenet.indexerProxyDisplay ?? ""
            username = usenet.indexerProxyUsername
        }
    }

    private func show(_ text: String, failed: Bool) {
        message = text
        self.failed = failed
    }

    private func save() {
        do {
            try usenet.saveIndexerProxy(address: address, username: username, password: password)
            onChange()
            dismiss()
        } catch {
            show((error as NSError).localizedDescription, failed: true)
        }
    }

    private func test() {
        testing = true
        message = nil
        Task { @MainActor in
            let result = try? await usenet.testIndexerProxy(address: address, username: username, password: password)
            testing = false
            show(result?.message ?? "The test failed.", failed: result?.ok != true)
        }
    }
}

/// Usenet › User-Agent for searches or NZB downloads; blank follows the app-wide one.
struct UsenetUserAgentView: View {
    enum Kind { case search, download }
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let kind: Kind
    let onChange: () -> Void
    @State private var value = ""
    @State private var error: String?

    var body: some View {
        GlassList {
            Section {
                TextField("User-Agent", text: $value)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                Button("Save") { save(value) }
                Button("Reset to default") { save("") }
            } header: {
                Text(kind == .search ? "Search/API User-Agent" : "NZB download User-Agent")
            } footer: {
                Text(kind == .search
                     ? "Identifies built-in indexer searches, capability checks and connection tests."
                     : "Identifies NZB downloads. An indexer's own NZB download User-Agent, or an add-on's, takes precedence.")
            }
            if let error { Section { Text(error).foregroundStyle(.red).glassRow() } }
        }
        .frame(maxWidth: 1300)
        .onAppear {
            let settings = app.core.usenet.settings
            value = kind == .search ? settings.searchAgent : settings.downloadAgent
        }
    }

    private func save(_ text: String) {
        let options = app.core.usenet.options()
        if kind == .search { options.searchUserAgent = text } else { options.downloadUserAgent = text }
        do {
            try app.core.usenet.saveOptions(options: options)
            onChange()
            dismiss()
        } catch {
            self.error = "Use printable characters only, at most 256."
        }
    }
}

/// The RemuxDB server results' media info is looked up on (blank: the public one).
struct UsenetRemuxDbUrlView: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let onChange: () -> Void
    @State private var value = ""
    @State private var error: String?

    var body: some View {
        GlassList {
            Section {
                TextField("RemuxDB URL", text: $value)
                    .textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
                Button("Save") { save(value) }
                Button("Reset to default") { save("") }
            } header: {
                Text("RemuxDB URL")
            } footer: {
                Text("RemuxDB tells releases' exact resolution, HDR, audio and languages, for built-in indexers and add-on Usenet streams. Lookups send the title's IMDb id to this server. Leave it as is for the public one.")
            }
            if let error { Section { Text(error).foregroundStyle(.red).glassRow() } }
        }
        .frame(maxWidth: 1300)
        .onAppear {
            let url = app.core.usenet.settings.remuxDbUrl
            value = url.isEmpty ? RemuxDbKt.REMUXDB_DEFAULT_URL : url
        }
    }

    private func save(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespaces)
        guard UsenetSettingsKt.isValidRemuxDbUrl(value: trimmed) else {
            error = "Enter an http or https address."
            return
        }
        let options = app.core.usenet.options()
        options.remuxDbUrl = trimmed
        do {
            try app.core.usenet.saveOptions(options: options)
            onChange()
            dismiss()
        } catch {
            self.error = "Enter an http or https address."
        }
    }
}

/// Tune connections: measures the account's limit, the fastest port and connection count. Nothing
/// is saved until Apply.
struct UsenetTuneView: View {
    let provider: UsenetProvider
    let allowPrivate: Bool
    let pipeline: Int
    let onDone: (TuneResult?) -> Void

    @State private var progress: TuneProgress?
    @State private var outcome: TuneOutcome?
    @State private var task: Task<Void, Never>?
    @State private var started = false

    var body: some View {
        VStack(alignment: .leading, spacing: 26) {
            Text("Tune connections · \(provider.name)").font(.title2).bold()
            if !started {
                Text("Measures the account's connection limit and the port and number of connections that download fastest here. It takes about two minutes and downloads around 1 GB of test data from your provider (more on a fast line), which counts against a block account.")
                    .foregroundStyle(.secondary)
                HStack(spacing: 30) {
                    Button("Start") { start() }
                    Button("Cancel", role: .cancel) { onDone(nil) }
                }
            } else if let outcome {
                switch outcome {
                case .success(let result):
                    VStack(alignment: .leading, spacing: 10) {
                        Text("Connection limit: \(result.limit.map(String.init) ?? "not reached (\(result.tried) signed in)")")
                        Text("Port: \(result.port)\(result.tls ? " (TLS)" : "")")
                        Text("Recommended connections: \(result.connections) · \(String(format: "%.0f", result.mbps)) Mbps")
                        Text("Downloaded: \(ByteCountFormatter.string(fromByteCount: result.downloadedBytes, countStyle: .file))")
                            .foregroundStyle(.secondary)
                        readingsList(result.readings)
                    }
                    HStack(spacing: 30) {
                        Button("Apply") { onDone(result) }
                        Button("Close", role: .cancel) { onDone(nil) }
                    }
                case .failed(let text):
                    Text(text).foregroundStyle(.red)
                    Button("Close") { onDone(nil) }
                }
            } else {
                HStack(spacing: 20) {
                    ProgressView()
                    Text(progressText).font(.headline)
                }
                if let progress { readingsList(progress.readings) }
                Button("Stop") {
                    task?.cancel()
                }
            }
        }
        .padding(80)
        .glassPanel(cornerRadius: 48)
        .frame(maxWidth: 1400, alignment: .leading)
        .onDisappear { task?.cancel() }
    }

    private var progressText: String {
        guard let progress else { return "Starting…" }
        switch progress.phase {
        case .limit: return "Checking the connection limit: \(progress.connections) signed in"
        case .port: return "Measuring port \(progress.port) with \(progress.connections) connections"
        case .connections: return "Measuring \(progress.connections) connections on port \(progress.port)"
        }
    }

    private func readingsList(_ readings: [TuneReading]) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            ForEach(Array(readings.enumerated()), id: \.offset) { _, reading in
                Text("Port \(reading.port) · \(reading.connections) connections: \(String(format: "%.0f", reading.mbps)) Mbps")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    private func start() {
        started = true
        let tuner = NntpProviderTuner(provider: provider, allowPrivate: allowPrivate, pipeline: pipeline) { update in
            progress = update
        }
        task = Task { @MainActor in
            outcome = await tuner.run()
        }
    }
}


private extension String {
    func ifEmpty(_ fallback: String) -> String { isEmpty ? fallback : self }
}

/// Settings › Usenet › Search results › Filters: Required, Excluded, Included and Preferred values
/// for each category (Android's Usenet filters).
struct UsenetFiltersView: View {
    @EnvironmentObject private var app: AppModel
    let onChange: () -> Void
    @State private var revision = 0

    var body: some View {
        let usenet = app.core.usenet
        GlassList {
            Section {
                ForEach(UsenetCriterion.companion.filterable, id: \.name) { criterion in
                    NavigationLink {
                        UsenetFilterCategoryView(criterion: criterion) { revision += 1; onChange() }
                    } label: {
                        let rules = usenet.filterRules(criterion: criterion)
                        let count = [rules.required, rules.excluded, rules.included, rules.preferred].filter { !$0.isEmpty }.count
                        LabeledContent(criterion.title, value: count == 0 ? "None" : "\(count) lists")
                    }
                    .disabled(criterion == .indexer && usenet.sources.indexers.isEmpty)
                }
            } footer: {
                Text("Required keeps releases matching any selected value. Excluded hides releases with a selected tag (for languages, only when every language of that track is excluded). Included keeps a match through the other rules and the size, age and quality limits. Preferred orders the values within a category; Sort priority decides which category wins first.")
            }
        }
        .id(revision)
        .frame(maxWidth: 1400)
    }
}

struct UsenetFilterCategoryView: View {
    @EnvironmentObject private var app: AppModel
    let criterion: UsenetCriterion
    let onChange: () -> Void
    @State private var revision = 0

    private let lists: [(UsenetFilterList, String, String)] = [
        (.required, "Required", "Keeps releases matching any of these."),
        (.excluded, "Excluded", "Hides releases with any of these."),
        (.included, "Included", "Keeps a match through the other rules and limits."),
        (.preferred, "Preferred", "Orders releases by these, first to last."),
    ]

    var body: some View {
        let usenet = app.core.usenet
        let rules = usenet.filterRules(criterion: criterion)
        let names = Dictionary(usenet.filterOptions(criterion: criterion).map { ($0.value, $0.title) }, uniquingKeysWith: { a, _ in a })
        GlassList {
            Section {
                ForEach(lists, id: \.1) { list, title, hint in
                    NavigationLink {
                        UsenetFilterValuesView(criterion: criterion, list: list, title: title) { revision += 1; onChange() }
                    } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(title)
                            let values = rules.values(list: list)
                            Text(values.isEmpty ? hint : values.map { names[$0] ?? $0 }.joined(separator: ", "))
                                .font(.caption).foregroundStyle(.secondary).lineLimit(2)
                        }
                    }
                }
            } header: {
                Text(criterion.title)
            }
            if !rules.preferred.isEmpty {
                Section("Preferred order") {
                    ForEach(Array(rules.preferred.enumerated()), id: \.element) { index, value in
                        HStack(spacing: 20) {
                            Text("\(index + 1). \(names[value] ?? value)").frame(maxWidth: .infinity, alignment: .leading)
                            Button { move(value, -1) } label: { Image(systemName: "chevron.up") }
                                .buttonStyle(StepButtonStyle()).disabled(index == 0)
                            Button { move(value, 1) } label: { Image(systemName: "chevron.down") }
                                .buttonStyle(StepButtonStyle()).disabled(index == rules.preferred.count - 1)
                        }
                        .glassRow()
                    }
                }
            }
            Section {
                Button("Clear all lists", role: .destructive) {
                    try? usenet.clearFilters(criterion: criterion)
                    revision += 1
                    onChange()
                }
            }
        }
        .id(revision)
        .frame(maxWidth: 1400)
    }

    private func move(_ value: String, _ offset: Int32) {
        try? app.core.usenet.movePreferred(criterion: criterion, value: value, offset: offset)
        revision += 1
        onChange()
    }
}

/// Picks the values of one filter list (each selection is saved at once).
struct UsenetFilterValuesView: View {
    @EnvironmentObject private var app: AppModel
    let criterion: UsenetCriterion
    let list: UsenetFilterList
    let title: String
    let onChange: () -> Void
    @State private var revision = 0

    var body: some View {
        let usenet = app.core.usenet
        let selected = usenet.filterRules(criterion: criterion).values(list: list)
        GlassList {
            Section {
                ForEach(usenet.filterOptions(criterion: criterion), id: \.value) { option in
                    Button {
                        try? usenet.toggleFilterValue(criterion: criterion, list: list, value: option.value)
                        revision += 1
                        onChange()
                    } label: {
                        HStack {
                            Text(option.title)
                            Spacer()
                            if let index = selected.firstIndex(of: option.value) {
                                if list == .preferred {
                                    Text("\(index + 1)").foregroundStyle(.secondary)
                                }
                                Image(systemName: "checkmark")
                            }
                        }
                    }
                }
            } header: {
                Text("\(criterion.title) · \(title)")
            } footer: {
                if list == .preferred {
                    Text("Values are preferred in the order you pick them; reorder them on the previous screen.")
                }
            }
        }
        .id(revision)
        .frame(maxWidth: 1400)
    }
}

/// Settings › Usenet › Search results › Sort priority: which category decides the order first.
struct UsenetSortPriorityView: View {
    @EnvironmentObject private var app: AppModel
    let onChange: () -> Void
    @State private var revision = 0

    var body: some View {
        let usenet = app.core.usenet
        let order = usenet.sortPriority()
        GlassList {
            Section {
                if order.isEmpty {
                    Text("Nothing yet: add preferred values in Filters, or add size, age or indexer priority below.")
                        .foregroundStyle(.secondary)
                }
                ForEach(Array(order.enumerated()), id: \.element.name) { index, criterion in
                    HStack(spacing: 20) {
                        Text("\(index + 1). \(criterion.title)").frame(maxWidth: .infinity, alignment: .leading)
                        Button { change { try usenet.moveSortPriority(criterion: criterion, offset: -1) } } label: { Image(systemName: "chevron.up") }
                            .buttonStyle(StepButtonStyle()).disabled(index == 0)
                        Button { change { try usenet.moveSortPriority(criterion: criterion, offset: 1) } } label: { Image(systemName: "chevron.down") }
                            .buttonStyle(StepButtonStyle()).disabled(index == order.count - 1)
                        Button { change { try usenet.removeFromSortPriority(criterion: criterion) } } label: { Image(systemName: "minus") }
                            .buttonStyle(StepButtonStyle())
                    }
                    .glassRow()
                }
            } header: {
                Text("Order")
            } footer: {
                Text("The first category decides first. With audio language first and resolution second, a Dutch 720p release can beat an English 4K one; put resolution first to reverse that. Your sort then settles the remaining ties.")
            }
            let candidates = usenet.sortCandidates()
            if !candidates.isEmpty {
                Section("Add") {
                    ForEach(candidates, id: \.name) { criterion in
                        Button {
                            change { try usenet.addToSortPriority(criterion: criterion) }
                        } label: {
                            Label(criterion.title, systemImage: "plus")
                        }
                    }
                }
            }
            if order.contains(.size) || order.contains(.age) {
                Section {
                    if order.contains(.size) {
                        Toggle("Smallest first", isOn: binding(\.smallestFirst) { $0.smallestFirst = $1 })
                    }
                    if order.contains(.age) {
                        Toggle("Oldest first", isOn: binding(\.oldestFirst) { $0.oldestFirst = $1 })
                    }
                }
            }
        }
        .id(revision)
        .frame(maxWidth: 1400)
    }

    private func change(_ action: () throws -> Void) {
        try? action()
        revision += 1
        onChange()
    }

    private func binding(_ key: KeyPath<UsenetOptions, Bool>, _ set: @escaping (UsenetOptions, Bool) -> Void) -> Binding<Bool> {
        Binding(get: { app.core.usenet.options()[keyPath: key] }, set: { value in
            let options = app.core.usenet.options()
            set(options, value)
            change { try app.core.usenet.saveOptions(options: options) }
        })
    }
}

/// The Usenet addon name (one group for every Usenet result) or the result label format.
struct UsenetNameFormatView: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let isGroupName: Bool
    let onChange: () -> Void
    @State private var text = ""
    @State private var error: String?

    var body: some View {
        GlassList {
            Section {
                TextField(isGroupName ? "Usenet addon name (blank: by result label)" : "Result label format", text: $text)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                if !isGroupName {
                    LabeledContent("Example", value: UsenetSourcesKt.previewUsenetAddonName(format: text)).glassRow()
                }
            } header: {
                Text(isGroupName ? "Usenet addon name" : "Result label format")
            } footer: {
                Text(isGroupName
                     ? "Lists every Usenet result under one name, such as Nuvio Usenet. Leave it blank to group results by their labels (one group per indexer by default)."
                     : "The label of each release. Plain text gives every release the same label; an empty result uses the indexer's name. The default is {indexer.name}.")
            }
            if !isGroupName {
                Section("Insert variable") {
                    ForEach(UsenetIndexerVariable.companion.all, id: \.token) { variable in
                        Button {
                            text += variable.token
                        } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(variable.token)
                                Text(variable.description_).font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
            Section {
                Button("Save") { save(text) }
                Button("Reset to default") { save("") }
            }
            if let error { Section { Text(error).foregroundStyle(.red).glassRow() } }
        }
        .frame(maxWidth: 1400)
        .onAppear {
            let sources = app.core.usenet.sources
            text = isGroupName ? sources.customAddonName : sources.addonNameFormat
        }
    }

    private func save(_ value: String) {
        let options = app.core.usenet.options()
        if isGroupName { options.customAddonName = value } else { options.addonNameFormat = value }
        do {
            try app.core.usenet.saveOptions(options: options)
            onChange()
            dismiss()
        } catch {
            self.error = (error as NSError).localizedDescription
        }
    }
}
