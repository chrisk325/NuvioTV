import SwiftUI
import UIKit
import CoreImage
import ImageIO
import CryptoKit
import NuvioShared

/// Artwork loaded through [ImageLoader]. Unlike AsyncImage it keeps a memory cache, so cards
/// recycled by lazy rows don't come back blank, and retries a load cancelled mid-flight.
/// Images are decoded off the main thread at no more than [maxPixel] on their longest side,
/// so a 3000 px add-on poster doesn't cost a full-size bitmap per card while scrolling.
struct RemoteImage: View {
    let url: String?
    var contentMode: ContentMode = .fill
    var maxPixel: CGFloat = ImageLoader.fullSize
    /// A grey pane until the picture is there.
    var placeholder = true
    @State private var image: UIImage?
    @State private var loadedUrl: String?

    var body: some View {
        ZStack {
            // From memory it is there in the first frame.
            if let image = loadedUrl == url ? image : url.flatMap({ ImageLoader.shared.cached($0, maxPixel: maxPixel) }) {
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: contentMode)
            } else if contentMode == .fill, placeholder {
                // Placeholder only while artwork loads, and never behind logos (.fit), whose
                // transparent areas would otherwise show it as a grey box.
                Rectangle().fill(Color.white.opacity(0.08))
            }
        }
        .task(id: url) {
            guard let url else { image = nil; loadedUrl = nil; return }
            if let cached = ImageLoader.shared.cached(url, maxPixel: maxPixel) {
                image = cached; loadedUrl = url
                return
            }
            if let loaded = await ImageLoader.shared.load(url, maxPixel: maxPixel), !Task.isCancelled {
                image = loaded; loadedUrl = url
            }
        }
    }
}

/// Downloaded image files in the app's own folder in Caches (one file per address, named by its
/// SHA-256). Reads touch the file's date, so trimming past [limit] removes the least recently
/// used first. Writes, trimming and clearing run one at a time on a background queue.
final class DiskImageCache: @unchecked Sendable {
    private let directory: URL
    private let limit: Int
    private let queue = DispatchQueue(label: "nuvio.imagecache", qos: .utility)
    private var writesSinceTrim = 0

    init(limit: Int) {
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        directory = caches.appendingPathComponent("Artwork", isDirectory: true)
        self.limit = limit
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        queue.async { self.trim() }
    }

    private func file(_ key: String) -> URL {
        let digest = SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
        return directory.appendingPathComponent(digest)
    }

    func read(_ key: String) -> Data? {
        let url = file(key)
        guard let data = try? Data(contentsOf: url), !data.isEmpty else { return nil }
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path)
        return data
    }

    func write(_ data: Data, for key: String) {
        queue.async {
            let fm = FileManager.default
            try? fm.createDirectory(at: self.directory, withIntermediateDirectories: true)
            try? data.write(to: self.file(key), options: .atomic)
            self.writesSinceTrim += 1
            if self.writesSinceTrim >= 100 {
                self.writesSinceTrim = 0
                self.trim()
            }
        }
    }

    /// Bytes of all saved files.
    func totalSize() async -> Int {
        await withCheckedContinuation { continuation in
            queue.async { continuation.resume(returning: self.entries().reduce(0) { $0 + $1.size }) }
        }
    }

    /// Deletes every saved file (the folder is made again, empty).
    func removeAll() async {
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            queue.async {
                let fm = FileManager.default
                try? fm.removeItem(at: self.directory)
                try? fm.createDirectory(at: self.directory, withIntermediateDirectories: true)
                self.writesSinceTrim = 0
                continuation.resume()
            }
        }
    }

    private struct Entry {
        let url: URL
        let size: Int
        let date: Date
    }

    private func entries() -> [Entry] {
        let keys: [URLResourceKey] = [.fileSizeKey, .contentModificationDateKey, .isRegularFileKey]
        guard let urls = try? FileManager.default.contentsOfDirectory(
            at: directory, includingPropertiesForKeys: keys, options: [.skipsHiddenFiles]
        ) else { return [] }
        return urls.compactMap { url in
            guard let values = try? url.resourceValues(forKeys: Set(keys)), values.isRegularFile == true else { return nil }
            return Entry(url: url, size: values.fileSize ?? 0, date: values.contentModificationDate ?? .distantPast)
        }
    }

    /// Over the limit: removes the least recently used files down to 80 % of it.
    private func trim() {
        let all = entries()
        var total = all.reduce(0) { $0 + $1.size }
        guard total > limit else { return }
        let target = limit / 10 * 8
        for entry in all.sorted(by: { $0.date < $1.date }) {
            if total <= target { break }
            try? FileManager.default.removeItem(at: entry.url)
            total -= entry.size
        }
    }
}

