import AetherEngine
import AVFoundation
import Combine
import CoreMedia
import Foundation
import UIKit

/// One audio or subtitle track, as the player's menus show it.
public struct AetherTrack: Hashable, Sendable {
    public let id: Int
    /// "audio" or "sub".
    public let kind: String
    public let title: String?
    public let language: String?
    /// Codec, with "Atmos" / "DTS:X" when the track carries them.
    public let codec: String?
    public let isSelected: Bool
    public let isExternal: Bool
    public let isForced: Bool
    public let isDefault: Bool
    public let channels: Int?
}

/// What the transport shows, a few times a second.
public struct AetherStatus: Sendable {
    public var position: Double = 0
    public var duration: Double = 0
    public var isPaused = false
    public var isBuffering = true
    /// Seconds buffered ahead of the playhead.
    public var bufferedSeconds: Double = 0
    public var speed: Double = 1
}

@MainActor
public protocol AetherPlayerDelegate: AnyObject {
    func aetherDidUpdate(_ status: AetherStatus)
    func aetherTracksChanged(_ tracks: [AetherTrack])
    func aetherDidReachEnd()
    func aetherDidFail(_ message: String)
}

/// Settings read when a stream opens. Colours are mpv-style hex: "#RRGGBB" or "#AARRGGBB".
public struct AetherSettings: Sendable {
    public var audioLanguages: [String] = []
    public var subtitleLanguages: [String] = []
    public var subtitlesEnabled = true
    public var useForcedSubtitles = true
    /// "off", or a speaker layout ("5.1.2" … "9.1.6") TrueHD Atmos and DTS:X are rendered into.
    public var objectAudio = "off"
    /// "off", "lossy" or "lossless".
    public var passthrough = "off"
    /// "off", "sd" or "hd".
    public var upscale = "off"
    public var lineArtUpscale = false
    public var nightMode = false
    public var stereoDownmix = false
    /// 0 … 3.
    public var dialogueBoost = 0
    public var audioDelay = 0.0
    public var subtitleDelay = 0.0
    /// Live TV rewind window; 0 is live only.
    public var timeshiftMinutes = 30
    public var forceDolbyVision = false
    public var dualLayerDolbyVision = false
    public var toneMap = false
    /// Forward buffer for on-demand streams, in seconds.
    public var cacheSeconds = 120
    public var subtitleStyle = AetherSubtitleStyle()

    public init() {}
}

/// How the player draws subtitles. Picture subtitles follow the size, position, colour, brightness
/// and background; their outline and weight are part of the picture.
public struct AetherSubtitleStyle: Equatable, Sendable {
    public var scale = 1.0
    public var bold = false
    public var color = "#FFFFFF"
    /// 0 … 100 % of `color`.
    public var brightness = 100
    public var outlineColor = "#000000"
    public var outlineWidth = 2.0
    public var backgroundColor = "#00000000"
    /// 0 = top … 100 = bottom of the screen.
    public var position = 95
    /// Draw every subtitle in this style, ignoring the colours and fonts a styled track asks for.
    public var overrideStyled = false

    public init() {}

    /// The style as rules for subtitles the system draws itself (`AVPlayerItem.textStyleRules`).
    public var textStyleRules: [AVTextStyleRule] {
        let text = SubtitleColors.components(color, brightness: brightness)
        let back = SubtitleColors.components(backgroundColor)
        var attributes: [String: Any] = [
            kCMTextMarkupAttribute_ForegroundColorARGB as String: [text.alpha, text.red, text.green, text.blue],
            kCMTextMarkupAttribute_CharacterBackgroundColorARGB as String: [back.alpha, back.red, back.green, back.blue],
            kCMTextMarkupAttribute_RelativeFontSize as String: scale * 100,
            kCMTextMarkupAttribute_BoldStyle as String: bold,
            kCMTextMarkupAttribute_CharacterEdgeStyle as String:
                outlineWidth > 0 ? kCMTextMarkupCharacterEdgeStyle_Uniform : kCMTextMarkupCharacterEdgeStyle_None,
        ]
        // Left to the system at the default distance, where it also makes room for a second line.
        if position < AetherSubtitleStyle().position {
            attributes[kCMTextMarkupAttribute_OrthogonalLinePositionPercentageRelativeToWritingDirection as String] =
                Double(max(0, position))
        }
        let rule: AVTextStyleRule? = AVTextStyleRule(textMarkupAttributes: attributes)
        return rule.map { [$0] } ?? []
    }
}

