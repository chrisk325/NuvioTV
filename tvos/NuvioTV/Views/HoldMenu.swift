import SwiftUI
import UIKit
import NuvioShared

// MARK: - Holding Select

/// A held Select, told apart from a press. The buttons' own styles report when they are pressed:
/// a long-press gesture never fires on a tvOS button (the button keeps the press).
@MainActor
enum HoldPress {
    static let duration: UInt64 = 480_000_000
    private static var fired = false

    static func began() { fired = false }
    static func held() { fired = true }

    /// True when the press that is ending already did something as a hold; the button's own action
    /// then does nothing.
    static func consume() -> Bool {
        defer { fired = false }
        return fired
    }
}

private struct OnHoldKey: EnvironmentKey {
    static let defaultValue: (() -> Void)? = nil
}

extension EnvironmentValues {
    /// What holding Select on the button does.
    var onHold: (() -> Void)? {
        get { self[OnHoldKey.self] }
        set { self[OnHoldKey.self] = newValue }
    }
}

/// Part of a button style: notes the focused card's place on screen and watches for a hold.
struct CardWatcher: ViewModifier {
    let isPressed: Bool
    /// How far the card is rounded; nil: fully.
    var corner: CGFloat? = 20
    @Environment(\.isFocused) private var isFocused
    @Environment(\.onHold) private var onHold
    @State private var hold: Task<Void, Never>?

    func body(content: Content) -> some View {
        content
            .background(CardAnchor(isFocused: isFocused, corner: corner))
            .onChange(of: isPressed) { _, pressed in
                hold?.cancel()
                guard pressed else { return }
                HoldPress.began()
                guard let onHold else { return }
                hold = Task { @MainActor in
                    try? await Task.sleep(nanoseconds: HoldPress.duration)
                    guard !Task.isCancelled else { return }
                    HoldPress.held()
                    onHold()
                }
            }
    }
}

/// The card that has focus: where it is on screen.
@MainActor
enum FocusedCard {
    private(set) static weak var view: UIView?

    static func set(_ value: UIView) { view = value }
    static func clear(_ value: UIView) { if view === value { view = nil } }

    struct Place {
        let window: UIWindow
        let frame: CGRect
        /// The card as it is on screen.
        let picture: UIView?
        let view: UIView
        let corner: CGFloat
        let isFocused: Bool
    }

    /// Of [source], else of what has focus.
    static func place(of source: UIView? = nil) -> Place? {
        guard let view = source ?? view, let window = view.window else { return nil }
        let frame = view.convert(view.bounds, to: nil)
        guard frame.width > 2, frame.height > 2, frame.intersects(window.bounds) else { return nil }
        let anchor = view as? AnchorView
        let corner = (anchor?.corner).map { $0 * frame.height / max(1, view.bounds.height) } ?? frame.height / 2
        return Place(window: window, frame: frame,
                     picture: window.resizableSnapshotView(from: frame, afterScreenUpdates: false, withCapInsets: .zero),
                     view: view, corner: corner, isFocused: anchor?.isLit ?? true)
    }
}

/// Remembers where a button is, for pages that come out of it while something else has focus.
final class ViewPlace {
    fileprivate(set) weak var view: UIView?
}

final class AnchorView: UIView {
    /// Nil: fully rounded.
    var corner: CGFloat?
    var isLit = false
}

/// Marks the view a page grows out of while [isFocused].
struct CardAnchor: UIViewRepresentable {
    let isFocused: Bool
    var corner: CGFloat? = 20
    var place: ViewPlace? = nil

    func makeUIView(context: Context) -> AnchorView {
        let view = AnchorView()
        view.isUserInteractionEnabled = false
        return view
    }

    func updateUIView(_ view: AnchorView, context: Context) {
        view.corner = corner
        view.isLit = isFocused
        place?.view = view
        if isFocused { FocusedCard.set(view) } else { FocusedCard.clear(view) }
    }
}

// MARK: - The menu

struct HoldMenuItem: Identifiable {
    let id = UUID()
    let title: String
    let icon: String
    /// Sets this item and those after it apart from the ones above.
    var startsGroup = false
    let action: () -> Void
}

extension View {
    /// Holding Select opens the menu: the card rises over the blurred page with [items] beside it
    /// (Android's Cinema context menu). [items] are read as it opens.
    func holdMenu(_ title: String, artwork: String? = nil, items: @escaping @MainActor () -> [HoldMenuItem]) -> some View {
        environment(\.onHold, { HoldMenu.open(title: title, artwork: artwork, items: items()) })
    }
}

