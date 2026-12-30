import NuvioShared
import SwiftUI

/// Colours and sizes of the Android app's Cinema player (its dp are two points here).
enum CinemaPlayer {
    static let side: CGFloat = 80
    static let button: CGFloat = 92
    static let fill = Color(red: 0x20 / 255, green: 0x21 / 255, blue: 0x21 / 255).opacity(0.55)
    static let panel = Color(red: 0x17 / 255, green: 0x18 / 255, blue: 0x1D / 255).opacity(0.72)
    static let faint = Color(red: 0x8D / 255, green: 0x8F / 255, blue: 0x8E / 255)
    static let openFill = Color(red: 0x79 / 255, green: 0x79 / 255, blue: 0x79 / 255).opacity(0.9)

    static func time(_ seconds: Double) -> String {
        guard seconds.isFinite else { return "--:--" }
        let total = Int(max(0, seconds).rounded())
        let h = total / 3600, m = (total % 3600) / 60, s = total % 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%02d:%02d", m, s)
    }
}

enum PlayerControl: Hashable {
    case playPause, sources, episodes, subtitles, audio, more
}

enum PlayerTray: String, CaseIterable, Hashable {
    case info = "Info", insight = "InSight", history = "History"
}

enum PlayerFocus: Hashable {
    /// Holds focus while the controls are hidden.
    case catcher
    /// Who is in the paused scene, over the controls.
    case sceneCast
    case timeline
    case control(PlayerControl)
    case tray(PlayerTray)
    case trayItem(Int)
    case menuRow(String)
    case skip, next, errorBack
}

// MARK: - Title

/// What is playing, at the bottom left: a line of facts over the title's logo.
struct CinemaTitle: View {
    @ObservedObject var model: PlayerModel
    let request: PlaybackRequest

    private var facts: String {
        var parts: [String] = []
        if request.isTrailer {
            parts.append("Trailer")
        } else if let video = request.video {
            parts.append([video.episodeLabel, video.title].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · "))
        } else if !request.isLive, let year = request.meta.releaseInfo, !year.isEmpty {
            parts.append(year)
        }
        if !request.addonName.isEmpty { parts.append(request.addonName) }
        if model.isHdr { parts.append("HDR") }
        if model.speed != 1 { parts.append(String(format: "%.3g×", model.speed)) }
        return parts.filter { !$0.isEmpty }.joined(separator: "  ·  ")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if !facts.isEmpty {
                Text(facts)
                    .font(.system(size: 26, weight: .medium))
                    .lineLimit(1)
                    .padding(.horizontal, 20)
                    .padding(.vertical, 6)
                    .liquidGlass(in: Capsule(), tint: CinemaPlayer.fill)
            }
            if let logo = request.meta.logo, !logo.isEmpty, !request.isLive {
                RemoteImage(url: logo, contentMode: .fit)
                    .frame(maxWidth: 720, maxHeight: 128, alignment: .bottomLeading)
                    .accessibilityLabel(request.meta.name)
            } else {
                Text(request.isLive ? request.title : request.meta.name)
                    .font(.system(size: 56, weight: .bold))
                    .lineLimit(1)
            }
        }
        .foregroundStyle(.white)
    }
}

// MARK: - Round buttons

/// A round button that widens to show its name while focused.
struct CinemaRoundButton: View {
    let title: String
    let icon: String
    let isFocused: Bool
    var isOpen = false
    let action: () -> Void

    var body: some View {
        HoldButton(action: action) {
            HStack(spacing: 14) {
                Image(systemName: icon)
                    .font(.system(size: 38, weight: .semibold))
                    .frame(width: 46, height: 46)
                if isFocused && !isOpen {
                    Text(title)
                        .font(.system(size: 32, weight: .semibold))
                        .lineLimit(1)
                        .fixedSize()
                        .transition(.opacity)
                }
            }
            .padding(.horizontal, 23)
            .frame(height: CinemaPlayer.button)
        }
        .buttonStyle(CinemaRoundStyle(isOpen: isOpen))
        .animation(Motion.expand, value: isFocused)
        .accessibilityLabel(title)
    }
}

private struct CinemaRoundStyle: ButtonStyle {
    let isOpen: Bool

    func makeBody(configuration: Configuration) -> some View { Round(configuration: configuration, isOpen: isOpen) }