/// Picture fill modes of the player's aspect button.
public enum AetherAspect: String, Sendable {
    case fit, zoom, stretch, ratio16x9, ratio4x3
}

/// AetherEngine driven for one playback session.
@MainActor
public final class AetherPlayer: ObservableObject {
    public weak var delegate: AetherPlayerDelegate?

    /// Nil when the engine could not be created.
    let engine: AetherEngine?
    @Published var style = AetherSubtitleStyle() { didSet { styleSystemSubtitles(engine?.currentAVPlayerItem) } }
    /// Positive shows subtitles later.
    @Published var subtitleDelay: Double = 0
    @Published var aspect: AetherAspect = .fit

    private var settings = AetherSettings()
    private var cancellables = Set<AnyCancellable>()
    private var loadTask: Task<Void, Never>?
    private var ticker: Timer?
    private var speed: Double = 1
    private var generation = 0
    private var reportedEnd = false
    private var reportedFailure = false
    private var lastLoad: (url: URL, headers: [String: String], isLive: Bool, matchContent: Bool)?
    private var lastRetune = Date.distantPast
    private var lastTracks: [AetherTrack] = []
    /// The stream is open, so its own subtitle tracks are listed.
    private var hasLoaded = false
    /// What the file's own time says at the start of the video, for files that don't start at zero;
    /// nil until the first picture is up.
    private(set) var fileStart: Double?
    /// A subtitle was picked (or switched off) for this stream, by the viewer or from the settings.
    private var subtitleSettled = false

