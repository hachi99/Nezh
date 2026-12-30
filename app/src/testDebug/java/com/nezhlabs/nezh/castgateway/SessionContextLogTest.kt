package com.nezhlabs.nezh.castgateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** H1 (2026-12-23): the per-session context line and the SDK's reason names. */
class SessionContextLogTest {

    @Test
    fun theContextLineCarriesTheReceiverAppAndNetworkFacts() {
        val line = GatewayLog.sessionContext(
            gen = 9, how = "resumed", model = "Google Nest Mini", firmware = "1.56.500000",
            audioOut = true, videoOut = false, appName = "Default Media Receiver", appId = "CC1AD845", network = "wifi+validated",
        )
        assertEquals(
            "session-context gen=9 how=resumed receiver[model=Google Nest Mini firmware=1.56.500000 audioOut=true videoOut=false] " +
                "app[name=Default Media Receiver id=CC1AD845] network=wifi+validated",
            line,
        )
    }

    @Test
    fun unknownFieldsAreNamedAsUnknownNeverLeftOut() {
        val line = GatewayLog.sessionContext(null, "started", null, null, null, null, null, null, "none")
        assertEquals(
            "session-context gen=none how=started receiver[model=n/a firmware=n/a audioOut=n/a videoOut=n/a] app[name=n/a id=n/a] network=none",
            line,
        )
    }

    @Test
    fun theLineHasNoPlaceForTheDevicesNameIdOrAddress() {
        // The function takes no such argument: the only receiver facts are model, firmware and outputs.
        val parameters = GatewayLog::class.java.declaredMethods.first { it.name == "sessionContext" }.parameterTypes.size
        assertEquals(9, parameters)
        val line = GatewayLog.sessionContext(1, "started", "m", "f", true, true, "a", "i", "wifi")
        assertFalse(line.contains("friendly") || line.contains("deviceId") || line.contains("ip="))
    }

    @Test
    fun everyReasonCodeOfTheSdkHasItsName() {
        val expected = listOf(
            "UNKNOWN_REASON", "CAST_INTERNAL_ERROR", "CASTING_STOPPED", "RECEIVER_APP_NOT_RUNNING", "SESSION_START_FAILED",
            "SESSION_RESUME_FAILED", "CAST_SOCKET_ERROR", "CAST_TIMEOUT", "NETWORK_ERROR", "CASTING_ROUTE_CHANGED",
            "APPLICATION_LAUNCH_ERROR", "CAST_CANCELLED",
        )
        assertEquals(expected, (0..11).map { GatewayLog.reasonName(it) })
        assertEquals("reason42", GatewayLog.reasonName(42))
        assertEquals("n/a", GatewayLog.reasonName(null))
    }

    @Test
    fun theNamesMatchTheSdksOwnConstants() {
        val sdk = com.google.android.gms.cast.framework.CastReasonCodes::class.java
        val constants = sdk.fields.filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
        assertEquals(12, constants.size)
        for (field in constants) assertEquals(field.name, GatewayLog.reasonName(field.getInt(null)))
    }
}
