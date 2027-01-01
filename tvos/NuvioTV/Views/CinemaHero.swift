import SwiftUI
import NuvioShared

@MainActor
final class CinemaHeroModel: ObservableObject {
    @Published private(set) var items: [MetaPreview] = []
    @Published private(set) var index = 0
    /// The side the next picture comes from: 1 right, -1 left.
    private(set) var side: CGFloat = 1

    var current: MetaPreview? { items.indices.contains(index) ? items[index] : items.first }

    /// The titles change while rows load; the one on screen stays.
    func set(_ next: [MetaPreview]) {
        guard next.map(\.id) != items.map(\.id) else { return }
        let shown = current?.id
        items = next
        index = next.firstIndex { $0.id == shown } ?? 0
    }

    func step(_ delta: Int) {
        guard items.count > 1 else { return }
        side = delta > 0 ? 1 : -1
        withAnimation(.easeOut(duration: 0.28)) { index = (index + delta + items.count) % items.count }
    }
}

/// The full-screen carousel at the top of the Cinema home: Play, Library, Details and Next under
/// the title. Right on the last button and Left on the first page through the titles.
struct CinemaHero: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.openRoute) private var openRoute
    @Environment(\.cinemaFocus) private var pageFocus
    @StateObject private var model = CinemaHeroModel()
    @State private var trailerShowing = false
    /// The words step aside while a trailer plays and Play has focus.
    @State private var wordsHidden = false
    @State private var buttonsHidden = false
    @FocusState private var focus: HeroButton?
    let items: [MetaPreview]

    static let key = "cinema.hero"
    /// The first row shows below it.
    private static let height: CGFloat = 910

    private enum HeroButton: Hashable { case play, library, details, next }

    var body: some View {
        ZStack(alignment: .bottom) {
            if let item = model.current {
                words(item)
                dots
            }
        }
        .frame(maxWidth: .infinity)
        .frame(height: Self.height)
        // Fully clear views can't hold focus.
        .opacity(wordsHidden ? 0.02 : 1)
        // Leaves with the picture, which moves a little faster than the rows.
        .visualEffect { content, proxy in
            content.offset(y: max(-120, min(0, proxy.frame(in: .scrollView).minY * 0.22)))
        }
        .background(alignment: .top) { picture }
        .focusSection()
        .onAppear { model.set(items) }
        .onChange(of: items.map(\.id)) { _, _ in model.set(items) }
        .onChange(of: focus) { _, now in
            guard now != nil else { return }
            TitleShelf.note(model.items)
            pageFocus.moved(to: Self.key, height: Self.height)
        }
        .task(id: "\(model.current?.id ?? "")|\(focus != nil)|\(trailerShowing)") {
            guard focus != nil, !trailerShowing else { return }
            try? await Task.sleep(nanoseconds: 10_000_000_000)
            if !Task.isCancelled { model.step(1) }
        }
        .task(id: trailerShowing && focus == .play) {
            if trailerShowing && focus == .play {
                try? await Task.sleep(nanoseconds: 3_000_000_000)
                guard !Task.isCancelled else { return }
                withAnimation(Motion.playerFade) { wordsHidden = true }
            } else {
                withAnimation(Motion.playerFade) { wordsHidden = false }
            }
        }
        .task(id: model.current?.id) {
            // The buttons go out and come back with the words.
            withAnimation(.easeInOut(duration: 0.12)) { buttonsHidden = true }
            try? await Task.sleep(nanoseconds: 300_000_000)
            withAnimation(.easeInOut(duration: 0.35)) { buttonsHidden = false }
        }
    }

    private var picture: some View {
        let isFocused = focus != nil
        return ZStack {
            CinemaHeroPicture(url: model.current?.backdropUrl, side: model.side)
            HeroTrailer(item: isFocused ? model.current : nil, delay: 0.5,
                        onFinished: { model.step(1) },
                        onShowingChange: { trailerShowing = $0 })
            CinemaHeroShade().opacity(wordsHidden ? 0 : 1)
        }
        .frame(height: 1080)
        .clipped()
        // Details grow out of the whole picture.
        .background(CardAnchor(isFocused: isFocused))
        .visualEffect { content, proxy in
            content.offset(y: min(0, proxy.frame(in: .scrollView).minY) * 0.217)
        }
        .allowsHitTesting(false)
    }

    private func words(_ item: MetaPreview) -> some View {
        VStack(alignment: .leading, spacing: 33) {
            ZStack(alignment: .bottomLeading) {
                CinemaHeroWords(item: item)
                    .id(item.id)
                    .transition(.asymmetric(
                        insertion: .opacity.animation(.easeInOut(duration: 0.35).delay(0.3)),
                        removal: .opacity.animation(.easeInOut(duration: 0.12))))
            }
            HStack(spacing: 24) {
                Button { CardExpand.shared.open(.detailPlay(item)) { openRoute(.detailPlay(item)) } } label: {
                    HStack(spacing: 16) {
                        Image(systemName: "play.fill")
                        Text("Play")
                    }
                }
                .buttonStyle(CinemaHeroPill(isWide: true))
                .focused($focus, equals: .play)
                .onMoveCommand { if $0 == .left && model.index > 0 { model.step(-1) } }

                let isSaved = app.isInLibrary(item.id)
                Button { _ = app.toggleLibrary(preview: item) } label: { Image(systemName: isSaved ? "checkmark" : "plus") }
                    .buttonStyle(CinemaHeroPill())
                    .focused($focus, equals: .library)
                    .accessibilityLabel(isSaved ? "Remove from Library" : "Add to Library")

                Button { CardExpand.shared.open(.detail(item)) { openRoute(.detail(item)) } } label: { Image(systemName: "info") }
                    .buttonStyle(CinemaHeroPill())
                    .focused($focus, equals: .details)
                    .accessibilityLabel("Go to details")

                if model.items.count > 1 {
                    Button { model.step(1) } label: { Image(systemName: "chevron.right") }
                        .buttonStyle(CinemaHeroPill())
                        .focused($focus, equals: .next)
                        .onMoveCommand { if $0 == .right { model.step(1) } }
                        .accessibilityLabel("Next title")
                }
            }
            .opacity(buttonsHidden ? 0.02 : 1)
        }
        .padding(.horizontal, CinemaSize.side)
        .padding(.bottom, 103)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder
    private var dots: some View {
        if model.items.count > 1 {
            HStack(spacing: 14) {
                ForEach(0..<model.items.count, id: \.self) { i in
                    Capsule()
                        .fill(Color.white.opacity(i == model.index ? 1 : 0.35))
                        .frame(width: i == model.index ? 40 : 12, height: 12)
                }
            }
            .padding(.bottom, 32)
        }
    }
}

