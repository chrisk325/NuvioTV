import SwiftUI
import NuvioShared

// The three Android home layouts (domain/model/HomeLayout: CLASSIC, GRID, MODERN).

/// Featured titles with auto-advance; left/right on the focused card changes the slide.
struct HeroCarousel: View {
    let items: [MetaPreview]
    var height: CGFloat = 620
    @State private var index = 0
    @State private var isFocused = false
    /// The current title's trailer is playing (the carousel waits for it to end).
    @State private var trailerShowing = false
    /// The hero is on screen (the trailer stops when it's scrolled away).
    @State private var onScreen = true

    var body: some View {
        if items.isEmpty {
            EmptyView()
        } else {
            let item = items[min(index, items.count - 1)]
            VStack(alignment: .leading, spacing: 16) {
                RouteButton(route: .detail(item)) {
                    // The backdrop fills (and overflows) the card, so it sits in an overlay of a
                    // fixed-size base; otherwise it grows the layout and pushes the info out of view.
                    Color.clear
                        .frame(maxWidth: .infinity)
                        .frame(height: height)
                        .overlay {
                            ZStack {
                                RemoteImage(url: item.backdropUrl ?? item.poster)
                                    .id(item.id)
                                    .transition(.opacity)
                                // Settings > Home > Hero trailers: plays over the artwork once ready;
                                // when it ends the carousel moves on.
                                HeroTrailer(item: onScreen ? item : nil, delay: 2,
                                            onFinished: { step(1) },
                                            onShowingChange: { trailerShowing = $0 })
                            }
                        }
                        .overlay {
                            ZStack {
                                LinearGradient(colors: [.black.opacity(0.85), .clear], startPoint: .leading, endPoint: .trailing)
                                LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .center, endPoint: .bottom)
                            }
                        }
                        .overlay(alignment: .bottomLeading) {
                            HeroInfo(item: item, maxWidth: 820, logoMaxHeight: 130, spacing: 14)
                                .padding(.horizontal, 50)
                                .padding(.bottom, 44)
                                .padding(.top, 30)
                        }
                        .clipped()
                    .background(FocusReporter { isFocused = true; TitleShelf.note(items) })
                }
                .buttonStyle(GlassCardStyle(cornerRadius: 36, scale: 1.015))
                .onMoveCommand { direction in
                    switch direction {
                    case .left: step(-1)
                    case .right: step(1)
                    default: break
                    }
                }
                HStack(spacing: 10) {
                    ForEach(0..<items.count, id: \.self) { i in
                        Capsule()
                            .fill(i == index ? Color.white : Color.white.opacity(0.3))
                            .frame(width: i == index ? 36 : 12, height: 8)
                    }
                }
                .glassBadge(vertical: 8)
                .padding(.leading, 20)
            }
            .padding(.horizontal, 60)
            .focusSection()
            .background(OnScreenReporter { onScreen = $0 })
            .animation(.easeInOut(duration: 0.4), value: index)
            // Next title every 8 s, counted from when each one appears; never while its trailer plays.
            .task(id: "\(items.map(\.id).joined())|\(index)|\(trailerShowing)") {
                guard !trailerShowing else { return }
                try? await Task.sleep(nanoseconds: 8_000_000_000)
                if !Task.isCancelled && !trailerShowing { step(1) }
            }
        }
    }

    private func step(_ delta: Int) {
        guard !items.isEmpty else { return }
        index = (index + delta + items.count) % items.count
    }
}

/// The Classic home hero's state, shared by its full-page artwork (behind everything) and its
/// info and focus block (in the scrolling page). Held in @State but not observed by the page, so a
/// slide change only redraws the hero, not every row.
@MainActor
final class ClassicHeroModel: ObservableObject {
    @Published var items: [MetaPreview] = []
    @Published var index = 0
    /// The current title's trailer is playing (the carousel waits for it to end).
    @Published var trailerShowing = false
    /// The hero block is on screen; scrolled away, the page shows the focused card's art instead.
    @Published var onScreen = true

    var current: MetaPreview? { items.isEmpty ? nil : items[min(index, items.count - 1)] }

