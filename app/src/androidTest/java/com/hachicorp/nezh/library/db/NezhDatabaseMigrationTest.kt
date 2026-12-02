package com.hachicorp.nezh.library.db

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Version 1 → 2 on a real database file: a version 1 database (built from the exact SQL Room
 * exported for it, schemas/1.json) with data in its four tables opens as version 2 through
 * MIGRATION_1_2. Room validates the migrated schema against version 2; the data must be unchanged
 * and there must be no playback session yet.
 */
@RunWith(AndroidJUnit4::class)
class NezhDatabaseMigrationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "migration-test.db"

    @Before
    @After
    fun deleteDatabase() {
        context.deleteDatabase(name)
    }

    /** schemas/1.json: tables, indices and Room's identity for version 1. */
    private val version1 = listOf(
        "CREATE TABLE IF NOT EXISTS `folders` (`id` TEXT NOT NULL, `authority` TEXT NOT NULL, `treeDocumentId` TEXT NOT NULL, `uri` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, `lastScanStatus` TEXT NOT NULL, `lastCompletedScanAt` INTEGER, `lastFullReconcileAt` INTEGER, PRIMARY KEY(`id`))",
        "CREATE TABLE IF NOT EXISTS `tracks` (`id` TEXT NOT NULL, `authority` TEXT NOT NULL, `documentId` TEXT NOT NULL, `displayName` TEXT NOT NULL, `mimeType` TEXT, `sizeBytes` INTEGER, `lastModified` INTEGER, `title` TEXT, `artist` TEXT, `album` TEXT, `durationMs` INTEGER, `format` TEXT, `metadataState` INTEGER NOT NULL, `metadataSizeBytes` INTEGER, `metadataLastModified` INTEGER, `artworkHash` TEXT, PRIMARY KEY(`id`))",
        "CREATE INDEX IF NOT EXISTS `index_tracks_artist` ON `tracks` (`artist`)",
        "CREATE INDEX IF NOT EXISTS `index_tracks_album` ON `tracks` (`album`)",
        "CREATE INDEX IF NOT EXISTS `index_tracks_artworkHash` ON `tracks` (`artworkHash`)",
        "CREATE TABLE IF NOT EXISTS `folder_tracks` (`folderId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `innerPath` TEXT NOT NULL, `documentUri` TEXT NOT NULL, `sortKey` BLOB NOT NULL, PRIMARY KEY(`folderId`, `trackId`), FOREIGN KEY(`folderId`) REFERENCES `folders`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_folder_tracks_trackId` ON `folder_tracks` (`trackId`)",
        "CREATE INDEX IF NOT EXISTS `index_folder_tracks_folderId_sortKey` ON `folder_tracks` (`folderId`, `sortKey`)",
        "CREATE TABLE IF NOT EXISTS `artwork` (`hash` TEXT NOT NULL, `fileName` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, `width` INTEGER NOT NULL, `height` INTEGER NOT NULL, `lastAccessedAt` INTEGER NOT NULL, PRIMARY KEY(`hash`))",
        "CREATE INDEX IF NOT EXISTS `index_artwork_lastAccessedAt` ON `artwork` (`lastAccessedAt`)",
        "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
        "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '91a561ffa1b6a32a613fbd4215e9d973')",
    )

    private fun createVersion1WithData() {
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
            version1.forEach(db::execSQL)
            db.execSQL("INSERT INTO folders VALUES ('p::Music', 'p', 'Music', 'content://p/tree/Music', 'Music', 0, 'READY', 1000, 2000)")
            db.execSQL("INSERT INTO folders VALUES ('p::Old', 'p', 'Old', 'content://p/tree/Old', 'Old', 1, 'NO_PERMISSION', NULL, NULL)")
            db.execSQL(
                "INSERT INTO tracks VALUES ('p::Music/a.mp3', 'p', 'Music/a.mp3', 'a.mp3', 'audio/mpeg', 1234, 99, 'Canción A', 'Artista', 'Álbum', 180000, 'audio/mpeg', 1, 1234, 99, 'abc')"
            )
            db.execSQL("INSERT INTO tracks VALUES ('p::Music/b.flac', 'p', 'Music/b.flac', 'b.flac', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, 0, NULL, NULL, NULL)")
            db.execSQL("INSERT INTO folder_tracks VALUES ('p::Music', 'p::Music/a.mp3', 'a.mp3', 'content://p/tree/Music/document/Music%2Fa.mp3', X'0102')")
            db.execSQL("INSERT INTO folder_tracks VALUES ('p::Music', 'p::Music/b.flac', 'b.flac', 'content://p/tree/Music/document/Music%2Fb.flac', X'0103')")
            db.execSQL("INSERT INTO artwork VALUES ('abc', 'abc.jpg', 5000, 512, 512, 777)")
            db.version = 1
        }
    }

    private fun NezhDatabase.rows(sql: String): List<List<Any?>> =
        openHelper.readableDatabase.query(sql).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add((0 until c.columnCount).map { i ->
                        when (c.getType(i)) {
                            android.database.Cursor.FIELD_TYPE_NULL -> null
                            android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                            android.database.Cursor.FIELD_TYPE_BLOB -> c.getBlob(i).toList()
                            else -> c.getString(i)
                        }
                    })
                }
            }
        }

    @Test
    fun theFourLibraryTablesKeepTheirDataAndThereIsNoSessionYet() {
        createVersion1WithData()
        val db = NezhDatabase.open(context, name)
        try {
            assertEquals(
                listOf(
                    listOf("p::Music", "p", "Music", "content://p/tree/Music", "Music", 0L, "READY", 1000L, 2000L),
                    listOf("p::Old", "p", "Old", "content://p/tree/Old", "Old", 1L, "NO_PERMISSION", null, null),
                ),
                db.rows("SELECT * FROM folders ORDER BY position"),
            )
            assertEquals(
                listOf(
                    listOf("p::Music/a.mp3", "p", "Music/a.mp3", "a.mp3", "audio/mpeg", 1234L, 99L, "Canción A", "Artista", "Álbum", 180000L, "audio/mpeg", 1L, 1234L, 99L, "abc"),
                    listOf("p::Music/b.flac", "p", "Music/b.flac", "b.flac", null, null, null, null, null, null, null, null, 0L, null, null, null),
                ),
                db.rows("SELECT * FROM tracks ORDER BY id"),
            )
            assertEquals(
                listOf(
                    listOf("p::Music", "p::Music/a.mp3", "a.mp3", "content://p/tree/Music/document/Music%2Fa.mp3", listOf<Byte>(1, 2)),
                    listOf("p::Music", "p::Music/b.flac", "b.flac", "content://p/tree/Music/document/Music%2Fb.flac", listOf<Byte>(1, 3)),
                ),
                db.rows("SELECT * FROM folder_tracks ORDER BY trackId"),
            )
            assertEquals(listOf(listOf("abc", "abc.jpg", 5000L, 512L, 512L, 777L)), db.rows("SELECT * FROM artwork"))
            // The new tables exist, empty: no session was ever saved.
            assertNull(db.playbackSessionDao().session())
            assertEquals(emptyList<PlaybackQueueEntryEntity>(), db.playbackSessionDao().entries())
            // And the library DAOs read the migrated data as before.
            assertEquals("Canción A", db.trackDao().getTrack("p::Music/a.mp3")?.title)
            assertEquals(2, db.folderDao().getAll().size)
            assertEquals(2L, db.rows("PRAGMA user_version").single().single())
        } finally {
            db.close()
        }
    }
}
