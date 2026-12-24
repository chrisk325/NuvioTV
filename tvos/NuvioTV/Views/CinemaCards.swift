import SwiftUI
import NuvioShared

/// Measurements of the Android app's Cinema home (its dp are two points here).
enum CinemaSize {
    static let side: CGFloat = 80
    static let gap: CGFloat = 40
    static let rowGap: CGFloat = 77
    static let radius: CGFloat = 24
    static let poster = CGSize(width: 260, height: 390)
    static let feature = CGSize(width: 560, height: 699)
    static let wide = CGSize(width: 410, height: 279)
    static let resume = CGSize(width: 320, height: 228)
    /// How much taller a growing poster gets before it is scaled.
    static let growth: CGFloat = 26
    static let page = Color(red: 0x2A / 255, green: 0x2B / 255, blue: 0x2C / 255)
    static let blank = Color(red: 0x3A / 255, green: 0x3B / 255, blue: 0x3B / 255)

    /// Where the middle of a focused card comes to rest on the screen. Taller cards sit higher, so
    /// the row always has its title and the next row's.
    static func restingCentre(_ height: CGFloat) -> CGFloat {
        switch height {
        case ..<266: return 520
        case ..<340: return 550
        case ..<600: return 517
        default: return 510
        }
    }

    static func size(_ kind: CinemaRowKind) -> CGSize { kind == .feature ? feature : poster }
}

/// Which row has focus. Rows hold it without watching it; only their titles do.
final class CinemaFocus: ObservableObject {
    @Published private(set) var row: String?
    /// The left edge of the focused card on screen.
    @Published private(set) var left: CGFloat = 0
    /// Brings a row to its resting place.
    var rest: ((_ row: String, _ height: CGFloat) -> Void)?

    /// The id of a row's cards, apart from the row itself (which its list may already know by [key]).
    static func cards(_ key: String) -> String { "cards." + key }

    @MainActor
    func moved(to key: String, height: CGFloat) {
        // After the focused card has said where it is.
        DispatchQueue.main.async {
            if let view = FocusedCard.view { self.left = view.convert(view.bounds, to: nil).minX }
            guard self.row != key else { return }
            self.row = key
            self.rest?(key, height)
        }
    }
}

private struct CinemaFocusKey: EnvironmentKey {
    static let defaultValue = CinemaFocus()
}

extension EnvironmentValues {
    var cinemaFocus: CinemaFocus {
        get { self[CinemaFocusKey.self] }
        set { self[CinemaFocusKey.self] = newValue }
    }
}

// MARK: - Rows

/// A titled row of cards that are all [height] tall.
struct CinemaRow<Cards: View>: View {
    @Environment(\.cinemaFocus) private var focus
    let key: String
    let title: String
    var subtitle: String? = nil
    let height: CGFloat
    /// How far the title steps up from a raised card below it.
    var rise: CGFloat = 15
    @ViewBuilder var cards: () -> Cards

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            CinemaRowTitle(focus: focus, key: key, title: title, subtitle: subtitle, rise: rise)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: CinemaSize.gap) { cards() }
                    .padding(.horizontal, CinemaSize.side)
            }
            .scrollClipDisabled()
            .frame(height: height)
            .id(CinemaFocus.cards(key))
        }
        .padding(.bottom, CinemaSize.rowGap)
        .focusSection()
    }
}

/// Only the row in use has a bright title, and it steps up when the raised card is right below it.
private struct CinemaRowTitle: View {
    @ObservedObject var focus: CinemaFocus
    let key: String
    let title: String
    let subtitle: String?
    let rise: CGFloat
    @State private var width: CGFloat = 0

