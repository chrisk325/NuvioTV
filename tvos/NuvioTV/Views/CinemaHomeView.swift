import SwiftUI
import NuvioShared

/// The Cinema home (Android's Cinema View): a full-screen hero, then rows in changing forms with
/// moods, genres, the library and the history between them.
struct CinemaHomeView: View {
    @EnvironmentObject private var app: AppModel
    @EnvironmentObject private var feed: HomeFeed
    let slots: [CatalogSlot]
    /// Held, not watched: a focus move only redraws the rows' titles.
    @State private var focus = CinemaFocus()
    @State private var topics: CinemaTopics?
    @State private var banner: [String] = []

    var body: some View {
        let hero = app.settings.showHero ? feed.heroItems(slots, core: app.core) : []
        ScrollViewReader { proxy in
            ScrollView(.vertical, showsIndicators: false) {
                // Plain VStack: a LazyVStack unloads rows scrolled off screen, and tvOS then finds
                // nothing above on Up.
                VStack(alignment: .leading, spacing: 0) {
                    if hero.isEmpty {
                        Color.clear.frame(height: 160)
                    } else {
                        CinemaHero(items: hero).id(CinemaHero.key)
                    }
                    if app.settings.showContinueWatching { resumeRows }
                    CinemaCollectionRows(pinned: true)
                    ForEach(app.serverLibraries, id: \.key) { CinemaServerRow(library: $0) }
                    catalogs
                    CinemaCollectionRows(pinned: false)
                }
                .padding(.bottom, 60)
            }
            .onAppear { focus.rest = { row, height in Self.rest(proxy, row, height) } }
        }
        .ignoresSafeArea()
        .background(CinemaSize.page.ignoresSafeArea())
        .environment(\.cinemaFocus, focus)
        .task(id: loadedCount) {
            // Once per burst of rows arriving.
            try? await Task.sleep(nanoseconds: 300_000_000)
            guard !Task.isCancelled else { return }
            let rows = slots.map { feed.state($0).items }.filter { !$0.isEmpty }
            topics = CinemaHome.shared.topics(rows: rows)
            CinemaTopicsStore.shared.topics = topics
            banner = CinemaHome.shared.bannerPosters(rows: rows)
        }
    }

    private var loadedCount: Int { slots.reduce(0) { $0 + feed.state($1).items.count } }

    /// The focused row glides to its place on the screen; the hero to the top.
    static func rest(_ proxy: ScrollViewProxy, _ row: String, _ height: CGFloat, centre: CGFloat? = nil) {
        withAnimation(Motion.rest) {
            guard row != CinemaHero.key else { return proxy.scrollTo(row, anchor: .top) }
            // The anchor is one fraction for the row and the screen alike.
            let top = (centre ?? CinemaSize.restingCentre(height)) - height / 2
            proxy.scrollTo(CinemaFocus.cards(row), anchor: UnitPoint(x: 0, y: top / (UIScreen.main.bounds.height - height)))
        }
    }

    @ViewBuilder
    private var resumeRows: some View {
        if !app.resumeItems.isEmpty { CinemaResumeRow(key: "resume", title: "Continue Watching", items: app.resumeItems) }
        ForEach(app.rowsBelowContinueWatching) { CinemaResumeRow(key: $0.id, title: $0.title, items: $0.items) }
    }

    @ViewBuilder
    private var catalogs: some View {
        let kinds = CinemaHome.shared.rowKinds(slots: slots)
        ForEach(Array(slots.enumerated()), id: \.element.key) { index, slot in
            CinemaCatalogRow(slot: slot, kind: kinds[index])
            ForEach(CinemaHome.shared.extrasAfter(index: Int32(index), count: Int32(slots.count)), id: \.name) { extra($0) }
        }
        if slots.isEmpty {
            extra(.library)
            extra(.recent)
        }
    }

