# Playlists

This document defines Nezh's playlist data model, persistence, editing operations, playback integration, screens, custom covers, and playlist import.

Playlists are independent user-managed collections. They preserve their entries even when a referenced track is temporarily unavailable in the music library.

## 1. Core principles

- A playlist is an ordered collection of entries, not a copy of audio files.
- Playlist entries survive their tracks leaving the accessible library.
- Duplicate appearances of the same track are allowed.
- Each appearance has its own identity.
- Playlist mutations go through `PlaylistStore`; it is the only writer.
- Operations must be transactional and must not leave partially applied changes.
- Importing a playlist file creates a new, independent playlist.
- Do not introduce fuzzy matching or silently resolve ambiguous imports.

## 2. Data model

Playlist data is stored in Room using `playlists` and `playlist_entries`.

### `playlists`

| Field | Meaning |
|---|---|
| `id` | UUID identifying the playlist. |
| `name` | Non-blank playlist name. |
| `position` | Unique `Long` used for manual playlist ordering. |
| `createdAt` | Creation timestamp. |
| `description` | Optional description. |
| `coverFile` | Optional reference to a custom cover file. |

### `playlist_entries`

| Field | Meaning |
|---|---|
| `entryId` | UUID identifying this particular appearance in the playlist. |
| `playlistId` | Parent playlist; uses `ON DELETE CASCADE`. |
| `position` | Unique position within the playlist. |
| `trackId` | Nullable reference to the library track identity. |
| `addedAt` | Timestamp when the entry was added. |
| `titleSnapshot` | Title captured when the entry is added. |
| `artistSnapshot` | Artist captured when the entry is added. |
| `albumSnapshot` | Album captured when the entry is added. |
| `albumOwnerSnapshot` | Album artist/owner captured when the entry is added. |
| `sourceFileName` | Original filename associated with an imported entry. |

### Entry identity and unavailable tracks

- Every appearance has its own UUID `entryId`, even when multiple entries refer to the same track.
- `trackId` is nullable.
- There is deliberately no foreign key from `playlist_entries` to `tracks`.
- Deleting or losing a library track must not delete its playlist entries.
- If the same `trackId` becomes available in the library again, its existing playlist entry can work again.
- The metadata snapshots preserve information about the entry when its track is unavailable.
- No fuzzy matching is performed to reconnect unavailable entries to different tracks.

Do not add a foreign key to `tracks` or cascade-delete playlist entries when library records change.

## 3. PlaylistStore and mutation rules

`PlaylistStore` (`library/playlist/`) is the only writer of playlist data.

Established behavior:

- Mutations are serialized with a `Mutex`.
- Database work runs on `Dispatchers.IO`.
- Each operation uses one `runInTransaction`.
- A failed operation must leave the database unchanged.
- `PlaylistResult.Failed` represents an operation failure.
- `PlaylistResult.Stale` represents identifiers that are no longer valid.
- `PlaylistResult.Unchanged` represents a no-op, such as a move that changes nothing.
- `MainActivity` launches playlist edits in the application scope (`appScope`).

Do not write playlist tables directly from UI code, import screens, or other consumers. Route all mutations through `PlaylistStore`.

### Position management

`PlaylistPositions` maintains manual ordering using spaced `Long` positions.

- `STEP` is 1024.
- Positions stay within ±2^61.
- Appending assigns a position after the last entry.
- Moving an entry normally writes one row at the midpoint between its new neighbors.
- If there is no available midpoint, positions are compacted in two phases within the same transaction.

Compacting 10,000 entries takes approximately 1.1–2.0 seconds in the measured implementation. This behavior has been accepted by the owner.

Do not replace it with windowed compaction or a different ordering model without approval.

## 4. Playlist playback

Implementation: `playback/PlaylistPlayback.kt`.

`playableQueue` determines which playlist entries can currently be played.

- Available entries are passed in playlist order.
- Duplicate entries remain separate appearances.
- Unavailable entries are skipped.
- A single notice reports skipped unavailable entries.
- The resulting playback queue is a copy; playing a playlist does not mutate the playlist itself.

Playback actions:

- Normal playback uses `playTracks`.
- Shuffle playback uses `shuffleAll`.