@MainActor
enum HoldMenu {
    private static weak var shown: UIViewController?

    static func open(title: String, artwork: String?, items: [HoldMenuItem]) {
        guard shown == nil, !items.isEmpty else { return }
        let place = FocusedCard.place()
        let card = FocusedCard.view
        guard let window = place?.window ?? UIApplication.shared.connectedScenes
            .compactMap({ $0 as? UIWindowScene }).flatMap(\.windows).first(where: \.isKeyWindow),
            var top = window.rootViewController else { return }
        while let next = top.presentedViewController, !next.isBeingDismissed { top = next }

        // A presented screen: focus can't leave it, and returns to the card when it goes.
        let host = UIHostingController(rootView: AnyView(EmptyView()))
        host.view.backgroundColor = .clear
        host.modalPresentationStyle = .overFullScreen
        host.rootView = AnyView(
            HoldMenuView(title: title, items: items, anchor: place?.frame, picture: place?.picture, artwork: artwork) { [weak host] action in
                let finish = {
                    HoldPress.began()
                    // Opening the title from here grows it out of the card, as a press would.
                    if let card { FocusedCard.set(card) }
                    action?()
                }
                guard let host else { return finish() }
                host.dismiss(animated: false, completion: finish)
            }
        )
        shown = host
        top.present(host, animated: false)
    }
}

private struct HoldMenuView: View {
    let title: String
    let items: [HoldMenuItem]
    let anchor: CGRect?
    let picture: UIView?
    let artwork: String?
    /// Takes the menu away, then does what was chosen.
    let onClose: ((() -> Void)?) -> Void

    @State private var grown = false
    @State private var visible = false
    @State private var settled = false
    @State private var closing = false
    /// The Select still held from opening the menu chooses nothing.
    @State private var armed = false
    @FocusState private var focus: UUID?

    private static let width: CGFloat = 584
    private static let row: CGFloat = 92
    private static let edge: CGFloat = 56
    private static let gap: CGFloat = 36
    private static let grow = Motion.spring(380, 33.5)
    private static let settle = Motion.spring(620, 38.8)
    private static let back = Animation.easeOut(duration: 0.17)

    private var height: CGFloat {
        let groups = items.dropFirst().filter(\.startsGroup).count
        return CGFloat(items.count) * Self.row + CGFloat(groups) * 24 + 40 + (anchor == nil ? 60 : 0)
    }

    var body: some View {
        GeometryReader { geo in
            let place = HoldMenuPlace(screen: geo.size, anchor: anchor, menu: CGSize(width: Self.width, height: height),
                                      edge: Self.edge, gap: Self.gap)
            ZStack(alignment: .topLeading) {
                Rectangle().fill(.ultraThinMaterial)
                    .overlay(Color.black.opacity(0.4))
                    .opacity(visible ? 1 : 0)
                if let anchor {
                    card(place.card.size)
                        .scaleEffect(x: grown ? 1 : anchor.width / place.card.width,
                                     y: grown ? 1 : anchor.height / place.card.height, anchor: .topLeading)
                        .offset(x: grown ? place.card.minX : anchor.minX, y: grown ? place.card.minY : anchor.minY)
                }
                menu
                    .scaleEffect(settled ? 1 : 0.82, anchor: place.origin)
                    .opacity(visible ? 1 : 0)
                    .offset(x: place.menu.x, y: place.menu.y)
            }
            .frame(width: geo.size.width, height: geo.size.height, alignment: .topLeading)
        }
        .ignoresSafeArea()
        .onAppear {
            withAnimation(Motion.fade) { visible = true }
            withAnimation(Self.settle) { settled = true }
            withAnimation(Self.grow) { grown = true }
            DispatchQueue.main.async { focus = items.first?.id }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { armed = true }
        }
        .onExitCommand { close(nil) }
    }

    private func card(_ size: CGSize) -> some View {
        let shape = RoundedRectangle(cornerRadius: 28, style: .continuous)
        return ZStack {
            if let picture { SnapshotView(view: picture) }
            // The upright poster is loaded sharp over the picture of the small card.
            if let artwork, size.height > size.width * 1.2 {
                RemoteImage(url: artwork).frame(width: size.width, height: size.height).clipped()
            }
        }
        .frame(width: size.width, height: size.height)
        .clipShape(shape)
        .overlay { shape.stroke(Color.white.opacity(0.35), lineWidth: 2) }
        .shadow(color: .black.opacity(grown ? 0.5 : 0), radius: 36, y: 18)
        .accessibilityLabel(title)
    }