    func step(_ delta: Int) {
        guard !items.isEmpty else { return }
        index = (index + delta + items.count) % items.count
    }
}

/// The Classic hero's artwork and trailer across the whole screen, under the tab bar, the hero's
/// text and the first rows. Fades out once the hero is scrolled away.
struct ClassicHeroBackdrop: View {
    @ObservedObject var model: ClassicHeroModel

    var body: some View {
        // A screen-sized base with the artwork and trailer as overlays: an artwork filling its frame
        // would otherwise size the stack past the screen, and the trailer would be stretched to it.
        GeometryReader { screen in
        Color.clear
            .frame(width: screen.size.width, height: screen.size.height)
            .overlay {
                if let item = model.current {
                    RemoteImage(url: item.backdropUrl ?? item.poster)
                        .id(item.id)
                        .transition(.opacity)
                }
            }
            .overlay {
                if let item = model.current {
                    HeroTrailer(item: model.onScreen ? item : nil, delay: 2,
                                onFinished: { model.step(1) },
                                onShowingChange: { model.trailerShowing = $0 })
                }
            }
            .overlay {
                // Dark on the left for the text, a light shade under the tab bar, and the bottom of
                // the screen dark enough for the rows: no edge anywhere.
                ZStack {
                    LinearGradient(stops: [
                        .init(color: .black.opacity(0.85), location: 0),
                        .init(color: .black.opacity(0.5), location: 0.38),
                        .init(color: .clear, location: 0.72)
                    ], startPoint: .leading, endPoint: .trailing)
                    LinearGradient(stops: [
                        .init(color: .black.opacity(0.4), location: 0),
                        .init(color: .clear, location: 0.18),
                        .init(color: .clear, location: 0.5),
                        .init(color: .black.opacity(0.75), location: 0.82),
                        .init(color: .black.opacity(0.92), location: 1)
                    ], startPoint: .top, endPoint: .bottom)
                }
            }
            .clipped()
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .opacity(model.onScreen && model.current != nil ? 1 : 0)
        .animation(.easeInOut(duration: 0.5), value: model.index)
        .animation(.easeInOut(duration: 0.45), value: model.onScreen)
    }
}

/// The Classic hero in the page: the featured title's logo, info, ratings and description over the
/// full-page artwork. Left / right changes the title; select opens it.
struct FullBleedHero: View {
    @ObservedObject var model: ClassicHeroModel

    /// From under the tab bar to just above the first row's title on a 1080p screen.
    private let height: CGFloat = 640

    var body: some View {
        if let item = model.current {
            RouteButton(route: .detail(item)) {
                VStack(alignment: .leading, spacing: 26) {
                    Spacer(minLength: 0)
                    // Updated in place, like the other heroes: the ratings follow the title (HeroRatings).
                    HeroInfo(item: item, maxWidth: 860, logoMaxHeight: 150, spacing: 16)
                        .fixedSize(horizontal: false, vertical: true)
                    HStack(spacing: 10) {
                        ForEach(0..<model.items.count, id: \.self) { i in
                            Capsule()
                                .fill(i == model.index ? Color.white : Color.white.opacity(0.35))
                                .frame(width: i == model.index ? 36 : 10, height: 8)
                        }
                    }
                    .glassBadge(vertical: 8)
                }
                .padding(.leading, 60)
                .padding(.bottom, 20)
                .frame(maxWidth: .infinity, alignment: .leading)
                .frame(height: height)
                .contentShape(Rectangle())
                .background(FocusReporter { TitleShelf.note(model.items) })
            }
            .buttonStyle(FullBleedHeroStyle())
            .onMoveCommand { direction in
                switch direction {
                case .left: model.step(-1)
                case .right: model.step(1)
                default: break
                }
            }
            .background(OnScreenReporter { model.onScreen = $0 })
            .animation(.easeInOut(duration: 0.5), value: model.index)
            // Next title every 8 s, counted from when each one appears; never while its trailer plays.
            .task(id: "\(model.items.map(\.id).joined())|\(model.index)|\(model.trailerShowing)") {
                guard !model.trailerShowing else { return }
                try? await Task.sleep(nanoseconds: 8_000_000_000)
                if !Task.isCancelled && !model.trailerShowing { model.step(1) }
            }
        }
    }
}

/// No card lift for the hero: focus puts a pane of glass behind its text.
private struct FullBleedHeroStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        HeroSurface(configuration: configuration)
    }

    private struct HeroSurface: View {
        let configuration: ButtonStyle.Configuration
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            configuration.label
                .opacity(isFocused ? 1 : 0.82)
                .background {
                    if isFocused {
                        Color.clear
                            .glassPanel(tint: .black.opacity(0.15))
                            .padding(.leading, 30)
                            .frame(maxWidth: 940)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                .scaleEffect(configuration.isPressed ? 0.99 : (isFocused ? 1.01 : 1), anchor: .bottomLeading)
                .animation(Motion.button(isFocused), value: isFocused)
                .modifier(CardWatcher(isPressed: configuration.isPressed))
        }
    }
}

