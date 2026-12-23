import SwiftUI
import UIKit
import NuvioShared

/// The moods and genres Home worked out last, for Search to browse by.
@MainActor
final class CinemaTopicsStore: ObservableObject {
    static let shared = CinemaTopicsStore()
    @Published var topics: CinemaTopics?
}

/// What is typed and what it finds: suggestions first, then titles as each add-on answers.
@MainActor
final class CinemaSearchModel: ObservableObject {
    enum Filter: String, CaseIterable {
        case top = "Top Results", movies = "Movies", shows = "Shows"
    }

    @Published private(set) var query = ""
    @Published private(set) var hits: [MetaPreview] = []
    @Published private(set) var suggestions: [String] = []
    /// The titles on screen may still change.
    @Published private(set) var isSearching = false
    @Published private(set) var recent: [String] = []
    @Published var filter = Filter.top

    private var rows: [CatalogRow] = []
    private var later: [CatalogRow] = []
    private var fromServers: [[MetaPreview]] = []
    private var tmdbTitles: [String] = []
    private var task: Task<Void, Never>?
    private var subscription: CoreSubscription?
    private var isPaging = false
    /// Catalogs with nothing after what they gave.
    private var exhausted: Set<String> = []
    private var addonsDone = false
    private var serversDone = false
    /// Chosen from the pills rather than typed: kept as soon as it finds something.
    private var isPicked = false

