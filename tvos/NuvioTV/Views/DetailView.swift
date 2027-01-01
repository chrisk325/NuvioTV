import AVFoundation
import SwiftUI
import NuvioShared

/// The rows under the hero, in the Android app's order (Cinema style).
enum DetailRow: Hashable {
    case episodes, trailers, related, collection, people, watch, comments, about
}

/// Focus anchors on the details page. Moving up out of a horizontal row nested in the vertical
/// scroll often finds nothing on tvOS when the target is off screen, so the rows send focus to
/// these explicitly.
enum DetailFocus: Hashable {
    case play, page, sound
    /// One per episode card (stable: every card always carries its own value).
    case episode(String)
    /// A card of one of the other rows, by its position.
    case item(DetailRow, Int)

    /// Position of the buttons above a row's cards.
    static let controls = -1
}

/// A focus binding with the value a card answers to.
struct DetailAnchor {
    let binding: FocusState<DetailFocus?>.Binding
    let value: DetailFocus
}

/// The card last focused in each row, so Up from the row below returns to it. A plain class: a
/// focus move must not redraw the page.
final class DetailFocusMemory {
    var index: [DetailRow: Int] = [:]
}

extension View {
    @ViewBuilder
    func detailAnchor(_ anchor: DetailAnchor?) -> some View {
        if let anchor {
            self.focused(anchor.binding, equals: anchor.value)
        } else {
            self
        }
    }

    /// Runs [action] when the user presses Down on this (focused) view.
    func onMoveDown(_ action: @escaping () -> Void) -> some View {
        onMoveCommand { direction in
            if direction == .down { action() }
        }
    }

    /// Runs [action] when the user presses Up on this view. Put it on the focusable control
    /// itself; a container never receives the press. The action runs a moment after the press:
    /// a focus change made while tvOS is still handling the same move is discarded.
    @ViewBuilder
    func onMoveUp(_ action: (() -> Void)?) -> some View {
        if let action {
            self.onMoveCommand { direction in
                guard direction == .up else { return }
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { action() }
            }
        } else {
            self
        }
    }
}

/// Measurements of the Android app's Cinema details page (its dp are two points here).
private enum DetailSize {
    static let side: CGFloat = 80
    static let gap: CGFloat = 40
    /// How much of the first row shows under the hero.
    static let peek: CGFloat = 100
    static let buttonsBottom: CGFloat = 63
    static let button: CGFloat = 88
    static let textWidth: CGFloat = 1240
    static let poster: CGFloat = 260
    static let person: CGFloat = 260
}

