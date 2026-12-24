import NuvioAether
import NuvioShared

/// How subtitles look, in every player: the Style settings (Settings > Subtitles), which the
/// player's Subtitles menu changes too.
struct SubtitleLook: Equatable {
    /// % of the normal size.
    var size = 100
    var bold = false
    var color = "#FFFFFF"
    /// % of [color].
    var brightness = 100
    var outlineColor = "#000000"
    /// 0 … 5.
    var outline = 2
    var background = "#00000000"
    /// % of the screen's height.
    var bottomOffset = 5
    /// Draw ASS / SSA subtitles in this look too.
    var restylesAss = false

    static let colors: [(String, String)] = [
        ("#FFFFFF", "White"), ("#FFFF00", "Yellow"), ("#00FFFF", "Cyan"), ("#00FF00", "Green"),
        ("#FF00FF", "Magenta"), ("#BBBBBB", "Light grey"),
    ]

    static let backgrounds: [(String, String)] = [
        ("#00000000", "None"), ("#80000000", "Translucent black"), ("#FF000000", "Black"),
    ]

    /// 0 = top … 100 = bottom.
    var position: Int { 100 - bottomOffset }
    var outlineWidth: Double { Double(outline) * 1.5 }
}

extension SubtitleLook {
    init(_ s: AppSettings) {
        size = Int(s.subtitleSize)
        bold = s.subtitleBold
        color = s.subtitleTextColor
        brightness = Int(s.subtitleBrightness)
        outlineColor = s.subtitleOutlineColor
        outline = Int(s.subtitleOutlineWidth)
        background = s.subtitleBackgroundColor
        bottomOffset = Int(s.subtitleVerticalOffset)
        restylesAss = s.overrideAssStyle
    }

    func save(to s: AppSettings) {
        s.subtitleSize = Int32(size)
        s.subtitleBold = bold
        s.subtitleTextColor = color
        s.subtitleBrightness = Int32(brightness)
        s.subtitleOutlineColor = outlineColor
        s.subtitleOutlineWidth = Int32(outline)
        s.subtitleBackgroundColor = background
        s.subtitleVerticalOffset = Int32(bottomOffset)
        s.overrideAssStyle = restylesAss
    }

    /// The look as mpv options, which can also be set while it plays.
    var mpvOptions: [(String, String)] {
        let hasBackground = background != Self.backgrounds[0].0
        return [
            ("sub-scale", String(format: "%.2f", Double(size) / 100)),
            ("sub-bold", bold ? "yes" : "no"),
            ("sub-color", SubtitleBrightness.scaled(color, brightness)),
            // Only while dimmed, so 100 % keeps styled ASS subtitles exactly as authored.
            ("sub-ass-style-overrides", brightness < 100 ? SubtitleBrightness.assOverride(color, brightness) : ""),
            ("sub-border-color", outlineColor),
            ("sub-border-size", String(format: "%.1f", outlineWidth)),
            // In its normal border style mpv takes the back colour for a shadow, not a background.
            ("sub-border-style", hasBackground ? "background-box" : "outline-and-shadow"),
            ("sub-shadow-offset", hasBackground ? "6" : "0"),
            ("sub-back-color", background),
            ("sub-pos", String(position)),
            ("sub-ass-override", restylesAss ? "force" : "scale"),
        ]
    }

    var aetherStyle: AetherSubtitleStyle {
        var style = AetherSubtitleStyle()
        style.scale = Double(size) / 100
        style.bold = bold
        style.color = color
        style.brightness = brightness
        style.outlineColor = outlineColor
        style.outlineWidth = outlineWidth
        style.backgroundColor = background
        style.position = position
        style.overrideStyled = restylesAss
        return style
    }
}
