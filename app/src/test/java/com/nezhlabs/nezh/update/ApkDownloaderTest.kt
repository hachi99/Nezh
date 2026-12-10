package com.nezhlabs.nezh.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException

class ApkDownloaderTest {

    @get:Rule val folder = TemporaryFolder()

    private val apkBytes = ByteArray(300_000) { (it * 31).toByte() }
    private val apkSha = sha256Hex(apkBytes)
    private val update = AvailableUpdate(
        version = Version(1, 1, 0),
        tag = "v1.1.0",
        publishedAt = "2026-12-10T12:00:00Z",
        notes = "",
        apk = GithubAsset("nezh-1.1.0.apk", "https://github.com/a/nezh-1.1.0.apk", apkBytes.size.toLong()),
        checksum = GithubAsset("nezh-1.1.0.apk.sha256", "https://github.com/a/nezh-1.1.0.apk.sha256", 81),
    )
    private val goodFacts = ApkFacts(UPDATE_PACKAGE, 2, "1.1.0", listOf(RELEASE_CERTIFICATE_SHA256))

    private var checksumText = "$apkSha  nezh-1.1.0.apk\n"
    private var apkBody: () -> InputStream = { ByteArrayInputStream(apkBytes) }
    private var apkCode = 200
    private var apkLength = apkBytes.size.toLong()
    private var failApk: IOException? = null
    private var facts: ApkFacts? = goodFacts
    private val inspected = mutableListOf<File>()

    private val http = HttpGet { url, _ ->
        when (url) {
            update.checksum.url -> HttpResponse(200, -1, ByteArrayInputStream(checksumText.toByteArray()))
            update.apk.url -> {
                failApk?.let { throw it }
                HttpResponse(apkCode, apkLength, apkBody())
            }
            else -> error("unexpected $url")
        }
    }
    private val dir by lazy { folder.newFolder("updates") }
    private val downloader by lazy {
        ApkDownloader(http, { file -> inspected += file; facts }, dir)
    }
    private val progress = mutableListOf<Pair<Long, Long>>()

    private fun download(installedVersionCode: Long = 1): DownloadOutcome = runBlocking {
        downloader.download(update, installedVersionCode, onProgress = { d, t -> progress += d to t }, onVerifying = {})
    }

    private fun partialFiles() = File(dir, "partial").listFiles()?.toList().orEmpty()
    private fun verifiedFiles() = File(dir, "verified").listFiles()?.toList().orEmpty()

