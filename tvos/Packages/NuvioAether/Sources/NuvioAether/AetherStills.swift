import AetherEngine
import AVFoundation
import CoreGraphics
import Foundation
import VideoToolbox

/// Pictures out of a stream, read over a connection of its own (opened by the first one).
/// HDR comes out tone mapped.
public final class AetherStillReader: Sendable {
    private let extractor: FrameExtractor
    static let size = CGSize(width: 1600, height: 1600)

    public init(url: URL, headers: [String: String]) {
        extractor = FrameExtractor(url: url, httpHeaders: headers)
    }

    /// The frame showing at [seconds].
    public func still(at seconds: Double) async -> CGImage? {
        await extractor.snapshot(at: max(0, seconds), maxSize: Self.size)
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
    /// The paused picture, and whether it is exactly that one. [reader] opens the stream again; where
    /// that is refused, the segments already here are used, then the system player's own frame (the
    /// only way for Dolby Vision without an HDR10 layer).
    public func pausedStill(reader: AetherStillReader) async -> (image: CGImage, exact: Bool)? {
        guard let engine else { return nil }
        if let image = await reader.still(at: engine.clock.sourceTime) { return (image, true) }
        if Task.isCancelled { return nil }
        if let image = await cachedStill(at: engine.clock.currentTime) { return (image, false) }
        if let item = engine.currentAVPlayerItem, let image = await PlayerItemStill.grab(from: item, seeks: false) {
            return (image, true)
        }
        return nil
    }

    /// A picture from near [seconds] out of what is already downloaded, without another connection.
    public func cachedStill(at seconds: Double) async -> CGImage? {
        await engine?.scrubThumbnail(atSeconds: max(0, seconds), maxWidth: Int(AetherStillReader.size.width))
    }
}
