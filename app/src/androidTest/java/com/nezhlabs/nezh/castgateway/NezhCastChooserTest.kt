package com.nezhlabs.nezh.castgateway

import android.content.Intent
import android.view.KeyEvent
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.castspike.SpikeSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

/**
 * Cast UI step 3 (Debug): the chooser screen Now Playing's Cast button opens. It shows the native
 * chooser over Now Playing (discovery only while shown), keeps one chooser across a recreation, and
 * closes with it; a cancelled chooser starts no session. No receiver is needed (emulators have none).
 */
@RunWith(AndroidJUnit4::class)
class NezhCastChooserTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun open(): Pair<ActivityScenario<NezhCastChooserActivity>, CastGateway> {
        val scenario = ActivityScenario.launch<NezhCastChooserActivity>(Intent(context, NezhCastChooserActivity::class.java))
        val gateway = CastGateway.of(context)
        assertTrue("chooser shown", SpikeSupport.await(10_000) { gateway.states.value.chooserVisible })
        return scenario to gateway
    }

    private fun current(scenario: ActivityScenario<NezhCastChooserActivity>): NezhCastChooserActivity {
        val activity = AtomicReference<NezhCastChooserActivity>()
        scenario.onActivity { activity.set(it) }
        return activity.get()
    }

    private fun closed(scenario: ActivityScenario<NezhCastChooserActivity>) = SpikeSupport.await(5_000) { scenario.state == Lifecycle.State.DESTROYED }

    @Test
    fun cancellingTheChooserClosesTheScreenAndStartsNoSession() {
        val phaseBefore = CastGateway.existing()?.states?.value?.session?.phase
        val (scenario, gateway) = open()
        assertEquals(CastGatewayState.Availability.READY, gateway.states.value.availability)
        assertTrue("Cast was requested by opening it", gateway.contextRequested)
        val activity = current(scenario)
        assertEquals(1, SpikeSupport.onMain { activity.supportFragmentManager.fragments.count { it is DialogFragment } })

        // The user's Back cancels the chooser.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        assertTrue("chooser gone", SpikeSupport.await(5_000) { !gateway.states.value.chooserVisible })
        assertTrue("the screen closes with it", closed(scenario))
        val phase = gateway.states.value.session.phase
        assertTrue("no session started: $phase", phase == (phaseBefore ?: SessionPhase.NONE) || phase == SessionPhase.NONE)
        scenario.close()
    }

    @Test
    fun aRecreationKeepsOneChooserAndItStillClosesTheScreen() {
        val (scenario, gateway) = open()
        val first = current(scenario)
        scenario.recreate()
        val second = current(scenario)
        assertTrue("a new screen", second !== first)
        assertTrue("the same gateway", CastGateway.existing() === gateway)
        assertTrue("chooser restored", SpikeSupport.await(5_000) { gateway.states.value.chooserVisible })
        assertEquals("one chooser", 1, SpikeSupport.onMain { second.supportFragmentManager.fragments.count { it is DialogFragment } })

        val chooser = SpikeSupport.onMain { second.supportFragmentManager.findFragmentByTag(NezhCastChooserActivity.CHOOSER_TAG) as? DialogFragment }
        assertNotNull(chooser)
        SpikeSupport.onMain { chooser!!.dismiss() }
        assertTrue("chooser gone", SpikeSupport.await(5_000) { !gateway.states.value.chooserVisible })
        assertTrue("the screen closes with it", closed(scenario))
        assertFalse(gateway.states.value.chooserVisible)
        scenario.close()
    }
}
