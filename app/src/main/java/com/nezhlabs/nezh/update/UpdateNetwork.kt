package com.nezhlabs.nezh.update

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/** A response to one GET. Closing it releases the connection. */
class HttpResponse(
    val code: Int,
    /** -1 when the server does not say. */
    val contentLength: Long,
    val body: InputStream,
    private val headers: (String) -> String? = { null },
    private val onClose: () -> Unit = {},
) : Closeable {
    fun header(name: String): String? = headers(name)
    override fun close() {
        try {
            body.close()
        } finally {
            onClose()
        }
    }
}

/** HTTP GET, blocking; throws [IOException] when there is no response. */
fun interface HttpGet {
    fun get(url: String, accept: String): HttpResponse
}

/**
 * The platform's HTTPS client ([HttpURLConnection]): redirects followed (GitHub serves asset
 * downloads from another host), no cookies, no credentials, a neutral User-Agent.
 */
class PlatformHttpGet(private val timeoutMs: Int = 20_000) : HttpGet {
    override fun get(url: String, accept: String): HttpResponse {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.instanceFollowRedirects = true
        connection.useCaches = false
        connection.setRequestProperty("Accept", accept)
        connection.setRequestProperty("User-Agent", "Nezh-Updater")
        try {
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream) ?: ByteArrayInputStream(ByteArray(0))
            return HttpResponse(code, connection.contentLengthLong(), body, connection::getHeaderField, connection::disconnect)
        } catch (e: IOException) {
            connection.disconnect()
            throw e
        }
    }

    // getContentLengthLong is API 24; the header itself works everywhere.
    private fun HttpURLConnection.contentLengthLong(): Long = getHeaderField("Content-Length")?.toLongOrNull() ?: -1
}

/** The user-facing problem behind a failed connection or transfer. */
internal fun networkProblem(e: IOException): UpdateProblem = when (e) {
    is UnknownHostException, is ConnectException, is NoRouteToHostException -> UpdateProblem.OFFLINE
    is SocketTimeoutException -> UpdateProblem.TIMEOUT
    else -> UpdateProblem.NETWORK_ERROR
}

/** GitHub's answer about the latest published release. */
sealed interface LatestRelease {
    data class Found(val release: GithubRelease) : LatestRelease
    /** The repository has no published release (404): nothing to update to. */
    data object None : LatestRelease
    data class Failed(val problem: UpdateProblem) : LatestRelease
}

fun interface ReleaseSource {
    fun latest(): LatestRelease
}

/** Largest API answer read (a release with long notes is a few tens of KB). */
private const val MAX_RELEASE_JSON_BYTES = 1L shl 20

/**
 * GitHub's public REST API, without authentication: `releases/latest` is the most recent
 * published release that is neither a draft nor a prerelease.
 */
class GithubReleaseSource(
    private val http: HttpGet,
    private val parse: (String) -> GithubRelease?,
    private val url: String = "https://api.github.com/repos/hachi99/Nezh/releases/latest",
) : ReleaseSource {
    override fun latest(): LatestRelease = try {
        http.get(url, "application/vnd.github+json").use { response ->
            when {
                response.code == 200 -> readLimited(response.body, MAX_RELEASE_JSON_BYTES)
                    ?.let(parse)?.let { LatestRelease.Found(it) }
                    ?: LatestRelease.Failed(UpdateProblem.INVALID_RELEASE)
                response.code == 404 -> LatestRelease.None
                response.code == 429 || (response.code == 403 && response.header("X-RateLimit-Remaining") == "0") ->
                    LatestRelease.Failed(UpdateProblem.RATE_LIMITED)
                else -> LatestRelease.Failed(UpdateProblem.SERVER_ERROR)
            }
        }
    } catch (e: IOException) {
        LatestRelease.Failed(networkProblem(e))
    }
}

/** The whole body as UTF-8, or null if it is longer than [limit] bytes. */
internal fun readLimited(body: InputStream, limit: Long): String? {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0L
    while (true) {
        val n = body.read(buffer)
        if (n < 0) break
        total += n
        if (total > limit) return null
        bytes.write(buffer, 0, n)
    }
    return bytes.toString("UTF-8")
}