    var trimmed: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }
    var isActive: Bool { trimmed.count >= 2 }

    var shown: [MetaPreview] {
        switch filter {
        case .top: return hits
        case .movies: return hits.filter { !TitleSearch.shared.isShow(item: $0) }
        case .shows: return hits.filter { TitleSearch.shared.isShow(item: $0) }
        }
    }

    func load(_ core: NuvioCore) { recent = core.settings.recentSearches }

    /// A suggestion or an earlier search: looked up at once.
    func pick(_ text: String, _ core: NuvioCore) { set(text, core, atOnce: true) }

    func set(_ text: String, _ core: NuvioCore, atOnce: Bool = false) {
        let before = trimmed
        query = text
        guard trimmed != before else {
            if atOnce { remember(core) }
            return
        }
        isPicked = atOnce
        exhausted = []
        task?.cancel()
        subscription?.cancel()
        filter = .top
        rows = []
        later = []
        fromServers = []
        guard isActive else {
            hits = []
            suggestions = []
            tmdbTitles = []
            isSearching = false
            return
        }
        // Titles that still fit stay until the answers for the new query come in.
        isSearching = true
        hits = hits.filter { $0.name.localizedCaseInsensitiveContains(trimmed) }
        suggest()
        let wanted = trimmed
        task = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: atOnce ? 0 : 150_000_000)
            guard !Task.isCancelled else { return }
            self?.askTmdb(wanted, core)
            try? await Task.sleep(nanoseconds: atOnce ? 0 : 200_000_000)
            guard !Task.isCancelled else { return }
            await self?.search(wanted, core)
        }
    }

    private func askTmdb(_ wanted: String, _ core: NuvioCore) {
        Task { @MainActor in
            let titles = (try? await core.searchSuggestions(query: wanted)) ?? []
            guard wanted == trimmed else { return }
            tmdbTitles = titles
            suggest()
        }
    }

    private func search(_ wanted: String, _ core: NuvioCore) async {
        addonsDone = false
        serversDone = false
        subscription = core.observeSearch(query: wanted) { [weak self] update in
            MainActor.assumeIsolated {
                guard let self, wanted == self.trimmed else { return }
                self.rows = update.rows
                self.addonsDone = update.isDone
                self.publish(core)
            }
        }
        for server in core.mediaServers.servers {
            let items = (try? await core.mediaServers.search(server: server, query: wanted, limit: 40)) ?? []
            guard wanted == trimmed, !Task.isCancelled else { return }
            if !items.isEmpty { fromServers.append(items) }
        }
        serversDone = true
        publish(core)
    }

    private func publish(_ core: NuvioCore) {
        let isDone = addonsDone && serversDone
        let found = TitleSearch.shared.hits(rows: fromServers + (rows + later).map(\.items), query: trimmed)
        // Keep what still fits on screen until there is something better.
        if !found.isEmpty || isDone { hits = found }
        isSearching = !isDone
        suggest()
        if isPicked, !found.isEmpty {
            isPicked = false
            remember(core)
        }
    }

    private func suggest() {
        let names = rows.map { $0.items.map(\.name) }
        let next = TitleSearch.shared.suggestions(names: names, tmdb: tmdbTitles, query: trimmed)
        if !next.isEmpty || !isSearching { suggestions = next }
    }

    /// More of a filtered list, near its end.
    func loadMore(_ core: NuvioCore) {
        guard filter != .top, !isPaging, !isSearching else { return }
        let wanted = trimmed
        let wantsShows = filter == .shows
        // The latest page of each catalog knows where the next one starts.
        var latest: [String: CatalogRow] = [:]
        for row in rows + later { latest[row.stableKey] = row }
        let next = latest.values.filter { row in
            row.hasMore && !exhausted.contains(row.stableKey) && row.items.contains { TitleSearch.shared.isShow(item: $0) == wantsShows }
        }
        guard !next.isEmpty else { return }
        isPaging = true
        Task { @MainActor in
            defer { isPaging = false }
            for row in next {
                let page = (try? await core.nextSearchPage(row: row)) ?? nil
                guard wanted == trimmed else { return }
                // A catalog that answers with the same titles again has no more.
                let known = Set((rows + later).filter { $0.stableKey == row.stableKey }.flatMap { $0.items.map(\.id) })
                if let page, page.items.contains(where: { !known.contains($0.id) }) {
                    later.append(page)
                } else {
                    exhausted.insert(row.stableKey)
                }
            }
            // Added at the end: the titles already on screen keep their places.
            let known = Set(hits.map { $0.apiType + $0.id })
            hits += TitleSearch.shared.hits(rows: later.map(\.items), query: wanted).filter { !known.contains($0.apiType + $0.id) }
        }
    }

    /// Going on to the results says the query is the one meant.
    func remember(_ core: NuvioCore) {
        guard isActive, !hits.isEmpty else { return }
        core.settings.rememberSearch(query: trimmed)
        load(core)
    }

    func forget(_ text: String, _ core: NuvioCore) {
        core.settings.forgetSearch(query: text)
        load(core)
    }

    func forgetAll(_ core: NuvioCore) {
        core.settings.forgetAllSearches()
        load(core)
    }
}

/// Search on the Cinema layout (Android CinemaSearch): letters on the left, what they find on the
/// right. The results slide over the letters as soon as focus moves to them, and back.
struct CinemaSearchView: View {
    @EnvironmentObject private var app: AppModel
    @StateObject private var model = CinemaSearchModel()
    @ObservedObject private var store = CinemaTopicsStore.shared
    @State private var pageFocus = CinemaFocus()
    @State private var artwork = FocusedArtwork()
    @State private var keysShown = true
    @State private var digits = false
    @State private var isTyping = false
    @State private var lastKey = "a"
    @FocusState private var spot: Spot?

    private enum Spot: Hashable {
        case key(String)
        case filter(CinemaSearchModel.Filter)
    }