    public init() {
        engine = try? AetherEngine()
        guard let engine else { return }
        engine.videoGravity = .resizeAspect
        Publishers.CombineLatest4(engine.$audioTracks, engine.$subtitleTracks,
                                  engine.$activeAudioTrackIndex, engine.$activeSubtitleTrackIndex)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] audio, subs, audioIndex, subIndex in
                MainActor.assumeIsolated {
                    self?.publishTracks(audio: audio, subtitles: subs, audioIndex: audioIndex, subtitleIndex: subIndex)
                }
            }
            .store(in: &cancellables)
        engine.$state
            .receive(on: DispatchQueue.main)
            .sink { [weak self] state in
                MainActor.assumeIsolated { self?.stateChanged(state) }
            }
            .store(in: &cancellables)
        engine.$currentAVPlayerItem
            .receive(on: DispatchQueue.main)
            .sink { [weak self] item in
                MainActor.assumeIsolated { self?.styleSystemSubtitles(item) }
            }
            .store(in: &cancellables)
        // A live channel the engine could not revive: open it again (once a minute at most).
        engine.liveSourceReset
            .receive(on: DispatchQueue.main)
            .sink { [weak self] in
                MainActor.assumeIsolated { self?.retune() }
            }
            .store(in: &cancellables)
    }

    /// Whether the engine started.
    public var isAvailable: Bool { engine != nil }

    public func configure(_ settings: AetherSettings) {
        self.settings = settings
        style = settings.subtitleStyle
        subtitleDelay = settings.subtitleDelay
        engine?.setSoftwareSubtitleDelay(settings.subtitleDelay)
    }

    // MARK: Loading

    public func load(url: URL, headers: [String: String], startSeconds: Double, isLive: Bool,
                     matchContent: Bool, startPaused: Bool) {
        guard let engine else { return }
        generation += 1
        let current = generation
        reportedEnd = false
        reportedFailure = false
        hasLoaded = false
        fileStart = nil
        subtitleSettled = false
        speed = 1
        lastLoad = (url, headers, isLive, matchContent)
        let options = loadOptions(headers: headers, isLive: isLive, matchContent: matchContent, autoplay: !startPaused)
        loadTask?.cancel()
        startTicker()
        loadTask = Task { @MainActor [weak self] in
            do {
                _ = try await engine.load(url: url, startPosition: startSeconds > 1 && !isLive ? startSeconds : nil, options: options)
                guard let self, self.generation == current else { return }
                self.hasLoaded = true
                self.pickSubtitle()
            } catch is CancellationError {
                // A newer load replaced this one.
            } catch {
                guard let self, self.generation == current else { return }
                self.fail(error.localizedDescription)
            }
        }
    }

    private func loadOptions(headers: [String: String], isLive: Bool, matchContent: Bool, autoplay: Bool) -> LoadOptions {
        var o = LoadOptions()
        o.httpHeaders = headers
        o.isLive = isLive
        if isLive && settings.timeshiftMinutes > 0 {
            o.dvrWindowSeconds = Double(settings.timeshiftMinutes * 60)
        }
        // Faster start. The engine's own probe reads up to 50 MB and analyses up to 60 s (15 s live)
        // before it starts; mpv here reads FFmpeg's 5 MB and analyses 1 s. Tracks the container
        // declares (Matroska, MP4) are found within the smaller budget; a late sparse stream is the
        // only thing it can miss, and the engine logs that rather than failing.
        if isLive {
            // Live keeps the engine's byte budget: joining mid-GOP on high-bitrate HEVC needs it to
            // reach the next parameter sets. The 15 s analysis is what makes channels slow.
            o.maxAnalyzeDuration = 4 * 1_000_000
            // Start on one finished segment of 2 s or more instead of waiting for a second one.
            o.liveStartupSingleSegmentMinimumSeconds = 2
        } else {
            o.probesize = 8 * 1024 * 1024
            o.maxAnalyzeDuration = 3 * 1_000_000
            // 2 s segments: a start or a far seek waits for half as much video.
            o.vodSegmentDuration = 2
            // About 2 s a segment.
            o.forwardBufferSegments = max(8, min(5400, settings.cacheSeconds / 2))
            // Start once 1.5 s is buffered and filling faster than it plays, instead of waiting out
            // AVPlayer's own (much longer) estimate.
            o.vodStartsPromptly = true
            // Read Matroska's index (behind the media) together with the head: one round trip less.
            o.sourceTailPrefetchBytes = 512 * 1024
            // Resuming: fetch only the first 4 MB before seeking, so the seek reuses the connection.
            o.boundsResumedHeadFetch = true
            // Pressing Resume again after leaving plays from the segments already fetched.
            o.retainsSessionCacheAfterStop = true
        }
        // The player draws no scrub thumbnails, so don't spend bandwidth on a second reader for them.
        o.generatesBackgroundScrubPreviews = false
        // Profile 7 FEL curve folding holds a GOP back before the first frame (0.5-4 s per start or
        // seek); keep it for viewers who chose the highest-quality Dolby Vision option.
        o.foldsDolbyVisionFEL = settings.dualLayerDolbyVision
        o.matchContentEnabled = matchContent
        o.autoplay = autoplay
        o.preferredAudioLanguages = settings.audioLanguages
        // Subtitles are picked by pickSubtitle(): the engine only knows languages, not "Forced subtitles".
        o.audioDelaySeconds = settings.audioDelay
        o.audioShaping = shaping()
        o.confirmAtmos = !isLive
        if let layout = SpatialSpeakerLayout(rawValue: settings.objectAudio) {
            o.objectAudioRendering = .render(layout)
        }
        o.audioBitstreamPassthrough = settings.passthrough != "off"
        o.audioBitstreamPassthroughLossless = settings.passthrough == "lossless"
        o.upscalesLowResolutionVideo = settings.upscale != "off"
        o.upscalesFullHDVideo = settings.upscale == "hd"
        if settings.lineArtUpscale { o.upscaleScaler = .lineArt }
        o.forceDolbyVisionOnNonDVDisplay = settings.forceDolbyVision
        o.preferDualLayerDolbyVision = settings.dualLayerDolbyVision
        if settings.toneMap {
            o.videoProcessing = VideoProcessingOptions(targetPeakNits: Self.displayPeakNits)
        }
        return o
    }

    /// The peak titles are tone mapped to: tvOS cannot report the TV's own (its EDR headroom reads 1.0
    /// in every mode), and 1000 nit is what most HDR10 TVs reach.
    private static let displayPeakNits = 1000.0

    private func shaping() -> AudioShaping {
        let dialogue = [0.0, 4.0, 8.0, 12.0][max(0, min(3, settings.dialogueBoost))]
        return AudioShaping(maxChannels: settings.stereoDownmix ? 2 : nil,
                            dialogueGainDB: dialogue,
                            compressor: settings.nightMode ? .night : nil,
                            lfeMixDB: settings.stereoDownmix ? 0 : nil)
    }

    private func retune() {
        guard let last = lastLoad, last.isLive, Date().timeIntervalSince(lastRetune) > 60 else {
            fail("The channel stopped.")
            return
        }
        lastRetune = Date()
        load(url: last.url, headers: last.headers, startSeconds: 0, isLive: true, matchContent: last.matchContent, startPaused: false)
    }

    // MARK: Transport

    public func play() { engine?.play() }
    public func pause() { engine?.pause() }
    public func setPaused(_ paused: Bool) { paused ? pause() : play() }

    public func seek(to seconds: Double) {
        guard let engine else { return }
        Task { @MainActor in await engine.seek(to: max(0, seconds)) }
    }

    public func seek(by seconds: Double) {
        guard let engine else { return }
        seek(to: engine.clock.currentTime + seconds)
    }

    /// Whether a live channel can be rewound (a timeshift window is kept).
    public var canSeekLive: Bool { settings.timeshiftMinutes > 0 }

    public func setSpeed(_ value: Double) {
        speed = value
        engine?.setRate(Float(value))
    }

    public func selectAudio(_ id: Int) { engine?.selectAudioTrack(index: id) }

    public func selectSubtitle(_ id: Int?) {
        guard let engine else { return }
        subtitleSettled = true
        if let id { engine.selectSubtitleTrack(index: id) } else { engine.clearSubtitle() }
    }

    /// Adds a subtitle file (local path or address) to the track list without selecting it.
    public func addSubtitle(url: String, title: String, language: String) {
        guard let engine else { return }
        let address = url.hasPrefix("/") ? URL(fileURLWithPath: url) : URL(string: url)
        guard let address else { return }
        _ = engine.addExternalSubtitleTrack(ExternalSubtitleTrack(url: address, name: title, language: language))
    }

    public func setSubtitleDelay(_ seconds: Double) {
        subtitleDelay = seconds
        engine?.setSoftwareSubtitleDelay(seconds)
    }

    public func setAudioDelay(_ seconds: Double) {
        guard let engine, abs(engine.audioDelaySeconds - seconds) > 0.0005 else { return }
        engine.setAudioDelay(seconds)
    }

    public func setSubtitleStyle(_ value: AetherSubtitleStyle) { style = value }

    public func setDialogueBoost(_ level: Int) {
        guard settings.dialogueBoost != level else { return }
        settings.dialogueBoost = level
        engine?.setAudioShaping(shaping())
    }

    public func setAspect(_ mode: AetherAspect) {
        aspect = mode
        switch mode {
        case .fit: engine?.videoGravity = .resizeAspect
        case .zoom: engine?.videoGravity = .resizeAspectFill
        case .stretch, .ratio16x9, .ratio4x3: engine?.videoGravity = .resize
        }
    }

    /// Ends the session and hands the TV back its default picture mode.
    public func destroy() {
        generation += 1
        loadTask?.cancel()
        loadTask = nil
        ticker?.invalidate()
        ticker = nil
        engine?.stop()
        cancellables.removeAll()
    }

    // MARK: State

    private func startTicker() {
        guard ticker == nil else { return }
        let timer = Timer(timeInterval: 0.25, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
        RunLoop.main.add(timer, forMode: .common)
        ticker = timer
    }

    private func tick() {
        guard let engine else { return }
        noteFileStart()
        var status = AetherStatus()
        status.position = engine.clock.currentTime
        // Live channels have no length to show (as with mpv).
        status.duration = engine.isLive ? 0 : engine.duration
        status.isPaused = engine.state == .paused
        switch engine.playbackPhase {
        case .loading, .seeking, .rebuffering, .stalled: status.isBuffering = true
        default: status.isBuffering = engine.isBuffering
        }
        status.bufferedSeconds = max(0, engine.clock.bufferedPosition - engine.clock.sourceTime)
        status.speed = speed
        delegate?.aetherDidUpdate(status)
    }

    /// Only while the picture is up: during a seek the engine's position is already the new one, and
    /// the file's time still that of the old picture.
    func noteFileStart() {
        guard let engine, screenPicture?.isUp == true else { return }
        fileStart = engine.clock.sourceTime - engine.clock.currentTime
    }

    private func stateChanged(_ state: PlaybackState) {
        switch state {
        case .ended:
            guard !reportedEnd else { return }
            reportedEnd = true
            tick()
            delegate?.aetherDidReachEnd()
        case .error(let message):
            fail(message)
        default:
            break
        }
    }

    private func fail(_ message: String) {
        guard !reportedFailure else { return }
        reportedFailure = true
        delegate?.aetherDidFail(message)
    }

    private func publishTracks(audio: [TrackInfo], subtitles: [TrackInfo], audioIndex: Int?, subtitleIndex: Int?) {
        let tracks = audio.map { track(from: $0, kind: "audio", selected: $0.id == audioIndex) }
            + subtitles.map { track(from: $0, kind: "sub", selected: $0.id == subtitleIndex) }
        guard tracks != lastTracks else { return }
        lastTracks = tracks
        // The delegate may pick the subtitle remembered for this title, which then stands.
        delegate?.aetherTracksChanged(tracks)
        pickSubtitle()
    }

    // MARK: Subtitles from the settings

    /// Whether the subtitle showing carries styling of its own (ASS / SSA).
    var isAuthoredTrack: Bool {
        guard let engine, let active = engine.activeSubtitleTrackIndex,
              let codec = engine.subtitleTracks.first(where: { $0.id == active })?.codec.lowercased() else { return false }
        return codec.contains("ass") || codec.contains("ssa")
    }

    /// Switches on the subtitle the settings ask for, once per stream. While none fits it looks
    /// again whenever tracks are added (add-on subtitles arrive later) and keeps subtitles off,
    /// also when the system would show some by itself.
    private func pickSubtitle() {
        guard hasLoaded, !subtitleSettled, let engine else { return }
        if let id = wantedSubtitle(engine) {
            subtitleSettled = true
            if engine.activeSubtitleTrackIndex != id { engine.selectSubtitleTrack(index: id) }
        } else if engine.activeSubtitleTrackIndex != nil {
            engine.clearSubtitle()
        }
    }

    private func wantedSubtitle(_ engine: AetherEngine) -> Int? {
        guard settings.subtitlesEnabled else { return nil }
        let audio = engine.audioTracks.first { $0.id == engine.activeAudioTrackIndex }
        let audioLanguage = Self.languageCode(audio?.language)
        var seen = Set<String>()
        for language in settings.subtitleLanguages.compactMap(Self.languageCode) where seen.insert(language).inserted {
            let matching = engine.subtitleTracks.filter { Self.languageCode($0.language) == language }
            if settings.useForcedSubtitles, language == audioLanguage {
                // The viewer understands the audio: only its forced lines (foreign dialogue), or nothing.
                return matching.first(where: \.isForced)?.id
            }
            // The first of equals wins, which keeps the file's own order.
            if let best = matching.min(by: { Self.rank($0) < Self.rank($1) }) { return best.id }
        }
        return nil
    }

    /// Full subtitles before SDH, forced and commentary; text before pictures.
    private static func rank(_ track: TrackInfo) -> Int {
        let kind = track.isCommentary ? 3 : track.isForced ? 2 : track.isHearingImpaired ? 1 : 0
        let codec = track.codec.lowercased()
        let isPicture = ["pgs", "dvb", "dvd", "xsub"].contains { codec.contains($0) }
        return kind * 2 + (isPicture ? 1 : 0)
    }

    /// "eng", "en-US" and "en" as "en"; nil when unknown.
    private static func languageCode(_ raw: String?) -> String? {
        guard let first = raw?.lowercased().split(whereSeparator: { $0 == "-" || $0 == "_" }).first else { return nil }
        let code = String(first)
        if code == "und" { return nil }
        // Files use the bibliographic codes, which Foundation does not map.
        let standard = bibliographicCodes[code] ?? code
        return Locale.LanguageCode(standard).identifier(.alpha2) ?? standard
    }

    private static let bibliographicCodes = [
        "alb": "sqi", "arm": "hye", "baq": "eus", "bur": "mya", "chi": "zho", "cze": "ces", "dut": "nld",
        "fre": "fra", "geo": "kat", "ger": "deu", "gre": "ell", "ice": "isl", "mac": "mkd", "may": "msa",
        "per": "fas", "rum": "ron", "slo": "slk", "tib": "bod", "wel": "cym",
    ]

    /// Some HLS streams are played by the system directly, which then draws their subtitles itself.
    /// It takes the viewer's style as rules on the item.
    private func styleSystemSubtitles(_ item: AVPlayerItem?) { item?.textStyleRules = style.textStyleRules }

    private func track(from info: TrackInfo, kind: String, selected: Bool) -> AetherTrack {
        var codec = info.codec.isEmpty ? nil : info.codec
        if kind == "audio" {
            if info.isDTSX { codec = (codec.map { "\($0) " } ?? "") + "DTS:X" }
            if info.isAtmos || info.trueHDAtmos == .atmos { codec = (codec.map { "\($0) " } ?? "") + "Atmos" }
        }
        return AetherTrack(
            id: info.id,
            kind: kind,
            title: info.name.isEmpty ? nil : info.name,
            language: info.language,
            codec: codec,
            isSelected: selected,
            isExternal: info.isExternal,
            isForced: info.isForced,
            isDefault: info.isDefault,
            channels: info.channels > 0 ? info.channels : nil
        )
    }
}