/// One title's page inside DetailView: everything over the artwork.
struct DetailPage: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.openRoute) private var openRoute
    @Environment(\.scenePhase) private var scenePhase
    let preview: MetaPreview
    /// Continue Watching: open on this episode (its season, its card focused on the lower screen).
    var initialEpisode: EpisodeTarget? = nil
    /// The page is a card between its neighbours.
    let isFramed: Bool
    /// The loaded title's artwork, drawn by DetailView.
    @Binding var artwork: String?
    /// The trailer while it shows, drawn by DetailView in place of the artwork.
    @Binding var trailerPicture: AVPlayer?
    let onWiden: () -> Void
    /// Back to a card; nil when the page didn't open as one.
    let onNarrow: (() -> Void)?
    let onPage: (Int) -> Void
    /// Leaves the details (the page shrinks back onto its card).
    let onClose: () -> Void
    /// Goes on to the sources of what Play starts as soon as the title is known.
    var playsOnLoad = false
    /// Looks for the streams of [initialEpisode] (else what Play starts) while Play shows it is
    /// loading, then opens them.
    var fetchesOnLoad = false

    @State private var meta: Meta?
    /// Episode card the episode row scrolls to (lazy rows only build cards near the visible ones).
    @State private var scrollToEpisode: String?
    @State private var error: String?
    /// The search for streams Play is waiting for.
    @State private var fetch: StreamLoad?
    @State private var selectedSeason: Int32 = 1
    @State private var details: DetailContent?
    @State private var ratings: [ExternalRating] = []
    @State private var upcoming: UpcomingEpisode?
    @State private var trailer: PlaybackRequest?
    @State private var isLoadingTrailer = false
    /// No playable trailer came back (none found, or the trailer service didn't answer).
    @State private var trailerFailed = false
    @FocusState private var focus: DetailFocus?
    @State private var memory = DetailFocusMemory()
    /// Where Play is: the streams page comes out of it, also while the card itself has focus.
    @State private var playPlace = ViewPlace()
    /// The episode card last focused; Up from the rows below returns to it.
    @State private var lastEpisodeId: String?
    /// Two screens: the hero (info + buttons over sharp artwork), and below it the rows over
    /// blurred artwork. The title glides between the two.
    @State private var showLower = false
    @Namespace private var logoSpace
    /// Episode whose full description is shown.
    @State private var episodeInfo: Video?
    /// The whole synopsis; holds where focus goes back to.
    @State private var popupReturn: DetailFocus?
    /// MDBList "Lists" picker (signed in to MDBList).
    @State private var showMdbLists = false
    @StateObject private var theme = ThemeMusicPlayer()
    /// The trailer that starts by itself (Settings > Home > Auto-play trailers).
    @StateObject private var previewTrailer = HeroTrailerModel()
    @StateObject private var comments = CommentsModel()
    /// Position of the comment being read.
    @State private var openComment: Int?
    @FocusState private var catcherFocused: Bool

    private var hasOverlay: Bool { episodeInfo != nil || popupReturn != nil || openComment != nil }

    var body: some View {
        presented
            // Menu closes what is open, then goes from the rows to the hero, to the card, then back.
            .onExitCommand {
                if episodeInfo != nil {
                    closeEpisodeInfo()
                } else if popupReturn != nil {
                    closePopup()
                } else if openComment != nil {
                    closeComment()
                } else if showLower {
                    goToHero()
                } else if !isFramed, let onNarrow {
                    onNarrow()
                } else {
                    onClose()
                }
            }
            .task(id: preview.id) { await load() }
            // Once the title has an id Trakt knows (TMDB can add it), its comments.
            .task(id: meta.map { showsComments($0) } ?? false) {
                guard let meta, showsComments(meta), !comments.hasStarted else { return }
                await comments.load(meta, episode: nil, core: app.core)
            }
            // The card opened out, or loading ended with it open: the page's own buttons take over.
            .onChange(of: hasCatcher) { _, caught in
                guard !caught, !showLower, !hasOverlay, error == nil else { return }
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) { if !showLower { focus = .play } }
            }
            .modifier(DetailSound(theme: theme, trailer: previewTrailer, wantsTrailer: wantsTrailer,
                                  isPaused: showLower, isWatching: trailer != nil, picture: $trailerPicture,
                                  play: { await runTrailer() }))
            // The sound button leaves with the trailer.
            .onChange(of: previewTrailer.isShowing) { _, showing in
                if !showing, focus == .sound { focus = .play }
            }
            // Went on to look at the rows, or left: the streams don't open by themselves any more.
            .onChange(of: showLower) { _, isLower in if isLower { cancelFetch() } }
            .onDisappear { cancelFetch() }
    }

    private func hasTrailer(_ meta: Meta) -> Bool {
        app.core.hasTrailerApi && (!meta.trailerYtIds.isEmpty || !(details?.trailers.isEmpty ?? true))
    }

    /// The trailer starts by itself, unless it is being watched full screen.
    private var wantsTrailer: Bool {
        guard let meta, app.settings.detailTrailers else { return false }
        return hasTrailer(meta) && trailer == nil && scenePhase != .background
    }

    private func runTrailer() async {
        guard let meta, !previewTrailer.isDone else { return }
        let core = app.core
        await previewTrailer.run(core: core, delay: 3) {
            let keys = details?.trailers.map(\.key) ?? []
            return (try? await core.trailerUrl(meta: meta, tmdbKeys: keys)) ?? nil
        }
    }

    /// The page with what it opens over itself.
    private var presented: some View {
        page
            .alert("Trailer unavailable", isPresented: $trailerFailed) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("No playable trailer was found for this title, or the trailer service didn't answer. Try again in a moment.")
            }
            .fullScreenCover(item: $trailer) { request in
                PlayerContainer(request: request).environmentObject(app)
            }
            .sheet(isPresented: $showMdbLists) {
                if let meta {
                    MdbListMembershipSheet(meta: meta) { showMdbLists = false }
                }
            }
    }

    private var page: some View {
        ZStack {
            Group {
                if let meta {
                    content(meta).transition(.opacity)
                } else if let error {
                    // A focusable button keeps focus out of the tab bar, so Menu goes back.
                    VStack(spacing: 30) {
                        MessageView(title: "Couldn't load details", message: error)
                            .frame(maxHeight: 500)
                        Button("Back", action: onClose)
                            .onMoveCommand { moveFramed($0) }
                    }
                } else {
                    DetailPlaceholder(isFramed: isFramed).transition(.opacity)
                }
            }
            if hasCatcher { catcher }
        }
    }

    /// While the page is a card (or still loading) one invisible button holds focus: nothing on
    /// the card looks selected, and Left / Right move to the titles beside it.
    private var hasCatcher: Bool { error == nil && !hasOverlay && !showLower && (isFramed || meta == nil) }

    private var catcher: some View {
        Button {
            guard let meta, let action = playTarget(meta) else { return onWiden() }
            openStreams(action.target, widens: true)
        } label: {
            Color.clear.frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .buttonStyle(InvisibleButtonStyle())
        .focused($catcherFocused)
        .onMoveCommand { moveFramed($0) }
        .ignoresSafeArea()
        .accessibilityLabel(meta.flatMap { playTarget($0)?.label } ?? preview.name)
        .onAppear { DispatchQueue.main.async { catcherFocused = true } }
    }

    private func moveFramed(_ direction: MoveCommandDirection) {
        switch direction {
        case .left: onPage(-1)
        case .right: onPage(1)
        case .down: onWiden()
        default: break
        }
    }

    // MARK: Loading

    @MainActor
    private func load() async {
        guard meta == nil else { return }
        do {
            let loaded = try await app.core.meta(
                type: preview.apiType,
                id: preview.id,
                sourceAddonBaseUrl: preview.sourceAddonBaseUrl
            )
            // Slid on to another title meanwhile (or the page was left).
            if Task.isCancelled { return }
            let seasons = loaded.seasons().map { $0.int32Value }
            let target = initialEpisode.flatMap { matchEpisode($0, in: loaded) }
            if let season = target?.season?.int32Value, seasons.contains(season) {
                selectedSeason = season
            } else if let season = nextUp(loaded)?.video.season?.int32Value, seasons.contains(season) {
                // The season of the episode Play suggests (progress here, or watched marks from Jellyfin etc.).
                selectedSeason = season
            } else {
                selectedSeason = seasons.first ?? 1
            }
            upcoming = UpcomingEpisode.find(in: loaded, provided: nil)
            // The placeholder gives way to the words.
            withAnimation(Motion.fade) { meta = loaded }
            artwork = loaded.backdropUrl
            StreamsBackdrop.prepare(loaded.backdropUrl)
            if let target {
                // Straight to the episodes screen with that episode's card focused.
                lastEpisodeId = target.id
                scrollToEpisode = target.id
                if !fetchesOnLoad {
                    showLower = true
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) { focus = .episode(target.id) }
                }
            }
            if playsOnLoad, let action = playTarget(loaded) {
                // Once the page has grown, and its Play button is there.
                CardExpand.shared.afterMotion {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { openStreams(action.target, widens: true) }
                }
            } else {
                theme.start(loaded, core: app.core)
            }
            if fetchesOnLoad, let wanted = target.map({ StreamTarget(meta: loaded, video: $0) }) ?? playTarget(loaded)?.target {
                startFetch(wanted)
            }
            // Add-on meta shows immediately; the merged version (TMDB groups that are enabled,
            // add-on data for the rest) replaces it when ready. Kotlin suspend calls stay on the
            // main thread, so no `async let`.
            if let merged = try? await app.core.details(meta: loaded) {
                upcoming = UpcomingEpisode.find(in: merged.meta, provided: merged.nextEpisode)
                details = merged
                meta = merged.meta
                if !Task.isCancelled { withAnimation(.easeInOut(duration: 0.4)) { artwork = merged.meta.backdropUrl } }
                StreamsBackdrop.prepare(merged.meta.backdropUrl)
            }
            // Fully watched check against the episode list (cards and the card menu use it).
            app.core.refreshSeriesWatched(meta: meta ?? loaded)
            ratings = (try? await app.core.ratings(meta: meta ?? loaded)) ?? []
        } catch {
            self.error = error.localizedDescription
        }
    }

    // MARK: Streams looked for from this page

    private func startFetch(_ target: StreamTarget) {
        let load = StreamLoad(target: target)
        fetch = load
        load.onUpdate = { if $0.isComplete { openFetched() } }
        load.start(app.core)
    }

    /// The streams page, out of the Play button.
    private func openStreams(_ target: StreamTarget, widens: Bool = false) {
        CardExpand.shared.open(.streams(target), from: playPlace.view) {
            if widens { onWiden() }
            openRoute(.streams(target))
        }
    }

    /// On to the streams page with everything found; it takes over a search that is still going.
    private func openFetched() {
        // Not while this page is still growing itself.
        CardExpand.shared.afterMotion { openFetchedNow() }
    }

    private func openFetchedNow() {
        guard let load = fetch else { return }
        // Busy with something else on this page.
        guard !hasOverlay, !showMdbLists, !isLoadingTrailer, trailer == nil else { return cancelFetch() }
        fetch = nil
        load.onUpdate = nil
        app.streamHandover = load
        openStreams(load.target)
    }

    private func cancelFetch() {
        fetch?.cancel()
        fetch = nil
    }

    /// The title's trailer, or with [key] one from the Trailers row.
    private func playTrailer(_ meta: Meta, key: String? = nil) {
        guard !isLoadingTrailer else { return }
        theme.hold(.playback)
        isLoadingTrailer = true
        Task { @MainActor in
            defer { isLoadingTrailer = false }
            let found: String?
            if let key {
                found = (try? await app.core.trailerUrlForKey(meta: meta, key: key)) ?? nil
            } else {
                let keys = details?.trailers.map(\.key) ?? []
                found = (try? await app.core.trailerUrl(meta: meta, tmdbKeys: keys)) ?? nil
            }
            guard let url = found else {
                trailerFailed = true
                theme.release(.playback)
                return
            }
            var request = PlaybackRequest(url: url, headers: app.core.trailerHeaders(url: url), meta: meta, video: nil, videoId: meta.id,
                                          title: "\(meta.name) · Trailer", startPositionMs: 0)
            request.isTrailer = true
            CardExpand.shared.fade { trailer = request }
        }
    }

    /// The meta's episode for a Continue Watching entry: same id, else same season and episode
    /// (tracker ids and add-on ids can use different schemes).
    private func matchEpisode(_ target: EpisodeTarget, in meta: Meta) -> Video? {
        guard meta.isSeriesLike else { return nil }
        if let byId = meta.videos.first(where: { $0.id == target.videoId }) { return byId }
        guard let episode = target.episode else { return nil }
        return meta.videos.first { video in
            video.episode?.int32Value == episode && (target.season == nil || video.season?.int32Value == target.season)
        }
    }

    // MARK: Moving between the rows

    private func hasEpisodes(_ meta: Meta) -> Bool {
        meta.isSeriesLike && !meta.videos.isEmpty
    }

    /// The rows this title has, top to bottom.
    private func rows(_ meta: Meta) -> [DetailRow] {
        var result: [DetailRow] = []
        if hasEpisodes(meta) { result.append(.episodes) }
        if let details {
            if !details.trailers.isEmpty { result.append(.trailers) }
            if !details.recommendations.isEmpty { result.append(.related) }
            if !details.collectionParts.isEmpty { result.append(.collection) }
            if !details.people.isEmpty { result.append(.people) }
        }
        if playTarget(meta) != nil { result.append(.watch) }
        if showsComments(meta) { result.append(.comments) }
        result.append(.about)
        return result
    }

    /// Trakt comments: signed in, switched on, and a title Trakt can know.
    private func showsComments(_ meta: Meta) -> Bool {
        app.settings.traktComments && app.core.trakt.isConnected && app.core.trakt.hasComments(meta: meta)
    }

    /// Whether there is anything to focus in the row (comments may be loading, or none exist).
    private func isFocusable(_ row: DetailRow, _ meta: Meta) -> Bool {
        row != .comments || hasEpisodes(meta) || comments.failed || !comments.items.isEmpty
    }

    private func rowTitle(_ row: DetailRow) -> String {
        switch row {
        case .episodes: return "Episodes"
        case .trailers: return "Trailers"
        case .related: return "Related"
        case .collection: return details?.collectionName ?? "Collection"
        case .people: return "Cast & Crew"
        case .watch: return "How to Watch"
        case .comments: return "Comments"
        case .about: return "About"
        }
    }

    /// The last focused episode of the shown season, else its first episode.
    private func episodeAnchor(_ meta: Meta) -> DetailFocus {
        let episodes = meta.episodesForSeason(season: selectedSeason)
        let id = episodes.first(where: { $0.id == lastEpisodeId })?.id ?? episodes.first?.id ?? ""
        return .episode(id)
    }

    private func anchor(_ row: DetailRow, _ meta: Meta) -> DetailFocus {
        if row == .episodes { return episodeAnchor(meta) }
        if row == .comments, comments.items.isEmpty, !comments.failed { return .item(row, DetailFocus.controls) }
        return .item(row, memory.index[row] ?? 0)
    }

    private static let pageAnimation = Animation.spring(response: 0.55, dampingFraction: 0.9)

    /// Down from the hero buttons: slide to the rows.
    private func goToLower(_ meta: Meta) {
        guard !showLower, let first = rows(meta).first(where: { isFocusable($0, meta) }) else { return }
        withAnimation(Self.pageAnimation) { showLower = true }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { focus = anchor(first, meta) }
    }

    /// Up from the top row (or Menu): back to the hero.
    private func goToHero() {
        guard showLower else { return }
        withAnimation(Self.pageAnimation) { showLower = false }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { focus = .play }
    }

    /// Up from a card: the row above, or the hero from the top one.
    private func moveUp(from row: DetailRow, _ meta: Meta) {
        let all = rows(meta).filter { isFocusable($0, meta) }
        guard let index = all.firstIndex(of: row), index > 0 else { return goToHero() }
        focus = anchor(all[index - 1], meta)
    }

    private static let overlayAnimation = Animation.spring(response: 0.45, dampingFraction: 0.9)

    private func openPopup(from origin: DetailFocus) {
        withAnimation(Self.overlayAnimation) { popupReturn = origin }
    }

    private func closePopup() {
        let origin = popupReturn
        withAnimation(Self.overlayAnimation) { popupReturn = nil }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) { focus = origin }
    }

    private func closeComment() {
        let index = openComment ?? 0
        memory.index[.comments] = index
        withAnimation(Self.overlayAnimation) { openComment = nil }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) { focus = .item(.comments, index) }
    }

    private func closeEpisodeInfo() {
        let id = episodeInfo?.id
        withAnimation(Self.overlayAnimation) { episodeInfo = nil }
        if let id { DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) { focus = .episode(id) } }
    }

    // MARK: Layout

    /// The title's lettering, shared between the two screens so it glides from the hero's bottom
    /// left to the top centre above the rows.
    @ViewBuilder
    private func titleLogo(_ logo: String?, _ name: String, centred: Bool) -> some View {
        Group {
            if let logo, !logo.isEmpty {
                RemoteImage(url: logo, contentMode: .fit)
            } else {
                Text(name)
                    .font(.system(size: centred ? 96 : 108, weight: .bold))
                    .lineLimit(2)
                    .minimumScaleFactor(0.5)
                    .multilineTextAlignment(centred ? .center : .leading)
            }
        }
        .frame(maxWidth: centred ? 1280 : 840, maxHeight: centred ? 200 : 220,
               alignment: centred ? .center : .bottomLeading)
        .matchedGeometryEffect(id: "title-logo", in: logoSpace)
        .accessibilityLabel(name)
    }

    private func content(_ meta: Meta) -> some View {
        ZStack {
            // The sharp artwork is DetailView's. With the rows up, a blurred, darkened copy fades
            // in over it.
            BlurredBackdrop(url: meta.backdropUrl)
                .opacity(showLower ? 1 : 0)

            Group {
                if showLower {
                    lowerScreen(meta)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                } else {
                    heroScreen(meta)
                        .transition(.move(edge: .top).combined(with: .opacity))
                }
            }
            .disabled(hasOverlay || hasCatcher)

            if let video = episodeInfo {
                EpisodeInfoOverlay(meta: meta, video: video, isWatched: app.isWatched(meta, video)) { closeEpisodeInfo() }
                    .transition(.opacity)
                    .zIndex(10)
            }
            if openComment != nil {
                CommentReader(meta: meta, model: comments,
                              index: Binding(get: { openComment ?? 0 }, set: { if openComment != nil { openComment = $0 } }))
                    .transition(.opacity)
                    .zIndex(12)
            }
            if popupReturn != nil {
                DetailsPopup(meta: meta, facts: details?.facts ?? []) { closePopup() }
                    .transition(.opacity)
                    .zIndex(11)
            }
        }
    }

    // MARK: Hero

    /// First screen: title, facts, synopsis and buttons at the bottom left over the sharp
    /// artwork, with the top of the first row showing at the edge of the screen.
    private func heroScreen(_ meta: Meta) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Spacer(minLength: 0)
            titleLogo(meta.logo, meta.name, centred: false)
                .padding(.bottom, 28)
            heroFacts(meta)
            heroText(meta)
            HStack(alignment: .bottom, spacing: 40) {
                heroButtons(meta)
                Spacer(minLength: 0)
                starring(meta)
            }
            .padding(.top, 33)
            .padding(.bottom, DetailSize.buttonsBottom)
            peek(meta)
                .frame(height: DetailSize.peek, alignment: .top)
        }
        .padding(.horizontal, DetailSize.side + (isFramed ? DetailFrame.textInset : 0))
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
        .ignoresSafeArea()
        .defaultFocus($focus, .play)
    }

    /// The first row's heading (or the season tabs), as the start of the page below.
    @ViewBuilder
    private func peek(_ meta: Meta) -> some View {
        let first = rows(meta).first ?? .about
        if first == .episodes {
            HStack(spacing: 16) {
                ForEach(meta.seasons().prefix(8).map { $0.int32Value }, id: \.self) { season in
                    Text(season == 0 ? "Specials" : "Season \(season)")
                        .font(.headline)
                        .lineLimit(1)
                        .fixedSize()
                        .padding(.horizontal, 28)
                        .padding(.vertical, 14)
                        .glassControl(in: Capsule(), focused: false, selected: season == selectedSeason)
                }
            }
            .opacity(0.85)
        } else {
            Text(rowTitle(first)).font(.system(size: 38, weight: .bold)).opacity(0.85)
        }
    }

    /// "TV Show · Drama · Crime" with the IMDb and TMDB scores.
    private func heroFacts(_ meta: Meta) -> some View {
        let kind = meta.isSeriesLike ? "TV Show" : "Movie"
        let hasImdb = ratings.contains { $0.source == "imdb" }
        let hasTmdb = ratings.contains { $0.source == "tmdb" }
        return HStack(spacing: 16) {
            Text(([kind] + meta.genres.prefix(2)).joined(separator: " · "))
                .font(.system(size: 32, weight: .semibold))
                .lineLimit(1)
            if !hasImdb, let score = meta.imdbRating, !score.isEmpty {
                factBadge(meta.ratingSource == "tmdb" ? "TMDB \(Self.percent(score))" : "IMDb \(score)")
            }
            if !hasTmdb, meta.ratingSource != "tmdb", let score = details?.tmdbRating {
                factBadge("TMDB \(Self.percent(score))")
            }
        }
        .foregroundStyle(.white)
        .shadow(color: .black.opacity(0.7), radius: 6, y: 1)
        .padding(.bottom, 20)
    }

    private func factBadge(_ text: String) -> some View {
        Text(text)
            .font(.system(size: 24, weight: .semibold))
            .lineLimit(1)
            .fixedSize()
            .glassBadge()
    }

    /// "8.1" → "81".
    private static func percent(_ score: String) -> String {
        Double(score).map { String(Int(($0 * 10).rounded())) } ?? score
    }

    @ViewBuilder
    private func heroText(_ meta: Meta) -> some View {
        // With the ratings shown, the tagline and synopsis give up a line each so the buttons
        // stay on screen.
        let roomy = ratings.isEmpty
        VStack(alignment: .leading, spacing: 0) {
            if !roomy {
                RatingsRow(ratings: ratings, iconHeight: 48, textSize: 30)
                    .padding(.bottom, 26)
            }
            if let tagline = details?.tagline, !tagline.isEmpty {
                Text(tagline)
                    .font(.system(size: 42, weight: .bold))
                    .italic()
                    .lineLimit(roomy ? 2 : 1)
                    .padding(.bottom, 16)
            }
            if let description = meta.description_, !description.isEmpty {
                Text(description)
                    .font(.system(size: 34, weight: .medium))
                    .lineSpacing(6)
                    .foregroundStyle(.white.opacity(0.92))
                    .lineLimit(roomy ? 3 : 2)
            }
            dateLine(meta)
            if let upcoming {
                NextEpisodePill(episode: upcoming).padding(.top, 24)
            }
        }
        .foregroundStyle(.white)
        .frame(maxWidth: DetailSize.textWidth, alignment: .leading)
        .shadow(color: .black.opacity(0.6), radius: 6, y: 2)
    }

    /// "2022 · 46m · Returning", the age rating and the original language.
    @ViewBuilder
    private func dateLine(_ meta: Meta) -> some View {
        let parts = dateParts(meta)
        let labels = badges(meta)
        if !parts.isEmpty || !labels.isEmpty {
            HStack(spacing: 14) {
                if !parts.isEmpty {
                    Text(parts.joined(separator: " · "))
                        .font(.system(size: 30))
                        .foregroundStyle(.white.opacity(0.8))
                        .lineLimit(1)
                }
                ForEach(labels, id: \.self) { factBadge($0) }
            }
            .padding(.top, 18)
        }
    }

    private func dateParts(_ meta: Meta) -> [String] {
        var parts: [String] = []
        let exact = meta.isSeriesLike ? nil : EpisodeFormat.date(details?.releaseDate ?? meta.released)
        if let date = exact ?? meta.releaseInfo, !date.isEmpty { parts.append(date) }
        if let runtime = meta.runtime, !runtime.isEmpty { parts.append(RuntimeText.pretty(runtime)) }
        if let status = meta.status?.lowercased(), ["continuing", "returning series"].contains(status) { parts.append("Returning") }
        return parts
    }

    private func badges(_ meta: Meta) -> [String] {
        var result: [String] = []
        if let age = meta.ageRating?.trimmingCharacters(in: .whitespaces), !age.isEmpty { result.append(age) }
        if let language = meta.language?.trimmingCharacters(in: .whitespaces), (2...3).contains(language.count) {
            result.append(language.uppercased())
        }
        return result
    }

    /// "Starring …" and "Director …" at the bottom right.
    @ViewBuilder
    private func starring(_ meta: Meta) -> some View {
        let crew: Set<String> = ["Creator", "Director", "Writer", "Screenplay"]
        let people = (details?.people ?? []).filter { !crew.contains($0.role ?? "") }.map(\.name)
        let names = (people.isEmpty ? meta.cast : people).prefix(3).joined(separator: ", ")
        let directors = meta.director.prefix(2).joined(separator: ", ")
        VStack(alignment: .leading, spacing: 6) {
            if !names.isEmpty { credit("Starring", names) }
            if !directors.isEmpty { credit("Director", directors) }
        }
        .font(.system(size: 28, weight: .medium))
        .frame(width: 520, alignment: .leading)
        .shadow(color: .black.opacity(0.7), radius: 6, y: 1)
    }

    private func credit(_ label: String, _ names: String) -> some View {
        (Text(label + " ").foregroundColor(.white.opacity(0.6)) + Text(names).foregroundColor(.white))
            .lineLimit(2)
    }

    /// Down from any button slides to the rows (handled on each button: move commands only reach
    /// the focused control).
    private func heroButtons(_ meta: Meta) -> some View {
        HStack(spacing: 28) {
            playButton(meta)
            if hasTrailer(meta) {
                Button(isLoadingTrailer ? "Loading…" : "Trailer") { playTrailer(meta) }
                    .buttonStyle(HeroPillStyle())
                    .onMoveDown { goToLower(meta) }
            }
            let inLibrary = app.isInLibrary(meta.id)
            roundButton(inLibrary ? "Remove from library" : "Add to library", inLibrary ? "checkmark" : "plus", meta) {
                app.toggleLibrary(meta)
            }
            roundButton("Read more", "text.alignleft", meta) { openPopup(from: .page) }
                .focused($focus, equals: .page)
            if !meta.isSeriesLike {
                let watched = app.isWatched(meta, nil)
                roundButton(watched ? "Mark as unwatched" : "Mark as watched", watched ? "eye.fill" : "eye", meta, selected: watched) {
                    app.core.setWatched(meta: meta, video: nil, isWatched: !watched)
                }
            }
            if app.core.mdbListTracker.isConnected {
                roundButton("MDBList lists", "list.bullet", meta) { showMdbLists = true }
            }
            if previewTrailer.isShowing {
                let isMuted = previewTrailer.isMuted
                roundButton(isMuted ? "Unmute trailer" : "Mute trailer", isMuted ? "speaker.slash.fill" : "speaker.wave.2.fill", meta) {
                    previewTrailer.toggleSound()
                }
                .focused($focus, equals: .sound)
            }
        }
        .focusSection()
    }

    private func roundButton(_ title: String, _ icon: String, _ meta: Meta, selected: Bool = false,
                             action: @escaping () -> Void) -> some View {
        Button(action: action) { Label(title, systemImage: icon) }
            .buttonStyle(GlassCircleButtonStyle(size: DetailSize.button, isSelected: selected, dimsWhenDisabled: false))
            .onMoveDown { goToLower(meta) }
    }

    /// What Play and How to Watch open.
    private func playTarget(_ meta: Meta) -> EpisodeAction? {
        if hasEpisodes(meta) { return nextEpisodeAction(meta) }
        let target = StreamTarget(meta: meta, video: nil)
        let progress = app.core.progressFor(videoId: target.videoId)
        return EpisodeAction(target: target, label: progress?.isResumable == true ? "Resume" : "Play")
    }

    @ViewBuilder
    private func playButton(_ meta: Meta) -> some View {
        if let action = playTarget(meta) {
            // While it looks for streams, a press opens what has been found so far.
            Button {
                if fetch != nil { openFetched() } else { openStreams(action.target) }
            } label: {
                ZStack {
                    Label(action.label, systemImage: "play.fill").opacity(fetch == nil ? 1 : 0)
                    if fetch != nil {
                        HStack(spacing: 16) {
                            SpokeSpinner()
                            Text("Loading…")
                        }
                        .transition(.opacity)
                    }
                }
                .animation(Motion.fade, value: fetch == nil)
            }
            .buttonStyle(HeroPillStyle(place: playPlace))
            .accessibilityLabel(fetch == nil ? action.label : "Loading streams")
            .focused($focus, equals: .play)
            .onMoveDown { goToLower(meta) }
        }
    }

    // MARK: Rows

    /// Second screen: the title on top, then the rows, over blurred artwork.
    private func lowerScreen(_ meta: Meta) -> some View {
        ScrollView(.vertical) {
            VStack(alignment: .leading, spacing: 44) {
                titleLogo(meta.logo, meta.name, centred: true)
                    .frame(maxWidth: .infinity)
                    .frame(height: 220)
                ForEach(rows(meta), id: \.self) { row in
                    if row == .about { companies(meta) }
                    lowerRow(row, meta)
                }
            }
        }
        // Same side margins as the hero: from the edge of the screen.
        .ignoresSafeArea(edges: .horizontal)
    }

    @ViewBuilder
    private func lowerRow(_ row: DetailRow, _ meta: Meta) -> some View {
        switch row {
        case .episodes:
            EpisodesSection(meta: meta, selectedSeason: $selectedSeason, focus: $focus,
                            scrollTarget: scrollToEpisode,
                            onShowInfo: { video in
                                withAnimation(.spring(response: 0.5, dampingFraction: 0.86)) { episodeInfo = video }
                            },
                            lastFocusedId: $lastEpisodeId, onMoveUpFromTop: { goToHero() })
        case .trailers:
            DetailShelf(title: rowTitle(row)) {
                ForEach(Array((details?.trailers ?? []).enumerated()), id: \.offset) { index, item in
                    TrailerCard(trailer: item, onFocus: { memory.index[row] = index }) { playTrailer(meta, key: item.key) }
                        .focused($focus, equals: .item(row, index))
                        .onMoveUp { moveUp(from: row, meta) }
                }
            }
        case .related:
            posters(row, details?.recommendations ?? [], meta)
        case .collection:
            posters(row, details?.collectionParts ?? [], meta)
        case .people:
            DetailShelf(title: rowTitle(row), spacing: 48) {
                ForEach(Array((details?.people ?? []).enumerated()), id: \.offset) { index, person in
                    PersonCard(person: person, linksToTmdb: app.core.tmdb.isConfigured,
                               anchor: DetailAnchor(binding: $focus, value: .item(row, index)),
                               onFocus: { memory.index[row] = index },
                               onMoveUp: { moveUp(from: row, meta) })
                }
            }
        case .watch:
            howToWatch(meta)
        case .comments:
            CommentsRow(meta: meta, model: comments,
                        episodes: hasEpisodes(meta) ? meta.videos.filter { $0.season != nil && $0.episode != nil } : [],
                        suggestedEpisode: nextUp(meta)?.video,
                        focus: $focus,
                        onFocus: { memory.index[row] = $0 },
                        onMoveUp: { moveUp(from: row, meta) },
                        onOpen: { index in withAnimation(Self.overlayAnimation) { openComment = index } })
        case .about:
            about(meta)
        }
    }

    private func posters(_ row: DetailRow, _ items: [MetaPreview], _ meta: Meta) -> some View {
        DetailShelf(title: rowTitle(row)) {
            ForEach(Array(items.enumerated()), id: \.offset) { index, item in
                PosterCard(item: item, shelf: items, width: DetailSize.poster,
                           onFocus: { _ in memory.index[row] = index },
                           onMoveUp: { moveUp(from: row, meta) },
                           anchor: DetailAnchor(binding: $focus, value: .item(row, index)))
            }
        }
    }

    /// Where the picture comes from: opens the list of sources.
    @ViewBuilder
    private func howToWatch(_ meta: Meta) -> some View {
        if let action = playTarget(meta) {
            DetailShelf(title: rowTitle(.watch)) {
                RouteButton(route: .streams(action.target)) {
                    HStack(spacing: 22) {
                        RemoteImage(url: meta.backdropUrl, maxPixel: ImageLoader.cardSize)
                            .frame(width: 214, height: 118)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        VStack(alignment: .leading, spacing: 4) {
                            Text("Your add-ons").font(.system(size: 28, weight: .semibold))
                            Text("Choose a source").font(.system(size: 23)).opacity(0.65)
                            Text(action.target.video?.episodeLabel ?? "Movie").font(.system(size: 23)).opacity(0.65)
                        }
                        Spacer(minLength: 0)
                    }
                    .padding(20)
                    .frame(width: 580, height: 158)
                }
                .buttonStyle(GlassCardStyle(cornerRadius: 30, filled: true, scale: 1.05))
                .focused($focus, equals: .item(.watch, 0))
                .onMoveUp { moveUp(from: .watch, meta) }
            }
        }
    }

    /// Networks and studios as logos on glass.
    @ViewBuilder
    private func companies(_ meta: Meta) -> some View {
        let logos = details?.companyLogos ?? [:]
        if !meta.networks.isEmpty { companyShelf("Network", meta.networks, logos) }
        if !meta.productionCompanies.isEmpty { companyShelf("Production", meta.productionCompanies, logos) }
    }

    private func companyShelf(_ title: String, _ names: [String], _ logos: [String: String]) -> some View {
        DetailShelf(title: title) {
            ForEach(Array(names.prefix(5).enumerated()), id: \.offset) { _, name in
                Group {
                    if let logo = logos[name] {
                        RemoteImage(url: logo, contentMode: .fit, maxPixel: ImageLoader.cardSize)
                            .padding(26)
                    } else {
                        Text(name)
                            .font(.system(size: 26, weight: .semibold))
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                            .padding(18)
                    }
                }
                .frame(width: 300, height: 140)
                // Studio logos are mostly dark lettering: a light glass keeps them readable.
                .liquidGlass(in: RoundedRectangle(cornerRadius: 24, style: .continuous),
                             tint: .white.opacity(logos[name] == nil ? 0.08 : 0.75))
                .accessibilityLabel(name)
            }
        }
    }

    /// The synopsis card (opens in full), then the facts. Ends the page.
    private func about(_ meta: Meta) -> some View {
        VStack(alignment: .leading, spacing: 20) {
            DetailShelf(title: rowTitle(.about)) {
                Button { openPopup(from: .item(.about, 0)) } label: {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(meta.name).font(.system(size: 31, weight: .semibold)).lineLimit(1)
                        Text(meta.genres.prefix(3).joined(separator: ", ")).font(.system(size: 23)).opacity(0.6).lineLimit(1)
                        Text(meta.description_ ?? "")
                            .font(.system(size: 24))
                            .lineLimit(5)
                            .multilineTextAlignment(.leading)
                            .padding(.top, 18)
                        Spacer(minLength: 0)
                    }
                    .padding(24)
                    .frame(width: 600, height: 300, alignment: .topLeading)
                }
                .buttonStyle(GlassCardStyle(cornerRadius: 30, filled: true, scale: 1.05))
                .focused($focus, equals: .item(.about, 0))
                .onMoveUp { moveUp(from: .about, meta) }
            }
            AboutFacts(meta: meta, releaseDate: details?.releaseDate)
        }
    }

    /// Resume the last-watched episode, play the one after the furthest watched, or start the first.
    private func nextEpisodeAction(_ meta: Meta) -> EpisodeAction? {
        guard let pick = nextUp(meta) else { return nil }
        let label = pick.resume ? "Resume \(pick.video.episodeLabel ?? "")" : "Play \(pick.video.episodeLabel ?? "next")"
        return EpisodeAction(target: StreamTarget(meta: meta, video: pick.video), label: label)
    }

    /// The episode to continue with. Two sources, the further one wins:
    /// - playback progress saved on this Apple TV: resume an unfinished episode, or the one after a finished one;
    /// - watched marks (Jellyfin / Emby, Trakt, Simkl, …, also those from other devices): the first unwatched
    ///   episode after the furthest watched one. On a new Apple TV only these know where you are.
    private func nextUp(_ meta: Meta) -> (video: Video, resume: Bool)? {
        let episodes = meta.watchableEpisodes()
        guard !episodes.isEmpty else { return meta.videos.first.map { ($0, false) } }
        var fromProgress: (index: Int, resume: Bool)?
        if let last = app.core.latestProgressFor(contentId: meta.id),
           let index = episodes.firstIndex(where: { $0.id == last.videoId }) {
            if !last.isCompleted {
                fromProgress = (index, true)
            } else if index + 1 < episodes.count {
                fromProgress = (index + 1, false)
            }
        }
        var fromWatched: Int?
        if let furthest = episodes.lastIndex(where: { app.isWatched(meta, $0) }), furthest + 1 < episodes.count {
            fromWatched = episodes[(furthest + 1)...].firstIndex { !app.isWatched(meta, $0) }
        }
        switch (fromProgress, fromWatched) {
        case let (progress?, watched?):
            // Watched further elsewhere (or marked watched): continue from there.
            return watched > progress.index ? (episodes[watched], false) : (episodes[progress.index], progress.resume)
        case let (progress?, nil):
            return (episodes[progress.index], progress.resume)
        case let (nil, watched?):
            return (episodes[watched], false)
        default:
            return (episodes[0], false)
        }
    }
}