    @ViewBuilder
    private func extra(_ row: CinemaExtraRow) -> some View {
        if row == .banner {
            CinemaBanner(posters: banner)
        } else if row == .moods {
            CinemaTopicsRow(key: "moods", title: "Browse by Mood", topics: topics?.moods ?? [], isMood: true)
        } else if row == .genres {
            CinemaTopicsRow(key: "genres", title: "Browse by Genre", topics: topics?.genres ?? [], isMood: false)
        } else if row == .library {
            titles("library", "Library", "Movies and shows you added.", Array(app.library.prefix(20)).map { $0.toPreview() })
        } else if row == .trailers {
            titles("trailers", "Trailers", nil, topics?.trailers ?? [])
        } else if row == .collections {
            CinemaCatalogTiles(slots: slots.filter { !feed.state($0).items.isEmpty })
        } else {
            CinemaRecentRow()
        }
    }

    @ViewBuilder
    private func titles(_ key: String, _ title: String, _ subtitle: String?, _ items: [MetaPreview]) -> some View {
        if !items.isEmpty { CinemaTitlesRow(key: key, title: title, subtitle: subtitle, items: items) }
    }
}

// MARK: - Rows of titles

private struct CinemaCatalogRow: View {
    @EnvironmentObject private var app: AppModel
    @EnvironmentObject private var feed: HomeFeed
    let slot: CatalogSlot
    let kind: CinemaRowKind

    var body: some View {
        let state = feed.state(slot)
        // A ranking stops at ten.
        let isRanking = kind == .numbered
        let shown = isRanking ? Array(state.items.prefix(10)) : state.items
        Group {
            if !shown.isEmpty {
                CinemaTitlesRow(key: slot.key, title: slot.titleFor(items: state.items), items: shown, kind: kind,
                                more: state.hasMore || state.items.count > shown.count ? .catalog(slot) : nil,
                                onReachEnd: isRanking ? nil : { _ = Task { await feed.loadMore(slot, core: app.core) } })
            } else if !state.loaded {
                CinemaBlankRow(title: slot.title, size: CinemaSize.size(kind))
            }
        }
        .task(id: slot.key) { await feed.ensureLoaded(slot, core: app.core) }
    }
}

private struct CinemaServerRow: View {
    @EnvironmentObject private var app: AppModel
    let library: ServerLibrary
    @State private var items: [MetaPreview] = []
    @State private var loaded = false

    var body: some View {
        let base = library.isCollections ? library.name : "\(library.name) - \(library.typeLabel)"
        let title = app.core.mediaServers.servers.count > 1 ? "\(base) · \(library.server.name)" : base
        Group {
            if !items.isEmpty {
                CinemaTitlesRow(key: "server." + library.key, title: title, items: items, more: .serverLibrary(library))
            } else if !loaded {
                CinemaBlankRow(title: title, size: CinemaSize.poster)
            }
        }
        .task(id: library.key) {
            guard !loaded else { return }
            items = (try? await app.core.mediaServers.latest(library: library, start: 0, limit: 30)) ?? []
            loaded = true
        }
    }
}

private struct CinemaResumeRow: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.openRoute) private var openRoute
    @Environment(\.cinemaFocus) private var focus
    let key: String
    let title: String
    let items: [WatchProgress]

    var body: some View {
        let size = CinemaSize.resume
        CinemaRow(key: key, title: title, height: size.height) {
            ForEach(items, id: \.videoId) { progress in
                RouteButton(route: ContinueWatchingRow.route(for: progress, app)) {
                    CinemaResumeFace(progress: progress, label: label(progress), isUpcoming: app.core.isUpcoming(progress: progress))
                        .background(FocusReporter { focus.moved(to: key, height: size.height) })
                }
                .buttonStyle(GlassCardStyle(cornerRadius: CinemaSize.radius, scale: 1.125))
                .holdMenu(progress.name) { ContinueWatchingRow.menu(for: progress, app, openRoute) }
                .accessibilityLabel(progress.name)
            }
        }
    }

    private func label(_ progress: WatchProgress) -> String {
        var parts: [String] = []
        if let episode = CinemaText.episode(progress) { parts.append(episode) }
        if app.core.isUpcoming(progress: progress), let airs = progress.releasedAtMs?.int64Value {
            parts.append(AirDate.label(progress, airs))
        } else if app.core.isUpNext(progress: progress) {
            parts.append("Next up")
        } else if let left = CinemaText.length(progress.durationMs - progress.positionMs) {
            parts.append("\(left) left")
        }
        return parts.joined(separator: " · ")
    }
}

