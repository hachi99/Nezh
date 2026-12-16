package com.nezhlabs.nezh.playback

import android.app.NotificationManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.TestTreeProvider
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.TrackIdentity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * The playback notification's small icon (status bar, notification header) is Nezh's symbol, a
 * white silhouette on transparency as Android requires; the rest of the notification is Media3's.
 */
@RunWith(AndroidJUnit4::class)
class MediaNotificationIconTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "n")

    private var connection: PlayerConnection? = null
    private var watcher: MediaController? = null

    @After
    fun tearDown() {
        onMain {
            watcher?.run {
                stop()
                clearMediaItems()
                release()
            }
            connection?.disconnect()
        }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, "", null)
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    @Test
    fun whilePlayingTheNotificationsSmallIconIsNezhsSymbol() {
        val docId = "n/song.mp3"
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, "$docId|321481|1|formats/mp3_cbr_tagged.mp3", null)
        val track = Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = "song",
            relativePath = docId,
            folder = FolderKey(TestTreeProvider.AUTHORITY, "n"),
        )
        val playing = onMain { PlayerConnection(context).also { it.connect() } }.also { connection = it }
        val future = onMain { MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync() }
        val controller = future.get(10, TimeUnit.SECONDS).also { watcher = it }
        waitUntil("connected") { onMain { playing.state.value.connection == ConnectionStatus.CONNECTED } }
        onMain { MainScope().launch { playing.playTracks(listOf(track), 0) } }
        waitUntil("playing") { onMain { controller.isPlaying } }

        val notifications = context.getSystemService(NotificationManager::class.java)
        var icon: Icon? = null
        waitUntil("the playback notification") {
            icon = notifications.activeNotifications.firstOrNull { it.packageName == context.packageName && it.notification.smallIcon != null }?.notification?.smallIcon
            icon != null
        }
        assertEquals(Icon.TYPE_RESOURCE, icon!!.type)
        assertEquals(context.resources.getResourceName(R.drawable.ic_stat_nezh), context.resources.getResourceName(icon!!.resId))
    }

    /** What the status bar shows is the icon's alpha: it must be white (or clear) and not empty. */
    @Test
    fun theSmallIconIsAWhiteSilhouetteOnTransparency() {
        val drawable = ContextCompat.getDrawable(context, R.drawable.ic_stat_nezh)!!
        val side = (24 * context.resources.displayMetrics.density).toInt()
        assertEquals("24 dp", side, drawable.intrinsicWidth)
        assertEquals(side, drawable.intrinsicHeight)
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, side, side)
        drawable.draw(Canvas(bitmap))
        var visible = 0
        for (x in 0 until side) for (y in 0 until side) {
            val pixel = bitmap.getPixel(x, y)
            val alpha = pixel ushr 24
            // getPixel gives the straight color; edges barely visible may round a little.
            if (alpha >= 32) {
                for (shift in listOf(16, 8, 0)) assertTrue("white at $x,$y: ${Integer.toHexString(pixel)}", (pixel shr shift and 0xFF) >= 0xF0)
            }
            if (alpha >= 128) visible++
        }
        // The symbol is an outline (a hexagon around an N): about a fifth of the square.
        assertTrue("a visible symbol: $visible of ${side * side} pixels", visible > side * side / 8)
        // Transparent corners: no background.
        for ((x, y) in listOf(0 to 0, side - 1 to 0, 0 to side - 1, side - 1 to side - 1)) assertEquals(0, bitmap.getPixel(x, y) ushr 24)
    }

    private fun waitUntil(message: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("Timed out: $message")
            SystemClock.sleep(50)
        }
    }
}
