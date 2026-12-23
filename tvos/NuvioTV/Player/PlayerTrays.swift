import NuvioShared
import SwiftUI

/// Info, InSight and History under the time line: a row of pills, and the panel of the open one
/// (Android PlayerTrays).
struct PlayerTrays: View {
    @EnvironmentObject private var app: AppModel
    @ObservedObject var model: PlayerModel
    let request: PlaybackRequest
    @Binding var open: PlayerTray?
    @Binding var person: TmdbPersonDetail?
    let focus: FocusState<PlayerFocus?>.Binding
    let onUp: () -> Void

    @State private var people: [TmdbPerson] = []
    @State private var peopleFor: String?
    @State private var isLoadingPeople = false

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 24) {
                ForEach(PlayerTray.allCases, id: \.self) { tray in
                    Button { press(tray) } label: { Text(tray.rawValue) }
                        .buttonStyle(TrayPillStyle(isOpen: open == tray))
                        .focused(focus, equals: .tray(tray))
                        .onMoveCommand { direction in
                            if direction == .up { onUp() }
                            if direction == .down, open == nil { show(tray) }
                        }
                }
                Spacer(minLength: 0)
            }
            .padding(.top, 10)
            .padding(.bottom, open == nil ? 50 : 20)
            .focusSection()
            if let open {
                panel(open)
                    .frame(maxWidth: .infinity, minHeight: 336, maxHeight: 336, alignment: .topLeading)
                    .liquidGlass(in: RoundedRectangle(cornerRadius: 36, style: .continuous), tint: CinemaPlayer.panel)
                    .padding(.bottom, 50)
                    .focusSection()
                    .transition(.opacity.combined(with: .move(edge: .bottom)))
            }
        }
        .foregroundStyle(.white)
        // With one open, moving along the pills changes the panel.
        .onChange(of: focus.wrappedValue) { _, now in
            if case .tray(let tray) = now, open != nil, open != tray { show(tray) }
        }
    }

    private func press(_ tray: PlayerTray) {
        if open == tray, tray == .insight, person != nil {
            withAnimation(Motion.fade) { person = nil }
        } else if open == tray {
            withAnimation(.easeIn(duration: 0.22)) { open = nil }
        } else {
            show(tray)
        }
    }

    private func show(_ tray: PlayerTray) {
        withAnimation(.easeOut(duration: 0.28)) {
            open = tray
            person = nil
        }
        if tray == .insight { loadPeople() }
    }

    @ViewBuilder
    private func panel(_ tray: PlayerTray) -> some View {
        switch tray {
        case .info: info.id("info").transition(.opacity)
        case .insight: insight.id("insight").transition(.opacity)
        case .history: history.id("history").transition(.opacity)
        }
    }

    // MARK: Info

    private var info: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(request.video.map { [$0.episodeLabel, $0.title].compactMap { $0 }.joined(separator: " · ") } ?? request.meta.name)
                .font(.system(size: 34, weight: .semibold)).lineLimit(1)
            Text([request.video == nil ? nil : request.meta.name, request.meta.infoLine].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: "  ·  "))
                .font(.system(size: 25)).opacity(0.7).lineLimit(1)
            Text(request.video?.overview ?? request.meta.description_ ?? "No description.")
                .font(.system(size: 27)).opacity(0.9).lineLimit(5)
                .frame(maxWidth: 1300, alignment: .leading)
        }
        .padding(.horizontal, 40)
        .padding(.vertical, 28)
    }

    // MARK: InSight

    @ViewBuilder
    private var insight: some View {
        if let person {
            HStack(alignment: .top, spacing: 36) {
                RemoteImage(url: person.photo, maxPixel: ImageLoader.cardSize)
                    .frame(width: 224, height: 272)
                    .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
                VStack(alignment: .leading, spacing: 8) {
                    Text(person.name).font(.system(size: 34, weight: .semibold))
                    Text([person.knownFor, person.birthday, person.placeOfBirth].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: "  ·  "))
                        .font(.system(size: 25)).opacity(0.7).lineLimit(1)
                    Text(person.biography ?? "").font(.system(size: 25)).opacity(0.9).lineLimit(6)
                        .frame(maxWidth: 1300, alignment: .leading)
                }
            }
            .padding(.horizontal, 40)
            .padding(.vertical, 32)
        } else if people.isEmpty {
            Text(isLoadingPeople ? "Loading the cast…" : "No cast is known for this title.")
                .font(.system(size: 27)).opacity(0.7).padding(40)
        } else {
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 12) {
                    ForEach(Array(people.enumerated()), id: \.offset) { index, member in
                        VStack(spacing: 14) {
                            Button { showPerson(member) } label: {
                                RemoteImage(url: member.photo, maxPixel: ImageLoader.cardSize)
                                    .frame(width: 122, height: 122)
                                    .overlay {
                                        if member.photo == nil { Image(systemName: "person.fill").font(.system(size: 44)).opacity(0.5) }
                                    }
                            }
                            .buttonStyle(GlassCardStyle(circle: true, scale: 1.1))
                            .focused(focus, equals: .trayItem(index))
                            Text(member.name).font(.system(size: 23, weight: .semibold)).lineLimit(1)
                            Text(member.role ?? "").font(.system(size: 21)).opacity(0.6).lineLimit(1)
                        }
                        .frame(width: 218)
                    }
                }
                .padding(.horizontal, 28)
                .padding(.vertical, 36)
            }
        }
    }

    private func loadPeople() {
        let meta = request.meta
        guard peopleFor != meta.id else { return }
        peopleFor = meta.id
        people = []
        isLoadingPeople = true
        Task { @MainActor in
            let found = (try? await app.core.details(meta: meta))?.people ?? []
            guard peopleFor == meta.id else { return }
            withAnimation(Motion.fade) {
                people = found
                isLoadingPeople = false
            }
        }
    }

    private func showPerson(_ member: TmdbPerson) {
        guard member.id > 0 else { return }
        Task { @MainActor in
            guard let found = (try? await app.core.tmdbPerson(personId: member.id)) ?? nil, open == .insight else { return }
            focus.wrappedValue = .tray(.insight)
            withAnimation(Motion.fade) { person = found }
        }
    }

    // MARK: History

    @ViewBuilder
    private var history: some View {
        let items = app.continueWatching.filter { $0.contentId != request.meta.id }
        if items.isEmpty {
            Text("Nothing else in progress.").font(.system(size: 27)).opacity(0.7).padding(40)
        } else {
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 32) {
                    ForEach(Array(items.enumerated()), id: \.element.videoId) { index, item in
                        VStack(alignment: .leading, spacing: 16) {
                            Button {
                                withAnimation(.easeIn(duration: 0.22)) { open = nil }
                                focus.wrappedValue = .timeline
                                model.resume(item)
                            } label: {
                                RemoteImage(url: item.thumbnail ?? item.background ?? item.poster, maxPixel: ImageLoader.cardSize)
                                    .frame(width: 284, height: 156)
                                    .clipped()
                                    .overlay(alignment: .bottom) {
                                        if item.fraction > 0 { GlassProgressBar(fraction: item.fraction).padding(12) }
                                    }
                            }
                            .buttonStyle(GlassCardStyle(cornerRadius: 18, scale: 1.07))
                            .focused(focus, equals: .trayItem(index))
                            Text(item.name).font(.system(size: 23, weight: .semibold)).lineLimit(1)
                            Text(label(item)).font(.system(size: 21)).opacity(0.6).lineLimit(1)
                        }
                        .frame(width: 284)
                    }
                }
                .padding(.horizontal, 40)
                .padding(.vertical, 30)
            }
        }
    }

    private func label(_ item: WatchProgress) -> String {
        guard let season = item.season?.int32Value, let episode = item.episode?.int32Value else { return "Movie" }
        return ["S\(season) E\(episode)", item.episodeTitle].compactMap { $0 }.joined(separator: " · ")
    }
}

private struct TrayPillStyle: ButtonStyle {
    let isOpen: Bool

    func makeBody(configuration: Configuration) -> some View { Pill(configuration: configuration, isOpen: isOpen) }

    private struct Pill: View {
        let configuration: ButtonStyle.Configuration
        let isOpen: Bool
        @Environment(\.isFocused) private var isFocused

        var body: some View {
            configuration.label
                .font(.system(size: 27, weight: .semibold))
                .padding(.horizontal, 34)
                .frame(height: 66)
                .foregroundStyle(isFocused ? GlassPalette.onFocused : Color.white)
                .background {
                    ZStack {
                        Capsule().fill(CinemaPlayer.openFill).opacity(isOpen ? 1 : 0)
                        Capsule().fill(GlassPalette.focused).opacity(isFocused ? 1 : 0)
                    }
                }
                .liquidGlass(in: Capsule(), tint: CinemaPlayer.fill)
                .scaleEffect(configuration.isPressed ? 0.95 : (isFocused ? 1.06 : 1))
                .animation(Motion.button(isFocused), value: isFocused)
        }
    }
}