private struct EpisodeAction {
    let target: StreamTarget
    let label: String
}

/// When the page's trailer and its theme music play. The theme goes on under the silent trailer and
/// steps aside while the trailer has its sound on.
private struct DetailSound: ViewModifier {
    @ObservedObject var theme: ThemeMusicPlayer
    @ObservedObject var trailer: HeroTrailerModel
    let wantsTrailer: Bool
    /// The rows are up, over the trailer.
    let isPaused: Bool
    /// A trailer is being watched full screen.
    let isWatching: Bool
    @Binding var picture: AVPlayer?
    let play: () async -> Void
    @Environment(\.scenePhase) private var scenePhase

    func body(content: Content) -> some View {
        content
            .task(id: wantsTrailer) {
                if wantsTrailer { await play() } else { trailer.stop() }
            }
            .onAppear { theme.release(.page, .playback) }
            .onDisappear {
                theme.hold(.page)
                trailer.stop()
            }
            .onReceive(NotificationCenter.default.publisher(for: .nuvioPlaybackWillStart)) { _ in
                theme.hold(.playback)
                trailer.stop()
            }
            .onChange(of: isWatching) { _, watching in if !watching { theme.release(.playback) } }
            .onChange(of: isPaused, initial: true) { _, paused in trailer.setPaused(paused) }
            .onChange(of: trailer.isShowing) { _, showing in
                withAnimation(.easeInOut(duration: 0.6)) { picture = showing ? trailer.player : nil }
            }
            .onChange(of: trailer.isShowing && !trailer.isMuted && !isPaused) { _, isHeard in
                if isHeard { theme.hold(.trailer) } else { theme.release(.trailer) }
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active {
                    theme.release(.scene)
                    trailer.resume()
                } else {
                    theme.hold(.scene)
                }
            }
    }
}

