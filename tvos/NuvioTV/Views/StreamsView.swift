import SwiftUI
import NuvioShared

/// The blurred artwork behind the streams: one small picture made ahead, which the page that grows
/// out of Play shows as well.
struct StreamsBackdrop: View {
    let url: String?
    @State private var image: UIImage?

    /// Just enough for white text to read on bright artwork; a little more behind the left panel.
    static let shade: [(alpha: CGFloat, place: CGFloat)] = [(0.42, 0), (0.28, 0.38), (0.22, 1)]
    private static let blur = 16.0

    static func ready(_ url: String) -> UIImage? { ImageLoader.shared.cachedBlur(url, radius: blur) }
    static func load(_ url: String) async -> UIImage? { await ImageLoader.shared.blurred(url, radius: blur) }

    /// Makes the picture while the title's page is open, so that it is there when Play is pressed.
    static func prepare(_ url: String?) {
        guard let url, ready(url) == nil else { return }
        Task { _ = await load(url) }
    }

    var body: some View {
        GeometryReader { geo in
            ZStack {
                Color(uiColor: CardExpand.pageColor)
                if let picture = image ?? url.flatMap({ Self.ready($0) }) {
                    Image(uiImage: picture)
                        .resizable()
                        .aspectRatio(contentMode: .fill)
                        .frame(width: geo.size.width, height: geo.size.height)
                        .clipped()
                        .transition(.opacity)
                }
                LinearGradient(stops: Self.shade.map { .init(color: .black.opacity($0.alpha), location: $0.place) },
                               startPoint: .leading, endPoint: .trailing)
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .task(id: url) {
            guard let url else { return }
            if let ready = Self.ready(url) {
                image = ready
            } else if let loaded = await Self.load(url), !Task.isCancelled {
                withAnimation(.easeInOut(duration: 0.25)) { image = loaded }
            }
        }
    }
}

/// The results come in over the artwork once that has settled.
private struct RisesIn: ViewModifier {
    @State private var isUp = false

    func body(content: Content) -> some View {
        content
            // Fully clear views can't hold focus.
            .opacity(isUp ? 1 : 0.02)
            .offset(y: isUp ? 0 : 36)
            .onAppear {
                withAnimation(.timingCurve(0.16, 1, 0.3, 1, duration: 0.36)) { isUp = true }
            }
    }
}

private enum StreamsFocus: Hashable {
    /// While the page is on its way.
    case arriving
    case stateAction
    /// A stream card: add-on group index, then the card's index in that group.
    case stream(Int, Int)
}

struct StreamsView: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openRoute) private var openRoute
    let target: StreamTarget
    @FocusState private var focus: StreamsFocus?

    @State private var update: StreamsUpdate?
    @State private var subscription: CoreSubscription?
    /// A search taken over from the details page, which passes its updates on.
    @State private var keptLoad: StreamLoad?
    @State private var playback: PlaybackRequest?
    @State private var showUnplayable: AddonStream?
    @State private var autoPlayed = false
    @State private var resolving: AddonStream?
    @State private var resolveError: String?
    /// Usenet: the release being prepared, its progress message and the failure to show.
    @State private var preparingUsenet: AddonStream?
    @State private var usenetMessage = "Preparing Usenet release…"
    @State private var usenetError: String?
    @State private var prefetched: String?
    /// Sort streams (Android's stream sort): addon order, or one list by quality / size.
    @State private var sortMode = StreamSortPreferences.initialMode
    @State private var showSort = false
    /// The first stream card got focus for this load (later updates don't take focus away).
    @State private var focusedFirstStream = false
    /// What the page came out of, for its way back.
    @State private var origin: CardExpand.Origin?
    @State private var hasOpened = false
    /// The page has grown: the list, which is heavy to build, waits for that.
    @State private var hasArrived = false

