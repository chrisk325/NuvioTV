import AVFoundation
import CoreText
import Foundation
import Libmpv
import NuvioAether
import NuvioShared
import UIKit

/// One audio / subtitle / video track as reported by mpv's `track-list`.
struct MPVTrack: Identifiable, Hashable {
    let id: Int
    let type: String          // "video" | "audio" | "sub"
    let title: String?
    let lang: String?
    let codec: String?
    let isSelected: Bool
    let isExternal: Bool
    let isForced: Bool
    let isDefault: Bool
    let channels: Int?

    /// Main line: language plus title, without repeating the language when the title already
    /// starts with it (add-on subtitles are titled "English · OpenSubtitles v3").
    var label: String {
        let language = lang.flatMap { code -> String? in
            guard !code.isEmpty else { return nil }
            return Locale.current.localizedString(forLanguageCode: code) ?? code
        }
        let cleanTitle = title?.trimmingCharacters(in: .whitespaces)
        switch (language, cleanTitle) {
        case let (language?, title?) where !title.isEmpty && title != lang:
            return title.lowercased().hasPrefix(language.lowercased()) ? title : "\(language) · \(title)"
        case let (language?, _):
            return language
        case (nil, let title?) where !title.isEmpty:
            return title
        default:
            return "Track \(id)"
        }
    }

    /// Secondary line: codec, channels, forced / external.
    var details: String? {
        var parts: [String] = []
        if let codec { parts.append(codec.uppercased()) }
        if let channels, channels > 0 { parts.append(Self.channelLabel(channels)) }
        if isForced { parts.append("Forced") }
        if isExternal { parts.append("External") }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    var displayName: String {
        details.map { "\(label)  (\($0))" } ?? label
    }

    private static func channelLabel(_ count: Int) -> String {
        switch count {
        case 1: return "Mono"
        case 2: return "Stereo"
        case 6: return "5.1"
        case 8: return "7.1"
        default: return "\(count)ch"
        }
    }
}

/// Player resize modes (Android player's aspect ratio button).
enum PlayerAspectMode: String, CaseIterable, Identifiable {
    case fit, zoom, stretch, ratio16x9, ratio4x3

    var id: String { rawValue }

    var title: String {
        switch self {
        case .fit: return "Fit"
        case .zoom: return "Zoom"
        case .stretch: return "Stretch"
        case .ratio16x9: return "16:9"
        case .ratio4x3: return "4:3"
        }
    }

    var detail: String {
        switch self {
        case .fit: return "Whole picture, with black bars"
        case .zoom: return "Fill the screen, cropping the edges"
        case .stretch: return "Fill the screen, distorting the picture"
        case .ratio16x9: return "Force a 16:9 picture"
        case .ratio4x3: return "Force a 4:3 picture"
        }
    }
}

/// Everything mpv needs to open a stream.
struct MPVLoadOptions {
    var url: URL
    var headers: [String: String] = [:]
    var startSeconds: Double = 0
    var title: String = ""
    /** A separate audio stream played with the video (YouTube trailers' HLS audio playlist). */
    var audioUrl: String? = nil
    /// A live channel (AetherEngine opens it with its live pipeline).
    var isLive = false
}

/// Settings applied before `mpv_initialize` (mirrors AppSettings in the shared core).
struct MPVSetupOptions {
    var hardwareDecoding = true
    var hdrPassthrough = true
    var cacheSeconds = 120
    var audioLanguages = ""        // "en,de"
    var subtitleLanguages = ""     // "en,es"
    var subtitlesEnabled = true
    var useForcedSubtitles = true
    var subtitleLook = SubtitleLook()
    var subtitleDelay = 0.0        // seconds
    var audioDelay = 0.0           // seconds
    var dialogueBoost = 0          // 0 off … 3 high
    /// Picture only (no audio or subtitle tracks): the Home hero's silent trailers.
    var silent = false
    /// Shows single frames only (the seek preview): hardly anything is read ahead.
    var preview = false
}

protocol MPVControllerDelegate: AnyObject {
    @MainActor func mpvDidUpdate(_ snapshot: MPVController.Snapshot)
    @MainActor func mpvTracksChanged(_ tracks: [MPVTrack])
    /// [frameReady]: the first frame is decoded, so fps and gamma (SDR / HDR) are final.
    @MainActor func mpvVideoParamsChanged(fps: Double, gamma: String?, primaries: String?, frameReady: Bool)
    @MainActor func mpvDidReachEnd()
    @MainActor func mpvDidFail(_ message: String)
}

/// Thin Swift wrapper around libmpv rendering into a CAMetalLayer through MoltenVK (vo=gpu-next),
/// following MPVKit's tvOS demo. All mpv calls are thread-safe; events are read on `queue`.
final class MPVController {
    struct Snapshot {
        var position: Double = 0
        var duration: Double = 0
        var isPaused = false
        var isBuffering = true
        var cacheSeconds: Double = 0
        var speed: Double = 1
    }

