package com.nezhlabs.nezh.castgateway

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.cast.framework.CastContext
import com.nezhlabs.nezh.castspike.SpikeSupport
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 1.5 (2026-12-23), investigation: what this device's Play Services say the status codes of the
 * 2026-12-22 session mean (`getCastReasonCodeForCastStatusCode`). The table comes from Play Services
 * at run time, not from the SDK: the answer belongs to this device's Play Services version.
 */
@RunWith(AndroidJUnit4::class)
class CastReasonCodesProbeTest {

    @Test
    fun theSessionsCodesAsThisDevicesPlayServicesReadThem() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val executor = Executors.newSingleThreadExecutor()
        val cast: CastContext? = try {
            // Asked on the main thread (the SDK requires it), awaited here.
            val task = SpikeSupport.onMain { CastContext.getSharedInstance(context, executor) }
            com.google.android.gms.tasks.Tasks.await(task, 20, TimeUnit.SECONDS)
        } catch (e: Exception) {
            null
        } finally {
            executor.shutdown()
        }
        assumeTrue("Cast is not available on this device", cast != null)
        val gms = runCatching { context.packageManager.getPackageInfo("com.google.android.gms", 0).versionName }.getOrNull()
        val names = ArrayList<String>()
        for (code in listOf(2100, 2155, 2161, 2251, 2252, 2256, 2271, 15, 7, 8)) {
            val reason = SpikeSupport.onMain { cast!!.getCastReasonCodeForCastStatusCode(code) }
            val name = GatewayLog.reasonName(reason)
            names += "$code=$name"
            assertTrue("$code -> $reason", reason in 0..11)
        }
        // Read from Logcat (tag NezhCastS1): a status of its own would be read as a test result.
        SpikeSupport.log("reason-codes gms=$gms ${names.joinToString(" ")}")
    }
}
