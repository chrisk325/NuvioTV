import AVFoundation
import Combine
import SwiftUI

/// Plays a title's theme once while its details page is open (Settings > Home > Theme music), as
/// the Android app does: at half volume, fading in, and fading out when the page is covered. It
/// carries on when the page is back, and ends for this visit once it finishes or a video starts.
@MainActor
final class ThemeMusicPlayer: ObservableObject {
    private static let volume: Float = 0.5
    private static let fadeIn = 1.5
    private static let fadeOut = 0.4
    private static let step = 0.04

    private var player: AVPlayer?
    private var observers: Set<AnyCancellable> = []
    private var fade: Task<Void, Never>?
    /// Finished, or something else took over: nothing plays any more on this visit.
    private(set) var ended = false
    /// Another page is over this one.
    private var covered = false

    func start(_ link: String) {
        guard !ended, player == nil, let url = URL(string: link) else { return }
        let item = AVPlayerItem(url: url)
        let player = AVPlayer(playerItem: item)
        player.volume = 0
        player.allowsExternalPlayback = false
        player.preventsDisplaySleepDuringVideoPlayback = false
        for name in [Notification.Name.AVPlayerItemDidPlayToEndTime, .AVPlayerItemFailedToPlayToEndTime] {
            NotificationCenter.default.publisher(for: name, object: item)
                .receive(on: DispatchQueue.main)
                .sink { [weak self] _ in self?.stop() }
                .store(in: &observers)
        }
        self.player = player
        if !covered { resume() }
    }

    /// The page is showing again.
    func uncover() {
        covered = false
        resume()
    }

    /// Another page covers this one (or it was left).
    func cover() {
        covered = true
        fadeAway()
    }

    /// Ends the theme for this visit.
    func stop() {
        ended = true
        fadeAway()
        player = nil
        observers = []
    }

    private func resume() {
        guard let player, !ended else { return }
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
