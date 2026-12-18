import AetherEngine
import SwiftUI
import UIKit

/// The picture and the subtitles drawn over it. AetherEngine leaves subtitle drawing to its host
/// (except for streams whose HLS subtitles the system draws itself).
public struct AetherVideoView: View {
    @ObservedObject private var player: AetherPlayer

    public init(player: AetherPlayer) {
        self.player = player
    }

    public var body: some View {
        ZStack {
            Color.black
            if let engine = player.engine {
                picture(engine)
                AetherSubtitleOverlay(player: player, engine: engine, clock: engine.clock)
                    .allowsHitTesting(false)
            }
        }
        .ignoresSafeArea()
    }

    @ViewBuilder
    private func picture(_ engine: AetherEngine) -> some View {
        switch player.aspect {
        case .ratio16x9:
            AetherPlayerSurface(engine: engine).aspectRatio(16.0 / 9.0, contentMode: .fit)
        case .ratio4x3:
            AetherPlayerSurface(engine: engine).aspectRatio(4.0 / 3.0, contentMode: .fit)
        default:
            AetherPlayerSurface(engine: engine)
        }
    }
}

/// Draws the cues showing at the playhead: text in the viewer's style, pictures (PGS / DVB / DVD)
/// where the disc placed them.
struct AetherSubtitleOverlay: View {
    @ObservedObject var player: AetherPlayer
    @ObservedObject var engine: AetherEngine
    @ObservedObject var clock: PlaybackClock

    var body: some View {
        GeometryReader { geometry in
            let time = clock.sourceTime - player.subtitleDelay
            let showing = engine.subtitleCues.filter { $0.startTime <= time && time < $0.endTime }
            ZStack {
                ForEach(showing, id: \.id) { cue in
                    cueView(cue, in: geometry.size)
                }
            }
            .frame(width: geometry.size.width, height: geometry.size.height)
        }
    }

    @ViewBuilder
    private func cueView(_ cue: SubtitleCue, in size: CGSize) -> some View {
        switch cue.body {
        case .image(let image):
            let rect = imageRect(image, in: size)
            Image(decorative: image.cgImage, scale: 1)
                .resizable()
                .frame(width: rect.width, height: rect.height)
                .position(x: rect.midX, y: rect.midY)
        case .text(let text):
            placed(styled(Text(text)), cue: cue, in: size)
        case .richText(let runs):
            placed(styled(rich(runs)), cue: cue, in: size)
        }
    }

    // MARK: Text

    private var style: AetherSubtitleStyle { player.style }

    /// 1080p screen points; mpv's default subtitle size is close to this.
    private var fontSize: CGFloat { 52 * CGFloat(style.scale) }

    private func rich(_ runs: [SubtitleTextRun]) -> Text {
        runs.reduce(Text("")) { text, run in
            var piece = Text(run.text)
            if run.isBold { piece = piece.bold() }
            if run.isItalic { piece = piece.italic() }
            if run.isUnderlined { piece = piece.underline() }
            if run.isStruckThrough { piece = piece.strikethrough() }
            if !style.overrideStyled, let color = run.color {
                piece = piece.foregroundColor(Color(red: Double(color.r) / 255, green: Double(color.g) / 255,
                                                    blue: Double(color.b) / 255))
            }
            return text + piece
        }
    }

    private func styled(_ text: Text) -> some View {
        let outline = SubtitleColors.color(style.outlineColor)
        let width = CGFloat(style.outlineWidth)
        let background = SubtitleColors.color(style.backgroundColor)
        return text
            .font(.system(size: fontSize, weight: style.bold ? .bold : .semibold))
            .foregroundColor(SubtitleColors.color(style.color, brightness: style.brightness))
            .multilineTextAlignment(.center)
            .lineSpacing(4)
            // An outline from shadows on four sides, as close as SwiftUI gets to a stroke.
            .shadow(color: outline, radius: 0, x: width, y: 0)
            .shadow(color: outline, radius: 0, x: -width, y: 0)
            .shadow(color: outline, radius: 0, x: 0, y: width)
            .shadow(color: outline, radius: 0, x: 0, y: -width)
            .shadow(color: outline.opacity(0.6), radius: width + 1)
            .padding(.horizontal, background == .clear ? 0 : 14)
            .padding(.vertical, background == .clear ? 0 : 6)
            .background(background)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func placed<Content: View>(_ content: Content, cue: SubtitleCue, in size: CGSize) -> some View {
        let maxWidth = size.width * 0.86
        let placement = cue.placement
        let top = placement?.alignment.map { (7...9).contains($0) } ?? false
        return Group {
            if let anchor = placement?.position, !style.overrideStyled {
                content
                    .frame(maxWidth: maxWidth)
                    .position(x: anchor.x * size.width, y: anchor.y * size.height)
            } else {
                VStack {
                    if !top { Spacer(minLength: 0) }
                    content.frame(maxWidth: maxWidth)
                    if top { Spacer(minLength: 0) }
                }
                .padding(.top, size.height * 0.05)
                .padding(.bottom, bottomMargin(in: size))
                .frame(width: size.width, height: size.height)
            }
        }
    }

    /// Position 100 sits at the bottom edge (with a small margin), lower values move up.
    private func bottomMargin(in size: CGSize) -> CGFloat {
        let fromBottom = CGFloat(100 - min(100, max(0, style.position))) / 100
        return size.height * (0.04 + fromBottom)
    }

    // MARK: Pictures

    /// The video's rect in the view, from the subtitle canvas's shape (the video's coded size for
    /// nearly every disc), then the cue's normalized position within it.
    private func imageRect(_ image: SubtitleImage, in size: CGSize) -> CGRect {
        let canvas = image.canvasSize.width > 0 && image.canvasSize.height > 0 ? image.canvasSize : CGSize(width: 16, height: 9)
        let scale = min(size.width / canvas.width, size.height / canvas.height)
        let video = CGRect(x: (size.width - canvas.width * scale) / 2, y: (size.height - canvas.height * scale) / 2,
                           width: canvas.width * scale, height: canvas.height * scale)
        let p = image.position
        let factor = CGFloat(style.scale)
        let width = p.width * video.width * factor
        let height = p.height * video.height * factor
        // Scaled around the cue's bottom centre, so a larger cue grows upwards.
        let midX = video.minX + p.midX * video.width
        let bottom = video.minY + p.maxY * video.height
        return CGRect(x: midX - width / 2, y: bottom - height, width: width, height: height)
    }
}

enum SubtitleColors {
    /// "#RRGGBB" or mpv's "#AARRGGBB"; [brightness] scales the colour (0 … 100 %).
    static func color(_ hex: String, brightness: Int = 100) -> Color {
        var digits = hex.trimmingCharacters(in: .whitespaces)
        if digits.hasPrefix("#") { digits.removeFirst() }
        guard let value = UInt64(digits, radix: 16) else { return .white }
        let alpha: Double
        let rgb: UInt64
        switch digits.count {
        case 8:
            alpha = Double((value >> 24) & 0xFF) / 255
            rgb = value & 0xFFFFFF
        case 6:
            alpha = 1
            rgb = value
        default:
            return .white
        }
        if alpha == 0 { return .clear }
        let factor = Double(min(100, max(0, brightness))) / 100
        return Color(.sRGB,
                     red: Double((rgb >> 16) & 0xFF) / 255 * factor,
                     green: Double((rgb >> 8) & 0xFF) / 255 * factor,
                     blue: Double(rgb & 0xFF) / 255 * factor,
                     opacity: alpha)
    }
}
