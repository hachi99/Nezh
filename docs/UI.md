# Nezh — UI

## 1. Scope and principles

This document describes Nezh's user interface: navigation, responsive layouts, library browsing, search, collection screens, selection mode, Now Playing, queue presentation, and UI state restoration.

Core principles:

- Playback must remain independent of UI composition and navigation.
- Changing sections must never modify playback.
- UI state should be preserved across configuration changes where explicitly specified.
- Layout decisions must use the space actually available, not device orientation alone.
- Accessibility actions must accompany important gesture-based interactions.
- Avoid unnecessary recomposition, background work, polling, timers, or continuous activity.
- All user-facing strings must use Android string resources and support English and Spanish.

Playlist data, mutations, import behavior, and persistence are specified in `PLAYLISTS.md`. Playback internals are specified in `PLAYBACK.md`. Localization and UI-state architecture are specified in `ARCHITECTURE.md`; test environments and limitations in `TESTING.md`.

## 2. Main navigation

### Sections and navigation model

`SectionBar` (`ui/MainNavigation.kt`) provides seven sections in the default order:

1. Música
2. Artistas
3. Álbumes
4. Géneros
5. Playlists
6. Buscar
7. Más

Géneros is hidden by default through `Section.hiddenByDefault`.

The six normal sections can be hidden, including all six at once. Más can never be hidden, but it can be reordered.

`SectionLayout` (`ui/Sections.kt`) can only be built valid. When a stored order omits a section, that section is appended using its default visibility.

### Section persistence

`SectionStore` uses SharedPreferences (`sections`) to persist:

- Section order.
- Hidden sections.
- Last visited section.

The stored configuration is read once on a background thread. The screen waits for it before displaying the main navigation.

Never change `Section.key` values: doing so would invalidate existing user configurations. Damaged stored values are repaired.

On startup, Nezh opens the last visited section if it is still visible. Otherwise, it opens Música, or Más if Música is unavailable.

### Más

Más provides:

- Hidden sections, only when at least one section is hidden.
- Editar secciones, with visibility switches and drag or «Subir»/«Bajar» reordering.
- Carpetas de música, for SAF folder management.
- Tema, stored by `ThemeSettingsStore` and read by `MainActivity` before it draws.
- The license notice.

Pages opened from Más keep Más selected. Back returns to Más.

### Navigation presentation

Navigation labels must never be cut off. They shrink to 10 sp; if they still do not fit, or an item would become narrower than 48 dp, the bar scrolls horizontally.

`PlayerScreen` owns the saveable `Destination`. Each section retains its own UI state through a `SaveableStateHolder`.

Changing sections must not affect playback.

Icons use Material Design assets (Apache 2.0), with each file naming its icon.

## 3. Responsive layouts

Layout decisions use the available space through `BoxWithConstraints`, never orientation alone. Nezh does not use `WindowSizeClass` or an adaptive-layout library.

### Navigation rail

`useNavigationRail(width, height)` selects the rail only when:

- The available area is wider than it is tall.
- At least 360 dp of content width remains beside an 80 dp rail.

In this layout, `SectionRail` uses Material `NavigationRail`, preserving the same sections, order, icons, labels, and colors as the bottom bar. It scrolls vertically when height is limited.

The title bar, content, scan ribbon, and mini player form the column to its right.

Otherwise, Nezh uses the bottom navigation bar. A narrow split-screen window must keep the bottom bar.

### Now Playing

`coverBesideDetails(width, height)` places the cover beside the track details when:

- The available area is wider than tall.
- At least 320 dp remain for the details.

The cover occupies the available height, but no more than half the width. Details are capped at 480 dp and scroll in short windows.

Otherwise, the existing portrait arrangement is used.

The lyrics open/closed state belongs above both arrangements, so it survives rotation.

### Alphabet index

The alphabet index is composed only when its 27 letters can each be at least 10 dp tall (`alphabetIndexFits`, requiring 360 dp of letters).

When it does not fit, the index is not composed at all: it must not leave a touch area or back-gesture exclusion region. The list scrolls normally.

Rows retain their 24 dp end margin in either layout.

### Search layout

Below 360 dp of available height (`FixedSearchHeaderMinHeight`), the search field, checkbox, and result count scroll with the results. The selection bar remains fixed.

Taller layouts keep the search field fixed.

### Queue sheet

In landscape, the queue sheet retains Material's 640 dp maximum width and is centered (owner decision).

### Scan ribbon

`ScanRibbon` displays «Escaneando biblioteca…» (`library_scanning`) in every section while `LibraryState.isScanning`.

It appears immediately above the mini player and:

- Uses its own row.
- Is not interactive.
- Is a polite live region.
- Uses the accent background with white text.
- Uses `primary` when white text reaches a contrast ratio of at least 4.5:1; otherwise it uses `primaryContainer` (dark themes).
- Remains visible for 500 ms after scanning ends, preventing flicker between folders.

It replaces the former Música-only progress bar and scanning message. Now Playing covers the ribbon while open.

## 4. Library browsing

### Música

The Música section displays:

