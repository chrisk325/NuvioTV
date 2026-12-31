import CoreGraphics
import NuvioAether
import NuvioShared
import SwiftUI
import UIKit

/// The video engine behind the built-in player screen: mpv (MPVKit), AetherEngine or Apple's
/// player. All report through `MPVControllerDelegate`, so the screen, its menus and PlayerModel are
/// the same for each.
/// What an engine can do beyond playing, so menus only offer what works.
struct PlayerFeatures {
    var addonSubtitles = true
    /// Delays, dialogue boost, restyling ASS subtitles.
    var tuning = true
    /// 16:9 and 4:3 forced on the picture.
    var forcedRatios = true
}

@MainActor
protocol PlayerBackend: AnyObject {
    var delegate: MPVControllerDelegate? { get set }
    /// AetherEngine switches the TV's frame rate and dynamic range itself (Match Content).
    var handlesDisplayCriteria: Bool { get }
    /// Live channels can be rewound (a timeshift window is kept).
    var canSeekLive: Bool { get }
    var features: PlayerFeatures { get }
    func setup(_ options: MPVSetupOptions) -> Bool
    func load(_ options: MPVLoadOptions)
    func play()
    func pause()
    func setPaused(_ paused: Bool)
    func seek(to seconds: Double)
    func seek(by seconds: Double)
    func setSpeed(_ speed: Double)
    func selectAudio(_ id: Int)
    func selectSubtitle(_ id: Int?)
    func addSubtitle(url: String, title: String, lang: String, select: Bool)
    func setSubtitleDelay(_ seconds: Double)
    func setAudioDelay(_ seconds: Double)
    func setSubtitleLook(_ look: SubtitleLook)
    func setDialogueBoost(_ level: Int)
    func setAspect(_ mode: PlayerAspectMode)
    /// Where the player is and whether its picture is that one yet; nil when it has nothing on screen.
    func screenPicture() async -> ScreenPicture?
    /// The picture at [seconds] without controls or subtitles, and the second it really shows.
    /// [onScreen]: it is the paused one. [reader] opens the stream again for what the engine can't
    /// hand over; nil when that is not wanted.
    func still(at seconds: Double, onScreen: Bool, width: Int, reader: AetherStillReader?) async -> (image: CGImage, seconds: Double)?
    func destroy()
}

extension PlayerBackend {
    var features: PlayerFeatures { PlayerFeatures() }
}

extension MPVController: PlayerBackend {
    var handlesDisplayCriteria: Bool { false }
    var canSeekLive: Bool { false }

    func still(at seconds: Double, onScreen: Bool, width: Int, reader: AetherStillReader?) async -> (image: CGImage, seconds: Double)? {
        if onScreen, let image = await PausedPicture.take(at: seconds, on: { await self.screenPicture() }, grab: { await self.screenshot() }) {
            return (image, seconds)
        }
        // mpv counts from zero, the reader in the file's own time.
        return await reader?.still(at: seconds + fileStart(), width: width).map { ($0, seconds) }
    }
}

/// AetherEngine (NuvioAether framework) behind the player screen.
@MainActor
final class AetherBackend: PlayerBackend, AetherPlayerDelegate {
    let player = AetherPlayer()
    weak var delegate: MPVControllerDelegate?
    private var settings = AetherSettings()
    private var isLive = false

    var handlesDisplayCriteria: Bool { true }
    var canSeekLive: Bool { isLive && player.canSeekLive }

    /// The Aether-only settings (Settings ▸ Player ▸ AetherEngine).
    func configure(_ app: AppSettings) {
        settings.objectAudio = app.aetherObjectAudio
        settings.passthrough = app.aetherPassthrough
        settings.upscale = app.aetherUpscale
        settings.lineArtUpscale = app.aetherLineArtUpscale
        settings.nightMode = app.aetherNightMode
        settings.stereoDownmix = app.aetherStereoDownmix
        settings.timeshiftMinutes = Int(app.aetherLiveTimeshiftMinutes)
        settings.forceDolbyVision = app.aetherForceDolbyVision
        settings.dualLayerDolbyVision = app.aetherDualLayerDolbyVision
        settings.toneMap = app.aetherToneMap
    }

    func setup(_ options: MPVSetupOptions) -> Bool {
        guard player.isAvailable else { return false }
        settings.audioLanguages = Self.list(options.audioLanguages)
        settings.subtitleLanguages = Self.list(options.subtitleLanguages)
        settings.subtitlesEnabled = options.subtitlesEnabled
        settings.useForcedSubtitles = options.useForcedSubtitles
        settings.dialogueBoost = options.dialogueBoost
        settings.audioDelay = options.audioDelay
        settings.subtitleDelay = options.subtitleDelay
        settings.cacheSeconds = options.cacheSeconds
        settings.subtitleStyle = options.subtitleLook.aetherStyle
        player.configure(settings)
        player.delegate = self
        return true
    }

    /// "en,de" as ["en", "de"].
    private static func list(_ value: String) -> [String] {
        value.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
    }

    func load(_ options: MPVLoadOptions) {
        var headers = options.headers
        if !headers.keys.contains(where: { $0.caseInsensitiveCompare("User-Agent") == .orderedSame }) {
            headers["User-Agent"] = MPVController.defaultUserAgent
        }
        isLive = options.isLive
        let matchContent = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first { $0.isKeyWindow }?.avDisplayManager.isDisplayCriteriaMatchingEnabled ?? false
        player.load(url: options.url, headers: headers, startSeconds: options.startSeconds, isLive: options.isLive,
                    matchContent: matchContent, startPaused: false)
    }

