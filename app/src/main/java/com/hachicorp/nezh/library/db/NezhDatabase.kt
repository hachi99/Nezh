package com.hachicorp.nezh.library.db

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
 * it can be restored after the process dies or the phone restarts.
 */
@Database(
    entities = [
        FolderEntity::class, TrackEntity::class, FolderTrackEntity::class, ArtworkEntity::class,
        PlaybackSessionEntity::class, PlaybackQueueEntryEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class NezhDatabase : RoomDatabase() {
    abstract fun folderDao(): FolderDao
    abstract fun trackDao(): TrackDao
    abstract fun artworkDao(): ArtworkDao
    abstract fun playbackSessionDao(): PlaybackSessionDao

    companion object {
        const val NAME = "nezh-library.db"

        fun open(context: Context, name: String? = NAME): NezhDatabase {
            val builder = if (name == null) {
                Room.inMemoryDatabaseBuilder(context.applicationContext, NezhDatabase::class.java)
            } else {
                Room.databaseBuilder(context.applicationContext, NezhDatabase::class.java, name)
            }
            return builder.addMigrations(MIGRATION_1_2).build()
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
    }
}
