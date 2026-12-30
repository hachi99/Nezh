package com.nezhlabs.nezh.playback.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Release builds have no Cast SDK, no gateway and no Cast entry point (stage6r-b1-design.md S6):
 * the main source set never names them. The Release APK itself is checked as well (see the S6
 * report); this keeps the source from drifting.
 */
class MainCodeHasNoCastSdkTest {
    private val main = File("src/main")

    @Test
    fun mainCodeNeverNamesTheCastSdkOrTheDebugGateway() {
        assertTrue("run from the app module: ${File(".").absolutePath}", main.isDirectory)
        val offenders = main.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java" || it.extension == "xml") }
            .filter { file ->
                val text = file.readText()
                FORBIDDEN.any { it in text }
            }
            .map { it.relativeTo(main).path }
            .toList()
        assertEquals(emptyList<String>(), offenders)
    }

    private companion object {
        val FORBIDDEN = listOf(
            "com.google.android.gms",
            "com.nezhlabs.nezh.castgateway",
            "com.nezhlabs.nezh.castlab",
            "OPTIONS_PROVIDER_CLASS_NAME",
            "networkSecurityConfig",
        )
    }
}