    var body: some View {
        let isFocused = focus.row == key
        let isUnderCard = isFocused && focus.left < CinemaSize.side + width
        VStack(alignment: .leading, spacing: 4) {
            Text(title).font(.system(size: 31, weight: .bold)).lineLimit(1)
            if let subtitle {
                Text(subtitle).font(.system(size: 27)).foregroundStyle(.white.opacity(0.6)).lineLimit(1)
            }
        }
        .foregroundStyle(.white)
        .background {
            GeometryReader { geo in
                Color.clear
                    .onAppear { width = geo.size.width }
                    .onChange(of: geo.size.width) { _, now in width = now }
            }
        }
        .padding(.horizontal, CinemaSize.side)
        .opacity(isFocused ? 1 : 0.55)
        .offset(y: isUnderCard ? -rise : 0)
        .animation(Motion.card(isFocused), value: isFocused)
        .animation(Motion.card(isUnderCard), value: isUnderCard)
    }
}

/// A row of titles in the form [kind] asks for.
struct CinemaTitlesRow: View {
    @Environment(\.cinemaFocus) private var focus
    let key: String
    let title: String
    var subtitle: String? = nil
    let items: [MetaPreview]
    var kind: CinemaRowKind = .growing
    /// A last card that leads to everything.
    var more: Route? = nil
    var onReachEnd: (() -> Void)? = nil

    var body: some View {
        let size = CinemaSize.size(kind)
        CinemaRow(key: key, title: title, subtitle: subtitle, height: size.height, rise: rise) {
            ForEach(Array(items.enumerated()), id: \.offset) { index, item in
                CinemaTitleCard(item: item, kind: kind, rank: index + 1) {
                    TitleShelf.note(items)
                    focus.moved(to: key, height: size.height)
                }
                .onAppear { if index == items.count - 1 { onReachEnd?() } }
            }
            if let more {
                RouteButton(route: more) {
                    CinemaMoreFace()
                        .frame(width: size.width, height: size.height)
                        .background(FocusReporter { focus.moved(to: key, height: size.height) })
                }
                .buttonStyle(GlassCardStyle(cornerRadius: CinemaSize.radius, filled: true, scale: 1.0625))
            }
        }
    }

    private var rise: CGFloat {
        if kind == .growing { return 30 }
        return kind == .feature ? 19 : 15
    }
}

private struct CinemaMoreFace: View {
    var body: some View {
        VStack(spacing: 14) {
            Image(systemName: "arrow.right").font(.system(size: 44, weight: .semibold))
            Text("See all").font(.system(size: 26, weight: .semibold))
        }
        .foregroundStyle(.white)
    }
}

/// Stands in for a row's cards while they load.
struct CinemaBlankRow: View {
    let title: String
    let size: CGSize

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(title).font(.system(size: 31, weight: .bold)).lineLimit(1).opacity(0.55)
            HStack(spacing: CinemaSize.gap) {
                ForEach(0..<8, id: \.self) { _ in
                    RoundedRectangle(cornerRadius: CinemaSize.radius, style: .continuous)
                        .fill(CinemaSize.blank)
                        .frame(width: size.width, height: size.height)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.leading, CinemaSize.side)
        .padding(.bottom, CinemaSize.rowGap)
        .frame(width: UIScreen.main.bounds.width, alignment: .leading)
        .clipped()
    }
}

// MARK: - Title cards

struct CinemaTitleCard: View {
    @EnvironmentObject private var app: AppModel
    let item: MetaPreview
    let kind: CinemaRowKind
    let rank: Int
    let onFocus: () -> Void

    var body: some View {
        let size = CinemaSize.size(kind)
        let isWatched = app.core.isPreviewWatched(preview: item)
        RouteButton(route: app.route(for: item)) {
            Group {
                if kind == .feature {
                    CinemaFeatureFace(item: item)
                } else {
                    CinemaPosterFace(item: item, kind: kind, rank: rank)
                }
            }
            .overlay(alignment: .topTrailing) { if isWatched { WatchedBadge().padding(14) } }
            .background(FocusReporter(onFocus: onFocus))
        }
        .buttonStyle(GlassCardStyle(cornerRadius: kind == .feature ? 32 : CinemaSize.radius,
                                    scale: kind == .feature ? 1.0625 : 1.0875))
        .itemHoldMenu(app: app, item: item)
        .accessibilityLabel(item.name)
        // The row keeps the resting size while the card grows about its middle.
        .frame(width: size.width, height: size.height)
    }
}

