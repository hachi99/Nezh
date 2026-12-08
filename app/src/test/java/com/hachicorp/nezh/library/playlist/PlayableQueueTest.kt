package com.hachicorp.nezh.library.playlist

import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.db.PlaylistEntryEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/** What plays from a playlist: its available entries in their saved order, from the one chosen. */
class PlayableQueueTest {

    private val folder = FolderKey("p", "Music")
    private fun track(id: String) = Track(id = id, documentUri = "content://p/$id", title = id, relativePath = "Music/$id", folder = folder)
    private var n = 0
    private fun entry(trackId: String?) =
        PlaylistEntryEntity("e${n++}", "pl", n * 1024L, trackId, trackId ?: "Untitled", null, null, null, 0)

    private val a = track("a")
    private val b = track("b")
    private val c = track("c")
    private val library = listOf(a, b, c).associateBy { it.id }

    @Test
    fun everyEntryPlaysInItsSavedOrderDuplicatesIncluded() {
        val entries = listOf(entry("b"), entry("a"), entry("b"), entry("c"))
        val queue = playableQueue(entries, library)
        assertEquals(listOf(b, a, b, c), queue.tracks)
        assertEquals(0, queue.startIndex)
        assertEquals(0, queue.skipped)
    }

    @Test
    fun itStartsAtTheEntryChosenEvenAmongDuplicates() {
        val entries = listOf(entry("b"), entry("a"), entry("b"), entry("c"))
        assertEquals(2, playableQueue(entries, library, startEntryId = entries[2].entryId).startIndex)
        assertEquals(0, playableQueue(entries, library, startEntryId = entries[0].entryId).startIndex)
    }

    @Test
    fun unavailableEntriesAreSkippedAndCountedAndTheStartFollowsTheAvailableOnes() {
        val entries = listOf(entry("gone"), entry("a"), entry("gone"), entry("b"), entry("gone2"), entry("c"))
        val queue = playableQueue(entries, library, startEntryId = entries[3].entryId)
        assertEquals(listOf(a, b, c), queue.tracks)
        assertEquals("b is the second available one", 1, queue.startIndex)
        assertEquals(3, queue.skipped)
    }

    @Test
    fun nothingAvailableIsAnEmptyQueue() {
        val queue = playableQueue(listOf(entry("x"), entry("y")), library)
        assertEquals(emptyList<Track>(), queue.tracks)
        assertEquals(2, queue.skipped)
    }

    @Test
    fun anEmptyPlaylistIsAnEmptyQueue() {
        val queue = playableQueue(emptyList(), library)
        assertEquals(emptyList<Track>(), queue.tracks)
        assertEquals(0, queue.skipped)
    }

    @Test
    fun entriesWithoutATrackAreSkippedAndCountedAndCannotBeTheStart() {
        val entries = listOf(entry(null), entry("a"), entry(null), entry("b"))
        val queue = playableQueue(entries, library, startEntryId = entries[2].entryId)
        assertEquals(listOf(a, b), queue.tracks)
        assertEquals("an entry without a track is not available: start at the first", 0, queue.startIndex)
        assertEquals(2, queue.skipped)
    }

    @Test
    fun theCurrentLibraryTrackPlaysNotTheSnapshot() {
        val moved = a.copy(documentUri = "content://p/elsewhere/a", title = "A (retagged)")
        val queue = playableQueue(listOf(entry("a")), mapOf("a" to moved))
        assertEquals("content://p/elsewhere/a", queue.tracks.single().documentUri)
    }
}
