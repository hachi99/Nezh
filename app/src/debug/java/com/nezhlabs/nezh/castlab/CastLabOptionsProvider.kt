package com.nezhlabs.nezh.castlab

import android.content.Context
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions

/**
 * EXPERIMENTAL (Cast lab, debug builds only; declared in app/src/debug/AndroidManifest.xml).
 *
 * Google's Default Media Receiver (no registration, no Application ID of Nezh's own). The SDK's
 * own media session and notification are off so they never compete with Nezh's PlaybackService
 * session; no reconnection service and no resumed sessions, so nothing outlives the lab.
 */
class CastLabOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions =
        CastOptions.Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .setCastMediaOptions(
                CastMediaOptions.Builder()
                    .setNotificationOptions(null)
                    .setMediaSessionEnabled(false)
                    .build()
            )
            .setEnableReconnectionService(false)
            .setResumeSavedSession(false)
            .setStopReceiverApplicationWhenEndingSession(true)
            .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}
