import SwiftUI

/// Liquid Glass (tvOS 26+) with a frosted-material fallback on older tvOS.
extension View {
    /// Glass behind the view in [shape]. [tint] darkens / colours the glass (e.g. for text over a
    /// bright video); [interactive] makes it react to focus and presses like system glass controls.
    @ViewBuilder
    func liquidGlass<S: Shape>(in shape: S, tint: Color? = nil, interactive: Bool = false) -> some View {
        if #available(tvOS 26.0, *) {
            self.glassEffect(makeGlass(tint: tint, interactive: interactive), in: shape)
        } else {
            self.background {
                ZStack {
                    shape.fill(.ultraThinMaterial)
                    if let tint { shape.fill(tint) }
                    shape.stroke(Color.white.opacity(0.18), lineWidth: 1)
                }
            }
        }
    }
}

@available(tvOS 26.0, *)
private func makeGlass(tint: Color?, interactive: Bool) -> Glass {
    var glass = Glass.regular
    if let tint { glass = glass.tint(tint) }
    if interactive { glass = glass.interactive() }
    return glass
}

// MARK: - Surfaces

/// Colours shared by every glass control (the Android app's Cinema style).
enum GlassPalette {
    /// Fill of a focused control: near white, so the glass still shows at its edges.
    static let focused = Color(red: 0xE8 / 255, green: 0xEA / 255, blue: 0xEB / 255)
    static let onFocused = Color(red: 0x11 / 255, green: 0x11 / 255, blue: 0x13 / 255)
}

extension View {
    /// The surface of a control: clear glass at rest, brighter when [selected], light with dark
    /// text when [focused].
    func glassControl<S: Shape>(in shape: S, focused: Bool, selected: Bool = false) -> some View {
        self
            .foregroundStyle(focused ? GlassPalette.onFocused : Color.white)
            .background {
                if focused {
                    shape.fill(GlassPalette.focused.opacity(0.94))
                } else if selected {
                    shape.fill(Color.white.opacity(0.2))
                }
            }
            .liquidGlass(in: shape, interactive: true)
    }

    /// A panel of glass behind a block of content (sheets, sidebars, tables).
    func glassPanel(cornerRadius: CGFloat = 36, tint: Color? = .black.opacity(0.2)) -> some View {
        liquidGlass(in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous), tint: tint)
    }

    /// A small label on glass: badges, counts, notices.
    func glassBadge(tint: Color? = nil, horizontal: CGFloat = 14, vertical: CGFloat = 5) -> some View {
        padding(.horizontal, horizontal)
            .padding(.vertical, vertical)
            .liquidGlass(in: Capsule(), tint: tint)
    }

    /// Glass behind a list row that isn't a button (a value, a − / + setting).
    func glassRow() -> some View {
        padding(.horizontal, 28)
            .padding(.vertical, 14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .liquidGlass(in: RoundedRectangle(cornerRadius: 22, style: .continuous))
    }

    /// Glass for every button, toggle and text field below that doesn't choose its own style.
    func glassDefaults() -> some View {
        buttonStyle(GlassCapsuleButtonStyle())
            .toggleStyle(GlassToggleStyle())
            .textFieldStyle(GlassTextFieldStyle())
    }

    /// A dropdown (Menu): the system's own glass button, which keeps the menu's behaviour.
    @ViewBuilder
    func glassMenu() -> some View {
        if #available(tvOS 26.0, *) {
            self.menuStyle(.button).buttonStyle(.glass)
        } else {
            self.menuStyle(.button).buttonStyle(.bordered)
        }
    }
}

/// A List whose buttons, links, toggles and fields are rows of glass.
struct GlassList<Content: View>: View {
    @ViewBuilder var content: () -> Content

    var body: some View {
        List { content() }
            .buttonStyle(GlassRowButtonStyle())
            .toggleStyle(GlassToggleStyle())
            .textFieldStyle(GlassTextFieldStyle())
    }
}

/// Loading spinner on a small disc of glass.
struct GlassSpinner: View {
    var body: some View {
        ProgressView()
            .padding(20)
            .liquidGlass(in: Circle())
    }
}