    var body: some View {
        ZStack {
            StreamsBackdrop(url: target.meta.backdropUrl)
            if hasArrived { results.modifier(RisesIn()) } else { arriving }
        }
        .onAppear {
            start()
            guard !hasOpened else { return }
            hasOpened = true
            origin = CardExpand.shared.takeOrigin(of: CardExpand.streamsKey(target))
            CardExpand.shared.afterMotion { hasArrived = true }
        }
        .task {
            // Whatever became of the motion.
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            hasArrived = true
        }
        // Menu always goes back to the details page.
        .onExitCommand { close() }
        // Full screen like details: no tab bar.
        .toolbar(.hidden, for: .tabBar)
        .onDisappear {
            subscription?.cancel()
            subscription = nil
            keptLoad = nil
            if preparingUsenet != nil { app.core.usenet.engine.cancelOpen() }
            if playback == nil { app.core.usenet.engine.cancelPrefetch() }
        }
        .sheet(isPresented: $showSort) {
            StreamSortSheet(mode: $sortMode) { showSort = false }
        }
        .fullScreenCover(item: $playback) { request in
            PlayerContainer(request: request)
                .environmentObject(app)
        }
        .alert(
            "Debrid couldn't play this stream",
            isPresented: Binding(get: { resolveError != nil }, set: { if !$0 { resolveError = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(resolveError ?? "")
        }
        .alert(
            "Couldn't play this Usenet release",
            isPresented: Binding(get: { usenetError != nil }, set: { if !$0 { usenetError = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(usenetError ?? "")
        }
        .overlay {
            if preparingUsenet != nil {
                ZStack {
                    Color.black.opacity(0.6).ignoresSafeArea()
                    VStack(spacing: 30) {
                        LoadingView(label: usenetMessage)
                            .frame(maxHeight: 300)
                        Button("Cancel") {
                            app.core.usenet.engine.cancelOpen()
                            preparingUsenet = nil
                        }
                    }
                }
                .onExitCommand {
                    app.core.usenet.engine.cancelOpen()
                    preparingUsenet = nil
                }
            }
            if resolving != nil {
                ZStack {
                    Color.black.opacity(0.6).ignoresSafeArea()
                    LoadingView(label: "Resolving with \(app.core.debrid.preferredProviderId.isEmpty ? "debrid" : app.core.debrid.preferredProviderId)…")
                }
            }
        }
        .alert(
            "Can't play this stream on Apple TV",
            isPresented: Binding(get: { showUnplayable != nil }, set: { if !$0 { showUnplayable = nil } }),
            presenting: showUnplayable
        ) { _ in
            Button("OK", role: .cancel) {}
        } message: { stream in
            Text(unplayableReason(stream))
        }
    }

    /// Takes focus from the page before, so nothing there is pressed twice.
    private var arriving: some View {
        Button {} label: { Color.clear.frame(maxWidth: .infinity, maxHeight: .infinity) }
            .buttonStyle(InvisibleButtonStyle())
            .focused($focus, equals: .arriving)
            .ignoresSafeArea()
            .accessibilityHidden(true)
            .onAppear { DispatchQueue.main.async { if !hasArrived { focus = .arriving } } }
    }

    /// Back into the button, episode or card the page came out of.
    private func close() {
        CardExpand.shared.closeStreams(to: origin) {
            if let back = openRoute.back { back() } else { dismiss() }
        }
    }

    private func present(_ request: PlaybackRequest?) {
        guard let request else { return }
        CardExpand.shared.afterMotion { CardExpand.shared.fade { playback = request } }
    }

    /// Narrow info panel, wide cards: formatters with long file names get the room.
    private var results: some View {
        HStack(alignment: .top, spacing: 40) {
            header
                .frame(width: 420, alignment: .topLeading)
                .padding(.top, 40)
                .focusSection()

            Group {
                if let update, !update.groups.isEmpty {
                    list(update)
                } else if let update, update.isComplete {
                    // Always keep something focusable here: with nothing focused, focus falls
                    // back to the tab bar and Menu exits the app instead of going back.
                    VStack(spacing: 30) {
                        MessageView(
                            title: "No streams found",
                            message: update.failedAddons.isEmpty
                                ? "None of your add-ons returned streams for this title."
                                : "Failed: \(update.failedAddons.joined(separator: ", "))",
                            systemImage: "play.slash"
                        )
                        .frame(maxHeight: 420)
                        HStack(spacing: 30) {
                            Button {
                                retry()
                            } label: {
                                Label("Try again", systemImage: "arrow.clockwise")
                            }
                            .focused($focus, equals: .stateAction)
                            Button("Back") { close() }
                        }
                    }
                    .onAppear { focus = .stateAction }
                } else {
                    VStack(spacing: 30) {
                        LoadingView(label: "Finding streams…")
                            .frame(maxHeight: 300)
                        HStack(spacing: 30) {
                            Button("Cancel") { close() }
                                .focused($focus, equals: .stateAction)
                            Button {
                                retry(keepAutoPlay: true)
                            } label: {
                                Label("Reload", systemImage: "arrow.clockwise")
                            }
                        }
                    }
                    .onAppear { focus = .stateAction }
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        }
        .padding(.horizontal, 50)
        .defaultFocus($focus, .stream(0, 0))
    }

    /// Starts the search again. [keepAutoPlay]: a manual reload doesn't auto-play a stream again.
    private func retry(keepAutoPlay: Bool = false) {
        subscription?.cancel()
        subscription = nil
        keptLoad = nil
        update = nil
        focusedFirstStream = false
        if !keepAutoPlay { autoPlayed = false }
        start()
    }

    private func start() {
        guard subscription == nil else { return }
        // The details page may have looked already.
        if let load = app.streamHandover, load.target == target, let started = load.subscription {
            app.streamHandover = nil
            subscription = started
            load.onUpdate = { receive($0) }
            if let found = load.update { receive(found) }
            keptLoad = load
            return
        }
        subscription = app.core.loadStreams(for: target) { receive($0) }
    }

    private func receive(_ value: StreamsUpdate) {
        update = value
        autoPlayIfMatching(value)
        prefetchFirstUsenet(value)
    }

    /// Usenet ▸ Prepare first result: opens the first Usenet release shown before it is chosen.
    private func prefetchFirstUsenet(_ value: StreamsUpdate) {
        guard app.core.usenet.settings.prefetchResults, playback == nil, preparingUsenet == nil else { return }
        guard let first = shownStreams(value).first(where: { $0.isUsenet() }), first.nzbUrl != prefetched else { return }
        prefetched = first.nzbUrl
        let (season, episode) = UsenetOpener.numbers(target)
        app.core.usenet.engine.prefetch(stream: first,
                                        season: season >= 0 ? KotlinInt(int: season) : nil,
                                        episode: episode >= 0 ? KotlinInt(int: episode) : nil)
    }

    /// Every stream in the order the list shows them (fallback follows this order).
    private func shownStreams(_ value: StreamsUpdate) -> [AddonStream] {
        sortMode == .addonOrder ? value.groups.flatMap { sorted($0.streams) } : shownGroups(value).flatMap(\.streams)
    }

    /// Settings ▸ Player ▸ auto-play regex: start the first matching playable stream.
    private func autoPlayIfMatching(_ value: StreamsUpdate) {
        let regex = app.settings.streamAutoPlayRegex
        guard !autoPlayed, playback == nil, !regex.isEmpty else { return }
        let match = value.groups.flatMap(\.streams).first {
            ($0.isDirectlyPlayable || $0.isUsenet()) && StreamAutoPicker.matchesRegex($0, regex: regex)
        }
        guard let match else { return }
        autoPlayed = true
        select(match)
    }

    private var movieInfo: String {
        [target.meta.releaseInfo, target.meta.runtime].compactMap { $0 }.joined(separator: "  ·  ")
    }

    /// Logo / title, episode and search progress on the left.
    private var header: some View {
        VStack(alignment: .leading, spacing: 20) {
            if let logo = target.meta.logo {
                RemoteImage(url: logo, contentMode: .fit)
                    .frame(maxWidth: 400, maxHeight: 150, alignment: .leading)
            } else {
                Text(target.meta.name).font(.system(size: 48, weight: .bold)).lineLimit(3)
            }
            if let video = target.video {
                VStack(alignment: .leading, spacing: 6) {
                    if let label = video.episodeLabel {
                        Text(label).font(.headline).foregroundStyle(.secondary)
                    }
                    Text(video.title).font(.title3).bold().lineLimit(2)
                    if let overview = video.overview, !overview.isEmpty {
                        Text(overview).font(.callout).foregroundStyle(.secondary).lineLimit(5)
                    }
                }
            } else if !movieInfo.isEmpty {
                Text(movieInfo).font(.callout).foregroundStyle(.secondary)
            }
            if let update {
                let count = update.groups.reduce(0) { $0 + $1.streams.count }
                HStack(spacing: 14) {
                    if !update.isComplete { ProgressView() }
                    Text(update.isComplete ? "\(count) streams" : "\(count) streams · searching…")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                }
                if update.isComplete && !update.failedAddons.isEmpty {
                    Text("No answer from \(update.failedAddons.joined(separator: ", "))")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(3)
                }
                if !update.groups.isEmpty {
                    // Ask every add-on (and Jellyfin / Emby) again, e.g. after a time-out.
                    Button {
                        retry(keepAutoPlay: true)
                    } label: {
                        Label("Reload", systemImage: "arrow.clockwise")
                    }
                    .padding(.top, 10)
                    Button {
                        showSort = true
                    } label: {
                        Label("Sort: \(sortMode.title)", systemImage: "arrow.up.arrow.down")
                    }
                }
            }
        }
    }

    /// The groups as shown: by add-on, or one list in the chosen sort (each card names its add-on).
    private func shownGroups(_ update: StreamsUpdate) -> [AddonStreams] {
        guard sortMode != .addonOrder else { return update.groups }
        let all = update.groups.flatMap { sorted($0.streams) }
        return [AddonStreams(addonName: "All streams · \(sortMode.title)", addonLogo: nil, streams: StreamSorter.sorted(all, by: sortMode))]
    }

    private func list(_ update: StreamsUpdate) -> some View {
        ScrollView(.vertical) {
            LazyVStack(alignment: .leading, spacing: 22) {
                ForEach(Array(shownGroups(update).enumerated()), id: \.offset) { groupIndex, group in
                    HStack(spacing: 14) {
                        if let logo = group.addonLogo {
                            RemoteImage(url: logo, contentMode: .fit).frame(width: 40, height: 40)
                        }
                        Text(group.addonName).font(.headline)
                        Text("\(group.streams.count)").font(.caption).glassBadge()
                    }
                    .padding(.top, 20)
                    ForEach(Array((sortMode == .addonOrder ? sorted(group.streams) : group.streams).enumerated()), id: \.offset) { index, stream in
                        Button {
                            select(stream)
                        } label: {
                            StreamRow(stream: stream, debridEnabled: app.core.debrid.hasAnyProvider,
                                      usenetAvailable: app.core.usenet.engine.isAvailable,
                                      addonLabel: sortMode == .addonOrder ? nil : stream.addonGroupName)
                        }
                        .buttonStyle(StreamCardStyle())
                        .focused($focus, equals: .stream(groupIndex, index))
                    }
                }
            }
            .padding(.vertical, 40)
            .padding(.horizontal, 20) // room for the focus scale
        }
        // The first stream gets focus as soon as the list shows, not the header's Reload button.
        .onAppear(perform: focusFirstStream)
    }

    private func focusFirstStream() {
        guard !focusedFirstStream else { return }
        Task { @MainActor in
            // Let the lazy list lay out its first card before moving focus to it.
            try? await Task.sleep(nanoseconds: 80_000_000)
            guard !focusedFirstStream, update?.groups.isEmpty == false else { return }
            focus = .stream(0, 0)
            focusedFirstStream = true
        }
    }

    private func sorted(_ streams: [AddonStream]) -> [AddonStream] { StreamOrder.sorted(streams, core: app.core) }

    private func select(_ stream: AddonStream) {
        if stream.isUsenet() {
            openUsenet(stream)
            return
        }
        if stream.needsDebridResolve && app.core.debrid.hasAnyProvider {
            resolveWithDebrid(stream)
            return
        }
        guard let url = stream.directPlaybackUrl else {
            if stream.isExternal(), let external = stream.externalUrl, let link = URL(string: external) {
                // tvOS has no browser; try handing the link to whichever app claims it.
                UIApplication.shared.open(link)
                return
            }
            showUnplayable = stream
            return
        }
        _ = url
        present(PlaybackRequest.make(
            stream: stream,
            target: target,
            resume: app.core.progressFor(videoId: target.videoId)
        ))
    }

    /// Opens a Usenet release in the engine (falling back to the next ones when that's on), then plays it.
    private func openUsenet(_ stream: AddonStream) {
        guard preparingUsenet == nil else { return }
        guard stream.servers?.isEmpty == false else {
            usenetError = "This release lists no Usenet server. Add a provider in Settings ▸ Usenet, or use an add-on that includes its servers."
            return
        }
        preparingUsenet = stream
        usenetMessage = "Preparing Usenet release…"
        let shown = update.map(shownStreams) ?? []
        Task { @MainActor in
            do {
                let opened = try await UsenetOpener.open(stream, shown: shown, target: target, core: app.core) { message in
                    usenetMessage = message
                }
                guard preparingUsenet != nil else {
                    app.core.usenet.engine.release(url: opened.playback.url)
                    return
                }
                preparingUsenet = nil
                present(UsenetOpener.request(opened, shown: shown, target: target, core: app.core))
            } catch {
                guard preparingUsenet != nil else { return }
                preparingUsenet = nil
                usenetError = UsenetOpener.message(error)
                // A release found unplayable now goes last with its label.
                if let value = update { update = StreamsUpdate(groups: app.core.usenet.arrange(groups: value.groups),
                                                              isComplete: value.isComplete, failedAddons: value.failedAddons) }
            }
        }
    }

    private func resolveWithDebrid(_ stream: AddonStream) {
        guard resolving == nil else { return }
        resolving = stream
        Task { @MainActor in
            defer { resolving = nil }
            do {
                let playable = try await app.core.debrid.resolveToPlayable(
                    stream: stream,
                    season: target.video?.season?.int32Value ?? 0,
                    episode: target.video?.episode?.int32Value ?? 0
                )
                present(PlaybackRequest.make(
                    stream: playable,
                    target: target,
                    resume: app.core.progressFor(videoId: target.videoId)
                ))
            } catch {
                resolveError = error.localizedDescription
            }
        }
    }

    private func unplayableReason(_ stream: AddonStream) -> String {
        if stream.isTorrent() || stream.needsDebridResolve {
            return "This is a torrent stream. Connect Torbox, Premiumize or Real-Debrid in Settings ▸ Debrid to play it."
        }
        if stream.isYouTube() {
            return "YouTube streams aren't supported in the Apple TV app yet."
        }
        return "This stream doesn't provide a direct video URL."
    }
}

/// One stream like Stremio lays it out: the add-on's name column on the left and the full
/// description on the right, every line kept, so formatter layouts (AIOStreams etc.) show in full.
struct StreamRow: View {
    let stream: AddonStream
    var debridEnabled = false
    var usenetAvailable = true
    /// The add-on the stream came from, shown when the list is sorted across add-ons.
    var addonLabel: String? = nil

    private var isPlayable: Bool {
        stream.isDirectlyPlayable || (debridEnabled && stream.needsDebridResolve) || (usenetAvailable && stream.isUsenet())
    }

    /// Informational entries (e.g. AIOStreams statistics): nothing to play here (at most an
    /// external link), shown as plain text without the "Not playable" label.
    private var isInfo: Bool { Self.isInfo(stream) }

    static func isInfo(_ stream: AddonStream) -> Bool {
        stream.url == nil && stream.infoHash == nil && stream.ytId == nil && stream.nzbUrl == nil
    }

    var body: some View {
        HStack(alignment: .top, spacing: 28) {
            VStack(alignment: .leading, spacing: 8) {
                Text(stream.getDisplayName())
                    .font(.headline.weight(.bold))
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
                if let addonLabel {
                    Text(addonLabel).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                }
            }
            .frame(width: 230, alignment: .leading)
            VStack(alignment: .leading, spacing: 10) {
                if let detail = stream.getDisplayDescription(), detail != stream.getDisplayName() {
                    Text(detail)
                        .font(.callout)
                        .multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                badges
            }
        }
        .opacity(isPlayable || isInfo ? 1 : 0.55)
    }

    @ViewBuilder
    private var badges: some View {
        if stream.isUsenet() {
            HStack(spacing: 10) {
                ForEach(stream.badges, id: \.self) { label in
                    Text(label)
                        .font(.caption2.weight(.bold))
                        .foregroundStyle(.white)
                        .glassBadge(tint: UsenetBadge.color(label), horizontal: 12, vertical: 4)
                }
                Label(usenetAvailable ? "Usenet" : "Usenet · engine not in this build", systemImage: "server.rack")
                    .font(.caption).foregroundStyle(.secondary)
            }
        } else if let cache = stream.debridCache {
            Text(cache.isCached ? "⚡ Cached on \(cache.providerName)" : "\(cache.providerName) · not cached")
                .font(.caption)
                .glassBadge(tint: (cache.isCached ? Color.green : Color.gray).opacity(0.4), vertical: 4)
        } else if stream.needsDebridResolve {
            Label(debridEnabled ? "Torrent · via debrid" : "Torrent", systemImage: debridEnabled ? "bolt.circle" : "arrow.down.circle")
                .font(.caption).foregroundStyle(.secondary)
        } else if !stream.isDirectlyPlayable && !isInfo {
            Label("Not playable on Apple TV", systemImage: "nosign").font(.caption).foregroundStyle(.secondary)
        }
    }
}

/// Card of glass for one stream; light with dark text when focused.
struct StreamCardStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        GlassRowButtonStyle().makeBody(configuration: configuration)
    }
}