private struct CinemaPosterFace: View {
    let item: MetaPreview
    let kind: CinemaRowKind
    let rank: Int
    @Environment(\.isFocused) private var isFocused

    var body: some View {
        let size = CinemaSize.poster
        let grows = kind == .growing && isFocused
        ZStack {
            CinemaSize.blank
            RemoteImage(url: item.poster ?? item.backdropUrl, maxPixel: ImageLoader.cardSize, placeholder: false)
            if item.poster == nil && item.backdropUrl == nil {
                Text(item.name).font(.system(size: 26, weight: .semibold)).multilineTextAlignment(.center).padding(20)
            }
        }
        .frame(width: size.width, height: size.height + (grows ? CinemaSize.growth : 0))
        .clipped()
        .overlay(alignment: .topLeading) { if kind == .numbered { CinemaRank(rank: rank) } }
        .overlay(alignment: .bottom) { caption }
        .animation(Motion.card(isFocused), value: isFocused)
    }

    @ViewBuilder
    private var caption: some View {
        if kind == .numbered {
            CinemaCaption(text: item.genres.first ?? "", room: 48, opacity: 0.88)
        } else if kind == .dated {
            CinemaCaption(text: CinemaText.release(item), room: 70, opacity: isFocused ? 1 : 0.62)
        } else {
            CinemaCaption(text: CinemaText.kindAndGenre(item, genres: 1), room: 80, opacity: 0.85)
                .opacity(isFocused ? 1 : 0)
        }
    }
}

/// A line along the bottom of a card, on a shade that starts [room] above it.
private struct CinemaCaption: View {
    let text: String
    let room: CGFloat
    let opacity: Double

    var body: some View {
        if !text.isEmpty {
            Text(text)
                .font(.system(size: 21, weight: .medium))
                .foregroundStyle(.white.opacity(opacity))
                .lineLimit(1)
                .padding(.horizontal, 10)
                .padding(.top, room)
                .padding(.bottom, 15)
                .frame(maxWidth: .infinity)
                .background(CinemaText.shade)
        }
    }
}

/// The number over a shaded corner. Its lower half picks up the artwork beneath it.
private struct CinemaRank: View {
    let rank: Int

    var body: some View {
        Text("\(rank)")
            .font(.system(size: 76, weight: .bold))
            .foregroundStyle(LinearGradient(stops: [
                .init(color: .white.opacity(0.9), location: 0),
                .init(color: .white.opacity(0.9), location: 0.5),
                .init(color: .white.opacity(0.12), location: 1)
            ], startPoint: .top, endPoint: .bottom))
            .shadow(color: .black.opacity(0.2), radius: 6, y: 6)
            .padding(.horizontal, 20)
            .frame(maxWidth: .infinity, maxHeight: 188, alignment: .topLeading)
            .background {
                RadialGradient(colors: [.black.opacity(0.4), .black.opacity(0.2), .clear],
                               center: .topLeading, startRadius: 0, endRadius: 190)
            }
    }
}

private struct CinemaFeatureFace: View {
    let item: MetaPreview

    var body: some View {
        let size = CinemaSize.feature
        ZStack(alignment: .bottomLeading) {
            RemoteImage(url: item.backdropUrl, maxPixel: ImageLoader.fullSize)
                .frame(width: size.width, height: size.height)
                .clipped()
            LinearGradient(stops: [
                .init(color: .clear, location: 0.5),
                .init(color: .black.opacity(0.65), location: 0.8),
                .init(color: .black.opacity(0.9), location: 1)
            ], startPoint: .top, endPoint: .bottom)
            VStack(alignment: .leading, spacing: 16) {
                if let logo = item.logo {
                    RemoteImage(url: logo, contentMode: .fit, maxPixel: ImageLoader.cardSize)
                        .frame(width: 320, height: 110, alignment: .bottomLeading)
                } else {
                    Text(item.name).font(.system(size: 46, weight: .bold)).lineLimit(2)
                }
                Text(CinemaText.kindAndGenre(item, genres: 2)).font(.system(size: 25)).lineLimit(1)
            }
            .foregroundStyle(.white)
            .padding(.horizontal, 40)
            .padding(.bottom, 36)
        }
        .frame(width: size.width, height: size.height)
    }
}

