package com.nezhlabs.nezh.castgateway

import org.junit.Assert.assertEquals
import org.junit.Test

/** Nezh Cast checks its own needs in the app's shared Cast options (S6 closing). */
class NezhCastRequirementsTest {

    private fun violations(
        receiver: String? = DEFAULT_RECEIVER,
        mediaSession: Boolean? = false,
        notifications: Boolean? = false,
        reconnection: Boolean = false,
        resume: Boolean = false,
    ) = NezhCastRequirements.violations(receiver, mediaSession, notifications, reconnection, resume)

    @Test
    fun theOptionsNezhCastNeedsPass() {
        assertEquals(emptyList<String>(), violations())
    }

    @Test
    fun anotherReceiverIsRefused() {
        assertEquals(listOf("receiverApplicationId"), violations(receiver = "ABCD1234"))
        assertEquals(listOf("receiverApplicationId"), violations(receiver = null))
    }

    @Test
    fun theSdkMediaSessionAndNotificationMustBeOff() {
        assertEquals(listOf("mediaSessionEnabled", "notificationOptions"), violations(mediaSession = true, notifications = true))
        // Without media options the SDK's defaults apply (session and notification on): refused.
        assertEquals(listOf("mediaSessionEnabled", "notificationOptions"), violations(mediaSession = null, notifications = null))
    }

    @Test
    fun nothingOfCastMayOutliveNezhsControl() {
        assertEquals(listOf("enableReconnectionService", "resumeSavedSession"), violations(reconnection = true, resume = true))
    }

    private companion object {
        /** Google's Default Media Receiver (`CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID`). */
        const val DEFAULT_RECEIVER = "CC1AD845"
    }
}
