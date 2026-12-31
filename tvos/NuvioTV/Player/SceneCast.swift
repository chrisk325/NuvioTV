import CoreGraphics
import Foundation
import NuvioAether
import NuvioShared
import UIKit

/// Finds who is in the paused scene, for the cards over the controls and on the pause screen (Android PlayerRuntimeControllerSceneCast):
/// gets the server ready when a title plays, and on a pause has the shared core ask about the scene
/// with pictures from the engine that plays.
@MainActor
final class SceneCastLookup {
    struct Spot {
        var position: Double
        var duration: Double
        var isBuffering: Bool
    }

    /// The paused scene, to ask about it again after a press on one of its buttons.
    private struct Pause {
        let finder: SceneCastFinder
        let at: Int64
        let length: Int64
        let stills: () -> SceneStills
    }

    private struct Scene: Equatable {
        let request: PlaybackRequest.ID
        let second: Int
    }

    /// Nil: nothing (yet) for this scene.
    var onState: ((SceneCastState?) -> Void)?
    private var scene: Scene?
    private var isRunning = false
    private var asked = 0
    private var task: Task<Void, Never>?
    private var subscription: CoreSubscription?
    private var finder: SceneCastFinder?
    private var finderVideoId: String?
    private var pause: Pause?
    private var playingSince: Date?
    private var preparedFor: String?

    /// Lets a pause or a seek settle, so the picture and its position belong together.
    private static let settle = 0.4
    /// How long a video plays before the server is told, so that opening the wrong one asks nothing.
    private static let prepareDelay = 2.0

    /// Called all the time while a video is open: lets the server get ready, once for each film or episode.
    func watch(_ request: PlaybackRequest, core: NuvioCore, isPlaying: Bool, duration: Double) {
        guard preparedFor != request.videoId else { return }
        guard isPlaying, duration > 0 else {
            playingSince = nil
            return
        }
        let since = playingSince ?? Date()
        playingSince = since
        guard Date().timeIntervalSince(since) >= Self.prepareDelay else { return }
        playingSince = nil
        preparedFor = request.videoId
        guard isWanted(request, core: core) else { return }
        self.finder(for: request, core: core)?.prepare(lengthMs: Int64(duration * 1000))
    }

    private func isWanted(_ request: PlaybackRequest, core: NuvioCore) -> Bool {
        core.settings.pauseOverlay && core.settings.pauseSceneCast && request.tracksProgress
    }

    /// Called whenever the pause timer starts over: a scene already looked at isn't asked about again.
    func look(_ request: PlaybackRequest, backend: PlayerBackend, core: NuvioCore, spot: @escaping @MainActor () -> Spot) {
        guard isWanted(request, core: core) else { return forget() }
        guard scene != Scene(request: request.id, second: Self.second(spot().position)) else { return }
        forget()
        scene = Scene(request: request.id, second: Self.second(spot().position))
        isRunning = true
        task = Task { @MainActor [weak self] in
            await Self.sleep(Self.settle)
            // Also a seek made while paused: its picture has to be up first.
            var screen = await backend.screenPicture()
            while !Task.isCancelled, spot().isBuffering || !(spot().duration > 0) || screen?.isUp == false {
                await Self.sleep(0.2)
                screen = await backend.screenPicture()
            }
            guard !Task.isCancelled, let self, let finder = self.finder(for: request, core: core),
                  let url = URL(string: request.url) else { return }
            let now = spot()
            self.scene = Scene(request: request.id, second: Self.second(now.position))
            // The engine's own word: what the controls show can be a moment behind.
            let pausedAt = screen?.seconds ?? now.position
            // The same rule as the seek preview, which opens the stream a second time too.
            let mayReopen = core.settings.seekPreviews && request.usenetSource == nil
            let pause = Pause(finder: finder, at: Int64(max(0, pausedAt) * 1000), length: Int64(now.duration * 1000)) {
                SceneStills(backend: backend, url: url, headers: request.headers, mayReopen: mayReopen, pausedAt: pausedAt)
            }
            self.pause = pause
            self.ask(pause, pressed: nil)
        }
    }