    private struct Round: View {
        let configuration: ButtonStyle.Configuration
        let isOpen: Bool
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            configuration.label
                .foregroundStyle(isFocused ? GlassPalette.onFocused : Color.white)
                .background {
                    ZStack {
                        Capsule().fill(CinemaPlayer.openFill).opacity(isOpen ? 1 : 0)
                        Capsule().fill(GlassPalette.focused).opacity(isFocused ? 1 : 0)
                    }
                }
                .clipShape(Capsule())
                .liquidGlass(in: Capsule(), tint: CinemaPlayer.fill)
                .overlay { Capsule().stroke(Color.white.opacity(isFocused ? 0 : 0.07), lineWidth: 2) }
                .modifier(CardWatcher(isPressed: configuration.isPressed))
                .scaleEffect(configuration.isPressed ? 0.95 : (isFocused ? 1.12 : 1))
                .animation(Motion.button(isFocused), value: isFocused)
                .animation(Motion.press, value: configuration.isPressed)
        }
    }
}

// MARK: - Time line

/// The bar, its playhead and times. Only this observes the clock, so nothing else is redrawn as
/// the video plays.
struct CinemaTimeline: View {
    @ObservedObject var clock: PlaybackClock
    @ObservedObject var preview: SeekPreviewer
    let scrub: Double?
    let isPaused: Bool
    /// Focus is somewhere else in the controls.
    let isDimmed: Bool
    let showsPreview: Bool

    private static let bar: CGFloat = 14
    private static let area: CGFloat = 38

    var body: some View {
        GeometryReader { geo in
            let width = geo.size.width
            let duration = max(clock.duration, 1)
            let position = min(max(0, scrub ?? clock.position), duration)
            let head = width * CGFloat(position / duration)
            let buffered = max(head, width * CGFloat(min(1, (clock.position + clock.cacheSeconds) / duration)))
            ZStack(alignment: .topLeading) {
                HStack(spacing: 0) {
                    Rectangle().fill(Color.white.opacity(0.56)).frame(width: head)
                    Rectangle().fill(Color.white.opacity(0.40)).frame(width: buffered - head)
                    Rectangle().fill(Color.white.opacity(0.26))
                }
                .frame(width: width, height: Self.bar)
                .clipShape(Capsule())
                .liquidGlass(in: Capsule())
                .offset(y: (Self.area - Self.bar) / 2)

                headMark
                    .offset(x: min(max(0, head - 1), width - 2))

                times(position: position, head: head, width: width)
                    .offset(y: Self.area + 8)

                if scrub != nil, showsPreview {
                    previewBox(position)
                        .offset(x: min(max(0, head - SeekPreviewer.size.width / 2), width - SeekPreviewer.size.width),
                                y: -SeekPreviewer.size.height - 24)
                        .transition(.opacity)
                }
            }
            .animation(.easeOut(duration: 0.15), value: scrub)
        }
        .frame(height: Self.area + 44)
        .opacity(isDimmed ? 0.5 : 1)
        .animation(Motion.fade, value: isDimmed)
        .accessibilityElement()
        .accessibilityLabel("Time line")
        .accessibilityValue(CinemaPlayer.time(scrub ?? clock.position))
    }

    private var headMark: some View {
        let height: CGFloat = scrub != nil ? 38 : (isDimmed ? 14 : 16)
        return RoundedRectangle(cornerRadius: 1).fill(Color.white)
            .frame(width: 2, height: 38)
            .scaleEffect(y: height / 38)
            .animation(Motion.fade, value: height)
    }

    private func times(position: Double, head: CGFloat, width: CGFloat) -> some View {
        let label: CGFloat = 150
        let ring: CGFloat = isPaused ? 40 : 0
        let atStart = head < label / 2
        let atEnd = head > width - label
        let alignment: Alignment = atStart ? .leading : (atEnd ? .trailing : .center)
        // The pause mark widens the label without moving the time from under the head.
        let shift: CGFloat = atEnd ? ring : (atStart ? 0 : ring / 2)
        let x = min(max(0, head - label / 2), width - label) - shift
        return ZStack(alignment: .topLeading) {
            HStack(spacing: 10) {
                Text(CinemaPlayer.time(position)).fixedSize()
                if isPaused {
                    Image(systemName: "pause.circle").transition(.opacity)
                }
            }
            .frame(width: label + ring, alignment: alignment)
            .offset(x: x)
            Text("-" + CinemaPlayer.time(clock.duration - position))
                .frame(width: width, alignment: .trailing)
                .opacity(head > width - 360 ? 0 : 1)
        }
        .font(.system(size: 24.5, weight: .bold).monospacedDigit())
        .foregroundStyle(.white)
        .shadow(color: .black.opacity(0.5), radius: 4)
    }