    let metalLayer = MPVMetalLayer()
    weak var delegate: MPVControllerDelegate?

    private var handle: OpaquePointer?
    private let queue = DispatchQueue(label: "nuvio.mpv.events", qos: .userInitiated)
    /// Property sets and commands run here so a busy mpv core never stalls the UI thread.
    private let commandQueue = DispatchQueue(label: "nuvio.mpv.commands", qos: .userInteractive)
    private var snapshot = Snapshot()
    private var didStartPlayback = false
    // Buffering = loading a file, seeking, or waiting on the network cache (mpv's own signals).
    private var waitingForFile = true
    private var seeking = false
    private var pausedForCache = false

    private func updateBuffering() {
        snapshot.isBuffering = waitingForFile || seeking || pausedForCache
    }
    private var lastPublish = Date.distantPast

    init() {
        metalLayer.framebufferOnly = true
        metalLayer.backgroundColor = UIColor.black.cgColor
    }

    deinit {
        destroy()
    }

    // MARK: Lifecycle

    func setup(_ options: MPVSetupOptions) -> Bool {
        guard handle == nil, let mpv = mpv_create() else { return handle != nil }
        handle = mpv

#if DEBUG
        mpv_request_log_messages(mpv, "warn")
#else
        mpv_request_log_messages(mpv, "error")
#endif
        var layerRef = metalLayer
        mpv_set_option(mpv, "wid", MPV_FORMAT_INT64, &layerRef)

        set(option: "vo", "gpu-next")
        set(option: "gpu-api", "vulkan")
        set(option: "gpu-context", "moltenvk")
        set(option: "hwdec", options.hardwareDecoding ? "videotoolbox" : "no")
        set(option: "video-rotate", "no")
        set(option: "keep-open", "yes")
        set(option: "idle", "yes")
        set(option: "target-colorspace-hint", options.hdrPassthrough ? "yes" : "no")
        set(option: "hdr-compute-peak", "auto")
        // Pictures for the pause screen's "In this scene" come out as SDR, not as raw HDR values.
        set(option: "screenshot-tag-colorspace", "no")

        // Networking / cache (debrid & CDN streams).
        set(option: "cache", "yes")
        set(option: "cache-secs", String(options.cacheSeconds))
        set(option: "demuxer-max-bytes", "400MiB")
        set(option: "demuxer-max-back-bytes", "100MiB")
        set(option: "demuxer-readahead-secs", "20")
        set(option: "network-timeout", "30")
        // Faster start:
        // - resuming jumps to the keyframe before the saved spot instead of decoding every frame
        //   up to it (seconds on 4K HEVC); user seeks already go by keyframes.
        set(option: "hr-seek", "no")
        // - TS / HLS streams (live channels too) are probed for 1 s instead of ffmpeg's 5 s.
        set(option: "demuxer-lavf-analyzeduration", "1")
        // - playback starts once a little is buffered, so it doesn't stall right after starting.
        set(option: "cache-pause-initial", "yes")
        set(option: "cache-pause-wait", "1.5")
        set(option: "user-agent", Self.defaultUserAgent)
        set(option: "stream-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_delay_max=5")

        // Audio / subtitles (libass renders ASS/SSA with full typesetting).
        if !options.audioLanguages.isEmpty { set(option: "alang", options.audioLanguages) }
        if !options.subtitleLanguages.isEmpty { set(option: "slang", options.subtitleLanguages) }
        set(option: "subs-with-matching-audio", options.useForcedSubtitles ? "forced" : "yes")
        set(option: "subs-fallback", options.subtitlesEnabled ? "yes" : "no")
        set(option: "subs-fallback-forced", options.useForcedSubtitles ? "always" : "no")
        if !options.subtitlesEnabled { set(option: "sid", "no") }
        set(option: "sub-auto", "no")
        set(option: "sub-codepage", "auto")
        // Text subtitles (SRT, WebVTT…) in the Apple TV's system font, San Francisco (SF Pro),
        // written out under a family name libass matches (see SystemSubtitleFont).
        if let font = SystemSubtitleFont.prepared {
            set(option: "sub-fonts-dir", font.directory)
            set(option: "sub-font", font.family)
        }
        set(option: "embeddedfonts", "yes")
        for (name, value) in options.subtitleLook.mpvOptions { set(option: name, value) }
        set(option: "sub-delay", String(format: "%.3f", options.subtitleDelay))
        set(option: "audio-delay", String(format: "%.3f", options.audioDelay))
        set(option: "audio-channels", "auto-safe")
        if options.preview {
            set(option: "cache-secs", "2")
            set(option: "demuxer-max-bytes", "16MiB")
            set(option: "demuxer-max-back-bytes", "4MiB")
            set(option: "demuxer-readahead-secs", "0")
            set(option: "cache-pause-initial", "no")
            set(option: "vd-lavc-skiploopfilter", "all")
        }
        if options.silent {
            set(option: "aid", "no")
            set(option: "sid", "no")
        }
        if let filter = DialogueEnhancer.filter(level: options.dialogueBoost) { set(option: "af", filter) }

        guard mpv_initialize(mpv) >= 0 else {
            mpv_terminate_destroy(mpv)
            handle = nil
            return false
        }

        mpv_observe_property(mpv, 0, "time-pos", MPV_FORMAT_DOUBLE)
        mpv_observe_property(mpv, 0, "duration", MPV_FORMAT_DOUBLE)
        mpv_observe_property(mpv, 0, "pause", MPV_FORMAT_FLAG)
        mpv_observe_property(mpv, 0, "paused-for-cache", MPV_FORMAT_FLAG)
        mpv_observe_property(mpv, 0, "core-idle", MPV_FORMAT_FLAG)
        mpv_observe_property(mpv, 0, "seeking", MPV_FORMAT_FLAG)
        mpv_observe_property(mpv, 0, "demuxer-cache-duration", MPV_FORMAT_DOUBLE)
        mpv_observe_property(mpv, 0, "eof-reached", MPV_FORMAT_FLAG)
        mpv_observe_property(mpv, 0, "speed", MPV_FORMAT_DOUBLE)
        mpv_observe_property(mpv, 0, "track-list/count", MPV_FORMAT_INT64)
        mpv_observe_property(mpv, 0, "aid", MPV_FORMAT_STRING)
        mpv_observe_property(mpv, 0, "sid", MPV_FORMAT_STRING)
        mpv_observe_property(mpv, 0, "video-params/gamma", MPV_FORMAT_STRING)
        mpv_observe_property(mpv, 0, "container-fps", MPV_FORMAT_DOUBLE)

        mpv_set_wakeup_callback(mpv, { ctx in
            guard let ctx else { return }
            let controller = Unmanaged<MPVController>.fromOpaque(ctx).takeUnretainedValue()
            controller.readEvents()
        }, Unmanaged.passUnretained(self).toOpaque())
        return true
    }

