package com.nezhlabs.nezh.update

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/** What Android reads from an APK file; null when it is not a readable, correctly signed APK. */
fun interface ApkInspector {
    fun facts(file: File): ApkFacts?
}

sealed interface DownloadOutcome {
    data class Verified(val file: File, val sha256: String) : DownloadOutcome
    data class Failed(val problem: UpdateProblem) : DownloadOutcome
}

/**
 * Downloads a release's APK into [directory] and verifies it before keeping it.
 *
 * The APK is written to `partial/` while it downloads and moves to `verified/` only after every
 * check passed: the SHA-256 from the release's checksum file, then [checkApk] (package, version,
 * signing certificate) on what [inspector] reads. Anything else, a cancellation included, deletes
 * the partial file. `verified/` holds at most one APK; only that folder is ever shared with the
 * installer. Blocking: call it off the main thread.
 */
class ApkDownloader(
    private val http: HttpGet,
    private val inspector: ApkInspector,
    directory: File,
) {
    private val partialDir = File(directory, "partial")
    private val verifiedDir = File(directory, "verified")

    fun verifiedFile(update: AvailableUpdate): File = File(verifiedDir, update.apk.name)

    suspend fun download(
        update: AvailableUpdate,
        installedVersionCode: Long,
        onProgress: (downloaded: Long, total: Long) -> Unit,
        onVerifying: () -> Unit,
    ): DownloadOutcome {
        val expectedSha = when (val sum = fetchChecksum(update)) {
            is Fetched.Text -> parseChecksum(sum.text, update.apk.name) ?: return DownloadOutcome.Failed(UpdateProblem.INVALID_RELEASE)
            is Fetched.Problem -> return DownloadOutcome.Failed(sum.problem)
        }
        clearPartial()
        if (!partialDir.mkdirs() && !partialDir.isDirectory) return DownloadOutcome.Failed(UpdateProblem.STORAGE)
        val partial = File(partialDir, update.apk.name)
        var kept = false
        try {
            val sha = when (val got = transfer(update.apk, partial, onProgress)) {
                is Fetched.Text -> got.text
                is Fetched.Problem -> return DownloadOutcome.Failed(got.problem)
            }
            onVerifying()
            if (sha != expectedSha) return DownloadOutcome.Failed(UpdateProblem.CHECKSUM_MISMATCH)
            val facts = inspector.facts(partial) ?: return DownloadOutcome.Failed(UpdateProblem.INVALID_APK)
            checkApk(facts, update.version, installedVersionCode)?.let { return DownloadOutcome.Failed(it) }
            deleteVerified()
            if (!verifiedDir.mkdirs() && !verifiedDir.isDirectory) return DownloadOutcome.Failed(UpdateProblem.STORAGE)
            val target = verifiedFile(update)
            if (!partial.renameTo(target)) return DownloadOutcome.Failed(UpdateProblem.STORAGE)
            kept = true
            return DownloadOutcome.Verified(target, sha)
        } finally {
            if (!kept) partial.delete()
        }
    }

    /**
     * Checks a kept APK again right before installing it: still the file that was verified
     * ([sha256]) and still a valid update. Null when it may be installed.
     */
    fun recheck(file: File, sha256: String, update: AvailableUpdate, installedVersionCode: Long): UpdateProblem? {
        val actual = try {
            sha256Of(file)
        } catch (e: IOException) {
            return UpdateProblem.STORAGE
        }
        if (actual != sha256) return UpdateProblem.CHECKSUM_MISMATCH
        val facts = inspector.facts(file) ?: return UpdateProblem.INVALID_APK
        return checkApk(facts, update.version, installedVersionCode)
    }

    /** Leftovers of a download that did not finish (cancelled, failed, or the process died). */
    fun clearPartial() {
        partialDir.listFiles()?.forEach { it.delete() }
    }

    fun deleteVerified() {
        verifiedDir.listFiles()?.forEach { it.delete() }
    }

    private sealed interface Fetched {
        data class Text(val text: String) : Fetched
        data class Problem(val problem: UpdateProblem) : Fetched
    }

    private fun fetchChecksum(update: AvailableUpdate): Fetched = try {
        http.get(update.checksum.url, "application/octet-stream").use { response ->
            if (response.code != 200) {
                Fetched.Problem(UpdateProblem.DOWNLOAD_FAILED)
            } else {
                readLimited(response.body, MAX_CHECKSUM_BYTES)?.let { Fetched.Text(it) } ?: Fetched.Problem(UpdateProblem.INVALID_RELEASE)
            }
        }
    } catch (e: IOException) {
        Fetched.Problem(networkProblem(e))
    }

    /** Streams [asset] into [target]; its SHA-256 when exactly [GithubAsset.size] bytes arrived. */
    private suspend fun transfer(asset: GithubAsset, target: File, onProgress: (Long, Long) -> Unit): Fetched {
        val total = asset.size
        val response = try {
            http.get(asset.url, "application/octet-stream")
        } catch (e: IOException) {
            return Fetched.Problem(networkProblem(e))
        }
        response.use {
            if (response.code != 200) return Fetched.Problem(UpdateProblem.DOWNLOAD_FAILED)
            if (response.contentLength >= 0 && response.contentLength != total) return Fetched.Problem(UpdateProblem.INVALID_RELEASE)
            val digest = MessageDigest.getInstance("SHA-256")
            val output = try {
                FileOutputStream(target)
            } catch (e: IOException) {
                return Fetched.Problem(UpdateProblem.STORAGE)
            }
            output.use {
                val buffer = ByteArray(64 * 1024)
                var downloaded = 0L
                var reported = -1L
                onProgress(0, total)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = try {
                        response.body.read(buffer)
                    } catch (e: IOException) {
                        return Fetched.Problem(transferProblem(e))
                    }
                    if (n < 0) break
                    downloaded += n
                    if (downloaded > total) return Fetched.Problem(UpdateProblem.DOWNLOAD_FAILED)
                    try {
                        output.write(buffer, 0, n)
                    } catch (e: IOException) {
                        return Fetched.Problem(UpdateProblem.STORAGE)
                    }
                    digest.update(buffer, 0, n)
                    // About every 1 %: enough for a smooth bar without flooding the UI.
                    if (downloaded - reported >= total / 100 || downloaded == total) {
                        reported = downloaded
                        onProgress(downloaded, total)
                    }
                }
                if (downloaded != total) return Fetched.Problem(UpdateProblem.DOWNLOAD_FAILED)
                try {
                    output.fd.sync()
                } catch (e: IOException) {
                    return Fetched.Problem(UpdateProblem.STORAGE)
                }
            }
            return Fetched.Text(digest.digest().toHex())
        }
    }

    /** A transfer cut after it began is a failed download, unless the connection is gone. */
    private fun transferProblem(e: IOException): UpdateProblem = when (val problem = networkProblem(e)) {
        UpdateProblem.NETWORK_ERROR -> UpdateProblem.DOWNLOAD_FAILED
        else -> problem
    }
}

internal fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().toHex()
}
