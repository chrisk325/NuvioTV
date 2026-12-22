package com.nuvio.tv.ui.screens.home.cinema

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.aiometadata.AioMetadataIntegration
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.CatalogRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@Immutable
internal data class CinemaShelvesState(
    val title: String = "",
    val logo: String? = null,
    val colour: Int = 0,
    /** False for a genre, which sits on black; true for an add-on, which keeps the page's grey. */
    val isAddon: Boolean = false,
    /** Loaded shelves in the add-ons' own order; ones that came back empty are left out. */
    val rows: List<CatalogRow> = emptyList(),
    val loading: Boolean = true
)

/** The shelves of one genre across every add-on, or everything one add-on has. */
@HiltViewModel
internal class CinemaShelvesViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val addonRepository: AddonRepository,
    private val catalogRepository: CatalogRepository
) : ViewModel() {
    private val kind: String = savedState["kind"] ?: KIND_GENRE
    private val value: String = savedState["value"] ?: ""

    private val _state = MutableStateFlow(
        CinemaShelvesState(
            title = savedState["title"] ?: "",
            colour = savedState["colour"] ?: 0,
            isAddon = kind == KIND_ADDON
        )
    )
    val state = _state.asStateFlow()
    private var job: Job? = null

    private class Shelf(val addon: Addon, val catalog: CatalogDescriptor, val extras: Map<String, String>)

    init {
        load()
    }

    fun load() {
        job?.cancel()
        _state.update { it.copy(loading = true, rows = emptyList()) }
        job = viewModelScope.launch {
            val addons = addonRepository.getInstalledAddons().first()
            val shelves = if (kind == KIND_ADDON) {
                val addon = addons.firstOrNull { it.baseUrl.hashCode().toString() == value }
                _state.update { it.copy(logo = addon?.logo, title = addon?.displayName ?: it.title) }
                addon?.catalogs.orEmpty().mapNotNull { shelf(addon ?: return@mapNotNull null, it, null) }
            } else if (kind == KIND_MOVIES) {
                addons.enabledAddons().flatMap { addon ->
                    addon.catalogs.filter { it.apiType.equals("movie", ignoreCase = true) }
                        .mapNotNull { shelf(addon, it, null) }
                }
            } else {
                addons.flatMap { addon -> addon.catalogs.mapNotNull { shelf(addon, it, value) } }
            }.take(MAX_SHELVES)

            val found = arrayOfNulls<CatalogRow>(shelves.size)
            val gate = Semaphore(3)
            shelves.mapIndexed { index, shelf ->
                launch {
                    val row = gate.withPermit { fetch(shelf) } ?: return@launch
                    synchronized(found) { found[index] = row }
                    publish(found)
                }
            }.forEach { it.join() }
            publish(found)
            _state.update { it.copy(loading = false) }
        }
    }

    private fun publish(found: Array<CatalogRow?>) {
        val rows = synchronized(found) { found.filterNotNull() }
        // Two add-ons often carry the same list; the second copy adds nothing.
        val seen = HashSet<List<String>>()
        _state.update { state -> state.copy(rows = rows.filter { row -> seen.add(row.items.take(6).map { it.id }) }) }
    }

    /** The catalogue as a shelf, or null when it needs something this page cannot give it. */
    private fun shelf(addon: Addon, catalog: CatalogDescriptor, genre: String?): Shelf? {
        if (catalog.isSearchOnlyCatalog() || catalog.needsIdList()) return null
        if (AioMetadataIntegration.isDiscoverOnly(addon, catalog)) return null
        val genreExtra = catalog.extra.firstOrNull { it.name.equals("genre", ignoreCase = true) }
        if (catalog.extra.any { it.isRequired && it !== genreExtra }) return null
        val option = if (genre != null) {
            genreExtra?.options?.firstOrNull { it.equals(genre, ignoreCase = true) } ?: return null
        } else if (genreExtra?.isRequired == true) {
            genreExtra.defaultValue ?: genreExtra.options?.firstOrNull() ?: return null
        } else {
            null
        }
        return Shelf(addon, catalog, if (option != null) mapOf("genre" to option) else emptyMap())
    }

    private suspend fun fetch(shelf: Shelf): CatalogRow? = runCatching {
        val result = catalogRepository.getCatalog(
            addonBaseUrl = shelf.addon.baseUrl,
            addonId = shelf.addon.id,
            addonName = shelf.addon.displayName,
            catalogId = shelf.catalog.id,
            catalogName = shelf.catalog.name,
            type = shelf.catalog.apiType,
            extraArgs = shelf.extras
        ).first { it !is NetworkResult.Loading }
        (result as? NetworkResult.Success)?.data?.takeIf { it.items.isNotEmpty() }
    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()

    companion object {
        const val KIND_MOVIES = "movies"
        const val KIND_GENRE = "genre"
        const val KIND_ADDON = "addon"
        private const val MAX_SHELVES = 14
    }
}
