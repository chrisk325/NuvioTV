import NuvioShared
import SwiftUI

/// Who is in the paused scene, on cards of glass beside the title's details. The person the remote is
/// on is introduced at length above the row; a face the server is not sure about is shown there beside
/// the people it could be (Android PauseSceneCast).
struct PauseSceneCast: View {
    static let width: CGFloat = 800

    let state: SceneCastState
    let selection: SceneCastSelection
    /// Whether the remote is on the cards; always so on the pause screen.
    var isFocused = true

    var body: some View {
        let tiles = selection.tiles(state)
        let selected = selection.selected(state)
        VStack(alignment: .leading, spacing: 20) {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 18) {
                    Text(heading)
                        .font(.system(size: 34, weight: .bold))
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .id(heading)
                        .transition(.opacity)
                    if state.searching { ProgressView().scaleEffect(0.7).transition(.opacity) }
                    Spacer(minLength: 0)
                    // Up from the cards leads here.
                    if let button = selection.member(state)?.buttons.first {
                        SceneCardButton(text: button.name, isSelected: isFocused && selection.isOnButton(state))
                            .id(button.name)
                            .transition(.opacity)
                    }
                }
                .frame(height: 52)
                .sceneShade()
                // Why there is only the cast to show.
                if state.inScene.isEmpty, !state.searching, let reason = state.heading {
                    Text(reason).font(.system(size: 26, weight: .medium)).opacity(0.7).lineLimit(2).sceneShade()
                }
            }
            .padding(.leading, 8)
            if let shown = selection.shown(state) { card(shown) }
            row(tiles, selected: selected)
            if showsScene, let credit = state.credit {
                Text(credit).font(.system(size: 20, weight: .medium)).opacity(0.55).lineLimit(1).padding(.leading, 8).sceneShade()
            }
        }
        .frame(width: Self.width, alignment: .leading)
        .foregroundStyle(.white)
        .animation(.easeInOut(duration: 0.3), value: heading)
        .animation(.easeInOut(duration: 0.3), value: tiles.map(\.id))
        .animation(.easeInOut(duration: 0.3), value: state.searching)
        .animation(.easeInOut(duration: 0.2), value: selection.member(state)?.key)
    }

    private var showsScene: Bool { !state.inScene.isEmpty && !selection.wholeCast }

    /// The large card: somebody at length, or a doubtful face beside everybody it could be.
    private func card(_ shown: ScenePerson) -> some View {
        let option = selection.openedOption(state)
        let doubt = option == nil ? shown.doubt : nil
        return ZStack {
            if let doubt {
                SceneDoubtCard(doubt: doubt, option: isFocused ? selection.selectedRow(state) : -1).id(shown.key).transition(.opacity)
            } else {
                ScenePersonCard(person: option ?? shown.person, titleTmdbId: state.titleTmdbId).transition(.opacity)
            }
        }
        .frame(height: 288)
        .padding(28)
        .frame(width: Self.width)
        .liquidGlass(in: RoundedRectangle(cornerRadius: 52, style: .continuous), tint: .black.opacity(0.28))
        .animation(.easeInOut(duration: 0.22), value: doubt == nil ? "" : shown.key)
    }

    private var heading: String {
        if showsScene { return state.heading ?? "In this scene" }
        if !state.inScene.isEmpty { return "Whole cast" }
        return state.searching ? "Looking who is in this scene…" : "Cast"
    }

    private func row(_ tiles: [SceneTile], selected: Int) -> some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 18) {
                    ForEach(Array(tiles.enumerated()), id: \.element.id) { index, tile in
                        SceneCastTile(title: title(tile), subtitle: subtitle(tile), photo: tile.person?.person.photo,
                                      unknown: tile.person?.person.photo == nil ? tile.person?.doubt : nil,
                                      isToggle: tile.person == nil, isSelected: isFocused && index == selected)
                            .id(tile.id)
                            .transition(.opacity.combined(with: .scale(scale: 0.9)))
                    }
                }
                // Room for the selected card to grow.
                .padding(.horizontal, 14)
                .padding(.vertical, 18)
            }
            .mask {
                // Cards leave softly at both ends.
                LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black, location: 0.018),
                                       .init(color: .black, location: 0.95), .init(color: .clear, location: 1)],
                               startPoint: .leading, endPoint: .trailing)
            }
            .onChange(of: tiles.indices.contains(selected) ? tiles[selected].id : "") { _, id in
                withAnimation(Motion.scroll) { proxy.scrollTo(id, anchor: .center) }
            }
        }
        .padding(.horizontal, -14)
        .padding(.vertical, -18)
    }

    private func title(_ tile: SceneTile) -> String {
        guard let member = tile.person else { return selection.wholeCast ? "In this scene" : "Whole cast" }
        return member.doubt == nil ? member.person.name : "Who's that?"
    }

    private func subtitle(_ tile: SceneTile) -> String {
        if let member = tile.person { return member.doubt == nil ? member.person.character ?? "" : "Not sure" }
        let count = selection.wholeCast ? state.inScene.count : state.cast.count
        return count == 1 ? "1 person" : "\(count) people"
    }
}

