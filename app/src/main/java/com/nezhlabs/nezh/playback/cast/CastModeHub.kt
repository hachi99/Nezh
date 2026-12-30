package com.nezhlabs.nezh.playback.cast

import android.os.Handler

/**
 * Where a remote session reaches the playback service's [CastModeController] (app-scoped, like
 * `PlaybackSessionStore.attach`). The service attaches its controller when it is created and
 * detaches it when it is destroyed; whoever runs the session (the Cast gateway in S6, tests in S5)
 * connects and delivers the receiver's events through here, from any thread. Each call is posted to
 * the controller's thread; false when no service is attached (or its thread is gone).
 * Nothing exists for Cast until [connect] is called.
 */
internal class CastModeHub {
    private class Attached(val controller: CastModeController, val handler: Handler)

    @Volatile
    private var attached: Attached? = null

    fun attach(controller: CastModeController, handler: Handler) {
        attached = Attached(controller, handler)
    }

    fun detach(controller: CastModeController) {
        if (attached?.controller === controller) attached = null
    }

    /** A route was chosen: the controller waits for [RemoteEvent]s about [config]'s session. */
    fun connect(config: CastSessionConfig): Boolean = post { it.connect(config) }

    fun deliver(event: RemoteEvent): Boolean = post { it.onEvent(event) }

    fun stopCasting(): Boolean = post { it.stopCasting() }

    /** Runs [block] on the controller's thread. */
    fun post(block: (CastModeController) -> Unit): Boolean {
        val target = attached ?: return false
        return target.handler.post { block(target.controller) }
    }
}
