import NuvioShared
import SwiftUI

/// Picks the engine from settings: mpv (default), AetherEngine, Apple's AVPlayer or an external app.
/// All but the external apps share one screen.
struct PlayerContainer: View {
    @EnvironmentObject private var app: AppModel
    let request: PlaybackRequest
    /// Switched from the player's menu: the engine, and what was playing, from where it was.
    @State private var switched: (engine: String, request: PlaybackRequest)?

    var body: some View {
        let engine = switched?.engine ?? app.settings.playerEngine
        let playing = switched?.request ?? request
        Group {
            if request.isTrailer {
                // Trailers are YouTube HLS (video and audio as separate playlists): Apple's player
                // streams them smoothly; mpv stalled every few seconds on the separate audio.
                PlayerScreen(request: request, engine: AppSettings.companion.ENGINE_AVPLAYER)
            } else if request.usenetSource == nil, let external = ExternalPlayer(engine: engine) {
                // (Usenet plays from Nuvio's own engine, which stops while another app is in front.)
                ExternalPlayerScreen(player: external, request: request)
            } else {
                PlayerScreen(request: playing, engine: engine,
                             onSwitchEngine: { next, current in switched = (engine: next, request: current) })
                    .id(engine)
            }
        }
        // A Home hero trailer stops before anything plays.
        .onAppear { NotificationCenter.default.post(name: .nuvioPlaybackWillStart, object: nil) }
        // A Usenet session ends with its player.
        .onDisappear {
            if request.usenetSource != nil { app.core.usenet.engine.release(url: request.url) }
        }
    }
}