private extension View {
    /// Keeps words without glass behind them readable over a bright picture.
    func sceneShade() -> some View { shadow(color: .black.opacity(0.7), radius: 8, y: 1) }
}

/// One person at length: photo, role, birthday and what else they are known for.
private struct ScenePersonCard: View {
    @EnvironmentObject private var app: AppModel
    let person: MetaCastMember
    let titleTmdbId: KotlinInt?
    @State private var intro: ScenePersonIntro?
    @State private var introFor: String?

    private var key: String { person.tmdbId.map { "\($0.int32Value)" } ?? person.name }

    var body: some View {
        let details = introFor == key ? intro : nil
        ZStack {
            HStack(spacing: 30) {
                ScenePhoto(url: person.photo ?? details?.photo, width: 212, height: 284)
                    .clipShape(RoundedRectangle(cornerRadius: 34, style: .continuous))
                VStack(alignment: .leading, spacing: 5) {
                    Text(person.name).font(.system(size: 40, weight: .bold)).minimumScaleFactor(0.8)
                    if let role = person.character, !role.isEmpty {
                        Text(role).font(.system(size: 28, weight: .medium)).opacity(0.88)
                    }
                    if let life = details.flatMap(Self.life) {
                        Text(life).font(.system(size: 24, weight: .medium)).opacity(0.68)
                    }
                    if let titles = details?.knownFor, !titles.isEmpty {
                        HStack(spacing: 14) {
                            ForEach(Array(titles.enumerated()), id: \.offset) { _, title in
                                RemoteImage(url: title.poster, maxPixel: ImageLoader.cardSize)
                                    .frame(width: 96, height: 144)
                                    .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                    .overlay {
                                        RoundedRectangle(cornerRadius: 16, style: .continuous).stroke(.white.opacity(0.2), lineWidth: 1)
                                    }
                                    .accessibilityLabel(title.title)
                            }
                        }
                        .padding(.top, 12)
                        .transition(.opacity)
                    }
                }
                .lineLimit(1)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .id(key)
            .transition(.opacity)
        }
        .animation(.easeInOut(duration: 0.22), value: key)
        .animation(.easeInOut(duration: 0.3), value: details != nil)
        .task(id: key) {
            guard let id = person.tmdbId?.int32Value else { return }
            // Not for everybody passed on the way along the row.
            try? await Task.sleep(nanoseconds: 150_000_000)
            guard !Task.isCancelled else { return }
            let wanted = key
            let found = (try? await app.core.scenePersonIntro(personId: id, titleTmdbId: titleTmdbId)) ?? nil
            guard !Task.isCancelled else { return }
            intro = found
            introFor = wanted
        }
    }

    /// "Born September 22, 1988 (age 38)", or both dates of somebody who has died.
    private static func life(_ intro: ScenePersonIntro) -> String? {
        guard let born = date(intro.birthday) else { return nil }
        let text = born.formatted(date: .long, time: .omitted)
        if let died = date(intro.deathday) { return "\(text) – \(died.formatted(date: .long, time: .omitted))" }
        guard let age = Calendar(identifier: .gregorian).dateComponents([.year], from: born, to: Date()).year, age >= 0 else { return "Born \(text)" }
        return "Born \(text) (age \(age))"
    }

    private static func date(_ iso: String?) -> Date? {
        guard let parts = iso?.prefix(10).split(separator: "-").compactMap({ Int($0) }), parts.count == 3 else { return nil }
        return Calendar(identifier: .gregorian).date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2]))
    }
}

/// A face from the scene, large, beside the people it could be: faces are compared, not names.
private struct SceneDoubtCard: View {
    let doubt: SceneDoubt
    let option: Int

    /// How many names fit beside the face; with more they move along with the remote.
    private static let shown = 3