/// Shared poster/backdrop loader: in-memory + on-disk cache, a browser-like User-Agent (some
/// add-on image hosts reject the default one) and tolerant URL parsing. Decodes with ImageIO
/// straight to the needed size on a background thread, and shares in-flight downloads.
final class ImageLoader: @unchecked Sendable {
    static let shared = ImageLoader()
    /// Cap for full-screen artwork (backdrops, heroes).
    static let fullSize: CGFloat = 1920
    /// Portrait posters / cards.
    static let cardSize: CGFloat = 720
    /// Landscape cards and episode thumbnails.
    static let wideCardSize: CGFloat = 960

    private let memory = NSCache<NSString, UIImage>()
    /// Downloaded artwork on disk (posters, backdrops, logos, GIFs): the app's own folder in
    /// Caches, up to 2 GB (tvOS also empties Caches by itself when storage runs low).
    private let disk = DiskImageCache(limit: 2 * 1024 * 1024 * 1024)
    private let session: URLSession
    private let lock = NSLock()
    private var inFlight: [String: Task<Data?, Never>] = [:]
    private let ciContext = CIContext(options: [.useSoftwareRenderer: false])

    private init() {
        memory.totalCostLimit = 300 * 1024 * 1024
        let config = URLSessionConfiguration.default
        // Files are kept by [disk], not by URLCache (whose "remove all" doesn't reliably free the
        // space, so clearing it seemed to do nothing).
        config.urlCache = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.timeoutIntervalForRequest = 30
        config.httpMaximumConnectionsPerHost = 6
        config.httpAdditionalHeaders = [
            "Accept": "image/avif,image/webp,image/png,image/jpeg,image/*;q=0.8,*/*;q=0.5",
        ]
        session = URLSession(configuration: config)
        // Earlier versions kept artwork in the system URL cache: emptied once, so it isn't left behind.
        let migratedKey = "imageCache.ownFolder.v1"
        if !UserDefaults.standard.bool(forKey: migratedKey) {
            URLCache.shared.removeAllCachedResponses()
            UserDefaults.standard.set(true, forKey: migratedKey)
        }
    }

    private func key(_ url: String, _ maxPixel: CGFloat) -> NSString { NSString(string: "\(Int(maxPixel))|\(url)") }

    /// Bytes of downloaded artwork kept on disk (the files actually there).
    func diskUsage() async -> Int { await disk.totalSize() }

    /// Settings > About "Clear image cache": deletes every downloaded image file and drops every
    /// decoded image held in memory. Artwork on screen stays until it's shown again, then
    /// downloads anew.
    func clearCache() async {
        memory.removeAllObjects()
        await disk.removeAll()
    }

    /// The raw file (for animated GIFs, decoded by the caller), through the same cache.
    func fileData(_ raw: String) async -> Data? { await data(raw) }

    func cached(_ url: String, maxPixel: CGFloat = ImageLoader.fullSize) -> UIImage? {
        memory.object(forKey: key(url, maxPixel))
    }

    func load(_ raw: String, maxPixel: CGFloat = ImageLoader.fullSize) async -> UIImage? {
        let cacheKey = key(raw, maxPixel)
        if let hit = memory.object(forKey: cacheKey) { return hit }
        guard let data = await data(raw), !Task.isCancelled else { return nil }
        guard let image = Self.decode(data, maxPixel: maxPixel) else { return nil }
        memory.setObject(image, forKey: cacheKey, cost: Self.cost(image))
        return image
    }

    private func blurKey(_ raw: String, _ radius: Double) -> NSString { NSString(string: "blur\(Int(radius))|\(raw)") }

    /// [blurred], when it has been made already.
    func cachedBlur(_ raw: String, radius: Double = 10) -> UIImage? { memory.object(forKey: blurKey(raw, radius)) }