private struct CinemaHeroWords: View {
    let item: MetaPreview

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            if let logo = item.logo {
                RemoteImage(url: logo, contentMode: .fit)
                    .frame(width: 520, height: 170, alignment: .bottomLeading)
                    .accessibilityLabel(item.name)
            } else {
                Text(item.name).font(.system(size: 74, weight: .bold)).lineLimit(2)
            }
            Text(facts).font(.system(size: 25, weight: .medium)).lineLimit(1)
            if let description = item.description_, !description.isEmpty {
                Text(description)
                    .font(.system(size: 25))
                    .foregroundStyle(.white.opacity(0.6))
                    .lineLimit(2)
                    .frame(maxWidth: 640, alignment: .leading)
            }
        }
        .foregroundStyle(.white)
        .frame(width: 760, alignment: .leading)
    }

    private var facts: String {
        var parts = [CinemaText.kindAndGenre(item, genres: 1)]
        if let info = item.releaseInfo, let year = info.range(of: "(19|20)[0-9]{2}", options: .regularExpression) {
            parts.append(String(info[year]))
        }
        if let runtime = item.runtime, !runtime.isEmpty { parts.append(RuntimeText.pretty(runtime)) }
        if let rating = item.imdbRating, !rating.isEmpty {
            parts.append("\(item.ratingSource == "tmdb" ? "TMDB" : "IMDb") \(rating)")
        }
        return parts.joined(separator: " · ")
    }
}

