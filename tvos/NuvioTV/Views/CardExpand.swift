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

/// A card or button that opens [route]; the page of a title, or its streams, grows out of it.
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

// MARK: - How far along, at what moment

/// How a move runs from 0 to 1 (the Android app's openGlide, cardOpen, cardClose and page fades).
private enum Pace {
    case curve(Double, CGPoint, CGPoint)
    case spring(stiffness: Double, damping: Double)

    /// A card growing into its page: eases in, does most of the way at speed and settles without a tail.
    static let open = Pace.curve(0.44, CGPoint(x: 0.3, y: 0), CGPoint(x: 0.1, y: 1))
    static let hero = Pace.spring(stiffness: 150, damping: 30)
    static let close = Pace.spring(stiffness: 150, damping: 21)
    static let blend = Pace.curve(0.42, CGPoint(x: 0.16, y: 1), CGPoint(x: 0.3, y: 1))
    static let leave = Pace.curve(0.3, CGPoint(x: 0, y: 0), CGPoint(x: 0.58, y: 1))
    static func even(_ seconds: Double) -> Pace { .curve(seconds, CGPoint(x: 0.25, y: 0.25), CGPoint(x: 0.75, y: 0.75)) }

    /// Until it is as good as there.
    var length: Double {
        switch self {
        case .curve(let seconds, _, _): return seconds
        case .spring:
            var time = 0.1
            while time < 2, abs(1 - value(at: time)) > 0.002 || abs(1 - value(at: time + 0.05)) > 0.002 { time += 1.0 / 120 }
            return time
        }
    }

    func value(at time: Double) -> Double {
        guard time > 0 else { return 0 }
        switch self {
        case .curve(let seconds, let a, let b):
            guard time < seconds else { return 1 }
            func bezier(_ u: Double, _ p: Double, _ q: Double) -> Double {
                let v = 1 - u
                return 3 * v * v * u * p + 3 * v * u * u * q + u * u * u
            }
            var low = 0.0, high = 1.0
            for _ in 0..<24 {
                let middle = (low + high) / 2
                if bezier(middle, a.x, b.x) < time / seconds { low = middle } else { high = middle }
            }
            return bezier((low + high) / 2, a.y, b.y)
        case .spring(let stiffness, let damping):
            let half = damping / 2
            let rest = half * half - stiffness
            if rest < 0 {
                let speed = (-rest).squareRoot()
                return 1 - exp(-half * time) * (cos(speed * time) + half / speed * sin(speed * time))
            }
            let root = max(rest.squareRoot(), 0.001)
            let slow = -half + root, fast = -half - root
            return 1 - (fast * exp(slow * time) - slow * exp(fast * time)) / (fast - slow)
        }
    }
}

/// One move. Everything in it is worked out beforehand and handed to Core Animation as a whole, so
/// it stays smooth, and its parts together, while the app is busy building the page underneath.
@MainActor
private struct Course {
    let pace: Pace
    /// From the page back to the card.
    var closing = false
    let length: Double

    init(_ pace: Pace, closing: Bool = false) {
        self.pace = pace
        self.closing = closing
        length = pace.length
    }

    /// Moves [key] by what [value] says when the page is that share (0 … 1) of the way out of its card.
    func move(_ layer: CALayer, _ key: String, stays: Bool = true, _ value: (CGFloat) -> Any) {
        let steps = max(2, Int((length * 60).rounded(.up)))
        let move = CAKeyframeAnimation(keyPath: key)
        move.values = (0...steps).map { step -> Any in
            let done = step == steps ? 1 : min(1, max(0, pace.value(at: length * Double(step) / Double(steps))))
            return value(CGFloat(closing ? 1 - done : done))
        }
        move.duration = length
        move.calculationMode = .linear
        move.fillMode = .both
        move.isRemovedOnCompletion = !stays
        layer.add(move, forKey: key)
    }

