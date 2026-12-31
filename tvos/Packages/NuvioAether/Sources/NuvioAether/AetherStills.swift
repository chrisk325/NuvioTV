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

/// What a player has on screen.
public struct ScreenPicture: Sendable {
    /// Where the player says it is.
    public let seconds: Double
    /// False while the player seeks or loads: it already tells the new position, over the old picture.
    public let isUp: Bool

    public init(seconds: Double, isUp: Bool) {
        self.seconds = seconds
        self.isUp = isUp
    }
}

/// What a player shows, once that is the picture of the pause (Android pausedPicture). A picture of
/// another moment is worse than none.
@MainActor
public enum PausedPicture {
    /// How far the player may be from the pause for its picture to still be the paused one.
    private static let samePlace = 0.5
    /// How long a seek may take before the picture is taken from the stream instead.
    private static let longestWait = 10.0

    /// Nil when the player is somewhere else, or went there in the meantime.
    public static func take(at pausedAt: Double, on screen: @MainActor () async -> ScreenPicture?,
                            grab: @MainActor () async -> CGImage?) async -> CGImage? {
        guard await isUp(at: pausedAt, on: screen), let image = await grab() else { return nil }
        guard let now = await screen(), now.isUp, isThere(now, pausedAt) else { return nil }
        return image
    }

    /// Waits for the picture at [pausedAt]; false when it does not come.
    static func isUp(at pausedAt: Double, on screen: @MainActor () async -> ScreenPicture?) async -> Bool {
        let end = Date().addingTimeInterval(longestWait)
        while let now = await screen(), isThere(now, pausedAt) {
            if now.isUp { return true }
            guard Date() < end, !Task.isCancelled else { return false }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        return false
    }

    private static func isThere(_ now: ScreenPicture, _ pausedAt: Double) -> Bool {
        abs(now.seconds - pausedAt) <= samePlace
    }
}

/// The picture an AVPlayer item shows while it is paused.
@MainActor
public enum PlayerItemStill {
    /// From how close to the item's own time a frame is the one showing; an older one is from before a seek.
    private static let reach = 0.5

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
            var shown = CMTime.invalid
            if let buffer = output.copyPixelBuffer(forItemTime: time, itemTimeForDisplay: &shown),
               !shown.isNumeric || abs(shown.seconds - time.seconds) <= reach {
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

    /// Where the engine is and whether its picture is that one yet; nil when it has none.
    public var screenPicture: ScreenPicture? {
        guard let engine else { return nil }
        let isUp: Bool
        switch engine.playbackPhase {
        case .idle, .error: return nil
        // The end has its last picture up as well.
        case .playing, .paused, .ended: isUp = true
        default: isUp = false
        }
        return ScreenPicture(seconds: engine.clock.currentTime, isUp: isUp)
    }

    /// The picture at [seconds] and the second it really shows. The segments already here come first:
    /// they need no other connection. Then [reader], which opens the stream again (nil when that is
    /// not wanted), and for the paused picture ([onScreen]) the system player's own frame, the only
    /// way for Dolby Vision without an HDR10 layer.
    public func still(at seconds: Double, onScreen: Bool, width: Int, reader: AetherStillReader?) async -> (image: CGImage, seconds: Double)? {
        guard let engine else { return nil }
        let wanted = max(0, seconds)
        let isUp = await onScreen ? PausedPicture.isUp(at: wanted, on: { self.screenPicture }) : false
        if Task.isCancelled { return nil }
        noteFileStart()
        let held = await engine.scrubPreviewFrame(atSeconds: wanted, refined: true, maxWidth: width) { false }
        if let held, abs(held.actualSeconds - wanted) <= (onScreen ? Self.onScreenReach : Self.reach) {
            return (held.image, held.actualSeconds)
        }
        if Task.isCancelled { return nil }
        if let fileStart, let image = await reader?.still(at: wanted + fileStart, width: width) { return (image, wanted) }
        if Task.isCancelled { return nil }
        if isUp, let item = engine.currentAVPlayerItem,
           let image = await PausedPicture.take(at: wanted, on: { self.screenPicture }, grab: {
               await PlayerItemStill.grab(from: item, seeks: false)
           }) {
            return (image, wanted)
        }
        // Better than none: it goes along with its own second.
        if let held, abs(held.actualSeconds - wanted) <= Self.reach { return (held.image, held.actualSeconds) }
        return nil
    }
}