    private func previewBox(_ position: Double) -> some View {
        let shape = RoundedRectangle(cornerRadius: 25, style: .continuous)
        return ZStack {
            Color.black.opacity(0.55)
            Image(systemName: "film").font(.system(size: 44)).foregroundStyle(.white.opacity(0.4))
            if let controller = preview.controller {
                SeekPreviewPicture(controller: controller)
                    .opacity(preview.isReady ? 1 : 0)
                    .animation(Motion.fade, value: preview.isReady)
            }
        }
        .frame(width: SeekPreviewer.size.width, height: SeekPreviewer.size.height)
        .overlay(alignment: .bottom) {
            Text(CinemaPlayer.time(position))
                .font(.system(size: 22, weight: .semibold).monospacedDigit())
                .padding(.horizontal, 16)
                .padding(.vertical, 5)
                .background(Color.black.opacity(0.76), in: Capsule())
                .padding(.bottom, 12)
        }
        .clipShape(shape)
        .liquidGlass(in: shape)
        .overlay { shape.stroke(Color.white.opacity(0.2), lineWidth: 2) }
    }
}

/// Live channels have no time line: how long this one has been on, and what the remote does.
struct CinemaLiveLine: View {
    let canRewind: Bool
    let isDimmed: Bool
    @State private var started = Date()

    var body: some View {
        HStack(spacing: 20) {
            Text("LIVE")
                .font(.system(size: 22, weight: .bold))
                .padding(.horizontal, 16)
                .padding(.vertical, 6)
                .liquidGlass(in: Capsule(), tint: .red.opacity(0.75))
            TimelineView(.periodic(from: started, by: 1)) { context in
                Text(CinemaPlayer.time(context.date.timeIntervalSince(started)))
                    .font(.system(size: 24.5, weight: .bold).monospacedDigit())
            }
            Text(canRewind ? "Hide the controls, then ▲ / ▼ changes channel and ◀ / ▶ rewinds" : "Hide the controls, then ▲ / ▼ changes channel")
                .font(.system(size: 22))
                .foregroundStyle(.white.opacity(0.7))
            Spacer(minLength: 0)
        }
        .frame(height: 82)
        .opacity(isDimmed ? 0.5 : 1)
        .animation(Motion.fade, value: isDimmed)
    }
}

// MARK: - Skip and next episode

/// "Skip Intro" and the like.
struct CinemaPillStyle: ButtonStyle {
    var compact = false

    func makeBody(configuration: Configuration) -> some View { Pill(configuration: configuration, compact: compact) }

    private struct Pill: View {
        let configuration: ButtonStyle.Configuration
        let compact: Bool
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            configuration.label
                .font(.system(size: 26, weight: .semibold))
                .lineLimit(1)
                .padding(.horizontal, compact ? 32 : 44)
                .padding(.vertical, 16)
                .foregroundStyle(isFocused ? GlassPalette.onFocused : Color.white)
                .background { Capsule().fill(GlassPalette.focused).opacity(isFocused ? 1 : 0) }
                .liquidGlass(in: Capsule(), tint: CinemaPlayer.fill)
                .scaleEffect(configuration.isPressed ? 0.95 : (isFocused ? 1.12 : 1))
                .animation(Motion.button(isFocused), value: isFocused)
                .animation(Motion.press, value: configuration.isPressed)
        }
    }
}

/// The next episode, near the end of this one.
struct CinemaNextCard: View {
    @ObservedObject var model: PlayerModel
    let autoPlays: Bool
    let focus: FocusState<PlayerFocus?>.Binding

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 28, style: .continuous)
        if let next = model.nextVideo {
            HStack(spacing: 22) {
                RemoteImage(url: next.thumbnail ?? model.request?.meta.backdropUrl, maxPixel: ImageLoader.cardSize)
                    .frame(width: 224, height: 128)
                    .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                VStack(alignment: .leading, spacing: 4) {
                    Text("Next episode").font(.system(size: 22)).foregroundStyle(.white.opacity(0.7))
                    Text([next.episodeLabel, next.title].compactMap { $0 }.joined(separator: " • "))
                        .font(.system(size: 28, weight: .semibold))
                        .lineLimit(1)
                    if model.isResolvingNext {
                        Text("Finding a stream…").font(.system(size: 22)).foregroundStyle(.white.opacity(0.7))
                    } else if autoPlays {
                        NextCountdown(clock: model.clock)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Button { model.playNext() } label: { Label("Play", systemImage: "play.fill") }
                    .buttonStyle(CinemaPillStyle(compact: true))
                    .focused(focus, equals: .next)
                    .disabled(model.isResolvingNext)
            }
            .foregroundStyle(.white)
            .padding(.horizontal, 20)
            .padding(.vertical, 18)
            .frame(width: 840)
            .liquidGlass(in: shape, tint: Color(white: 0.1).opacity(0.7))
            .overlay { shape.stroke(Color.white.opacity(0.16), lineWidth: 2) }
        }
    }
}

private struct NextCountdown: View {
    @ObservedObject var clock: PlaybackClock

    var body: some View {
        let left = clock.remaining.isFinite ? Int(min(clock.remaining, 86_400)) : 0
        Text("Plays in \(left) s").font(.system(size: 22).monospacedDigit()).foregroundStyle(.white.opacity(0.7))
    }
}