/// Logo or title, info line and description for hero areas.
struct HeroInfo: View {
    let item: MetaPreview
    var maxWidth: CGFloat = 900
    var descriptionLines = 3
    var logoMaxHeight: CGFloat = 170
    var spacing: CGFloat = 18
    /// Rating logos under the info line (off where the caller shows them itself).
    var showRatings = true

    var body: some View {
        VStack(alignment: .leading, spacing: spacing) {
            if let logo = item.logo {
                RemoteImage(url: logo, contentMode: .fit)
                    .frame(maxWidth: 520, maxHeight: logoMaxHeight, alignment: .leading)
            } else {
                Text(item.name).font(.system(size: 56, weight: .bold)).lineLimit(2)
            }
            Text(infoLine).font(.callout).foregroundStyle(.secondary)
            if showRatings { HeroRatings(item: item) }
            if let description = item.description_, !description.isEmpty {
                Text(description).font(.callout).lineLimit(descriptionLines)
            }
        }
        .frame(maxWidth: maxWidth, alignment: .leading)
    }

    private var infoLine: String {
        var parts: [String] = []
        parts.append(item.apiType == "movie" ? "Movie" : "Series")
        if let year = item.releaseInfo, !year.isEmpty { parts.append(year) }
        // Ratings show as logos (MDBList, else the IMDb logo) in HeroRatings below, not as a star.
        if let runtime = item.runtime { parts.append(RuntimeText.pretty(runtime)) }
        if !item.genres.isEmpty { parts.append(item.genres.prefix(3).joined(separator: ", ")) }
        return parts.joined(separator: "  ·  ")
    }
}

/// Hero rating logos, loaded exactly as the details page loads them (the title's meta, its TMDB
/// details for the ids, then the ratings) and kept app-wide: a lookup that has started finishes
/// even when focus moves on, and a title already looked up shows its logos at once.
@MainActor
final class HeroRatingsStore: ObservableObject {
    static let shared = HeroRatingsStore()
    @Published private(set) var ratings: [String: [ExternalRating]] = [:]
    private var loading: Set<String> = []

    func load(_ preview: MetaPreview, core: NuvioCore) {
        let id = preview.id
        guard ratings[id] == nil, !loading.contains(id) else { return }
        guard core.settings.showMdbListRatings, core.settings.showMdbListOnHero else { return }
        loading.insert(id)
        Task { @MainActor in
            defer { loading.remove(id) }
            var result: [ExternalRating] = []
            // The details page's path: meta → TMDB details (ids) → ratings.
            if let meta = try? await core.meta(type: preview.apiType, id: id, sourceAddonBaseUrl: preview.sourceAddonBaseUrl) {
                let merged = try? await core.details(meta: meta)
                result = (try? await core.ratings(meta: merged?.meta ?? meta)) ?? []
            }
            if result.isEmpty {
                result = (try? await core.heroRatings(preview: preview)) ?? []
            }
            ratings[id] = result
        }
    }
}

/// Rating logos of a hero item (see HeroRatingsStore).
struct HeroRatings: View {
    @EnvironmentObject private var app: AppModel
    @ObservedObject private var store = HeroRatingsStore.shared
    let item: MetaPreview

