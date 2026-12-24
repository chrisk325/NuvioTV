import SwiftUI
import UIKit
import NuvioShared

// MARK: - Moving between screens

/// Opens a route on the navigation stack the view is in.
struct RouteOpener {
    var open: (Route) -> Void = { _ in }
    /// Takes the top screen off the stack; nil outside one.
    var back: (() -> Void)? = nil
    func callAsFunction(_ route: Route) { open(route) }
}

private struct RouteOpenerKey: EnvironmentKey {
    static let defaultValue = RouteOpener()
}

extension EnvironmentValues {
    var openRoute: RouteOpener {
        get { self[RouteOpenerKey.self] }
        set { self[RouteOpenerKey.self] = newValue }
    }
}

/// A navigation stack whose screens can be opened from code, so titles can grow out of their card.
struct NuvioStack<Content: View>: View {
    @ViewBuilder var content: () -> Content
    @State private var path: [Route] = []

    var body: some View {
        NavigationStack(path: $path) { content().nuvioDestinations() }
            .environment(\.openRoute, RouteOpener(open: { path.append($0) },
                                                 back: { if !path.isEmpty { path.removeLast() } }))
    }
}

/// A button whose hold opens a menu: letting go of the hold doesn't press it.
struct HoldButton<Label: View>: View {
    let action: () -> Void
    @ViewBuilder var label: () -> Label

    var body: some View {
        Button {
            guard !HoldPress.consume() else { return }
            action()
        } label: { label() }
    }
}

/// A card or button that opens [route]; a title grows out of it into its details page.
struct RouteButton<Label: View>: View {
    @Environment(\.openRoute) private var openRoute
    let route: Route
    @ViewBuilder var label: () -> Label

    var body: some View {
        Button {
            guard !HoldPress.consume() else { return }
            CardExpand.shared.open(route) { openRoute(route) }
        } label: { label() }
    }
}

// MARK: - The card growing into the page, and back

/// A title's card grows into its details page and the page shrinks back onto the card (Android
/// CardExpand). It is drawn by Core Animation in a window above the app, over a still of the
/// screen, so it stays smooth while the page is being built underneath.
@MainActor
final class CardExpand {
    static let shared = CardExpand()

    /// The card a page came from, kept by the page for its way back.
    struct Origin {
        let frame: CGRect
        let picture: UIView?
    }

    private var pending: (id: String, origin: Origin)?
    private var window: UIWindow?
    private static let pageColor = UIColor(red: 0x2A / 255, green: 0x2B / 255, blue: 0x2C / 255, alpha: 1)
    private static let cardRadius: CGFloat = 20

    /// Runs [push] with the title growing out of the focused card.
    func open(_ route: Route, push: () -> Void) {
        let title: MetaPreview
        let framed: Bool
        switch route {
        case .detail(let preview): (title, framed) = (preview, true)
        case .detailEpisode(let preview, _), .detailFetch(let preview, _): (title, framed) = (preview, false)
        default: return push()
        }
        finish()
        guard !UIAccessibility.isReduceMotionEnabled, let place = FocusedCard.place(),
              let page = place.window.snapshotView(afterScreenUpdates: false),
              let stage = makeStage(place.window) else { return push() }
        pending = (title.id, Origin(frame: place.frame, picture: place.picture))

        let bounds = stage.bounds
        page.frame = bounds
        stage.addSubview(page)
        let dim = UIView(frame: bounds)
        dim.backgroundColor = Self.pageColor
        dim.alpha = 0
        stage.addSubview(dim)
        // The card stays where it was under the growing artwork, and goes last.
        let still = place.window.resizableSnapshotView(from: place.frame, afterScreenUpdates: false, withCapInsets: .zero)
        if let still {
            still.frame = place.frame
            still.layer.cornerRadius = Self.cardRadius
            still.clipsToBounds = true
            stage.addSubview(still)
        }
        let card = GrowingCard(screen: bounds.size, framed: framed)
        card.show(title)
        card.rest(on: place.frame)
        card.alpha = 0
        stage.addSubview(card)

        withoutAnimation(push)

        UIView.animate(withDuration: 0.3, delay: 0, options: .curveEaseOut) { dim.alpha = 1 }
        UIView.animate(withDuration: 0.16, delay: 0, options: .curveLinear) { card.alpha = 1 }
        UIView.animate(withDuration: 0.12, delay: 0.42, options: .curveLinear) { still?.alpha = 0 }
        let grow = UIViewPropertyAnimator(duration: 0, timingParameters: UISpringTimingParameters(
            mass: 1, stiffness: 150, damping: 30, initialVelocity: .zero))
        grow.addAnimations { card.fill() }
        grow.startAnimation()
        fadeOut(stage, after: 0.66, duration: 0.2)
    }

    /// The card the page for [id] just grew out of, if it did.
    func takeOrigin(of id: String) -> Origin? {
        defer { pending = nil }
        return pending?.id == id ? pending?.origin : nil
    }

