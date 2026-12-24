import AVFoundation
import Combine
import SwiftUI
import UIKit
import NuvioShared

extension Notification.Name {
    /// Posted when a player opens: any hero trailer stops at once.
    static let nuvioPlaybackWillStart = Notification.Name("nuvio.playbackWillStart")
}

/// The hero title's trailer, silent, over its artwork (Settings > Home > Hero trailers). The link
/// is the one the Details page plays (looked up once per title and shared both ways), played by
/// AVPlayer like on the Details page. It starts after [delay] seconds on the same title and only
/// appears once frames are really playing, so a title without a trailer, or a link that doesn't
/// play, just keeps its artwork.
struct HeroTrailer: View {
    @EnvironmentObject private var app: AppModel
    /// nil stops it (no title, or the hero isn't on screen).
    let item: MetaPreview?
    var delay: Double = 1.5
    /// The trailer played to the end.
    var onFinished: (() -> Void)? = nil
    /// True while the trailer is showing.
    var onShowingChange: ((Bool) -> Void)? = nil
    @StateObject private var model = HeroTrailerModel()
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        let enabled = app.settings.heroTrailers && app.core.hasTrailerApi
        ZStack {
            Color.clear
            if let player = model.player {
                PlayerLayerView(player: player)
            }
        }
        .opacity(model.isShowing ? 1 : 0)
        .animation(.easeInOut(duration: 0.6), value: model.isShowing)
        .allowsHitTesting(false)
        .task(id: "\(enabled ? item?.id ?? "" : "")") {
            await model.run(item: enabled ? item : nil, core: app.core, delay: delay)
        }
        .onDisappear { model.stop() }
        .onReceive(NotificationCenter.default.publisher(for: .nuvioPlaybackWillStart)) { _ in model.stop() }
        .onReceive(model.finished) { onFinished?() }
        .onChange(of: model.isShowing) { _, showing in onShowingChange?(showing) }
        // Back from the Home screen / screensaver: carry on where it paused.
        .onChange(of: scenePhase) { _, phase in
            if phase == .active && model.isShowing { model.resume() }
        }
    }
}

/// Plays one hero trailer at a time with its own AVPlayer (a fresh one each time: a player that
/// has failed once can't play again). YouTube's HLS playlist streams smoothly in AVPlayer, given
/// the User-Agent the link was asked with. The details page plays its trailer with this too.
@MainActor
final class HeroTrailerModel: ObservableObject {
    @Published private(set) var player: AVPlayer?
    @Published private(set) var isShowing = false
    let finished = PassthroughSubject<Void, Never>()
    /// Silent until asked for.
    @Published private(set) var isMuted = true
    /// Played to the end.
    private(set) var isDone = false
    private var isPaused = false
    /// Where it was stopped, to carry on from there.
    private var position = 0.0
    private var endObserver: NSObjectProtocol?

    func run(item: MetaPreview?, core: NuvioCore, delay: Double) async {
        stop()
        position = 0
        guard let item else { return }
        await run(core: core, delay: delay) { (try? await core.heroTrailerUrl(preview: item)) ?? nil }
    }

    /// Plays the trailer [find] gives, from where it was last stopped.
    func run(core: NuvioCore, delay: Double, find: @MainActor () async -> String?) async {
        stop()
        try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
        guard !Task.isCancelled else { return }
        guard let link = await find(),
              !Task.isCancelled, let url = URL(string: link) else { return }
        var options: [String: Any] = [:]
        let headers = core.trailerHeaders(url: link)
        if !headers.isEmpty {
            options["AVURLAssetHTTPHeaderFieldsKey"] = headers
            if let agent = headers.first(where: { $0.key.caseInsensitiveCompare("User-Agent") == .orderedSame })?.value {
                options[AVURLAssetHTTPUserAgentKey] = agent
            }
        }
        let playerItem = AVPlayerItem(asset: AVURLAsset(url: url, options: options))
        let player = AVPlayer(playerItem: playerItem)
        player.isMuted = isMuted
        player.allowsExternalPlayback = false
        player.preventsDisplaySleepDuringVideoPlayback = false
        player.actionAtItemEnd = .pause
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: playerItem, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                guard let self else { return }
                self.isDone = true
                self.stop()
                self.finished.send()
            }
        }
        self.player = player
        let start = position
        if start > 0 { player.seek(to: CMTime(seconds: start, preferredTimescale: 600), completionHandler: { _ in }) }
        if !isPaused { player.play() }

        // Shown once frames really play (up to 15 s); a link that doesn't start is dropped.
        var started = false
        var waited = 0
        while waited < 150 {
            // Held back on purpose: that isn't the link's fault.
            if !isPaused { waited += 1 }
            if Task.isCancelled || self.player !== player { return }
            if playerItem.status == .failed || player.status == .failed { break }
            if player.timeControlStatus == .playing && playerItem.currentTime().seconds > start + 0.3 {
                started = true
                break
            }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        guard started else {
            if self.player === player {
                core.forgetTrailerUrl(url: link)
                stop()
            }
            return
        }
        isShowing = true
        // While it shows: a failed link fades back to the artwork (looked up afresh next time).
        while isShowing && self.player === player {
            try? await Task.sleep(nanoseconds: 500_000_000)
            if Task.isCancelled || self.player !== player || !isShowing { return }
            if playerItem.status == .failed || player.status == .failed {
                core.forgetTrailerUrl(url: link)
                stop()
                return
            }
        }
    }

    func resume() { if !isPaused { player?.play() } }

    /// Holds the picture where it is.
    func setPaused(_ paused: Bool) {
        isPaused = paused
        if paused { player?.pause() } else { player?.play() }
    }

    func toggleSound() {
        isMuted.toggle()
        player?.isMuted = isMuted
    }

    func stop() {
        if isShowing, let time = player?.currentTime().seconds, time.isFinite { position = time }
        isShowing = false
        player?.pause()
        player?.replaceCurrentItem(with: nil)
        player = nil
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = nil
    }
}

/// An AVPlayer's picture, filling its frame.
struct PlayerLayerView: UIViewRepresentable {
    let player: AVPlayer

    final class LayerView: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    }

    func makeUIView(context: Context) -> LayerView {
        let view = LayerView()
        view.backgroundColor = .clear
        view.isUserInteractionEnabled = false
        view.playerLayer.videoGravity = .resizeAspectFill
        view.playerLayer.player = player
        return view
    }

    func updateUIView(_ view: LayerView, context: Context) {
        if view.playerLayer.player !== player { view.playerLayer.player = player }
    }
}

/// Reports whether this view is (mostly) on screen, so the hero trailer stops when the hero is
/// scrolled away.
struct OnScreenReporter: View {
    let onChange: (Bool) -> Void

    var body: some View {
        GeometryReader { geo in
            let frame = geo.frame(in: .global)
            let screen = UIScreen.main.bounds
            let visible = frame.maxY > screen.minY + frame.height * 0.4 && frame.minY < screen.maxY - frame.height * 0.4
            Color.clear
                .onAppear { onChange(visible) }
                .onChange(of: visible) { _, now in onChange(now) }
        }
    }
}
