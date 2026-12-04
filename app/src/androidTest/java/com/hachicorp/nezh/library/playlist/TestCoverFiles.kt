package com.hachicorp.nezh.library.playlist

import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.library.artwork.ArtworkStore
import java.io.File
import java.util.UUID

/** A playlist cover directory of its own for a test's PlaylistStore, in the app's cache directory. */
fun testCoverFiles(): ArtworkStore =
    ArtworkStore(File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "playlist-covers-test-${UUID.randomUUID()}"))