    var body: some View {
        let options = doubt.options
        let first = min(max(0, option - 1), max(0, options.count - Self.shown))
        let visible = Array(options.enumerated()).dropFirst(first).prefix(Self.shown)
        let photo: CGFloat = options.count > 2 ? 56 : 84
        HStack(spacing: 20) {
            SceneFace(doubt: doubt, side: 288)
                .clipShape(RoundedRectangle(cornerRadius: 34, style: .continuous))
            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    Text(doubt.heading ?? "Could be").font(.system(size: 28, weight: .semibold)).opacity(0.8)
                    Spacer(minLength: 0)
                    // Says that there are more below.
                    if options.count > Self.shown {
                        Text("\(max(0, option) + 1)/\(options.count)")
                            .font(.system(size: 22, weight: .medium))
                            .monospacedDigit()
                            .opacity(0.55)
                    }
                }
                .padding(.horizontal, 12)
                ForEach(Array(visible), id: \.offset) { index, person in
                    row(person, photo: photo, isSelected: index == option)
                }
            }
            .lineLimit(1)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .animation(.easeInOut(duration: 0.14), value: option)
    }

    private func row(_ person: MetaCastMember, photo: CGFloat, isSelected: Bool) -> some View {
        let shape = RoundedRectangle(cornerRadius: 26, style: .continuous)
        return HStack(spacing: 18) {
            ScenePhoto(url: person.photo, width: photo, height: photo)
                .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            VStack(alignment: .leading, spacing: 0) {
                Text(person.name).font(.system(size: 26, weight: .bold))
                if let role = person.character, !role.isEmpty {
                    Text(role).font(.system(size: 22, weight: .medium)).opacity(0.7)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(8)
        .background { shape.fill(.white.opacity(isSelected ? 0.16 : 0)) }
        .overlay { shape.stroke(.white, lineWidth: 4).opacity(isSelected ? 1 : 0) }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}

/// A small pill about the person on the large card, light while the remote is on it.
private struct SceneCardButton: View {
    let text: String
    let isSelected: Bool

    var body: some View {
        Text(text)
            .font(.system(size: 24, weight: .semibold))
            .lineLimit(1)
            .padding(.horizontal, 26)
            .padding(.vertical, 9)
            .glassControl(in: Capsule(), focused: isSelected)
            .scaleEffect(isSelected ? 1.05 : 1)
            .animation(Motion.card(isSelected), value: isSelected)
            .accessibilityAddTraits(isSelected ? [.isButton, .isSelected] : .isButton)
    }
}

/// A small card of the row; the one the remote is on lifts and gets a bright edge.
private struct SceneCastTile: View {
    let title: String
    let subtitle: String
    let photo: String?
    /// A face without a picture of its own from the server.
    let unknown: SceneDoubt?
    let isToggle: Bool
    let isSelected: Bool

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 40, style: .continuous)
        VStack(spacing: 4) {
            Group {
                if isToggle {
                    Image(systemName: "square.grid.2x2.fill")
                        .font(.system(size: 44))
                        .frame(width: 116, height: 116)
                        .background(Color.white.opacity(0.14))
                } else if let unknown {
                    // Darkened, with a "?" over it, as the server draws its own.
                    SceneFace(doubt: unknown, side: 116)
                        .overlay(Color.black.opacity(0.5))
                        .overlay { Text("?").font(.system(size: 60, weight: .bold)) }
                } else {
                    ScenePhoto(url: photo, width: 116, height: 116)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 30, style: .continuous))
            .padding(.bottom, 8)
            Text(title).font(.system(size: 23, weight: .semibold))
            Text(subtitle.isEmpty ? " " : subtitle).font(.system(size: 21, weight: .medium)).opacity(0.7)
        }
        .lineLimit(1)
        .padding(.horizontal, 14)
        .padding(.vertical, 18)
        .frame(width: 208)
        .background { shape.fill(.white.opacity(isSelected ? 0.18 : 0)) }
        .liquidGlass(in: shape, tint: .black.opacity(0.28))
        .overlay {
            shape.stroke(LinearGradient(colors: [.white, .white.opacity(0.55), .white.opacity(0.9)],
                                        startPoint: .topLeading, endPoint: .bottomTrailing), lineWidth: 4)
                .opacity(isSelected ? 1 : 0)
        }
        .scaleEffect(isSelected ? 1.05 : 1)
        .shadow(color: .black.opacity(isSelected ? 0.4 : 0), radius: 18, y: 8)
        .animation(Motion.card(isSelected), value: isSelected)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}

/// A face from the scene: the server's picture of it, or the one the app cut out itself.
private struct SceneFace: View {
    let doubt: SceneDoubt
    let side: CGFloat
    @State private var image: UIImage?

    var body: some View {
        ZStack {
            ScenePhoto(url: doubt.face, width: side, height: side, isPortrait: false)
            if doubt.face == nil, let image {
                Image(uiImage: image).resizable().aspectRatio(contentMode: .fill).frame(width: side, height: side).clipped()
            }
        }
        .task(id: doubt.cutOut) {
            image = doubt.cutOut.flatMap { Data(base64Encoded: $0) }.flatMap { UIImage(data: $0) }
        }
    }
}

/// A portrait, cut from the top, where faces are; a face from the scene is in the middle.
private struct ScenePhoto: View {
    let url: String?
    let width: CGFloat
    let height: CGFloat
    var isPortrait = true

    var body: some View {
        ZStack {
            Color.white.opacity(0.12)
            Image(systemName: "person.fill").font(.system(size: min(width, height) * 0.4)).opacity(0.5)
            if let url, !url.isEmpty {
                RemoteImage(url: url, maxPixel: ImageLoader.cardSize, placeholder: false)
                    .frame(width: width, height: isPortrait ? max(height, width * 350 / 276) : height)
                    .frame(width: width, height: height, alignment: .top)
            }
        }
        .frame(width: width, height: height)
        .clipped()
    }
}
