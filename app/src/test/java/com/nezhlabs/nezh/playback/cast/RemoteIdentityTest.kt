package com.nezhlabs.nezh.playback.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteIdentityTest {
    private val entry = "3f1c2a9e-7b4d-4e21-9a0f-2c6d8e1b5a77"

    private val run = RemoteContentId.PROCESS_RUN

    @Test
    fun aContentIdNamesThisProcessTheEntryAndTheLoad() {
        assertEquals("nezh:$run:$entry:42", RemoteContentId(entry, 42).value)
    }

    @Test
    fun theProcessRunIsATechnicalTokenFixedForTheProcess() {
        // D3: 64 random bits as hex; no time, device, user or library data in it.
        assertTrue(run, Regex("[0-9a-f]{16}").matches(run))
        assertEquals(run, RemoteContentId(entry, 1).run)
        assertEquals(run, RemoteContentId("9d0e7f6a-1111-4222-8333-444455556666", 9).run)
    }

    @Test
    fun aContentIdParsesBackToItsEntryAndLoad() {
        assertEquals(RemoteContentId(entry, 42), RemoteContentId.parse("nezh:$run:$entry:42"))
    }

    @Test
    fun aLoadOfAnotherProcessIsNotThisProcesss() {
        // D3 (stage7-results.md): after a process death the receiver still held the old process's
        // `nezh:<entry>:0`, and the new process's first load (also seq 0) accepted its status.
        val other = RemoteContentId(entry, 0, run = "0123456789abcdef")
        assertNull(RemoteContentId.parse(other.value, run = "fedcba9876543210"))
        assertEquals(other, RemoteContentId.parse(other.value, run = "0123456789abcdef"))
        // The format before D3 had no run: never this process's.
        assertNull(RemoteContentId.parse("nezh:$entry:0"))
    }

    @Test
    fun twoLoadsOfTheSameTrackAreDifferentEntriesOrLoads() {
        val first = RemoteContentId(entry, 1)
        val duplicate = RemoteContentId("9d0e7f6a-1111-4222-8333-444455556666", 2)
        val reload = RemoteContentId(entry, 3)
        assertEquals(3, setOf(first.value, duplicate.value, reload.value).size)
        listOf(first, duplicate, reload).forEach { assertEquals(it, RemoteContentId.parse(it.value)) }
    }

    @Test
    fun mediaThatIsNotNezhsIsNotParsed() {
        listOf(
            null,
            "",
            "http://192.168.1.20:8080/m/abc",
            "nezh:",
            "nezh:$entry",
            "nezh::5",
            "nezh:$entry:",
            "nezh:$entry:x",
            "nezh:$entry:-1",
            "other:$entry:5",
            "nezh:a:b:5",
            "nezh:$run:$entry",
            "nezh:$run::5",
            "nezh:$run:$entry:x",
            "nezh:$run:$entry:-1",
            "nezh:${run.uppercase()}:$entry:5",
            "nezh::$entry:5",
            "nezh:$run:a:b:5",
        ).forEach { assertNull(it, RemoteContentId.parse(it)) }
    }

    @Test(expected = IllegalArgumentException::class)
    fun anEntryIdWithTheSeparatorIsRefused() {
        RemoteContentId("a:b", 1)
    }

    @Test
    fun sessionEventsAreCurrentOnlyForTheLiveSession() {
        assertEquals(EventMatch.CURRENT, matchSession(activeGen = 4, gen = 4))
        assertEquals(EventMatch.OTHER_SESSION, matchSession(activeGen = 4, gen = 3))
        assertEquals(EventMatch.OTHER_SESSION, matchSession(activeGen = null, gen = 4))
    }

    @Test
    fun loadEventsAreCurrentOnlyForTheLiveSessionAndTheCurrentLoad() {
        assertEquals(EventMatch.CURRENT, matchLoad(activeGen = 4, currentSeq = 7, gen = 4, seq = 7))
        // Next pressed while the end of the previous track was in flight; a PLAYING status for the old track.
        assertEquals(EventMatch.OTHER_LOAD, matchLoad(activeGen = 4, currentSeq = 8, gen = 4, seq = 7))
        assertEquals(EventMatch.OTHER_SESSION, matchLoad(activeGen = 4, currentSeq = 7, gen = 3, seq = 7))
        assertEquals(EventMatch.OTHER_SESSION, matchLoad(activeGen = null, currentSeq = 7, gen = 4, seq = 7))
        // Media that is not Nezh's, and any load event before the first load.
        assertEquals(EventMatch.OTHER_LOAD, matchLoad(activeGen = 4, currentSeq = 7, gen = 4, seq = null))
        assertEquals(EventMatch.OTHER_LOAD, matchLoad(activeGen = 4, currentSeq = null, gen = 4, seq = 0))
    }

    @Test
    fun onlyANewerSessionIsAdopted() {
        assertTrue(adoptsSession(highestGen = -1, gen = 0))
        assertTrue(adoptsSession(highestGen = 5, gen = 6))
        // A start overlapping a resume: the older one arrives late.
        assertFalse(adoptsSession(highestGen = 6, gen = 5))
        assertFalse(adoptsSession(highestGen = 6, gen = 6))
    }
}
