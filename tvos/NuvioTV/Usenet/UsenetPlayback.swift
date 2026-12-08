import Foundation
import SwiftUI
import NuvioShared

/// Opens Usenet releases through the shared engine client (with automatic fallback when it's on)
/// and builds the player request for the session's loopback URL.
@MainActor
enum UsenetOpener {
    /// The season / episode the engine picks a pack's file by (-1: a movie).
    static func numbers(_ target: StreamTarget) -> (Int32, Int32) {
        (target.video?.season?.int32Value ?? -1, target.video?.episode?.int32Value ?? -1)
    }

    /// Opens [stream] (falling back through [shown] when enabled); [onAttempt] gets "Trying next stream…" messages.
    static func open(
        _ stream: AddonStream,
        shown: [AddonStream],
        target: StreamTarget,
        core: NuvioCore,
        onAttempt: @escaping @MainActor (String) -> Void
    ) async throws -> UsenetOpened {
        let (season, episode) = numbers(target)
        // An open waiting for its release's PAR2 repair shows how far the repair has got.
        let engine = core.usenet.engine
        let repairMessages = Task { @MainActor in
            var last: String?
            while !Task.isCancelled {
                if let progress = engine.repairProgress, progress.message != last {
                    last = progress.message
                    onAttempt(progress.message)
                }
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
        defer { repairMessages.cancel() }
        return try await core.usenet.openWithFallback(
            selected: stream,
            shown: shown,
            season: season,
            episode: episode,
            onAttempt: { message in
                Task { @MainActor in onAttempt(message) }
            }
        )
    }

    /// The player request for an opened release: it plays the engine's URL and keeps the release for
    /// first-frame / failure bookkeeping and in-player fallback.
    static func request(_ opened: UsenetOpened, shown: [AddonStream], target: StreamTarget, core: NuvioCore) -> PlaybackRequest? {
        guard var request = PlaybackRequest.make(
            stream: opened.playback.stream,
            target: target,
            resume: core.progressFor(videoId: target.videoId)
        ) else { return nil }
        request.usenetSource = opened.source
        request.usenetShown = shown
        request.filename = opened.playback.filename
        request.videoSize = opened.playback.size
        return request
    }

    /// A short reason for an open that failed, without URLs or keys.
    static func message(_ error: Error) -> String {
        let text = (error as NSError).localizedDescription
        return UsenetFailureText.redacted(text)
    }
}

extension UsenetOpener {
    /// Waits for the PAR2 repair [key], showing its progress through [onProgress]; true when it rebuilt
    /// what was missing.
    static func awaitRepair(_ key: String, core: NuvioCore, onProgress: @escaping @MainActor (String) -> Void) async -> Bool {
        let engine = core.usenet.engine
        let messages = Task { @MainActor in
            while !Task.isCancelled {
                if let progress = engine.repairProgress { onProgress(progress.message) }
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
        defer { messages.cancel() }
        return (try? await engine.awaitRepair(key: key).boolValue) ?? false
    }
}

enum UsenetFailureText {
    static func redacted(_ text: String) -> String {
        UsenetEngineKt.usenetRedacted(message: text)
    }
}

extension RuntimeText {
    /// The episode's or movie's runtime in minutes ("2h 10m", "130 min"); 0 when unknown.
    static func minutes(video: Video?, meta: Meta) -> Int {
        if let video, video.runtimeMinutes > 0 { return Int(video.runtimeMinutes) }
        guard let text = meta.runtime?.lowercased() else { return 0 }
        var total = 0
        let scanner = Scanner(string: text)
        while !scanner.isAtEnd {
            if let value = scanner.scanInt() {
                let rest = text[scanner.currentIndex...].trimmingCharacters(in: .whitespaces)
                total += rest.hasPrefix("h") ? value * 60 : value
            } else {
                _ = scanner.scanCharacter()
            }
        }
        return total
    }
}

/// Built-in Usenet labels' colours (Android's badge colours).
enum UsenetBadge {
    static func color(_ label: String) -> Color {
        switch label {
        case "UNAVAILABLE": return Color(red: 0.42, green: 0.46, blue: 0.49)
        case "AVAILABLE": return Color(red: 0.10, green: 0.53, blue: 0.33)
        case "SEASON PACK": return Color(red: 0.44, green: 0.26, blue: 0.76)
        default:
            if label.hasSuffix("FAILED") { return Color(red: 0.99, green: 0.49, blue: 0.08) }
            if label.hasSuffix("PLAYED") { return Color(red: 0.04, green: 0.64, blue: 0.75) }
            if label.contains("BLU-RAY") { return Color(red: 0.04, green: 0.37, blue: 0.84) }
            return Color.gray.opacity(0.6)
        }
    }
}

enum CatalogYear {
    /// The title's first year ("2019–2023" → 2019), 0 when unknown: built-in Usenet title searches use it.
    static func of(_ meta: Meta) -> Int32 {
        let text = meta.releaseInfo ?? ""
        return Int32(text.prefix(4)) ?? 0
    }
}