    private static let keysWidth: CGFloat = 512
    private static let top = "search.top"
    private static let keysRow = "search.keys"
    private static let letters = "abcdefghijklmnopqrstuvwxyz".map(String.init)
    private static let signs = "1234567890-&'.!?:,@#$%+=".map(String.init)

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView(.vertical, showsIndicators: false) {
                ZStack(alignment: .topLeading) {
                    Color.clear.frame(height: 1).id(Self.top)
                    found
                        .frame(width: UIScreen.main.bounds.width, alignment: .leading)
                        .offset(x: keysShown ? Self.keysWidth : 0)
                        .focusSection()
                    queryLine
                    keys
                        .offset(x: keysShown ? 0 : -540)
                        .opacity(keysShown ? 1 : 0.02)
                        .focusSection()
                }
                .frame(width: UIScreen.main.bounds.width, alignment: .topLeading)
                .frame(minHeight: UIScreen.main.bounds.height, alignment: .top)
                .padding(.bottom, 240)
            }
            .onAppear { pageFocus.rest = { row, height in rest(proxy, row, height) } }
        }
        .ignoresSafeArea()
        .background { CinemaSearchBackdrop(artwork: artwork) }
        .background { SystemKeyboard(isShown: $isTyping, text: model.query) { model.set($0, app.core) } }
        .environment(\.cinemaFocus, pageFocus)
        .defaultFocus($spot, .key(lastKey), priority: .userInitiated)
        .onExitCommand(perform: keysShown ? nil : { backToKeys() })
        .onAppear { model.load(app.core) }
        .onChange(of: spot) { _, now in
            guard case .key(let key)? = now else { return }
            lastKey = key
            pageFocus.moved(to: Self.keysRow, height: 0)
        }
        .onChange(of: model.isActive) { _, isActive in if !isActive { artwork.url = nil } }
    }

    // MARK: Moving

    /// Each row has its place on the screen; the letters and the first row belong to the top.
    private func rest(_ proxy: ScrollViewProxy, _ row: String, _ height: CGFloat) {
        let isKeys = row == Self.keysRow
        if keysShown != isKeys {
            withAnimation(Motion.keyboard) { keysShown = isKeys }
            if !isKeys { model.remember(app.core) }
        }
        withAnimation(Motion.rest) {
            if isKeys || row == firstRow {
                proxy.scrollTo(Self.top, anchor: .top)
            } else {
                let top: CGFloat = model.isActive ? 615 : 427
                proxy.scrollTo(CinemaFocus.cards(row), anchor: UnitPoint(x: 0, y: top / (UIScreen.main.bounds.height - height)))
            }
        }
    }

    private var firstRow: String {
        if model.isActive { return "results.0" }
        if !(store.topics?.genres.isEmpty ?? true) { return "genres" }
        return (store.topics?.moods.isEmpty ?? true) ? "recent.searches" : "moods"
    }

    private func backToKeys() {
        withAnimation(Motion.keyboard) { keysShown = true }
        // The letters have to be back on screen to take focus.
        for wait in [0.05, 0.3] {
            DispatchQueue.main.asyncAfter(deadline: .now() + wait) {
                if case .key? = spot { return }
                spot = .key(lastKey)
            }
        }
    }

    /// An earlier search takes the place of the rows it was picked from, so focus goes on to the results.
    private func pick(_ text: String) {
        model.pick(text, app.core)
        for wait in [0.05, 0.3] {
            DispatchQueue.main.asyncAfter(deadline: .now() + wait) {
                if case .filter? = spot { return }
                spot = .filter(.top)
            }
        }
    }

    private func type(_ text: String) { model.set(model.query + text, app.core) }

    // MARK: The query and the letters

    private var queryLine: some View {
        HStack(spacing: 30) {
            Image(systemName: "magnifyingglass").font(.system(size: 50, weight: .semibold)).foregroundStyle(.white.opacity(0.35))
            Text(model.query.isEmpty ? "Find movies and shows" : model.query)
                .font(.system(size: 56, weight: .bold))
                .foregroundStyle(.white.opacity(model.query.isEmpty ? 0.35 : 0.62))
                .lineLimit(1)
        }
        .frame(width: 1700, height: 68, alignment: .leading)
        .offset(x: 84, y: 150)
    }

    private var keys: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 0) {
                tab("abc", isChosen: !digits) { digits = false }
                tab("123", isChosen: digits) { digits = true }
                tab("keyboard", icon: "keyboard", isChosen: false) { isTyping = true }
            }
            .padding(8)
            .frame(width: 430, height: 68)
            .liquidGlass(in: Capsule(), tint: .black.opacity(0.12))
            .padding(.leading, 9)
            .padding(.bottom, 18)

            let all = digits ? Self.signs : Self.letters
            ForEach(Array(stride(from: 0, to: all.count, by: 6)), id: \.self) { start in
                HStack(spacing: 0) {
                    ForEach(all[start..<min(start + 6, all.count)], id: \.self) { letter in
                        Button { type(letter) } label: {
                            Text(letter).font(.system(size: 45, weight: .medium)).frame(width: 74, height: 76)
                        }
                        .buttonStyle(SearchKeyStyle())
                        .focused($spot, equals: .key(letter))
                    }
                }
            }

            HStack(spacing: 0) {
                word("SPACE", key: "space") { type(" ") }
                Spacer(minLength: 0)
                Button { model.set(String(model.query.dropLast()), app.core) } label: {
                    Image(systemName: "delete.left").font(.system(size: 36)).frame(width: 78, height: 56)
                }
                .buttonStyle(SearchKeyStyle())
                .focused($spot, equals: .key("delete"))
                .accessibilityLabel("Delete")
                Spacer(minLength: 0)
                word("CLEAR", key: "clear") { model.set("", app.core) }
            }
            .padding(.leading, 18)
            .padding(.trailing, 14)
            .padding(.top, 10)
        }
        .frame(width: 446, alignment: .leading)
        .padding(.leading, 73)
        .padding(.top, 264)
    }

    private func tab(_ name: String, icon: String? = nil, isChosen: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Group {
                if let icon { Image(systemName: icon).font(.system(size: 30)) } else { Text(name).font(.system(size: 26, weight: .semibold)) }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .buttonStyle(SearchKeyStyle(isCapsule: true, isChosen: isChosen))
        .focused($spot, equals: .key(name))
        .accessibilityLabel(name == "keyboard" ? "TV keyboard" : name)
    }

    private func word(_ text: String, key: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(text).font(.system(size: 28, weight: .medium)).padding(.horizontal, 14).frame(height: 56)
        }
        .buttonStyle(SearchKeyStyle())
        .focused($spot, equals: .key(key))
    }

    // MARK: To the right of them

    @ViewBuilder
    private var found: some View {
        if model.isActive {
            VStack(alignment: .leading, spacing: 0) {
                Color.clear.frame(height: 265)
                suggestionPills.frame(height: 113, alignment: .top)
                filters.frame(height: 142, alignment: .top)
                results
            }
        } else {
            VStack(alignment: .leading, spacing: 0) {
                Rectangle().fill(.white.opacity(0.16))
                    .frame(width: keysShown ? 1248 : 1760, height: 2)
                    .padding(.leading, CinemaSize.side)
                    .padding(.top, 264)
                    .padding(.bottom, 31)
                CinemaTopicsRow(key: "genres", title: "Browse", topics: store.topics?.genres ?? [], isMood: false, onMoveLeft: backToKeys)
                CinemaTopicsRow(key: "moods", title: "Browse by Mood", topics: store.topics?.moods ?? [], isMood: true, onMoveLeft: backToKeys)
                recentRow
            }
        }
    }

    @ViewBuilder
    private var recentRow: some View {
        if !model.recent.isEmpty {
            CinemaRow(key: "recent.searches", title: "Recent searches", height: 66) {
                ForEach(Array(model.recent.enumerated()), id: \.element) { index, text in
                    HoldButton { pick(text) } label: {
                        SearchPillFace(text: text, typed: "")
                            .background(FocusReporter { pageFocus.moved(to: "recent.searches", height: 66) })
                    }
                    .buttonStyle(SearchPillStyle())
                    .environment(\.onHold, { model.forget(text, app.core) })
                    .onMoveLeft(index == 0 ? backToKeys : nil)
                    .accessibilityHint("Hold to remove")
                }
                Button {
                    backToKeys()
                    model.forgetAll(app.core)
                } label: {
                    SearchPillFace(text: "Clear history", typed: "", hasIcon: false)
                        .background(FocusReporter { pageFocus.moved(to: "recent.searches", height: 66) })
                }
                .buttonStyle(SearchPillStyle())
            }
        }
    }

    private var suggestionPills: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 20) {
                ForEach(Array(model.suggestions.enumerated()), id: \.offset) { index, text in
                    Button {
                        model.pick(text, app.core)
                    } label: {
                        SearchPillFace(text: text, typed: model.trimmed)
                            .background(FocusReporter { pageFocus.moved(to: "results.0", height: 66) })
                    }
                    .buttonStyle(SearchPillStyle())
                    .onMoveLeft(index == 0 ? backToKeys : nil)
                }
            }
            .padding(.horizontal, CinemaSize.side)
        }
        .scrollClipDisabled()
        .focusSection()
    }

    private var filters: some View {
        // From outside, only the chosen one takes focus: passing through never changes the list.
        var isInside = false
        if case .filter? = spot { isInside = true }
        return HStack(alignment: .top, spacing: 36) {
            Rectangle().fill(.white.opacity(0.16)).frame(height: 2).padding(.top, 38)
            HStack(spacing: 0) {
                ForEach(CinemaSearchModel.Filter.allCases, id: \.self) { filter in
                    Button {} label: {
                        Text(filter.rawValue)
                            .font(.system(size: 27, weight: .bold))
                            .padding(.horizontal, 30)
                            .frame(height: 66)
                            .background(FocusReporter {
                                model.filter = filter
                                pageFocus.moved(to: "results.0", height: 66)
                            })
                    }
                    .buttonStyle(SearchKeyStyle(isCapsule: true, isChosen: filter == model.filter))
                    .focused($spot, equals: .filter(filter))
                    .disabled(!isInside && filter != model.filter)
                    .onMoveLeft(filter == .top ? backToKeys : nil)
                }
            }
            .padding(6)
            .liquidGlass(in: Capsule())
            .fixedSize()
            Rectangle().fill(.white.opacity(0.16)).frame(height: 2).padding(.top, 38)
        }
        .padding(.horizontal, CinemaSize.side)
        .focusSection()
    }

    @ViewBuilder
    private var results: some View {
        let shown = model.shown
        let size = SearchResultFace.size
        if !shown.isEmpty {
            LazyVStack(alignment: .leading, spacing: CinemaSize.gap) {
                ForEach(Array(stride(from: 0, to: shown.count, by: 3)), id: \.self) { start in
                    let row = "results.\(start / 3)"
                    HStack(spacing: CinemaSize.gap) {
                        ForEach(start..<min(start + 3, shown.count), id: \.self) { index in
                            result(shown[index], of: shown, at: index, row: row)
                        }
                    }
                    .frame(height: size.height)
                    .id(CinemaFocus.cards(row))
                    .focusSection()
                }
            }
            .padding(.leading, CinemaSize.side)
        } else if model.isSearching {
            VStack(alignment: .leading, spacing: CinemaSize.gap) {
                ForEach(0..<2, id: \.self) { _ in
                    HStack(spacing: CinemaSize.gap) {
                        ForEach(0..<3, id: \.self) { _ in
                            RoundedRectangle(cornerRadius: 36, style: .continuous).fill(.white.opacity(0.08))
                                .frame(width: size.width, height: size.height)
                        }
                    }
                }
            }
            .padding(.leading, CinemaSize.side)
        } else {
            VStack(spacing: 14) {
                Text("No Results").font(.system(size: 34, weight: .semibold))
                Text("Try searching with different keywords").font(.system(size: 27)).foregroundStyle(.white.opacity(0.6))
            }
            .foregroundStyle(.white)
            // Centred in what the letters leave free.
            .frame(width: UIScreen.main.bounds.width - (keysShown ? Self.keysWidth : 0))
        }
    }

    private func result(_ item: MetaPreview, of shown: [MetaPreview], at index: Int, row: String) -> some View {
        RouteButton(route: app.route(for: item)) {
            SearchResultFace(item: item)
                .overlay(alignment: .topTrailing) {
                    if app.core.isPreviewWatched(preview: item) { WatchedBadge().padding(20) }
                }
                .background(FocusReporter {
                    TitleShelf.note(shown)
                    artwork.url = item.backdropUrl
                    pageFocus.moved(to: row, height: SearchResultFace.size.height)
                    if index >= shown.count - 6 { model.loadMore(app.core) }
                })
        }
        .buttonStyle(GlassCardStyle(cornerRadius: 36, scale: 1.03))
        .itemHoldMenu(app: app, item: item)
        .onMoveLeft(index % 3 == 0 ? backToKeys : nil)
        .accessibilityLabel(item.name)
    }
}