    /// A small, pre-blurred copy of the artwork for full-screen ambient backdrops: blurring once
    /// here is far cheaper than a live full-screen blur re-rendered on every focus change.
    func blurred(_ raw: String, radius: Double = 10) async -> UIImage? {
        let cacheKey = blurKey(raw, radius)
        if let hit = memory.object(forKey: cacheKey) { return hit }
        guard let data = await data(raw), !Task.isCancelled,
              let small = Self.decode(data, maxPixel: 640)?.cgImage else { return nil }
        let input = CIImage(cgImage: small)
        guard let filter = CIFilter(name: "CIGaussianBlur") else { return nil }
        filter.setValue(input.clampedToExtent(), forKey: kCIInputImageKey)
        filter.setValue(radius, forKey: kCIInputRadiusKey)
        guard let output = filter.outputImage?.cropped(to: input.extent),
              let cg = ciContext.createCGImage(output, from: input.extent) else { return nil }
        let image = UIImage(cgImage: cg)
        memory.setObject(image, forKey: cacheKey, cost: Self.cost(image))
        return image
    }

    /// One download per URL at a time; later callers wait for the same request.
    private func data(_ raw: String) async -> Data? {
        guard let url = Self.parse(raw) else { return nil }
        let session = self.session
        let disk = self.disk
        let task: Task<Data?, Never> = lock.withLock {
            if let existing = inFlight[raw] { return existing }
            let created = Task.detached(priority: .userInitiated) { () -> Data? in
                if let saved = disk.read(raw) { return saved }
                for attempt in 0..<2 {
                    do {
                        // The app-wide User-Agent (Settings > About > Network), else kuviotvos/1.0.0.
                        var request = URLRequest(url: url)
                        request.setValue(AppUserAgent.shared.orDefault(fallback: NuvioUserAgent.default),
                                         forHTTPHeaderField: "User-Agent")
                        let (data, response) = try await session.data(for: request)
                        if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) { return nil }
                        if !data.isEmpty { disk.write(data, for: raw) }
                        return data
                    } catch {
                        if attempt == 1 { return nil }
                        try? await Task.sleep(nanoseconds: 400_000_000)
                    }
                }
                return nil
            }
            inFlight[raw] = created
            return created
        }
        let result = await task.value
        lock.withLock { inFlight[raw] = nil }
        return result
    }

    /// Decodes (and downsamples) to a ready-to-draw bitmap; falls back to UIImage for formats
    /// ImageIO can't thumbnail.
    private static func decode(_ data: Data, maxPixel: CGFloat) -> UIImage? {
        let sourceOptions = [kCGImageSourceShouldCache: false] as CFDictionary
        if let source = CGImageSourceCreateWithData(data as CFData, sourceOptions) {
            let options = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceShouldCacheImmediately: true,
                kCGImageSourceThumbnailMaxPixelSize: maxPixel,
            ] as CFDictionary
            if let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options) {
                return UIImage(cgImage: cg)
            }
        }
        guard let image = UIImage(data: data) else { return nil }
        return image.preparingForDisplay() ?? image
    }

    private static func cost(_ image: UIImage) -> Int {
        guard let cg = image.cgImage else { return 1 }
        return cg.bytesPerRow * cg.height
    }

    /// Accepts protocol-relative ("//host/x.jpg") and unencoded URLs (spaces, "|", unicode).
    static func parse(_ raw: String) -> URL? {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return nil }
        if s.hasPrefix("//") { s = "https:" + s }
        if let url = URL(string: s), url.scheme != nil, url.host != nil { return url }
        if let encoded = s.addingPercentEncoding(withAllowedCharacters: .urlFragmentAllowed.union(CharacterSet(charactersIn: "#%"))),
           let url = URL(string: encoded), url.scheme != nil { return url }
        return nil
    }
}

/// Artwork that always covers the whole screen, edge to edge (safe areas included), cropped
/// to fill. Used behind details, Modern home and the Classic focus backdrop.
struct FullScreenBackdrop<Overlay: View>: View {
    let url: String?
    var opacity: Double = 1
    /// Crossfade when the artwork changes (off for the Modern home hero).
    var animated = true
    @ViewBuilder var overlay: () -> Overlay

