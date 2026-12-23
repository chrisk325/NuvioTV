import SwiftUI
import NuvioShared

/// A title's Trakt comments: of the whole title, or of one episode.
@MainActor
final class CommentsModel: ObservableObject {
    @Published private(set) var items: [TraktComment] = []
    @Published private(set) var isLoading = false
    @Published private(set) var isLoadingMore = false
    @Published private(set) var failed = false
    /// nil: comments on the title itself.
    @Published private(set) var episode: Video?
    private var page: Int32 = 0
    private var hasMore = false
    var hasStarted: Bool { request > 0 }
    /// Goes up with every new request, so a late answer to an older one is dropped.
    private var request = 0

    func load(_ meta: Meta, episode: Video?, core: NuvioCore, refresh: Bool = false) async {
        request += 1
        let mine = request
        self.episode = episode
        items = []
        page = 0
        hasMore = false
        failed = false
        isLoading = true
        isLoadingMore = false
        let result = try? await core.trakt.comments(meta: meta, episode: episode, page: 1, refresh: refresh)
        guard mine == request else { return }
        isLoading = false
        guard let result else {
            failed = true
            return
        }
        items = result.items
        page = 1
        hasMore = result.hasMore
    }

    func loadMore(_ meta: Meta, core: NuvioCore) async {
        guard hasMore, !isLoading, !isLoadingMore else { return }
        let mine = request
        isLoadingMore = true
        let result = try? await core.trakt.comments(meta: meta, episode: episode, page: page + 1, refresh: false)
        guard mine == request else { return }
        isLoadingMore = false
        guard let result else { return }
        let known = Set(items.map(\.id))
        items += result.items.filter { !known.contains($0.id) }
        page += 1
        hasMore = result.hasMore
    }
}

/// "Comments" on the details page: for a show, whose comments to list, then a row of cards.
struct CommentsRow: View {
    @EnvironmentObject private var app: AppModel
    let meta: Meta
    @ObservedObject var model: CommentsModel
    /// The show's episodes; empty for a movie (no Show / Episode choice).
    let episodes: [Video]
    /// The episode the Episode tab starts on.
    let suggestedEpisode: Video?
    let focus: FocusState<DetailFocus?>.Binding
    let onFocus: (Int) -> Void
    let onMoveUp: () -> Void
    let onOpen: (Int) -> Void
    @State private var showPicker = false

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 18) {
                Image("rating_trakt")
                    .resizable()
                    .scaledToFit()
                    .frame(height: 44)
                    .accessibilityLabel("Trakt")
                Text("Comments").font(.system(size: 38, weight: .bold))
            }
            .padding(.horizontal, 80)
            Text(model.episode?.episodeLabel.map { "Reviews from Trakt for \($0)" } ?? "Reviews from Trakt")
                .font(.system(size: 26))
                .foregroundStyle(.white.opacity(0.6))
                .padding(.horizontal, 80)
            if !episodes.isEmpty { modes }
            content
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .sheet(isPresented: $showPicker) {
            CommentEpisodePicker(meta: meta, episodes: episodes, selected: model.episode) { video in
                showPicker = false
                if let video { load(video) }
            }
        }
    }

    private func load(_ episode: Video?, refresh: Bool = false) {
        Task { await model.load(meta, episode: episode, core: app.core, refresh: refresh) }
    }

    private var modes: some View {
        HStack(spacing: 24) {
            Button("Show") { if model.episode != nil { load(nil) } }
                .buttonStyle(SeasonTabStyle(isSelected: model.episode == nil))
                .focused(focus, equals: .item(.comments, DetailFocus.controls))
                .onMoveUp(onMoveUp)
            Button(model.episode?.episodeLabel.map { "Change Episode (\($0))" } ?? "Episode") {
                if model.episode == nil { load(suggestedEpisode ?? episodes.first) } else { showPicker = true }
            }
            .buttonStyle(SeasonTabStyle(isSelected: model.episode != nil))
            .onMoveUp(onMoveUp)
        }
        .padding(.horizontal, 80)
        .padding(.vertical, 14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .focusSection()
    }

    /// With the Show / Episode buttons above, Up goes to them by itself.
    private var cardMoveUp: (() -> Void)? { episodes.isEmpty ? onMoveUp : nil }

    @ViewBuilder
    private var content: some View {
        if model.isLoading {
            GlassSpinner().padding(.horizontal, 80).padding(.vertical, 30)
        } else if model.failed {
            HStack(spacing: 30) {
                Text("Couldn't load Trakt reviews right now.").foregroundStyle(.white.opacity(0.7))
                Button("Retry") { load(model.episode, refresh: true) }
                    .focused(focus, equals: .item(.comments, 0))
                    .onMoveUp(cardMoveUp)
            }
            .padding(.horizontal, 80)
            .padding(.vertical, 20)
        } else if model.items.isEmpty {
            Text("No Trakt reviews available yet.")
                .foregroundStyle(.white.opacity(0.7))
                .padding(.horizontal, 80)
                .padding(.vertical, 20)
        } else {
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 32) {
                    ForEach(Array(model.items.enumerated()), id: \.element.id) { index, comment in
                        Button { onOpen(index) } label: {
                            CommentCard(comment: comment)
                                .background(FocusReporter { onFocus(index) })
                        }
                        .buttonStyle(GlassCardStyle(cornerRadius: 30, filled: true, scale: 1.05))
                        .focused(focus, equals: .item(.comments, index))
                        .onMoveUp(cardMoveUp)
                        .onAppear {
                            if index >= model.items.count - 3 { Task { await model.loadMore(meta, core: app.core) } }
                        }
                    }
                    if model.isLoadingMore { GlassSpinner().frame(height: 460) }
                }
                .frame(height: 460)
                .padding(.horizontal, 80)
                .padding(.vertical, 34)
            }
            .focusSection()
        }
    }
}

