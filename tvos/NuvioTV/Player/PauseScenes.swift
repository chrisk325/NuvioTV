import NuvioShared
import SwiftUI

/// Covers the player while a stream opens: the title's artwork with its logo breathing on it
/// (Android LoadingOverlay).
struct CinemaLoadingCover: View {
    let request: PlaybackRequest
    let message: String?
    @State private var logoShown = false
    @State private var breathes = false

    var body: some View {
        ZStack {
            FullScreenBackdrop(url: request.meta.backdropUrl) {
                LinearGradient(stops: [
                    .init(color: .black.opacity(0.3), location: 0), .init(color: .black.opacity(0.6), location: 0.35),
                    .init(color: .black.opacity(0.8), location: 0.7), .init(color: .black.opacity(0.9), location: 1),
                ], startPoint: .top, endPoint: .bottom)
            }
            Group {
                if let logo = request.meta.logo, !logo.isEmpty {
                    RemoteImage(url: logo, contentMode: .fit).frame(width: 640, height: 360)
                } else {
                    Text(request.title)
                        .font(.system(size: 72, weight: .bold))
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 160)
                }
            }
            .scaleEffect(breathes ? 1.04 : 1)
            .opacity(logoShown ? 1 : 0)
            if let message {
                Text(message)
                    .font(.system(size: 28, weight: .medium))
                    .multilineTextAlignment(.center)
                    .glassBadge(tint: CinemaPlayer.fill, horizontal: 28, vertical: 12)
                    .offset(y: 240)
            }
        }
        .foregroundStyle(.white)
        .ignoresSafeArea()
        .accessibilityLabel("Loading")
        .onAppear {
            withAnimation(.linear(duration: 0.7).delay(0.4)) { logoShown = true }
            withAnimation(.easeInOut(duration: 2).repeatForever(autoreverses: true)) { breathes = true }
        }
    }
}

/// Left paused for a while (Android's two pause screens): slow scenes from the title with what is
/// being watched, or with "Pause scenes" off the same details and a clock over the paused picture.
/// Beside them, who is in the scene.
struct PauseScreen: View {
    let request: PlaybackRequest
    let scenes: [String]
    let showsScenes: Bool
    let sceneCast: SceneCastState?
    let selection: SceneCastSelection
    @State private var index = 0
    @State private var hint = false

    private static let hold: UInt64 = 7_000_000_000
    private static let side: CGFloat = 112

    private var people: SceneCastState? {
        guard let sceneCast, !sceneCast.isEmpty else { return nil }
        return sceneCast
    }

