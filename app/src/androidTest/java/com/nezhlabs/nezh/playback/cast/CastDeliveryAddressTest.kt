package com.nezhlabs.nezh.playback.cast

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.castspike.SpikeSupport
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * D8, the address-change hypothesis (stage7-incident-investigation.md): after a Wi-Fi loss the
 * listening socket may survive (seen on the API 37 emulator) while Wi-Fi comes back with another
 * address. The next load must be offered, and served, on the address the delivery has now; a server
 * still bound to the old one must not be reused. Two loopback addresses of the same interface stand
 * for the old and the new Wi-Fi address.
 */
@RunWith(AndroidJUnit4::class)
class CastDeliveryAddressTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun prepare(delivery: CastDelivery, seq: Long): DeliveryResult.Ready {
        val result = AtomicReference<DeliveryResult>()
        val done = CountDownLatch(1)
        delivery.prepare(1, seq, SpikeSupport.entry("mp3_cbr_tagged.mp3")) { result.set(it); done.countDown() }
        check(done.await(10, TimeUnit.SECONDS)) { "no delivery result" }
        return result.get() as DeliveryResult.Ready
    }

    /** Status of one raw GET (not subject to the app's network security config). */
    private fun status(url: String): Int {
        val uri = java.net.URI(url)
        java.net.Socket(uri.host, uri.port).use { socket ->
            socket.soTimeout = 10_000
            socket.getOutputStream().write("GET ${uri.path} HTTP/1.1\r\nHost: receiver\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            val head = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine().orEmpty()
            return head.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
        }
    }

    @Test
    fun aLoadAfterAnAddressChangeIsOfferedAndServedOnTheNewAddress() {
        val old = InetAddress.getByName("127.0.0.1")
        val new = InetAddress.getByName("127.0.0.2")
        assumeTrue("this device can listen on a second loopback address", runCatching { ServerSocket().use { it.bind(InetSocketAddress(new, 0)) } }.isSuccess)
        var address = old
        val delivery = CastDelivery(context) { address }
        try {
            val first = prepare(delivery, 1)
            assertEquals("127.0.0.1", java.net.URI(first.url).host)
            assertEquals(200, status(first.url))
            // Wi-Fi came back with another address; the old listening socket is still open.
            address = new
            val second = prepare(delivery, 2)
            assertEquals("offered on the address the delivery has now", "127.0.0.2", java.net.URI(second.url).host)
            assertEquals(200, status(second.url))
        } finally {
            delivery.stopAll()
        }
    }
}
