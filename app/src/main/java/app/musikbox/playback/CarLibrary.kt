package app.musikbox.playback

import android.content.Context
import android.net.Uri
import androidx.core.os.bundleOf
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaSession
import app.musikbox.AppContainer
import app.musikbox.data.CarBrowse
import app.musikbox.data.LIKED_PLAYLIST_ID
import app.musikbox.data.TracksPool
import app.musikbox.data.local.SongEntity
import kotlinx.coroutines.flow.first

/**
 * The library as a car (Android Auto, Android Automotive) browses it, from what's on this
 * phone: Liked, the tracks pool, saved playlists and all playlists ([CarBrowse] lays it out).
 */
class CarLibrary(private val context: Context, private val container: AppContainer) {
    private val library get() = container.library

    /**
     * Who may look through the library: this app, cars, and the system's own controllers. Other
     * apps still see and control what's playing; they just can't list someone's playlists.
     */
    fun mayBrowse(controller: MediaSession.ControllerInfo): Boolean =
        controller.isTrusted || controller.packageName == context.packageName || controller.packageName in CAR_APPS

    /** Ids a car sends: songs in its folders, the pool's shuffle, voice searches. */
    fun handles(item: MediaItem): Boolean =
        when (CarBrowse.parse(item.mediaId)) {
            is CarBrowse.Target.Song, CarBrowse.Target.PoolShuffle -> true
            else -> item.mediaId.isEmpty() && !item.requestMetadata.searchQuery.isNullOrBlank()
        }

    fun root(): MediaItem = folder(CarBrowse.ROOT, "musikbox", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)

    /** Playlists show as a grid, songs as a list. */
    fun rootParams(params: LibraryParams?): LibraryParams =
        LibraryParams.Builder()
            .setOffline(params?.isOffline ?: false)
            .setExtras(
                bundleOf(
                    CONTENT_STYLE_SUPPORTED to true,
                    CONTENT_STYLE_BROWSABLE to CONTENT_STYLE_GRID,
                    CONTENT_STYLE_PLAYABLE to CONTENT_STYLE_LIST,
                ),
            )
            .build()

    /** What's in a folder; null for an id that isn't one. */
    suspend fun children(parentId: String): List<MediaItem>? = when (val t = CarBrowse.parse(parentId)) {
        CarBrowse.Target.Root -> CarBrowse.tabs(hasPool = library.pool.first() != null).map(::toItem)
        is CarBrowse.Target.Tab -> when (t.id) {
            CarBrowse.LIKED -> CarBrowse.songs(LIKED_PLAYLIST_ID, songsFor(LIKED_PLAYLIST_ID).map(::like)).map(::toItem)
            CarBrowse.POOL -> {
                val pool = library.pool.first()
                if (pool == null) emptyList()
                else CarBrowse.pool(pool.id, songsFor(pool.id).map(::like), container.musikboxServer.value).map(::toItem)
            }
            CarBrowse.SAVED -> library.saved.first().map { CarBrowse.playlist(it.id, it.name, it.playlist.songCount, it.playlist.coverArt) }.map(::toItem)
            else -> library.playlists.first().map { CarBrowse.playlist(it.id, it.name, it.playlist.songCount, it.playlist.coverArt) }.map(::toItem)
        }
        is CarBrowse.Target.Playlist -> CarBrowse.songs(t.id, songsFor(t.id).map(::like)).map(::toItem)
        else -> null
    }

    suspend fun item(mediaId: String): MediaItem? = when (val t = CarBrowse.parse(mediaId)) {
        CarBrowse.Target.Root -> root()
        is CarBrowse.Target.Tab -> CarBrowse.tabs(hasPool = true).firstOrNull { it.id == t.id }?.let(::toItem)
        is CarBrowse.Target.Playlist -> library.playlist(t.id).first()?.let { toItem(CarBrowse.playlist(it.id, it.name, it.playlist.songCount, it.playlist.coverArt)) }
        is CarBrowse.Target.Song -> library.songsById(listOf(t.songId)).firstOrNull()?.let { toItem(CarBrowse.songs(t.playlistId, listOf(like(it))).first()) }
        else -> null
    }