    var body: some View {
        ZStack {
            if showsScenes { reel } else { dimmedPicture }
            details
                .padding(.leading, Self.side)
                .padding(.trailing, people == nil ? Self.side : Self.side + PauseSceneCast.width + 56)
                .padding(.bottom, bottom)
            if let people {
                PauseSceneCast(state: people, selection: selection)
                    .padding(.trailing, Self.side)
                    .padding(.bottom, bottom)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                    .transition(.opacity)
            }
            if showsScenes { labels } else { clock }
        }
        .foregroundStyle(.white)
        .animation(.linear(duration: 0.5), value: people == nil)
        .ignoresSafeArea()
        .task(id: scenes) {
            guard showsScenes, scenes.count > 1 else { return }
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: Self.hold)
                guard !Task.isCancelled else { return }
                // The next one is ready before it fades in.
                _ = await ImageLoader.shared.load(scenes[(index + 1) % scenes.count])
                guard !Task.isCancelled else { return }
                withAnimation(.linear(duration: 2.2)) { index += 1 }
            }
        }
        .task {
            try? await Task.sleep(nanoseconds: 600_000_000)
            withAnimation(.linear(duration: 0.5)) { hint = true }
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            withAnimation(.linear(duration: 0.7)) { hint = false }
        }
    }

    private var bottom: CGFloat { showsScenes ? 96 : 120 }

    // MARK: Behind the words

    private var reel: some View {
        ZStack {
            if scenes.isEmpty {
                // Nothing to show: dim the paused frame so the details still read.
                Color.black.opacity(0.55)
            } else {
                Color.black
                DriftingScene(url: scenes[index % scenes.count], goesRight: index.isMultiple(of: 2), loops: scenes.count == 1)
                    .id(index)
                    .transition(.opacity)
            }
            LinearGradient(stops: [
                .init(color: .black.opacity(0.55), location: 0), .init(color: .clear, location: 0.3), .init(color: .black.opacity(0.7), location: 1),
            ], startPoint: .top, endPoint: .bottom)
            LinearGradient(stops: [.init(color: .black.opacity(0.6), location: 0), .init(color: .clear, location: 0.75)],
                           startPoint: .leading, endPoint: .trailing)
        }
    }

    private var dimmedPicture: some View {
        ZStack {
            LinearGradient(colors: [.black.opacity(0.88), .clear], startPoint: .leading, endPoint: .trailing)
            Color.black.opacity(0.34)
            LinearGradient(stops: [
                .init(color: .black.opacity(0.6), location: 0), .init(color: .black.opacity(0.4), location: 0.3),
                .init(color: .black.opacity(0.2), location: 0.6), .init(color: .clear, location: 1),
            ], startPoint: .top, endPoint: .bottom)
        }
    }

    // MARK: Words

    private var labels: some View {
        ZStack {
            HStack(spacing: 12) {
                Image(systemName: "pause.fill").font(.system(size: 24))
                Text("Paused").font(.system(size: 26, weight: .medium))
            }
            .opacity(0.8)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            HStack(spacing: 20) {
                Image(systemName: "play.fill")
                    .font(.system(size: 24))
                    .foregroundStyle(.black)
                    .frame(width: 52, height: 52)
                    .background(Circle().fill(.white))
                Text("Press play to resume").font(.system(size: 28, weight: .medium))
            }
            .padding(.leading, 20)
            .padding(.trailing, 36)
            .padding(.vertical, 16)
            .liquidGlass(in: Capsule(), tint: CinemaPlayer.fill)
            .opacity(hint ? 1 : 0)
            // The bottom is left to who is in the scene.
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: people == nil ? .bottomTrailing : .topTrailing)
        }
        .padding(.horizontal, Self.side)
        .padding(.top, 80)
        .padding(.bottom, bottom)
    }

    private var clock: some View {
        TimelineView(.everyMinute) { time in
            Text(time.date, format: .dateTime.hour().minute())
                .font(.system(size: 68))
                .monospacedDigit()
                .opacity(0.95)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
        .padding(.horizontal, Self.side)
        .padding(.top, 80)
    }

    private var facts: String {
        [request.meta.releaseInfo, request.video?.episodeLabel].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " • ")
    }

    private var details: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("You're watching").font(.system(size: 26)).opacity(0.75)
            if let logo = request.meta.logo, !logo.isEmpty {
                RemoteImage(url: logo, contentMode: .fit).frame(maxWidth: 720, maxHeight: 192, alignment: .bottomLeading)
            } else {
                Text(request.meta.name).font(.system(size: 72, weight: .bold)).lineLimit(2)
            }
            if !facts.isEmpty { Text(facts).font(.system(size: 28, weight: .medium)).opacity(0.85) }
            if let title = request.video?.title, !title.isEmpty { Text(title).font(.system(size: 34, weight: .semibold)).lineLimit(2) }
            if let text = request.video?.overview ?? request.meta.description_, !text.isEmpty {
                Text(text).font(.system(size: 26)).opacity(0.8).lineLimit(3).frame(maxWidth: 1000, alignment: .leading)
            }
            // The cards show the cast already.
            if !showsScenes, people == nil, !request.meta.castMembers.isEmpty { castNames }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
    }

    private var castNames: some View {
        VStack(alignment: .leading, spacing: 20) {
            Text("Cast").font(.system(size: 26, weight: .medium)).opacity(0.75)
            HStack(spacing: 24) {
                ForEach(Array(request.meta.castMembers.prefix(5).enumerated()), id: \.offset) { _, member in
                    Text(member.name)
                        .font(.system(size: 26, weight: .medium))
                        .lineLimit(1)
                        .glassBadge(tint: CinemaPlayer.fill, horizontal: 32, vertical: 16)
                }
            }
        }
        .padding(.top, 20)
    }
}

/// One still, drifting and growing slowly for as long as it shows. A single one ([loops]) has
/// nothing to cut to: it keeps drifting to and fro.
private struct DriftingScene: View {
    let url: String
    let goesRight: Bool
    let loops: Bool
    @State private var moved = false

    var body: some View {
        GeometryReader { geo in
            let side: CGFloat = goesRight ? 1 : -1
            RemoteImage(url: url, placeholder: false)
                .frame(width: geo.size.width, height: geo.size.height)
                .clipped()
                .scaleEffect(moved ? 1.16 : 1.06)
                .offset(x: geo.size.width * 0.03 * side * (moved ? -1 : 1), y: geo.size.height * 0.01 * (moved ? -1 : 1))
        }
        .onAppear {
            let drift = Animation.linear(duration: loops ? 21 : 11.4)
            withAnimation(loops ? drift.repeatForever(autoreverses: true) : drift) { moved = true }
        }
    }
}
