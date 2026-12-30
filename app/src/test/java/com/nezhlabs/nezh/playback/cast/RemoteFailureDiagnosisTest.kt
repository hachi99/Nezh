package com.nezhlabs.nezh.playback.cast

import com.nezhlabs.nezh.playback.PlaybackErrorKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * F (2026-12-23): the diagnostic reading of remote failures. It is for the logs only: the decision
 * (D5's kind, stage and skip) never reads it.
 */
class RemoteFailureDiagnosisTest {

    private val outcomes = HttpOutcome.entries
    private val supports = listOf(null) + ReceiverSupport.entries

    /** Every signal the controller can classify, with codes the rules name and some they do not. */
    private val signals: List<RemoteFailureSignal> = buildList {
        addAll(RemoteFailureSignal.Delivery.entries)
        add(RemoteFailureSignal.ReceiverStalled)
        for (code in listOf(null, 100, 101, 102, 103, 104, 110, 905, 999)) for (o in outcomes) add(RemoteFailureSignal.Media(code, o))
        for (status in listOf(2100, 2103, 2104, 15)) for (s in supports) add(RemoteFailureSignal.LoadFailed(status, s))
        for (s in supports) for (o in outcomes) add(RemoteFailureSignal.ReceiverGaveUp(s, o))
    }

    @Test
    fun aDecodeErrorIsADecodeErrorNotADefectiveFile() {
        // `traidor`, 2026-12-22: an MP3 failed with MediaError 102 after 14.7 s of playing.
        assertEquals(FailureDiagnosis.DECODE_ERROR, diagnoseRemoteFailure(RemoteFailureSignal.Media(102, HttpOutcome.SERVED)))
        assertEquals(FailureDiagnosis.DECODE_ERROR, diagnoseRemoteFailure(RemoteFailureSignal.Media(102, HttpOutcome.CLIENT_GONE)))
    }

    @Test
    fun eachCategoryHasTheEvidenceThatNamesIt() {
        assertEquals(FailureDiagnosis.FORMAT_UNSUPPORTED, diagnoseRemoteFailure(RemoteFailureSignal.Media(104, HttpOutcome.SERVED)))
        assertEquals(FailureDiagnosis.FORMAT_UNSUPPORTED, diagnoseRemoteFailure(RemoteFailureSignal.LoadFailed(2100, ReceiverSupport.NOT_DOCUMENTED)))
        assertEquals(
            FailureDiagnosis.FORMAT_UNSUPPORTED,
            diagnoseRemoteFailure(RemoteFailureSignal.ReceiverGaveUp(ReceiverSupport.OUTSIDE_DOCUMENTED_LIMITS, HttpOutcome.SERVED)),
        )
        assertEquals(FailureDiagnosis.FILE_DEFECTIVE, diagnoseRemoteFailure(RemoteFailureSignal.Delivery.FILE_GONE))
        assertEquals(FailureDiagnosis.NETWORK_TRANSIENT, diagnoseRemoteFailure(RemoteFailureSignal.Delivery.SERVER_UNAVAILABLE))
        assertEquals(FailureDiagnosis.NETWORK_TRANSIENT, diagnoseRemoteFailure(RemoteFailureSignal.Media(103, HttpOutcome.NO_REQUEST)))
        assertEquals(FailureDiagnosis.RECEIVER_STUCK, diagnoseRemoteFailure(RemoteFailureSignal.ReceiverStalled))
        assertEquals(FailureDiagnosis.HTTP_DELIVERY, diagnoseRemoteFailure(RemoteFailureSignal.Media(103, HttpOutcome.NOT_FOUND)))
        assertEquals(FailureDiagnosis.HTTP_DELIVERY, diagnoseRemoteFailure(RemoteFailureSignal.Media(905, HttpOutcome.CLIENT_GONE)))
        assertEquals(FailureDiagnosis.HTTP_DELIVERY, diagnoseRemoteFailure(RemoteFailureSignal.Delivery.PERMISSION_REVOKED))
    }

    @Test
    fun ambiguousEvidenceStaysUndetermined() {
        assertEquals(FailureDiagnosis.UNDETERMINED, diagnoseRemoteFailure(RemoteFailureSignal.Media(null, HttpOutcome.SERVED)))
        assertEquals(FailureDiagnosis.UNDETERMINED, diagnoseRemoteFailure(RemoteFailureSignal.Media(100, HttpOutcome.NOT_FOUND)))
        assertEquals(FailureDiagnosis.UNDETERMINED, diagnoseRemoteFailure(RemoteFailureSignal.Media(103, HttpOutcome.SERVED)))
        assertEquals(FailureDiagnosis.UNDETERMINED, diagnoseRemoteFailure(RemoteFailureSignal.LoadFailed(2100, null)))
        assertEquals(FailureDiagnosis.UNDETERMINED, diagnoseRemoteFailure(RemoteFailureSignal.LoadFailed(2100, ReceiverSupport.DOCUMENTED)))
        assertEquals(
            FailureDiagnosis.UNDETERMINED,
            diagnoseRemoteFailure(RemoteFailureSignal.ReceiverGaveUp(ReceiverSupport.DOCUMENTED, HttpOutcome.SERVED)),
        )
        assertEquals(FailureDiagnosis.UNDETERMINED, diagnoseRemoteFailure(RemoteFailureSignal.ReceiverGaveUp(null, HttpOutcome.CLIENT_GONE)))
    }

    @Test
    fun theDiagnosisBlamesTheFileOnlyWhereTheDecisionAlreadyDoes() {
        val blamesFile = setOf(FailureDiagnosis.FORMAT_UNSUPPORTED, FailureDiagnosis.FILE_DEFECTIVE, FailureDiagnosis.DECODE_ERROR)
        val mismatches = signals.filter { signal ->
            diagnoseRemoteFailure(signal) in blamesFile && classifyRemoteFailure(signal, firstLoadOfSession = false).kind != PlaybackErrorKind.FILE
        }
        // The only difference, by design: a load refused with a status other than 2100 for an
        // undocumented format reads as "format" here, while D5 keeps it OTHER (no skip).
        assertTrue(
            mismatches.toString(),
            mismatches.all { it is RemoteFailureSignal.LoadFailed && it.statusCode != CAST_STATUS_FAILED },
        )
    }

    @Test
    fun theDecisionCodeNeverReadsTheDiagnosis() {
        // One call site, inside a log line of the controller; never in the rules or the skip.
        val root = File("src/main/java/com/nezhlabs/nezh/playback")
        val uses = root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "RemoteFailureDiagnosis.kt" }
            .flatMap { file -> file.readLines().filter { "diagnoseRemoteFailure(" in it }.map { file.name to it.trim() } }
            .toList()
        assertEquals(1, uses.size)
        assertEquals("CastModeController.kt", uses[0].first)
        assertTrue(uses[0].second, uses[0].second.startsWith("log(\"load seq="))
    }

    @Test
    fun theFingerprintNamesAnMp4sBrandAndAnAacProfile() {
        val m4a = ByteArray(16)
        m4a[3] = 0x18
        "ftypM4A ".toByteArray(Charsets.US_ASCII).copyInto(m4a, destinationOffset = 4)
        assertEquals(" brand=M4A aot=2", formatFingerprint(m4a, AudioStream("audio/mp4a-latm", 44_100, 1, null, 2)))
        assertEquals(" brand=M4A", formatFingerprint(m4a, null))
        val flac = "fLaC".toByteArray(Charsets.US_ASCII) + ByteArray(8)
        assertEquals("", formatFingerprint(flac, AudioStream("audio/flac", 44_100, 2, 16)))
    }
}