// MARK: - Button styles

/// Glass capsule button: clear glass at rest, light with dark text when focused (the tvOS focus
/// convention, readable over any frame of video).
struct GlassCapsuleButtonStyle: ButtonStyle {
    var compact = false

    func makeBody(configuration: Configuration) -> some View {
        GlassCapsule(configuration: configuration, compact: compact)
    }

    private struct GlassCapsule: View {
        let configuration: ButtonStyle.Configuration
        let compact: Bool
        @Environment(\.isFocused) private var isFocused
        @Environment(\.isEnabled) private var isEnabled

        var body: some View {
            configuration.label
                .font(compact ? .caption.weight(.semibold) : .callout.weight(.semibold))
                .padding(.horizontal, compact ? 20 : 28)
                .padding(.vertical, compact ? 9 : 16)
                .glassControl(in: Capsule(), focused: isFocused)
                .opacity(isEnabled ? 1 : 0.4)
                .background(CardAnchor(isFocused: isFocused, corner: nil))
                .scaleEffect(configuration.isPressed ? 0.95 : (isFocused ? 1.08 : 1))
                .shadow(color: .black.opacity(isFocused ? 0.35 : 0), radius: 14, y: 6)
                .animation(Motion.button(isFocused), value: isFocused)
                .animation(Motion.press, value: configuration.isPressed)
        }
    }
}

/// Full-width row of glass (lists, sidebars, side panels).
struct GlassRowButtonStyle: ButtonStyle {
    var isSelected = false

    func makeBody(configuration: Configuration) -> some View {
        Row(configuration: configuration, isSelected: isSelected)
    }

    private struct Row: View {
        let configuration: ButtonStyle.Configuration
        let isSelected: Bool
        @Environment(\.isFocused) private var isFocused
        @Environment(\.isEnabled) private var isEnabled

        var body: some View {
            let shape = RoundedRectangle(cornerRadius: 22, style: .continuous)
            configuration.label
                .padding(.horizontal, 28)
                .padding(.vertical, 18)
                .frame(maxWidth: .infinity, alignment: .leading)
                .glassControl(in: shape, focused: isFocused, selected: isSelected)
                .opacity(isEnabled ? 1 : 0.4)
                .modifier(CardWatcher(isPressed: configuration.isPressed, corner: 22))
                .scaleEffect(configuration.isPressed ? 0.985 : (isFocused ? 1.02 : 1))
                .shadow(color: .black.opacity(isFocused ? 0.3 : 0), radius: 14, y: 6)
                .animation(Motion.menu(isFocused), value: isFocused)
        }
    }
}

/// Round glass button holding one icon.
struct GlassCircleButtonStyle: ButtonStyle {
    var size: CGFloat = 72
    var isSelected = false
    var dimsWhenDisabled = true

    func makeBody(configuration: Configuration) -> some View {
        Round(configuration: configuration, size: size, isSelected: isSelected, dimsWhenDisabled: dimsWhenDisabled)
    }

    private struct Round: View {
        let configuration: ButtonStyle.Configuration
        let size: CGFloat
        let isSelected: Bool
        let dimsWhenDisabled: Bool
        @Environment(\.isFocused) private var isFocused
        @Environment(\.isEnabled) private var isEnabled

        var body: some View {
            configuration.label
                .labelStyle(.iconOnly)
                .font(.system(size: size * 0.38, weight: .semibold))
                .frame(width: size, height: size)
                .glassControl(in: Circle(), focused: isFocused, selected: isSelected)
                .opacity(isEnabled || !dimsWhenDisabled ? 1 : 0.35)
                .scaleEffect(configuration.isPressed ? 0.95 : (isFocused ? 1.12 : 1))
                .shadow(color: .black.opacity(isFocused ? 0.35 : 0), radius: 12, y: 5)
                .animation(Motion.button(isFocused), value: isFocused)
        }
    }
}

/// Artwork card (posters, episodes, people): a glass edge at rest; focused it grows and rests on
/// a plate of glass. [filled]: a card of text, on glass at all times.
struct GlassCardStyle: ButtonStyle {
    var cornerRadius: CGFloat = 20
    var circle = false
    var filled = false
    var scale: CGFloat = 1.1