    var body: some View {
        let ratings = store.ratings[item.id] ?? []
        Group {
            if !ratings.isEmpty {
                RatingsRow(ratings: ratings, iconHeight: 28)
                    .glassBadge(horizontal: 20, vertical: 9)
                    // Never squeezed out of a hero of fixed height.
                    .fixedSize(horizontal: false, vertical: true)
                    .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.25), value: ratings.count)
        .onAppear { store.load(item, core: app.core) }
        .onChange(of: item.id) { _, _ in store.load(item, core: app.core) }
    }
}

// MARK: - Classic

/// Hero carousel, Continue Watching and poster rows over a backdrop of the focused title
/// (Android ClassicHomeContent + ClassicFocusGradientBackdrop).
struct ClassicHomeView: View {
    @EnvironmentObject private var app: AppModel
    @EnvironmentObject private var feed: HomeFeed
    let slots: [CatalogSlot]
    /// Held in @State but not observed here: a focus move only redraws the backdrop, not
    /// every row of the (non-lazy) home stack.
    @State private var artwork = FocusedArtwork()
    @FocusState private var homeFocus: HomeFocus?
    @State private var lastContinueWatchingId: String?
    @State private var hero = ClassicHeroModel()

    var body: some View {
        let heroItems = app.settings.showHero ? feed.heroItems(slots, core: app.core) : []
        ZStack {
            FocusBackdrop(artwork: artwork)
            // The hero's artwork is the page's background while the hero is on screen.
            ClassicHeroBackdrop(model: hero)
            ScrollView(.vertical) {
                // Plain VStack: a LazyVStack unloads rows scrolled off screen, and tvOS then finds
                // nothing above on Up (first catalog → Continue Watching / hero).
                VStack(alignment: .leading, spacing: 30) {
                    if !heroItems.isEmpty {
                        FullBleedHero(model: hero)
                    }
                    if app.settings.showContinueWatching && !app.resumeItems.isEmpty {
                        ContinueWatchingRow(items: app.resumeItems, onFocus: setFocus, focus: $homeFocus,
                                            lastFocusedId: $lastContinueWatchingId)
                    }
                    if app.settings.showContinueWatching {
                        ForEach(app.rowsBelowContinueWatching) { row in
                            ContinueWatchingRow(title: row.title, items: row.items, onFocus: setFocus, focus: $homeFocus,
                                                lastFocusedId: $lastContinueWatchingId)
                        }
                    }
                    NuvioCollectionRows(pinned: true)
                    ForEach(app.serverLibraries, id: \.key) { ServerLibraryRow(library: $0, onFocus: setFocus) }
                    ForEach(slots, id: \.key) { slot in
                        CatalogRowView(slot: slot, onFocus: setFocus,
                                       onMoveUp: upToContinueWatching(from: slot))
                    }
                    NuvioCollectionRows(pinned: false)
                }
                .padding(.bottom, 40)
                .padding(.top, heroItems.isEmpty ? 40 : 0)
            }
        }
        .onAppear { syncHero(heroItems) }
        .onChange(of: heroItems.map(\.id)) { _, _ in syncHero(heroItems) }
    }

    private func syncHero(_ items: [MetaPreview]) {
        guard hero.items.map(\.id) != items.map(\.id) else { return }
        hero.items = items
        if hero.index >= items.count { hero.index = 0 }
        if items.isEmpty { hero.onScreen = false }
    }

    private func setFocus(_ item: MetaPreview) {
        let url = item.backdropUrl ?? item.poster
        if artwork.url != url { artwork.url = url }
    }

    private var showsContinueWatching: Bool {
        app.settings.showContinueWatching && !(app.resumeItems.isEmpty && app.rowsBelowContinueWatching.isEmpty)
    }

    /// The Continue Watching style row right above the catalogs: Next Up when shown, else Continue Watching.
    private var rowAboveCatalogs: [WatchProgress] {
        app.rowsBelowContinueWatching.last?.items ?? app.resumeItems
    }

    /// First catalog right under Continue Watching: Up goes there explicitly.
    private func upToContinueWatching(from slot: CatalogSlot) -> (() -> Void)? {
        // Rows in between (pinned collections, server libraries): the focus engine moves up itself.
        guard showsContinueWatching, app.serverLibraries.isEmpty, !app.nuvioCollections.contains(where: { $0.pinToTop }),
              slot.key == firstLoadedSlotKey else { return nil }
        return {
            let items = rowAboveCatalogs
            let id = items.first(where: { $0.videoId == lastContinueWatchingId })?.videoId ?? items.first?.videoId ?? ""
            homeFocus = .continueWatching(id)
        }
    }