private struct CommentCard: View {
    let comment: TraktComment

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(spacing: 16) {
                Text(comment.author).font(.system(size: 32, weight: .semibold)).lineLimit(1)
                Spacer(minLength: 0)
                if comment.isReview {
                    Text("Review").font(.system(size: 22, weight: .semibold)).fixedSize().glassBadge()
                }
            }
            Text(comment.isSpoiler ? "Spoiler review. Select to reveal." : comment.text)
                .font(.system(size: 28))
                .lineSpacing(5)
                .foregroundStyle(comment.isSpoiler ? Color.orange : Color.white.opacity(0.75))
                .lineLimit(7)
                .multilineTextAlignment(.leading)
            Spacer(minLength: 0)
            HStack(spacing: 16) {
                if comment.rating > 0 { Text("\(comment.rating)/10") }
                Text("\(comment.likes) likes")
            }
            .font(.system(size: 24, weight: .medium))
            .foregroundStyle(.white.opacity(0.55))
        }
        .padding(36)
        .frame(width: 720, height: 460, alignment: .topLeading)
    }
}

/// One comment over the whole screen. Left and Right go to the comments beside it, Up and Down
/// scroll, Select shows a spoiler, Menu closes.
struct CommentReader: View {
    @EnvironmentObject private var app: AppModel
    let meta: Meta
    @ObservedObject var model: CommentsModel
    @Binding var index: Int
    @FocusState private var isFocused: Bool
    @State private var revealed: Set<Int64> = []
    @State private var scroll: CGFloat = 0
    @State private var textHeight: CGFloat = 0
    @State private var viewport: CGFloat = 1

    private var comment: TraktComment? { model.items.indices.contains(index) ? model.items[index] : nil }

