import SwiftUI
import NuvioShared

/// Search in the look of the Home layout.
struct SearchView: View {
    @EnvironmentObject private var app: AppModel

    var body: some View {
        if app.settings.homeLayout == AppSettings.companion.LAYOUT_CINEMA {
            CinemaSearchView()
        } else {
            ClassicSearchView()
        }
    }
}

struct ClassicSearchView: View {
    @EnvironmentObject private var app: AppModel
    @State private var query = ""
    @State private var results: [CatalogRow] = []
    /// Matches on Jellyfin / Emby servers (works without any add-on).
    @State private var serverResults: [AppModel.ServerFavorites] = []
    @State private var isSearching = false
    @State private var searchedQuery = ""

    var body: some View {
        ScrollView(.vertical) {
            LazyVStack(alignment: .leading, spacing: 30) {
                if isSearching {
                    GlassSpinner().frame(maxWidth: .infinity).padding(60)
                } else if results.isEmpty && serverResults.isEmpty && !searchedQuery.isEmpty {
                    MessageView(title: "No results for “\(searchedQuery)”", systemImage: "magnifyingglass")
                }
                ForEach(serverResults) { group in
                    MetaRowView(title: group.serverName, items: group.items)
                }
                ForEach(results, id: \.stableKey) { row in
                    MetaRowView(title: row.displayTitle, items: row.items)
                }
            }
            .padding(.vertical, 40)
        }
        .searchable(text: $query, prompt: "Movies, shows…")
        .task(id: query) {
            // Debounce typing on the on-screen keyboard.
            try? await Task.sleep(nanoseconds: 600_000_000)
            guard !Task.isCancelled else { return }
            await run(query)
        }
    }

    @MainActor
    private func run(_ text: String) async {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed != searchedQuery else { return }
        guard !trimmed.isEmpty else {
            results = []
            serverResults = []
            searchedQuery = ""
            return
        }
        isSearching = true
        defer { isSearching = false }
        let rows = (try? await app.core.search(query: trimmed)) ?? []
        var fromServers: [AppModel.ServerFavorites] = []
        for server in app.core.mediaServers.servers {
            let items = (try? await app.core.mediaServers.search(server: server, query: trimmed, limit: 40)) ?? []
            if !items.isEmpty { fromServers.append(AppModel.ServerFavorites(id: server.id, serverName: server.name, items: items)) }
        }
        // Ignore stale responses if the user kept typing.
        guard trimmed == query.trimmingCharacters(in: .whitespacesAndNewlines) else { return }
        results = rows
        serverResults = fromServers
        searchedQuery = trimmed
    }
}
