package com.nezhlabs.nezh.castgateway

import com.nezhlabs.nezh.playback.cast.CastLog
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Nezh Cast's own LAN address for the media server (Debug builds only): the first site-local IPv4
 * address of an interface that is up, Wi-Fi first; null without one. The lab has the same rule in
 * `CastLabController.lanAddress`; Nezh Cast keeps its own copy so it never depends on the lab
 * (owner decision: the two stay independent).
 */
internal fun lanIpv4Address(): InetAddress? = try {
    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { it.isUp && !it.isLoopback }
        .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
        .flatMap { it.inetAddresses.toList() }
        .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
} catch (e: Exception) {
    CastLog.w("no LAN address: ${e.javaClass.simpleName}")
    null
}