    /// Empty or loading catalogs have no cards, so the first focusable row is the first with items.
    private var firstLoadedSlotKey: String? {
        slots.first { !feed.state($0).items.isEmpty }?.key
    }
}

/// The artwork URL of the focused Classic home card.
final class FocusedArtwork: ObservableObject {
    @Published var url: String?
}

/// Dimmed, blurred artwork of the focused title behind the rows. Waits until focus settles
/// (so scrolling quickly through a row doesn't load and crossfade every card's art) and shows
/// a small pre-blurred copy instead of blurring the whole screen live.
struct FocusBackdrop: View {
    @ObservedObject var artwork: FocusedArtwork
    @State private var image: UIImage?
    @State private var shownUrl: String?

    var body: some View {
        ZStack {
            Color.black
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: .fill)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .clipped()
                    .opacity(0.45)
                    .id(shownUrl)
                    .transition(.opacity)
            }
            LinearGradient(colors: [.black.opacity(0.2), .black.opacity(0.9)], startPoint: .top, endPoint: .bottom)
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .task(id: artwork.url) {
            guard let url = artwork.url, url != shownUrl else { return }
            try? await Task.sleep(nanoseconds: 350_000_000)
            guard !Task.isCancelled,
                  let blurred = await ImageLoader.shared.blurred(url),
                  !Task.isCancelled else { return }
            withAnimation(.easeInOut(duration: 0.45)) {
                image = blurred
                shownUrl = url
            }
        }
    }
}

// MARK: - Grid

/// Every catalog as a titled section of wrapping poster grids ending with "See all"
/// (Android GridHomeContent).
struct GridHomeView: View {
    @EnvironmentObject private var app: AppModel
    let slots: [CatalogSlot]
    @EnvironmentObject private var feed: HomeFeed

    var body: some View {
        ScrollView(.vertical) {
            // Plain VStack: a LazyVStack unloads rows scrolled off screen, and tvOS then finds
            // nothing above on Up (first catalog → Continue Watching / hero).
            VStack(alignment: .leading, spacing: 50) {
                if app.settings.showHero {
                    HeroCarousel(items: feed.heroItems(slots, core: app.core), height: 520)
                }
                if app.settings.showContinueWatching && !app.resumeItems.isEmpty {
                    ContinueWatchingRow(items: app.resumeItems)
                }
                if app.settings.showContinueWatching {
                    ForEach(app.rowsBelowContinueWatching) { row in
                        ContinueWatchingRow(title: row.title, items: row.items)
                    }
                }
                NuvioCollectionRows(pinned: true)
                ForEach(app.serverLibraries, id: \.key) { ServerLibraryRow(library: $0) }
                ForEach(slots, id: \.key) { slot in
                    GridSection(slot: slot)
                }
                NuvioCollectionRows(pinned: false)
            }
            .padding(.vertical, 40)
        }
    }
}

private struct GridSection: View {
    @EnvironmentObject private var app: AppModel
    @EnvironmentObject private var feed: HomeFeed
    let slot: CatalogSlot

    private var landscape: Bool { app.settings.modernLandscapePosters }
    private var columns: [GridItem] { PosterGrid.columns(landscape: landscape) }