extension View {
    /// Left on the first of a row, where nothing lies beside it.
    @ViewBuilder
    func onMoveLeft(_ action: (() -> Void)?) -> some View {
        if let action {
            onMoveCommand { direction in if direction == .left { action() } }
        } else {
            self
        }
    }
}

// MARK: - Parts

/// The last result focus rested on lends the page its picture.
private struct CinemaSearchBackdrop: View {
    @ObservedObject var artwork: FocusedArtwork

    var body: some View {
        ZStack {
            CinemaSize.page
            FocusBackdrop(artwork: artwork).opacity(artwork.url == nil ? 0 : 1)
        }
        .ignoresSafeArea()
        .animation(Motion.artwork, value: artwork.url == nil)
    }
}

/// A title as a landscape card: the add-on's landscape poster when it has one (it carries the
/// title's lettering, so nothing is written over it), otherwise the background with the name.
private struct SearchResultFace: View {
    let item: MetaPreview
    static let size = CGSize(width: 560, height: 315)

    var body: some View {
        let hasLettering = !(item.landscapePoster ?? "").isEmpty && item.landscapePoster != item.background
        ZStack(alignment: .bottomLeading) {
            RemoteImage(url: hasLettering ? item.landscapePoster : item.backdropUrl, maxPixel: ImageLoader.wideCardSize)
                .frame(width: Self.size.width, height: Self.size.height)
                .clipped()
            if !hasLettering {
                LinearGradient(stops: [.init(color: .clear, location: 0.45), .init(color: .black.opacity(0.8), location: 1)],
                               startPoint: .top, endPoint: .bottom)
                VStack(alignment: .leading, spacing: 2) {
                    Text(item.name).font(.system(size: 28, weight: .medium))
                    Text(facts).font(.system(size: 22, weight: .medium)).foregroundStyle(.white.opacity(0.7))
                }
                .foregroundStyle(.white)
                .lineLimit(1)
                .padding(.horizontal, 28)
                .padding(.bottom, 24)
            }
        }
        .frame(width: Self.size.width, height: Self.size.height)
    }