    func destroy() {
        guard let mpv = handle else { return }
        handle = nil
        mpv_set_wakeup_callback(mpv, nil, nil)
        // After any queued commands, then after any in-flight event read.
        let events = queue
        commandQueue.async { events.async { mpv_terminate_destroy(mpv) } }
    }

    // MARK: Playback

    /// Sent when a stream names no User-Agent: the user's app-wide one (Settings > About >
    /// Network), else kuviotvos/1.0.0. Set per file, so a changed setting reaches the next stream.
    static var defaultUserAgent: String { AppUserAgent.shared.orDefault(fallback: NuvioUserAgent.default) }

    func load(_ options: MPVLoadOptions) {
        // A User-Agent given for the stream replaces mpv's own (sent as a second header field it
        // was ignored); YouTube links only play with the one they were asked with.
        var headers = options.headers
        let agentKey = headers.keys.first { $0.caseInsensitiveCompare("User-Agent") == .orderedSame }
        let agent = agentKey.flatMap { headers.removeValue(forKey: $0) }
        set(property: "user-agent", agent ?? Self.defaultUserAgent)
        if !headers.isEmpty {
            // mpv list option: "Key: Value,Key2: Value2" (commas inside values must be escaped).
            let fields = headers.map { key, value in
                "\(key): \(value.replacingOccurrences(of: ",", with: "\\,"))"
            }.joined(separator: ",")
            set(property: "http-header-fields", fields)
        } else {
            set(property: "http-header-fields", "")
        }
        if !options.title.isEmpty { set(property: "force-media-title", options.title) }
        didStartPlayback = false
        queue.async { [weak self] in
            self?.waitingForFile = true
            self?.updateBuffering()
        }
        var fileOptions: [String] = []
        if options.startSeconds > 1 { fileOptions.append("start=\(Int(options.startSeconds))") }
        if let audio = options.audioUrl, !audio.isEmpty {
            // %length% quoting: the address may contain commas.
            fileOptions.append("audio-files-append=%\(audio.utf8.count)%\(audio)")
        }
        // mpv ≥ 0.38: loadfile <url> <flags> <index> <options>
        command("loadfile", [options.url.absoluteString, "replace", "-1", fileOptions.joined(separator: ",")])
    }

    func play() { set(flag: "pause", false) }
    func pause() { set(flag: "pause", true) }
    func setPaused(_ paused: Bool) { set(flag: "pause", paused) }

    func seek(to seconds: Double) {
        command("seek", [String(format: "%.3f", max(0, seconds)), "absolute+keyframes"])
    }

    func seek(by seconds: Double) {
        command("seek", [String(format: "%.3f", seconds), "relative+keyframes"])
    }

    func setSpeed(_ speed: Double) { set(property: "speed", String(format: "%.2f", speed)) }

    func selectAudio(_ id: Int) { set(property: "aid", String(id)) }