    func fade(_ view: UIView, _ value: (CGFloat) -> CGFloat) {
        move(view.layer, "opacity") { NSNumber(value: Double(min(1, max(0, value($0))))) }
    }
}

private func mix(_ from: CGFloat, _ to: CGFloat, _ part: CGFloat) -> CGFloat { from + (to - from) * part }
/// 0 … 1 with soft ends.
private func soft(_ value: CGFloat) -> CGFloat {
    let share = min(1, max(0, value))
    return share * share * (3 - 2 * share)
}

// MARK: - A page growing out of what was pressed, and back

/// A title's card grows into its details page, the Play button or an episode into the streams page,
/// and each page shrinks back into what opened it (Android CardExpand and StreamExpand). Pages
/// with nothing to grow out of blend. It is drawn by Core Animation in a window above the app, over
/// a still of the screen.
@MainActor
final class CardExpand {
    static let shared = CardExpand()

    /// What a page came out of, kept by the page for its way back.
    struct Origin {
        fileprivate weak var view: UIView?
        fileprivate let frame: CGRect
        fileprivate let corner: CGFloat
        fileprivate let picture: UIView?
        fileprivate let isFocused: Bool

        /// A button keeps its label's shape as it grows; a card's picture becomes the page.
        fileprivate var isPill: Bool { corner >= frame.height * 0.4 && frame.width >= frame.height * 1.6 }

        /// Where it is by now: a row can have moved on since. Its size stays the one it had under focus.
        @MainActor
        fileprivate func rest(in screen: CGRect) -> CGRect {
            guard let view, view.window != nil else { return frame }
            let now = view.convert(view.bounds, to: nil)
            guard now.width > 2, now.height > 2, now.intersects(screen) else { return frame }
            return frame.offsetBy(dx: now.midX - frame.midX, dy: now.midY - frame.midY)
        }
    }

    private struct Stage {
        let window: UIWindow
        let view: UIView
        /// The app as it was.
        let page: UIView
        let app: UIWindow
    }

    private var pending: (id: String, origin: Origin)?
    private var window: UIWindow?
    private var waiting: [() -> Void] = []
    static let pageColor = UIColor(red: 0x2A / 255, green: 0x2B / 255, blue: 0x2C / 255, alpha: 1)

    /// The title's page or its streams page, as the key its origin is kept under.
    static func streamsKey(_ target: StreamTarget) -> String { "streams:" + target.videoId }

    // MARK: Opening

    /// Runs [push] with the page of [route] coming out of [source], else of what has focus.
    func open(_ route: Route, from source: UIView? = nil, push: () -> Void) {
        switch route {
        case .detail(let title), .detailPlay(let title):
            grow(title.id, .artwork(title, nil), framed: true, from: source, push: push)
        case .detailEpisode(let title, _), .detailFetch(let title, _):
            grow(title.id, .artwork(title, nil), framed: false, from: source, push: push)
        case .streams(let target):
            grow(Self.streamsKey(target), .streams(target.meta.backdropUrl), framed: false, from: source, push: push)
        default:
            step(push)
        }
    }

