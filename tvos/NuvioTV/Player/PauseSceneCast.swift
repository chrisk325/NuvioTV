import NuvioShared
import SwiftUI

/// Who is in the paused scene, on cards of glass beside the title's details; the person the remote
/// is on is introduced at length above the row (Android PauseSceneCast).
struct PauseSceneCast: View {
    static let width: CGFloat = 800

    let state: SceneCastState
    let selection: SceneCastSelection

    var body: some View {
        let tiles = selection.tiles(state)
        let selected = selection.selected(state)
        VStack(alignment: .leading, spacing: 20) {
            HStack(spacing: 18) {
                Text(heading)
                    .font(.system(size: 34, weight: .bold))
                    .id(heading)
                    .transition(.opacity)
                if state.searching { ProgressView().scaleEffect(0.7).transition(.opacity) }
            }
            .frame(height: 44)
            .padding(.leading, 8)
            if let person = selection.shown(state) {
                ScenePersonCard(person: person, titleTmdbId: state.titleTmdbId)
            }
            row(tiles, selected: selected)
        }
        .frame(width: Self.width, alignment: .leading)
        .foregroundStyle(.white)
        .animation(.easeInOut(duration: 0.3), value: heading)
        .animation(.easeInOut(duration: 0.3), value: tiles.map(\.id))
        .animation(.easeInOut(duration: 0.3), value: state.searching)
    }

    private var heading: String {
        if selection.wholeCast && !state.inScene.isEmpty { return "Whole cast" }
        if !state.inScene.isEmpty { return "In this scene" }
        return state.searching ? "Looking who is in this scene…" : "Cast"
    }

    private func row(_ tiles: [SceneTile], selected: Int) -> some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 18) {
                    ForEach(Array(tiles.enumerated()), id: \.element.id) { index, tile in
                        SceneCastTile(title: title(tile), subtitle: subtitle(tile), photo: tile.person?.photo,
                                      isToggle: tile.person == nil, isSelected: index == selected)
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
        tile.person?.name ?? (selection.wholeCast ? "In this scene" : "Whole cast")
    }

    private func subtitle(_ tile: SceneTile) -> String {
        if let person = tile.person { return person.character ?? "" }
        let count = selection.wholeCast ? state.inScene.count : state.cast.count
        return count == 1 ? "1 person" : "\(count) people"
    }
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
        .frame(height: 288)
        .padding(28)
        .frame(width: PauseSceneCast.width)
        .liquidGlass(in: RoundedRectangle(cornerRadius: 52, style: .continuous), tint: .black.opacity(0.28))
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

/// A small card of the row; the one the remote is on lifts and gets a bright edge.
private struct SceneCastTile: View {
    let title: String
    let subtitle: String
    let photo: String?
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

/// A portrait, cut from the top, where faces are.
private struct ScenePhoto: View {
    let url: String?
    let width: CGFloat
    let height: CGFloat

    var body: some View {
        ZStack {
            Color.white.opacity(0.12)
            Image(systemName: "person.fill").font(.system(size: min(width, height) * 0.4)).opacity(0.5)
            if let url, !url.isEmpty {
                RemoteImage(url: url, maxPixel: ImageLoader.cardSize, placeholder: false)
                    .frame(width: width, height: max(height, width * 350 / 276))
                    .frame(width: width, height: height, alignment: .top)
            }
        }
        .frame(width: width, height: height)
        .clipped()
    }
}
