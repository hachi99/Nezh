Library

This document defines Nezh's music library, folder access, scanning, metadata extraction, artwork storage, embedded lyrics, and Room database rules.

The library is local-first. User-granted Storage Access Framework (SAF) permissions are the authority for accessing music files. Room stores Nezh's knowledge of the library; it does not grant file access.

1. Core principles
   Music folders are selected explicitly by the user through SAF.
   Never scan the entire device storage or request broad storage access without explicit product approval.
   Do not assume SAF documents have stable filesystem paths.
   Preserve existing folder persistence, scanning, indexing, metadata extraction, artwork, .nomedia exclusion, and inaccessible-folder behavior.
   A track is identified by its SAF identity, not by its content or metadata.
   Do not introduce content-based duplicate detection.
   Keep library access independent from playback and screen lifecycle.
2. Folder access and identity
   SAF permissions
   SAF tree permissions are the only authority for reading configured folders.
   Room rows describe what Nezh knows about folders and tracks. They never grant access to a document.
   Folders that lose their SAF permission are marked as inaccessible; they are never removed automatically.
   Tracks of folders without permission or unavailable are kept in the index but hidden from the library.
   The root of a device storage volume is refused as a music folder.
   When the user removes a folder, queue relocation runs before anything is deleted; if it fails, the folder is not removed. See PLAYBACK.md, Section 5.
   FolderStore (SharedPreferences) contains the pre-Room folder list only for the one-time migration. It is not the current source of truth.

Do not silently remove inaccessible folders or their indexed data. Preserve the existing recovery and user-facing behavior.

Track identity

TrackIdentity is based on:

SAF authority.
SAF document ID.

The same file reached through nested folders is considered one track when it has the same identity.

Nezh does not use content hashes or metadata to identify tracks. It does not perform duplicate detection by file contents or tags.

Duplicates are allowed in the playback queue. Queue entries have their own identities; see PLAYBACK.md.

3. Scanning and indexing

MusicLibrary is responsible for scanning configured folders and maintaining the library index.

Established behavior:

Scans run in the background, one folder at a time, and only for folders with SAF permission. The initial scan runs once per app process; adding a folder, regaining its permission or an explicit refresh also requests scans.
Every scan walks the whole folder tree. Metadata is read only for new or changed files and for tracks still pending.
When at least seven days (FULL_RECONCILE_INTERVAL_MS) have passed since a folder's last full reconciliation, its next scan also re-reads tracks whose size or date the provider does not report and tracks that failed before. This is checked during scans; no background job is scheduled.
A missing track is removed only when its directory was listed successfully. If the folder root cannot be listed, every record is kept.
The set of folders currently being scanned is maintained in memory.
LibraryState.isScanning is derived from that in-memory state.

Preserve the distinction between incremental scans and full reconciliation. Do not introduce continuous polling or unnecessary background work.

The library must retain its existing handling of:

.nomedia exclusion.
Inaccessible folders and documents.
Changed and unchanged files.
Folder permissions and persistence.

Do not change these behaviors without inspecting the implementation and obtaining approval for any product-level change.

4. Artwork

Artwork is stored persistently in the application's private storage:

Directory: filesDir/artwork.
Do not move it to cacheDir.
Artwork is deduplicated by image hash.
Storage is managed by ArtworkCacheManager.
Default budget: ArtworkCacheManager.DEFAULT_BUDGET_BYTES (100 MB).

Evicted artwork can be regenerated when needed.

Playlist covers are stored separately; see PLAYLISTS.md.

Do not assume artwork files are permanent. Code consuming artwork must tolerate missing files and allow the existing regeneration behavior to work.

5. Metadata extraction
   Metadata reader

PlatformMetadataReader uses Android's MediaMetadataRetriever to extract:

Title.
Artist.
Album artist.
Album.
Genre.
Year.
Track number.
Disc number.
Duration.
Format.
Embedded cover artwork.

Extracted metadata is stored in the tracks table and carried by the Track model.

Artist and album artist

artist and albumArtist are separate metadata fields. Keep their original values separate; never merge or overwrite one with the other.

The model exposes two derived values:

Track.performer: artist, falling back to album artist. Used by the UI and artist grouping.
Track.albumOwner: album artist, falling back to artist. Used to determine album ownership.

These values serve different purposes. Do not replace the underlying tagged fields with the derived values.

Genre

Genre is stored as the complete metadata field. Do not split it into multiple genres.

Track numbers and years

TagValues.kt provides:

tagNumber, which parses values such as 3/12.
tagYear, which parses values such as 2001-05-04.

Track totals are not retained.

METADATA_KEY_NUM_TRACKS represents the number of streams, not the number of tracks in an album. Never use it as an album track count.

MP3 ID3 fallback

For MP3 files, Nezh's own Id3Tag reader supplies these fields when the platform's value is missing or incorrect:

TPE2 — album artist.
TCON — genre.
TYER / TDRC — year.
TRCK — track number.
TPOS — disc number.

The platform does not read ID3v2.4 TDRC, so the custom reader is required for that case.

Do not remove or replace this fallback without validating the affected formats and API levels.