    private func grow(_ id: String, _ look: MovingPage.Look, framed: Bool, from source: UIView?, push: () -> Void) {
        finish()
        pending = nil
        let place = FocusedCard.place(of: source)
        guard let stage = makeStage(place?.window ?? Self.keyWindow) else { return push() }
        let screen = stage.view.bounds
        let isStreams: Bool
        if case .streams = look { isStreams = true } else { isStreams = false }
        let full = framed ? DetailFrame.card(in: screen.size) : screen
        let moving = MovingPage(screen: screen.size, card: full, corner: framed ? DetailFrame.radius : 0)
        moving.show(look)
        stage.view.addSubview(stage.page)

        guard let place else {
            // Nothing it could come out of: it comes up over the page before.
            stage.view.addSubview(moving)
            withoutAnimation(push)
            let course = Course(.blend)
            moving.run(course, Fit(screen: screen.size, card: screen.insetBy(dx: screen.width * 0.02, dy: screen.height * 0.02),
                                   corner: 0, full: screen, fullCorner: 0)) { $0 }
            end(stage, at: course.length, fading: 0.2)
            return
        }

        let isHero = place.frame.width >= screen.width * 0.9 && place.frame.height >= screen.height * 0.5
        let origin = Origin(view: place.view, frame: place.frame, corner: isHero ? 0 : place.corner,
                            picture: place.picture, isFocused: place.isFocused)
        pending = (id, origin)
        let dim = UIView(frame: screen)
        dim.backgroundColor = Self.pageColor
        stage.view.addSubview(dim)
        var still: UIView?
        if isStreams {
            moving.wear(origin)
        } else if !isHero, let card = place.window.resizableSnapshotView(from: place.frame, afterScreenUpdates: false, withCapInsets: .zero) {
            // The card stays where it was under the growing artwork, and goes last.
            card.frame = place.frame
            card.layer.cornerRadius = place.corner
            card.clipsToBounds = true
            stage.view.addSubview(card)
            still = card
        }
        stage.view.addSubview(moving)

        withoutAnimation(push)

        let course = Course(isHero && !isStreams ? .hero : .open)
        course.fade(dim, Self.pageColour)
        if let still { course.fade(still) { 5 - 5 * $0 } }
        moving.run(course, Fit(screen: screen.size, card: place.frame, corner: origin.corner,
                               full: full, fullCorner: framed ? DetailFrame.radius : 0)) { t in
            // With its picture on it the page is the button from the start.
            isStreams ? t / MovingPage.landed : t * (isHero ? 5 : 2)
        }
        end(stage, at: isHero && !isStreams ? 0.64 : course.length, fading: isStreams ? 0.12 : 0.2)
    }

    /// How solid the page colour is behind a card that is [t] of the way to its page.
    private nonisolated static func pageColour(_ t: CGFloat) -> CGFloat { t * 1.2 }

    /// What the page kept under [id] just grew out of, if it did.
    func takeOrigin(of id: String) -> Origin? {
        defer { if pending?.id == id { pending = nil } }
        return pending?.id == id ? pending?.origin : nil
    }

    // MARK: Going back

    /// Runs [pop] with a title's page shrinking back into what it came out of.
    func close(_ title: MetaPreview, artwork: String?, framed: Bool, to origin: Origin?, pop: () -> Void) {
        shrink(.artwork(title, artwork), framed: framed, to: origin, pop: pop)
    }

    /// The same for the streams page.
    func closeStreams(to origin: Origin?, pop: () -> Void) {
        shrink(nil, framed: false, to: origin, pop: pop)
    }

    private func shrink(_ look: MovingPage.Look?, framed: Bool, to origin: Origin?, pop: () -> Void) {
        finish()
        guard let stage = makeStage(Self.keyWindow) else { return pop() }
        stage.view.addSubview(stage.page)
        withoutAnimation(pop)
        guard let origin else {
            let course = Course(.leave)
            course.fade(stage.page) { 1 - $0 }
            course.move(stage.page.layer, "transform.scale") { NSNumber(value: Double(1 - 0.04 * $0)) }
            settle(stage.app, from: 1.03)
            end(stage, at: course.length, fading: 0)
            return
        }
        // The page underneath is rebuilt first; then it is known where the card is.
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { [weak self] in
            guard let self, self.window === stage.window else { return }
            let screen = stage.view.bounds
            let dim = UIView(frame: screen)
            dim.backgroundColor = Self.pageColor
            let full = framed ? DetailFrame.card(in: screen.size) : screen
            let moving = MovingPage(screen: screen.size, card: full, corner: framed ? DetailFrame.radius : 0)
            if let look { moving.show(look) }
            moving.cover(with: stage.page)
            moving.wear(origin)
            stage.view.addSubview(dim)
            stage.view.addSubview(moving)

            let course = Course(.close, closing: true)
            course.fade(dim, Self.pageColour)
            // A title's page gives way to its bare artwork as it sets off.
            if look != nil { course.fade(stage.page) { 1 - (0.95 - $0) / 0.15 } }
            moving.run(course, Fit(screen: screen.size, card: origin.rest(in: screen), corner: origin.corner,
                                   full: full, fullCorner: framed ? DetailFrame.radius : 0, tucks: framed),
                       face: look == nil ? (gone: 0.45, whole: 0.08) : (gone: 0.6, whole: 0.1)) { $0 / MovingPage.landed }
            self.end(stage, at: course.length, fading: 0)
        }
    }

