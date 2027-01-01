import AVFoundation
import SwiftUI
import NuvioShared

/// The row or grid a title is opened from, noted as its cards take focus, so Left and Right on
/// the details page move through it (Android CinemaShelf). Held in memory only; a title opened
/// another way has no neighbours.
@MainActor
enum TitleShelf {
    private(set) static var titles: [MetaPreview] = []

    static func note(_ items: [MetaPreview]) { titles = items }

    /// The row holding [title], each title once; empty when it came from somewhere else.
    static func holding(_ title: MetaPreview, core: NuvioCore) -> [MetaPreview] {
        var seen = Set<String>()
        let row = titles.filter { !core.mediaServers.isCollection(preview: $0) && seen.insert($0.id).inserted }
        return row.count > 1 && seen.contains(title.id) ? row : []
    }
}

/// Measurements of the page while it is a card (Android's dp are two points here).
enum DetailFrame {
    static let side: CGFloat = 120
    static let top: CGFloat = 40
    static let radius: CGFloat = 36
    /// From one card's middle to the next one's.
    static let pitch: CGFloat = 1720
    /// How far the text moves in with the card's edge.
    static let textInset: CGFloat = 80
    static let widen = Motion.page

    /// The page's card on a screen of [size].
    static func card(in size: CGSize) -> CGRect {
        CGRect(x: side, y: top, width: size.width - side * 2, height: size.height - top)
    }

    static let slide = Animation.timingCurve(0.16, 1, 0.3, 1, duration: 0.55)
}