/// A small activity indicator in the text's own colour (the system's stays light on a focused pill).
private struct SpokeSpinner: View {
    private static let spokes = 8

    var body: some View {
        TimelineView(.periodic(from: .now, by: 0.1)) { timeline in
            let lead = Int(timeline.date.timeIntervalSinceReferenceDate * 10) % Self.spokes
            ZStack {
                ForEach(0..<Self.spokes, id: \.self) { index in
                    let age = (lead - index + Self.spokes) % Self.spokes
                    Capsule()
                        .frame(width: 4, height: 10)
                        .offset(y: -11)
                        .rotationEffect(.degrees(Double(index) * 360 / Double(Self.spokes)))
                        .opacity(1 - Double(age) * 0.11)
                }
            }
            .frame(width: 32, height: 32)
        }
        .accessibilityHidden(true)
    }
}

/// Play and Trailer: a tall pill of glass.
private struct HeroPillStyle: ButtonStyle {
    var place: ViewPlace? = nil

    func makeBody(configuration: Configuration) -> some View {
        Pill(configuration: configuration, place: place)
    }

    private struct Pill: View {
        let configuration: ButtonStyle.Configuration
        let place: ViewPlace?
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            configuration.label
                .font(.system(size: 32, weight: .semibold))
                .lineLimit(1)
                .padding(.horizontal, 48)
                .frame(height: DetailSize.button)
                .glassControl(in: Capsule(), focused: isFocused)
                .background(CardAnchor(isFocused: isFocused, corner: nil, place: place))
                .scaleEffect(configuration.isPressed ? 0.95 : (isFocused ? 1.06 : 1))
                .shadow(color: .black.opacity(isFocused ? 0.35 : 0), radius: 16, y: 7)
                .animation(Motion.button(isFocused), value: isFocused)
        }
    }
}

