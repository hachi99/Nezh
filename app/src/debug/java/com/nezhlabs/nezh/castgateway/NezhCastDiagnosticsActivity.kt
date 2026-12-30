package com.nezhlabs.nezh.castgateway

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.playback.cast.CastLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * H3 (2026-12-23), Debug builds only: the launcher shortcuts of «Nezh Debug» (long-press its icon):
 * «Export Cast diagnostics» (a file the user picks through the system's document picker; no storage
 * permission) and «Mark a Cast incident» (one line in the diagnostics). A see-through screen that
 * closes when done; it works with or without a cast session, and creates nothing of Cast.
 */
class NezhCastDiagnosticsActivity : ComponentActivity() {

    // The registry with this activity's lifecycle: the same as registerForActivityResult, which lint
    // flags only because Cast brings Fragment 1.1 to Debug's classpath (no fragment is used here).
    private val create = activityResultRegistry.register("nezhcast-export", this, ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) {
            toast(R.string.nezhcast_export_cancelled)
            finish()
        } else {
            export(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CastGateway.ensureDiagnostics(this)
        when (intent?.action) {
            ACTION_MARK -> {
                CastDiagnosticsExport.markIncident()
                toast(R.string.nezhcast_incident_marked)
                finish()
            }
            // A recreation keeps the picker that is already open.
            ACTION_EXPORT -> if (savedInstanceState == null) create.launch(CastDiagnosticsExport.fileName())
            else -> finish()
        }
    }

    private fun export(uri: Uri) {
        lifecycleScope.launch {
            val lines = withContext(Dispatchers.IO) { CastDiagnosticsExport.export(applicationContext, uri) }
            toast(if (lines != null) R.string.nezhcast_export_done else R.string.nezhcast_export_failed)
            finish()
        }
    }

    private fun toast(text: Int) = Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()

    companion object {
        const val ACTION_EXPORT = "com.nezhlabs.nezh.debug.EXPORT_CAST_DIAGNOSTICS"
        const val ACTION_MARK = "com.nezhlabs.nezh.debug.MARK_CAST_INCIDENT"
    }
}

/** H3: the export and the incident mark, apart from the screen (tested directly). */
internal object CastDiagnosticsExport {

    fun fileName(now: Long = System.currentTimeMillis()): String =
        "nezh-cast-diagnostics-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now)) + ".txt"

    /** One diagnostics line marking the moment, with the gateway's state (no personal data). */
    fun markIncident() {
        val gateway = CastGateway.existing()
        val state = gateway?.states?.value
        CastLog.i(
            "incident marked by the user: gen=${gateway?.core?.liveGen ?: "none"} phase=${state?.session?.phase ?: "n/a"} " +
                "availability=${state?.availability ?: "n/a"}",
        )
    }

    /**
     * Writes the kept diagnostics to [uri] (truncating it), after the lines still queued; returns the
     * number of lines, or null when it failed (logged by class name only). Off the main thread.
     */
    fun export(context: Context, uri: Uri, timeoutMs: Long = 10_000): Int? {
        val dir = File(context.filesDir, CastDiagnosticsLog.DIRECTORY)
        val write: () -> Int = {
            val out = checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "no output stream" }
            out.use { CastDiagnosticsLog.exportTo(dir, it, header(context)) }
        }
        return try {
            val log = CastGateway.diagnostics
            if (log == null) {
                write()
            } else {
                val result = AtomicReference<Result<Int>>()
                val done = CountDownLatch(1)
                log.afterPending {
                    result.set(runCatching(write))
                    done.countDown()
                }
                check(done.await(timeoutMs, TimeUnit.MILLISECONDS)) { "export timed out" }
                result.get().getOrThrow()
            }
        } catch (e: Exception) {
            CastLog.w("diagnostics export failed: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun header(context: Context): String {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        val time = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date())
        return "# Nezh Cast diagnostics, exported $time; app ${version ?: "n/a"}; Android ${Build.VERSION.SDK_INT}; phone ${Build.MANUFACTURER} ${Build.MODEL}"
    }
}