    func selectSubtitle(_ id: Int?) { set(property: "sid", id.map(String.init) ?? "no") }

    /// Loads an external (add-on) subtitle without selecting it.
    func addSubtitle(url: String, title: String, lang: String, select: Bool = false) {
        command("sub-add", [url, select ? "select" : "auto", title, lang])
    }

    func setSubtitleDelay(_ seconds: Double) { set(property: "sub-delay", String(format: "%.3f", seconds)) }
    func setAudioDelay(_ seconds: Double) { set(property: "audio-delay", String(format: "%.3f", seconds)) }

    /// Dialogue enhancer on the audio (no other audio filters are used, so it owns "af").
    func setDialogueBoost(_ level: Int) {
        set(property: "af", DialogueEnhancer.filter(level: level) ?? "")
    }

    /// Styled ASS subtitles keep their own look unless they are restyled; picture subtitles only
    /// follow the size and the position.
    func setSubtitleLook(_ look: SubtitleLook) {
        for (name, value) in look.mpvOptions { set(property: name, value) }
    }

    /// Fit, zoom (crop to fill), stretch or a forced aspect ratio. Each mode resets the others.
    func setAspect(_ mode: PlayerAspectMode) {
        set(property: "keepaspect", mode == .stretch ? "no" : "yes")
        set(property: "panscan", mode == .zoom ? "1.0" : "0.0")
        switch mode {
        case .ratio16x9: set(property: "video-aspect-override", "16:9")
        case .ratio4x3: set(property: "video-aspect-override", "4:3")
        default: set(property: "video-aspect-override", "no")
        }
    }

    /// The video frame on screen, without subtitles.
    func screenshot() async -> CGImage? {
        guard let handle else { return nil }
        return await withCheckedContinuation { continuation in
            // destroy() waits for this queue before the handle goes.
            commandQueue.async { continuation.resume(returning: Self.screenshot(handle)) }
        }
    }

    /// Where the player is, and whether the picture of its last seek is up (also while paused); nil
    /// when no file is open.
    func screenPicture() async -> ScreenPicture? {
        guard let handle else { return nil }
        return await withCheckedContinuation { continuation in
            commandQueue.async {
                var seconds = 0.0
                var seeking: Int32 = 0
                guard mpv_get_property(handle, "time-pos", MPV_FORMAT_DOUBLE, &seconds) >= 0,
                      mpv_get_property(handle, "seeking", MPV_FORMAT_FLAG, &seeking) >= 0 else {
                    return continuation.resume(returning: nil)
                }
                continuation.resume(returning: ScreenPicture(seconds: seconds, isUp: seeking == 0))
            }
        }
    }

    /// What the file's own time says at the start of the video; most files start at zero.
    func fileStart() async -> Double {
        guard let handle else { return 0 }
        return await withCheckedContinuation { continuation in
            commandQueue.async {
                var seconds = 0.0
                let known = mpv_get_property(handle, "demuxer-start-time", MPV_FORMAT_DOUBLE, &seconds) >= 0
                continuation.resume(returning: known && seconds.isFinite ? seconds : 0)
            }
        }
    }

    private static func screenshot(_ handle: OpaquePointer) -> CGImage? {
        var result = mpv_node()
        guard run(handle, "screenshot-raw", ["video"], result: &result) >= 0 else { return nil }
        defer { mpv_free_node_contents(&result) }
        guard result.format == MPV_FORMAT_NODE_MAP, let map = result.u.list?.pointee, let keys = map.keys, let values = map.values else { return nil }
        var width = 0, height = 0, stride = 0
        var format = ""
        var pixels: Data?
        for index in 0..<Int(map.num) {
            guard let key = keys[index] else { continue }
            let value = values[index]
            switch String(cString: key) {
            case "w" where value.format == MPV_FORMAT_INT64: width = Int(value.u.int64)
            case "h" where value.format == MPV_FORMAT_INT64: height = Int(value.u.int64)
            case "stride" where value.format == MPV_FORMAT_INT64: stride = Int(value.u.int64)
            case "format" where value.format == MPV_FORMAT_STRING: format = value.u.string.map { String(cString: $0) } ?? ""
            case "data" where value.format == MPV_FORMAT_BYTE_ARRAY:
                if let bytes = value.u.ba?.pointee, let start = bytes.data { pixels = Data(bytes: start, count: bytes.size) }
            default: break
            }
        }
        guard format.hasPrefix("bgr"), width > 0, height > 0, stride >= width * 4, let pixels, pixels.count >= stride * height,
              let provider = CGDataProvider(data: pixels as CFData) else { return nil }
        let info = CGBitmapInfo.byteOrder32Little.union(CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipFirst.rawValue))
        return CGImage(width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: stride,
                       space: CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB(), bitmapInfo: info,
                       provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    }

    func setVideoEnabled(_ enabled: Bool) { set(property: "vid", enabled ? "auto" : "no") }

