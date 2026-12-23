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

/// Left paused: slow scenes from the title, with what is being watched (Android PauseScenesOverlay).
struct PauseScenesView: View {
    let request: PlaybackRequest
    let scenes: [String]
    @State private var index = 0
    @State private var hint = false

    private static let hold: UInt64 = 7_000_000_000

    var body: some View {
        ZStack {
            Color.black
            if !scenes.isEmpty {
                DriftingScene(url: scenes[index % scenes.count], goesRight: index.isMultiple(of: 2))
                    .id(index)
                    .transition(.opacity)
            }
            LinearGradient(stops: [
                .init(color: .black.opacity(0.55), location: 0), .init(color: .clear, location: 0.3), .init(color: .black.opacity(0.7), location: 1),
            ], startPoint: .top, endPoint: .bottom)
            LinearGradient(stops: [.init(color: .black.opacity(0.6), location: 0), .init(color: .clear, location: 0.75)],
                           startPoint: .leading, endPoint: .trailing)
            words
        }
        .foregroundStyle(.white)
        .ignoresSafeArea()
        .task(id: scenes) {
            guard scenes.count > 1 else { return }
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
            withAnimation(Motion.playerFade) { hint = true }
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            withAnimation(Motion.playerFade) { hint = false }
        }
    }

    private var facts: String {
        [request.meta.releaseInfo, request.video?.episodeLabel].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " • ")
    }

    private var words: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Paused").font(.system(size: 26, weight: .semibold)).opacity(0.85)
            Spacer()
            Text("You're watching").font(.system(size: 26)).opacity(0.75)
            if let logo = request.meta.logo, !logo.isEmpty {
                RemoteImage(url: logo, contentMode: .fit).frame(maxWidth: 720, maxHeight: 192, alignment: .bottomLeading)
            } else {
                Text(request.meta.name).font(.system(size: 72, weight: .bold)).lineLimit(2)
            }
            if !facts.isEmpty { Text(facts).font(.system(size: 28, weight: .medium)).opacity(0.85) }
            if let title = request.video?.title, !title.isEmpty { Text(title).font(.system(size: 34, weight: .semibold)).lineLimit(1) }
            if let text = request.video?.overview ?? request.meta.description_, !text.isEmpty {
                Text(text).font(.system(size: 26)).opacity(0.8).lineLimit(3).frame(maxWidth: 1000, alignment: .leading)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .overlay(alignment: .bottomTrailing) {
            Label("Press play to resume", systemImage: "play.fill")
                .font(.system(size: 26, weight: .medium))
                .glassBadge(tint: CinemaPlayer.fill, horizontal: 28, vertical: 14)
                .opacity(hint ? 1 : 0)
        }
        .padding(.horizontal, 112)
        .padding(.vertical, 80)
    }
}

/// One still, drifting and growing slowly for as long as it shows.
private struct DriftingScene: View {
    let url: String
    let goesRight: Bool
    @State private var moved = false

    var body: some View {
        GeometryReader { geo in
            let side: CGFloat = goesRight ? 1 : -1
            RemoteImage(url: url, placeholder: false)
                .frame(width: geo.size.width, height: geo.size.height)
                .clipped()
                .scaleEffect(moved ? 1.16 : 1.06)
                .offset(x: geo.size.width * 0.03 * side * (moved ? 1 : -1), y: geo.size.height * 0.01 * side * (moved ? -1 : 1))
        }
        .onAppear { withAnimation(.linear(duration: 11.4)) { moved = true } }
    }
}
