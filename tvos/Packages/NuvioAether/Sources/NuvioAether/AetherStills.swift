import AetherEngine
import AVFoundation
import CoreGraphics
import Foundation
import VideoToolbox

/// Pictures out of a stream, read over a connection of its own (opened by the first one).
/// HDR comes out tone mapped.
public final class AetherStillReader: Sendable {
    private let extractor: FrameExtractor

    public init(url: URL, headers: [String: String]) {
        extractor = FrameExtractor(url: url, httpHeaders: headers)
    }

    /// The frame showing at [seconds], at most [width] wide.
    public func still(at seconds: Double, width: Int) async -> CGImage? {
        await extractor.snapshot(at: max(0, seconds), maxSize: CGSize(width: width, height: width))
    }

    public func close() async { await extractor.shutdown() }
}

/// The picture an AVPlayer item shows while it is paused.
@MainActor
public enum PlayerItemStill {
    /// [seeks]: a paused item may only hand over its frame after a seek to where it already is.
    public static func grab(from item: AVPlayerItem, seeks: Bool) async -> CGImage? {
        // As SDR, whatever the video is.
        let output = AVPlayerItemVideoOutput(outputSettings: [
            kCVPixelBufferPixelFormatTypeKey as String: Int(kCVPixelFormatType_32BGRA),
            AVVideoColorPropertiesKey: [
                AVVideoColorPrimariesKey: AVVideoColorPrimaries_ITU_R_709_2,
                AVVideoTransferFunctionKey: AVVideoTransferFunction_ITU_R_709_2,
                AVVideoYCbCrMatrixKey: AVVideoYCbCrMatrix_ITU_R_709_2,
            ],
        ])
        item.add(output)
        defer { item.remove(output) }
        for attempt in 0..<12 {
            let time = item.currentTime()
            if attempt == 3, seeks {
                item.seek(to: time, toleranceBefore: .zero, toleranceAfter: .zero, completionHandler: nil)
            }
            if let buffer = output.copyPixelBuffer(forItemTime: time, itemTimeForDisplay: nil) {
                var image: CGImage?
                VTCreateCGImageFromCVPixelBuffer(buffer, options: nil, imageOut: &image)
                return image
            }
            try? await Task.sleep(nanoseconds: 100_000_000)
            if Task.isCancelled { return nil }
        }
        return nil
    }
}

extension AetherPlayer {
    /// How far from the second asked for a picture may be.
    private static let reach = 3.0
    /// From how close to the pause a picture is the one on screen.
    private static let onScreenReach = 0.2

    /// The picture at [seconds] and the second it really shows. The segments already here come first:
    /// they need no other connection. Then [reader], which opens the stream again (nil when that is
    /// not wanted), and for the paused picture ([onScreen]) the system player's own frame, the only
    /// way for Dolby Vision without an HDR10 layer.
    public func still(at seconds: Double, onScreen: Bool, width: Int, reader: AetherStillReader?) async -> (image: CGImage, seconds: Double)? {
        guard let engine else { return nil }
        let wanted = max(0, seconds)
        // The file's own time, for sources that don't start at zero.
        let offset = engine.clock.sourceTime - engine.clock.currentTime
        let held = await engine.scrubPreviewFrame(atSeconds: wanted, refined: true, maxWidth: width) { false }
        if let held, abs(held.actualSeconds - wanted) <= (onScreen ? Self.onScreenReach : Self.reach) {
            return (held.image, held.actualSeconds)
        }
        if Task.isCancelled { return nil }
        if let image = await reader?.still(at: wanted + offset, width: width) { return (image, wanted) }
        if Task.isCancelled { return nil }
        if onScreen, let item = engine.currentAVPlayerItem, let image = await PlayerItemStill.grab(from: item, seeks: false) {
            return (image, wanted)
        }
        // Better than none: it goes along with its own second.
        if let held, abs(held.actualSeconds - wanted) <= Self.reach { return (held.image, held.actualSeconds) }
        return nil
    }
}