    var position: Double { double("time-pos") }
    var duration: Double { double("duration") }

    // MARK: Tracks

    func readTracks() -> [MPVTrack] {
        let count = Int(int64("track-list/count"))
        guard count > 0 else { return [] }
        return (0..<count).compactMap { i in
            let p = "track-list/\(i)"
            guard let type = string("\(p)/type") else { return nil }
            let id = Int(int64("\(p)/id"))
            let channels = Int(int64("\(p)/demux-channel-count"))
            return MPVTrack(
                id: id,
                type: type,
                title: string("\(p)/title"),
                lang: string("\(p)/lang"),
                codec: string("\(p)/codec"),
                isSelected: flag("\(p)/selected"),
                isExternal: flag("\(p)/external"),
                isForced: flag("\(p)/forced"),
                isDefault: flag("\(p)/default"),
                channels: channels > 0 ? channels : nil
            )
        }
    }

    // MARK: Events

    private func readEvents() {
        queue.async { [weak self] in
            guard let self, let mpv = self.handle else { return }
            var tracksChanged = false
            var videoParamsChanged = false
            let wasBuffering = self.snapshot.isBuffering
            let wasPaused = self.snapshot.isPaused
            var reachedEnd = false
            var failure: String?
            while true {
                guard let event = mpv_wait_event(mpv, 0) else { break }
                let id = event.pointee.event_id
                if id == MPV_EVENT_NONE { break }
                switch id {
                case MPV_EVENT_PROPERTY_CHANGE:
                    guard let raw = event.pointee.data else { break }
                    let property = raw.assumingMemoryBound(to: mpv_event_property.self).pointee
                    let name = String(cString: property.name)
                    switch name {
                    case "time-pos": self.snapshot.position = Self.doubleValue(property) ?? self.snapshot.position
                    case "duration": self.snapshot.duration = Self.doubleValue(property) ?? 0
                    case "pause": self.snapshot.isPaused = Self.flagValue(property) ?? false
                    case "paused-for-cache":
                        self.pausedForCache = Self.flagValue(property) ?? false
                        self.updateBuffering()
                    case "seeking":
                        self.seeking = Self.flagValue(property) ?? false
                        self.updateBuffering()
                    case "core-idle":
                        let idle = Self.flagValue(property) ?? true
                        if !idle {
                            self.didStartPlayback = true
                            self.waitingForFile = false
                            self.updateBuffering()
                        }
                    case "demuxer-cache-duration": self.snapshot.cacheSeconds = Self.doubleValue(property) ?? 0
                    case "speed": self.snapshot.speed = Self.doubleValue(property) ?? 1
                    case "eof-reached":
                        if Self.flagValue(property) == true, self.didStartPlayback { reachedEnd = true }
                    case "track-list/count", "aid", "sid": tracksChanged = true
                    case "video-params/gamma", "container-fps": videoParamsChanged = true
                    default: break
                    }
                case MPV_EVENT_END_FILE:
                    if let raw = event.pointee.data {
                        let end = raw.assumingMemoryBound(to: mpv_event_end_file.self).pointee
                        self.waitingForFile = false
                        self.updateBuffering()
                        if end.reason == MPV_END_FILE_REASON_ERROR {
                            failure = String(cString: mpv_error_string(end.error))
                        } else if end.reason == MPV_END_FILE_REASON_EOF {
                            reachedEnd = true
                        }
                    }
                case MPV_EVENT_START_FILE:
                    self.waitingForFile = true
                    self.updateBuffering()
                case MPV_EVENT_FILE_LOADED:
                    tracksChanged = true
                    videoParamsChanged = true
                case MPV_EVENT_PLAYBACK_RESTART:
                    // First frame after loading or seeking is out (also while paused).
                    videoParamsChanged = true
                    self.waitingForFile = false
                    self.seeking = false
                    self.didStartPlayback = true
                    self.updateBuffering()
                case MPV_EVENT_LOG_MESSAGE:
#if DEBUG
                    if let raw = event.pointee.data {
                        let msg = raw.assumingMemoryBound(to: mpv_event_log_message.self).pointee
                        print("[mpv] \(String(cString: msg.prefix)): \(String(cString: msg.text))", terminator: "")
                    }
#endif
                case MPV_EVENT_SHUTDOWN:
                    return
                default:
                    break
                }
            }

            let snapshot = self.snapshot
            let now = Date()
            // Position updates are throttled; state changes (buffering, pause) go out immediately.
            let stateChanged = snapshot.isBuffering != wasBuffering || snapshot.isPaused != wasPaused
            let publishSnapshot = stateChanged || now.timeIntervalSince(self.lastPublish) > 0.25
            if publishSnapshot { self.lastPublish = now }
            let tracks = tracksChanged ? self.readTracks() : nil
            // Container rate, else the decoder's estimate (HLS / some MKVs report none).
            let containerFps = videoParamsChanged ? self.double("container-fps") : 0
            let fps = containerFps > 1 ? containerFps : (videoParamsChanged ? self.double("estimated-vf-fps") : 0)
            let frameReady = self.didStartPlayback
            let gamma = videoParamsChanged ? self.string("video-params/gamma") : nil
            let primaries = videoParamsChanged ? self.string("video-params/primaries") : nil

            DispatchQueue.main.async { [weak self] in
                guard let self, let delegate = self.delegate else { return }
                MainActor.assumeIsolated {
                    if publishSnapshot || reachedEnd { delegate.mpvDidUpdate(snapshot) }
                    if let tracks { delegate.mpvTracksChanged(tracks) }
                    if videoParamsChanged {
                        delegate.mpvVideoParamsChanged(fps: fps, gamma: gamma, primaries: primaries, frameReady: frameReady)
                    }
                    if let failure { delegate.mpvDidFail(failure) }
                    if reachedEnd { delegate.mpvDidReachEnd() }
                }
            }
        }
    }