Do not treat the playlist as the live playback queue. Queue identity, shuffle behavior, and playback-session persistence are documented in `PLAYBACK.md`.

## 5. Screens and user operations

Implementation: `ui/PlaylistScreens.kt`.

### Playlist list

- Playlists appear in manual order.
- Reordering supports drag and the accessible «Subir» / «Bajar» actions.
- «Nueva playlist» can create an empty playlist or import a file.
- Each playlist has a menu with:
  - Play.
  - Shuffle.
  - Rename.
  - Delete, with confirmation.

The list is composed after Room delivers the playlist data. Before that, only the «Nueva playlist» row is shown. This avoids restoring a list position against a temporary one-row layout.

### Playlist detail

A playlist page contains a `DetailHeader` followed by its entries.

The header includes:

- Custom cover, when available.
- Cover width of 35% of the header width.
- Cover size between 112 and 160 dp.
- Tappable playlist title to rename.
- Description, editable through `DescriptionDialog`.
- «Agregar descripción» hint when no description exists.

Description rules:

- Maximum 300 UTF-16 code units.
- `limitDescription` must never split a surrogate pair.

Unavailable entries appear dimmed.

### Adding entries

Songs can be added through:

- «Agregar a playlist» in song menus.
- Selection mode in supported library and playlist screens.
- The selection action bar.

When adding multiple selected songs, preserve their displayed list order.

«Agregar a playlist» → «Nueva playlist» creates a playlist by asking only for its name. It does not open the file-import flow.

### Playlist entry operations

Preserve the existing distinction between playlist ordering and playback ordering.

Playlist edits must operate on playlist entry identities (`entryId`), not only on `trackId`, because the same track can appear multiple times.

## 6. Custom playlist covers

Custom covers use the system photo picker through `PickVisualMedia`. No broad storage permission is required.

Implementation:

- `PlaylistCoverProcessor`.
- AndroidX `ExifInterface`.
- Playlist-specific `ArtworkStore`.

### Processing constraints

- Maximum input size: 5 MB.
- Decode using subsampling.
- Apply EXIF orientation.
- Crop a centered square.
- Maximum output dimension: 512 × 512 px.
- Encode as JPEG at quality 85.
- Name the resulting file using its SHA-256 hash.

### Storage and consistency

Covers are stored in the application's private directory:

`filesDir/playlist-covers/`

`PlaylistStore.setCover` performs the following sequence:

1. Write the cover file.
2. Update the Room record.
3. Delete files that are no longer referenced.

`sweepCovers()` runs once per process to clean up unused cover files.

Preserve this ordering so a database record does not point to a cover file that has not yet been written.

### Rejected cover design

The 2×2 album-cover mosaic was dropped permanently by owner decision.

Do not reintroduce it or reopen that design without explicit approval.

## 7. Playlist import

Implementation:

- `library/playlist/imports/`
- `ui/PlaylistImport.kt`
- `PlaylistImporter`, app-scoped in `NezhApplication`.

Importing a playlist file always creates a new, independent playlist.

Entry point:

`Playlists` → `Nueva playlist` → import.

The import flow is separate from creating an empty playlist.

### Supported formats

`parsePlaylistFile` selects the parser by file extension.

| Extension | Format and behavior |
|---|---|
| `.m3u` | M3U; encoding detected. |
| `.m3u8` | M3U8; UTF-8. |
| `.txt` | iTunes text export; UTF-8 or UTF-16. |
| `.tsv` | iTunes tab-separated export; UTF-8 or UTF-16. |
| `.xml` | iTunes XML export. |
| `.plist` | iTunes XML property list. |

Additional parser behavior:

- TXT/TSV supports CR line endings.
- HFS and Windows paths are supported in TXT/TSV.
- Each TXT/TSV row must contain the same number of fields as its header.
- POSIX paths in TSV are not supported.
- XML is parsed with `android.util.Xml`.
- XML DOCTYPE internal subsets and undeclared entities are rejected.

Import limits:

- Maximum file size: 10 MB (`MAX_IMPORT_BYTES`).
- Maximum entries: 20,000 (`MAX_IMPORT_ENTRIES`).