/// The player: the Android app's Cinema controls over whichever engine plays.
struct PlayerScreen: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let request: PlaybackRequest
    let onSwitchEngine: ((String, PlaybackRequest) -> Void)?

    @StateObject private var model: PlayerModel
    @StateObject private var preview = SeekPreviewer()

    init(request: PlaybackRequest, engine: String, onSwitchEngine: ((String, PlaybackRequest) -> Void)? = nil) {
        self.request = request
        self.onSwitchEngine = onSwitchEngine
        _model = StateObject(wrappedValue: PlayerModel(engine: engine))
    }

    @State private var controlsVisible = false
    @State private var menu: PlayerControl?
    @State private var menuPath: [String] = []
    @State private var tray: PlayerTray?
    @State private var person: TmdbPersonDetail?
    /// The pause screen is up.
    @State private var scenesShown = false
    @State private var castSelection = SceneCastSelection()
    /// The remote is on the people in the scene, over the controls.
    @State private var onCast = false
    /// The skip button has been up for a while without being used.
    @State private var skipExpired = false
    @State private var scrub: Double?
    @State private var scrubBase: Double = 0
    /// Arrow presses following each other quickly (the button is held): bigger steps.
    @State private var repeats = 0
    @State private var lastStep = Date.distantPast
    @State private var hideTask: Task<Void, Never>?
    @State private var restTask: Task<Void, Never>?
    @State private var commitTask: Task<Void, Never>?
    /// Closes the player a few seconds after playback fails.
    @State private var errorCloseTask: Task<Void, Never>?
    @State private var errorCountdown = 0
    private static let errorCloseSeconds = 5
    @FocusState private var focus: PlayerFocus?

    private var seekStep: Double { Double(app.settings.seekStepSeconds) }
    private var current: PlaybackRequest { model.request ?? request }
    private var isLive: Bool { current.isLive }
    private var hasError: Bool { model.errorMessage != nil }
    private var showsControls: Bool { controlsVisible && !hasError && !model.isStarting && !scenesShown }
    private var showsSkip: Bool {
        model.activeSkipSegment != nil && menu == nil && tray == nil && !scenesShown && !model.isStarting && !hasError
            && (controlsVisible || !skipExpired)
    }
    /// At its end a video stands still too: that is no pause.
    private var hasEnded: Bool { model.duration > 0 && model.position >= model.duration - 1 }
    /// Who is in the scene, over the controls as soon as the video is paused.
    private var showsCast: Bool {
        guard let cast = model.sceneCast, !cast.isEmpty else { return false }
        return showsControls && model.isPaused && !model.isBuffering && !hasEnded && !isLive
            && menu == nil && tray == nil && scrub == nil && !showsNext
    }
    private var showsNext: Bool { model.showNextPrompt && menu == nil && tray == nil && !scenesShown && !hasError && !model.isStarting }

    var body: some View {
        watched
            .onAppear {
                model.start(request, core: app.core)
                focus = .catcher
                // The controls come up once the video is showing (see isStarting below).
                if !model.isStarting { showControls() }
            }
            .onDisappear {
                cancelErrorClose()
                hideTask?.cancel()
                restTask?.cancel()
                commitTask?.cancel()
                preview.close()
                model.stop()
            }
            .onPlayPauseCommand {
                guard !hasError else { return }
                model.togglePause()
                if !controlsVisible { showControls() }
            }
            .onExitCommand(perform: leave)
    }

    /// The cards of who is in the scene.
    private var casting: some View {
        animated
            .onChange(of: model.sceneCast == nil) { _, gone in
                // Each scene opens on the first person in it.
                if gone { castSelection = SceneCastSelection() }
            }
            .onChange(of: focus) { _, focus in
                if focus == .sceneCast { onCast = true }
            }
            .onChange(of: showsCast) { _, shows in
                // They went away under the remote.
                if !shows, onCast { leaveCast(to: .timeline) }
            }
    }

    private var watched: some View {
        casting
            .onChange(of: model.isStarting) { _, starting in
                if !starting && !hasError { showControls() }
            }
            .onChange(of: model.errorMessage) { _, message in
                if message != nil { showError() } else { cancelErrorClose() }
            }
            .onChange(of: model.isPaused) { _, paused in
                if paused {
                    model.loadScenes()
                    if !controlsVisible && !model.isStarting && !hasError { showControls() }
                } else {
                    scenesShown = false
                    model.stopSceneCast()
                }
                rest()
            }
            .onChange(of: focus) { _, _ in rest() }
            .onChange(of: model.activeSkipSegment?.startSeconds) { _, _ in skipExpired = false }
            .onChange(of: showsNext) { _, shows in
                if shows && !controlsVisible {
                    DispatchQueue.main.async { focus = .next }
                } else if !shows && !controlsVisible && !hasError {
                    DispatchQueue.main.async { focus = .catcher }
                }
            }
            .onChange(of: showsSkip) { _, shows in
                if shows && !controlsVisible && !showsNext {
                    DispatchQueue.main.async { focus = .skip }
                } else if !shows && !controlsVisible && !hasError && !showsNext {
                    DispatchQueue.main.async { focus = .catcher }
                }
            }
            // The button leaves by itself after ten seconds, and comes back with the controls.
            .task(id: "\(model.activeSkipSegment?.startSeconds ?? -1)|\(controlsVisible)") {
                guard model.activeSkipSegment != nil, !controlsVisible, !skipExpired else { return }
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                if !Task.isCancelled { skipExpired = true }
            }
    }

    private var animated: some View {
        layers
            .animation(.linear(duration: model.isStarting ? 0.25 : 0.2), value: model.isStarting)
            .animation(Motion.playerFade, value: showsControls)
            .animation(Motion.skipFade, value: showsSkip)
            .animation(.easeInOut(duration: showsCast ? 0.5 : 0.25), value: showsCast)
            .animation(.easeOut(duration: 0.26), value: showsNext)
            .animation(.easeInOut(duration: scenesShown ? 0.9 : 0.3), value: scenesShown)
            .animation(Motion.playerFade, value: model.autoSkipNotice)
    }

    private var layers: some View {
        ZStack {
            PlayerVideoView(backend: model.controller, onScrub: handleSwipe)
                .ignoresSafeArea()
                .background(WindowReader { window in
                    // Only remember a real window; leaving the screen reports nil.
                    if let window { model.window = window }
                })

            if scenesShown {
                PauseScreen(request: current, scenes: model.scenes ?? [], showsScenes: app.settings.pauseScenes,
                            sceneCast: model.sceneCast, selection: castSelection)
                    .transition(.opacity)
                    .allowsHitTesting(false)
            }

            // Invisible focus target while the controls are hidden.
            Button(action: pressWhileHidden) { Color.clear }
                .buttonStyle(InvisibleButtonStyle())
                .focused($focus, equals: .catcher)
                .onMoveCommand(perform: moveWhileHidden)
                .disabled(showsControls || menu != nil || hasError)
                .ignoresSafeArea()

            if model.isBuffering && !model.isPaused && !hasError && !model.isStarting {
                ProgressView().scaleEffect(1.6)
                    .padding(44)
                    .liquidGlass(in: Circle(), tint: .black.opacity(0.2))
                    .transition(.opacity)
            }

            if showsControls {
                controls
                    .transition(.opacity)
            } else {
                floating.padding(.bottom, 110).padding(.horizontal, CinemaPlayer.side)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
                    .ignoresSafeArea()
            }

            if showsCast, let cast = model.sceneCast {
                PauseSceneCast(state: cast, selection: castSelection, isFocused: onCast)
                    .allowsHitTesting(false)
                    .overlay {
                        // Takes the presses for all of them.
                        Button(action: pressCast) { Color.clear }
                            .buttonStyle(InvisibleButtonStyle())
                            .focused($focus, equals: .sceneCast)
                            .onMoveCommand(perform: moveOnCast)
                    }
                    .padding(.trailing, CinemaPlayer.side)
                    .padding(.bottom, 294)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                    .ignoresSafeArea()
                    .transition(.opacity)
            }

            if let menu, showsControls {
                PlayerMenuView(model: model, menu: menu, request: current, path: $menuPath, focus: $focus,
                               onSwitchEngine: engineSwitch, onClose: closeMenu)
                    .padding(.trailing, 44 + 90 * CGFloat(menuPlace(menu)))
                    .padding(.bottom, 294)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                    .ignoresSafeArea()
                    .transition(.asymmetric(insertion: .opacity, removal: .opacity.combined(with: .scale(scale: 0.9, anchor: .bottomTrailing))))
            }

            if let notice = model.autoSkipNotice {
                Text(notice)
                    .font(.system(size: 26, weight: .semibold))
                    .lineLimit(2)
                    .glassBadge(tint: CinemaPlayer.fill, horizontal: 28, vertical: 14)
                    .padding(60)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                    .transition(.opacity)
                    .allowsHitTesting(false)
            }

            // Opening a stream (loading, frame-rate / HDR switch, first frames): a cover instead of a
            // frozen first frame; the video appears once it is really playing.
            if model.isStarting && !hasError {
                CinemaLoadingCover(request: current, message: model.fallbackMessage)
                    .transition(.opacity)
                    .allowsHitTesting(false)
            } else if let message = model.fallbackMessage, !hasError {
                // Another source is being prepared, or a failed release replaced by the next one.
                VStack(spacing: 18) {
                    ProgressView()
                    Text(message).font(.headline).multilineTextAlignment(.center)
                }
                .padding(40)
                .glassPanel(tint: .black.opacity(0.35))
                .allowsHitTesting(false)
            }

            if let error = model.errorMessage { errorOverlay(error) }
        }
    }

    // MARK: Controls

    private var buttons: [PlayerControl] {
        var list: [PlayerControl] = []
        if isLive { list.append(.playPause) }
        if current.tracksProgress {
            list.append(.sources)
            if current.video != nil { list.append(.episodes) }
        }
        if !current.isTrailer || !model.subtitleTracks.isEmpty { list.append(.subtitles) }
        if !current.isTrailer || model.audioTracks.count > 1 { list.append(.audio) }
        list.append(.more)
        return list
    }

    /// How many buttons are to the right of the one [menu] belongs to.
    private func menuPlace(_ menu: PlayerControl) -> Int {
        let list = buttons
        return list.firstIndex(of: menu).map { list.count - 1 - $0 } ?? 0
    }

    private var isOnTimeline: Bool { focus == .timeline || focus == nil }

    private var controls: some View {
        VStack(alignment: .leading, spacing: 0) {
            Spacer(minLength: 0)
            floating.padding(.bottom, 30)
            HStack(alignment: .bottom, spacing: 40) {
                CinemaTitle(model: model, request: current)
                    // A long title ends before the cards.
                    .frame(maxWidth: showsCast ? 1920 - 2 * CinemaPlayer.side - PauseSceneCast.width - 48 : nil, alignment: .leading)
                    .opacity(scrub == nil ? 1 : 0)
                    .animation(.linear(duration: 0.2), value: scrub == nil)
                Spacer(minLength: 0)
                roundButtons
            }
            .padding(.bottom, 23)
            timeline
            if current.tracksProgress {
                PlayerTrays(model: model, request: current, open: $tray, person: $person, focus: $focus, onUp: leaveTrays)
                    .opacity(menu == nil ? 1 : 0.5)
            } else {
                Color.clear.frame(height: 50)
            }
        }
        .padding(.horizontal, CinemaPlayer.side)
        .background(alignment: .bottom) {
            LinearGradient(colors: [.clear, .black.opacity(0.8)], startPoint: .top, endPoint: .bottom)
                .frame(height: tray == nil ? 486 : 840)
                .allowsHitTesting(false)
        }
        // On the cards every direction is theirs.
        .disabled(menu != nil || onCast)
        .ignoresSafeArea()
    }

    private var roundButtons: some View {
        HStack(spacing: 32) {
            ForEach(buttons, id: \.self) { button in
                roundButton(button)
                    .focused($focus, equals: .control(button))
                    .onMoveCommand { direction in
                        if direction == .down { move(to: .timeline) }
                        guard direction == .up else { return }
                        if showsCast { enterCast() } else if showsNext { move(to: .next) } else if showsSkip { move(to: .skip) }
                    }
            }
        }
        .focusSection()
        .overlay(alignment: .bottomTrailing) {
            if focus == .control(.subtitles), menu == nil {
                Text("Hold to turn subtitles on or off")
                    .font(.system(size: 22))
                    .fixedSize()
                    .glassBadge(tint: .black.opacity(0.5), horizontal: 18, vertical: 6)
                    .offset(y: 54)
                    .transition(.opacity)
            }
        }
        .animation(.linear(duration: focus == .control(.subtitles) ? 0.16 : 0.11), value: focus == .control(.subtitles))
    }

    @ViewBuilder
    private func roundButton(_ button: PlayerControl) -> some View {
        let isFocused = focus == .control(button)
        switch button {
        case .playPause:
            CinemaRoundButton(title: model.isPaused ? "Play" : "Pause", icon: model.isPaused ? "play.fill" : "pause.fill", isFocused: isFocused) {
                model.togglePause()
            }
        case .sources:
            CinemaRoundButton(title: "Sources", icon: "square.stack.3d.up", isFocused: isFocused, isOpen: menu == button) { open(button) }
        case .episodes:
            CinemaRoundButton(title: "Episodes", icon: "list.and.film", isFocused: isFocused, isOpen: menu == button) { open(button) }
        case .subtitles:
            CinemaRoundButton(title: "Subtitles", icon: model.subtitleTracks.contains(where: \.isSelected) ? "captions.bubble.fill" : "captions.bubble",
                              isFocused: isFocused, isOpen: menu == button) { open(button) }
                .environment(\.onHold, { model.toggleSubtitles() })
        case .audio:
            CinemaRoundButton(title: "Audio", icon: "waveform", isFocused: isFocused, isOpen: menu == button) { open(button) }
        case .more:
            CinemaRoundButton(title: "More", icon: "ellipsis", isFocused: isFocused, isOpen: menu == button) { open(button) }
        }
    }

    private var timeline: some View {
        Button(action: pressTimeline) {
            if isLive {
                CinemaLiveLine(canRewind: model.canRewindLive, isDimmed: !isOnTimeline)
                    .id(current.id)
            } else {
                CinemaTimeline(clock: model.clock, preview: preview, scrub: scrub, isPaused: model.isPaused, isDimmed: !isOnTimeline,
                               showsPreview: app.settings.seekPreviews && !current.isTrailer && current.usenetSource == nil)
            }
        }
        .buttonStyle(InvisibleButtonStyle())
        .focused($focus, equals: .timeline)
        .onMoveCommand(perform: moveOnTimeline)
    }

    /// The skip button and the next episode, above the controls or alone at the bottom.
    private var floating: some View {
        HStack(alignment: .bottom) {
            // It steps aside for what stands on the right.
            if showsSkip, showsNext || showsCast { skipButton }
            Spacer(minLength: 0)
            if showsNext {
                CinemaNextCard(model: model, autoPlays: app.settings.autoPlayNextEpisode, focus: $focus)
                    .transition(.asymmetric(insertion: .opacity.combined(with: .offset(x: 420)),
                                            removal: .opacity.combined(with: .offset(x: 420))))
            } else if showsSkip, !showsCast {
                skipButton
            }
        }
        .focusSection()
        .disabled(menu != nil)
    }

    @ViewBuilder
    private var skipButton: some View {
        if let segment = model.activeSkipSegment {
            Button(segment.label) { model.skip(segment) }
                .buttonStyle(CinemaPillStyle())
                .focused($focus, equals: .skip)
                .onMoveCommand { direction in
                    if controlsVisible {
                        if direction == .down { move(to: .control(buttons[0])) }
                    } else {
                        moveWhileHidden(direction)
                    }
                }
                .transition(.opacity.combined(with: .scale(scale: 0.8)))
        }
    }

    // MARK: Menus

    private var engineSwitch: ((String) -> Void)? {
        // A Usenet session belongs to the player that opened it.
        guard let onSwitchEngine, current.usenetSource == nil else { return nil }
        return { engine in
            if let playing = model.handover { onSwitchEngine(engine, playing) }
        }
    }

    private func open(_ button: PlayerControl) {
        hideTask?.cancel()
        restTask?.cancel()
        menuPath = []
        if button == .sources { model.loadChoices(for: current.video) }
        withAnimation(Motion.menuOpen) { menu = button }
    }

    private func closeMenu() {
        guard let button = menu else { return }
        withAnimation(Motion.menuClose) { menu = nil }
        menuPath = []
        move(to: .control(button))
    }

    /// Focus moves once the views it can go to are back.
    private func move(to target: PlayerFocus) {
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { focus = target }
    }

    private func leaveTrays() {
        closeTray()
        move(to: .timeline)
    }

    private func closeTray() {
        withAnimation(.easeIn(duration: 0.22)) {
            tray = nil
            person = nil
        }
    }

    // MARK: Errors

    private func errorOverlay(_ message: String) -> some View {
        ZStack {
            Color.black.opacity(0.85).ignoresSafeArea()
            VStack(spacing: 30) {
                MessageView(title: "Playback failed", message: message)
                    .frame(maxHeight: 500)
                Button(errorCountdown > 0 ? "Back (\(errorCountdown))" : "Back") { leaveAfterError() }
                    .focused($focus, equals: .errorBack)
            }
            .focusSection()
        }
    }

    /// Playback failed: nothing else on screen takes the remote, Back is focused, and the player
    /// closes by itself after a few seconds.
    private func showError() {
        hideTask?.cancel()
        menu = nil
        tray = nil
        scenesShown = false
        controlsVisible = false
        onCast = false
        scrub = nil
        restTask?.cancel()
        focus = .errorBack
        errorCloseTask?.cancel()
        errorCountdown = Self.errorCloseSeconds
        errorCloseTask = Task { @MainActor in
            while errorCountdown > 0 {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if Task.isCancelled { return }
                errorCountdown -= 1
            }
            leaveAfterError()
        }
        // Focus moves once the overlay is on screen.
        DispatchQueue.main.async { focus = .errorBack }
    }

    private func cancelErrorClose() {
        errorCloseTask?.cancel()
        errorCloseTask = nil
        errorCountdown = 0
    }

    private func leaveAfterError() {
        cancelErrorClose()
        CardExpand.shared.fade { dismiss() }
    }

    // MARK: Showing and hiding

    private func showControls() {
        scenesShown = false
        onCast = false
        controlsVisible = true
        move(to: .timeline)
        rest()
    }

    private func hideControls() {
        hideTask?.cancel()
        controlsVisible = false
        onCast = false
        tray = nil
        person = nil
        preview.close()
        focus = showsNext ? .next : (showsSkip ? .skip : .catcher)
    }

    /// How long the paused player is left alone before the pause screen comes up.
    private static let pauseScreenDelay = 10.0

    /// Whether something is open or going on that the pause screen would cover.
    private var holdsPauseScreen: Bool {
        hasEnded || menu != nil || tray != nil || person != nil || scrub != nil
            || model.fallbackMessage != nil || model.isStarting || hasError
    }

    /// The remote was used: the controls stay for five more seconds; paused, they give way to the
    /// pause screen after ten.
    private func rest() {
        hideTask?.cancel()
        restTask?.cancel()
        guard !hasError else { return }
        if model.isPaused {
            guard app.settings.pauseOverlay, !isLive, !current.isTrailer, !scenesShown else { return }
            model.findSceneCast()
            restTask = Task { @MainActor in
                // What is open now only puts it off: the wait starts over once that is closed.
                var alone = 0.0
                while alone < Self.pauseScreenDelay {
                    try? await Task.sleep(nanoseconds: 250_000_000)
                    guard !Task.isCancelled, model.isPaused else { return }
                    alone = holdsPauseScreen ? 0 : alone + 0.25
                }
                scenesShown = true
                hideControls()
            }
        } else if controlsVisible {
            hideTask = Task { @MainActor in
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                guard !Task.isCancelled, !model.isPaused, menu == nil, tray == nil, scrub == nil else { return }
                hideControls()
            }
        }
    }

    /// Menu closes what is open, one thing at a time, then the player.
    private func leave() {
        if hasError {
            leaveAfterError()
        } else if menu != nil {
            if menuPath.isEmpty {
                closeMenu()
            } else {
                withAnimation(Motion.fade) { _ = menuPath.removeLast() }
            }
        } else if person != nil {
            withAnimation(Motion.fade) { person = nil }
        } else if tray != nil {
            let last = tray
            closeTray()
            if let last { move(to: .tray(last)) }
        } else if scrub != nil {
            commitTask?.cancel()
            scrub = nil
            rest()
        } else if scenesShown {
            showControls()
        } else if onCast {
            leaveCast(to: .timeline)
        } else if showsNext && !controlsVisible {
            model.nextPromptDismissed = true
        } else if showsControls && !model.isPaused {
            hideControls()
        } else {
            CardExpand.shared.fade { dismiss() }
        }
    }

    // MARK: Input

    private func pressWhileHidden() {
        guard !model.isStarting else { return }
        if scenesShown, usedByCast() { return }
        showControls()
    }

    /// A press on the people in the scene; false when it does nothing there.
    private func usedByCast() -> Bool {
        switch castSelection.press(model.sceneCast) {
        case .unused: return false
        case .used: break
        case .button(let button): model.pressSceneCast(button)
        case .pick(let card, let person): model.pickSceneCast(card, person)
        }
        return true
    }

    /// Left and right go along the people in the scene, up and down through what their card offers;
    /// false when there is nothing that way.
    private func movedOnCast(_ direction: MoveCommandDirection) -> Bool {
        switch direction {
        case .left, .right: return castSelection.move(forward: direction == .right, model.sceneCast)
        case .up, .down: return castSelection.step(down: direction == .down, model.sceneCast)
        default: return false
        }
    }

    // Over the controls the cards do what they do on the pause screen; down goes back to the buttons.

    private func enterCast() {
        onCast = true
        move(to: .sceneCast)
    }

    private func leaveCast(to target: PlayerFocus) {
        onCast = false
        if showsControls { move(to: target) }
    }

    private func pressCast() {
        if usedByCast() { return rest() }
        // The cards go away with the pause.
        leaveCast(to: .timeline)
        model.togglePause()
    }

    private func moveOnCast(_ direction: MoveCommandDirection) {
        if !movedOnCast(direction) {
            if direction == .down { leaveCast(to: .control(buttons[0])) }
            if direction == .up, showsSkip { leaveCast(to: .skip) }
        }
        rest()
    }

    private func pressTimeline() {
        if let target = scrub {
            commit(target)
        } else {
            model.togglePause()
            rest()
        }
    }

    private func moveWhileHidden(_ direction: MoveCommandDirection) {
        guard !model.isStarting, !hasError else { return }
        if scenesShown {
            // What the people in the scene have no use for brings the controls back.
            if !movedOnCast(direction) { showControls() }
            return
        }
        if isLive {
            // Up / down change the channel; left / right only bring up the controls, or skip within
            // AetherEngine's timeshift window.
            switch direction {
            case .up: model.zap(by: -1)
            case .down: model.zap(by: 1)
            default:
                rewindLive(direction)
                showControls()
            }
            return
        }
        showControls()
        if direction == .left || direction == .right { step(direction) }
    }

    private func moveOnTimeline(_ direction: MoveCommandDirection) {
        switch direction {
        case .up:
            guard let first = buttons.first else { return }
            move(to: .control(first))
        case .down:
            if current.tracksProgress { move(to: .tray(.info)) }
        default:
            if isLive { rewindLive(direction) } else { step(direction) }
        }
        rest()
    }

    private func rewindLive(_ direction: MoveCommandDirection) {
        guard model.canRewindLive, direction == .left || direction == .right else { return }
        model.seek(by: direction == .left ? -seekStep : seekStep)
    }

    /// Presses add up to one seek, made shortly after the last; held, the steps grow.
    private func step(_ direction: MoveCommandDirection) {
        guard model.duration > 0, model.duration.isFinite, model.position.isFinite else { return }
        let now = Date()
        repeats = now.timeIntervalSince(lastStep) < 0.3 ? repeats + 1 : 0
        lastStep = now
        let factor: Double = repeats >= 15 ? 6 : (repeats >= 8 ? 3 : (repeats >= 3 ? 2 : 1))
        let base = scrub ?? model.position
        scrubTo(base + (direction == .left ? -1 : 1) * seekStep * factor)
        commitSoon()
    }

    private func handleSwipe(_ dx: CGFloat, _ state: UIGestureRecognizer.State) {
        guard !isLive, !model.isStarting, menu == nil, !scenesShown, model.duration > 0, model.duration.isFinite,
              focus == .timeline || focus == .catcher else { return }
        switch state {
        case .began:
            scrubBase = scrub ?? model.position
        case .changed:
            // A full swipe across the touch surface ≈ 10 % of the runtime (min 2 minutes).
            guard abs(dx) > 0.02 || scrub != nil else { return }
            if !controlsVisible { showControls() }
            commitTask?.cancel()
            scrubTo(scrubBase + Double(dx) * max(120, model.duration * 0.1))
        case .ended, .cancelled:
            if scrub != nil { commitSoon() }
        default:
            break
        }
    }

    private func scrubTo(_ seconds: Double) {
        let target = min(max(0, seconds), max(model.duration - 1, 0))
        scrub = target
        preview.show(target, of: current, settings: app.settings)
    }

    private func commitSoon() {
        commitTask?.cancel()
        commitTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 1_600_000_000)
            guard !Task.isCancelled, let target = scrub else { return }
            commit(target)
        }
    }

    private func commit(_ target: Double) {
        commitTask?.cancel()
        model.seek(to: target)
        scrub = nil
        rest()
    }
}

/// Button that keeps focus/select behaviour but draws nothing extra.
struct InvisibleButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.contentShape(Rectangle())
    }
}

/// Gives the player model access to its UIWindow (for display criteria / match content).
struct WindowReader: UIViewRepresentable {
    let onWindow: (UIWindow?) -> Void

    func makeUIView(context: Context) -> UIView {
        let view = WindowReaderView()
        view.onWindow = onWindow
        return view
    }

    func updateUIView(_ uiView: UIView, context: Context) {}

    final class WindowReaderView: UIView {
        var onWindow: ((UIWindow?) -> Void)?
        override func didMoveToWindow() {
            super.didMoveToWindow()
            onWindow?(window)
        }
    }
}