    private static func doubleValue(_ p: mpv_event_property) -> Double? {
        guard p.format == MPV_FORMAT_DOUBLE, let data = p.data else { return nil }
        return data.assumingMemoryBound(to: Double.self).pointee
    }

    private static func flagValue(_ p: mpv_event_property) -> Bool? {
        guard p.format == MPV_FORMAT_FLAG, let data = p.data else { return nil }
        return data.assumingMemoryBound(to: Int32.self).pointee != 0
    }

    // MARK: Raw property helpers

    private func set(option name: String, _ value: String) {
        guard let handle else { return }
        mpv_set_option_string(handle, name, value)
    }

    private func set(property name: String, _ value: String) {
        guard let handle else { return }
        commandQueue.async { mpv_set_property_string(handle, name, value) }
    }

    private func set(flag name: String, _ value: Bool) {
        guard let handle else { return }
        commandQueue.async {
            var data: Int32 = value ? 1 : 0
            mpv_set_property(handle, name, MPV_FORMAT_FLAG, &data)
        }
    }

    private func flag(_ name: String) -> Bool {
        guard let handle else { return false }
        var data: Int32 = 0
        mpv_get_property(handle, name, MPV_FORMAT_FLAG, &data)
        return data != 0
    }

    private func double(_ name: String) -> Double {
        guard let handle else { return 0 }
        var data = 0.0
        mpv_get_property(handle, name, MPV_FORMAT_DOUBLE, &data)
        return data
    }

    private func int64(_ name: String) -> Int64 {
        guard let handle else { return 0 }
        var data: Int64 = 0
        mpv_get_property(handle, name, MPV_FORMAT_INT64, &data)
        return data
    }

    private func string(_ name: String) -> String? {
        guard let handle, let cString = mpv_get_property_string(handle, name) else { return nil }
        defer { mpv_free(cString) }
        let value = String(cString: cString)
        return value.isEmpty ? nil : value
    }

    private func command(_ name: String, _ args: [String]) {
        guard let handle else { return }
        commandQueue.async { Self.run(handle, name, args) }
    }

    @discardableResult
    private static func run(_ handle: OpaquePointer, _ name: String, _ args: [String],
                            result: UnsafeMutablePointer<mpv_node>? = nil) -> Int32 {
        var cStrings: [UnsafeMutablePointer<CChar>?] = ([name] + args).map { strdup($0) }
        cStrings.append(nil)
        defer { cStrings.forEach { free($0) } }
        return cStrings.withUnsafeMutableBufferPointer { buffer in
            buffer.baseAddress!.withMemoryRebound(to: UnsafePointer<CChar>?.self, capacity: buffer.count) { argv in
                result == nil ? mpv_command(handle, argv) : mpv_command_ret(handle, argv, result)
            }
        }
    }
}

/// MoltenVK can set drawableSize to 1×1 to force-complete a presentation; ignore that
/// (mpv-player/mpv#13651, same workaround as MPVKit's demo).
final class MPVMetalLayer: CAMetalLayer {
    override var drawableSize: CGSize {
        get { super.drawableSize }
        set {
            if Int(newValue.width) > 1 && Int(newValue.height) > 1 {
                super.drawableSize = newValue
            }
        }
    }
}

/// Subtitle brightness as a scaled text colour.
enum SubtitleBrightness {
    /// "#RRGGBB" / "#AARRGGBB" with the colour channels scaled to [percent] (alpha kept).
    static func scaled(_ hex: String, _ percent: Int) -> String {
        guard let (alpha, r, g, b) = components(hex) else { return hex }
        let f = Double(max(0, min(100, percent))) / 100
        let scale = { (c: Int) in Int((Double(c) * f).rounded()) }
        return "#" + (alpha.map { String(format: "%02X", $0) } ?? "") + String(format: "%02X%02X%02X", scale(r), scale(g), scale(b))
    }