6. Measured metadata compatibility

This matrix covers tag reading only, not playback or decoding. For the format compatibility matrix, see tools/README.md.

The current measured format matrix is covered by TagFormatMatrixTest.

Fixtures are generated by:

tools/fixtures/make_tag_fixtures.py

Measurements were performed on API 29 and API 37.

Tested formats
Format	Measured behavior
MP3 ID3v2.3	Artist, album artist, album, genre, track number and disc number are read. Year is read through YEAR.
MP3 ID3v2.4	Artist, album artist, album, genre, track number and disc number are read. Year is supplied by Id3Tag through TDRC.
FLAC	Artist, album artist, album, genre, track number and disc number are read. Year is read through DATE.
M4A	Artist, album artist, album, genre, track number and disc number are read. Year is read through YEAR.
Known platform differences and limitations
M4A may report the file creation time as DATE. When unset, the measured value was 19040101T000000.000Z. tagYear rejects this value.
When a FLAC file contains two GENRE comments, Android returns one value. The measured behavior was to return the last one.
For ID3v1-style numeric genre (17), API 29 returns the stored value, while API 37 returns Rock.
A Unicode TCON value read by Id3Tag takes precedence on both API levels.
WAV files using RIFF INFO were measured to provide no tags through the current reader.
Ogg Vorbis and Opus have not been measured; no encoder was available for the fixtures.

Do not describe unmeasured formats as verified. Extend the matrix with reproducible fixtures and tests before changing compatibility claims.

7. Embedded lyrics

EmbeddedLyrics reads lyrics embedded in the audio file, on demand.

Supported tag locations:

ID3: USLT.
FLAC: LYRICS / UNSYNCEDLYRICS.
MP4: ©lyr.

Lyrics are returned as stored.

Current scope explicitly excludes:

Synchronized lyrics.
Network lyric lookup.
External sidecar lyric files.

Do not add any of these behaviors without product approval.

8. Room database
   Database identity
   Database class: NezhDatabase.
   File name: nezh-library.db.
   Current schema version documented here: 7.
   exportSchema = true.
   Schema history
   Version	Change	Migration
   1	folders, tracks, folder_tracks, artwork	Initial schema
   2	playback_session, playback_queue_entries	MIGRATION_1_2
   3	Added nullable albumArtist, genre, year, trackNumber and discNumber to tracks. Tracks in state READ were marked PENDING so the next scan reads the new metadata once, while retaining their existing metadata in the meantime.	MIGRATION_2_3
   4	Added playlists and playlist_entries.	MIGRATION_3_4
   5	Added nullable description and coverFile to playlists using two ALTER TABLE operations.	MIGRATION_4_5
   6	Made playlist_entries.trackId nullable and added sourceFileName. The table was rebuilt and every row copied because SQLite cannot drop the NOT NULL constraint directly.	MIGRATION_5_6
   7	Added favorites, initially empty. No other table is touched.	MIGRATION_6_7

The table includes playback and playlist data because they share the database. Their functional behavior is documented separately:

Playback persistence: PLAYBACK.md.
Playlist data and operations: PLAYLISTS.md.
Migration policy

Every database schema change requires prior approval.

A schema change must:

Increment the Room database version.
Provide an explicit, data-preserving Migration.
Commit the exported schema JSON generated in app/schemas/com.nezhlabs.nezh.library.db.NezhDatabase/.
Add a migration test for the new version.

Never use fallbackToDestructiveMigration.

Never edit exported Room schema files by hand.

Migration tests

NezhDatabaseMigrationTest checks every migration using a real database file from the previous schema version.

The previous-version database is built from the exported schema SQL. The test does not use room-testing.

Migration tests run on:

API 23.
API 29.
API 37.

Preserve this coverage when modifying the database.

DAO threading

Blocking (non-Flow) DAO methods must be called from background threads; library and favorites code uses Dispatchers.IO. For playback session saves, see PLAYBACK.md.

Do not perform blocking database operations on the main thread.

9. Favorites
   Favorites are stored in the favorites table, one row per track, keyed by trackId (TrackIdentity).
   FavoritesStore is the designated writer for the favorites table. Other components must not write to it directly.
   FavoritesStore (library/favorites/) serializes its operations with a Mutex and runs each one in a transaction on Dispatchers.IO.
   There is deliberately no foreign key to tracks: a favorite survives rescans, folder removal and its track leaving the library.
   An unavailable favorite shows the title, artist and album saved when it was added and is skipped in playback. It works again when the same trackId returns. No fuzzy matching is performed.
   Adding an existing favorite changes nothing.
10. Change constraints

Before changing library behavior:

Inspect the existing implementation and relevant tests.
Preserve SAF as the only authority for document access.
Preserve TrackIdentity semantics.
Preserve incremental scanning and the seven-day full reconciliation.
Preserve metadata distinctions and the MP3 ID3 fallback.
Preserve artwork persistence and cache-budget behavior.
Preserve API 23 compatibility.
Add or update tests for behavior changes.
Obtain approval before changing the Room schema or migration policy.

Avoid speculative abstractions, broad refactors, and changes that mix library responsibilities with playback or UI behavior.