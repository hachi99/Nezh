package com.nezhlabs.nezh.castlab

import com.google.android.gms.cast.MediaError
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Cast lab's log line for a receiver's MediaError (the SDK's own class). */
class CastLabLogTest {

    @Test
    fun aMediaErrorShowsItsTypeReasonAndDetailedCode() {
        val error = MediaError(MediaError.ERROR_TYPE_LOAD_FAILED, 7, MediaError.DetailedErrorCode.MEDIA_SRC_NOT_SUPPORTED, MediaError.ERROR_REASON_NOT_SUPPORTED, null)
        assertEquals("mediaError type=LOAD_FAILED reason=NOT_SUPPORTED detailedCode=104", CastLabLog.mediaError(error))
    }

    @Test
    fun missingPartsAndNoErrorAreShownAsSuch() {
        assertEquals("mediaError type=ERROR reason=- detailedCode=-", CastLabLog.mediaError(MediaError(MediaError.ERROR_TYPE_ERROR, 0, null, null, null)))
        assertEquals("mediaError=none", CastLabLog.mediaError(null))
    }
}
