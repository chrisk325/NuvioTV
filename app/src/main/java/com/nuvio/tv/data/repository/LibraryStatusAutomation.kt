package com.nuvio.tv.data.repository

import android.util.Log
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.LibraryPreferences
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.domain.model.LibraryStatusRules
import com.nuvio.tv.domain.model.SavedLibraryItem
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.domain.repository.WatchProgressRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the Nuvio library's statuses in step with what is watched: a film finished moves to
 * Completed, a show started moves to Watching and a show finished moves to Completed. A status
 * picked by hand after the title was last watched is left as it is (see [LibraryStatusRules]).
 */
@Singleton
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class LibraryStatusAutomation @Inject constructor(
    private val libraryPreferences: LibraryPreferences,
    private val watchProgressRepository: WatchProgressRepository,
    private val watchedSeriesStateHolder: WatchedSeriesStateHolder,
    private val profileManager: ProfileManager,
    private val libraryRepository: LibraryRepositoryImpl
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            profileManager.activeProfileId
                .flatMapLatest { profileId ->
                    combine(
                        libraryPreferences.libraryItems,
                        watchProgressRepository.allProgress.distinctUntilChanged(),
                        watchProgressRepository.watchedItems.distinctUntilChanged(),
                        watchedSeriesStateHolder.fullyWatchedSeriesIds
                    ) { items, progress, watched, fullyWatched ->
                        StatusInputs(profileId, items, progress, watched, fullyWatched)
                    }
                }
                .debounce(DEBOUNCE_MS)
                .map { inputs ->
                    inputs.profileId to LibraryStatusRules.changes(
                        items = inputs.items,
                        progress = inputs.progress,
                        watched = inputs.watched,
                        fullyWatchedSeriesIds = inputs.fullyWatchedSeriesIds
                    )
                }
                .filter { (_, changes) -> changes.isNotEmpty() }
                .distinctUntilChanged()
                .collect { (profileId, changes) ->
                    if (profileManager.activeProfileId.value != profileId) return@collect
                    try {
                        val affected = libraryPreferences.setStatuses(changes, profileId)
                        if (affected > 0) {
                            Log.i(TAG, "Updated $affected library statuses for profile $profileId")
                            libraryRepository.triggerRemoteSync(profileId)
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(TAG, "Failed to update library statuses for profile $profileId", error)
                    }
                }
        }
    }

    private data class StatusInputs(
        val profileId: Int,
        val items: List<SavedLibraryItem>,
        val progress: List<WatchProgress>,
        val watched: List<WatchedItem>,
        val fullyWatchedSeriesIds: Set<String>
    )

    private companion object {
        const val TAG = "LibraryStatusAutomation"
        const val DEBOUNCE_MS = 1_500L
    }
}
