import SwiftUI
import NuvioShared

/// Loaded catalog rows shared by the Home layouts (Android HomeViewModel's catalog state).
@MainActor
final class HomeFeed: ObservableObject {
    struct RowState {
        var row: CatalogRow?
        var items: [MetaPreview] = []
        var nextSkip: Int32 = 0
        var hasMore = false
        var loaded = false
        var loading = false
    }

    @Published private(set) var rows: [String: RowState] = [:]

    func state(_ slot: CatalogSlot) -> RowState { rows[slot.key] ?? RowState() }

    func ensureLoaded(_ slot: CatalogSlot, core: NuvioCore) async {
        guard rows[slot.key]?.loaded != true, rows[slot.key]?.loading != true else { return }
        await load(slot, skip: 0, core: core)
    }

    func loadMore(_ slot: CatalogSlot, core: NuvioCore) async {
        let current = state(slot)
        guard current.hasMore, !current.loading else { return }
        await load(slot, skip: current.nextSkip, core: core)
    }

    /** Loads the first rows up front so the hero has items. */
    func preload(_ slots: [CatalogSlot], core: NuvioCore) async {
        for slot in slots.prefix(4) { await ensureLoaded(slot, core: core) }
    }

    func heroItems(_ slots: [CatalogSlot], core: NuvioCore) -> [MetaPreview] {
        let loadedRows = slots.compactMap { rows[$0.key]?.row }
        return core.heroItems(rows: loadedRows, limit: 10)
    }

    private func load(_ slot: CatalogSlot, skip: Int32, core: NuvioCore) async {
        var current = state(slot)
        current.loading = true
        rows[slot.key] = current
        do {
            let row = try await core.loadCatalog(slot: slot, skip: skip)
            let known = Set(current.items.map(\.id))
            current.items += row.items.filter { !known.contains($0.id) }
            current.hasMore = row.hasMore && !row.items.isEmpty
            current.nextSkip = row.nextSkip
            if current.row == nil { current.row = row }
        } catch {
            current.hasMore = false
        }
        current.loaded = true
        current.loading = false
        rows[slot.key] = current
    }
}

struct HomeView: View {
    @EnvironmentObject private var app: AppModel
    @StateObject private var feed = HomeFeed()

    var body: some View {
        let slots = app.homeSlots
        Group {
            if slots.isEmpty && app.serverLibraries.isEmpty && app.nuvioCollections.isEmpty {
                // Works with add-ons, a Jellyfin / Emby server, or both: only wait while either
                // is still loading (no add-ons installed is not "loading").
                if app.isRefreshingAddons || !app.hasLoadedAddons || app.isLoadingServerLibraries {
                    LoadingView(label: "Loading…")
                } else {
                    MessageView(
                        title: "Nothing to show yet",
                        message: "Install an add-on with catalogs in the Add-ons tab, or add a Jellyfin / Emby server in Settings ▸ Media servers.",
                        systemImage: "square.grid.2x2"
                    )
                }
            } else {
                switch app.settings.homeLayout {
                case AppSettings.companion.LAYOUT_CLASSIC:
                    ClassicHomeView(slots: slots)
                case AppSettings.companion.LAYOUT_GRID:
                    GridHomeView(slots: slots)
                case AppSettings.companion.LAYOUT_MODERN:
                    ModernHomeView(slots: slots)
                default:
                    CinemaHomeView(slots: slots)
                }
            }
        }
        .environmentObject(feed)
        .task(id: slots.map(\.key).joined(separator: "|")) { await feed.preload(slots, core: app.core) }
    }
}

/// One home catalog as a poster row; loads when scrolled into view and pages at the end.
struct CatalogRowView: View {
    @EnvironmentObject private var app: AppModel
    @EnvironmentObject private var feed: HomeFeed
    let slot: CatalogSlot
    var landscape = false
    var onFocus: ((MetaPreview) -> Void)? = nil
    /// Up on a card of this row (the first catalog jumps to Continue Watching).
    var onMoveUp: (() -> Void)? = nil

    var body: some View {
        let state = feed.state(slot)
        Group {
            if !state.items.isEmpty {
                MetaRowView(
                    title: slot.titleFor(items: state.items),
                    items: state.items,
                    seeAll: .catalog(slot),
                    landscape: landscape,
                    onFocus: onFocus,
                    onReachEnd: { Task { await feed.loadMore(slot, core: app.core) } },
                    onMoveUp: onMoveUp
                )
            } else if !state.loaded {
                VStack(alignment: .leading) {
                    Text(slot.title).font(.headline).padding(.horizontal, 60)
                    GlassSpinner().padding(60)
                }
            }
            // Empty or failed rows collapse, as on Android.
        }
        .task(id: slot.key) { await feed.ensureLoaded(slot, core: app.core) }
    }
}

