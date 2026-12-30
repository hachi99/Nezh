package com.nezhlabs.nezh.castgateway

import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastOptions

/**
 * What Nezh Cast needs from the app's Cast options (stage6r-b1-design.md S6). The SDK reads one
 * `OPTIONS_PROVIDER_CLASS_NAME` per app, so Nezh Cast and the lab share it; Nezh Cast does not
 * trust whatever it holds: it checks its own needs when `CastContext` is ready and stays off,
 * saying why, if one is broken. Debug builds only.
 *
 * - Google's Default Media Receiver: Nezh sends plain HTTP URLs to it; no receiver of its own.
 * - The SDK's media session and notification off: Nezh's `PlaybackService` session is the only one.
 * - No reconnection service and no resumed saved sessions: nothing of Cast outlives Nezh's control.
 */
internal object NezhCastRequirements {

    fun violations(options: CastOptions): List<String> {
        val media = options.castMediaOptions
        return violations(
            receiverApplicationId = options.receiverApplicationId,
            mediaSessionEnabled = media?.mediaSessionEnabled,
            notificationsEnabled = media?.let { it.notificationOptions != null },
            reconnectionService = options.enableReconnectionService,
            resumeSavedSession = options.resumeSavedSession,
        )
    }

    /** The names of the broken options; empty when Nezh Cast can run. Null: not known (broken). */
    fun violations(
        receiverApplicationId: String?,
        mediaSessionEnabled: Boolean?,
        notificationsEnabled: Boolean?,
        reconnectionService: Boolean,
        resumeSavedSession: Boolean,
    ): List<String> = buildList {
        if (receiverApplicationId != CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID) add("receiverApplicationId")
        if (mediaSessionEnabled != false) add("mediaSessionEnabled")
        if (notificationsEnabled != false) add("notificationOptions")
        if (reconnectionService) add("enableReconnectionService")
        if (resumeSavedSession) add("resumeSavedSession")
    }
}
