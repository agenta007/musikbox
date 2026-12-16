package app.musikbox.data.remote

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonPrimitive

/** Some Subsonic implementations emit ids as numbers, Navidrome as strings. Accept both. */
object FlexString : KSerializer<String> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("FlexString", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): String =
        if (decoder is JsonDecoder) decoder.decodeJsonElement().jsonPrimitive.content else decoder.decodeString()
    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
}

object FlexStringOrNull : KSerializer<String?> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("FlexStringOrNull", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): String? {
        if (decoder !is JsonDecoder) return decoder.decodeString()
        val el = decoder.decodeJsonElement()
        return if (el is JsonNull) null else el.jsonPrimitive.content
    }
    override fun serialize(encoder: Encoder, value: String?) = encoder.encodeString(value ?: "")
}

@Serializable
data class SubsonicEnvelope(@SerialName("subsonic-response") val response: SubsonicResponse)

@Serializable
data class SubsonicResponse(
    val status: String,
    val version: String? = null,
    val type: String? = null,
    val serverVersion: String? = null,
    val error: SubsonicError? = null,
    val playlists: PlaylistsDto? = null,
    val playlist: PlaylistDto? = null,
    val searchResult3: SearchResult3Dto? = null,
    val albumList2: AlbumListDto? = null,
    val album: AlbumDto? = null,
    val artist: ArtistDto? = null,
    val randomSongs: SongListDto? = null,
    val similarSongs2: SongListDto? = null,
    val topSongs: SongListDto? = null,
    val starred2: Starred2Dto? = null,
    val lyricsList: LyricsListDto? = null,
    val lyrics: LegacyLyricsDto? = null,
    val genres: GenresDto? = null,
    val song: SongDto? = null,
    val user: UserDto? = null,
    val users: UsersDto? = null,
    val scanStatus: ScanStatusDto? = null,
)

@Serializable
data class UsersDto(val user: List<UserDto> = emptyList())

/** An account on the server, with what it may do. */
@Serializable
data class UserDto(
    val username: String = "",
    val email: String? = null,
    val adminRole: Boolean = false,
    val streamRole: Boolean = true,
    val downloadRole: Boolean = false,
    val playlistRole: Boolean = false,
    val shareRole: Boolean = false,
    val podcastRole: Boolean = false,
    val jukeboxRole: Boolean = false,
    val maxBitRate: Int = 0,
)

@Serializable
data class ScanStatusDto(val scanning: Boolean = false, val count: Long = 0)

@Serializable
data class GenresDto(val genre: List<GenreDto> = emptyList())

@Serializable
data class GenreDto(val value: String = "", val songCount: Int = 0, val albumCount: Int = 0)

@Serializable
data class SubsonicError(val code: Int = 0, val message: String? = null)

@Serializable
data class PlaylistsDto(val playlist: List<PlaylistDto> = emptyList())

@Serializable
data class PlaylistDto(
    @Serializable(with = FlexString::class) val id: String,
    val name: String = "",
    val comment: String? = null,
    val owner: String? = null,
    val public: Boolean = false,
    val songCount: Int = 0,
    val duration: Long = 0,
    val created: String? = null,
    val changed: String? = null,
    @Serializable(with = FlexStringOrNull::class) val coverArt: String? = null,
    val entry: List<SongDto> = emptyList(),
)

@Serializable
data class SongDto(
    @Serializable(with = FlexString::class) val id: String,
    val title: String = "",
    val album: String? = null,
    val artist: String? = null,
    @Serializable(with = FlexStringOrNull::class) val albumId: String? = null,
    @Serializable(with = FlexStringOrNull::class) val artistId: String? = null,
    @Serializable(with = FlexStringOrNull::class) val coverArt: String? = null,
    val track: Int? = null,
    val discNumber: Int? = null,
    val year: Int? = null,
    val genre: String? = null,
    val duration: Int = 0,
    val bitRate: Int? = null,
    val suffix: String? = null,
    val contentType: String? = null,
    val size: Long? = null,
    val starred: String? = null,
    val isDir: Boolean = false,
    /** When the song came into the server's library (ISO 8601). */
    val created: String? = null,
    /** Navidrome/OpenSubsonic: how often this user played it, and when last. */
    val playCount: Long = 0,
    val played: String? = null,
    /** OpenSubsonic audio details (Navidrome fills them; 0 = unknown, e.g. bit depth of lossy files). */
    val samplingRate: Int? = null,
    val bitDepth: Int? = null,
    val channelCount: Int? = null,
    val replayGain: ReplayGainDto? = null,
    val bpm: Int? = null,
    /** The file's path in the server's library. */
    val path: String? = null,
)

/** OpenSubsonic ReplayGain: gains in dB, peaks as a fraction of full scale. */
@Serializable
data class ReplayGainDto(
    val trackGain: Double? = null,
    val albumGain: Double? = null,
    val trackPeak: Double? = null,
    val albumPeak: Double? = null,
)

/** OpenSubsonic `songLyrics`: one entry per language/kind, synced or plain. */
@Serializable
data class LyricsListDto(val structuredLyrics: List<StructuredLyricsDto> = emptyList())

@Serializable
data class StructuredLyricsDto(
    val kind: String? = null,
    val lang: String? = null,
    val synced: Boolean = false,
    /** Milliseconds; positive shows every line that much sooner. */
    val offset: Long = 0,
    val line: List<LyricLineDto> = emptyList(),
)

@Serializable
data class LyricLineDto(val start: Long? = null, val value: String = "")

/** Classic Subsonic `getLyrics`: plain text only. */
@Serializable
data class LegacyLyricsDto(val artist: String? = null, val title: String? = null, val value: String? = null)

@Serializable
data class SearchResult3Dto(val song: List<SongDto> = emptyList())

@Serializable
data class SongListDto(val song: List<SongDto> = emptyList())

@Serializable
data class AlbumDto(
    @Serializable(with = FlexString::class) val id: String,
    val name: String = "",
    val artist: String? = null,
    @Serializable(with = FlexStringOrNull::class) val artistId: String? = null,
    @Serializable(with = FlexStringOrNull::class) val coverArt: String? = null,
    val songCount: Int = 0,
    val duration: Long = 0,
    val year: Int? = null,
    val genre: String? = null,
    val created: String? = null,
    val starred: String? = null,
    val playCount: Long = 0,
    val played: String? = null,
    val song: List<SongDto> = emptyList(),
)

@Serializable
data class AlbumListDto(val album: List<AlbumDto> = emptyList())

@Serializable
data class ArtistDto(
    @Serializable(with = FlexString::class) val id: String,
    val name: String = "",
    val album: List<AlbumDto> = emptyList(),
)

@Serializable
data class Starred2Dto(
    val song: List<SongDto> = emptyList(),
    val album: List<AlbumDto> = emptyList(),
    val artist: List<ArtistDto> = emptyList(),
)