    var body: some View {
        GeometryReader { geo in
            ZStack {
                Color.black
                if let url {
                    RemoteImage(url: url)
                        .frame(width: geo.size.width, height: geo.size.height)
                        .clipped()
                        .opacity(opacity)
                        .id(url)
                        .transition(.opacity)
                }
                overlay()
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .ignoresSafeArea()
        .animation(animated ? .easeInOut(duration: 0.5) : nil, value: url)
    }
}

extension FullScreenBackdrop where Overlay == EmptyView {
    init(url: String?, opacity: Double = 1) {
        self.init(url: url, opacity: opacity) { EmptyView() }
    }
}

extension UIImage {
    /// The picture's overall colour (Android samples the card the same way).
    var averageColor: UIColor? {
        guard let cg = cgImage else { return nil }
        var pixel = [UInt8](repeating: 0, count: 4)
        let drawn = pixel.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(data: buffer.baseAddress, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4,
                                          space: CGColorSpaceCreateDeviceRGB(),
                                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
            context.interpolationQuality = .medium
            context.draw(cg, in: CGRect(x: 0, y: 0, width: 1, height: 1))
            return true
        }
        guard drawn else { return nil }
        return UIColor(red: CGFloat(pixel[0]) / 255, green: CGFloat(pixel[1]) / 255, blue: CGFloat(pixel[2]) / 255, alpha: 1)
    }
}

/// Calls [onFocus] when the enclosing focusable (card button) gains focus.
struct FocusReporter: View {
    @Environment(\.isFocused) private var isFocused
    let onFocus: () -> Void

    var body: some View {
        Color.clear
            .onChange(of: isFocused) { _, focused in
                if focused { onFocus() }
            }
    }
}

/// The hold menu of catalog / library cards.
struct ItemHoldMenu: ViewModifier {
    let app: AppModel
    let item: MetaPreview
    @Environment(\.openRoute) private var openRoute

    @ViewBuilder
    func body(content: Content) -> some View {
        if app.core.mediaServers.isCollection(preview: item) {
            content
        } else {
            content.holdMenu(item.name, artwork: item.poster, items: items)
        }
    }

    private func items() -> [HoldMenuItem] {
        let watched = app.core.isPreviewWatched(preview: item)
        let isMovie = item.apiType == "movie"
        var items = HoldMenuItem.opening(item, details: .detail(item), openRoute)
        items.append(.library(item, app))
        items.append(HoldMenuItem(
            title: isMovie ? (watched ? "Mark as unwatched" : "Mark as watched") : (watched ? "Mark show as unwatched" : "Mark show as watched"),
            icon: watched ? "eye.slash" : "eye"
        ) {
            if isMovie {
                app.core.setPreviewWatched(preview: item, isWatched: !watched)
            } else {
                // Shows: loads the episode list and marks every episode (Android toggleSeriesWatched).
                Task { @MainActor in try? await app.core.setSeriesWatched(preview: item, isWatched: !watched) }
            }
        })
        if app.continueWatching.contains(where: { $0.contentId == item.id }) {
            items.append(.removeProgress(item.id, app))
        }
        return items
    }
}

extension HoldMenuItem {
    /// Play and Go to details, first in every title's menu.
    @MainActor
    static func opening(_ title: MetaPreview, details: Route, _ openRoute: RouteOpener) -> [HoldMenuItem] {
        [HoldMenuItem(title: "Play", icon: "play.fill") {
             CardExpand.shared.open(.detailPlay(title)) { openRoute(.detailPlay(title)) }
         },
         HoldMenuItem(title: "Go to details", icon: "info.circle") {
             CardExpand.shared.open(details) { openRoute(details) }
         }]
    }

    @MainActor
    static func library(_ title: MetaPreview, _ app: AppModel) -> HoldMenuItem {
        let saved = app.isInLibrary(title.id)
        return HoldMenuItem(title: saved ? "Remove from Library" : "Add to Library",
                            icon: saved ? "bookmark.slash" : "bookmark", startsGroup: true) { app.toggleLibrary(preview: title) }
    }

    @MainActor
    static func removeProgress(_ id: String, _ app: AppModel) -> HoldMenuItem {
        HoldMenuItem(title: "Remove from Continue Watching", icon: "xmark.circle", startsGroup: true) {
            app.core.removeProgress(contentId: id)
        }
    }
}

/// Poster card used in every row and grid. Navigates to the detail screen.
struct PosterCard: View {
    @EnvironmentObject private var app: AppModel
    let item: MetaPreview
    /// The row or grid this card is in: Left / Right on its details page move through it.
    var shelf: [MetaPreview] = []
    var width: CGFloat = 220
    var onFocus: ((MetaPreview) -> Void)? = nil
    var onMoveUp: (() -> Void)? = nil
    /// Details page: the focus value this card answers to.
    var anchor: DetailAnchor? = nil

    private var height: CGFloat {
        let ratio = CGFloat(item.posterShape.aspectRatio())
        return width / max(ratio, 0.1)
    }

    var body: some View {
        // Landscape posters (Settings > Home) switch every poster card in the app, as on Android.
        if app.settings.modernLandscapePosters {
            LandscapeCard(item: item, shelf: shelf, width: PosterGrid.landscapeWidth, onFocus: onFocus, onMoveUp: onMoveUp, anchor: anchor)
        } else {
            portrait
        }
    }

    private var portrait: some View {
        // Room for the focused poster's lift so it doesn't touch the title.
        VStack(alignment: .leading, spacing: 28) {
            RouteButton(route: app.route(for: item)) {
                ZStack {
                    RemoteImage(url: item.poster ?? item.backdropUrl, maxPixel: ImageLoader.cardSize)
                    if item.poster == nil && item.backdropUrl == nil {
                        Text(item.name)
                            .font(.caption)
                            .multilineTextAlignment(.center)
                            .padding()
                    }
                }
                .frame(width: width, height: height)
                .clipped()
                .overlay(alignment: .topTrailing) {
                    if app.core.isPreviewWatched(preview: item) { WatchedBadge().padding(10) }
                }
                .background(FocusReporter { TitleShelf.note(shelf); onFocus?(item) })
            }
            .buttonStyle(GlassCardStyle())
            .detailAnchor(anchor)
            .onMoveUp(onMoveUp)
            .itemHoldMenu(app: app, item: item)

            Text(item.name)
                .font(.caption)
                .lineLimit(1)
                .frame(width: width, alignment: .leading)
                .foregroundStyle(.secondary)
        }
    }
}

/// Grid columns and card sizes for portrait vs landscape posters.
enum PosterGrid {
    static let portraitWidth: CGFloat = 220
    static let landscapeWidth: CGFloat = 400

    static func columns(landscape: Bool) -> [GridItem] {
        landscape
            ? Array(repeating: GridItem(.fixed(landscapeWidth), spacing: 40), count: 4)
            : Array(repeating: GridItem(.fixed(portraitWidth), spacing: 40), count: 7)
    }
}

extension MetaPreview {
    /// Artwork for 16:9 cards, in Android ContentCard's order: the add-on's landscape poster,
    /// then its background, then its poster.
    var landscapeArtwork: String? { landscapePoster ?? background ?? poster }
}

/// Check mark on cards of watched movies and fully watched shows (local, Trakt, Simkl, AniList,
/// Nuvio account).
struct WatchedBadge: View {
    var body: some View {
        Image(systemName: "checkmark")
            .font(.system(size: 18, weight: .heavy))
            .foregroundStyle(.white)
            .frame(width: 36, height: 36)
            .liquidGlass(in: Circle(), tint: .black.opacity(0.35))
            .accessibilityLabel("Watched")
    }
}

/// 16:9 card with the title on it (Modern layout rows with landscape posters on).
struct LandscapeCard: View {
    @EnvironmentObject private var app: AppModel
    let item: MetaPreview
    var shelf: [MetaPreview] = []
    var width: CGFloat = 420
    var onFocus: ((MetaPreview) -> Void)? = nil
    var onMoveUp: (() -> Void)? = nil
    var anchor: DetailAnchor? = nil

    var body: some View {
        RouteButton(route: app.route(for: item)) {
            ZStack(alignment: .bottomLeading) {
                RemoteImage(url: item.landscapeArtwork, maxPixel: ImageLoader.wideCardSize)
                LinearGradient(colors: [.clear, .black.opacity(0.75)], startPoint: .center, endPoint: .bottom)
                if let logo = item.logo {
                    RemoteImage(url: logo, contentMode: .fit)
                        .frame(maxWidth: width * 0.55, maxHeight: 70, alignment: .bottomLeading)
                        .padding(16)
                } else {
                    Text(item.name).font(.headline).lineLimit(2).padding(16)
                }
            }
            .frame(width: width, height: width * 9 / 16)
            .clipped()
            .overlay(alignment: .topTrailing) {
                if app.core.isPreviewWatched(preview: item) { WatchedBadge().padding(12) }
            }
            .background(FocusReporter { TitleShelf.note(shelf); onFocus?(item) })
        }
        .buttonStyle(GlassCardStyle())
        .detailAnchor(anchor)
        .onMoveUp(onMoveUp)
        .itemHoldMenu(app: app, item: item)
    }
}

/// Horizontal row of poster (or landscape) cards with a header.
struct MetaRowView: View {
    let title: String
    let items: [MetaPreview]
    var seeAll: Route? = nil
    var landscape = false
    var onFocus: ((MetaPreview) -> Void)? = nil
    var onReachEnd: (() -> Void)? = nil
    /// Up on any card in the row (details page rows jump to an anchor above).
    var onMoveUp: (() -> Void)? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            // "See all" sits right after the catalog name, not at the far edge.
            if !title.isEmpty || seeAll != nil {
            HStack(alignment: .center, spacing: 24) {
                Text(title).font(.headline)
                if let seeAll {
                    RouteButton(route: seeAll) {
                        HStack(spacing: 6) {
                            Text("See all")
                            Image(systemName: "chevron.right")
                        }
                    }
                    .buttonStyle(SeeAllButtonStyle())
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 60)
            }

            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 40) {
                    ForEach(Array(items.enumerated()), id: \.offset) { index, item in
                        Group {
                            if landscape {
                                LandscapeCard(item: item, shelf: items, onFocus: onFocus, onMoveUp: onMoveUp)
                            } else {
                                PosterCard(item: item, shelf: items, onFocus: onFocus, onMoveUp: onMoveUp)
                            }
                        }
                        .onAppear {
                            if index == items.count - 1 { onReachEnd?() }
                        }
                    }
                }
                .padding(.horizontal, 60)
                .padding(.vertical, 30)
            }
        }
        .focusSection()
    }
}