/// Clear glass at rest, white and a step larger under focus.
private struct CinemaHeroPill: ButtonStyle {
    var isWide = false

    func makeBody(configuration: Configuration) -> some View { Pill(configuration: configuration, isWide: isWide) }

    private struct Pill: View {
        let configuration: ButtonStyle.Configuration
        let isWide: Bool
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            configuration.label
                .font(.system(size: isWide ? 27 : 30, weight: .bold))
                .padding(.horizontal, isWide ? 44 : 0)
                .frame(minWidth: 66)
                .frame(height: 66)
                .foregroundStyle(isFocused ? GlassPalette.onFocused : Color.white)
                .background { Capsule().fill(GlassPalette.focused).opacity(isFocused ? 1 : 0) }
                .liquidGlass(in: Capsule(), tint: .black.opacity(0.3))
                .scaleEffect(configuration.isPressed ? 0.95 : (isFocused ? (isWide ? 1.05 : 1.12) : 1))
                .animation(Motion.button(isFocused), value: isFocused)
                .animation(Motion.press, value: configuration.isPressed)
        }
    }
}

// MARK: - The picture

/// The dark the words and the first row sit on.
private struct CinemaHeroShade: View {
    var body: some View {
        let dark = Color(red: 0x08 / 255, green: 0x09 / 255, blue: 0x0B / 255)
        ZStack {
            LinearGradient(stops: [
                .init(color: dark.opacity(0.82), location: 0),
                .init(color: dark.opacity(0.35), location: 0.42),
                .init(color: dark.opacity(0), location: 0.66)
            ], startPoint: .leading, endPoint: .trailing)
            LinearGradient(stops: [
                .init(color: dark.opacity(0), location: 0.44),
                .init(color: dark.opacity(0.72), location: 0.76),
                .init(color: dark, location: 0.96)
            ], startPoint: .top, endPoint: .bottom)
        }
    }
}

/// Changing titles slides an edge across the screen with one picture on each side of it, both
/// drifting more slowly than the edge.
private struct CinemaHeroPicture: View {
    let url: String?
    let side: CGFloat

    private struct Shown: Identifiable {
        let id: Int
        let image: UIImage
        let side: CGFloat
        /// The first picture is simply there.
        let slides: Bool
    }

    @State private var current: Shown?
    @State private var previous: Shown?

    var body: some View {
        ZStack {
            Color(red: 0x08 / 255, green: 0x09 / 255, blue: 0x0B / 255)
            if let previous, let current {
                CinemaSlide(image: previous.image, side: current.side, arrives: false).id("out\(current.id)")
            }
            if let current {
                CinemaSlide(image: current.image, side: current.side, arrives: true, slides: current.slides).id("in\(current.id)")
            }
        }
        .task(id: url) {
            guard let url, let image = await ImageLoader.shared.load(url), !Task.isCancelled else { return }
            previous = current
            current = Shown(id: (current?.id ?? 0) + 1, image: image, side: side, slides: current != nil)
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            if !Task.isCancelled { previous = nil }
        }
    }
}

private struct CinemaSlide: View {
    let image: UIImage
    let side: CGFloat
    let arrives: Bool
    var slides = true
    @State private var isDone = false

    var body: some View {
        GeometryReader { geo in
            let width = geo.size.width
            let drift = width * 0.19 * side
            let rest = isDone || !slides
            Image(uiImage: image)
                .resizable()
                .aspectRatio(contentMode: .fill)
                .frame(width: width, height: geo.size.height, alignment: .top)
                .clipped()
                .offset(x: arrives ? (rest ? 0 : drift) : (isDone ? -drift : 0))
                .mask { Rectangle().offset(x: arrives && !rest ? width * side : 0) }
        }
        .onAppear { withAnimation(Motion.page) { isDone = true } }
    }
}