    private var facts: String {
        let year = String((item.releaseInfo ?? "").prefix(4))
        let hasYear = year.count == 4 && year.allSatisfy(\.isNumber)
        return CinemaText.kindAndGenre(item, genres: 1) + (hasYear ? " · \(year)" : "")
    }
}

/// A suggestion or an earlier search. The part that was typed stands out.
private struct SearchPillFace: View {
    let text: String
    let typed: String
    var hasIcon = true
    @Environment(\.isFocused) private var isFocused

    var body: some View {
        HStack(spacing: 18) {
            if hasIcon { Image(systemName: "magnifyingglass").font(.system(size: 28, weight: .semibold)) }
            Text(words).font(.system(size: 34)).lineLimit(1)
        }
        .padding(.leading, 20)
        .padding(.trailing, 24)
        .frame(maxWidth: 960)
        .frame(height: 66)
        .fixedSize(horizontal: true, vertical: false)
    }

    private var words: AttributedString {
        var words = AttributedString(text)
        guard !typed.isEmpty, let match = words.range(of: typed, options: .caseInsensitive) else { return words }
        let strong = isFocused ? Color.black : Color.white
        words.foregroundColor = strong.opacity(isFocused ? 0.65 : 0.55)
        words[match].foregroundColor = strong
        words[match].font = .system(size: 34, weight: .semibold)
        return words
    }
}