    /// libass style override for every style's main text colour (&HAABBGGRR, opaque).
    static func assOverride(_ hex: String, _ percent: Int) -> String {
        let dimmed = scaled(hex, percent)
        guard let (_, r, g, b) = components(dimmed) else { return "" }
        return String(format: "PrimaryColour=&H00%02X%02X%02X", b, g, r)
    }

    private static func components(_ hex: String) -> (Int?, Int, Int, Int)? {
        var raw = hex.trimmingCharacters(in: .whitespaces)
        if raw.hasPrefix("#") { raw.removeFirst() }
        var alpha: Int?
        if raw.count == 8, let a = Int(raw.prefix(2), radix: 16) {
            alpha = a
            raw = String(raw.suffix(6))
        }
        guard raw.count == 6, let value = Int(raw, radix: 16) else { return nil }
        return (alpha, (value >> 16) & 0xFF, (value >> 8) & 0xFF, value & 0xFF)
    }
}

/// Speech-focused audio filter: cuts low rumble, lifts the 1–4 kHz voice range, evens out loud and
/// quiet passages so dialogue sits above music and effects, and a limiter stops clipping. Works on
/// any channel layout (stereo or surround).
enum DialogueEnhancer {
    static let levels = ["Off", "Low", "Medium", "High"]

    static func filter(level: Int) -> String? {
        let (presence, ratio, makeup): (Int, Int, Double)
        switch level {
        case 1: (presence, ratio, makeup) = (4, 2, 1.4)
        case 2: (presence, ratio, makeup) = (7, 3, 1.8)
        case 3: (presence, ratio, makeup) = (10, 4, 2.2)
        default: return nil
        }
        let chain = [
            "highpass=f=80",
            "equalizer=f=250:t=q:w=1.0:g=-2",
            "equalizer=f=2500:t=q:w=0.9:g=\(presence)",
            "acompressor=threshold=-24dB:ratio=\(ratio):attack=10:release=200:makeup=\(makeup)",
            "alimiter=limit=0.95",
        ]
        return "@dialogue:lavfi=[" + chain.joined(separator: ",") + "]"
    }
}


/// The Apple TV's system font (San Francisco) as a font file libass can load: its file is copied
/// once into Caches and its family name read from that file (the name libass matches).
/// The Apple TV's own system font (San Francisco / SF Pro) for text subtitles (SRT, WebVTT…).
///
/// libass only uses fonts it is given as files, and matches them by the names inside the file. The
/// system font's internal names are hidden ones (".SF UI…") that don't match what CoreText reports,
/// so libass quietly fell back to its default font. Here the system font's tables are written to a
/// font file of our own with a plain family name, "Nuvio System", that libass matches for certain.
/// The font comes from the device itself at run time; nothing is bundled with the app.
enum SystemSubtitleFont {
    static let family = "Nuvio System"