    /// A button on one of the cards, such as "That's not them": the same scene is asked about again.
    func press(_ button: SceneButton) {
        guard let pause else { return }
        subscription?.cancel()
        isRunning = true
        ask(pause, pressed: button)
    }

    /// Somebody was picked for a face; the server is told when that is nobody it had thought of.
    func pick(_ card: ScenePerson, _ person: MetaCastMember) {
        guard let button = pause?.finder.pick(card: card, person: person) else { return }
        press(button)
    }

    private func ask(_ pause: Pause, pressed: SceneButton?) {
        asked += 1
        let question = asked
        subscription = pause.finder.start(atMs: pause.at, lengthMs: pause.length, frames: pause.stills(), pressed: pressed) { [weak self] state in
            MainActor.assumeIsolated {
                // Not from a question that a button has replaced.
                guard let self, self.asked == question else { return }
                if !state.searching { self.isRunning = false }
                self.onState?(state)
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
        pause = nil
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
    private let pausedAt: Double
    /// From how close to the pause a picture is the one on screen.
    private static let onScreenReach = 0.1

    init(backend: PlayerBackend, url: URL, headers: [String: String], mayReopen: Bool, pausedAt: Double) {
        var all = headers
        if !all.keys.contains(where: { $0.caseInsensitiveCompare("User-Agent") == .orderedSame }) {
            all["User-Agent"] = MPVController.defaultUserAgent
        }
        self.backend = backend
        self.mayReopen = mayReopen
        self.pausedAt = pausedAt
        reader = AetherStillReader(url: url, headers: all)
    }

    func at(positionMs: Int64, widthPx: Int32, answer: SceneFrameAnswer) {
        let backend = self.backend
        let reader = mayReopen ? self.reader : nil
        let wanted = Double(positionMs) / 1000
        let onScreen = abs(wanted - pausedAt) <= Self.onScreenReach
        let width = Int(widthPx)
        Task {
            guard let still = await backend.still(at: wanted, onScreen: onScreen, width: width, reader: reader),
                  let text = await Self.jpeg(still.image, width: width) else {
                return answer.give(jpegBase64: nil, atMs: positionMs)
            }
            answer.give(jpegBase64: text, atMs: Int64((still.seconds * 1000).rounded()))
        }
    }

    func face(jpegBase64: String, box: SceneFaceBox, answer: SceneFaceAnswer) {
        Task.detached(priority: .userInitiated) {
            answer.give(jpegBase64: Self.cutOut(jpegBase64, box))
        }
    }

    /// The face with a little around it, as a square.
    private static func cutOut(_ jpegBase64: String, _ box: SceneFaceBox) -> String? {
        guard let data = Data(base64Encoded: jpegBase64), let picture = UIImage(data: data)?.cgImage else { return nil }
        let square = box.square(pictureWidth: Int32(picture.width), pictureHeight: Int32(picture.height))
        let side = Int(square.side)
        guard let face = picture.cropping(to: CGRect(x: Int(square.left), y: Int(square.top), width: side, height: side)) else { return nil }
        let size = CGSize(width: 400, height: 400)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        format.preferredRange = .standard
        return UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.85) { _ in
            UIImage(cgImage: face).draw(in: CGRect(origin: .zero, size: size))
        }.base64EncodedString()
    }

    func close() {
        let reader = self.reader
        Task { await reader.close() }
    }

    /// Base64 JPEG, at most [width] wide; nil for a black picture (protected video).
    private static func jpeg(_ image: CGImage, width: Int) async -> String? {
        await Task.detached(priority: .userInitiated) { () -> String? in
            guard image.width > 0, image.height > 0, !isBlack(image) else { return nil }
            let scale = min(1, CGFloat(width) / CGFloat(image.width))
            let size = CGSize(width: (CGFloat(image.width) * scale).rounded(), height: (CGFloat(image.height) * scale).rounded())
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1
            format.opaque = true
            format.preferredRange = .standard
            let data = UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.8) { _ in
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
    case member(ScenePerson)
    case toggle

    var id: String {
        switch self {
        case .member(let member): return member.key
        case .toggle: return "toggle"
        }
    }

    var person: ScenePerson? {
        if case .member(let member) = self { return member }
        return nil
    }
}

/// The pause screen takes its presses from the player, so this is moved by them rather than by focus.
/// The cards over the controls share it, and the pause screen goes on where they were left.
struct SceneCastSelection {
    /// What a press on the remote's centre did.
    enum Press {
        case unused
        case used
        case button(SceneButton)
        /// Somebody among those the face on this card could be.
        case pick(ScenePerson, MetaCastMember)
    }

    private static let onButton = -1

    private var index = 0
    private(set) var wholeCast = false
    private var shownId: String?
    /// Within the large card: who a doubtful face could be from 0 on, its button at [onButton].
    private var row = 0
    /// Whether the person in [row] is introduced instead of the doubtful face.
    private var optionOpen = false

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

    /// The card the remote is on; nil on the way to the whole cast.
    func member(_ state: SceneCastState?) -> ScenePerson? {
        let tiles = self.tiles(state)
        return tiles.isEmpty ? nil : tiles[selected(state)].person
    }

    /// Who the large card is about: the person the remote is on, or was on last.
    func shown(_ state: SceneCastState?) -> ScenePerson? {
        let tiles = self.tiles(state)
        return self.member(state) ?? tiles.first { $0.person != nil && $0.id == shownId }?.person ?? tiles.compactMap(\.person).first
    }

    /// The one of a doubtful face's people with the white edge, or [onButton].
    func selectedRow(_ state: SceneCastState?) -> Int {
        guard let member = self.member(state) else { return 0 }
        let last = max(0, (member.doubt?.options.count ?? 0) - 1)
        return min(max(row, member.buttons.isEmpty ? 0 : Self.onButton), last)
    }

    func isOnButton(_ state: SceneCastState?) -> Bool { selectedRow(state) == Self.onButton }

    /// The person a doubtful face could be who is introduced at length, after a press on them.
    func openedOption(_ state: SceneCastState?) -> MetaCastMember? {
        guard optionOpen, let options = shown(state)?.doubt?.options else { return nil }
        let row = selectedRow(state)
        return options.indices.contains(row) ? options[row] : nil
    }

    private mutating func leaveCard() {
        row = 0
        optionOpen = false
    }

    /// Left / right along the cards; false when there is nothing to move along.
    mutating func move(forward: Bool, _ state: SceneCastState?) -> Bool {
        let tiles = self.tiles(state)
        guard tiles.count > 1 else { return false }
        index = min(max(0, selected(state) + (forward ? 1 : -1)), tiles.count - 1)
        if tiles[index].person != nil { shownId = tiles[index].id }
        leaveCard()
        return true
    }

    /// Up / down through what the large card offers; false when it offers nothing that way.
    mutating func step(down: Bool, _ state: SceneCastState?) -> Bool {
        guard let member = self.member(state) else { return false }
        let options = member.doubt?.options.count ?? 0
        if down {
            guard options > 0 || isOnButton(state) else { return false }
            row = min(selectedRow(state) + 1, max(0, options - 1))
        } else {
            guard options > 0 || !member.buttons.isEmpty else { return false }
            row = max(selectedRow(state) - 1, member.buttons.isEmpty ? 0 : Self.onButton)
        }
        return true
    }

    /// Presses the card's button, introduces somebody a face could be, or on the last card opens the
    /// whole cast, where the first one goes back.
    mutating func press(_ state: SceneCastState?) -> Press {
        let tiles = self.tiles(state)
        guard !tiles.isEmpty else { return .unused }
        guard let member = self.member(state) else {
            wholeCast.toggle()
            // The first person: in the whole cast the way back stands before them.
            index = wholeCast ? 1 : 0
            shownId = self.tiles(state).dropFirst(index).first?.id
            leaveCard()
            return .used
        }
        if isOnButton(state), let button = member.buttons.first {
            leaveCard()
            return .button(button)
        }
        guard let options = member.doubt?.options, !options.isEmpty else { return .unused }
        optionOpen.toggle()
        let picked = selectedRow(state)
        return optionOpen && options.indices.contains(picked) ? .pick(member, options[picked]) : .used
    }
}