    var body: some View {
        let state = feed.state(slot)
        Group {
            if !state.items.isEmpty {
                VStack(alignment: .leading, spacing: 20) {
                    Text(slot.titleFor(items: state.items)).font(.title3).bold().padding(.horizontal, 60)
                    LazyVGrid(columns: columns, alignment: .leading, spacing: 40) {
                        // Posters + "See all" fill two rows: 13 + 1 of seven portrait, 7 + 1 of four landscape.
                        ForEach(Array(state.items.prefix(landscape ? 7 : 13).enumerated()), id: \.offset) { _, item in
                            PosterCard(item: item, shelf: state.items)
                        }
                        RouteButton(route: .catalog(slot)) {
                            VStack(spacing: 12) {
                                Image(systemName: "square.grid.2x2").font(.largeTitle)
                                Text("See all").font(.headline)
                            }
                            .frame(width: landscape ? PosterGrid.landscapeWidth : PosterGrid.portraitWidth,
                                   height: landscape ? PosterGrid.landscapeWidth * 9 / 16 : 326)
                        }
                        .buttonStyle(GlassCardStyle(filled: true))
                    }
                    .padding(.horizontal, 60)
                }
                .focusSection()
            } else if !state.loaded {
                GlassSpinner().padding(60)
            }
        }
        .task(id: slot.key) { await feed.ensureLoaded(slot, core: app.core) }
    }
}

// MARK: - Modern

/// Large hero that follows focus, with poster rows below (landscape cards when Landscape
/// posters is on, which applies to every layout).
struct ModernHomeView: View {
    @EnvironmentObject private var app: AppModel
    @EnvironmentObject private var feed: HomeFeed
    let slots: [CatalogSlot]
    @State private var focused: MetaPreview?
    @State private var pending: MetaPreview?
    @State private var debounce: Task<Void, Never>?
    @FocusState private var homeFocus: HomeFocus?
    @State private var lastContinueWatchingId: String?

    var body: some View {
        let hero = focused ?? feed.heroItems(slots, core: app.core).first
        ZStack(alignment: .topLeading) {
            // Full-screen artwork of the focused title.
            FullScreenBackdrop(url: hero?.backdropUrl, animated: false) {
                // Settings > Home > Hero trailers: the focused title's trailer over its artwork, once
                // focus has rested on it for 3 s (fewer lookups while browsing).
                HeroTrailer(item: hero, delay: 3)
                LinearGradient(colors: [.black.opacity(0.9), .black.opacity(0.2), .clear],
                               startPoint: .leading, endPoint: .trailing)
                LinearGradient(colors: [.clear, .black.opacity(0.65), .black],
                               startPoint: .top, endPoint: .bottom)
            }

            VStack(alignment: .leading, spacing: 0) {
                if let hero {
                    VStack(alignment: .leading, spacing: 6) {
                        // Focusable hero: opens the title; left / right flick through the featured titles.
                        RouteButton(route: .detail(hero)) {
                            // Compact so the poster rows get more of the screen.
                            HeroInfo(item: hero, maxWidth: 820, descriptionLines: 2, logoMaxHeight: 90, spacing: 10)
                                .padding(.horizontal, 30)
                                .padding(.vertical, 10)
                                .frame(maxWidth: 900, alignment: .leading)
                                .background(FocusReporter { TitleShelf.note(feed.heroItems(slots, core: app.core)) })
                        }
                        .buttonStyle(ModernHeroStyle())
                        .focused($homeFocus, equals: .hero)
                        .onMoveCommand { direction in
                            switch direction {
                            case .left: stepHero(-1, from: hero)
                            case .right: stepHero(1, from: hero)
                            default: break
                            }
                        }
                    }
                    .padding(.horizontal, 50)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .frame(height: 290, alignment: .topLeading)
                    .focusSection()
                }
                ScrollViewReader { proxy in
                ScrollView(.vertical) {
                    // Plain VStack: a LazyVStack unloads rows scrolled off screen, and tvOS then finds
                    // nothing above on Up (first catalog → Continue Watching / hero).
                    VStack(alignment: .leading, spacing: 24) {
                        Color.clear.frame(height: 0).id(Self.topAnchor)
                        if app.settings.showContinueWatching && !app.resumeItems.isEmpty {
                            ContinueWatchingRow(
                                items: app.resumeItems,
                                onFocus: { item in
                                    setFocus(item)
                                    // Back on the top row: rows return to the top, right under the hero.
                                    withAnimation(Motion.scroll) { proxy.scrollTo(Self.topAnchor, anchor: .top) }
                                },
                                focus: $homeFocus,
                                lastFocusedId: $lastContinueWatchingId,
                                onMoveUp: { homeFocus = .hero }
                            )
                        }
                        if app.settings.showContinueWatching {
                            ForEach(app.rowsBelowContinueWatching) { row in
                                ContinueWatchingRow(
                                    title: row.title,
                                    items: row.items,
                                    onFocus: setFocus,
                                    focus: $homeFocus,
                                    lastFocusedId: $lastContinueWatchingId,
                                    // Top row when nothing is in progress: Up goes to the hero.
                                    onMoveUp: moveUp(from: row)
                                )
                            }
                        }
                        NuvioCollectionRows(pinned: true)
                        ForEach(app.serverLibraries, id: \.key) { ServerLibraryRow(library: $0, onFocus: setFocus) }
                        ForEach(slots, id: \.key) { slot in
                            CatalogRowView(slot: slot, landscape: app.settings.modernLandscapePosters, onFocus: setFocus,
                                           onMoveUp: upToContinueWatching(from: slot))
                        }
                        NuvioCollectionRows(pinned: false)
                    }
                    .padding(.top, 30)
                    .padding(.bottom, 60)
                }
                // Rows fade out under the hero instead of being cut at a hard line.
                .mask {
                    VStack(spacing: 0) {
                        LinearGradient(colors: [.clear, .black], startPoint: .top, endPoint: .bottom)
                            .frame(height: 70)
                        Color.black
                    }
                }
                }
            }
            // Hero sits higher, closer to the top bar (with a little gap), so the rows get more
            // of the screen.
            .padding(.top, -35)
        }
    }

