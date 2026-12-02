package com.hachicorp.nezh.library

import com.hachicorp.nezh.library.db.TrackLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Only removing a folder from the library takes its tracks out of the queue (and so out of the
 * saved playback session); temporary states and rescans never do.
 */
class QueueFilterTest {

    private val music = FolderKey("provider", "primary:Music")
    private val podcasts = FolderKey("provider", "primary:Podcasts")
    private val removed = FolderKey("provider", "primary:Old")

    @Test
    fun tracksOfAFolderTheUserRemovedLeaveTheQueue() {
        val filter = QueueFilter(libraryFolders = setOf(music, podcasts))
        assertFalse(filter.allows(removed))
        assertFalse("an item whose folder cannot be told", filter.allows(null))
    }

    @Test
    fun tracksOfEveryFolderStillInTheLibraryStayWhateverItsState() {
        // Whether the folder is ready, scanning, unavailable or lost its permission: it is in the
        // library, so its entries stay (a permission can be granted again, a card mounted later).
        val filter = QueueFilter(libraryFolders = setOf(music, podcasts))
        assertTrue(filter.allows(music))
        assertTrue(filter.allows(podcasts))
    }

    // Nested folders Music, Music/Rock and Music/Rock/Live (in that order): x.mp3 is in all three.
    private val musicTree = FolderKey("provider", "primary:Music")
    private val rockTree = FolderKey("provider", "primary:Music/Rock")
    private val liveTree = FolderKey("provider", "primary:Music/Rock/Live")
    private fun at(track: String, folder: FolderKey, position: Int) =
        TrackLocation(track, folder.authority, folder.treeDocumentId, position, "content://provider/tree/${folder.treeDocumentId}/document/$track")
    private val x = listOf(at("x", musicTree, 0), at("x", rockTree, 1), at("x", liveTree, 2))

    @Test
    fun aTrackStillInTheLibraryThroughAnotherFolderMovesToThatFile() {
        // Music was removed: x can still be played through Music/Rock.
        val filter = QueueFilter(libraryFolders = setOf(rockTree), relocations = mapOf("x" to "content://rock/x"))
        assertFalse("its old folder is gone", filter.allows(musicTree))
        assertEquals("content://rock/x", filter.relocation("x"))
        assertNull("a track with nowhere to go", filter.relocation("a"))
    }

    @Test
    fun aFolderWithItsPermissionIsPreferredWhateverItsPlace() {
        val chosen = preferredLocations(x, permitted = setOf(musicTree, liveTree), excluding = musicTree)
        assertEquals("Music/Rock comes first but has no permission", at("x", liveTree, 2).documentUri, chosen["x"])
    }

    @Test
    fun withNoFolderWithItsPermissionTheFirstInTheUsersOrderIsUsed() {
        val chosen = preferredLocations(x, permitted = setOf(musicTree), excluding = musicTree)
        assertEquals(at("x", rockTree, 1).documentUri, chosen["x"])
        assertEquals("rows in any order", at("x", rockTree, 1).documentUri, preferredLocations(x.reversed(), setOf(musicTree), musicTree)["x"])
    }

    @Test
    fun theFolderBeingRemovedNeverCountsAndATrackOnlyThereIsAbsent() {
        val onlyInMusic = listOf(at("a", musicTree, 0))
        assertEquals(emptyMap<String, String>(), preferredLocations(onlyInMusic, permitted = setOf(musicTree), excluding = musicTree))
        assertEquals(
            "without a folder being removed, the permitted first one",
            at("x", musicTree, 0).documentUri,
            preferredLocations(x, permitted = setOf(musicTree, rockTree, liveTree))["x"],
        )
    }

    @Test
    fun anEmptyLibraryKeepsNothing() {
        assertFalse(QueueFilter(libraryFolders = emptySet()).allows(music))
    }
}
