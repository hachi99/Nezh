package com.nezhlabs.nezh.castgateway

import android.os.Bundle
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Cast UI step 3 (Debug only): a see-through screen that only shows the native chooser over Now
 * Playing. Now Playing's activity is paused, not stopped, so its player connection stays.
 *
 * - Opening it is the user's request for Cast: the first time, [CastGateway.whenReady] creates
 *   `CastContext`. Discovery is the chooser's own, while it is shown (as in «Nezh Cast»).
 * - It closes with the chooser: a receiver chosen (the gateway then reports the session starting)
 *   or the chooser cancelled. It also closes when Cast turns out to be unavailable, or on Back
 *   while Cast is still starting.
 * - A recreation keeps the one chooser (the fragment manager restores it); it is never shown twice.
 */
class NezhCastChooserActivity : FragmentActivity() {
    private val gateway by lazy { CastGateway.of(this) }

    /** Cast became ready while the chooser could not be shown yet (state already saved). */
    private var chooserDue = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentDestroyed(fm: FragmentManager, f: Fragment) {
                    if (f is CastGateway.VisibleChooser && !isChangingConfigurations) finish()
                }
            },
            false,
        )
        lifecycleScope.launch {
            gateway.states.first { it.availability == CastGatewayState.Availability.UNAVAILABLE }
            finish()
        }
        if (chooser() == null) {
            gateway.whenReady {
                chooserDue = true
                showChooserIfDue()
            }
        }
    }

    override fun onResumeFragments() {
        super.onResumeFragments()
        showChooserIfDue()
    }

    private fun showChooserIfDue() {
        if (!chooserDue || isFinishing || isDestroyed || supportFragmentManager.isStateSaved) return
        chooserDue = false
        if (chooser() != null) return
        val selector = gateway.routeSelector ?: return finish()
        CastGateway.VisibleChooser().apply { routeSelector = selector }.show(supportFragmentManager, CHOOSER_TAG)
    }

    private fun chooser(): Fragment? = supportFragmentManager.findFragmentByTag(CHOOSER_TAG)

    internal companion object {
        const val CHOOSER_TAG = "nezh-cast-chooser"
    }
}
