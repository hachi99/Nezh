package com.nezhlabs.nezh.library.db

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Version 1 → 2 (then 3) on a real database file: a version 1 database (built from the exact SQL Room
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

    /**
     * schemas/1.json: tables, indices and Room's identity for version 1. Built with add() on purpose:
     * listOf() with 12 strings compiles to filled-new-array/range, which the API 23 emulator runs as a
     * null array (the class could not even be created there).
     */
    private val version1 = buildList {
        add("CREATE TABLE IF NOT EXISTS `folders` (`id` TEXT NOT NULL, `authority` TEXT NOT NULL, `treeDocumentId` TEXT NOT NULL, `uri` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, `lastScanStatus` TEXT NOT NULL, `lastCompletedScanAt` INTEGER, `lastFullReconcileAt` INTEGER, PRIMARY KEY(`id`))")
        add("CREATE TABLE IF NOT EXISTS `tracks` (`id` TEXT NOT NULL, `authority` TEXT NOT NULL, `documentId` TEXT NOT NULL, `displayName` TEXT NOT NULL, `mimeType` TEXT, `sizeBytes` INTEGER, `lastModified` INTEGER, `title` TEXT, `artist` TEXT, `album` TEXT, `durationMs` INTEGER, `format` TEXT, `metadataState` INTEGER NOT NULL, `metadataSizeBytes` INTEGER, `metadataLastModified` INTEGER, `artworkHash` TEXT, PRIMARY KEY(`id`))")
        add("CREATE INDEX IF NOT EXISTS `index_tracks_artist` ON `tracks` (`artist`)")
        add("CREATE INDEX IF NOT EXISTS `index_tracks_album` ON `tracks` (`album`)")
        add("CREATE INDEX IF NOT EXISTS `index_tracks_artworkHash` ON `tracks` (`artworkHash`)")
        add("CREATE TABLE IF NOT EXISTS `folder_tracks` (`folderId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `innerPath` TEXT NOT NULL, `documentUri` TEXT NOT NULL, `sortKey` BLOB NOT NULL, PRIMARY KEY(`folderId`, `trackId`), FOREIGN KEY(`folderId`) REFERENCES `folders`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
        add("CREATE INDEX IF NOT EXISTS `index_folder_tracks_trackId` ON `folder_tracks` (`trackId`)")
        add("CREATE INDEX IF NOT EXISTS `index_folder_tracks_folderId_sortKey` ON `folder_tracks` (`folderId`, `sortKey`)")
        add("CREATE TABLE IF NOT EXISTS `artwork` (`hash` TEXT NOT NULL, `fileName` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, `width` INTEGER NOT NULL, `height` INTEGER NOT NULL, `lastAccessedAt` INTEGER NOT NULL, PRIMARY KEY(`hash`))")
        add("CREATE INDEX IF NOT EXISTS `index_artwork_lastAccessedAt` ON `artwork` (`lastAccessedAt`)")
        add("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        add("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '91a561ffa1b6a32a613fbd4215e9d973')")
    }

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

    private fun NezhDatabase.rows(sql: String): List<List<Any?>> = openHelper.readableDatabase.query(sql).use(::rowsOf)

    private fun rowsOf(c: android.database.Cursor): List<List<Any?>> = buildList {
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
                    listOf("p::Music/a.mp3", "p", "Music/a.mp3", "a.mp3", "audio/mpeg", 1234L, 99L, "Canción A", "Artista", "Álbum", 180000L, "audio/mpeg", 0L, 1234L, 99L, "abc"),
                    listOf("p::Music/b.flac", "p", "Music/b.flac", "b.flac", null, null, null, null, null, null, null, null, 0L, null, null, null),
                ),
                // Version 1's columns (version 3 adds others, and marks the read track for reading again: see below).
                db.rows("SELECT id, authority, documentId, displayName, mimeType, sizeBytes, lastModified, title, artist, album, " +
                    "durationMs, format, metadataState, metadataSizeBytes, " +
                    "metadataLastModified, artworkHash FROM tracks ORDER BY id"),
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
            assertEquals(7L, db.rows("PRAGMA user_version").single().single())
        } finally {
            db.close()
        }
    }

    /** schemas/2.json on top of version 1: the playback session tables and Room's identity for version 2. */
    private val version2Additions = listOf(
        "CREATE TABLE IF NOT EXISTS `playback_session` (`id` INTEGER NOT NULL, `formatVersion` INTEGER NOT NULL, `savedAt` INTEGER NOT NULL, `currentEntryId` TEXT, `positionMs` INTEGER NOT NULL, `wasPlaying` INTEGER NOT NULL, `shuffleEnabled` INTEGER NOT NULL, `repeatMode` INTEGER NOT NULL, `playNextBlock` TEXT NOT NULL, PRIMARY KEY(`id`))",
        "CREATE TABLE IF NOT EXISTS `playback_queue_entries` (`queueIndex` INTEGER NOT NULL, `entryId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `documentUri` TEXT NOT NULL, `shufflePosition` INTEGER, PRIMARY KEY(`queueIndex`))",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_playback_queue_entries_entryId` ON `playback_queue_entries` (`entryId`)",
        "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '119e55b4797d6240d1684715d89a2621')",
    )

    private fun createVersion2WithData() {
        createVersion1WithData()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            version2Additions.forEach(db::execSQL)
            db.execSQL("INSERT INTO playback_session VALUES (0, 1, 5000, 'e2', 42000, 1, 1, 2, 'e2')")
            db.execSQL("INSERT INTO playback_queue_entries VALUES (0, 'e1', 'p::Music/a.mp3', 'content://p/tree/Music/document/Music%2Fa.mp3', 1)")
            db.execSQL("INSERT INTO playback_queue_entries VALUES (1, 'e2', 'p::Music/a.mp3', 'content://p/tree/Music/document/Music%2Fa.mp3', 0)")
            db.version = 2
        }
    }

    /**
     * Version 2 → 3: the new collection columns are added empty, every track whose metadata was read
     * is marked for reading again (keeping all it had meanwhile), and nothing else changes: folders,
     * sources, covers and the saved playback session.
     */
    @Test
    fun version3AddsTheCollectionFieldsAndMarksReadTracksForReadingAgain() {
        createVersion2WithData()
        val db = NezhDatabase.open(context, name)
        try {
            assertEquals(7L, db.rows("PRAGMA user_version").single().single())
            assertEquals(
                listOf(
                    // Was READ (1): PENDING (0) now, with its title, artist, album, cover... kept.
                    listOf("p::Music/a.mp3", "p", "Music/a.mp3", "a.mp3", "audio/mpeg", 1234L, 99L, "Canción A", "Artista", "Álbum", 180000L, "audio/mpeg", 0L, 1234L, 99L, "abc", null, null, null, null, null),
                    // Was PENDING: unchanged.
                    listOf("p::Music/b.flac", "p", "Music/b.flac", "b.flac", null, null, null, null, null, null, null, null, 0L, null, null, null, null, null, null, null, null),
                ),
                db.rows("SELECT * FROM tracks ORDER BY id"),
            )
            assertEquals(2, db.rows("SELECT * FROM folder_tracks").size)
            assertEquals(2, db.folderDao().getAll().size)
            assertEquals(listOf(listOf("abc", "abc.jpg", 5000L, 512L, 512L, 777L)), db.rows("SELECT * FROM artwork"))
            // The saved session is untouched.
            val session = db.playbackSessionDao().session()!!
            assertEquals("e2", session.currentEntryId)
            assertEquals(42000L, session.positionMs)
            assertEquals(listOf("e1", "e2"), db.playbackSessionDao().entries().map { it.entryId })
            // The track is read again by the next scan of its folder.
            assertEquals(listOf("p::Music/a.mp3", "p::Music/b.flac"), db.trackDao().metadataRequests("p::Music", fullReconcile = false).map { it.trackId }.sorted())
            // And the library query reads the new columns.
            val track = db.trackDao().getTrack("p::Music/a.mp3")!!
            assertEquals(null, track.albumArtist)
            assertEquals("Artista", track.artist)
        } finally {
            db.close()
        }
    }

    /** schemas/3.json on top of version 2: the collection columns and Room's identity for version 3. */
    private val version3Additions = listOf(
        "ALTER TABLE `tracks` ADD COLUMN `albumArtist` TEXT",
        "ALTER TABLE `tracks` ADD COLUMN `genre` TEXT",
        "ALTER TABLE `tracks` ADD COLUMN `year` INTEGER",
        "ALTER TABLE `tracks` ADD COLUMN `trackNumber` INTEGER",
        "ALTER TABLE `tracks` ADD COLUMN `discNumber` INTEGER",
    )

    private fun createVersion3WithData() {
        createVersion2WithData()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            version3Additions.forEach(db::execSQL)
            db.execSQL("UPDATE tracks SET albumArtist = 'Varios', genre = 'Rock', year = 1975, trackNumber = 3, discNumber = 1 WHERE id = 'p::Music/a.mp3'")
            // Room's identity for version 3 (schemas/3.json).
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '1b75835cb84fb63171261dccf8e1f35f')")
            db.version = 3
        }
    }

    /** Every table before version 4 (add(), not listOf(): see [version1]). */
    private val existingTables = buildList {
        add("folders")
        add("tracks")
        add("folder_tracks")
        add("artwork")
        add("playback_session")
        add("playback_queue_entries")
    }

    /**
     * Version 3 → 4 adds the playlist tables only: every library row, cover and the saved playback
     * session are unchanged; the new tables are empty, usable, and deleting a playlist cascades to
     * its entries.
     */
    @Test
    fun version4AddsEmptyPlaylistTablesAndChangesNothingElse() {
        createVersion3WithData()
        val before = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            existingTables.associateWith { table -> raw.rawQuery("SELECT * FROM $table ORDER BY 1", null).use(::rowsOf) }
        }
        assertEquals("the version 3 file has data in every table", true, before.values.all { it.isNotEmpty() })
        val db = NezhDatabase.open(context, name)
        try {
            assertEquals(7L, db.rows("PRAGMA user_version").single().single())
            before.forEach { (table, rows) -> assertEquals("$table unchanged", rows, db.rows("SELECT * FROM $table ORDER BY 1")) }
            assertEquals(emptyList<Any>(), db.rows("SELECT * FROM playlists"))
            assertEquals(emptyList<Any>(), db.rows("SELECT * FROM playlist_entries"))

            val dao = db.playlistDao()
            dao.insertPlaylist(PlaylistEntity(id = "pl", name = "Mix", position = 0, createdAt = 1))
            dao.insertEntries(
                listOf(
                    PlaylistEntryEntity("e1", "pl", 0, "p::Music/a.mp3", "Canción A", "Artista", "Álbum", "Varios", 2),
                    PlaylistEntryEntity("e2", "pl", 1024, "p::Music/a.mp3", "Canción A", "Artista", "Álbum", "Varios", 3),
                )
            )
            assertEquals(listOf("e1", "e2"), dao.entries("pl").map { it.entryId })
            // Positions are unique: within a playlist, and among playlists.
            assertThrows(SQLiteConstraintException::class.java) {
                dao.insertEntries(listOf(PlaylistEntryEntity("e3", "pl", 1024, "p::Music/b.flac", "b", null, null, null, 4)))
            }
            assertThrows(SQLiteConstraintException::class.java) {
                dao.insertPlaylist(PlaylistEntity(id = "other", name = "Mix", position = 0, createdAt = 5))
            }
            dao.deletePlaylist("pl")
            assertEquals("cascade", emptyList<Any>(), db.rows("SELECT * FROM playlist_entries"))
        } finally {
            db.close()
        }
    }

    /** schemas/4.json on top of version 3: the playlist tables and Room's identity for version 4. */
    private val version4Additions = buildList {
        add("CREATE TABLE IF NOT EXISTS `playlists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
        add("CREATE UNIQUE INDEX IF NOT EXISTS `index_playlists_position` ON `playlists` (`position`)")
        add("CREATE TABLE IF NOT EXISTS `playlist_entries` (`entryId` TEXT NOT NULL, `playlistId` TEXT NOT NULL, `position` INTEGER NOT NULL, `trackId` TEXT NOT NULL, `titleSnapshot` TEXT NOT NULL, `artistSnapshot` TEXT, `albumSnapshot` TEXT, `albumOwnerSnapshot` TEXT, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`entryId`), FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
        add("CREATE UNIQUE INDEX IF NOT EXISTS `index_playlist_entries_playlistId_position` ON `playlist_entries` (`playlistId`, `position`)")
        add("CREATE INDEX IF NOT EXISTS `index_playlist_entries_trackId` ON `playlist_entries` (`trackId`)")
        add("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '1480de2ffdf830130b10dfcb66892845')")
    }

    private fun createVersion4WithData() {
        createVersion3WithData()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            version4Additions.forEach(db::execSQL)
            db.execSQL("INSERT INTO playlists VALUES ('pa', 'Viaje', -1024, 111)")
            db.execSQL("INSERT INTO playlists VALUES ('pb', 'Mix', 2048, 222)")
            db.execSQL("INSERT INTO playlist_entries VALUES ('e1', 'pa', 0, 'p::Music/a.mp3', 'Canción A', 'Artista', 'Álbum', 'Varios', 7)")
            db.execSQL("INSERT INTO playlist_entries VALUES ('e2', 'pa', 1024, 'p::gone.mp3', 'Ida', NULL, NULL, NULL, 8)")
            db.version = 4
        }
    }

    /**
     * Version 4 → 5 adds a playlist's description and cover file, both empty for the playlists that
     * existed: their ids, names, positions and dates, their entries and every other table are
     * unchanged; indices and the cascade still hold, and both fields can be written and read.
     */
    @Test
    fun version5AddsAnEmptyDescriptionAndCoverToEachPlaylistAndChangesNothingElse() {
        createVersion4WithData()
        val tables = existingTables + "playlist_entries"
        val before = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            tables.associateWith { table -> raw.rawQuery("SELECT * FROM $table ORDER BY 1", null).use(::rowsOf) }
        }
        assertEquals("the version 4 file has data in every table", true, before.values.all { it.isNotEmpty() })
        val db = NezhDatabase.open(context, name)
        try {
            assertEquals(7L, db.rows("PRAGMA user_version").single().single())
            // Version 6 adds a column to playlist_entries: compare the columns version 4 had.
            before.forEach { (table, rows) -> assertEquals("$table unchanged", rows, db.rows("SELECT ${columnsBefore6(table)} FROM $table ORDER BY 1")) }
            assertEquals(
                listOf(listOf("pa", "Viaje", -1024L, 111L, null, null), listOf("pb", "Mix", 2048L, 222L, null, null)),
                db.rows("SELECT id, name, position, createdAt, description, coverFile FROM playlists ORDER BY position"),
            )

            val dao = db.playlistDao()
            assertEquals(PlaylistEntity("pa", "Viaje", -1024, 111, description = null, coverFile = null), dao.playlist("pa"))
            val bare = PlaylistEntity("pc", "Nueva", 4096, 333)
            val full = PlaylistEntity("pd", "Completa", 8192, 444, description = "Para el camino", coverFile = "0f3a.jpg")
            dao.insertPlaylist(bare)
            dao.insertPlaylist(full)
            assertEquals(bare, dao.playlist("pc"))
            assertEquals(full, dao.playlist("pd"))
            // The unique position and the cascade are those of version 4.
            assertThrows(SQLiteConstraintException::class.java) { dao.insertPlaylist(PlaylistEntity("pe", "Mix", 2048, 5)) }
            dao.deletePlaylist("pa")
            assertEquals("cascade", emptyList<Any>(), db.rows("SELECT * FROM playlist_entries"))
        } finally {
            db.close()
        }
    }

    /** The columns of [table] before version 6: version 6 adds `sourceFileName` to playlist_entries. */
    private fun columnsBefore6(table: String): String =
        if (table == "playlist_entries") {
            "entryId, playlistId, position, trackId, titleSnapshot, artistSnapshot, albumSnapshot, albumOwnerSnapshot, addedAt"
        } else {
            "*"
        }

    /** schemas/5.json on top of version 4: a playlist's description and cover, and Room's identity for version 5. */
    private val version5Additions = buildList {
        add("ALTER TABLE `playlists` ADD COLUMN `description` TEXT")
        add("ALTER TABLE `playlists` ADD COLUMN `coverFile` TEXT")
        add("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '03f43d92a689ca7e26e95ddb0caa8249')")
    }

    private fun createVersion5WithData() {
        createVersion4WithData()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            version5Additions.forEach(db::execSQL)
            db.execSQL("UPDATE playlists SET description = 'Para el camino', coverFile = '0f3a.jpg' WHERE id = 'pa'")
            db.execSQL("INSERT INTO playlist_entries VALUES ('e3', 'pb', -2048, 'p::Music/a.mp3', 'Canción A', 'Artista', 'Álbum', 'Varios', 9)")
            db.version = 5
        }
    }

    private fun NezhDatabase.column(table: String, column: String): List<Any?> =
        rows("PRAGMA table_info(`$table`)").single { it[1] == column }

    /**
     * Version 5 → 6 rebuilds playlist_entries so an entry may have no track (an imported song that is
     * not in the library) and adds its source file name: every entry keeps every value it had (its
     * track included) and gets no source file name; every other table is unchanged; the unique
     * position, the track index, the foreign key and the cascade still hold.
     */
    @Test
    fun version6LetsAnEntryHaveNoTrackAndKeepsEveryEntryAndTable() {
        createVersion5WithData()
        val tables = existingTables + "playlists" + "playlist_entries"
        val before = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            tables.associateWith { table -> raw.rawQuery("SELECT * FROM $table ORDER BY 1", null).use(::rowsOf) }
        }
        assertEquals("the version 5 file has data in every table", true, before.values.all { it.isNotEmpty() })
        val db = NezhDatabase.open(context, name)
        try {
            assertEquals(7L, db.rows("PRAGMA user_version").single().single())
            before.forEach { (table, rows) -> assertEquals("$table unchanged", rows, db.rows("SELECT ${columnsBefore6(table)} FROM $table ORDER BY 1")) }
            assertEquals(listOf(null, null, null), db.rows("SELECT sourceFileName FROM playlist_entries").map { it.single() })
            assertEquals("trackId may be null", 0L, db.column("playlist_entries", "trackId")[3])
            assertEquals("titleSnapshot may not", 1L, db.column("playlist_entries", "titleSnapshot")[3])
            assertEquals(emptyList<Any>(), db.rows("PRAGMA foreign_key_check"))

            val dao = db.playlistDao()
            assertEquals(
                PlaylistEntryEntity("e1", "pa", 0, "p::Music/a.mp3", "Canción A", "Artista", "Álbum", "Varios", 7, sourceFileName = null),
                dao.entry("e1"),
            )
            val imported = PlaylistEntryEntity("e4", "pa", 2048, null, "Lost song", "Nobody", null, null, 10, sourceFileName = "04 Lost song.mp3")
            dao.insertEntries(listOf(imported))
            assertEquals(imported, dao.entry("e4"))
            assertEquals(listOf("e1", "e2", "e4"), dao.entries("pa").map { it.entryId })
            assertEquals(listOf("e1", "e3"), db.rows("SELECT entryId FROM playlist_entries WHERE trackId = 'p::Music/a.mp3' ORDER BY 1").map { it.single() })
            assertEquals(
                "both indices are back",
                listOf(listOf("index_playlist_entries_playlistId_position", 1L), listOf("index_playlist_entries_trackId", 0L)),
                // Not SQLite's own index of the text primary key (sqlite_autoindex_…).
                db.rows("PRAGMA index_list(`playlist_entries`)").map { listOf(it[1], it[2]) }
                    .filter { (it[0] as String).startsWith("index_") }.sortedBy { it[0] as String },
            )
            // The unique position within a playlist, the foreign key and the cascade are those of version 5.
            assertThrows(SQLiteConstraintException::class.java) {
                dao.insertEntries(listOf(imported.copy(entryId = "e5")))
            }
            assertThrows(SQLiteConstraintException::class.java) {
                dao.insertEntries(listOf(imported.copy(entryId = "e6", playlistId = "missing")))
            }
            dao.deletePlaylist("pa")
            assertEquals("cascade", listOf("e3"), db.rows("SELECT entryId FROM playlist_entries").map { it.single() })
        } finally {
            db.close()
        }
    }

    /**
     * schemas/6.json on top of version 5: playlist_entries rebuilt (trackId nullable, sourceFileName),
     * and Room's identity for version 6.
     */
    private val version6Changes = buildList {
        add(
            "CREATE TABLE `playlist_entries_new` (`entryId` TEXT NOT NULL, `playlistId` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                "`trackId` TEXT, `titleSnapshot` TEXT NOT NULL, `artistSnapshot` TEXT, `albumSnapshot` TEXT, `albumOwnerSnapshot` TEXT, " +
                "`addedAt` INTEGER NOT NULL, `sourceFileName` TEXT, PRIMARY KEY(`entryId`), FOREIGN KEY(`playlistId`) " +
                "REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
        )
        add("INSERT INTO `playlist_entries_new` SELECT *, NULL FROM `playlist_entries`")
        add("DROP TABLE `playlist_entries`")
        add("ALTER TABLE `playlist_entries_new` RENAME TO `playlist_entries`")
        add("CREATE UNIQUE INDEX `index_playlist_entries_playlistId_position` ON `playlist_entries` (`playlistId`, `position`)")
        add("CREATE INDEX `index_playlist_entries_trackId` ON `playlist_entries` (`trackId`)")
        add("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'b8c6a45bc2d0f75cd515cd80688a0216')")
    }

    private fun createVersion6WithData() {
        createVersion5WithData()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            version6Changes.forEach(db::execSQL)
            db.execSQL("INSERT INTO playlist_entries VALUES ('e4', 'pa', 4096, NULL, 'Lost song', 'Nobody', NULL, NULL, 10, '04 Lost song.mp3')")
            db.version = 6
        }
    }

    /**
     * Version 6 → 7 adds the favorites table, empty: every other table keeps every row; a favorite
     * is one per track, and needs no track in the library.
     */
    @Test
    fun version7AddsAnEmptyFavoritesTableAndChangesNothingElse() {
        createVersion6WithData()
        val tables = existingTables + "playlists" + "playlist_entries"
        val before = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            tables.associateWith { table -> raw.rawQuery("SELECT * FROM $table ORDER BY 1", null).use(::rowsOf) }
        }
        assertEquals("the version 6 file has data in every table", true, before.values.all { it.isNotEmpty() })
        val db = NezhDatabase.open(context, name)
        try {
            assertEquals(7L, db.rows("PRAGMA user_version").single().single())
            before.forEach { (table, rows) -> assertEquals("$table unchanged", rows, db.rows("SELECT * FROM $table ORDER BY 1")) }
            assertEquals(emptyList<Any>(), db.rows("SELECT * FROM favorites"))
            assertEquals(emptyList<Any>(), db.rows("PRAGMA foreign_key_check"))

            val dao = db.favoriteDao()
            val favorite = FavoriteEntity("p::Music/a.mp3", "Canción A", "Artista", "Álbum", "Varios", 11)
            val gone = FavoriteEntity("p::Gone/z.mp3", "Z", null, null, null, 12)
            dao.insert(favorite)
            dao.insert(gone)
            assertEquals("a track is a favorite once; the first row stays", -1L, dao.insert(favorite.copy(titleSnapshot = "Otra", addedAt = 99)))
            assertEquals(setOf(favorite, gone), dao.all().toSet())
            // Not tied to the library: removing the track leaves its favorite.
            db.openHelper.writableDatabase.execSQL("DELETE FROM tracks")
            assertEquals(setOf(favorite, gone), dao.all().toSet())
            assertEquals(1, dao.delete(gone.trackId))
            assertEquals(listOf(favorite), dao.all())
        } finally {
            db.close()
        }
    }
}
