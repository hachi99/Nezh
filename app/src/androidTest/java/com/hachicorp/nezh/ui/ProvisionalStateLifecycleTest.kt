package com.hachicorp.nezh.ui

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.MainActivity
import com.hachicorp.nezh.NezhApplication
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The player's last state is kept only for the Activity that replaces this one (a rotation); once
 * the Activity is gone for good, nothing holds it (nor the queue's data in it).
 */
@RunWith(AndroidJUnit4::class)
class ProvisionalStateLifecycleTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val last get() = (instrumentation.targetContext.applicationContext as NezhApplication).lastPlaybackState

    private fun waitUntil(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (true) {
            var met = false
            instrumentation.runOnMainSync { met = condition() }
            if (met) return
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("Timed out: $message")
            SystemClock.sleep(50)
        }
    }

    @Test
    fun keptAcrossARecreationAndForgottenWhenTheActivityFinishes() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        waitUntil("the connection saw the player") { last.value != null }

        scenario.recreate()
        var afterRecreation: Any? = null
        instrumentation.runOnMainSync { afterRecreation = last.value }
        assertNotNull("kept for the new Activity", afterRecreation)

        scenario.close()
        instrumentation.waitForIdleSync()
        var afterFinish: Any? = Unit
        instrumentation.runOnMainSync { afterFinish = last.value }
        assertNull("forgotten once no Activity will show it", afterFinish)
    }
}
