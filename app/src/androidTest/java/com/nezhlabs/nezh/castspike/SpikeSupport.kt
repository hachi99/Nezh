package com.nezhlabs.nezh.castspike

import android.net.Uri
import android.os.Handler
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.playback.preparedForQueue
import com.nezhlabs.nezh.playback.queueItem
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Cast S1 spike (tests only): fixtures, thread hops, shell evidence. */
internal object SpikeSupport {
    const val TAG = "NezhCastS1"
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    val packageName: String get() = context.packageName

    fun log(message: String) {
        Log.i(TAG, message)
    }

    /** A queue entry for asset `formats/[name]`, as Nezh builds them (track id, URI, new entry id). */
    fun entry(name: String, trackId: String = "track:$name"): MediaItem {
        val file = File(context.cacheDir, "s1-$name")
        if (!file.exists()) instrumentation.context.assets.open("formats/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
        return checkNotNull(queueItem(trackId, Uri.fromFile(file), name.substringBeforeLast('.'), name, null).preparedForQueue())
    }

    /** Runs [block] on [handler]'s thread and waits for it (test thread only; never on that thread). */
    fun <T> on(handler: Handler, block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        val done = CountDownLatch(1)
        check(handler.post { result.set(runCatching(block)); done.countDown() })
        check(done.await(10, TimeUnit.SECONDS)) { "thread did not answer" }
        return result.get().getOrThrow()
    }

    fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    fun await(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(50)
        }
        return condition()
    }

    fun shell(command: String): String {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /** Audio focus entries of this app (`dumpsys audio`, focus stack). */
    fun audioFocusEntries(): List<String> {
        val dump = shell("dumpsys audio")
        val stack = dump.substringAfter("Audio Focus stack entries", "").substringBefore("\n\n")
        return stack.lines().filter { packageName in it }.map { it.trim() }
    }

    /** Wake locks held by this app's uid (`dumpsys power`). */
    fun wakeLocks(): List<String> = shell("dumpsys power").lines()
        .filter { "WAKE_LOCK" in it && "uid=${Process.myUid()}" in it }.map { it.trim() }

    /**
     * Sends a media key as a hardware key: `input keyevent` goes through the input system and
     * AudioService to the media-button session, the path of headset and Bluetooth buttons.
     * (`cmd media_session dispatch` did not reach even the local player on API 29: measured.)
     */
    fun dispatchMediaKey(key: String): String {
        val code = when (key) {
            "play" -> 126   // KEYCODE_MEDIA_PLAY
            "pause" -> 127  // KEYCODE_MEDIA_PAUSE
            "next" -> 87    // KEYCODE_MEDIA_NEXT
            else -> error(key)
        }
        return "input keyevent $code ($key) -> '${shell("input keyevent $code").trim()}'"
    }
}
