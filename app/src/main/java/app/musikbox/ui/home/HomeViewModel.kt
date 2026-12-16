package app.musikbox.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.musikbox.AppContainer
import app.musikbox.data.PlaylistSort
import app.musikbox.data.PlaylistSortFields
import app.musikbox.data.SyncState
import app.musikbox.data.inDownloadList
import app.musikbox.data.sortedForPlaylists
import app.musikbox.data.local.PlaylistItem
import app.musikbox.data.settings.downloadRules
import app.musikbox.ui.downloads.DownloadsSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class PlaylistFilter(val label: String) { All("All"), Mine("Mine"), Offline("Offline") }

data class HomeUiState(
    val loaded: Boolean = false,
    val recent: List<PlaylistItem> = emptyList(),
    /** ⭐ starred songs as a list; null before the first sync. */
    val liked: PlaylistItem? = null,
    /** The tracks pool, in a card of its own under the liked songs; null when the server has none. */
    val pool: PlaylistItem? = null,
    /** Pool songs that came since it was last looked at. */
    val poolNew: Int = 0,
    /** Bookmarked playlists. */
    val saved: List<PlaylistItem> = emptyList(),
    val playlists: List<PlaylistItem> = emptyList(),
    val totalPlaylists: Int = 0,
    val filter: PlaylistFilter = PlaylistFilter.All,
    val sort: PlaylistSort = PlaylistSort.Name,
    val sortReversed: Boolean = false,
    val query: String = "",
    val sync: SyncState = SyncState.Idle,
) {
    val searching get() = query.isNotBlank()
}

private data class Top(val recent: List<PlaylistItem>, val liked: PlaylistItem?, val pool: PlaylistItem?, val poolNew: Int)

class HomeViewModel(private val container: AppContainer) : ViewModel() {
    private val library = container.library
    private val filter = MutableStateFlow(PlaylistFilter.All)
    private val query = MutableStateFlow("")

    val state: StateFlow<HomeUiState> = combine(
        combine(library.recent, library.liked, library.pool, container.pool.newCount) { r, l, p, n -> Top(r, l, p, n) },
        library.saved,
        library.playlists,
        combine(filter, query) { f, q -> f to q },
        combine(library.syncState, container.settings.settings) { sy, st -> sy to st },
    ) { (recent, liked, pool, poolNew), saved, all, (f, q), (sync, settings) ->
        val rules = settings.downloadRules
        val me = container.settings.current.credentials?.username
        val needle = q.trim()
        val filtered = all
            .filter { needle.isEmpty() || it.name.contains(needle, ignoreCase = true) }
            .filter {
                when (f) {
                    PlaylistFilter.All -> true
                    PlaylistFilter.Mine -> it.playlist.owner == null || it.playlist.owner == me
                    PlaylistFilter.Offline -> inDownloadList(it.id, it.offline, it.isFavorite, rules)
                }
            }
        val s = settings.playlistSort
        val reversed = settings.playlistSortReversed
        val sorted = filtered.sortedForPlaylists(s, reversed) { it.sortFields() }
        // Saved playlists follow the same order as the full list.
        val savedSorted = saved.sortedForPlaylists(s, reversed) { it.sortFields() }
        HomeUiState(
            true, recent, liked, pool, poolNew, savedSorted, sorted, all.size + (if (pool != null) 1 else 0), f, s, reversed, q, sync,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    val downloads: StateFlow<DownloadsSummary> =
        app.musikbox.ui.downloads.downloadsSummary(container).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsSummary())

    init {
        library.syncIfStale()
    }

    fun setFilter(f: PlaylistFilter) { filter.value = f }
    fun setSort(s: PlaylistSort, reversed: Boolean) { viewModelScope.launch { container.settings.setPlaylistSort(s, reversed) } }
    fun setQuery(q: String) { query.value = q }
    fun refresh() { viewModelScope.launch { library.sync() } }
}

private fun PlaylistItem.sortFields() = PlaylistSortFields(
    name = name,
    owner = playlist.owner,
    created = playlist.created,
    changed = playlist.changed,
    lastPlayedAt = lastPlayedAt,
    plays = plays,
    songCount = playlist.songCount,
    durationSec = playlist.durationSec,
)