// MARK: - Next episode

/// The next episode still to air.
struct UpcomingEpisode {
    let season: Int
    let episode: Int
    let date: Date
    /// Whole days from today; 0 is today.
    let days: Int

    /// The earliest future episode the add-on lists, else the one TMDB names. Specials only when
    /// nothing regular is scheduled.
    static func find(in meta: Meta, provided: TmdbNextEpisode?) -> UpcomingEpisode? {
        guard meta.isSeriesLike else { return nil }
        let listed = meta.videos.compactMap { video -> UpcomingEpisode? in
            guard let season = video.season?.int32Value, let episode = video.episode?.int32Value else { return nil }
            return make(Int(season), Int(episode), video.released)
        }
        let earliest = listed.min { a, b in
            if (a.season == 0) != (b.season == 0) { return b.season == 0 }
            return (a.days, a.season, a.episode) < (b.days, b.season, b.episode)
        }
        if let earliest { return earliest }
        guard let provided else { return nil }
        return make(Int(provided.season), Int(provided.episode), provided.airDate)
    }

    private static func make(_ season: Int, _ episode: Int, _ raw: String?) -> UpcomingEpisode? {
        guard let raw = raw?.trimmingCharacters(in: .whitespaces), raw.count >= 10 else { return nil }
        // A timestamp counts as aired from its exact instant; a plain date from that whole day.
        let instant = raw.count > 10 ? (precise.date(from: raw) ?? plain.date(from: raw)) : nil
        guard let date = instant ?? day.date(from: String(raw.prefix(10))) else { return nil }
        if let instant, instant <= Date() { return nil }
        let calendar = Calendar.current
        let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: Date()), to: calendar.startOfDay(for: date)).day ?? -1
        return days < 0 ? nil : UpcomingEpisode(season: season, episode: episode, date: date, days: days)
    }

    private static let plain = ISO8601DateFormatter()
    private static let precise: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter
    }()
    private static let day: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter
    }()

    var code: String { String(format: "S%02dE%02d", season, episode) }

    var airs: String {
        func unit(_ count: Int, _ name: String) -> String { "Airs in \(count) \(name)\(count == 1 ? "" : "s")" }
        switch days {
        case ...0: return "Airs Today"
        case 1: return "Airs Tomorrow"
        case ..<14: return unit(days, "Day")
        case ..<60: return unit(days / 7, "Week")
        default: return unit(days / 30, "Month")
        }
    }

    /// "Tue, Jan 5", with the year when it isn't this one.
    var dateText: String {
        let formatter = DateFormatter()
        let sameYear = Calendar.current.isDate(date, equalTo: Date(), toGranularity: .year)
        formatter.setLocalizedDateFormatFromTemplate(sameYear ? "EEEdMMM" : "EEEdMMMy")
        return formatter.string(from: date)
    }
}