    private var showsContinueWatching: Bool {
        app.settings.showContinueWatching && !(app.resumeItems.isEmpty && app.rowsBelowContinueWatching.isEmpty)
    }

    /// The Continue Watching style row right above the catalogs: Next Up when shown, else Continue Watching.
    private var rowAboveCatalogs: [WatchProgress] {
        app.rowsBelowContinueWatching.last?.items ?? app.resumeItems
    }

    /// First catalog: Up goes to Continue Watching, or to the hero when there is none.
    private func upToContinueWatching(from slot: CatalogSlot) -> (() -> Void)? {
        guard app.serverLibraries.isEmpty, !app.nuvioCollections.contains(where: { $0.pinToTop }),
              slot.key == slots.first(where: { !feed.state($0).items.isEmpty })?.key
        else { return nil }
        guard showsContinueWatching else { return { homeFocus = .hero } }
        return {
            let items = rowAboveCatalogs
            let id = items.first(where: { $0.videoId == lastContinueWatchingId })?.videoId ?? items.first?.videoId ?? ""
            homeFocus = .continueWatching(id)
        }
    }

    /// Next Up / Upcoming as the top row (nothing in progress, first of the two): Up goes to the hero.
    private func moveUp(from row: AppModel.ProgressRow) -> (() -> Void)? {
        guard app.resumeItems.isEmpty, app.rowsBelowContinueWatching.first?.id == row.id else { return nil }
        return { homeFocus = .hero }
    }

    private static let topAnchor = "modern.top"

    /// Left / right on the focused hero: previous / next featured title.
    private func stepHero(_ offset: Int, from current: MetaPreview) {
        let items = feed.heroItems(slots, core: app.core)
        guard !items.isEmpty else { return }
        let index = items.firstIndex { $0.id == current.id } ?? -1
        let next = items[((index + offset) % items.count + items.count) % items.count]
        debounce?.cancel()
        focused = next
    }

    /// Debounced like Android (MODERN_HERO_FOCUS_DEBOUNCE_MS = 450) so fast scrolling doesn't flicker.
    private func setFocus(_ item: MetaPreview) {
        pending = item
        debounce?.cancel()
        debounce = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 450_000_000)
            guard !Task.isCancelled, let pending else { return }
            focused = pending
        }
    }
}

/// Modern hero when focused: a pane of glass behind the title info (no rim, no animation).
struct ModernHeroStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        Panel(configuration: configuration)
    }

    private struct Panel: View {
        let configuration: ButtonStyle.Configuration
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            configuration.label
                .background {
                    if isFocused { Color.clear.glassPanel(cornerRadius: 28) }
                }
                .opacity(configuration.isPressed ? 0.85 : 1)
                .modifier(CardWatcher(isPressed: configuration.isPressed))
        }
    }
}
