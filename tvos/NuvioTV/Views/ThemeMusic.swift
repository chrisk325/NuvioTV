import AVFoundation
import Combine
import SwiftUI

/// Plays a title's theme over and over while its details page is open (Settings > Home > Theme
/// music): at half volume, fading in, and fading out while something else is on. It carries on
/// where it was once nothing holds it any more.
@MainActor
final class ThemeMusicPlayer: ObservableObject {
    private static let volume: Float = 0.5
    private static let fadeIn = 1.5
    private static let fadeOut = 0.4
    private static let step = 0.04

    private var player: AVPlayer?
    private var observers: Set<AnyCancellable> = []
    private var fade: Task<Void, Never>?
    /// The link wouldn't play: silent for this visit.
    private var failed = false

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

    func start(_ link: String) {
        guard !failed, player == nil, let url = URL(string: link) else { return }
        let item = AVPlayerItem(url: url)
        let player = AVPlayer(playerItem: item)
        player.volume = 0
        player.allowsExternalPlayback = false
        player.actionAtItemEnd = .none
        player.preventsDisplaySleepDuringVideoPlayback = false
        NotificationCenter.default.publisher(for: .AVPlayerItemDidPlayToEndTime, object: item)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.startOver() }
            .store(in: &observers)
        NotificationCenter.default.publisher(for: .AVPlayerItemFailedToPlayToEndTime, object: item)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.giveUp() }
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

    private func giveUp() {
        failed = true
        fade?.cancel()
        player?.pause()
        player = nil
        observers = []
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
