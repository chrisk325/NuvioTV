import NuvioShared
import SwiftUI
import UIKit

/// The small picture above the time line while seeking: a second, silent player with next to no
/// buffer that shows the keyframe at the spot (Android's scrub preview). It is opened by the first
/// seek and closed with the controls.
@MainActor
final class SeekPreviewer: ObservableObject, MPVControllerDelegate {
    static let size = CGSize(width: 400, height: 225)

    /// A frame of the video is showing.
    @Published private(set) var isReady = false
    private(set) var controller: MPVController?
    private var target: Double = 0
    private var shown: Double = -1
    private var isSeeking = false
    private var failed = false

    func show(_ seconds: Double, of request: PlaybackRequest, settings: AppSettings) {
        guard settings.seekPreviews, !failed, !request.isLive, !request.isTrailer, request.usenetSource == nil,
              let url = URL(string: request.url) else { return }
        target = seconds
        guard let controller else {
            var options = MPVSetupOptions()
            options.hardwareDecoding = settings.hardwareDecoding
            options.hdrPassthrough = false
            options.silent = true
            options.preview = true
            let player = MPVController()
            player.metalLayer.frame = CGRect(origin: .zero, size: Self.size)
            player.metalLayer.contentsScale = UIScreen.main.nativeScale
            player.delegate = self
            guard player.setup(options) else { failed = true; return }
            self.controller = player
            shown = seconds
            isSeeking = true
            player.setPaused(true)
            player.load(MPVLoadOptions(url: url, headers: request.headers, startSeconds: seconds))
            return
        }
        guard isReady, !isSeeking, abs(shown - target) > 1 else { return }
        shown = target
        isSeeking = true
        controller.seek(to: target)
    }

    func close() {
        controller?.delegate = nil
        controller?.destroy()
        controller = nil
        isReady = false
        isSeeking = false
        failed = false
    }

    func mpvDidUpdate(_ snapshot: MPVController.Snapshot) {
        guard isReady, !snapshot.isBuffering else { return }
        settle()
    }

    func mpvVideoParamsChanged(fps: Double, gamma: String?, primaries: String?, frameReady: Bool) {
        guard frameReady else { return }
        if !isReady { isReady = true }
        settle()
    }

    /// The asked frame is out: on to the newest spot, if it moved meanwhile.
    private func settle() {
        isSeeking = false
        guard abs(shown - target) > 1, let controller else { return }
        shown = target
        isSeeking = true
        controller.seek(to: target)
    }

    func mpvTracksChanged(_ tracks: [MPVTrack]) {}
    func mpvDidReachEnd() {}
    func mpvDidFail(_ message: String) {
        close()
        failed = true
    }
}

/// Holds the preview player's picture.
struct SeekPreviewPicture: UIViewRepresentable {
    let controller: MPVController

    func makeUIView(context: Context) -> UIView {
        let view = UIView(frame: CGRect(origin: .zero, size: SeekPreviewer.size))
        view.backgroundColor = .black
        view.isUserInteractionEnabled = false
        controller.metalLayer.frame = view.bounds
        view.layer.addSublayer(controller.metalLayer)
        return view
    }

    func updateUIView(_ view: UIView, context: Context) {}
}