private struct SearchPillStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View { Pill(configuration: configuration) }

    private struct Pill: View {
        let configuration: ButtonStyle.Configuration
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            configuration.label
                .glassControl(in: Capsule(), focused: isFocused)
                .modifier(CardWatcher(isPressed: configuration.isPressed))
                .scaleEffect(configuration.isPressed ? 0.95 : (isFocused ? 1.06 : 1))
                .animation(Motion.button(isFocused), value: isFocused)
                .animation(Motion.press, value: configuration.isPressed)
        }
    }
}

/// A letter or a tab: bare at rest, white under focus.
private struct SearchKeyStyle: ButtonStyle {
    var isCapsule = false
    var isChosen = false

    func makeBody(configuration: Configuration) -> some View {
        Key(configuration: configuration, isCapsule: isCapsule, isChosen: isChosen)
    }

    private struct Key: View {
        let configuration: ButtonStyle.Configuration
        let isCapsule: Bool
        let isChosen: Bool
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            let shape = RoundedRectangle(cornerRadius: isCapsule ? 33 : 16, style: .continuous)
            configuration.label
                .foregroundStyle(isFocused ? GlassPalette.onFocused : Color.white.opacity(isChosen ? 1 : 0.55))
                .background {
                    if isFocused {
                        shape.fill(isCapsule ? GlassPalette.focused : Color.white)
                            .shadow(color: .black.opacity(0.4), radius: 8, y: 4)
                    } else if isChosen {
                        shape.fill(Color.white.opacity(0.18))
                    }
                }
                .scaleEffect(configuration.isPressed ? 0.92 : 1)
                .animation(Motion.press, value: configuration.isPressed)
        }
    }
}