    /// Runs [pop] with the page shrinking back onto its card.
    func close(_ title: MetaPreview, artwork: String?, framed: Bool, to origin: Origin?, pop: () -> Void) {
        finish()
        let key = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows).first(where: \.isKeyWindow)
        guard let origin, !UIAccessibility.isReduceMotionEnabled, let key,
              let page = key.snapshotView(afterScreenUpdates: false),
              let stage = makeStage(key) else { return pop() }
        let bounds = stage.bounds
        let dim = UIView(frame: bounds)
        dim.backgroundColor = Self.pageColor
        stage.addSubview(dim)
        let card = GrowingCard(screen: bounds.size, framed: framed)
        card.show(title, artwork: artwork)
        card.fill()
        // It lands as the card it came from.
        if let picture = origin.picture {
            picture.frame = card.bounds
            picture.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            picture.alpha = 0
            card.addSubview(picture)
        }
        stage.addSubview(card)
        page.frame = bounds
        stage.addSubview(page)

        withoutAnimation(pop)

        // The screen underneath is rebuilt first; the page gives way to its bare artwork meanwhile.
        let wait = 0.12
        UIView.animate(withDuration: 0.14, delay: 0, options: .curveLinear) { page.alpha = 0 }
        UIView.animate(withDuration: 0.3, delay: wait, options: .curveEaseIn) { dim.alpha = 0 }
        UIView.animate(withDuration: 0.16, delay: wait + 0.16, options: .curveLinear) { origin.picture?.alpha = 1 }
        let shrink = UIViewPropertyAnimator(duration: 0, timingParameters: UISpringTimingParameters(
            mass: 1, stiffness: 150, damping: 21, initialVelocity: .zero))
        shrink.addAnimations { card.rest(on: origin.frame) }
        shrink.startAnimation(afterDelay: wait)
        fadeOut(stage, after: wait + 0.52, duration: 0.14)
    }

    private func makeStage(_ over: UIWindow) -> UIView? {
        guard let scene = over.windowScene else { return nil }
        // Its own window, which never takes focus: the page beneath gets it as usual.
        let window = UIWindow(windowScene: scene)
        window.frame = over.frame
        window.windowLevel = .normal + 1
        window.backgroundColor = .clear
        window.isUserInteractionEnabled = false
        let root = UIViewController()
        root.view.backgroundColor = .clear
        window.rootViewController = root
        window.isHidden = false
        root.view.frame = window.bounds
        self.window = window
        return root.view
    }

    private func fadeOut(_ stage: UIView, after delay: Double, duration: Double) {
        let ending = window
        UIView.animate(withDuration: duration, delay: delay, options: .curveLinear) { stage.alpha = 0 } completion: { [weak self] _ in
            ending?.isHidden = true
            if self?.window === ending { self?.window = nil }
        }
    }

    private func finish() {
        window?.isHidden = true
        window = nil
    }

    private func withoutAnimation(_ change: () -> Void) {
        var still = Transaction()
        still.disablesAnimations = true
        withTransaction(still, change)
    }
}

/// The title's artwork in a rounded card, cropped around its middle while the card changes shape,
/// so it is never stretched and ends exactly as the page draws it.
private final class GrowingCard: UIView {
    private let art = UIImageView()
    private let shade = CAGradientLayer()
    private let screen: CGSize
    private let full: CGRect
    private let fullRadius: CGFloat

    init(screen: CGSize, framed: Bool) {
        self.screen = screen
        full = framed
            ? CGRect(x: DetailFrame.side, y: DetailFrame.top, width: screen.width - DetailFrame.side * 2,
                     height: screen.height - DetailFrame.top + DetailFrame.radius)
            : CGRect(origin: .zero, size: screen)
        fullRadius = framed ? DetailFrame.radius : 0
        super.init(frame: full)
        clipsToBounds = true
        layer.cornerCurve = .continuous
        art.bounds = CGRect(origin: .zero, size: screen)
        art.contentMode = .scaleAspectFill
        art.clipsToBounds = true
        art.layer.addSublayer(shade)
        shade.frame = art.bounds
        shade.startPoint = CGPoint(x: 1, y: 0)
        shade.endPoint = CGPoint(x: 0, y: 1)
        addSubview(art)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    /// The artwork when it is already loaded; until then a gradient in the card's colour.
    func show(_ title: MetaPreview, artwork: String? = nil) {
        let (light, dark) = CardTint.ends(title)
        shade.colors = [light.cgColor, dark.cgColor]
        guard let url = artwork ?? title.backdropUrl else { return }
        if let ready = ImageLoader.shared.cached(url) {
            place(ready)
            return
        }
        Task { @MainActor [weak self] in
            guard let image = await ImageLoader.shared.load(url), let self, self.window != nil else { return }
            UIView.transition(with: self.art, duration: 0.2, options: .transitionCrossDissolve) { self.place(image) }
        }
    }

    private func place(_ image: UIImage) {
        art.image = image
        shade.isHidden = true
    }

    /// The size of the details page's own card.
    func fill() {
        bounds = CGRect(origin: .zero, size: full.size)
        center = CGPoint(x: full.midX, y: full.midY)
        layer.cornerRadius = fullRadius
        art.transform = .identity
        art.center = CGPoint(x: screen.width / 2 - full.minX, y: screen.height / 2 - full.minY)
    }

    func rest(on card: CGRect) {
        bounds = CGRect(origin: .zero, size: card.size)
        center = CGPoint(x: card.midX, y: card.midY)
        layer.cornerRadius = 20
        let scale = max(card.width / screen.width, card.height / screen.height)
        art.transform = CGAffineTransform(scaleX: scale, y: scale)
        art.center = CGPoint(x: card.width / 2, y: card.height / 2)
    }
}

/// The gradient a title's artwork appears over, in its poster's colour.
@MainActor
enum CardTint {
    private static var known: [String: UIColor] = [:]