private struct CinemaRecentRow: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.cinemaFocus) private var focus

    var body: some View {
        // Read again with every change AppModel announces (finishing a title changes Continue Watching).
        let items = app.core.recentlyWatched(limit: 20)
        let size = CinemaSize.wide
        if !items.isEmpty {
            CinemaRow(key: "recent", title: "Recently Watched", height: size.height) {
                ForEach(items, id: \.contentId) { progress in
                    RouteButton(route: .detail(app.core.previewFor(progress: progress))) {
                        CinemaWideFace(name: progress.name, picture: progress.background ?? progress.poster, detail: detail(progress))
                            .background(FocusReporter { focus.moved(to: "recent", height: size.height) })
                    }
                    .buttonStyle(GlassCardStyle(cornerRadius: 22, scale: 1.1))
                }
            }
        }
    }

    private func detail(_ progress: WatchProgress) -> String? {
        let parts = [CinemaText.episode(progress), CinemaText.length(progress.durationMs)].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}

// MARK: - Rows of tiles

struct CinemaTopicsRow: View {
    @Environment(\.cinemaFocus) private var focus
    let key: String
    let title: String
    let topics: [CinemaTopic]
    let isMood: Bool
    /// Left on the first tile.
    var onMoveLeft: (() -> Void)? = nil

    var body: some View {
        let height = CinemaSize.poster.height
        if !topics.isEmpty {
            CinemaRow(key: key, title: title, height: height) {
                ForEach(Array(topics.enumerated()), id: \.element.title) { index, topic in
                    RouteButton(route: .shelves(ShelfPage(source: .genre(topic.genre), title: topic.title, tint: isMood ? 2 : index))) {
                        Group {
                            if isMood {
                                CinemaMoodTile(topic: topic)
                            } else {
                                CinemaTintTile(name: topic.title, poster: topic.posters.first, tint: index)
                            }
                        }
                        .background(FocusReporter { focus.moved(to: key, height: height) })
                    }
                    .buttonStyle(GlassCardStyle(cornerRadius: CinemaSize.radius, scale: 1.0875))
                    .onMoveLeft(index == 0 ? onMoveLeft : nil)
                }
            }
        }
    }
}

/// Every catalog on Home as a tile.
private struct CinemaCatalogTiles: View {
    @EnvironmentObject private var feed: HomeFeed
    @Environment(\.cinemaFocus) private var focus
    let slots: [CatalogSlot]

    var body: some View {
        let height = CinemaSize.poster.height
        if !slots.isEmpty {
            CinemaRow(key: "collections", title: "Browse by Collection", height: height) {
                ForEach(Array(slots.enumerated()), id: \.element.key) { index, slot in
                    let items = feed.state(slot).items
                    let name = slot.titleFor(items: items)
                    RouteButton(route: .shelves(ShelfPage(source: .catalog(slot), title: name, tint: index))) {
                        CinemaTintTile(name: name, poster: items.first { $0.poster != nil }?.poster, tint: index)
                            .background(FocusReporter { focus.moved(to: "collections", height: height) })
                    }
                    .buttonStyle(GlassCardStyle(cornerRadius: CinemaSize.radius, scale: 1.0875))
                }
            }
        }
    }
}