- An «Aleatorio» row.
- Songs alphabetically, using `TitleOrder`.
- Sticky letter headers.
- The alphabet index when it fits.
- Per-song menus with:
  - «Reproducir a continuación».
  - «Agregar a la cola».
  - «Agregar a playlist».

Tapping a song starts library playback from that song.

Queue operations are defined in `PLAYBACK.md`; playlist operations are defined in `PLAYLISTS.md`.

### Buscar

Implementation: `ui/LibrarySearch.kt` and `ui/SearchScreen.kt`.

Search operates entirely in memory over `LibraryState.tracks`. It must not issue Room queries.

Searchable fields:

- Title.
- Performer.
- Album.
- File name without its extension.

Matching ignores case and Latin accents through `searchKey`. `isLatin` replaces `Character.UnicodeScript` to maintain API 23 compatibility.

Every query word must match at least one searchable field.

The index is built once per library version. Each query runs after a 200 ms delay and off the main thread.

Library versions must be compared by content (`==`), never by object identity. An identity check previously caused Buscar to remain blank after the startup scan (fixed 2026-12-07).

Results are grouped by artist through `searchGroups`; unknown artists appear last.

Tapping a result:

- Plays every matching result from that song when «Reproducir coincidencias» is checked.
- Plays only that song when the option is unchecked.

The option is enabled by default and persisted by `SearchSettingsStore` in SharedPreferences (`search`, key `play_matches`).

Opening Now Playing clears search focus so the keyboard cannot reappear over the player.

### Artistas, Álbumes, and Géneros

Implementation: `ui/LibraryCollections.kt` and `ui/CollectionScreens.kt`.

Collections are derived in memory from `LibraryState.tracks` once per library version through the shared `CollectionsCache`.

Names are compared with a secondary-strength collator.

Grouping rules:

- Albums are identified by album name plus `albumOwner`.
- Artists are performers; an album artist alone is not an artist.
- Genres use the entire genre field, without splitting it.
- Unknown entries appear last.

Screen behavior:

- Artist pages display albums, oldest first.
- Album pages use `DetailHeader` for the identity block and display songs alphabetically, grouped by artist. Individual song rows do not show covers.
- Genre pages display their artists.
- «Shuffle all» (`collection_shuffle_all`) is available only on artist, genre, and album pages (owner decision).

Each section maintains a saveable stack of `CollectionPage` entries. Back pops one page and is disabled while Now Playing is open.

If a page's entry disappears from the library, that page automatically pops back.

Measured performance from `CollectionsBenchmarkTest` on API 29:

| Library size | Time |
|---:|---:|
| 1,000 tracks | 38 ms |
| 10,000 tracks | 196 ms |
| 50,000 tracks | ~960 ms |

### Favorites

The Favorites page lists favorites in library title order (`TitleOrder`). Unavailable favorites are marked and skipped in playback. Persistence rules are in `LIBRARY.md`, Section 9.

### Selection mode

Selection mode is explicit: users tap «Seleccionar». Long press must not activate it.

It is available in:

- Música.
- Buscar.
- Album pages.
- Playlist pages.

Tapping an item toggles its selection.

The action bar offers «Agregar a playlist», and also «Eliminar» on playlist pages. Selected tracks are added in their current list order.

Back exits selection mode first. Changing the Buscar query clears the selection.

Playlist-specific selection and mutation behavior is documented in `PLAYLISTS.md`.

## 5. Now Playing and mini player

### Now Playing presentation

Implementation: `ui/NowPlaying.kt`.

`NowPlayingScreen` opens over the current section using `AnimatedVisibility`. The underlying section remains composed but is hidden from accessibility.

Opening Now Playing clears focus. Back closes it.

The screen contains:

- `CoverWithLyrics`.
- Track title, artist, and album, right-aligned.
- The segmented seek bar.
- Transport controls, with shuffle and repeat.
- A scrollable technical-information sheet (`TechnicalInfo`).

### Segmented seek bar

Implementation: `ui/SegmentedSeekBar.kt`.

The visual style is "Retro Accent":

- 4 dp segments.
- 2 dp gaps.
- 14 dp visual height.
- 48 dp touch area.

A seek is committed once, on gesture release. A cancelled gesture must not seek.

### Cover gestures

Implementation: `ui/PlaybackGestures.kt`, through `coverGestures`.

A single gesture recognizer determines the interaction zone from the touch-down position, divided into three horizontal areas.

- Center tap: show or hide lyrics.
- Hold the left third: rewind.
- Hold the right third: fast-forward.
- Horizontal swipe anywhere on the cover: change track.

`TrackScan` controls rewind and fast-forward:

- Starts at 4× speed.
- Doubles every second, up to 32×.
- Seeks every 200 ms.
- Uses `seekWithinEntry` to remain within the same queue entry.
- Stops one second before the track ends.
- Never changes play/pause state.

Swipe direction is fixed:

- Swipe left: next track.
- Swipe right: previous track.

The owner confirmed this behavior twice. Ask before changing it.

A swipe requires:

- At least 64 dp horizontal distance.
- At least 400 dp/s velocity.
- Horizontal movement at least twice the vertical movement.