    /** Songs matching a search said or typed in the car, from the server (or this phone, offline). */
    suspend fun search(query: String): List<MediaItem> =
        CarBrowse.songs(SEARCH, library.search(query).songs.map(::like)).map(::toItem)

    /**
     * What to play for a car's pick: a song with the rest of its playlist from there, the pool
     * shuffled, or what a voice search found.
     */
    suspend fun expand(item: MediaItem): MediaSession.MediaItemsWithStartPosition {
        val query = item.requestMetadata.searchQuery
        val (songs, playlistId, start) = when (val t = CarBrowse.parse(item.mediaId)) {
            is CarBrowse.Target.Song ->
                if (t.playlistId == SEARCH) Triple(library.songsById(listOf(t.songId)), null, 0)
                else songsFor(t.playlistId).let { list -> Triple(list, t.playlistId, CarBrowse.startIndex(list.map { it.id }, t.songId)) }
            CarBrowse.Target.PoolShuffle -> {
                val smart = runCatching { container.pool.smartShuffle() }.getOrNull()
                if (smart != null) Triple(smart.first, smart.second, 0)
                else library.pool.first()?.id.let { id -> Triple(id?.let { songsFor(it) }.orEmpty().shuffled(), id, 0) }
            }
            else -> Triple(if (query.isNullOrBlank()) emptyList() else library.search(query).songs.take(CarBrowse.MAX_SONGS), null, 0)
        }
        val items = songs.map { container.resolver.resolve(it.toMediaItem(library.coverUrl(it.coverArt), playlistId)) }
        return MediaSession.MediaItemsWithStartPosition(items, start.coerceIn(0, (items.size - 1).coerceAtLeast(0)), 0)
    }

    /** A playlist's songs in the order the app shows them (the pool newest first). */
    private suspend fun songsFor(playlistId: String): List<SongEntity> {
        val poolId = library.pool.first()?.id
        return if (playlistId == poolId) TracksPool.newestFirst(library.poolSongs.first()) { TracksPool.addedAt(it.created) }
        else library.tracksNow(playlistId).map { it.song }
    }

    private fun like(s: SongEntity) = CarBrowse.SongLike(s.id, s.title, s.artist, s.coverArt)

    private fun toItem(node: CarBrowse.Node): MediaItem {
        val meta = MediaMetadata.Builder()
            .setTitle(node.title)
            .setSubtitle(node.subtitle)
            .setArtist(node.subtitle.takeIf { node.playable })
            .setIsPlayable(node.playable)
            .setIsBrowsable(node.browsable)
            .setMediaType(
                when {
                    node.playable -> MediaMetadata.MEDIA_TYPE_MUSIC
                    node.id.startsWith("pl|") -> MediaMetadata.MEDIA_TYPE_PLAYLIST
                    else -> MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS
                },
            )
            .setArtworkUri(node.coverArt?.let { library.coverUrl(it, 300) }?.let(Uri::parse))
            .build()
        return MediaItem.Builder().setMediaId(node.id).setMediaMetadata(meta).build()
    }

    private fun folder(id: String, title: String, type: Int): MediaItem =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setIsPlayable(false).setIsBrowsable(true).setMediaType(type).build(),
        ).build()

    private companion object {
        /** Where search results come from, as a song's "playlist". */
        const val SEARCH = "search"

        val CAR_APPS = setOf(
            "com.google.android.projection.gearhead", // Android Auto
            "com.android.car.media", // Android Automotive's media centre
            "com.google.android.carassistant",
        )

        const val CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"
        const val CONTENT_STYLE_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        const val CONTENT_STYLE_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        const val CONTENT_STYLE_LIST = 1
        const val CONTENT_STYLE_GRID = 2
    }
}
