package com.nezhlabs.nezh.update

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class GithubReleaseSourceTest {

    private val release = GithubRelease("v1.1.0", false, false, "2026-12-10T12:00:00Z", "notes", emptyList())
    private val requested = mutableListOf<Pair<String, String>>()

    private fun source(code: Int = 200, body: String = "{}", headers: Map<String, String> = emptyMap(), error: IOException? = null) =
        GithubReleaseSource(
            http = { url, accept ->
                requested += url to accept
                error?.let { throw it }
                HttpResponse(code, body.length.toLong(), ByteArrayInputStream(body.toByteArray()), headers::get)
            },
            parse = { text -> if (text == "{}") release else null },
        )

    @Test
    fun theLatestPublishedReleaseIsAskedForWithoutCredentials() {
        assertEquals(LatestRelease.Found(release), source().latest())
        assertEquals(listOf("https://api.github.com/repos/hachi99/Nezh/releases/latest" to "application/vnd.github+json"), requested)
    }

    @Test
    fun noPublishedReleaseIsNotAnError() {
        assertEquals(LatestRelease.None, source(code = 404).latest())
    }

    @Test
    fun rateLimitsServerErrorsAndInvalidAnswersFail() {
        assertEquals(LatestRelease.Failed(UpdateProblem.RATE_LIMITED), source(code = 429).latest())
        assertEquals(LatestRelease.Failed(UpdateProblem.RATE_LIMITED), source(code = 403, headers = mapOf("X-RateLimit-Remaining" to "0")).latest())
        assertEquals(LatestRelease.Failed(UpdateProblem.SERVER_ERROR), source(code = 403).latest())
        assertEquals(LatestRelease.Failed(UpdateProblem.SERVER_ERROR), source(code = 500).latest())
        assertEquals(LatestRelease.Failed(UpdateProblem.INVALID_RELEASE), source(body = "not json").latest())
        assertEquals(LatestRelease.Failed(UpdateProblem.INVALID_RELEASE), source(body = "x".repeat((1 shl 20) + 1)).latest())
    }

    @Test
    fun connectionProblemsAreReportedAsSuch() {
        assertEquals(LatestRelease.Failed(UpdateProblem.OFFLINE), source(error = UnknownHostException()).latest())
        assertEquals(LatestRelease.Failed(UpdateProblem.OFFLINE), source(error = ConnectException()).latest())
        assertEquals(LatestRelease.Failed(UpdateProblem.TIMEOUT), source(error = SocketTimeoutException()).latest())
        assertEquals(LatestRelease.Failed(UpdateProblem.NETWORK_ERROR), source(error = IOException("tls")).latest())
    }
}
