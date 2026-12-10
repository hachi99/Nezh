package com.nezhlabs.nezh.library.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Persistent library index. It stores what Nezh knows about the user's authorized folders and
 * tracks; it never stores audio and never grants access (SAF permissions remain the authority).
 * Since version 2 it also keeps the last playback session (queue, position, shuffle, repeat), so
 * it can be restored after the process dies or the phone restarts. Since version 3 tracks also
 * keep their album artist, genre, year, and track and disc numbers. Since version 4 it keeps the
 * user's playlists, since version 5 a playlist's description and cover file, and since version 6
 * playlist entries without a track (imported songs not in the library) and their source file name.
 * Since version 7 it keeps the user's favorite songs.
 */
@Database(
    entities = [
        FolderEntity::class, TrackEntity::class, FolderTrackEntity::class, ArtworkEntity::class,
        PlaybackSessionEntity::class, PlaybackQueueEntryEntity::class,
        PlaylistEntity::class, PlaylistEntryEntity::class,
        FavoriteEntity::class,
    ],
    version = 7,
    exportSchema = true,
)
abstract class NezhDatabase : RoomDatabase() {
    abstract fun folderDao(): FolderDao
    abstract fun trackDao(): TrackDao
    abstract fun artworkDao(): ArtworkDao
    abstract fun playbackSessionDao(): PlaybackSessionDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun favoriteDao(): FavoriteDao

    companion object {
        const val NAME = "nezh-library.db"

        fun open(context: Context, name: String? = NAME): NezhDatabase {
            val builder = if (name == null) {
                Room.inMemoryDatabaseBuilder(context.applicationContext, NezhDatabase::class.java)
            } else {
                Room.databaseBuilder(context.applicationContext, NezhDatabase::class.java, name)
            }
            return builder.addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7).build()
        }

        /**
         * Version 2 adds the playback session tables; the library tables are not touched. The SQL is
         * the one Room exported for version 2 (schemas/2.json), so the migrated database validates.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playback_session` (`id` INTEGER NOT NULL, `formatVersion` INTEGER NOT NULL, " +
                        "`savedAt` INTEGER NOT NULL, `currentEntryId` TEXT, `positionMs` INTEGER NOT NULL, `wasPlaying` INTEGER NOT NULL, " +
                        "`shuffleEnabled` INTEGER NOT NULL, `repeatMode` INTEGER NOT NULL, `playNextBlock` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playback_queue_entries` (`queueIndex` INTEGER NOT NULL, `entryId` TEXT NOT NULL, " +
                        "`trackId` TEXT NOT NULL, `documentUri` TEXT NOT NULL, `shufflePosition` INTEGER, PRIMARY KEY(`queueIndex`))"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_playback_queue_entries_entryId` ON `playback_queue_entries` (`entryId`)")
            }
        }

        /**
         * Version 3 adds the collection fields to `tracks` (null until read), and marks every track
         * whose metadata was read for reading again: the next scan of its folder reads the new
         * fields. Until then the track keeps everything it had (PENDING only changes the state), so
         * the library and the playback session are untouched. Afterwards only changed files are
         * read again, as before. Tracks that failed are retried by the usual full reconciliation.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `albumArtist` TEXT")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `genre` TEXT")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `year` INTEGER")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `trackNumber` INTEGER")
                db.execSQL("ALTER TABLE `tracks` ADD COLUMN `discNumber` INTEGER")
                db.execSQL("UPDATE `tracks` SET `metadataState` = ${MetadataState.PENDING} WHERE `metadataState` = ${MetadataState.READ}")
            }
        }

        /**
         * Version 4 adds the playlist tables; nothing else is touched. The SQL is the one Room
         * exported for version 4 (schemas/4.json), so the migrated database validates.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_playlists_position` ON `playlists` (`position`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlist_entries` (`entryId` TEXT NOT NULL, `playlistId` TEXT NOT NULL, " +
                        "`position` INTEGER NOT NULL, `trackId` TEXT NOT NULL, `titleSnapshot` TEXT NOT NULL, `artistSnapshot` TEXT, " +
                        "`albumSnapshot` TEXT, `albumOwnerSnapshot` TEXT, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`entryId`), " +
                        "FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_playlist_entries_playlistId_position` ON `playlist_entries` (`playlistId`, `position`)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_entries_trackId` ON `playlist_entries` (`trackId`)")
            }
        }

        /**
         * Version 5 adds a playlist's description and cover file, both null for the playlists that
         * existed; nothing else is touched (no table is rebuilt).
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `playlists` ADD COLUMN `description` TEXT")
                db.execSQL("ALTER TABLE `playlists` ADD COLUMN `coverFile` TEXT")
            }
        }

        /**
         * Version 6 lets a playlist entry have no track and adds its source file name (null for the
         * entries that existed). SQLite cannot drop a NOT NULL constraint, so `playlist_entries` is
         * rebuilt: created anew with the SQL Room exported for version 6 (schemas/6.json), every row
         * copied with all its values, the old table dropped, the new one renamed, and its indices
         * created again. No table references `playlist_entries`; nothing else is touched.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlist_entries_new` (`entryId` TEXT NOT NULL, `playlistId` TEXT NOT NULL, " +
                        "`position` INTEGER NOT NULL, `trackId` TEXT, `titleSnapshot` TEXT NOT NULL, `artistSnapshot` TEXT, " +
                        "`albumSnapshot` TEXT, `albumOwnerSnapshot` TEXT, `addedAt` INTEGER NOT NULL, `sourceFileName` TEXT, " +
                        "PRIMARY KEY(`entryId`), FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL(
                    "INSERT INTO `playlist_entries_new` (`entryId`, `playlistId`, `position`, `trackId`, `titleSnapshot`, " +
                        "`artistSnapshot`, `albumSnapshot`, `albumOwnerSnapshot`, `addedAt`) " +
                        "SELECT `entryId`, `playlistId`, `position`, `trackId`, `titleSnapshot`, `artistSnapshot`, `albumSnapshot`, " +
                        "`albumOwnerSnapshot`, `addedAt` FROM `playlist_entries`"
                )
                db.execSQL("DROP TABLE `playlist_entries`")
                db.execSQL("ALTER TABLE `playlist_entries_new` RENAME TO `playlist_entries`")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_playlist_entries_playlistId_position` ON `playlist_entries` (`playlistId`, `position`)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_entries_trackId` ON `playlist_entries` (`trackId`)")
            }
        }

        /**
         * Version 7 adds the favorites table, empty; nothing else is touched. The SQL is the one Room
         * exported for version 7 (schemas/7.json), so the migrated database validates.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `favorites` (`trackId` TEXT NOT NULL, `titleSnapshot` TEXT NOT NULL, " +
                        "`artistSnapshot` TEXT, `albumSnapshot` TEXT, `albumOwnerSnapshot` TEXT, `addedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`trackId`))"
                )
            }
        }
    }
}
