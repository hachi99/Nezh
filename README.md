# Nezh

Nezh is an independent local music player for Android, designed for managing and playing personal music collections.

The project focuses on local music playback, user-controlled library organization, and a straightforward listening experience without requiring streaming services or user accounts.

## About

Nezh is an Android music player that works with music files stored on the device.

Instead of scanning the entire device storage, Nezh allows users to select the folders they want to include in their music library. This helps keep music collections separate from unrelated audio files, such as voice recordings, downloaded files, and messaging app audio.

The application maintains a local music library and provides different ways to browse and play its contents.

## Project Principles

- **Reliability:** Consistent and dependable playback is a core development priority.
- **User control:** Users decide how their music library is organized and managed.
- **Local-first:** Music playback and library management do not depend on streaming services.
- **Simplicity:** The interface focuses on essential music library and playback functionality.

## Features

### Implemented

**Music Library**
- Select and manage multiple music folders.
- Folder selection through Android Storage Access Framework (SAF).
- Recursive scanning of selected folders and subdirectories.
- Persistent access permissions for selected folders.
- Exclusion of directories containing `.nomedia`.
- Detection and prevention of duplicate library entries.
- Handling of inaccessible folders and files.
- Local indexing of music metadata.

**Library Navigation**
- Browse music by songs, artists, albums, and genres.
- Dedicated artist, album, and genre views.
- Artist navigation to albums and their tracks.
- Genre navigation to artists, albums, and tracks.
- Contextual album grouping when browsing artists and genres.
- Shuffle playback within artist, album, and genre detail views.

**Playback**
- Local audio playback.
- Background playback.
- Android MediaSession integration.
- Playback controls through system media controls.
- Persistent playback sessions.
- Restoration of the playback queue and playback position.
- Restoration of shuffle and repeat states.
- Support for Play Next.
- Playback session recovery after application or device restarts.
- Handling of inaccessible tracks during playback restoration.

**Application**
- Persistent local library database.
- Metadata indexing and storage.
- Playback state management.
- Open-source third-party dependency notices and license information.

### Planned

The following features are still under development or planned for future releases:

- Local playlist creation and management.
- Audio ducking.
- Improved audio format compatibility.
- Additional library organization options.
- Further playback and performance improvements.
- Additional library synchronization and backup capabilities.

This list may change as development progresses.

## Technologies

Nezh is developed for Android using the following technologies:

- **Kotlin:** Primary programming language.
- **Jetpack Compose:** User interface development.
- **AndroidX Media3 / ExoPlayer:** Audio playback engine.
- **MediaSessionService:** Background playback and system media controls.
- **Android Storage Access Framework (SAF):** User-controlled access to music folders.
- **Room:** Local database for library indexing and metadata persistence.
- **Kotlin Coroutines and Flow:** Asynchronous operations and reactive state management.

## Audio Format Compatibility

Audio format compatibility depends on the decoders available on the Android platform and the capabilities of the device.

Nezh uses Android's available decoding capabilities through its playback engine. Consequently, support for certain formats may vary between devices and Android versions.

Formats without an available compatible decoder cannot be guaranteed to play.

## Project Status

**Currently in active development.**

Nezh has progressed beyond its initial playback and folder-management implementation. Core library navigation, metadata indexing, and persistent playback session functionality are implemented.

Development is ongoing, and some planned features have not yet been implemented.

The application is not yet considered a stable release. Bugs, incomplete functionality, and changes to existing features may occur during development.

## Third-Party Components

Nezh uses open-source third-party libraries and components.

Their respective license notices and copyright information are available within the application under:

**More → License Notices**

## Project Philosophy

Nezh is built around the idea that a music player should give users control over their own music collections.

It does not require a streaming subscription or an online music catalog. Its purpose is to provide a way to organize and listen to music stored locally on an Android device.

---

*Nezh is an independent project and is not affiliated with any music streaming service or hardware manufacturer.*