/// "Airs today", "Airs tomorrow", "Airs in 3 days", "Airs 12 Dec" (Android cw_airs_*).
enum AirDate {
    /// Episodes air, movies come out.
    static func label(_ progress: WatchProgress, _ epochMs: Int64) -> String {
        let verb = progress.episode == nil ? "Out" : "Airs"
        let date = Date(timeIntervalSince1970: TimeInterval(epochMs) / 1000)
        let calendar = Calendar.current
        if calendar.isDateInToday(date) { return "\(verb) today" }
        if calendar.isDateInTomorrow(date) { return "\(verb) tomorrow" }
        let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: Date()),
                                           to: calendar.startOfDay(for: date)).day ?? 0
        if days > 1 && days < 7 { return "\(verb) in \(days) days" }
        let formatter = DateFormatter()
        formatter.setLocalizedDateFormatFromTemplate(
            calendar.isDate(date, equalTo: Date(), toGranularity: .year) ? "d MMM" : "d MMM yyyy")
        return "\(verb) \(formatter.string(from: date))"
    }
}

/// Focus anchors on Home: rows below send focus here explicitly on Up.
enum HomeFocus: Hashable {
    /// One per Continue Watching card (by video id), always attached, so focus never rebuilds a card.
    case continueWatching(String)
    /// The Modern layout's hero (info of the focused / featured title).
    case hero
}

struct ContinueWatchingRow: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.openRoute) private var openRoute
    var title = "Continue Watching"
    let items: [WatchProgress]
    var onFocus: ((MetaPreview) -> Void)? = nil
    /// Each card carries `.continueWatching(videoId)`; Up from the first catalog targets the last one focused.
    var focus: FocusState<HomeFocus?>.Binding? = nil
    /// The card last focused here, kept by the layout so Up from the first catalog returns to it.
    var lastFocusedId: Binding<String?>? = nil
    /// Up on any card (Modern: goes to the hero).
    var onMoveUp: (() -> Void)? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(title).font(.headline).padding(.horizontal, 60)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 40) {
                    ForEach(items, id: \.videoId) { progress in
                        VStack(alignment: .leading, spacing: 28) { // room for the focused card's lift
                            RouteButton(route: Self.route(for: progress, app)) {
                                ZStack(alignment: .bottom) {
                                    ContinueWatchingArtwork(progress: progress)
                                    if progress.fraction > 0 {
                                        GlassProgressBar(fraction: progress.fraction)
                                            .padding(.horizontal, 16)
                                            .padding(.bottom, 14)
                                    }
                                }
                                .frame(width: 400, height: 225)
                                .clipped()
                                .background(FocusReporter {
                                    if lastFocusedId?.wrappedValue != progress.videoId {
                                        lastFocusedId?.wrappedValue = progress.videoId
                                    }
                                    guard let onFocus else { return }
                                    // Hero follows at once with the card's own title / artwork, then
                                    // gets the full preview (logo, description, ratings) when loaded.
                                    onFocus(app.core.previewFor(progress: progress))
                                    Task { @MainActor in
                                        let full = await app.continueWatchingPreview(progress)
                                        if lastFocusedId?.wrappedValue == nil || lastFocusedId?.wrappedValue == progress.videoId {
                                            onFocus(full)
                                        }
                                    }
                                })
                            }
                            .buttonStyle(GlassCardStyle())
                            .homeFocus(focus, .continueWatching(progress.videoId))
                            .onMoveUp(onMoveUp)
                            .holdMenu(progress.name) { Self.menu(for: progress, app, openRoute) }
                            Text(subtitle(progress))
                                .font(.caption)
                                .lineLimit(1)
                                .frame(width: 400, alignment: .leading)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                .padding(.horizontal, 60)
                .padding(.vertical, 30)
            }
        }
        .focusSection()
    }

    @MainActor
    static func menu(for progress: WatchProgress, _ app: AppModel, _ openRoute: RouteOpener) -> [HoldMenuItem] {
        let preview = app.core.previewFor(progress: progress)
        var items = HoldMenuItem.opening(preview, details: detailsRoute(for: progress, app), openRoute)
        items.append(.library(preview, app))
        // Not before it airs (as on Android).
        if app.core.isUpcoming(progress: progress) {
            items.append(HoldMenuItem(title: "Hide from Upcoming", icon: "xmark.circle", startsGroup: true) {
                app.core.hideUpcoming(progress: progress)
            })
            return items
        }
        items.append(HoldMenuItem(title: "Mark as watched", icon: "eye") { app.core.markProgressWatched(progress: progress) })
        items.append(.removeProgress(progress.contentId, app))
        return items
    }

    /// What Select on a card opens. Nothing to look for before a title is out.
    @MainActor
    static func route(for progress: WatchProgress, _ app: AppModel) -> Route {
        guard app.settings.autoFetchResume, !app.core.isUpcoming(progress: progress) else { return detailsRoute(for: progress, app) }
        let isEpisode = progress.season != nil || progress.episode != nil
        return .detailFetch(app.core.previewFor(progress: progress), isEpisode ? episode(progress) : nil)
    }

    /// Episodes open the details page on that episode; movies on the details page.
    @MainActor
    private static func detailsRoute(for progress: WatchProgress, _ app: AppModel) -> Route {
        let preview = app.core.previewFor(progress: progress)
        guard progress.season != nil || progress.episode != nil else { return .detail(preview) }
        return .detailEpisode(preview, episode(progress))
    }

    private static func episode(_ progress: WatchProgress) -> EpisodeTarget {
        EpisodeTarget(videoId: progress.videoId, season: progress.season?.int32Value, episode: progress.episode?.int32Value)
    }

    private func subtitle(_ p: WatchProgress) -> String {
        // Unaired: when it airs instead of "Next:".
        let upcoming = app.core.isUpcoming(progress: p)
        // Up next (from Simkl's Watching list): the episode to start, not one to resume.
        let prefix = app.core.isUpNext(progress: p) && !upcoming ? "Next: " : ""
        var text = p.name
        if let s = p.season?.int32Value, let e = p.episode?.int32Value {
            text = "\(p.name) · \(prefix)S\(s) E\(e)"
        } else if let e = p.episode?.int32Value {
            text = "\(p.name) · \(prefix)E\(e)"
        }
        if upcoming, let ms = p.releasedAtMs?.int64Value { text += " · " + AirDate.label(p, ms) }
        return text
    }
}