    private static func colour(_ title: MetaPreview) -> UIColor? {
        if let colour = known[title.id] { return colour }
        let loader = ImageLoader.shared
        let small = [title.poster, title.landscapeArtwork].compactMap { $0 }
            .compactMap { loader.cached($0, maxPixel: ImageLoader.cardSize) ?? loader.cached($0, maxPixel: ImageLoader.wideCardSize) }
            .first
        guard let colour = small?.averageColor else { return nil }
        known[title.id] = colour
        return colour
    }

    /// Lighter at the top right, darker at the bottom left.
    static func ends(_ title: MetaPreview) -> (UIColor, UIColor) {
        var (r, g, b): (CGFloat, CGFloat, CGFloat) = (0.165, 0.169, 0.173)
        colour(title)?.getRed(&r, green: &g, blue: &b, alpha: nil)
        func mix(_ to: CGFloat, _ part: CGFloat) -> UIColor {
            UIColor(red: r + (to - r) * part, green: g + (to - g) * part, blue: b + (to - b) * part, alpha: 1)
        }
        return (mix(1, 0.14), mix(0, 0.6))
    }

    static func gradient(_ title: MetaPreview) -> LinearGradient {
        let (light, dark) = ends(title)
        return LinearGradient(colors: [Color(uiColor: light), Color(uiColor: dark)], startPoint: .topTrailing, endPoint: .bottomLeading)
    }
}

// MARK: - The page before anything is known

/// The shapes of the title, facts, synopsis and buttons under a light that sweeps across them,
/// while a title's details load (Android's placeholder card).
struct DetailPlaceholder: View {
    let isFramed: Bool
    @State private var sweep = false

    var body: some View {
        GeometryReader { geo in
            let band = geo.size.width * 0.35
            ZStack(alignment: .leading) {
                Color.white.opacity(0.1)
                LinearGradient(colors: [.clear, .white.opacity(0.22), .clear],
                               startPoint: UnitPoint(x: 0, y: 0.4), endPoint: UnitPoint(x: 1, y: 0.6))
                    .frame(width: band)
                    .offset(x: sweep ? geo.size.width : -band)
            }
            .mask { PlaceholderBlocks(isFramed: isFramed) }
            .onAppear {
                withAnimation(.linear(duration: 1.4).repeatForever(autoreverses: false)) { sweep = true }
            }
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityLabel("Loading")
    }
}

private struct PlaceholderBlocks: Shape {
    let isFramed: Bool

    func path(in rect: CGRect) -> Path {
        let side = isFramed ? DetailFrame.side : 0
        let top = isFramed ? DetailFrame.top : 0
        let w = rect.width - side * 2
        let h = rect.height - top
        var path = Path()
        func block(_ x: CGFloat, _ y: CGFloat, _ width: CGFloat, _ height: CGFloat, pill: Bool = true) {
            let r = CGRect(x: side + x * w, y: top + y * h, width: width * w, height: height * h)
            path.addRoundedRect(in: r, cornerSize: pill ? CGSize(width: r.height / 2, height: r.height / 2) : CGSize(width: 8, height: 8))
        }
        let left: CGFloat = 0.055
        block(left, 0.40, 0.24, 0.075, pill: false) // title
        block(left, 0.52, 0.22, 0.028) // kind and genres
        block(left, 0.57, 0.32, 0.03) // ratings
        block(left, 0.635, 0.09, 0.03) // tagline
        block(left, 0.685, 0.46, 0.026) // overview
        block(left, 0.725, 0.40, 0.026)
        block(left, 0.775, 0.17, 0.026) // date and runtime
        block(left, 0.84, 0.115, 0.06) // play
        block(left + 0.13, 0.84, 0.085, 0.06) // trailer
        let dot = 0.06 * h / w
        for i in 0..<3 { block(left + 0.23 + CGFloat(i) * (dot + 0.012), 0.84, dot, 0.06) } // round buttons
        block(0.74, 0.83, 0.2, 0.026) // cast
        block(0.74, 0.87, 0.15, 0.026)
        return path
    }
}
