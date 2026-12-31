import AVKit
import NuvioAether
import NuvioShared
import SwiftUI
import UIKit

/// Apple's own player behind Nuvio's player screen: MP4, MOV and HLS, with the system's frame-rate
/// and dynamic-range matching. It has no add-on subtitles, delays or dialogue boost.
@MainActor
final class AppleBackend: PlayerBackend {
    let player = AVPlayer()
    weak var delegate: MPVControllerDelegate?

    var handlesDisplayCriteria: Bool { true }
    var canSeekLive: Bool { false }
    var features: PlayerFeatures { PlayerFeatures(addonSubtitles: false, tuning: false, forcedRatios: false) }

    /// Shows the picture; it also asks the TV for the video's frame rate and range.
    let screen: AVPlayerViewController = {
        let controller = AVPlayerViewController()
        controller.showsPlaybackControls = false
        controller.view.isUserInteractionEnabled = false
        controller.view.backgroundColor = .black
        return controller
    }()

    private var options = MPVSetupOptions()
    private var observers: [NSKeyValueObservation] = []
    private var endObserver: NSObjectProtocol?
    private var timeObserver: Any?
    private var audible: AVMediaSelectionGroup?
    private var legible: AVMediaSelectionGroup?
    private var speed: Float = 1
    private var wantsPlay = true
    private var isLive = false
    /// A seek is under way: the player already tells the new position, over the old picture.
    private var isSeeking = false
    private var seeks = 0
    /// Audio tracks are numbered from here, subtitles from [subtitleBase].
    private static let audioBase = 1000
    private static let subtitleBase = 2000

