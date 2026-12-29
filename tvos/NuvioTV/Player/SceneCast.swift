import CoreGraphics
import Foundation
import NuvioAether
import NuvioShared
import UIKit

/// Finds who is in the paused scene for the pause screen (Android PlayerRuntimeControllerSceneCast):
/// takes the picture from the engine that plays, and has the shared core ask about it.
@MainActor
final class SceneCastLookup {
    struct Spot {
        var position: Double
        var duration: Double
        var isBuffering: Bool
    }

    private struct Scene: Equatable {
        let request: PlaybackRequest.ID
        let second: Int
    }

    /// Nil: nothing (yet) for this scene.
    var onState: ((SceneCastState?) -> Void)?
    private var scene: Scene?
    private var isRunning = false
    private var task: Task<Void, Never>?
    private var subscription: CoreSubscription?
    private var finder: SceneCastFinder?
    private var finderVideoId: String?

    /// Lets a pause or a seek settle, so the picture and its position belong together.
    private static let settle = 0.4
    /// Short pauses cost the server nothing; the names are still there when the pause screen comes up.
    private static let askDelay = 3.0

    /// Called whenever the pause timer starts over: a scene already looked at isn't asked about again.
    func look(_ request: PlaybackRequest, backend: PlayerBackend, core: NuvioCore, spot: @escaping @MainActor () -> Spot) {
        guard core.settings.pauseOverlay, core.settings.pauseSceneCast, request.tracksProgress else { return forget() }
        guard scene != Scene(request: request.id, second: Self.second(spot().position)) else { return }
        forget()
        scene = Scene(request: request.id, second: Self.second(spot().position))
        isRunning = true
        task = Task { @MainActor [weak self] in
            await Self.sleep(Self.settle)
            while !Task.isCancelled, spot().isBuffering || !(spot().duration > 0) { await Self.sleep(0.2) }
            guard !Task.isCancelled, let self, let finder = self.finder(for: request, core: core),
                  let url = URL(string: request.url) else { return }
            let now = spot()
            self.scene = Scene(request: request.id, second: Self.second(now.position))
            let stills = SceneStills(backend: backend, url: url, headers: request.headers,
                                     // The same rule as the seek preview, which opens the stream a second time too.
                                     mayReopen: core.settings.seekPreviews && request.usenetSource == nil)
            let started = Date()
            let paused = await stills.paused()
            await Self.sleep(Self.askDelay - Date().timeIntervalSince(started))
            guard !Task.isCancelled else { return stills.close() }
            self.subscription = finder.start(atMs: Int64(now.position * 1000), lengthMs: Int64(now.duration * 1000),
                                             paused: paused, frames: stills) { [weak self] state in
                MainActor.assumeIsolated {
                    guard let self else { return }
                    if !state.searching { self.isRunning = false }
                    self.onState?(state)
                }
            }
        }
    }

    /// Playback goes on: nobody needs the names any more.
    func stop() {
        task?.cancel()
        task = nil
        subscription?.cancel()
        subscription = nil
        // Not finished: the next pause here asks again.
        if isRunning { scene = nil }
        isRunning = false
    }

    private func forget() {
        stop()
        scene = nil
        onState?(nil)
    }

    /// The finder of what is playing, the same one for every pause.
    private func finder(for request: PlaybackRequest, core: NuvioCore) -> SceneCastFinder? {
        if finderVideoId != request.videoId {
            finderVideoId = request.videoId
            finder = core.sceneCastFinder(meta: request.meta, video: request.video)
        }
        return finder
    }

    private static func second(_ position: Double) -> Int { position.isFinite ? Int(max(0, position)) : 0 }

    private static func sleep(_ seconds: Double) async {
        guard seconds > 0 else { return }
        try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
    }
}

/// Pictures of the paused video, without the controls or the pause screen in them.
final class SceneStills: NSObject, SceneFrames, @unchecked Sendable {
    private let backend: PlayerBackend
    private let reader: AetherStillReader
    private let mayReopen: Bool

    init(backend: PlayerBackend, url: URL, headers: [String: String], mayReopen: Bool) {
        var all = headers
        if !all.keys.contains(where: { $0.caseInsensitiveCompare("User-Agent") == .orderedSame }) {
            all["User-Agent"] = MPVController.defaultUserAgent
        }
        self.backend = backend
        self.mayReopen = mayReopen
        reader = AetherStillReader(url: url, headers: all)
    }

    /// The picture on screen; nil when it can't be read.
    func paused() async -> SceneFrame? {
        guard let still = await backend.pausedStill(reader: reader),
              let text = await Self.jpeg(still.image) else { return nil }
        return SceneFrame(jpegBase64: text, exact: still.exact)
    }

