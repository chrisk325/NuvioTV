import AVFoundation
import Combine
import SwiftUI
import NuvioShared

/// Plays a title's theme over and over while its details page is open (Settings > Home > Theme
/// music): at half volume, fading in, and fading out while something else is on. It carries on
/// where it was once nothing holds it any more. A theme that won't play gives way to the next
/// source's (ThemerrDB's full theme, then a preview clip from iTunes).
@MainActor
final class ThemeMusicPlayer: ObservableObject {
    private static let volume: Float = 0.5
    private static let fadeIn = 1.5
    private static let fadeOut = 0.4
    private static let step = 0.04

    private var player: AVPlayer?
    private var observers: Set<AnyCancellable> = []
    private var fade: Task<Void, Never>?
    /// Sources whose theme wouldn't play on this visit.
    private var failed: [ThemeMusicSource] = []
    private var isLooking = false

    /// What keeps the theme quiet.
    enum Hold {
        /// Another page is over this one (or it was left).
        case page
        /// The app isn't in front.
        case scene
        /// A video plays.
        case playback
        /// The page's own trailer has its sound on.
        case trailer
    }
    private var holds: Set<Hold> = []

    /// Looks up the title's theme and plays it.
    func start(_ meta: Meta, core: NuvioCore) {
        guard player == nil, !isLooking else { return }
        isLooking = true
        Task { @MainActor in
            let theme = (try? await core.themeMusic(meta: meta, failed: failed)) ?? nil
            isLooking = false
            if let theme { play(theme, meta: meta, core: core) }
        }
    }

    private func play(_ theme: ThemeMusic, meta: Meta, core: NuvioCore) {
        guard let url = URL(string: theme.url) else { return }
        var options: [String: Any] = [:]
        if let agent = theme.userAgent {
            options["AVURLAssetHTTPHeaderFieldsKey"] = ["User-Agent": agent]
            options[AVURLAssetHTTPUserAgentKey] = agent
        }
        let item = AVPlayerItem(asset: AVURLAsset(url: url, options: options))
        // Some themes only come with a picture, which is never shown: the smallest one will do.
        item.preferredPeakBitRate = 400_000
        let player = AVPlayer(playerItem: item)
        player.volume = 0
        player.allowsExternalPlayback = false
        player.actionAtItemEnd = .none
        player.preventsDisplaySleepDuringVideoPlayback = false
        NotificationCenter.default.publisher(for: .AVPlayerItemDidPlayToEndTime, object: item)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.startOver() }
            .store(in: &observers)
        let giveWay: () -> Void = { [weak self] in self?.tryNext(after: theme.source, item, meta, core) }
        NotificationCenter.default.publisher(for: .AVPlayerItemFailedToPlayToEndTime, object: item)
            .receive(on: DispatchQueue.main)
            .sink { _ in giveWay() }
            .store(in: &observers)
        item.publisher(for: \.status)
            .receive(on: DispatchQueue.main)
            .sink { status in if status == .failed { giveWay() } }
            .store(in: &observers)
        self.player = player
        resume()
    }

    func hold(_ reason: Hold) {
        let wasFree = holds.isEmpty
        holds.insert(reason)
        if wasFree { fadeAway() }
    }

    func release(_ reasons: Hold...) {
        guard !holds.isEmpty else { return }
        holds.subtract(reasons)
        resume()
    }

    /// Reached the end: from the beginning again, fading in like the first time.
    private func startOver() {
        guard let player else { return }
        player.seek(to: .zero)
        guard holds.isEmpty else { return }
        fade?.cancel()
        player.volume = 0
        resume()
    }

    private func tryNext(after source: ThemeMusicSource, _ item: AVPlayerItem, _ meta: Meta, _ core: NuvioCore) {
        guard player?.currentItem === item else { return }
        failed.append(source)
        fade?.cancel()
        player?.pause()
        player = nil
        observers = []
        start(meta, core: core)
    }

    private func resume() {
        guard let player, holds.isEmpty else { return }
        player.play()
        ramp(player, to: Self.volume, seconds: Self.fadeIn, thenPause: false)
    }

    private func fadeAway() {
        guard let player else { return }
        ramp(player, to: 0, seconds: Self.fadeOut, thenPause: true)
    }

    /// The task holds the player, so a fade that has begun finishes even when the page is gone.
    private func ramp(_ player: AVPlayer, to target: Float, seconds: Double, thenPause: Bool) {
        fade?.cancel()
        let from = player.volume
        let steps = max(1, Int(seconds / Self.step))
        fade = Task { @MainActor in
            for index in 1...steps {
                try? await Task.sleep(nanoseconds: UInt64(Self.step * 1_000_000_000))
                if Task.isCancelled { return }
                player.volume = from + (target - from) * Float(index) / Float(steps)
            }
            if thenPause { player.pause() }
        }
    }
}
