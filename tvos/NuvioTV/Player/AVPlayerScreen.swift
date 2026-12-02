import AVKit
import SwiftUI
import NuvioShared

/// Fallback engine (Settings ▸ Player ▸ Apple player): HLS/MP4/MOV only.
struct AVPlayerScreen: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let request: PlaybackRequest

    @StateObject private var model = AVPlayerModel()
    @FocusState private var backFocused: Bool
    @State private var countdown = 0
    @State private var closeTask: Task<Void, Never>?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let message = model.errorMessage {
                // The system player is removed so it can't hold the remote; Back is focused and
                // the screen closes by itself after a few seconds.
                VStack(spacing: 24) {
                    MessageView(
                        title: "Playback failed",
                        message: message + "\n\nApple TV's built-in player supports MP4/MOV/HLS. MKV and some codecs need a different stream."
                    )
                    .frame(maxHeight: 560)
                    Button(countdown > 0 ? "Back (\(countdown))" : "Back") { leave() }
                        .focused($backFocused)
                }
                .onAppear { startClosing() }
                .onExitCommand { leave() }
            } else {
                PlayerViewController(player: model.player)
                    .ignoresSafeArea()
            }
        }
        .onAppear { model.start(request, core: app.core) }
        .onDisappear {
            closeTask?.cancel()
            model.stop()
        }
    }

    private func startClosing() {
        closeTask?.cancel()
        countdown = 5
        DispatchQueue.main.async { backFocused = true }
        closeTask = Task { @MainActor in
            while countdown > 0 {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if Task.isCancelled { return }
                countdown -= 1
            }
            leave()
        }
    }

    private func leave() {
        closeTask?.cancel()
        closeTask = nil
        dismiss()
    }
}

/// Owns the AVPlayer, resumes from saved progress and reports progress back to the shared core.
@MainActor
final class AVPlayerModel: ObservableObject {
    let player = AVPlayer()
    @Published var errorMessage: String?

    private var request: PlaybackRequest?
    private var core: NuvioCore?
    private var timeObserver: Any?
    private var statusObservation: NSKeyValueObservation?
    private var endObserver: NSObjectProtocol?
    private var finished = false

    func start(_ request: PlaybackRequest, core: NuvioCore) {
        guard self.request == nil else { return }
        self.request = request
        self.core = core

        guard let url = URL(string: request.url) else {
            errorMessage = "Invalid stream URL."
            return
        }
        var options: [String: Any] = [:]
        if !request.headers.isEmpty {
            // Widely used AVURLAsset option for per-request HTTP headers (proxyHeaders.request).
            options["AVURLAssetHTTPHeaderFieldsKey"] = request.headers
        }
        // The stream's own User-Agent (YouTube trailer links only play with the one they were asked
        // with), else the app-wide one (Settings > About > Network), else nuviotvos/1.0.0.
        options[AVURLAssetHTTPUserAgentKey] =
            request.headers.first(where: { $0.key.caseInsensitiveCompare("User-Agent") == .orderedSame })?.value
            ?? AppUserAgent.shared.orDefault(fallback: NuvioUserAgent.default)
        let item = AVPlayerItem(asset: AVURLAsset(url: url, options: options))
        item.externalMetadata = [metadataItem(.commonIdentifierTitle, request.title)]

        let audioLanguages = TrackLanguages.audio(
            preferred: core.settings.preferredAudioLanguage,
            secondary: core.settings.secondaryAudioLanguage,
            originalLanguage: request.meta.language
        )
        statusObservation = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            let status = item.status
            let message = item.error?.localizedDescription
            Task { @MainActor in
                if status == .readyToPlay {
                    if let source = request.usenetSource { core.usenet.engine.firstFrame(url: request.url, stream: source) }
                    await Self.selectAudio(in: item, languages: audioLanguages)
                } else if status == .failed {
                    var text = message ?? "The stream couldn't be opened."
                    if let source = request.usenetSource {
                        let kind = (try? await core.usenet.engine.liveStats(url: request.url))?.failure
                        core.usenet.engine.playbackFailed(stream: source, kind: kind)
                        text = UsenetEngineKt.usenetFailureExplanation(kind: kind) ?? text
                    }
                    self?.errorMessage = text
                }
            }
        }
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.finished = true
                self?.saveProgress()
            }
        }

        player.replaceCurrentItem(with: item)
        if request.startPositionMs > 0 {
            player.seek(to: CMTime(value: request.startPositionMs, timescale: 1000))
        }
        player.play()

        timeObserver = player.addPeriodicTimeObserver(
            forInterval: CMTime(seconds: 10, preferredTimescale: 1),
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated { self?.saveProgress() }
        }
    }

    /// Picks the first audio track in the preferred languages (default audio language setting).
    private static func selectAudio(in item: AVPlayerItem, languages: [String]) async {
        guard !languages.isEmpty,
              let group = try? await item.asset.loadMediaSelectionGroup(for: .audible) else { return }
        for code in languages {
            if let option = group.options.first(where: {
                TrackLanguages.normalize($0.extendedLanguageTag ?? $0.locale?.identifier) == code
            }) {
                item.select(option, in: group)
                return
            }
        }
    }

    func stop() {
        saveProgress()
        player.pause()
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        timeObserver = nil
        endObserver = nil
        statusObservation?.invalidate()
        statusObservation = nil
        player.replaceCurrentItem(with: nil)
    }

    private func saveProgress() {
        guard let request, request.tracksProgress, let core, let item = player.currentItem else { return }
        let duration = item.duration.seconds
        guard duration.isFinite, duration > 0 else { return }
        let position = finished ? duration : player.currentTime().seconds
        guard position.isFinite, position > 0 else { return }
        core.saveProgress(
            meta: request.meta,
            videoId: request.videoId,
            season: request.video?.season,
            episode: request.video?.episode,
            episodeTitle: request.video?.title,
            positionMs: Int64(position * 1000),
            durationMs: Int64(duration * 1000)
        )
    }

    private func metadataItem(_ identifier: AVMetadataIdentifier, _ value: String) -> AVMetadataItem {
        let item = AVMutableMetadataItem()
        item.identifier = identifier
        item.value = value as NSString
        item.extendedLanguageTag = "und"
        return item.copy() as! AVMetadataItem
    }
}

struct PlayerViewController: UIViewControllerRepresentable {
    let player: AVPlayer

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let controller = AVPlayerViewController()
        controller.player = player
        return controller
    }

    func updateUIViewController(_ controller: AVPlayerViewController, context: Context) {
        if controller.player !== player { controller.player = player }
    }
}