    private var menu: some View {
        VStack(spacing: 0) {
            if anchor == nil {
                Text(title).font(.system(size: 26, weight: .medium)).foregroundStyle(.secondary).lineLimit(1)
                    .frame(maxWidth: .infinity, minHeight: 60, alignment: .leading)
                    .padding(.horizontal, 48)
            }
            ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                if index > 0, item.startsGroup {
                    Rectangle().fill(Color.black.opacity(0.26)).frame(height: 12).padding(.vertical, 6)
                }
                Button { if armed { close(item.action) } } label: {
                    HStack(spacing: 24) {
                        Text(item.title).font(.system(size: 32, weight: .medium)).lineLimit(1).minimumScaleFactor(0.8)
                        Spacer(minLength: 0)
                        Image(systemName: item.icon).font(.system(size: 32, weight: .medium)).frame(width: 40)
                    }
                    .padding(.horizontal, 28)
                    .frame(height: Self.row)
                }
                .buttonStyle(HoldMenuRowStyle())
                .focused($focus, equals: item.id)
                .padding(.horizontal, 20)
            }
        }
        .padding(.vertical, 20)
        .frame(width: Self.width)
        .liquidGlass(in: RoundedRectangle(cornerRadius: 48, style: .continuous), tint: .black.opacity(0.3))
        .focusSection()
    }

    private func close(_ action: (() -> Void)?) {
        guard !closing else { return }
        closing = true
        withAnimation(Self.back) {
            grown = false
            visible = false
        } completion: {
            onClose(action)
        }
    }
}

/// Where the raised card and its menu rest (Android placeCinemaMenu / enlargedCardSize).
private struct HoldMenuPlace {
    var card = CGRect(x: 0, y: 0, width: 1, height: 1)
    var menu = CGPoint.zero
    var origin = UnitPoint.center

    init(screen: CGSize, anchor: CGRect?, menu size: CGSize, edge: CGFloat, gap: CGFloat) {
        guard let anchor else {
            menu = CGPoint(x: (screen.width - size.width) / 2, y: (screen.height - size.height) / 2)
            return
        }
        let room = max(1, screen.width - edge * 2 - gap - size.width)
        let growth: CGFloat = anchor.height < 128
            ? 1.15 // a row: a nudge is enough to set it apart
            : max(1, min(screen.width * (anchor.width > anchor.height ? 0.44 : 0.32) / anchor.width,
                         screen.height * 0.64 / anchor.height, 2.4))
        let scale = min(growth, room / anchor.width, (screen.height - edge * 2) / anchor.height)
        let grown = CGSize(width: anchor.width * scale, height: anchor.height * scale)

        func clamp(_ value: CGFloat, _ length: CGFloat, _ total: CGFloat) -> CGFloat {
            max(edge, min(value, total - edge - length))
        }
        var left = clamp(anchor.midX - grown.width / 2, grown.width, screen.width)
        let top = clamp(anchor.midY - grown.height / 2, grown.height, screen.height)
        let roomRight = screen.width - edge - (left + grown.width) - gap
        let roomLeft = left - gap - edge
        let onRight = roomRight >= size.width || (roomLeft < size.width && roomRight >= roomLeft)
        if onRight, roomRight < size.width {
            left = max(edge, screen.width - edge - size.width - gap - grown.width)
        } else if !onRight, roomLeft < size.width {
            left = edge + size.width + gap
        }
        card = CGRect(origin: CGPoint(x: left, y: top), size: grown)
        menu = CGPoint(x: clamp(onRight ? left + grown.width + gap : left - gap - size.width, size.width, screen.width),
                       y: clamp(top + (grown.height - size.height) / 2, size.height, screen.height))
        origin = UnitPoint(x: onRight ? 0 : 1, y: min(1, max(0, (card.midY - menu.y) / max(1, size.height))))
    }
}

private struct SnapshotView: UIViewRepresentable {
    let view: UIView

    func makeUIView(context: Context) -> UIView {
        let host = UIView()
        view.frame = host.bounds
        view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        host.addSubview(view)
        return host
    }

    func updateUIView(_ host: UIView, context: Context) {}
}

private struct HoldMenuRowStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View { Row(configuration: configuration) }

    private struct Row: View {
        let configuration: ButtonStyle.Configuration
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            configuration.label
                .foregroundStyle(isFocused ? GlassPalette.onFocused : Color.white)
                .background { Capsule().fill(GlassPalette.focused).opacity(isFocused ? 1 : 0) }
                .scaleEffect(configuration.isPressed ? 0.98 : (isFocused ? 1.015 : 1))
                .animation(Motion.menu(isFocused), value: isFocused)
        }
    }
}
