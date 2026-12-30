package com.nezhlabs.nezh.playback.cast

import com.nezhlabs.nezh.playback.PlaybackErrorKind
import com.nezhlabs.nezh.playback.PlaybackErrorKind.FILE
import com.nezhlabs.nezh.playback.PlaybackErrorKind.OTHER
import com.nezhlabs.nezh.playback.PlaybackErrorKind.PERMISSION
import com.nezhlabs.nezh.playback.PlaybackErrorStage
import com.nezhlabs.nezh.playback.PlaybackErrorStage.DECODER
import com.nezhlabs.nezh.playback.PlaybackErrorStage.READ_FILE
import com.nezhlabs.nezh.playback.cast.CastMediaErrors.LOAD_FAILED
import com.nezhlabs.nezh.playback.cast.CastMediaErrors.MEDIA_DECODE
import com.nezhlabs.nezh.playback.cast.CastMediaErrors.MEDIA_NETWORK
import com.nezhlabs.nezh.playback.cast.CastMediaErrors.MEDIA_SRC_NOT_SUPPORTED
import com.nezhlabs.nezh.playback.cast.RemoteFailureSignal.Delivery
import com.nezhlabs.nezh.playback.cast.RemoteFailureSignal.LoadFailed
import com.nezhlabs.nezh.playback.cast.RemoteFailureSignal.Media
import com.nezhlabs.nezh.playback.cast.RemoteFailureSignal.ReceiverGaveUp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** stage6r-b1-design.md §8. */
class RemoteFailuresTest {

    private fun classify(signal: RemoteFailureSignal, first: Boolean = false) = classifyRemoteFailure(signal, first)
    private fun failure(kind: PlaybackErrorKind, stage: PlaybackErrorStage, transfer: Boolean = false) = RemoteFailure(kind, stage, transfer)

    @Test
    fun theFileGoneIsAFileError() {
        assertEquals(failure(FILE, READ_FILE), classify(Delivery.FILE_GONE))
        assertEquals(failure(FILE, READ_FILE), classify(Delivery.FILE_GONE, first = true))
    }

    @Test
    fun aRevokedPermissionIsAPermissionError() {
        assertEquals(failure(PERMISSION, READ_FILE), classify(Delivery.PERMISSION_REVOKED))
        assertEquals(failure(PERMISSION, READ_FILE), classify(Delivery.PERMISSION_REVOKED, first = true))
    }

    @Test
    fun aFormatTheReceiverCannotPlayIsAFileErrorAtTheDecoder() {
        listOf(MEDIA_DECODE, MEDIA_SRC_NOT_SUPPORTED).forEach { code ->
            HttpOutcome.entries.forEach { outcome ->
                assertEquals("$code $outcome", failure(FILE, DECODER), classify(Media(code, outcome), first = true))
            }
        }
    }

    @Test
    fun aNetworkOrLoadErrorIsJudgedByTheTokensHttpOutcome() {
        listOf(MEDIA_NETWORK, LOAD_FAILED).forEach { code ->
            assertEquals(failure(FILE, READ_FILE), classify(Media(code, HttpOutcome.NOT_FOUND)))
            assertEquals(failure(PERMISSION, READ_FILE), classify(Media(code, HttpOutcome.FORBIDDEN)))
            // Served, or never asked for: the receiver cannot reach the phone.
            assertEquals(failure(OTHER, PlaybackErrorStage.OTHER), classify(Media(code, HttpOutcome.SERVED)))
            assertEquals(failure(OTHER, PlaybackErrorStage.OTHER, transfer = true), classify(Media(code, HttpOutcome.NO_REQUEST), first = true))
        }
    }