/// "S02E05 · Airs in 3 Days · Tue, Jan 5" on a pill of glass. It only informs: no focus.
private struct NextEpisodePill: View {
    let episode: UpcomingEpisode

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: "calendar").foregroundStyle(.white.opacity(0.7))
            Text(episode.code).bold()
            Text("·").opacity(0.6)
            Text(episode.airs)
            Text("·").opacity(0.6)
            Text(episode.dateText).foregroundStyle(.white.opacity(0.7))
        }
        .font(.system(size: 28, weight: .semibold))
        .lineLimit(1)
        .glassBadge(tint: episode.days <= 1 ? Color.white.opacity(0.14) : nil, horizontal: 28, vertical: 12)
        .accessibilityElement(children: .combine)
    }
}

// MARK: - Row pieces

/// A titled horizontal row of the details page. Not lazy: Up must find a card scrolled off screen.
private struct DetailShelf<Content: View>: View {
    let title: String
    var spacing: CGFloat = DetailSize.gap
    @ViewBuilder var content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title)
                .font(.system(size: 38, weight: .bold))
                .padding(.horizontal, DetailSize.side)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(alignment: .top, spacing: spacing) { content() }
                    .padding(.horizontal, DetailSize.side)
                    .padding(.vertical, 34)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .focusSection()
    }
}

/// A trailer: its picture with the name and year on it.
private struct TrailerCard: View {
    let trailer: TmdbTrailer
    let onFocus: () -> Void
    let onPlay: () -> Void

    var body: some View {
        Button(action: onPlay) {
            ZStack(alignment: .bottomLeading) {
                RemoteImage(url: trailer.thumbnail, maxPixel: ImageLoader.cardSize)
                    // YouTube's still has black bars above and below: cropped away.
                    .scaleEffect(1.3)
                    .frame(width: 410, height: 278)
                    .clipped()
                LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .center, endPoint: .bottom)
                VStack(alignment: .leading, spacing: 8) {
                    Text(trailer.name)
                        .font(.system(size: 26, weight: .semibold))
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                    TimeLabel(text: trailer.year ?? "")
                }
                .padding(18)
            }
            .frame(width: 410, height: 278)
            .background(FocusReporter(onFocus: onFocus))
        }
        .buttonStyle(GlassCardStyle())
    }
}

/// The small play mark with a time (or year) at the bottom of a picture.
private struct TimeLabel: View {
    let text: String

    var body: some View {
        HStack(spacing: 9) {
            Image(systemName: "play.fill").font(.system(size: 15))
            if !text.isEmpty { Text(text).font(.system(size: 21, weight: .medium)) }
        }
        .foregroundStyle(.white)
        .glassBadge(horizontal: 14, vertical: 6)
    }
}

/// Someone in the cast or crew: a round picture with the name and role under it.
private struct PersonCard: View {
    let person: TmdbPerson
    /// Add-on cast without a TMDB id (or builds without a TMDB key) can't open a person page.
    let linksToTmdb: Bool
    let anchor: DetailAnchor
    let onFocus: () -> Void
    let onMoveUp: () -> Void

    var body: some View {
        VStack(spacing: 30) {
            Group {
                if linksToTmdb && person.id > 0 {
                    RouteButton(route: .person(person.id)) { picture }
                } else {
                    Button {} label: { picture }
                }
            }
            .buttonStyle(GlassCardStyle(circle: true, scale: 1.1))
            .detailAnchor(anchor)
            .onMoveUp(onMoveUp)
            .accessibilityLabel([person.name, person.role].compactMap { $0 }.joined(separator: ", "))
            VStack(spacing: 4) {
                Text(person.name).font(.system(size: 28)).lineLimit(1)
                if let role = person.role, !role.isEmpty {
                    Text(role).font(.system(size: 24)).foregroundStyle(.white.opacity(0.55)).lineLimit(1)
                }
            }
            .frame(width: DetailSize.person)
        }
    }

    private var picture: some View {
        ZStack {
            Circle().fill(Color.white.opacity(0.14))
            if person.photo != nil {
                RemoteImage(url: person.photo, maxPixel: ImageLoader.cardSize)
            } else {
                Text(initials).font(.system(size: 72, weight: .semibold))
            }
        }
        .frame(width: DetailSize.person, height: DetailSize.person)
        .background(FocusReporter(onFocus: onFocus))
    }

    private var initials: String {
        let parts = person.name.split(separator: " ")
        let letters = [parts.first, parts.count > 1 ? parts.last : nil].compactMap { $0?.first }
        return String(letters).uppercased()
    }
}

/// Information, Languages and Credits, side by side on glass.
private struct AboutFacts: View {
    let meta: Meta
    let releaseDate: String?

    var body: some View {
        HStack(alignment: .top, spacing: 40) {
            column("Information", [
                ("Released", EpisodeFormat.date(releaseDate ?? meta.released) ?? meta.releaseInfo),
                ("Run Time", meta.runtime.map(RuntimeText.pretty)),
                ("Rated", meta.ageRating),
                ("Region of Origin", meta.country)
            ])
            column("Languages", [
                ("Original Audio", language),
                ("Audio", "Depends on the source you pick"),
                ("Subtitles", "From the source and your subtitle add-ons")
            ])
            column("Credits", [
                ("Director", meta.director.prefix(3).joined(separator: ", ")),
                ("Writer", meta.writer.prefix(3).joined(separator: ", ")),
                ("Studio", (meta.networks + meta.productionCompanies).prefix(3).joined(separator: ", "))
            ])
        }
        .padding(.horizontal, 48)
        .padding(.vertical, 38)
        .frame(maxWidth: .infinity, alignment: .topLeading)
        .glassPanel(tint: .black.opacity(0.22))
        .padding(.horizontal, DetailSize.side)
        .padding(.bottom, 80)
    }

    private var language: String? {
        guard let code = meta.language, (2...3).contains(code.count) else { return meta.language }
        return Locale.current.localizedString(forLanguageCode: code) ?? code
    }

    private func column(_ heading: String, _ lines: [(String, String?)]) -> some View {
        let shown = lines.compactMap { line -> (label: String, value: String)? in
            guard let value = line.1, !value.isEmpty else { return nil }
            return (line.0, value)
        }
        return VStack(alignment: .leading, spacing: 26) {
            if !shown.isEmpty {
                Text(heading).font(.system(size: 36, weight: .bold)).foregroundStyle(.white.opacity(0.65))
                ForEach(shown, id: \.label) { line in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(line.label).foregroundStyle(.white.opacity(0.5))
                        Text(line.value).foregroundStyle(.white.opacity(0.85)).lineLimit(3)
                    }
                    .font(.system(size: 24))
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .topLeading)
    }
}

/// The whole synopsis and every fact on a sheet of glass. Up / Down scroll; Select or Menu closes.
private struct DetailsPopup: View {
    let meta: Meta
    let facts: [DetailFact]
    let onClose: () -> Void
    @FocusState private var isFocused: Bool
    @State private var scroll: CGFloat = 0
    @State private var textHeight: CGFloat = 0

    private let width: CGFloat = 740
    private let viewport: CGFloat = 760

    var body: some View {
        ZStack {
            Color.black.opacity(0.35).ignoresSafeArea()
            Button(action: onClose) {
                text
                    .offset(y: -scroll)
                    .frame(width: width, height: viewport, alignment: .top)
                    .clipped()
                    .padding(80)
                    .glassPanel(cornerRadius: 60, tint: .black.opacity(0.4))
            }
            .buttonStyle(InvisibleButtonStyle())
            .focused($isFocused)
            .onMoveCommand { direction in
                let end = max(0, textHeight - viewport)
                withAnimation(.easeOut(duration: 0.2)) {
                    if direction == .down { scroll = min(end, scroll + 200) }
                    if direction == .up { scroll = max(0, scroll - 200) }
                }
            }
        }
        .onAppear { DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) { isFocused = true } }
    }

    private var text: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(meta.name).font(.system(size: 36, weight: .bold))
            if !meta.genres.isEmpty {
                Text(meta.genres.prefix(3).joined(separator: ", ")).font(.system(size: 26)).foregroundStyle(.white.opacity(0.6))
            }
            Text(meta.description_ ?? "No description.")
                .font(.system(size: 29))
                .lineSpacing(6)
                .padding(.vertical, 22)
            ForEach(Array(facts.enumerated()), id: \.offset) { _, fact in
                VStack(alignment: .leading, spacing: 2) {
                    Text(fact.label).foregroundStyle(.white.opacity(0.5))
                    Text(fact.value)
                }
                .font(.system(size: 25))
                .padding(.bottom, 10)
            }
        }
        .foregroundStyle(.white)
        .multilineTextAlignment(.leading)
        .frame(width: width, alignment: .leading)
        .fixedSize(horizontal: false, vertical: true)
        .background(GeometryReader { geo in
            Color.clear
                .onAppear { textHeight = geo.size.height }
                .onChange(of: geo.size.height) { _, height in textHeight = height }
        })
    }
}