/// A wide picture with its name and a second line.
struct CinemaWideFace: View {
    let name: String
    let picture: String?
    let detail: String?
    @Environment(\.isFocused) private var isFocused

    var body: some View {
        let size = CinemaSize.wide
        ZStack(alignment: .bottomLeading) {
            RemoteImage(url: picture, maxPixel: ImageLoader.wideCardSize)
                .frame(width: size.width, height: size.height)
                .clipped()
            LinearGradient(stops: [.init(color: .clear, location: 0.48), .init(color: .black.opacity(0.75), location: 1)],
                           startPoint: .top, endPoint: .bottom)
            VStack(alignment: .leading, spacing: 2) {
                Text(name).font(.system(size: 25, weight: .medium)).foregroundStyle(.white)
                if let detail {
                    HStack(spacing: 7) {
                        Image(systemName: "arrow.counterclockwise").font(.system(size: 17, weight: .semibold))
                        Text(detail).font(.system(size: 21, weight: .medium))
                    }
                    .foregroundStyle(.white.opacity(isFocused ? 1 : 0.6))
                }
            }
            .lineLimit(1)
            .padding(.horizontal, 18)
            .padding(.bottom, 14)
        }
        .frame(width: size.width, height: size.height)
    }
}

/// The inside of a Continue Watching card: the picture, a play mark, how far along it is, and what
/// is left or coming.
struct CinemaResumeFace: View {
    let progress: WatchProgress
    let label: String
    /// Still to come: named, as it may never have been opened, and nothing to play yet.
    var isUpcoming = false
    @Environment(\.isFocused) private var isFocused

    var body: some View {
        let size = CinemaSize.resume
        ZStack(alignment: .bottom) {
            ContinueWatchingArtwork(progress: progress)
                .frame(width: size.width, height: size.height)
                .clipped()
            VStack(alignment: .leading, spacing: 4) {
                if isUpcoming { Text(progress.name).font(.system(size: 23, weight: .semibold)).lineLimit(1) }
                HStack(spacing: 9) {
                    Image(systemName: isUpcoming ? "calendar" : "play.fill").font(.system(size: 16))
                    if progress.fraction > 0 {
                        Capsule().fill(.white.opacity(0.35))
                            .frame(width: 36, height: 5)
                            .overlay(alignment: .leading) {
                                Capsule().fill(.white).frame(width: max(5, 36 * CGFloat(progress.fraction)), height: 5)
                            }
                    }
                    Text(label).font(.system(size: 21, weight: .medium)).lineLimit(1)
                    Spacer(minLength: 0)
                }
            }
            .foregroundStyle(.white.opacity(isFocused ? 1 : 0.72))
            .padding(.horizontal, 16)
            .padding(.top, 76)
            .padding(.bottom, 13)
            .background(CinemaText.shade)
        }
        .frame(width: size.width, height: size.height)
    }
}

// MARK: - Tiles

/// A coloured tile with a name: a genre or a catalog.
struct CinemaTintTile: View {
    let name: String
    let poster: String?
    let tint: Int

    var body: some View {
        let size = CinemaSize.poster
        ZStack(alignment: .bottomLeading) {
            RemoteImage(url: poster, maxPixel: ImageLoader.cardSize)
                .frame(width: size.width, height: size.height)
                .clipped()
            CinemaTint.wash(tint)
            Text(name)
                .font(.system(size: 31, weight: .semibold))
                .foregroundStyle(.white)
                .lineLimit(2)
                .padding(.leading, 24)
                .padding(.trailing, 16)
                .padding(.bottom, 16)
        }
        .frame(width: size.width, height: size.height)
    }
}

/// A mood: four small posters on a dark ground.
struct CinemaMoodTile: View {
    let topic: CinemaTopic