    @Test
    fun aVerifiedDownloadIsKeptWithItsSha256AndReportsRealProgress() {
        val outcome = download() as DownloadOutcome.Verified
        assertEquals(apkSha, outcome.sha256)
        assertEquals(File(File(dir, "verified"), "nezh-1.1.0.apk"), outcome.file)
        assertArrayEquals(apkBytes, outcome.file.readBytes())
        assertEquals(emptyList<File>(), partialFiles())
        assertEquals(0L to apkBytes.size.toLong(), progress.first())
        assertEquals(apkBytes.size.toLong() to apkBytes.size.toLong(), progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> b.first >= a.first })
        // The APK was inspected before being kept, in the partial folder.
        assertEquals("partial", inspected.single().parentFile!!.name)
    }

    @Test
    fun aChecksumMismatchDeletesTheDownload() {
        checksumText = "${"0".repeat(64)}  nezh-1.1.0.apk"
        assertEquals(DownloadOutcome.Failed(UpdateProblem.CHECKSUM_MISMATCH), download())
        assertEquals(emptyList<File>(), partialFiles())
        assertEquals(emptyList<File>(), verifiedFiles())
        assertTrue("never inspected", inspected.isEmpty())
    }

    @Test
    fun aChecksumFileForAnotherFileIsRefusedBeforeDownloading() {
        checksumText = "$apkSha  other.apk"
        assertEquals(DownloadOutcome.Failed(UpdateProblem.INVALID_RELEASE), download())
        assertTrue(progress.isEmpty())
    }

    @Test
    fun theWrongPackageVersionOrCertificateIsRefusedAndDeleted() {
        for ((wrong, problem) in listOf(
            goodFacts.copy(packageName = "com.example") to UpdateProblem.WRONG_PACKAGE,
            goodFacts.copy(signerSha256 = listOf("ab".repeat(32))) to UpdateProblem.WRONG_CERTIFICATE,
            goodFacts.copy(versionName = "1.2.0") to UpdateProblem.WRONG_VERSION,
            goodFacts.copy(versionCode = 1) to UpdateProblem.WRONG_VERSION,
        )) {
            facts = wrong
            assertEquals(DownloadOutcome.Failed(problem), download())
            assertEquals(emptyList<File>(), partialFiles())
            assertEquals(emptyList<File>(), verifiedFiles())
        }
    }

    @Test
    fun aFileAndroidCannotReadAsAnApkIsRefused() {
        facts = null
        assertEquals(DownloadOutcome.Failed(UpdateProblem.INVALID_APK), download())
        assertEquals(emptyList<File>(), partialFiles())
    }

    @Test
    fun interruptedTruncatedOrOversizedTransfersFailAndLeaveNothing() {
        apkBody = { FailingStream(apkBytes, failAfter = 100_000, SocketTimeoutException()) }
        assertEquals(DownloadOutcome.Failed(UpdateProblem.TIMEOUT), download())
        assertEquals(emptyList<File>(), partialFiles())

        apkBody = { FailingStream(apkBytes, failAfter = 100_000, IOException("reset")) }
        assertEquals(DownloadOutcome.Failed(UpdateProblem.DOWNLOAD_FAILED), download())

        apkBody = { ByteArrayInputStream(apkBytes.copyOf(1000)) }
        apkLength = -1
        assertEquals(DownloadOutcome.Failed(UpdateProblem.DOWNLOAD_FAILED), download())

        apkBody = { ByteArrayInputStream(apkBytes + ByteArray(10)) }
        assertEquals(DownloadOutcome.Failed(UpdateProblem.DOWNLOAD_FAILED), download())
        assertEquals(emptyList<File>(), partialFiles())
        assertEquals(emptyList<File>(), verifiedFiles())
    }

    @Test
    fun noConnectionAnHttpErrorOrAnUnexpectedLengthFail() {
        failApk = UnknownHostException()
        assertEquals(DownloadOutcome.Failed(UpdateProblem.OFFLINE), download())
        failApk = null
        apkCode = 503
        assertEquals(DownloadOutcome.Failed(UpdateProblem.DOWNLOAD_FAILED), download())
        apkCode = 200
        apkLength = 5
        assertEquals(DownloadOutcome.Failed(UpdateProblem.INVALID_RELEASE), download())
        assertEquals(emptyList<File>(), partialFiles())
    }

    @Test
    fun cancellingDeletesThePartialFile() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        apkBody = { GatedStream(apkBytes, started, release) }
        val job = async(Dispatchers.IO) {
            downloader.download(update, 1, onProgress = { _, _ -> }, onVerifying = {})
        }
        started.await()
        assertEquals("partial file exists while downloading", 1, partialFiles().size)
        job.cancel()
        release.complete(Unit)
        val cancelled = try {
            job.await()
            false
        } catch (e: CancellationException) {
            true
        }
        assertTrue(cancelled)
        assertEquals(emptyList<File>(), partialFiles())
        assertEquals(emptyList<File>(), verifiedFiles())
    }

    @Test
    fun aNewVerifiedDownloadReplacesTheOldOneAndRecheckDetectsChanges() {
        val first = download() as DownloadOutcome.Verified
        assertNull(downloader.recheck(first.file, first.sha256, update, installedVersionCode = 1))
        first.file.appendBytes(byteArrayOf(1))
        assertEquals(UpdateProblem.CHECKSUM_MISMATCH, downloader.recheck(first.file, first.sha256, update, 1))
        val second = download() as DownloadOutcome.Verified
        assertEquals(listOf(second.file), verifiedFiles())
        // Installed meanwhile (versionCode 2): no longer an update.
        assertEquals(UpdateProblem.WRONG_VERSION, downloader.recheck(second.file, second.sha256, update, installedVersionCode = 2))
        downloader.deleteVerified()
        assertFalse(second.file.exists())
        assertEquals(UpdateProblem.STORAGE, downloader.recheck(second.file, second.sha256, update, 1))
    }

    @Test
    fun leftoversOfAnInterruptedDownloadAreCleared() {
        File(dir, "partial").mkdirs()
        File(dir, "partial/nezh-1.1.0.apk").writeBytes(ByteArray(10))
        downloader.clearPartial()
        assertEquals(emptyList<File>(), partialFiles())
    }

    /** Gives [bytes] up to [failAfter], then throws [error]. */
    private class FailingStream(bytes: ByteArray, private val failAfter: Int, private val error: IOException) : InputStream() {
        private val data = ByteArrayInputStream(bytes)
        private var read = 0
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (read >= failAfter) throw error
            val n = data.read(b, off, minOf(len, failAfter - read))
            read += maxOf(n, 0)
            return n
        }
    }

    /** Gives one chunk, signals [started], then waits for [release] before giving the rest. */
    private class GatedStream(bytes: ByteArray, val started: CompletableDeferred<Unit>, val release: CompletableDeferred<Unit>) : InputStream() {
        private val data = ByteArrayInputStream(bytes)
        private var first = true
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (!first) {
                started.complete(Unit)
                runBlocking { release.await() }
            }
            first = false
            return data.read(b, off, minOf(len, 1000))
        }
    }
}
