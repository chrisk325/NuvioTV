import SwiftUI
import NuvioShared

/// What a page of shelves shows, and the colour of the tile it was opened from.
struct ShelfPage: Hashable {
    enum Source: Hashable {
        case movies
        case genre(String)
        case catalog(CatalogSlot)
    }

    let source: Source
    let title: String
    let tint: Int
}

/// A genre, a mood, all movies or one catalog: a wide header with its name, then shelves of posters
/// (Android CinemaShelvesScreen). The first shelf is numbered.
struct CinemaShelvesView: View {
    @EnvironmentObject private var app: AppModel
    let page: ShelfPage

    private struct Shelf: Identifiable {
        let id: String
        let title: String
        let items: [MetaPreview]
        let more: Route?
    }

    @State private var focus = CinemaFocus()
    @State private var found: [Int: Shelf] = [:]
    @State private var isLoading = true
    // A single catalog, page by page.
    @State private var items: [MetaPreview] = []
    @State private var nextSkip: Int32 = 0
    @State private var hasMore = true
    @State private var isPaging = false

    var body: some View {
        let shelves = self.shelves
        ScrollViewReader { proxy in
            ScrollView(.vertical, showsIndicators: false) {
                VStack(alignment: .leading, spacing: 0) {
                    header(shelves.first)
                    ForEach(Array(shelves.enumerated()), id: \.element.id) { index, shelf in
                        CinemaTitlesRow(key: shelf.id, title: shelf.title,
                                        items: index == 0 ? Array(shelf.items.prefix(10)) : shelf.items,
                                        kind: index == 0 ? .numbered : .growing, more: shelf.more,
                                        onReachEnd: index == shelves.count - 1 ? { _ = Task { await loadPage() } } : nil)
                    }
                }
                .padding(.bottom, 240)
            }
            .onAppear {
                focus.rest = { row, height in
                    // The header stays in view above the first shelf.
                    CinemaHomeView.rest(proxy, row, height, centre: row == self.shelves.first?.id ? 674 : nil)
                }
            }
        }
        .ignoresSafeArea()
        .background(Color.black.ignoresSafeArea())
        .overlay {
            if shelves.isEmpty {
                if isLoading {
                    GlassSpinner()
                } else {
                    VStack(spacing: 30) {
                        MessageView(title: page.title, message: "Nothing here in your add-ons right now.", systemImage: "square.stack")
                        Button("Try again") { Task { await load() } }
                    }
                }
            }
        }
        .environment(\.cinemaFocus, focus)
        .task { if found.isEmpty && items.isEmpty { await load() } }
    }

    private var shelves: [Shelf] {
        guard case .catalog = page.source else {
            // Two add-ons often carry the same list; the second copy adds nothing.
            var seen = Set<[String]>()
            return found.keys.sorted().compactMap { found[$0] }.filter { seen.insert($0.items.prefix(6).map(\.id)).inserted }
        }
        // The first ten numbered, then stable ranges as more pages arrive.
        guard !items.isEmpty else { return [] }
        var list = [Shelf(id: "shelf.0", title: page.title, items: Array(items.prefix(10)), more: nil)]
        for start in stride(from: 10, to: items.count, by: 20) {
            let group = Array(items[start..<min(start + 20, items.count)])
            list.append(Shelf(id: "shelf.\(start)", title: "\(page.title) · \(start + 1)–\(start + group.count)", items: group, more: nil))
        }
        return list
    }

    private func header(_ first: Shelf?) -> some View {
        let picture = first?.items.first { $0.background != nil || $0.landscapePoster != nil }?.backdropUrl
        return ZStack {
            RemoteImage(url: picture, placeholder: false)
                .frame(width: UIScreen.main.bounds.width, height: 430, alignment: .top)
                .clipped()
            CinemaTint.wash(page.tint).opacity(0.8)
            LinearGradient(stops: [.init(color: .clear, location: 0.35), .init(color: .black, location: 1)],
                           startPoint: .top, endPoint: .bottom)
            Text(page.title)
                .font(.system(size: 64, weight: .bold))
                .foregroundStyle(.white)
                .lineLimit(1)
                .padding(.horizontal, CinemaSize.side)
        }
        .frame(height: 430)
    }

    // MARK: Loading

    @MainActor
    private func load() async {
        isLoading = true
        defer { isLoading = false }
        let genre: String
        switch page.source {
        case .catalog:
            hasMore = true
            await loadPage()
            return
        case .movies: genre = ""
        case .genre(let name): genre = name
        }
        let wanted = app.core.cinemaShelves(genre: genre)
        // Three at a time, shown as they come in.
        for start in stride(from: 0, to: wanted.count, by: 3) {
            await withTaskGroup(of: Void.self) { group in
                for index in start..<min(start + 3, wanted.count) {
                    group.addTask { @MainActor in await fetch(wanted[index], at: index) }
                }
            }
            if Task.isCancelled { return }
        }
    }

    @MainActor
    private func fetch(_ shelf: CatalogShelf, at index: Int) async {
        guard let row = try? await app.core.loadCatalogFiltered(slot: shelf.slot, skip: 0, genre: shelf.genre),
              !row.items.isEmpty else { return }
        found[index] = Shelf(id: shelf.slot.key, title: shelf.slot.titleFor(items: row.items), items: row.items,
                             more: row.hasMore ? .catalog(shelf.slot) : nil)
    }

    @MainActor
    private func loadPage() async {
        guard case .catalog(let slot) = page.source, hasMore, !isPaging else { return }
        isPaging = true
        defer { isPaging = false }
        guard let row = try? await app.core.loadCatalog(slot: slot, skip: nextSkip) else {
            hasMore = false
            return
        }
        let known = Set(items.map(\.id))
        let fresh = row.items.filter { !known.contains($0.id) }
        items += fresh
        hasMore = row.hasMore && !fresh.isEmpty
        nextSkip = row.nextSkip
    }
}
