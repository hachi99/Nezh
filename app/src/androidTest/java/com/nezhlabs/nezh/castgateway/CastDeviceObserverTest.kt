package com.nezhlabs.nezh.castgateway

import android.content.BroadcastReceiver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.castspike.SpikeSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

/**
 * H4 (2026-12-23): the phone's context is observed only between [CastDeviceObserver.start] and
 * [CastDeviceObserver.stop], with callbacks and broadcasts that are really unregistered at the end.
 */
@RunWith(AndroidJUnit4::class)
class CastDeviceObserverTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val lines: MutableList<String> = Collections.synchronizedList(ArrayList())

    private fun field(observer: CastDeviceObserver, name: String): Any =
        CastDeviceObserver::class.java.getDeclaredField(name).apply { isAccessible = true }.get(observer)!!

    @Test
    fun startWritesOneSnapshotAndStopWritesOneEndLine() {
        val observer = CastDeviceObserver(context) { lines += it }
        SpikeSupport.onMain {
            observer.start()
            observer.start()
        }
        assertTrue(observer.isRunning)
        val starts = lines.filter { it.startsWith("device-context start") }
        assertEquals(lines.toString(), 1, starts.size)
        assertTrue(
            starts[0],
            starts[0].matches(
                Regex(
                    """device-context start t=\d+ network=\S+ screen=(on|off) doze=(idle|active) batterySaver=(true|false) """ +
                        """battery=(\d+%|n/a) charging=(true|false)""",
                ),
            ),
        )
        SpikeSupport.onMain {
            observer.stop()
            observer.stop()
        }
        assertFalse(observer.isRunning)
        assertEquals(lines.toString(), 1, lines.count { it.startsWith("device-context stop") })
    }

    @Test
    fun afterStopTheReceiverIsNoLongerRegistered() {
        val observer = CastDeviceObserver(context) { lines += it }
        SpikeSupport.onMain {
            observer.start()
            observer.stop()
        }
        val receiver = field(observer, "receiver") as BroadcastReceiver
        try {
            context.unregisterReceiver(receiver)
            fail("the receiver was still registered")
        } catch (expected: IllegalArgumentException) {
            // Not registered: as it must be.
        }
        assertTrue(lines.toString(), lines.none { "not unregistered" in it })
    }

    /**
     * This app's LISTEN request ids in the request log of `dumpsys connectivity` (`REGISTER` or
     * `RELEASE` lines; the log keeps both, so a count of lines would never go back down).
     */
    private fun requestLog(event: String): Set<String> {
        val pattern = Regex("""- $event uid/pid:${android.os.Process.myUid()}/\d+ .*LISTEN id=(\d+)""")
        return SpikeSupport.shell("dumpsys connectivity").lines().mapNotNull { pattern.find(it)?.groupValues?.get(1) }.toSet()
    }

    @Test
    fun theNetworkCallbackIsRegisteredAtStartAndReleasedAtStop() {
        val observer = CastDeviceObserver(context) { lines += it }
        val before = requestLog("REGISTER")
        SpikeSupport.onMain { observer.start() }
        var registered: Set<String> = emptySet()
        // Control: the log must show the observer's own registration, or this check proves nothing.
        val seen = SpikeSupport.await(5_000) { (requestLog("REGISTER") - before).also { registered = it }.size == 1 }
        if (!seen) SpikeSupport.onMain { observer.stop() }
        org.junit.Assume.assumeTrue("dumpsys connectivity has no request log on this API", seen)
        val id = registered.single()
        assertFalse("not released before stop", id in requestLog("RELEASE"))
        SpikeSupport.onMain { observer.stop() }
        assertTrue("request $id released after stop", SpikeSupport.await(5_000) { id in requestLog("RELEASE") })
        assertTrue(lines.toString(), lines.none { "not unregistered" in it })
    }

    @Test
    fun aStopWithoutAStartWritesNothing() {
        val observer = CastDeviceObserver(context) { lines += it }
        SpikeSupport.onMain { observer.stop() }
        assertTrue(lines.toString(), lines.isEmpty())
    }

    @Test
    fun theNetworkIsAKindNeverANameOrAddress() {
        assertEquals("none", networkKindOf(null))
        val kind = networkKind(context)
        assertTrue(kind, kind.matches(Regex("""(wifi|cellular|ethernet|other)(\+validated)?|none|unknown""")))
    }
}
