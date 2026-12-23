import SwiftUI
import NuvioShared

struct LibraryView: View {
    @EnvironmentObject private var app: AppModel
    private var columns: [GridItem] { PosterGrid.columns(landscape: app.settings.modernLandscapePosters) }

    /// Titles that are also a Jellyfin / Emby favourite show only under that server's favourites
    /// (adding to the Library with a server connected favourites it there).
    private var localItems: [SavedItem] {
        let onServer = app.serverFavoriteIds
        guard !onServer.isEmpty else { return app.library }
        let names = app.serverFavoriteNames
        return app.library.filter { item in
            !onServer.contains(item.id) &&
                !names.contains(AppModel.nameKey(name: item.name, isMovie: item.type == "movie"))
        }
    }

    private var watchlistItems: [MetaPreview] { withoutServerFavorites(app.traktWatchlist) }

    private func withoutServerFavorites(_ items: [MetaPreview]) -> [MetaPreview] {
        let onServer = app.serverFavoriteIds
        guard !onServer.isEmpty else { return items }
        return items.filter { !onServer.contains($0.id) && !($0.imdbId.map(onServer.contains) ?? false) }
    }

    var body: some View {
        let saved = localItems
        let watchlist = watchlistItems
        Group {
        if saved.isEmpty && watchlist.isEmpty && !app.core.mdbListTracker.isConnected && app.serverFavorites.isEmpty {
            VStack(spacing: 30) {
                MessageView(
                    title: "Your library is empty",
                    message: "Use “Add to Library” on any title to keep it here. Connect Trakt or MDBList in Settings to see your watchlist.",
                    systemImage: "bookmark"
                )
                NavigationLink("Release calendar") { CalendarView() }
            }
        } else {
            ScrollView {
                VStack(alignment: .leading, spacing: 40) {
                    NavigationLink { CalendarView() } label: {
                        Label("Release calendar", systemImage: "calendar")
                    }
                    .padding(.horizontal, 60)
                    if !saved.isEmpty {
                        let savedShelf = saved.map { $0.toPreview() }
                        Text("Saved on this Apple TV").font(.headline).padding(.horizontal, 60)
                        LazyVGrid(columns: columns, spacing: 50) {
                            ForEach(saved, id: \.id) { item in
                                PosterCard(item: item.toPreview(), shelf: savedShelf)
                            }
                        }
                        .padding(.horizontal, 60)
                    }
                    if !watchlist.isEmpty {
                        Text("Trakt watchlist").font(.headline).padding(.horizontal, 60)
                        LazyVGrid(columns: columns, spacing: 50) {
                            ForEach(watchlist, id: \.id) { item in
                                PosterCard(item: item, shelf: watchlist)
                            }
                        }
                        .padding(.horizontal, 60)
                    }
                    if app.core.mdbListTracker.isConnected {
                        MdbListLibrarySection(columns: columns)
                    }
                    // Favourites on Jellyfin / Emby servers.
                    ForEach(app.serverFavorites) { group in
                        Text("Favourites · \(group.serverName)").font(.headline).padding(.horizontal, 60)
                        LazyVGrid(columns: columns, spacing: 50) {
                            ForEach(group.items, id: \.id) { item in
                                PosterCard(item: item, shelf: group.items)
                            }
                        }
                        .padding(.horizontal, 60)
                    }
                }
                .padding(.vertical, 60)
            }
        }
        }
        // Server favourites change on the server, so re-read them whenever the tab opens.
        .task { await app.reloadServerFavorites() }
    }
}