    @Test
    fun otherFailuresEndCastingOnlyOnTheFirstLoad() {
        val others = listOf(
            Delivery.SERVER_UNAVAILABLE,
            LoadFailed(2100),
            Media(null, HttpOutcome.SERVED),
            Media(999, HttpOutcome.SERVED),
            Media(MEDIA_NETWORK, HttpOutcome.SERVER_ERROR),
            Media(MEDIA_NETWORK, HttpOutcome.CLIENT_GONE),
        )
        others.forEach { signal ->
            assertEquals("$signal", failure(OTHER, PlaybackErrorStage.OTHER, transfer = true), classify(signal, first = true))
            assertEquals("$signal", failure(OTHER, PlaybackErrorStage.OTHER), classify(signal, first = false))
        }
    }

    // --- D5 (stage7-incident-investigation.md §1.7) ------------------------------------------------

    private val undocumented = listOf(ReceiverSupport.NOT_DOCUMENTED, ReceiverSupport.OUTSIDE_DOCUMENTED_LIMITS)
    private val documented = listOf(ReceiverSupport.DOCUMENTED, ReceiverSupport.CODEC_DOCUMENTED, null)

    @Test
    fun aReceiverThatGivesUpOnAnUndocumentedFormatIsAFileErrorAtTheDecoder() {
        undocumented.forEach { support ->
            HttpOutcome.entries.forEach { outcome ->
                assertEquals("$support $outcome", failure(FILE, DECODER), classify(ReceiverGaveUp(support, outcome)))
            }
        }
    }

    @Test
    fun aReceiverThatGivesUpOnADocumentedFormatIsOther() {
        documented.forEach { support ->
            assertEquals("$support", failure(OTHER, PlaybackErrorStage.OTHER), classify(ReceiverGaveUp(support, HttpOutcome.CLIENT_GONE)))
        }
    }

    @Test
    fun aReceiverThatGivesUpAfterAcceptingTheLoadIsNeverATransferFailure() {
        (undocumented + documented).forEach { support ->
            assertFalse("$support", classify(ReceiverGaveUp(support, HttpOutcome.SERVED), first = true).transferFailure)
        }
    }

    @Test
    fun aGenericLoadFailureOfAnUndocumentedFormatIsAFileErrorAtTheDecoder() {
        undocumented.forEach { support ->
            assertEquals("$support", failure(FILE, DECODER), classify(LoadFailed(CAST_STATUS_FAILED, support), first = true))
            assertEquals("$support", failure(FILE, DECODER), classify(LoadFailed(CAST_STATUS_FAILED, support)))
        }
    }

    @Test
    fun otherLoadFailuresStayOther() {
        // A documented format, or another status code: nothing proves the file is at fault.
        documented.forEach { support ->
            assertEquals("$support", failure(OTHER, PlaybackErrorStage.OTHER, transfer = true), classify(LoadFailed(CAST_STATUS_FAILED, support), first = true))
        }
        assertEquals(failure(OTHER, PlaybackErrorStage.OTHER, transfer = true), classify(LoadFailed(2103, ReceiverSupport.NOT_DOCUMENTED), first = true))
    }

    @Test
    fun aFileErrorSkipsUnderTodaysConditions() {
        assertTrue(canSkipAfterFailure(FILE, playWhenReady = true, consecutiveSkips = 0, queueSize = 5, hasNext = true))
        assertTrue(canSkipAfterFailure(FILE, playWhenReady = true, consecutiveSkips = 3, queueSize = 5, hasNext = true))
    }

    @Test
    fun eachConditionAloneStopsTheSkip() {
        assertFalse(canSkipAfterFailure(PERMISSION, true, 0, 5, true))
        assertFalse(canSkipAfterFailure(OTHER, true, 0, 5, true))
        assertFalse(canSkipAfterFailure(FILE, false, 0, 5, true))
        // maxConsecutiveSkips(5) = 4: every other entry tried once.
        assertFalse(canSkipAfterFailure(FILE, true, 4, 5, true))
        assertFalse(canSkipAfterFailure(FILE, true, 0, 5, false))
        assertFalse(canSkipAfterFailure(FILE, true, 0, 1, true))
    }
}