    // MARK: Everything else

    /// Pages that are no title's fade through the page colour: the old one leaves quickly, the new
    /// one settles in.
    func step(_ change: () -> Void) {
        finish()
        guard let stage = makeStage(Self.keyWindow) else { return change() }
        let cover = UIView(frame: stage.view.bounds)
        cover.backgroundColor = Self.pageColor
        stage.view.addSubview(cover)
        stage.view.addSubview(stage.page)
        withoutAnimation(change)
        let course = Course(.even(0.36))
        course.fade(stage.page) { 1 - $0 * 0.36 / 0.15 }
        course.fade(cover) { 1 - ($0 * 0.36 - 0.06) / 0.3 }
        settle(stage.app, from: 0.98)
        end(stage, at: course.length, fading: 0)
    }

    /// The player comes and goes with a plain fade.
    func fade(_ change: () -> Void) {
        finish()
        guard let stage = makeStage(Self.keyWindow) else { return change() }
        stage.view.addSubview(stage.page)
        withoutAnimation(change)
        let course = Course(.even(0.3))
        course.fade(stage.page) { 1 - $0 }
        end(stage, at: course.length, fading: 0)
    }

    /// Runs [action] once nothing is moving. Dropped when something else is opened or closed first.
    func afterMotion(_ action: @escaping () -> Void) {
        if window == nil { action() } else { waiting.append(action) }
    }

    /// The page underneath comes to rest from a slightly other size.
    private func settle(_ app: UIWindow, from scale: CGFloat) {
        guard let layer = app.rootViewController?.view.layer else { return }
        Course(.blend).move(layer, "transform.scale", stays: false) { NSNumber(value: Double(mix(scale, 1, $0))) }
    }

    private static var keyWindow: UIWindow? {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows).first(where: \.isKeyWindow)
    }

    private func makeStage(_ over: UIWindow?) -> Stage? {
        guard !UIAccessibility.isReduceMotionEnabled, let over, let scene = over.windowScene,
              let page = over.snapshotView(afterScreenUpdates: false) else { return nil }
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
        page.frame = root.view.bounds
        self.window = window
        return Stage(window: window, view: root.view, page: page, app: over)
    }

    /// Takes the stage away [fading] seconds after [time].
    private func end(_ stage: Stage, at time: Double, fading: Double) {
        let total = time + max(fading, 0.02)
        let fade = CAKeyframeAnimation(keyPath: "opacity")
        fade.values = [1, 1, fading > 0 ? 0 : 1]
        fade.keyTimes = [0, NSNumber(value: time / total), 1]
        fade.duration = total
        fade.fillMode = .both
        fade.isRemovedOnCompletion = false
        let window = stage.window
        CATransaction.begin()
        CATransaction.setCompletionBlock { [weak self] in
            MainActor.assumeIsolated {
                window.isHidden = true
                guard let self, self.window === window else { return }
                self.window = nil
                let actions = self.waiting
                self.waiting = []
                actions.forEach { $0() }
            }
        }
        stage.view.layer.add(fade, forKey: "stage")
        CATransaction.commit()
    }

    private func finish() {
        waiting = []
        window?.isHidden = true
        window = nil
    }

    private func withoutAnimation(_ change: () -> Void) {
        var still = Transaction()
        still.disablesAnimations = true
        withTransaction(still, change)
    }
}