    func play() { player.play() }
    func pause() { player.pause() }
    func setPaused(_ paused: Bool) { player.setPaused(paused) }
    func seek(to seconds: Double) { player.seek(to: seconds) }
    func seek(by seconds: Double) { player.seek(by: seconds) }
    func setSpeed(_ speed: Double) { player.setSpeed(speed) }
    func selectAudio(_ id: Int) { player.selectAudio(id) }
    func selectSubtitle(_ id: Int?) { player.selectSubtitle(id) }
    func addSubtitle(url: String, title: String, lang: String, select: Bool) {
        player.addSubtitle(url: url, title: title, language: lang)
    }
    func setSubtitleDelay(_ seconds: Double) { player.setSubtitleDelay(seconds) }
    func setAudioDelay(_ seconds: Double) { player.setAudioDelay(seconds) }
    func setSubtitleLook(_ look: SubtitleLook) { player.setSubtitleStyle(look.aetherStyle) }
    func setDialogueBoost(_ level: Int) { player.setDialogueBoost(level) }

    func setAspect(_ mode: PlayerAspectMode) {
        switch mode {
        case .fit: player.setAspect(.fit)
        case .zoom: player.setAspect(.zoom)
        case .stretch: player.setAspect(.stretch)
        case .ratio16x9: player.setAspect(.ratio16x9)
        case .ratio4x3: player.setAspect(.ratio4x3)
        }
    }

    func screenPicture() async -> ScreenPicture? { player.screenPicture }

    func still(at seconds: Double, onScreen: Bool, width: Int, reader: AetherStillReader?) async -> (image: CGImage, seconds: Double)? {
        await player.still(at: seconds, onScreen: onScreen, width: width, reader: reader)
    }

    func destroy() { player.destroy() }

    // MARK: AetherPlayerDelegate

    func aetherDidUpdate(_ status: AetherStatus) {
        var snapshot = MPVController.Snapshot()
        snapshot.position = status.position
        snapshot.duration = status.duration
        snapshot.isPaused = status.isPaused
        snapshot.isBuffering = status.isBuffering
        snapshot.cacheSeconds = status.bufferedSeconds
        snapshot.speed = status.speed
        delegate?.mpvDidUpdate(snapshot)
    }

    func aetherTracksChanged(_ tracks: [AetherTrack]) {
        delegate?.mpvTracksChanged(tracks.map {
            MPVTrack(id: $0.id, type: $0.kind, title: $0.title, lang: $0.language, codec: $0.codec,
                     isSelected: $0.isSelected, isExternal: $0.isExternal, isForced: $0.isForced,
                     isDefault: $0.isDefault, channels: $0.channels)
        })
    }

    func aetherDidReachEnd() { delegate?.mpvDidReachEnd() }
    func aetherDidFail(_ message: String) { delegate?.mpvDidFail(message) }
}

/// AetherEngine's or Apple's picture and subtitles, with Siri Remote touch-surface swipes as scrub events
/// (the same as the mpv view).
final class EmbeddedPlayerViewController: UIViewController {
    let content: UIViewController
    var onScrub: ((CGFloat, UIGestureRecognizer.State) -> Void)?

    init(content: UIViewController) {
        self.content = content
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        content.view.backgroundColor = .black
        addChild(content)
        content.view.frame = view.bounds
        content.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(content.view)
        content.didMove(toParent: self)

        let pan = UIPanGestureRecognizer(target: self, action: #selector(handlePan(_:)))
        pan.allowedTouchTypes = [NSNumber(value: UITouch.TouchType.indirect.rawValue)]
        pan.cancelsTouchesInView = false
        view.addGestureRecognizer(pan)
    }

    @objc private func handlePan(_ gesture: UIPanGestureRecognizer) {
        let dx = gesture.translation(in: view).x / max(view.bounds.width, 1)
        onScrub?(dx, gesture.state)
    }
}

struct EmbeddedVideoHost: UIViewControllerRepresentable {
    let content: () -> UIViewController
    var onScrub: ((CGFloat, UIGestureRecognizer.State) -> Void)?

    func makeUIViewController(context: Context) -> EmbeddedPlayerViewController {
        let host = EmbeddedPlayerViewController(content: content())
        host.onScrub = onScrub
        return host
    }

    func updateUIViewController(_ host: EmbeddedPlayerViewController, context: Context) {
        host.onScrub = onScrub
    }
}

/// The picture of whichever engine plays.
struct PlayerVideoView: View {
    let backend: PlayerBackend
    var onScrub: ((CGFloat, UIGestureRecognizer.State) -> Void)?

    var body: some View {
        if let aether = backend as? AetherBackend {
            EmbeddedVideoHost(content: { UIHostingController(rootView: AetherVideoView(player: aether.player)) }, onScrub: onScrub)
        } else if let apple = backend as? AppleBackend {
            EmbeddedVideoHost(content: { apple.screen }, onScrub: onScrub)
        } else if let mpv = backend as? MPVController {
            MPVVideoView(controller: mpv, onScrub: onScrub)
        }
    }
}