/// The imported Nuvio collections, a row each.
private struct CinemaCollectionRows: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.cinemaFocus) private var focus
    let pinned: Bool

    var body: some View {
        ForEach(app.nuvioCollections.filter { $0.pinToTop == pinned && !$0.folders.isEmpty }, id: \.id) { collection in
            let key = "collection." + collection.id
            // The tallest tile with its name below.
            let height = (collection.folders.map { CollectionFolderTile.size($0).height }.max() ?? 260) + 60
            CinemaRow(key: key, title: collection.title, height: height) {
                ForEach(collection.folders, id: \.id) { folder in
                    CollectionFolderTile(collection: collection, folder: folder) { focus.moved(to: key, height: height) }
                }
            }
        }
    }
}

// MARK: - The banner

private struct CinemaBanner: View {
    @Environment(\.cinemaFocus) private var focus
    let posters: [String]
    private static let height: CGFloat = 390

    var body: some View {
        if posters.count >= 5 {
            RouteButton(route: .shelves(ShelfPage(source: .movies, title: "Movies", tint: 2))) {
                CinemaBannerFace(posters: posters)
                    .frame(maxWidth: .infinity)
                    .frame(height: Self.height)
                    .background(FocusReporter { focus.moved(to: "banner", height: Self.height) })
            }
            .buttonStyle(GlassCardStyle(cornerRadius: 32, scale: 1.01))
            .id(CinemaFocus.cards("banner"))
            .padding(.horizontal, CinemaSize.side)
            .padding(.top, 27)
            .padding(.bottom, CinemaSize.rowGap)
            .focusSection()
        }
    }
}

private struct CinemaBannerFace: View {
    let posters: [String]
    @Environment(\.isFocused) private var isFocused

    var body: some View {
        let ground = Color(red: 0x17 / 255, green: 0x17 / 255, blue: 0x16 / 255)
        ZStack(alignment: .topLeading) {
            ground
            Color.clear.overlay(alignment: .topLeading) { strips }
            LinearGradient(stops: [
                .init(color: ground, location: 0.3),
                .init(color: ground.opacity(0.85), location: 0.36),
                .init(color: ground.opacity(0), location: 0.48)
            ], startPoint: .leading, endPoint: .trailing)
            VStack(alignment: .leading, spacing: 0) {
                Image("cinema_logo").resizable().scaledToFit().frame(height: 60)
                Text("Bring everything you watch together.")
                    .font(.system(size: 37, weight: .bold))
                    .lineLimit(2)
                    .frame(width: 520, alignment: .leading)
                    .padding(.top, 14)
                Text("Browse Movies")
                    .font(.system(size: 28, weight: .semibold))
                    .foregroundStyle(isFocused ? GlassPalette.onFocused : Color.white)
                    .frame(width: 390, height: 66)
                    .background { Capsule().fill(GlassPalette.focused).opacity(isFocused ? 1 : 0) }
                    .liquidGlass(in: Capsule())
                    .padding(.top, 22)
                Text("Explore movies from your\nconnected catalogs.")
                    .font(.system(size: 22))
                    .foregroundStyle(.white.opacity(0.55))
                    .multilineTextAlignment(.center)
                    .frame(width: 390)
                    .padding(.top, 12)
            }
            .foregroundStyle(.white)
            .padding(.leading, 70)
            .padding(.top, 22)
        }
        .clipped()
        .animation(Motion.button(isFocused), value: isFocused)
    }

    /// Two tilted strips of posters.
    private var strips: some View {
        VStack(alignment: .leading, spacing: 20) {
            ForEach(0..<2, id: \.self) { line in
                HStack(spacing: 20) {
                    ForEach(0..<6, id: \.self) { index in
                        RemoteImage(url: posters[(line * 6 + index) % posters.count], maxPixel: ImageLoader.cardSize)
                            .frame(width: 196, height: 294)
                            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                    }
                }
                .offset(x: line == 1 ? -60 : 0)
            }
        }
        .frame(width: 1500, height: 608, alignment: .topLeading)
        .rotationEffect(.degrees(-7))
        .offset(x: 560, y: -190)
    }
}