/// MDBList ratings as logos with scores (Android MDBListRatingsRow).
struct RatingsRow: View {
    let ratings: [ExternalRating]
    var iconHeight: CGFloat = 32
    /// nil: the callout size.
    var textSize: CGFloat? = nil

    var body: some View {
        // Narrow columns (the Classic hero) used to wrap "96%" so the % dropped
        // to its own line: values never wrap, and the gaps tighten to fit instead.
        ViewThatFits(in: .horizontal) {
            row(spacing: 28, inner: 10)
            row(spacing: 18, inner: 8)
            row(spacing: 12, inner: 6)
        }
    }

    private func row(spacing: CGFloat, inner: CGFloat) -> some View {
        HStack(spacing: spacing) {
            ForEach(ratings, id: \.source) { rating in
                HStack(spacing: inner) {
                    // Original colours always: inside a focusable button (the Modern Home hero)
                    // tvOS would otherwise draw the logo as a flat tinted shape.
                    Image(rating.icon)
                        .renderingMode(.original)
                        .resizable()
                        .interpolation(.high)
                        .scaledToFit()
                        .frame(height: iconHeight)
                        .accessibilityLabel(rating.label)
                    Text(rating.value)
                        .font((textSize.map { Font.system(size: $0) } ?? .callout).weight(.semibold).monospacedDigit())
                        .foregroundStyle(.white)
                        .lineLimit(1)
                        .fixedSize()
                }
                .fixedSize()
            }
        }
    }
}

/// Episodes on the details page: season tabs, then a horizontal row of large
/// episode cards, each with its text under it.
struct EpisodesSection: View {
    @EnvironmentObject private var app: AppModel
    let meta: Meta
    @Binding var selectedSeason: Int32
    var focus: FocusState<DetailFocus?>.Binding? = nil
    /// Episode card to scroll into view (Continue Watching opens the page on it).
    var scrollTarget: String? = nil
    /// The text under an episode (or tap and hold): show its full description.
    var onShowInfo: ((Video) -> Void)? = nil
    /// The episode card last focused (Up from the rows below returns to it).
    @Binding var lastFocusedId: String?
    /// Up from the top row (season tabs, else the episode cards): back to the hero screen.
    var onMoveUpFromTop: (() -> Void)? = nil
    /// The focused season tab (nil: focus is elsewhere), so the row returns to the selected season.
    @FocusState private var focusedTab: Int32?

    var body: some View {
        let seasonNumbers = meta.seasons()
        let seasons = seasonNumbers.map { $0.int32Value }
        let episodes = meta.episodesForSeason(season: selectedSeason)
        // Settings > Home > Details page "Season posters" (Android detailSeasonPostersEnabled):
        // posters instead of text tabs when the add-on or TMDB has season posters.
        let posters = app.core.seasonPosterTabs(meta: meta, seasons: seasonNumbers)
        // Android shows the poster row even for a single season; text tabs only from two seasons.
        let showsTabs = seasons.count > 1 || (posters != nil && !seasons.isEmpty)
        VStack(alignment: .leading, spacing: 28) {
            if showsTabs {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(alignment: .top, spacing: posters == nil ? 16 : 28) {
                        ForEach(Array(seasons.enumerated()), id: \.element) { index, season in
                            let title = season == 0 ? "Specials" : "Season \(season)"
                            // Moving onto a tab switches the season (as in the Apple TV app); clicking does too.
                            Button {
                                selectedSeason = season
                            } label: {
                                Text(title)
                                    .background(FocusReporter {
                                        if selectedSeason != season { selectedSeason = season }
                                    })
                            }
                            .buttonStyle(SeasonTabButtonStyle(
                                isSelected: season == selectedSeason,
                                rowHasFocus: focusedTab != nil,
                                posterUrl: posters.map { index < $0.count ? $0[index] : "" }
                            ))
                            .focused($focusedTab, equals: season)
                            .onMoveUp(onMoveUpFromTop)
                        }
                    }
                    .padding(.horizontal, 80)
                    .padding(.vertical, posters == nil ? 16 : 24)
                }
                .focusSection()
                // Coming back to the row (Up from the episodes) lands on the selected season, not the
                // tab that happens to sit above (Android focusRestorer), so the season doesn't change.
                .defaultFocus($focusedTab, selectedSeason, priority: .userInitiated)
            }

            ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 40) {
                    ForEach(episodes, id: \.id) { video in
                        EpisodeCard(
                            meta: meta,
                            video: video,
                            progress: app.core.progressFor(videoId: video.id),
                            isWatched: app.isWatched(meta, video),
                            // On every card, always: a focus binding that moves between cards
                            // rebuilt the focused card and threw focus back to episode 1.
                            anchor: focus.map { DetailAnchor(binding: $0, value: .episode(video.id)) },
                            onMoveUp: showsTabs ? nil : onMoveUpFromTop,
                            onFocus: { if lastFocusedId != video.id { lastFocusedId = video.id } },
                            onShowInfo: { onShowInfo?(video) }
                        )
                        .id(video.id)
                    }
                }
                .padding(.horizontal, 80)
                .padding(.vertical, 30)
            }
            .focusSection()
            .onAppear { scroll(proxy, to: scrollTarget) }
            .onChange(of: scrollTarget) { _, id in scroll(proxy, to: id) }
            }
        }
        .onChange(of: selectedSeason) { _, _ in lastFocusedId = nil }
    }

    private func scroll(_ proxy: ScrollViewProxy, to id: String?) {
        guard let id, meta.episodesForSeason(season: selectedSeason).contains(where: { $0.id == id }) else { return }
        DispatchQueue.main.async { proxy.scrollTo(id, anchor: .leading) }
    }
}

/// A season tab on the details page: the text tab, or with [posterUrl] (season posters on) a
/// 2:3 poster with the season's name under it, as on Android: a focus ring when focused, a faint
/// outline on the selected season while focus is elsewhere, no zoom.
struct SeasonTabButtonStyle: ButtonStyle {
    let isSelected: Bool
    let rowHasFocus: Bool
    /// nil: text tab. "" : poster mode without any artwork (placeholder).
    let posterUrl: String?

    @ViewBuilder
    func makeBody(configuration: Configuration) -> some View {
        if let posterUrl {
            PosterTab(configuration: configuration, isSelected: isSelected, rowHasFocus: rowHasFocus, url: posterUrl)
        } else {
            SeasonTabStyle(isSelected: isSelected).makeBody(configuration: configuration)
        }
    }

    static let posterWidth: CGFloat = 200
    static let posterHeight: CGFloat = 300

    private struct PosterTab: View {
        let configuration: ButtonStyle.Configuration
        let isSelected: Bool
        let rowHasFocus: Bool
        let url: String
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            let highlighted = isFocused || (isSelected && !rowHasFocus)
            let shape = RoundedRectangle(cornerRadius: 12, style: .continuous)
            VStack(spacing: 14) {
                ZStack {
                    Color.clear.liquidGlass(in: shape)
                    if url.isEmpty {
                        Image(systemName: "photo").font(.title).foregroundStyle(.white.opacity(0.3))
                    } else {
                        RemoteImage(url: url, maxPixel: ImageLoader.cardSize)
                    }
                }
                .frame(width: SeasonTabButtonStyle.posterWidth, height: SeasonTabButtonStyle.posterHeight)
                .clipShape(shape)
                .overlay {
                    if isFocused {
                        shape.strokeBorder(GlassPalette.focused, lineWidth: 5)
                    } else if isSelected && !rowHasFocus {
                        shape.strokeBorder(Color.white.opacity(0.25), lineWidth: 1.5)
                    }
                }
                .shadow(color: .black.opacity(isFocused ? 0.45 : 0.25), radius: isFocused ? 16 : 8, y: 6)
                configuration.label
                    .font(.callout.weight(highlighted ? .semibold : .regular))
                    .foregroundStyle(highlighted ? Color.white : Color.white.opacity(0.6))
                    .lineLimit(1)
                    .frame(width: SeasonTabButtonStyle.posterWidth)
            }
            .scaleEffect(configuration.isPressed ? 0.97 : 1)
            .animation(Motion.menu(isFocused), value: isFocused)
        }
    }
}

/// Season tab: a capsule of glass, brighter when selected, light when focused.
struct SeasonTabStyle: ButtonStyle {
    let isSelected: Bool

    func makeBody(configuration: Configuration) -> some View {
        Tab(configuration: configuration, isSelected: isSelected)
    }

    private struct Tab: View {
        let configuration: ButtonStyle.Configuration
        let isSelected: Bool
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            configuration.label
                .font(.headline.weight(isSelected || isFocused ? .bold : .medium))
                .padding(.horizontal, 28)
                .padding(.vertical, 14)
                .glassControl(in: Capsule(), focused: isFocused, selected: isSelected)
                .scaleEffect(configuration.isPressed ? 0.97 : (isFocused ? 1.06 : 1))
                .animation(Motion.menu(isFocused), value: isFocused)
        }
    }
}