    func setup(_ options: MPVSetupOptions) -> Bool {
        self.options = options
        player.appliesMediaSelectionCriteriaAutomatically = false
        screen.player = player
        observers.append(player.observe(\.timeControlStatus) { [weak self] _, _ in
            Task { @MainActor in self?.publish() }
        })
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 4), queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.publish() }
        }
        return true
    }

    func load(_ request: MPVLoadOptions) {
        forgetItem()
        isLive = request.isLive
        wantsPlay = true
        var assetOptions: [String: Any] = [:]
        // Widely used AVURLAsset option for a stream's own HTTP headers.
        if !request.headers.isEmpty { assetOptions["AVURLAssetHTTPHeaderFieldsKey"] = request.headers }
        // The stream's own User-Agent (YouTube trailer links only play with the one they were asked
        // with), else the app-wide one (Settings > About > Network).
        assetOptions[AVURLAssetHTTPUserAgentKey] =
            request.headers.first(where: { $0.key.caseInsensitiveCompare("User-Agent") == .orderedSame })?.value
            ?? MPVController.defaultUserAgent
        let item = AVPlayerItem(asset: AVURLAsset(url: request.url, options: assetOptions))
        item.externalMetadata = [Self.metadata(.commonIdentifierTitle, request.title)]
        item.textStyleRules = options.subtitleLook.aetherStyle.textStyleRules
        itemObserver = item.observe(\.status) { [weak self] item, _ in
            let status = item.status
            let message = item.error?.localizedDescription
            Task { @MainActor in
                guard let self, self.player.currentItem === item else { return }
                if status == .readyToPlay {
                    await self.readTracks(item)
                } else if status == .failed {
                    self.delegate?.mpvDidFail(message ?? "it couldn't be opened")
                }
            }
        }
        endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.wantsPlay = false
                self?.delegate?.mpvDidReachEnd()
            }
        }
        player.replaceCurrentItem(with: item)
        if request.startSeconds > 1 {
            player.seek(to: CMTime(seconds: request.startSeconds, preferredTimescale: 600))
        }
        player.resume(at: speed)
    }

    private var itemObserver: NSKeyValueObservation?

    private func forgetItem() {
        itemObserver?.invalidate()
        itemObserver = nil
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = nil
        audible = nil
        legible = nil
        seeks += 1
        isSeeking = false
    }

    func play() { setPaused(false) }
    func pause() { setPaused(true) }

    func setPaused(_ paused: Bool) {
        wantsPlay = !paused
        if paused { player.pause() } else { player.resume(at: speed) }
        publish()
    }

    func seek(to seconds: Double) {
        // To the nearest frame it can show quickly, like the other engines.
        let slack = CMTime(seconds: 1, preferredTimescale: 600)
        seeks += 1
        let current = seeks
        isSeeking = true
        player.seek(to: CMTime(seconds: max(0, seconds), preferredTimescale: 600), toleranceBefore: slack, toleranceAfter: slack) { [weak self] _ in
            Task { @MainActor in
                // A newer seek ends this one early.
                guard let self, self.seeks == current else { return }
                self.isSeeking = false
                self.publish()
            }
        }
    }

    func seek(by seconds: Double) { seek(to: player.currentTime().seconds + seconds) }

    func setSpeed(_ speed: Double) {
        self.speed = Float(speed)
        if wantsPlay { player.rate = self.speed }
        publish()
    }

    func addSubtitle(url: String, title: String, lang: String, select: Bool) {}
    func setSubtitleDelay(_ seconds: Double) {}
    func setAudioDelay(_ seconds: Double) {}
    func setSubtitleLook(_ look: SubtitleLook) {
        options.subtitleLook = look
        player.currentItem?.textStyleRules = look.aetherStyle.textStyleRules
    }
    func setDialogueBoost(_ level: Int) {}

    func setAspect(_ mode: PlayerAspectMode) {
        switch mode {
        case .zoom: screen.videoGravity = .resizeAspectFill
        case .stretch: screen.videoGravity = .resize
        default: screen.videoGravity = .resizeAspect
        }
    }

    func screenPicture() async -> ScreenPicture? {
        guard let item = player.currentItem, item.status == .readyToPlay else { return nil }
        let seconds = player.currentTime().seconds
        guard seconds.isFinite else { return nil }
        return ScreenPicture(seconds: seconds, isUp: !isSeeking && player.timeControlStatus != .waitingToPlayAtSpecifiedRate)
    }

    func still(at seconds: Double, onScreen: Bool, width: Int, reader: AetherStillReader?) async -> (image: CGImage, seconds: Double)? {
        if onScreen, let item = player.currentItem,
           let image = await PausedPicture.take(at: seconds, on: { await self.screenPicture() }, grab: {
               await PlayerItemStill.grab(from: item, seeks: true)
           }) {
            return (image, seconds)
        }
        return await reader?.still(at: seconds, width: width).map { ($0, seconds) }
    }

    func destroy() {
        forgetItem()
        observers.forEach { $0.invalidate() }
        observers = []
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        timeObserver = nil
        player.pause()
        player.replaceCurrentItem(with: nil)
        screen.player = nil
    }

    // MARK: State

    private func publish() {
        guard let item = player.currentItem else { return }
        var snapshot = MPVController.Snapshot()
        snapshot.position = player.currentTime().seconds
        snapshot.duration = isLive ? 0 : item.duration.seconds
        // The system pauses it by itself when the app leaves the screen.
        snapshot.isPaused = !wantsPlay || (player.timeControlStatus == .paused && item.status == .readyToPlay)
        snapshot.isBuffering = !snapshot.isPaused && player.timeControlStatus != .playing
        snapshot.speed = Double(speed)
        let now = player.currentTime()
        if let range = item.loadedTimeRanges.map(\.timeRangeValue).first(where: { $0.containsTime(now) }) {
            snapshot.cacheSeconds = max(0, range.end.seconds - now.seconds)
        }
        delegate?.mpvDidUpdate(snapshot)
    }

    // MARK: Tracks

    private func readTracks(_ item: AVPlayerItem) async {
        audible = (try? await item.asset.loadMediaSelectionGroup(for: .audible)) ?? nil
        legible = (try? await item.asset.loadMediaSelectionGroup(for: .legible)) ?? nil
        guard player.currentItem === item else { return }
        if let audible, let wanted = Self.first(in: audible.options, languages: options.audioLanguages) {
            item.select(wanted, in: audible)
        }
        if let legible {
            let full = legible.options.filter { !$0.hasMediaCharacteristic(.containsOnlyForcedSubtitles) }
            let forced = legible.options.filter { $0.hasMediaCharacteristic(.containsOnlyForcedSubtitles) }
            var wanted: AVMediaSelectionOption?
            if options.subtitlesEnabled { wanted = Self.first(in: full, languages: options.subtitleLanguages) }
            if wanted == nil, options.useForcedSubtitles { wanted = Self.first(in: forced, languages: options.audioLanguages) }
            item.select(wanted, in: legible)
        }
        publishTracks()
    }

    private static func first(in choices: [AVMediaSelectionOption], languages: String) -> AVMediaSelectionOption? {
        for code in languages.split(separator: ",").map({ SubtitleLanguages.normalize(String($0)) }) {
            if let match = choices.first(where: { SubtitleLanguages.normalize($0.extendedLanguageTag ?? "") == code }) { return match }
        }
        return nil
    }

    private func publishTracks() {
        guard let item = player.currentItem else { return }
        func tracks(_ group: AVMediaSelectionGroup?, _ type: String, _ base: Int) -> [MPVTrack] {
            guard let group else { return [] }
            let chosen = item.currentMediaSelection.selectedMediaOption(in: group)
            return group.options.enumerated().map { index, option in
                MPVTrack(id: base + index, type: type, title: option.displayName, lang: option.extendedLanguageTag, codec: nil,
                         isSelected: option == chosen, isExternal: false,
                         isForced: option.hasMediaCharacteristic(.containsOnlyForcedSubtitles),
                         isDefault: option == group.defaultOption, channels: nil)
            }
        }
        delegate?.mpvTracksChanged(tracks(audible, "audio", Self.audioBase) + tracks(legible, "sub", Self.subtitleBase))
    }

    func selectAudio(_ id: Int) {
        guard let audible, audible.options.indices.contains(id - Self.audioBase) else { return }
        player.currentItem?.select(audible.options[id - Self.audioBase], in: audible)
        publishTracks()
    }

    func selectSubtitle(_ id: Int?) {
        guard let legible else { return }
        let option = id.flatMap { legible.options.indices.contains($0 - Self.subtitleBase) ? legible.options[$0 - Self.subtitleBase] : nil }
        player.currentItem?.select(option, in: legible)
        publishTracks()
    }

    private static func metadata(_ identifier: AVMetadataIdentifier, _ value: String) -> AVMetadataItem {
        let item = AVMutableMetadataItem()
        item.identifier = identifier
        item.value = value as NSString
        item.extendedLanguageTag = "und"
        return item
    }
}

private extension AVPlayer {
    /// Plays at [speed], waiting for enough of the stream first.
    func resume(at speed: Float) {
        play()
        if speed != 1 { rate = speed }
    }
}
