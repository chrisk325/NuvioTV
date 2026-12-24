import NuvioShared

extension NuvioCore {
    /// Asks every source for [target]'s streams; [onUpdate] gets the list as it grows.
    @MainActor
    func loadStreams(for target: StreamTarget, onUpdate: @escaping @MainActor (StreamsUpdate) -> Void) -> CoreSubscription {
        let (season, episode) = UsenetOpener.numbers(target)
        return loadStreams(
            type: target.meta.apiType,
            videoId: target.videoId,
            embedded: target.video?.streams ?? [],
            serverVideoId: target.serverVideoId,
            serverReleased: target.video?.released,
            contentId: target.meta.id,
            season: season,
            episode: episode,
            runtimeMinutes: Int32(RuntimeText.minutes(video: target.video, meta: target.meta)),
            catalogTitle: target.meta.name,
            catalogYear: CatalogYear.of(target.meta)
        ) { value in
            MainActor.assumeIsolated { onUpdate(value) }
        }
    }
}

/// A search for streams the details page starts and the streams page takes over, so nothing is
/// asked twice.
@MainActor
final class StreamLoad {
    let target: StreamTarget
    private(set) var update: StreamsUpdate?
    private(set) var subscription: CoreSubscription?
    var onUpdate: (@MainActor (StreamsUpdate) -> Void)?

    init(target: StreamTarget) { self.target = target }

    func start(_ core: NuvioCore) {
        subscription = core.loadStreams(for: target) { [weak self] value in
            self?.update = value
            self?.onUpdate?(value)
        }
    }

    func cancel() {
        onUpdate = nil
        subscription?.cancel()
        subscription = nil
    }
}
