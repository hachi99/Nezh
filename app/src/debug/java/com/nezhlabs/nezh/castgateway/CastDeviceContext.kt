package com.nezhlabs.nezh.castgateway

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * H1 (2026-12-23): the phone's network as a kind, never an address or a network name: `wifi`,
 * `cellular`, `ethernet`, `other` or `none`, with `+validated` when Android validated it.
 */
internal fun networkKind(context: Context): String = try {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val caps = connectivity?.activeNetwork?.let(connectivity::getNetworkCapabilities)
    networkKindOf(caps)
} catch (e: SecurityException) {
    "unknown"
}

internal fun networkKindOf(caps: NetworkCapabilities?): String {
    if (caps == null) return "none"
    val kind = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
        else -> "other"
    }
    return if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) "$kind+validated" else kind
}

/**
 * H4 (2026-12-23): the phone's context while a cast session is attached, as events only: the
 * network (a connectivity callback), the screen, Doze, battery saver and the charger (broadcasts).
 * [start] registers them and writes one snapshot line; [stop] unregisters everything. No polling,
 * no timer, no service, no wake lock. Main thread.
 */
internal class CastDeviceObserver(private val context: Context, private val log: (String) -> Unit) {
    private var running = false
    private var lastNetwork: String? = null

    private val connectivity get() = context.getSystemService(ConnectivityManager::class.java)

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) = networkChanged()
        override fun onLost(network: android.net.Network) = networkChanged()
        override fun onCapabilitiesChanged(network: android.net.Network, caps: NetworkCapabilities) = networkChanged()
    }

    private val receiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, intent: android.content.Intent) {
            val what = when (intent.action) {
                android.content.Intent.ACTION_SCREEN_ON -> "screen=on"
                android.content.Intent.ACTION_SCREEN_OFF -> "screen=off"
                android.os.PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> "doze=${if (power()?.isDeviceIdleMode == true) "idle" else "active"}"
                android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> "batterySaver=${power()?.isPowerSaveMode == true}"
                android.content.Intent.ACTION_POWER_CONNECTED -> "charger=connected battery=${batteryPercent()}"
                android.content.Intent.ACTION_POWER_DISCONNECTED -> "charger=disconnected battery=${batteryPercent()}"
                else -> return
            }
            log("device $what t=${android.os.SystemClock.elapsedRealtime()}")
        }
    }

    fun start() {
        if (running) return
        running = true
        val filter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_SCREEN_ON)
            addAction(android.content.Intent.ACTION_SCREEN_OFF)
            addAction(android.os.PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(android.content.Intent.ACTION_POWER_CONNECTED)
            addAction(android.content.Intent.ACTION_POWER_DISCONNECTED)
        }
        androidx.core.content.ContextCompat.registerReceiver(context, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            connectivity?.registerNetworkCallback(android.net.NetworkRequest.Builder().build(), networkCallback)
        } catch (e: RuntimeException) {
            log("device network callback not registered: ${e.javaClass.simpleName}")
        }
        val network = networkKind(context)
        synchronized(this) { lastNetwork = network }
        val pm = power()
        log(
            "device-context start t=${android.os.SystemClock.elapsedRealtime()} network=$network " +
                "screen=${if (pm?.isInteractive == true) "on" else "off"} doze=${if (pm?.isDeviceIdleMode == true) "idle" else "active"} " +
                "batterySaver=${pm?.isPowerSaveMode == true} battery=${batteryPercent()} charging=${charging()}",
        )
    }

    fun stop() {
        if (!running) return
        running = false
        try {
            context.unregisterReceiver(receiver)
        } catch (e: IllegalArgumentException) {
            log("device receiver not unregistered: ${e.javaClass.simpleName}")
        }
        try {
            connectivity?.unregisterNetworkCallback(networkCallback)
        } catch (e: RuntimeException) {
            log("device network callback not unregistered: ${e.javaClass.simpleName}")
        }
        log("device-context stop t=${android.os.SystemClock.elapsedRealtime()}")
    }

    /** One line only when the network's kind changed (capability callbacks repeat; ConnectivityThread). */
    @Synchronized
    private fun networkChanged() {
        val now = networkKind(context)
        if (now == lastNetwork) return
        lastNetwork = now
        log("device network=$now t=${android.os.SystemClock.elapsedRealtime()}")
    }

    private fun power() = context.getSystemService(android.os.PowerManager::class.java)

    /** The sticky battery broadcast, read once (no receiver registered for it). */
    private fun batteryIntent() = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))

    private fun batteryPercent(): String {
        val intent = batteryIntent() ?: return "n/a"
        val level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) "${level * 100 / scale}%" else "n/a"
    }

    private fun charging(): Boolean = (batteryIntent()?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

    val isRunning: Boolean get() = running
}