/// Small pill of glass for "See all" next to a row title.
struct SeeAllButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        GlassCapsuleButtonStyle(compact: true).makeBody(configuration: configuration)
    }
}

struct LoadingView: View {
    var label: String = "Loading…"
    var body: some View {
        VStack(spacing: 20) {
            ProgressView()
            Text(label).foregroundStyle(.secondary)
        }
        .padding(.horizontal, 60)
        .padding(.vertical, 40)
        .glassPanel()
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

struct MessageView: View {
    let title: String
    var message: String? = nil
    var systemImage: String = "exclamationmark.triangle"

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: systemImage).font(.largeTitle)
            Text(title).font(.headline)
            if let message {
                Text(message)
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: 1000)
            }
        }
        .padding(.horizontal, 70)
        .padding(.vertical, 46)
        .glassPanel()
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(40)
    }
}

extension Meta {
    /// "2021 · 2h 10m · PG-13 · Drama, Thriller" (ratings show as logos in RatingsRow).
    var infoLine: String {
        var parts: [String] = []
        if let releaseInfo, !releaseInfo.isEmpty { parts.append(releaseInfo) }
        if let runtime, !runtime.isEmpty { parts.append(RuntimeText.pretty(runtime)) }
        if let ageRating, !ageRating.isEmpty { parts.append(ageRating) }
        if !genres.isEmpty { parts.append(genres.prefix(3).joined(separator: ", ")) }
        return parts.joined(separator: "  ·  ")
    }
}

/// Runtimes given in minutes ("173 min", "173", "173 minutes") as hours and minutes ("2h 53m").
enum RuntimeText {
    static func pretty(_ raw: String) -> String {
        let text = raw.trimmingCharacters(in: .whitespaces).lowercased()
        let digits = text.prefix { $0.isNumber }
        guard let minutes = Int(digits), minutes > 0 else { return raw }
        let rest = text.dropFirst(digits.count).trimmingCharacters(in: .whitespaces)
        guard ["", "m", "min", "mins", "minute", "minutes", "min."].contains(rest) else { return raw }
        return minutes >= 60 ? "\(minutes / 60)h \(minutes % 60)m" : "\(minutes)m"
    }
}