/// The Apple TV's own keyboard, for other languages, dictation and typing on an iPhone.
private struct SystemKeyboard: UIViewRepresentable {
    @Binding var isShown: Bool
    let text: String
    let onText: (String) -> Void

    /// Opened from code only: the remote never stops on it.
    final class Field: UITextField {
        override var canBecomeFocused: Bool { false }
    }

    final class Coordinator: NSObject, UITextFieldDelegate {
        var parent: SystemKeyboard
        init(_ parent: SystemKeyboard) { self.parent = parent }

        @objc func changed(_ field: UITextField) { parent.onText(field.text ?? "") }

        func textFieldDidEndEditing(_ field: UITextField) {
            parent.isShown = false
            parent.onText(field.text ?? "")
        }

        func textFieldShouldReturn(_ field: UITextField) -> Bool {
            field.resignFirstResponder()
            return true
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> Field {
        let field = Field(frame: CGRect(x: 0, y: 0, width: 1, height: 1))
        field.alpha = 0.02
        field.placeholder = "Find movies and shows"
        field.autocorrectionType = .no
        field.returnKeyType = .search
        field.delegate = context.coordinator
        field.addTarget(context.coordinator, action: #selector(Coordinator.changed(_:)), for: .editingChanged)
        return field
    }

    func updateUIView(_ field: Field, context: Context) {
        context.coordinator.parent = self
        guard isShown, !field.isFirstResponder else { return }
        field.text = text
        DispatchQueue.main.async { field.becomeFirstResponder() }
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: Field, context: Context) -> CGSize? { CGSize(width: 1, height: 1) }
}