    var body: some View {
        ZStack {
            Color.black.opacity(0.72).ignoresSafeArea()
            if let comment {
                Button { if comment.isSpoiler { revealed.insert(comment.id) } } label: {
                    page(comment)
                        .padding(70)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .glassPanel(cornerRadius: 60, tint: .black.opacity(0.45))
                }
                .buttonStyle(InvisibleButtonStyle())
                .focused($isFocused)
                .onMoveCommand { move($0) }
            }
        }
        .onAppear { DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) { isFocused = true } }
        .onChange(of: index) { _, _ in scroll = 0 }
    }

    private func isHidden(_ comment: TraktComment) -> Bool { comment.isSpoiler && !revealed.contains(comment.id) }

    private func move(_ direction: MoveCommandDirection) {
        switch direction {
        case .left: if index > 0 { withAnimation(.easeOut(duration: 0.2)) { index -= 1 } }
        case .right: next()
        case .up: withAnimation(.easeOut(duration: 0.2)) { scroll = max(0, scroll - 300) }
        case .down: withAnimation(.easeOut(duration: 0.2)) { scroll = min(max(0, textHeight - viewport), scroll + 300) }
        @unknown default: break
        }
    }

    private func next() {
        let from = index
        Task {
            if from + 1 >= model.items.count { await model.loadMore(meta, core: app.core) }
            guard index == from, from + 1 < model.items.count else { return }
            withAnimation(.easeOut(duration: 0.2)) { index = from + 1 }
        }
    }

    private func page(_ comment: TraktComment) -> some View {
        VStack(alignment: .leading, spacing: 24) {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text(comment.author).font(.system(size: 44, weight: .semibold))
                    Spacer()
                    Image("rating_trakt").resizable().scaledToFit().frame(height: 56).accessibilityHidden(true)
                }
                if let username = comment.username {
                    Text("@\(username)").font(.system(size: 30)).foregroundStyle(.white.opacity(0.62))
                }
                Text(labels(comment).joined(separator: " · ")).font(.system(size: 28)).foregroundStyle(.white.opacity(0.72))
            }
            GeometryReader { geo in
                fullText(comment)
                    .offset(y: -scroll)
                    .frame(width: geo.size.width, height: geo.size.height, alignment: .topLeading)
                    .clipped()
                    .onAppear { viewport = geo.size.height }
                    .onChange(of: geo.size.height) { _, height in viewport = height }
            }
            HStack(spacing: 24) {
                Text("\(comment.likes) likes")
                if isHidden(comment) { Text("Press Select to reveal the spoiler.") }
                if model.isLoadingMore { ProgressView() }
            }
            .font(.system(size: 28))
            .foregroundStyle(.white.opacity(0.6))
        }
        .foregroundStyle(.white)
        .multilineTextAlignment(.leading)
        .id(comment.id)
        .transition(.opacity)
    }

    private func fullText(_ comment: TraktComment) -> some View {
        let text = isHidden(comment) ? "Spoiler review. Press Select to reveal." : comment.text
        return Text(text)
            .font(.system(size: Self.textSize(text.count)))
            .lineSpacing(10)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(GeometryReader { geo in
                Color.clear
                    .onAppear { textHeight = geo.size.height }
                    .onChange(of: geo.size.height) { _, height in textHeight = height }
            })
    }

    /// Short comments are set large, long ones small enough to read on.
    private static func textSize(_ length: Int) -> CGFloat {
        switch length {
        case ...160: return 72
        case ...280: return 58
        case ...420: return 48
        case ...650: return 40
        case ...900: return 36
        default: return 32
        }
    }

    private func labels(_ comment: TraktComment) -> [String] {
        var result: [String] = []
        if let episode = model.episode?.episodeLabel { result.append(episode) }
        if comment.isReview { result.append("Review") }
        if comment.isSpoiler { result.append("Spoiler") }
        if comment.rating > 0 { result.append("\(comment.rating)/10") }
        if let date = EpisodeFormat.date(comment.createdAt) { result.append(date) }
        return result
    }
}

/// Which episode's comments to list.
private struct CommentEpisodePicker: View {
    let meta: Meta
    let episodes: [Video]
    let selected: Video?
    let onPick: (Video?) -> Void
    @State private var season: Int32?

    var body: some View {
        let seasons = meta.seasons().map { $0.int32Value }
        let shown = season ?? selected?.season?.int32Value ?? seasons.first ?? 1
        VStack(alignment: .leading, spacing: 20) {
            Text("Choose Episode").font(.title2).bold()
            Text("Pick an episode to view its Trakt reviews").foregroundStyle(.secondary)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 16) {
                    ForEach(seasons, id: \.self) { number in
                        Button(number == 0 ? "Specials" : "Season \(number)") { season = number }
                            .buttonStyle(SeasonTabStyle(isSelected: number == shown))
                    }
                }
                .padding(20)
            }
            .focusSection()
            ScrollView {
                LazyVStack(spacing: 14) {
                    ForEach(episodes.filter { $0.season?.int32Value == shown }, id: \.id) { video in
                        Button { onPick(video) } label: {
                            Text([video.episodeLabel, video.title].compactMap { $0 }.joined(separator: "  ")).lineLimit(1)
                        }
                        .buttonStyle(GlassRowButtonStyle(isSelected: video.id == selected?.id))
                    }
                }
                .padding(20)
            }
            .frame(height: 620)
            .focusSection()
        }
        .padding(60)
        .frame(width: 1200)
        .glassPanel(cornerRadius: 48)
        .onExitCommand { onPick(nil) }
    }
}