/// "See all" grid for a single catalog, with paging.
struct CatalogGridView: View {
    @EnvironmentObject private var app: AppModel
    let slot: CatalogSlot

    @State private var items: [MetaPreview] = []
    @State private var nextSkip: Int32 = 0
    @State private var hasMore = true
    @State private var isLoading = false
    @State private var error: String?
    @State private var genre = ""

    private var columns: [GridItem] { PosterGrid.columns(landscape: app.settings.modernLandscapePosters) }

    var body: some View {
        ScrollView {
            // The title is part of the scrolling content: a navigationTitle stays pinned on tvOS
            // and the grid slid over it.
            Text(slot.titleFor(items: items))
                .font(.title2.weight(.semibold))
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 60)
                .padding(.top, 20)
            let genres = app.core.genres(slot: slot)
            if !genres.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 20) {
                        ForEach([""] + genres, id: \.self) { option in
                            Button(option.isEmpty ? "All" : option) { select(genre: option) }
                                .buttonStyle(SeasonTabStyle(isSelected: option == genre))
                        }
                    }
                    .padding(.horizontal, 60)
                    .padding(.vertical, 20)
                }
                .focusSection()
            }
            if let error, items.isEmpty {
                MessageView(title: "Couldn't load catalog", message: error)
            }
            LazyVGrid(columns: columns, spacing: 50) {
                ForEach(Array(items.enumerated()), id: \.offset) { index, item in
                    PosterCard(item: item, shelf: items)
                        .onAppear {
                            if index >= items.count - 7 { Task { await loadMore() } }
                        }
                }
            }
            .padding(60)
            if isLoading { GlassSpinner().padding() }
        }
        .task { if items.isEmpty { await loadMore() } }
    }

    private func select(genre option: String) {
        guard option != genre else { return }
        genre = option
        items = []
        nextSkip = 0
        hasMore = true
        error = nil
        Task { await loadMore() }
    }

    @MainActor
    private func loadMore() async {
        guard hasMore, !isLoading else { return }
        isLoading = true
        defer { isLoading = false }
        do {
            let row = try await app.core.loadCatalogFiltered(slot: slot, skip: nextSkip, genre: genre)
            let known = Set(items.map(\.id))
            let fresh = row.items.filter { !known.contains($0.id) }
            items += fresh
            hasMore = row.hasMore && !fresh.isEmpty
            nextSkip = row.nextSkip
        } catch {
            self.error = error.localizedDescription
            hasMore = false
        }
    }
}

extension View {
    /// Binds `.focused` to a Home anchor only when a binding is given and the condition holds.
    @ViewBuilder
    func homeFocus(_ binding: FocusState<HomeFocus?>.Binding?, _ value: HomeFocus, when condition: Bool = true) -> some View {
        if let binding, condition {
            self.focused(binding, equals: value)
        } else {
            self
        }
    }
}

/// Continue Watching card art: the episode's still for series (saved with the progress or looked
/// up once in the show's meta), the show's backdrop / poster for movies or while it loads.
struct ContinueWatchingArtwork: View {
    @EnvironmentObject private var app: AppModel
    let progress: WatchProgress
    @State private var episodeThumb: String?

    private var isEpisode: Bool { progress.season != nil || progress.episode != nil }

    var body: some View {
        RemoteImage(url: episodeThumb ?? progress.thumbnail ?? progress.background ?? progress.poster,
                     maxPixel: ImageLoader.wideCardSize)
            .task(id: progress.videoId) {
                guard isEpisode, progress.thumbnail == nil else { return }
                if let thumb = try? await app.core.episodeThumbnail(progress: progress), !Task.isCancelled {
                    episodeThumb = thumb
                }
            }
    }
}