/// How the page is drawn when it is a share of the way out of its card: scaled, and cropped to the
/// card's shape, so nothing is ever stretched (Android CardFit).
private struct Fit {
    struct Place {
        /// On the screen.
        let rect: CGRect
        let corner: CGFloat
        /// Of the page inside [rect].
        let scale: CGFloat
        let middle: CGPoint
    }

    let screen: CGSize
    let card: CGRect
    let corner: CGFloat
    /// The page's own card, or the whole screen.
    let full: CGRect
    let fullCorner: CGFloat
    /// The titles either side show at first, and are tucked in before the page becomes the card.
    var tucks = false

    func at(_ t: CGFloat) -> Place {
        let scale = max(mix(card.width / full.width, 1, t), mix(card.height / full.height, 1, t))
        var rect = CGRect(x: mix(card.minX, full.minX, t), y: mix(card.minY, full.minY, t),
                          width: mix(card.width, full.width, t), height: mix(card.height, full.height, t))
        let middle = CGPoint(x: rect.midX + scale * (screen.width / 2 - full.midX),
                             y: rect.midY + scale * (screen.height / 2 - full.midY))
        // At the very end the lower corners slide off the bottom edge.
        rect.size.height += fullCorner * soft((t - 0.9) * 10)
        let mask = tucks ? 1 - soft((t - 0.8) * 5) : 1
        if mask < 1 {
            let whole = CGRect(x: middle.x - scale * screen.width / 2, y: middle.y - scale * screen.height / 2,
                               width: scale * screen.width, height: scale * screen.height)
            rect = CGRect(x: mix(whole.minX, rect.minX, mask), y: mix(whole.minY, rect.minY, mask),
                          width: mix(whole.width, rect.width, mask), height: mix(whole.height, rect.height, mask))
        }
        return Place(rect: rect, corner: mix(corner, fullCorner, t) * mask, scale: scale,
                     middle: CGPoint(x: middle.x - rect.minX, y: middle.y - rect.minY))
    }
}

/// The page on its way: its picture at full size, scaled and cropped, and over it what it comes out of.
private final class MovingPage: UIView {
    enum Look {
        /// A title's artwork: the given one, else its own.
        case artwork(MetaPreview, String?)
        /// The blurred artwork behind the streams.
        case streams(String?)
    }

    /// Below this it has landed, and uncovers the real card.
    static let landed: CGFloat = 0.015

    private let content = UIView()
    /// The artwork keeps to the page's own card.
    private let frameView = UIView()
    private let art = UIImageView()
    private let shade = CAGradientLayer()
    private let plate = UIView()
    private var face: UIView?
    private var faceSize = CGSize.zero
    private var facePill = false