    func makeBody(configuration: Configuration) -> some View {
        Card(configuration: configuration, cornerRadius: cornerRadius, circle: circle, filled: filled, scale: scale)
    }

    private struct Card: View {
        let configuration: ButtonStyle.Configuration
        let cornerRadius: CGFloat
        let circle: Bool
        let filled: Bool
        let scale: CGFloat
        @Environment(\.isFocused) private var isFocused

        private func shape(_ radius: CGFloat) -> AnyShape {
            circle ? AnyShape(Circle()) : AnyShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
        }

        var body: some View {
            let edge = LinearGradient(
                colors: [.white.opacity(isFocused ? 0.9 : 0.35), .white.opacity(isFocused ? 0.3 : 0.06), .white.opacity(isFocused ? 0.6 : 0.18)],
                startPoint: .topLeading, endPoint: .bottomTrailing
            )
            configuration.label
                .foregroundStyle(.white)
                .clipShape(shape(cornerRadius))
                .overlay { shape(cornerRadius).stroke(edge, lineWidth: isFocused ? 3 : 1.5) }
                .background {
                    // One plate of real glass, under the focused card only: a glass effect on every
                    // poster of a long page would be far too heavy to scroll.
                    if isFocused {
                        Color.clear
                            .liquidGlass(in: shape(cornerRadius + 10), tint: .white.opacity(0.12))
                            .padding(-10)
                    } else if filled {
                        Color.clear.liquidGlass(in: shape(cornerRadius))
                    }
                }
                .modifier(CardWatcher(isPressed: configuration.isPressed, corner: circle ? nil : cornerRadius))
                .scaleEffect(configuration.isPressed ? 1 : (isFocused ? scale : 1))
                // One blur size: redrawing a shadow at a new size every frame is what makes rows stutter.
                .shadow(color: .black.opacity(isFocused ? 0.45 : 0), radius: 22, y: 11)
                .animation(Motion.card(isFocused), value: isFocused)
                .animation(Motion.press, value: configuration.isPressed)
        }
    }
}

/// Watched-so-far bar on artwork: a groove of glass with a white fill.
struct GlassProgressBar: View {
    let fraction: Double

    var body: some View {
        GeometryReader { geo in
            Capsule().fill(Color.white)
                .frame(width: max(geo.size.height, geo.size.width * min(1, max(0, fraction))))
        }
        .frame(height: 6)
        .liquidGlass(in: Capsule())
    }
}

// MARK: - Toggles and fields

/// On / off setting: its name and a small glass switch.
struct GlassToggleStyle: ToggleStyle {
    func makeBody(configuration: Configuration) -> some View {
        Button {
            configuration.isOn.toggle()
        } label: {
            HStack(spacing: 24) {
                configuration.label
                    .frame(maxWidth: .infinity, alignment: .leading)
                GlassSwitch(isOn: configuration.isOn)
            }
        }
        .buttonStyle(GlassRowButtonStyle())
        .accessibilityValue(configuration.isOn ? "On" : "Off")
    }
}

private struct GlassSwitch: View {
    let isOn: Bool
    @Environment(\.isFocused) private var isFocused

    var body: some View {
        Circle()
            .fill(Color.white)
            .frame(width: 36, height: 36)
            .shadow(color: .black.opacity(0.35), radius: 3, y: 1)
            .padding(5)
            .frame(width: 84, alignment: isOn ? .trailing : .leading)
            .background {
                Capsule().fill(isOn ? Color.green.opacity(0.8) : (isFocused ? Color.black.opacity(0.3) : Color.white.opacity(0.1)))
            }
            .liquidGlass(in: Capsule())
            .animation(.spring(response: 0.3, dampingFraction: 0.8), value: isOn)
    }
}

/// The system field on a rim of glass.
struct GlassTextFieldStyle: TextFieldStyle {
    // swiftlint:disable:next identifier_name
    func _body(configuration: TextField<Self._Label>) -> some View {
        configuration
            .padding(8)
            .liquidGlass(in: RoundedRectangle(cornerRadius: 24, style: .continuous))
    }
}
