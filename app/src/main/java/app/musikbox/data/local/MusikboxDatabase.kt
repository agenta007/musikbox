package app.musikbox.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [PlaylistEntity::class, PlaylistPrefs::class, SongEntity::class, PlaylistTrackEntity::class, PlaylistSizeEntity::class],
    version = 6,
    exportSchema = true,
)
abstract class MusikboxDatabase : RoomDatabase() {
    // v2: per-field change stamps on playlist prefs, for device sync. Keeps favourites & download list.
    // v3: play counts for sorting by "Most played".
    // v4: saved playlists' numbers for voice commands.
    // v5: songs' dates for the tracks pool.
    // v6: playlists' sizes kept instead of added up on every read.
    abstract fun playlistDao(): PlaylistDao
    abstract fun trackDao(): TrackDao

    companion object {
        fun build(context: Context): MusikboxDatabase =
            Room.databaseBuilder(context, MusikboxDatabase::class.java, "musikbox.db")
                // Everything except playlist prefs is a mirror of the server; safe to rebuild.
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .fallbackToDestructiveMigration()
                .build()
    }
}

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE playlist_prefs ADD COLUMN favoriteChangedAt INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE playlist_prefs ADD COLUMN offlineChangedAt INTEGER NOT NULL DEFAULT 0")
    }
}

/** Null server plays make the next sync fetch every playlist's tracks once, to count them. */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE playlists ADD COLUMN serverPlays INTEGER")
        db.execSQL("ALTER TABLE playlist_prefs ADD COLUMN localPlays INTEGER NOT NULL DEFAULT 0")
    }
}

/** Numbers are handed out on the next start (see PlaylistNumbers). */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE playlist_prefs ADD COLUMN number INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE playlist_prefs ADD COLUMN numberChangedAt INTEGER NOT NULL DEFAULT 0")
    }
}

/** Songs' dates, for the tracks pool; filled in as playlists are fetched again. */
val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE songs ADD COLUMN created TEXT")
    }
}

/** Every playlist's size, added up once from the songs already stored; kept up to date from then on. */
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `playlist_sizes` (`playlistId` TEXT NOT NULL, `knownBytes` INTEGER NOT NULL, " +
                "`knownCount` INTEGER NOT NULL, PRIMARY KEY(`playlistId`))",
        )
        db.execSQL(
            "INSERT INTO playlist_sizes (playlistId, knownBytes, knownCount) " +
                "SELECT t.playlistId, SUM(s.sizeBytes), COUNT(*) FROM playlist_tracks t " +
                "INNER JOIN songs s ON s.id = t.songId WHERE s.sizeBytes > 0 GROUP BY t.playlistId",
        )
    }
}