    private static let spots = [
        CGRect(x: 49, y: 12, width: 62, height: 93),
        CGRect(x: 152, y: 17, width: 72, height: 108),
        CGRect(x: 34, y: 118, width: 92, height: 139),
        CGRect(x: 152, y: 138, width: 72, height: 109)
    ]

    var body: some View {
        let size = CinemaSize.poster
        ZStack(alignment: .topLeading) {
            LinearGradient(stops: [
                .init(color: Color(red: 0.012, green: 0.031, blue: 0.11), location: 0),
                .init(color: Color(red: 0.031, green: 0.035, blue: 0.227), location: 0.45),
                .init(color: Color(red: 0.008, green: 0.039, blue: 0.133), location: 1)
            ], startPoint: .leading, endPoint: .trailing)
            ForEach(Array(zip(topic.posters, Self.spots).enumerated()), id: \.offset) { _, pair in
                RemoteImage(url: pair.0, maxPixel: ImageLoader.cardSize)
                    .frame(width: pair.1.width, height: pair.1.height)
                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                    .offset(x: pair.1.minX, y: pair.1.minY)
            }
            Text(topic.title)
                .font(.system(size: 31, weight: .semibold))
                .foregroundStyle(.white)
                .lineLimit(2)
                .padding(.leading, 24)
                .padding(.trailing, 16)
                .padding(.bottom, 12)
                .frame(width: size.width, height: size.height, alignment: .bottomLeading)
        }
        .frame(width: size.width, height: size.height)
    }
}

enum CinemaTint {
    private static let pairs: [(UInt32, UInt32)] = [
        (0x0B8F6A, 0x1B2B52), (0xE0762A, 0x5A1B52), (0x3A57D6, 0x101A44), (0xB3372F, 0x2A0F1E), (0x8A3FD1, 0x1D1247),
        (0xC9992B, 0x4A2309), (0x2394B8, 0x0D2A3F), (0xD04A86, 0x37123A), (0x5A8F2E, 0x14301D), (0x6B6F7C, 0x1D2028)
    ]

    /// The colour of the [index]th tile, also worn by the page it opens.
    static func wash(_ index: Int) -> LinearGradient {
        let pair = pairs[index % pairs.count]
        return LinearGradient(colors: [colour(pair.0).opacity(0.82), colour(pair.1).opacity(0.9)],
                              startPoint: .topLeading, endPoint: .bottomTrailing)
    }

    private static func colour(_ hex: UInt32) -> Color {
        Color(red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255, blue: Double(hex & 0xFF) / 255)
    }
}

// MARK: - Words

enum CinemaText {
    static let shade = LinearGradient(stops: [
        .init(color: .clear, location: 0),
        .init(color: .black.opacity(0.6), location: 0.6),
        .init(color: .black.opacity(0.9), location: 1)
    ], startPoint: .top, endPoint: .bottom)

    static func kind(_ item: MetaPreview) -> String { item.apiType == "movie" ? "Movie" : "TV Show" }

    /// "TV Show · Drama"
    static func kindAndGenre(_ item: MetaPreview, genres: Int) -> String {
        ([kind(item)] + Array(item.genres.prefix(genres))).joined(separator: " · ")
    }

    private static let isoDay: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter
    }()

    static func release(_ item: MetaPreview) -> String {
        if let day = item.released?.prefix(10), let date = isoDay.date(from: String(day)) {
            return date.formatted(date: .abbreviated, time: .omitted)
        }
        return [kind(item), item.releaseInfo ?? ""].filter { !$0.isEmpty }.joined(separator: " ")
    }

    /// "S1, E4"
    static func episode(_ progress: WatchProgress) -> String? {
        guard let episode = progress.episode?.int32Value else { return nil }
        if let season = progress.season?.int32Value { return "S\(season), E\(episode)" }
        return "E\(episode)"
    }

    static func length(_ milliseconds: Int64) -> String? {
        let minutes = Int(milliseconds / 60_000)
        guard minutes > 0 else { return nil }
        return minutes >= 60 ? "\(minutes / 60)h \(minutes % 60)m" : "\(minutes)m"
    }
}