It uses `seekToNextMediaItem` or `seekToPreviousMediaItem`, gated by `canSkipToNext` or `canSkipToPreviousTrack`.

Accessibility actions «Retroceder» and «Avanzar» seek by 10 seconds.

The gesture loop reads current state through `rememberUpdatedState`.

### Lyrics overlay

Lyrics appear as white text, horizontally centered line by line and vertically scrollable, over a darkened cover.

Lyrics retrieval and supported embedded formats are documented in `LIBRARY.md`.

### Queue presentation

The queue is presented through a bottom sheet using `QueueTab`.

Its collapsed peek strip displays «Cola · N» and the current shuffle/repeat state.

Queue identity, ordering, and playback behavior are documented in `PLAYBACK.md`.

### Mini player

`MiniPlayerBar` displays:

- Track title.
- Artist · album.
- Previous, play/pause, and next controls in the accent color.

Tapping it or swiping left opens Now Playing.

### Cast-related UI

Cast is Debug-only and is not approved for Release. Its UI must follow the connection-loss and playback-state rules in `PLAYBACK.md`, Section 7.

## 6. UI state and lifecycle

### State preserved across recreation

The following UI state is saved across configuration changes such as rotation:

- Current section and Más page.
- Collection page stacks.
- Open playlist.
- List positions in Música, collections, and Playlists.
- Buscar query and selection.
- Song selection mode and selected IDs.
- Lyrics open/closed state.
- Queue sheet state.
- Text dialogs and their current text:
  - New playlist.
  - Rename.
  - Description.
  - New-playlist chooser.
  - Add to playlist by track IDs.

`SongSelection.Saver` handles song selection state. IDs that no longer exist in the current list are removed through `KeepSelectionWithin`.

Destructive confirmations and menus are intentionally not saved (owner decision).

Playlist-specific restoration behavior is documented in `PLAYLISTS.md`.

### Playlist list restoration

The Playlists `LazyColumn` must not be composed until Room has delivered the playlist data.

Before that, only the «Nueva playlist» row is displayed. Composing the full list with one temporary row caused the restored scroll position to be clamped incorrectly.

### Player reconnection

`PlayerConnection` starts from `LastPlaybackState`, the last real player state another connection observed in memory.

This copy is written only by `publishState` and is presented as `CONNECTING`, without past messages (`provisionalState`).

While connecting:

- The mini player and Now Playing remain visible.
- Their controls are disabled.
- Cover swipe gestures are disabled.
- The position bar is not polled.

Every `PlayerConnection` command is ignored without a controller.

`MainActivity.onDestroy` forgets the saved copy unless `isChangingConfigurations` is true.

After process death, there is no in-memory copy and the UI starts empty, as before.

This provisional UI state must not be mistaken for a live player state.

### Window theme and system bars

`Theme.Nezh` extends `android:Theme.Material.Light.NoActionBar`.

`values-night/themes.xml` uses `android:Theme.Material.NoActionBar`, ensuring the window displayed before Compose draws is dark in dark mode.

Compose uses `NezhTheme`:

- Dynamic color on API 31 and later.
- The template purple color schemes on earlier versions.

The activity enables edge-to-edge through `enableEdgeToEdge()`. The `Scaffold` applies system-bar and display-cutout insets.

### Dialogs and keyboard

In landscape, the software keyboard leaves no room for a whole dialog, because Compose disables fullscreen IME.

Dialog behavior:

- `NameDialog`: pressing keyboard Done confirms when the name is valid.
- Description dialog: multiline input; Enter inserts a new line. Back first closes the keyboard, then the dialog offers Save/Cancel.
- Playlist import preview follows the multiline-dialog behavior.

`DialogKeyboardTest` covers the description dialog behavior.

## 7. Known UI issue

### Intermittent white screen before Now Playing

An intermittent 1–2 second white screen has been observed when unlocking the Moto before Now Playing appears.

The issue does not happen every time and has no confirmed root cause. Logs from the reported incident were no longer available.

The window-theme and reconnection changes described above are not a proven fix.

Capture the next occurrence with logcat filtered to Nezh, with the owner's authorization for that capture.

Any investigation or fix must remain neutral in CPU, memory, and battery usage. Do not introduce:

- Polling.
- Timers.
- Wake locks.
- Persistent services.
- Other continuous background activity.

## 8. Change constraints

Before changing UI behavior:

1. Preserve the separation between UI state and playback state.
2. Preserve API 23 compatibility.
3. Preserve accessibility alternatives for gesture-based actions.
4. Preserve state restoration behavior and the documented exceptions.
5. Keep responsive decisions based on available space rather than orientation alone.
6. Do not change established swipe directions without asking the owner.
7. Do not introduce unnecessary continuous work, polling, or battery-intensive behavior. The existing playback-position updates and `TrackScan` are legitimate and are not prohibited by this rule. They are not a general exemption: any new continuous work or polling needs a concrete need, as required by `ARCHITECTURE.md`, Section 1.
8. Keep all user-facing strings in localized resources.
9. Avoid duplicating playlist or playback implementation rules; refer to `PLAYLISTS.md` and `PLAYBACK.md`.
10. Add or update focused tests for changed behavior.