    static let prepared: (directory: String, family: String)? = {
        let fm = FileManager.default
        let directory = fm.urls(for: .cachesDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("subtitle-fonts-v2", isDirectory: true)
        // Rebuilt after a system update (the system font can change with it).
        let version = ProcessInfo.processInfo.operatingSystemVersionString.filter { $0.isLetter || $0.isNumber }
        let regular = directory.appendingPathComponent("NuvioSystem-Regular-\(version).ttf")
        let bold = directory.appendingPathComponent("NuvioSystem-Bold-\(version).ttf")
        if fm.fileExists(atPath: regular.path) { return (directory.path, family) }
        try? fm.removeItem(at: directory)
        do {
            try fm.createDirectory(at: directory, withIntermediateDirectories: true)
            guard let regularData = renamed(UIFont.systemFont(ofSize: 40, weight: .regular) as CTFont, style: "Regular") else {
                return nil
            }
            try regularData.write(to: regular)
            // Bold for "sub-bold" and ASS bold styles. A variable font's tables are the same at every
            // weight (its file holds the regular one by default), so then libass emboldens the regular.
            let boldFont = UIFont.systemFont(ofSize: 40, weight: .bold) as CTFont
            if !isVariable(boldFont), let boldData = renamed(boldFont, style: "Bold") {
                try? boldData.write(to: bold)
            }
        } catch {
            return nil
        }
        return (directory.path, family)
    }()

    /// The font's sfnt tables with a new 'name' table (family "Nuvio System", style [style]).
    private static func renamed(_ font: CTFont, style: String) -> Data? {
        // The array holds the tags themselves in its slots, not number objects.
        guard let list = CTFontCopyAvailableTables(font, []) else { return nil }
        var tables: [(tag: UInt32, data: Data)] = []
        for index in 0..<CFArrayGetCount(list) {
            let raw = CTFontTableTag(UInt(bitPattern: CFArrayGetValueAtIndex(list, index)))
            let tag = UInt32(raw)
            if tag == fourCC("name") || tag == fourCC("DSIG") { continue }
            guard let table = CTFontCopyTable(font, raw, []) as Data? else { continue }
            tables.append((tag, table))
        }
        guard tables.contains(where: { $0.tag == fourCC("head") }),
              tables.contains(where: { $0.tag == fourCC("glyf") || $0.tag == fourCC("CFF ") }) else { return nil }
        let postScript = "NuvioSystem-\(style)"
        tables.append((fourCC("name"), nameTable([
            1: family, 2: style, 4: "\(family) \(style)", 6: postScript, 16: family, 17: style,
        ])))
        tables.sort { $0.tag < $1.tag }
        return sfnt(tables, trueType: tables.contains { $0.tag == fourCC("glyf") })
    }

    private static func isVariable(_ font: CTFont) -> Bool {
        CTFontCopyTable(font, CTFontTableTag(fourCC("fvar")), []) != nil
    }

    private static func fourCC(_ text: String) -> UInt32 {
        text.utf8.reduce(0) { ($0 << 8) | UInt32($1) }
    }

    /// A format-0 'name' table: each name for Windows (Unicode, en-US) and Mac (Roman, English).
    private static func nameTable(_ names: [UInt16: String]) -> Data {
        var records: [(platform: UInt16, encoding: UInt16, language: UInt16, id: UInt16, bytes: Data)] = []
        for (id, text) in names.sorted(by: { $0.key < $1.key }) {
            let ascii = Data(text.unicodeScalars.map { $0.isASCII ? UInt8($0.value) : UInt8(ascii: "?") })
            records.append((1, 0, 0, id, ascii))
            var utf16 = Data()
            for unit in text.utf16 { utf16.append(UInt8(unit >> 8)); utf16.append(UInt8(unit & 0xff)) }
            records.append((3, 1, 0x409, id, utf16))
        }
        records.sort { ($0.platform, $0.encoding, $0.language, $0.id) < ($1.platform, $1.encoding, $1.language, $1.id) }
        var out = Data()
        func u16(_ v: UInt16) { out.append(UInt8(v >> 8)); out.append(UInt8(v & 0xff)) }
        u16(0)
        u16(UInt16(records.count))
        u16(UInt16(6 + 12 * records.count))
        var strings = Data()
        for record in records {
            u16(record.platform); u16(record.encoding); u16(record.language); u16(record.id)
            u16(UInt16(record.bytes.count)); u16(UInt16(strings.count))
            strings.append(record.bytes)
        }
        out.append(strings)
        return out
    }

    /// An sfnt file (table directory, 4-byte aligned tables, checksums, head.checkSumAdjustment).
    private static func sfnt(_ tables: [(tag: UInt32, data: Data)], trueType: Bool) -> Data {
        func checksum(_ data: Data) -> UInt32 {
            var sum: UInt32 = 0
            var padded = data
            while padded.count % 4 != 0 { padded.append(0) }
            padded.withUnsafeBytes { raw in
                let bytes = raw.bindMemory(to: UInt8.self)
                var i = 0
                while i < bytes.count {
                    let word = UInt32(bytes[i]) << 24 | UInt32(bytes[i + 1]) << 16 | UInt32(bytes[i + 2]) << 8 | UInt32(bytes[i + 3])
                    sum = sum &+ word
                    i += 4
                }
            }
            return sum
        }
        var out = Data()
        func u16(_ v: UInt16) { out.append(UInt8(v >> 8)); out.append(UInt8(v & 0xff)) }
        func u32(_ v: UInt32) { u16(UInt16(v >> 16)); u16(UInt16(v & 0xffff)) }
        let count = UInt16(tables.count)
        var power: UInt16 = 1, log: UInt16 = 0
        while power * 2 <= count { power *= 2; log += 1 }
        u32(trueType ? 0x0001_0000 : 0x4F54_544F)
        u16(count); u16(power * 16); u16(log); u16(count * 16 - power * 16)
        var offset = UInt32(12 + 16 * tables.count)
        var bodies = Data()
        var headOffset: Int?
        for table in tables {
            var body = table.data
            if table.tag == fourCC("head"), body.count >= 12 {
                // checkSumAdjustment is computed over the whole file with it set to zero.
                body.replaceSubrange(8..<12, with: [0, 0, 0, 0])
                headOffset = Int(offset) + 8
            }
            u32(table.tag); u32(checksum(body)); u32(offset); u32(UInt32(body.count))
            bodies.append(body)
            while bodies.count % 4 != 0 { bodies.append(0) }
            offset = UInt32(12 + 16 * tables.count + bodies.count)
        }
        out.append(bodies)
        if let headOffset {
            let adjustment = 0xB1B0_AFBA &- checksum(out)
            out.replaceSubrange(headOffset..<(headOffset + 4),
                                with: [UInt8(adjustment >> 24), UInt8((adjustment >> 16) & 0xff),
                                       UInt8((adjustment >> 8) & 0xff), UInt8(adjustment & 0xff)])
        }
        return out
    }
}