Do not increase these limits or weaken XML protections without reviewing memory, parsing, and security implications.

## 8. Track matching

Matching is performed only against the accessible library in `LibraryState`.

The importer must not search arbitrary device storage or assume that paths from another operating system are accessible.

Matching follows this order:

### 1. Exact filename

`LibraryFileIndex` looks for the exact filename, including extension.

- Unicode is normalized to NFC.
- Matching is case-sensitive.
- When multiple candidates exist, folders are considered by configured position.
- Within that order, traversal is depth-first, with files before subfolders.

### 2. Tag validation and metadata matching for TXT, TSV, XML, and PLIST

Tag validation always applies to these formats, whether or not the filename matches:

- The entry's tags must agree with the library track's tags.
- A tag conflict blocks the entry, even when the filename matches exactly.

Fallback, only when the filename does not identify a track:

- Exactly one song must have equal title, artist, and album.
- `TrackTags.kt` uses the actual tagged title, never a title inferred from the filename.

Neither the tag validation nor this fallback applies to M3U/M3U8, which follow steps 3 and 4 when the filename does not match.

### 3. M3U and M3U8 title/artist matching

If the filename does not match, the importer can use the iTunes `#EXTINF` form:

`Title - Artist`

Requirements:

- There must be exactly one ` - ` separator.
- Title and artist must match the library tags.
- Exactly one candidate must exist.

`TitleArtistIndex` implements this lookup.

### 4. M3U composite-credit suggestions

If strict title-and-artist matching finds no result, M3U imports can produce suggestions using composite artist credits.

Examples:

- `A / B`
- `A; B`
- The first component of a composite credit.

`CompositeCreditIndex` generates these suggestions.

They are never imported automatically. The user must confirm each suggestion in the preview through `ImportStep.Preview.chosen`.

Do not convert suggestions into automatic matches or silently select ambiguous candidates.

## 9. Import flow and preview

`PlaylistImporter` is app-scoped in `NezhApplication`.

It keeps these states separately:

- Current import step.
- Pending file open.
- Pending import report.

This allows the preview and its selections to survive Activity recreation.

### Preview

- Uses one `LazyColumn`.
- Includes a sticky header: «Posibles coincidencias por confirmar · X de N seleccionadas».
- Allows the user to edit the new playlist name.
- Shows suggestions requiring explicit confirmation.
- Import is blocked while the library is loading or scanning.

### Import result

Only matched or explicitly confirmed songs are stored.

- Preserve the order from the imported file.
- Repeated songs become separate playlist entries.
- Each imported entry retains its `sourceFileName`.
- Entries that were not found are not added to the playlist; they appear in the report.

After successful creation, the new playlist opens.

### Import report

The report can be saved using:

`CreateDocument("text/plain")`

Write the file using mode `"wt"`.

Do not use plain `"w"`: it left stale trailing bytes on API 29 and API 37.

The report:

- Is bilingual (English first, Spanish second).
- Uses `ReportLanguages`.
- Escapes CR, LF, and tab characters.
- Lists entries that were not found.
- May include similar-name suggestions from `SimilarFileNames`.

Similar-name suggestions are informational only. They must never be treated as successful matches.

### Validation

The import flow was validated using the owner's real iTunes exports:

- TXT.
- XML.
- M3U.
- M3U8.

Validation was performed on the Moto on 2026-12-08.

Preserve this real-export compatibility when changing the parsers or matching rules.

## 10. Change constraints

Before modifying playlist behavior:

- Inspect `PlaylistStore`, its models, database entities, and tests.
- Preserve entry UUID identity and duplicate appearances.
- Preserve unavailable entries when library tracks disappear.
- Keep all writes inside `PlaylistStore`.
- Preserve transaction boundaries and failure semantics.
- Preserve ordering semantics and the accepted compaction behavior.
- Preserve import matching rules and explicit user confirmation.
- Preserve custom-cover write ordering and cleanup.
- Preserve API 23 compatibility.
- Add or update tests for changed behavior.

Any Room schema change requires prior approval and must follow the migration policy in `LIBRARY.md`.

Avoid broad refactors and do not mix playlist data operations with UI presentation or playback queue implementation.