    func near(positionMs: Int64, answer: SceneFrameAnswer) {
        let backend = self.backend
        let reader = mayReopen ? self.reader : nil
        Task {
            let seconds = Double(positionMs) / 1000
            var image = await backend.cachedStill(at: seconds)
            if image == nil, let reader { image = await reader.still(at: seconds) }
            var text: String?
            if let image { text = await Self.jpeg(image) }
            answer.give(jpegBase64: text)
        }
    }

    func close() {
        let reader = self.reader
        Task { await reader.close() }
    }

    /// Base64 JPEG, wide enough for small faces; nil for a black picture (protected video).
    private static func jpeg(_ image: CGImage) async -> String? {
        await Task.detached(priority: .userInitiated) { () -> String? in
            guard image.width > 0, image.height > 0, !isBlack(image) else { return nil }
            let scale = min(1, 1600 / CGFloat(max(image.width, image.height)))
            let size = CGSize(width: (CGFloat(image.width) * scale).rounded(), height: (CGFloat(image.height) * scale).rounded())
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1
            format.opaque = true
            format.preferredRange = .standard
            let data = UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.85) { _ in
                UIImage(cgImage: image).draw(in: CGRect(origin: .zero, size: size))
            }
            return data.base64EncodedString()
        }.value
    }

    private static func isBlack(_ image: CGImage) -> Bool {
        let side = 16
        var pixels = [UInt8](repeating: 0, count: side * side * 4)
        let drawn = pixels.withUnsafeMutableBytes { bytes -> Bool in
            guard let context = CGContext(data: bytes.baseAddress, width: side, height: side, bitsPerComponent: 8, bytesPerRow: side * 4,
                                          space: CGColorSpaceCreateDeviceRGB(),
                                          bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return false }
            context.draw(image, in: CGRect(x: 0, y: 0, width: side, height: side))
            return true
        }
        guard drawn else { return false }
        return !pixels.enumerated().contains { $0.offset % 4 != 3 && $0.element > 3 }
    }
}

// MARK: - Which card the remote is on

/// A card in the row: somebody, or the way between this scene and the whole cast.
enum SceneTile: Identifiable {
    case member(MetaCastMember)
    case toggle

    var id: String {
        switch self {
        case .member(let member): return "person:" + (member.tmdbId.map { "\($0.int32Value)" } ?? member.name)
        case .toggle: return "toggle"
        }
    }

    var person: MetaCastMember? {
        if case .member(let member) = self { return member }
        return nil
    }
}

/// The pause screen takes its presses from the player, so this is moved by them rather than by focus.
struct SceneCastSelection {
    private var index = 0
    private(set) var wholeCast = false
    private var shownId: String?

    init() {}

    func tiles(_ state: SceneCastState?) -> [SceneTile] {
        guard let state else { return [] }
        let cast = state.cast.map(SceneTile.member)
        let inScene = state.inScene.map(SceneTile.member)
        if inScene.isEmpty { return cast }
        if wholeCast { return [.toggle] + cast }
        return cast.isEmpty ? inScene : inScene + [.toggle]
    }

    func selected(_ state: SceneCastState?) -> Int { min(index, max(0, tiles(state).count - 1)) }

    /// Who the large card introduces: the person the remote is on, or was on last.
    func shown(_ state: SceneCastState?) -> MetaCastMember? {
        let tiles = self.tiles(state)
        guard !tiles.isEmpty else { return nil }
        return tiles[selected(state)].person ?? tiles.first { $0.person != nil && $0.id == shownId }?.person
            ?? tiles.compactMap(\.person).first
    }

    /// Left / right along the cards; false when there is nothing to move along.
    mutating func move(forward: Bool, _ state: SceneCastState?) -> Bool {
        let tiles = self.tiles(state)
        guard tiles.count > 1 else { return false }
        index = min(max(0, selected(state) + (forward ? 1 : -1)), tiles.count - 1)
        if tiles[index].person != nil { shownId = tiles[index].id }
        return true
    }

    /// A press on the last card opens the whole cast, and there the first one goes back.
    mutating func press(_ state: SceneCastState?) -> Bool {
        let tiles = self.tiles(state)
        guard tiles.count > 1, case .toggle = tiles[selected(state)] else { return false }
        wholeCast.toggle()
        // The first person: in the whole cast the way back stands before them.
        index = wholeCast ? 1 : 0
        shownId = self.tiles(state).dropFirst(index).first?.id
        return true
    }
}