/// An episode: its picture, which plays it, and below it what happens, which opens in full.
struct EpisodeCard: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.openRoute) private var openRoute
    let meta: Meta
    let video: Video
    let progress: WatchProgress?
    var isWatched = false
    var anchor: DetailAnchor? = nil
    var onMoveUp: (() -> Void)? = nil
    var onFocus: (() -> Void)? = nil
    /// The full description (Mark watched lives there too).
    var onShowInfo: (() -> Void)? = nil

    private let width: CGFloat = 640
    private let height: CGFloat = 360

    private var seen: Bool { isWatched || progress?.isCompleted == true }

    var body: some View {
        VStack(alignment: .leading, spacing: 24) {
            RouteButton(route: .streams(StreamTarget(meta: meta, video: video))) { picture }
                .buttonStyle(GlassCardStyle(scale: 1.05))
                .detailAnchor(anchor)
                .onMoveUp(onMoveUp)
                .holdMenu(video.title, items: menu)
            Button { onShowInfo?() } label: { text }
                .buttonStyle(EpisodeTextStyle())
        }
        .frame(width: width)
    }

    private var picture: some View {
        ZStack(alignment: .bottomLeading) {
            RemoteImage(url: video.thumbnail ?? meta.backdropUrl, maxPixel: ImageLoader.wideCardSize)
                .frame(width: width, height: height)
                .clipped()
            LinearGradient(stops: [.init(color: .clear, location: 0.55), .init(color: .black.opacity(0.6), location: 1)],
                           startPoint: .top, endPoint: .bottom)
            VStack(alignment: .leading, spacing: 10) {
                TimeLabel(text: time)
                if let progress, progress.fraction > 0, !seen {
                    GlassProgressBar(fraction: progress.fraction)
                }
            }
            .padding(18)
        }
        .frame(width: width, height: height)
        .overlay(alignment: .topTrailing) {
            if seen { WatchedBadge().padding(14) }
        }
        .background(FocusReporter { onFocus?() })
    }

    /// Time left, else the runtime.
    private var time: String {
        if !video.isReleased { return "Upcoming" }
        if let progress, progress.fraction > 0, !seen, progress.durationMs > progress.positionMs {
            return EpisodeFormat.minutes(Int((progress.durationMs - progress.positionMs) / 60_000)) + " left"
        }
        return video.runtimeMinutes > 0 ? EpisodeFormat.minutes(Int(video.runtimeMinutes)) : ""
    }

    private var text: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(video.episode.map { "EPISODE \($0.int32Value)" } ?? "EPISODE")
                .font(.system(size: 23))
                .opacity(0.6)
            Text(video.title)
                .font(.system(size: 31, weight: .semibold))
                .lineLimit(1)
            Text(video.overview ?? "")
                .font(.system(size: 25))
                .opacity(0.7)
                .lineLimit(4)
                .multilineTextAlignment(.leading)
            let facts = [EpisodeFormat.date(video.released), video.rating.map { "TMDB \($0)" }].compactMap { $0 }
            if !facts.isEmpty {
                Text(facts.joined(separator: "  ·  ")).font(.system(size: 25, weight: .semibold))
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 18)
        .frame(width: width, height: 258, alignment: .topLeading)
        .background(FocusReporter { onFocus?() })
    }

    private func menu() -> [HoldMenuItem] {
        let core = app.core
        let route = Route.streams(StreamTarget(meta: meta, video: video))
        var items = [HoldMenuItem(title: "Play", icon: "play.fill") { CardExpand.shared.open(route) { openRoute(route) } }]
        if let onShowInfo {
            items.append(HoldMenuItem(title: "Full description", icon: "text.alignleft", action: onShowInfo))
        }
        items.append(HoldMenuItem(title: isWatched ? "Mark as unwatched" : "Mark as watched",
                                  icon: isWatched ? "eye.slash" : "eye", startsGroup: true) {
            core.setWatched(meta: meta, video: video, isWatched: !isWatched)
        })
        return items
    }
}

/// The text under an episode: a pane of glass appears behind it when focused.
private struct EpisodeTextStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        Pane(configuration: configuration)
    }

    private struct Pane: View {
        let configuration: ButtonStyle.Configuration
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            configuration.label
                .foregroundStyle(.white)
                .background {
                    if isFocused { Color.clear.glassPanel(cornerRadius: 24, tint: .white.opacity(0.18)) }
                }
                .scaleEffect(configuration.isPressed ? 0.99 : (isFocused ? 1.03 : 1))
                .animation(Motion.menu(isFocused), value: isFocused)
        }
    }
}

enum EpisodeFormat {
    private static let input: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "UTC")
        f.dateFormat = "yyyy-MM-dd"
        return f
    }()

    private static let output: DateFormatter = {
        let f = DateFormatter()
        // Same zone as the input: a plain date would otherwise show as the day before in the Americas.
        f.timeZone = TimeZone(identifier: "UTC")
        f.setLocalizedDateFormatFromTemplate("d MMM yyyy")
        return f
    }()

    /// "1 Sep 2022", or nil when [raw] holds no full date.
    static func date(_ raw: String?) -> String? {
        guard let raw, let date = input.date(from: String(raw.prefix(10))) else { return nil }
        return output.string(from: date)
    }

    /// "1h 6m", "2h", "45m".
    static func minutes(_ total: Int) -> String {
        if total >= 60 { return total % 60 == 0 ? "\(total / 60)h" : "\(total / 60)h \(total % 60)m" }
        return "\(max(1, total))m"
    }

    /// "1h 6m · 1 Sep 2022"; "Upcoming" when not yet released.
    static func info(runtimeMinutes: Int, released: String?, isReleased: Bool) -> String {
        var parts: [String] = []
        if runtimeMinutes > 0 {
            parts.append(minutes(runtimeMinutes))
        }
        if let released = date(released) { parts.append(released) }
        if !isReleased { parts.append("Upcoming") }
        return parts.joined(separator: " · ")
    }
}

/// The artwork heavily blurred and lightly dimmed, edge to edge (enlarged so the blur doesn't
/// darken the edges). Background of the details page's lower screen.
struct BlurredBackdrop: View {
    let url: String?

    var body: some View {
        GeometryReader { geo in
            ZStack {
                Color.black
                if let url {
                    RemoteImage(url: url)
                        .frame(width: geo.size.width, height: geo.size.height)
                        .clipped()
                        .scaleEffect(1.25)
                        .blur(radius: 50)
                }
                Color.black.opacity(0.22)
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .clipped()
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
    }
}

/// Tap-and-hold episode info: the episode's thumbnail fills the screen blurred behind a card with
/// the thumbnail, title, runtime / date and the full description, plus Play and Mark watched.
struct EpisodeInfoOverlay: View {
    @EnvironmentObject private var app: AppModel
    let meta: Meta
    let video: Video
    let isWatched: Bool
    let onClose: () -> Void
    @FocusState private var playFocused: Bool
    @State private var appeared = false

    var body: some View {
        ZStack {
            BlurredBackdrop(url: video.thumbnail ?? meta.backdropUrl)
                .opacity(appeared ? 1 : 0)

            HStack(alignment: .top, spacing: 50) {
                RemoteImage(url: video.thumbnail ?? meta.backdropUrl, maxPixel: ImageLoader.wideCardSize)
                    .frame(width: 640, height: 360)
                    .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
                    .shadow(color: .black.opacity(0.5), radius: 20, y: 10)

                VStack(alignment: .leading, spacing: 16) {
                    Text(episodeHeading)
                        .font(.callout.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Text(video.title)
                        .font(.title2.bold())
                        .lineLimit(2)
                    let info = EpisodeFormat.info(runtimeMinutes: Int(video.runtimeMinutes), released: video.released, isReleased: video.isReleased)
                    if !info.isEmpty {
                        Text(info).font(.callout).foregroundStyle(.secondary)
                    }
                    if let overview = video.overview, !overview.isEmpty {
                        ScrollView {
                            Text(overview)
                                .font(.body)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .frame(maxHeight: 360)
                    } else {
                        Text("No description for this episode.").foregroundStyle(.secondary)
                    }
                    HStack(spacing: 24) {
                        RouteButton(route: .streams(StreamTarget(meta: meta, video: video))) {
                            Label("Play", systemImage: "play.fill")
                        }
                        .focused($playFocused)
                        Button {
                            app.core.setWatched(meta: meta, video: video, isWatched: !isWatched)
                        } label: {
                            Label(isWatched ? "Mark unwatched" : "Mark watched",
                                  systemImage: isWatched ? "eye.slash" : "eye")
                        }
                        Button("Close", action: onClose)
                    }
                    .padding(.top, 8)
                }
                .frame(maxWidth: 820, alignment: .leading)
            }
            .padding(50)
            .glassPanel(cornerRadius: 48, tint: .black.opacity(0.25))
            .scaleEffect(appeared ? 1 : 0.88)
            .opacity(appeared ? 1 : 0)
            .focusSection()
        }
        .onAppear {
            withAnimation(.spring(response: 0.5, dampingFraction: 0.86)) { appeared = true }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) { playFocused = true }
        }
    }

    private var episodeHeading: String {
        var parts: [String] = []
        if let e = video.episode?.int32Value { parts.append("Episode \(e)") }
        if let s = video.season?.int32Value { parts.append(s == 0 ? "Specials" : "Season \(s)") }
        return parts.joined(separator: " · ")
    }
}
