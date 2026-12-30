package com.nezhlabs.nezh.playback.cast

/**
 * F (2026-12-23): a diagnostic reading of a remote failure, for the logs only. It never takes part in
 * a decision: D5's classification ([classifyRemoteFailure]) and the skip rules stay the only ones
 * that do. Where the evidence does not tell, the answer is [UNDETERMINED].
 */
internal enum class FailureDiagnosis {
    /** The receiver said so (MediaError 104), or refused a format Google's list does not name. */
    FORMAT_UNSUPPORTED,

    /** The file itself could not be opened (gone). */
    FILE_DEFECTIVE,

    /** The network or the phone's server was not available at that moment. */
    NETWORK_TRANSIENT,

    /** The receiver stopped progressing (D4: BUFFERING through the window twice). */
    RECEIVER_STUCK,

    /** The receiver could not fetch the media from Nezh's server (404, 403, a failed or dropped transfer). */
    HTTP_DELIVERY,

    /**
     * The receiver could not decode what it fetched (MediaError 102). Not "defective file": the same
     * file may decode elsewhere (the controller logs whether part of it had played).
     */
    DECODE_ERROR,

    UNDETERMINED,
}

/**
 * Ambiguous evidence gives [FailureDiagnosis.UNDETERMINED], never a definite cause. Whether the load
 * had played before failing is logged next to it by the controller (`afterPlaying=`).
 */
internal fun diagnoseRemoteFailure(signal: RemoteFailureSignal): FailureDiagnosis = when (signal) {
    RemoteFailureSignal.Delivery.FILE_GONE -> FailureDiagnosis.FILE_DEFECTIVE
    RemoteFailureSignal.Delivery.PERMISSION_REVOKED -> FailureDiagnosis.HTTP_DELIVERY
    RemoteFailureSignal.Delivery.SERVER_UNAVAILABLE -> FailureDiagnosis.NETWORK_TRANSIENT
    RemoteFailureSignal.ReceiverStalled -> FailureDiagnosis.RECEIVER_STUCK
    is RemoteFailureSignal.Media -> when (signal.detailedCode) {
        CastMediaErrors.MEDIA_SRC_NOT_SUPPORTED -> FailureDiagnosis.FORMAT_UNSUPPORTED
        CastMediaErrors.MEDIA_DECODE -> FailureDiagnosis.DECODE_ERROR
        CastMediaErrors.MEDIA_NETWORK, CastMediaErrors.LOAD_FAILED -> when (signal.outcome) {
            HttpOutcome.NOT_FOUND, HttpOutcome.FORBIDDEN, HttpOutcome.SERVER_ERROR, HttpOutcome.CLIENT_GONE -> FailureDiagnosis.HTTP_DELIVERY
            HttpOutcome.NO_REQUEST -> FailureDiagnosis.NETWORK_TRANSIENT
            HttpOutcome.SERVED -> FailureDiagnosis.UNDETERMINED
        }
        else -> FailureDiagnosis.UNDETERMINED
    }
    is RemoteFailureSignal.LoadFailed ->
        if (signal.support == ReceiverSupport.NOT_DOCUMENTED || signal.support == ReceiverSupport.OUTSIDE_DOCUMENTED_LIMITS) FailureDiagnosis.FORMAT_UNSUPPORTED
        else FailureDiagnosis.UNDETERMINED
    is RemoteFailureSignal.ReceiverGaveUp -> when {
        signal.support == ReceiverSupport.NOT_DOCUMENTED || signal.support == ReceiverSupport.OUTSIDE_DOCUMENTED_LIMITS -> FailureDiagnosis.FORMAT_UNSUPPORTED
        signal.outcome == HttpOutcome.NOT_FOUND || signal.outcome == HttpOutcome.FORBIDDEN -> FailureDiagnosis.HTTP_DELIVERY
        else -> FailureDiagnosis.UNDETERMINED
    }
}