    init(screen: CGSize, card: CGRect, corner: CGFloat) {
        super.init(frame: CGRect(origin: .zero, size: screen))
        clipsToBounds = true
        layer.cornerCurve = .continuous
        content.frame = bounds
        addSubview(content)
        frameView.frame = CGRect(x: card.minX, y: card.minY, width: card.width, height: card.height + corner)
        frameView.clipsToBounds = true
        frameView.layer.cornerRadius = corner
        frameView.layer.cornerCurve = .continuous
        art.frame = bounds.offsetBy(dx: -card.minX, dy: -card.minY)
        shade.frame = art.frame
        art.contentMode = .scaleAspectFill
        art.clipsToBounds = true
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    func show(_ look: Look) {
        content.backgroundColor = CardExpand.pageColor
        content.addSubview(frameView)
        frameView.addSubview(art)
        switch look {
        case .artwork(let title, let artwork):
            // A gradient in the card's colour until the artwork is there.
            let (light, dark) = CardTint.ends(title)
            shade.colors = [light.cgColor, dark.cgColor]
            shade.startPoint = CGPoint(x: 1, y: 0)
            shade.endPoint = CGPoint(x: 0, y: 1)
            frameView.layer.insertSublayer(shade, below: art.layer)
            guard let url = artwork ?? title.backdropUrl else { return }
            place(ImageLoader.shared.cached(url)) { await ImageLoader.shared.load(url) }
        case .streams(let url):
            shade.colors = StreamsBackdrop.shade.map { UIColor.black.withAlphaComponent($0.alpha).cgColor }
            shade.locations = StreamsBackdrop.shade.map { NSNumber(value: Double($0.place)) }
            shade.startPoint = CGPoint(x: 0, y: 0.5)
            shade.endPoint = CGPoint(x: 1, y: 0.5)
            frameView.layer.addSublayer(shade)
            guard let url else { return }
            place(StreamsBackdrop.ready(url)) { await StreamsBackdrop.load(url) }
        }
    }

    private func place(_ ready: UIImage?, load: @escaping @MainActor () async -> UIImage?) {
        if let ready {
            art.image = ready
            return
        }
        Task { @MainActor [weak self] in
            guard let image = await load(), let self, self.window != nil else { return }
            UIView.transition(with: self.art, duration: 0.2, options: .transitionCrossDissolve) { self.art.image = image }
        }
    }

    /// The page itself, as it was on screen.
    func cover(with page: UIView) {
        page.frame = bounds
        content.addSubview(page)
    }

    /// What was pressed: the page starts and ends as it.
    func wear(_ origin: CardExpand.Origin) {
        guard let picture = origin.picture else { return }
        let size = origin.frame.size
        facePill = origin.isPill
        faceSize = size
        let holder = UIView(frame: CGRect(origin: .zero, size: size))
        picture.frame = holder.bounds
        holder.addSubview(picture)
        if facePill {
            // On the button's own colour, without the page that showed at its corners: only the label
            // is seen to stay behind.
            plate.frame = bounds
            plate.backgroundColor = origin.isFocused ? UIColor(GlassPalette.focused) : UIColor(white: 0.24, alpha: 1)
            addSubview(plate)
            let inset = size.height * 0.08
            let mask = CALayer()
            mask.frame = holder.bounds.insetBy(dx: inset, dy: inset)
            mask.backgroundColor = UIColor.black.cgColor
            mask.cornerRadius = max(0, origin.corner - inset)
            holder.layer.mask = mask
        }
        addSubview(holder)
        face = holder
    }

    /// [face]: between these it turns into what it is wearing. [alpha]: of the whole.
    func run(_ course: Course, _ fit: Fit, face turn: (gone: CGFloat, whole: CGFloat) = (gone: 0.45, whole: 0.08),
             alpha: (CGFloat) -> CGFloat) {
        course.fade(self, alpha)
        course.move(layer, "bounds") { NSValue(cgRect: CGRect(origin: .zero, size: fit.at($0).rect.size)) }
        course.move(layer, "position") { t in
            let rect = fit.at(t).rect
            return NSValue(cgPoint: CGPoint(x: rect.midX, y: rect.midY))
        }
        course.move(layer, "cornerRadius") { NSNumber(value: Double(fit.at($0).corner)) }
        course.move(content.layer, "position") { NSValue(cgPoint: fit.at($0).middle) }
        course.move(content.layer, "transform.scale") { NSNumber(value: Double(fit.at($0).scale)) }
        guard let face else { return }
        for view in [plate, face] where view.superview != nil {
            course.fade(view) { soft((turn.gone - $0) / (turn.gone - turn.whole)) }
            course.move(view.layer, "position") { t in
                let size = fit.at(t).rect.size
                return NSValue(cgPoint: CGPoint(x: size.width / 2, y: size.height / 2))
            }
        }
        let size = faceSize
        let keepsShape = facePill
        course.move(face.layer, "transform") { t in
            let rect = fit.at(t).rect
            let x = rect.width / max(1, size.width)
            return NSValue(caTransform3D: CATransform3DMakeScale(x, keepsShape ? x : rect.height / max(1, size.height), 1))
        }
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