/// A title's details. It opens as a card with its neighbours from the same row showing at the
/// screen's edges: Left and Right slide to them, Down opens the card out to the whole screen,
/// Select plays (Android's Cinema details page).
struct DetailView: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.openRoute) private var openRoute
    @Environment(\.dismiss) private var dismiss
    let preview: MetaPreview
    /// Continue Watching: open on this episode (its season, its card focused on the lower screen).
    var initialEpisode: EpisodeTarget? = nil
    /// The hold menu's Play: on to the sources once the title is known.
    var playsOnLoad = false
    /// Continue Watching: looks for the episode's streams on this page, then opens them.
    var fetchesOnLoad = false

    /// The title slid to, nil on the one that was opened.
    @State private var current: MetaPreview?
    @State private var shelf: [MetaPreview] = []
    @State private var hasShelf = false
    /// Opened out to the whole screen.
    @State private var isWide = false
    /// How far a neighbour has slid in: -1 previous, 1 next.
    @State private var paging: CGFloat = 0
    @State private var isPaging = false
    /// The card this page grew out of, for its way back.
    @State private var origin: CardExpand.Origin?
    /// The loaded title's own artwork, once known.
    @State private var artwork: String?
    /// Its trailer, while that shows in place of the artwork.
    @State private var trailer: AVPlayer?

    private var shown: MetaPreview { current ?? preview }
    /// Straight to an episode: no card.
    private var opensFramed: Bool { initialEpisode == nil && !fetchesOnLoad }
    private var isFramed: Bool { opensFramed && !isWide }

    var body: some View {
        ZStack {
            BlurredBackdrop(url: artwork ?? shown.backdropUrl)
            Color.black.opacity(0.35).ignoresSafeArea()
            cards
            DetailPage(preview: shown,
                       initialEpisode: current == nil ? initialEpisode : nil,
                       isFramed: isFramed,
                       artwork: $artwork,
                       trailerPicture: $trailer,
                       onWiden: { withAnimation(DetailFrame.widen) { isWide = true } },
                       onNarrow: opensFramed ? { withAnimation(DetailFrame.widen) { isWide = false } } : nil,
                       onPage: { slide($0) },
                       onClose: close,
                       playsOnLoad: playsOnLoad && current == nil,
                       fetchesOnLoad: fetchesOnLoad && current == nil)
                .id(shown.id)
                .offset(x: -paging * DetailFrame.pitch)
                .opacity(1 - min(1, abs(paging) * 1.6))
        }
        // Full-screen details: the tab bar (Home / Search / … / Settings) is hidden here and
        // comes back on Menu.
        .toolbar(.hidden, for: .tabBar)
        .onAppear {
            guard !hasShelf else { return }
            hasShelf = true
            origin = CardExpand.shared.takeOrigin(of: preview.id)
            if opensFramed { shelf = TitleShelf.holding(preview, core: app.core) }
        }
    }

    /// Back into the card the page came out of, also from a title slid to.
    private func close() {
        let leave: () -> Void = { if let back = openRoute.back { back() } else { dismiss() } }
        CardExpand.shared.close(shown, artwork: artwork, framed: isFramed, to: origin, pop: leave)
    }

    /// The title [step] places along the row; it goes round at the ends when there are more than two.
    private func neighbour(_ step: Int) -> MetaPreview? {
        guard let index = shelf.firstIndex(where: { $0.id == shown.id }) else { return nil }
        let target = index + step
        if shelf.indices.contains(target) { return shelf[target] }
        return shelf.count > 2 ? shelf[(target + shelf.count) % shelf.count] : nil
    }

    private func slide(_ step: Int) {
        guard isFramed, !isPaging, let title = neighbour(step) else { return }
        isPaging = true
        withAnimation(DetailFrame.slide) {
            paging = CGFloat(step)
        } completion: {
            // The neighbour's card is in the middle now: it becomes the page, nothing moves.
            var still = Transaction()
            still.disablesAnimations = true
            withTransaction(still) {
                current = title
                artwork = nil
                trailer = nil
                paging = 0
                isPaging = false
            }
        }
    }

    private struct Card: Identifiable {
        let title: MetaPreview
        let step: Int
        var id: String { title.id }
    }

    /// The page's artwork between its neighbours'. A card keeps its identity as it slides into
    /// the middle, so its picture is never loaded again.
    private var cards: some View {
        let shownCards = [-1, 0, 1].compactMap { step -> Card? in
            step == 0 ? Card(title: shown, step: 0) : neighbour(step).map { Card(title: $0, step: step) }
        }
        return GeometryReader { geo in
            ZStack {
                ForEach(shownCards) { card in
                    artworkCard(card, size: geo.size)
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    private func artworkCard(_ card: Card, size: CGSize) -> some View {
        let step = CGFloat(card.step)
        let shape = DetailFrameShape(rest: isFramed ? 1 : 0)
        // Once wide, the neighbours are well off the screen.
        let pitch = isFramed ? DetailFrame.pitch : DetailFrame.pitch + 400
        let arrived = card.step == 0 ? 1 : min(1, max(0, paging * step))
        return ZStack {
            CardTint.gradient(card.title)
            RemoteImage(url: card.title.backdropUrl, placeholder: false)
                .frame(width: size.width, height: size.height)
                .clipped()
            if card.step == 0, let artwork, artwork != card.title.backdropUrl {
                RemoteImage(url: artwork)
                    .frame(width: size.width, height: size.height)
                    .clipped()
                    .transition(.opacity)
            }
            if card.step == 0, let trailer {
                PlayerLayerView(player: trailer)
                    .frame(width: size.width, height: size.height)
                    .clipped()
                    .transition(.opacity)
            }
        }
        .frame(width: size.width, height: size.height)
        // The picture moves inside its card at under half the card's own speed.
        .offset(x: (paging - step) * DetailFrame.pitch * 0.4375)
        .overlay { DetailShade() }
        .overlay { Color.black.opacity(0.6 * (1 - arrived)) }
        .clipShape(shape)
        .overlay { shape.stroke(Color.white.opacity(isFramed ? 0.28 : 0), lineWidth: 2) }
        .offset(x: step * pitch - paging * DetailFrame.pitch)
        .zIndex(card.step == 0 ? 1 : 0)
    }
}

/// A rounded card that opens out to the whole screen. Its lower corners are always off screen.
private struct DetailFrameShape: Shape {
    /// 1: a card. 0: the whole screen.
    var rest: CGFloat

    var animatableData: CGFloat {
        get { rest }
        set { rest = newValue }
    }

    func path(in rect: CGRect) -> Path {
        let side = DetailFrame.side * rest
        let top = DetailFrame.top * rest
        let radius = DetailFrame.radius * rest
        let card = CGRect(x: rect.minX + side, y: rect.minY + top,
                          width: rect.width - side * 2, height: rect.height - top + radius + 4)
        return Path(roundedRect: card, cornerRadius: radius, style: .continuous)
    }
}

/// The shade text sits on: darkest at the bottom left.
private struct DetailShade: View {
    var body: some View {
        ZStack {
            LinearGradient(
                stops: [
                    .init(color: .black.opacity(0.7), location: 0),
                    .init(color: .black.opacity(0.35), location: 0.4),
                    .init(color: .clear, location: 0.72)
                ],
                startPoint: .bottomLeading, endPoint: .topTrailing
            )
            LinearGradient(
                stops: [
                    .init(color: .clear, location: 0.5),
                    .init(color: .black.opacity(0.6), location: 1)
                ],
                startPoint: .top, endPoint: .bottom
            )
        }
    }
}
