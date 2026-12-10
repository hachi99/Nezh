package com.nezhlabs.nezh.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.provider.Settings
import android.util.JsonReader
import android.util.JsonToken
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.io.StringReader

// The Android side of updates: GitHub's JSON, what PackageManager reads from an APK, and the
// permission to ask for installations (the installation itself: SessionInstaller).

private const val TAG = "NezhUpdates"

/** A release from GitHub's REST API JSON; null if it is not a release object. */
fun parseGithubRelease(json: String): GithubRelease? = try {
    JsonReader(StringReader(json)).use { reader ->
        var tag: String? = null
        var draft: Boolean? = null
        var prerelease: Boolean? = null
        var publishedAt: String? = null
        var body: String? = null
        var assets: List<GithubAsset>? = null
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "tag_name" -> tag = reader.stringOrNull()
                "draft" -> draft = reader.nextBoolean()
                "prerelease" -> prerelease = reader.nextBoolean()
                "published_at" -> publishedAt = reader.stringOrNull()
                "body" -> body = reader.stringOrNull()
                "assets" -> assets = reader.assets()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        GithubRelease(tag, draft ?: return null, prerelease ?: return null, publishedAt, body, assets ?: return null)
    }
} catch (e: IOException) {
    null
} catch (e: IllegalStateException) {
    null
} catch (e: NumberFormatException) {
    null
}

private fun JsonReader.stringOrNull(): String? = if (peek() == JsonToken.NULL) {
    nextNull()
    null
} else {
    nextString()
}

private fun JsonReader.assets(): List<GithubAsset> {
    val assets = mutableListOf<GithubAsset>()
    beginArray()
    while (hasNext()) {
        var name: String? = null
        var url: String? = null
        var size = -1L
        beginObject()
        while (hasNext()) {
            when (nextName()) {
                "name" -> name = stringOrNull()
                "browser_download_url" -> url = stringOrNull()
                "size" -> size = nextLong()
                else -> skipValue()
            }
        }
        endObject()
        // An incomplete asset cannot be one of Nezh's: it is simply not listed.
        if (name != null && url != null) assets += GithubAsset(name, url, size)
    }
    endArray()
    return assets
}

/**
 * Reads an APK file with [PackageManager.getPackageArchiveInfo], which also verifies its
 * signatures: package, version, and the SHA-256 of its signing certificate. Null when Android
 * cannot read it as a validly signed APK.
 */
class PlatformApkInspector(private val packageManager: PackageManager) : ApkInspector {
    override fun facts(file: File): ApkFacts? {
        val info = archiveInfo(file.path) ?: return null
        val signatures = signaturesOf(info) ?: return null
        return ApkFacts(
            packageName = info.packageName ?: return null,
            versionCode = PackageInfoCompat.getLongVersionCode(info),
            versionName = info.versionName,
            signerSha256 = signatures.map { sha256Hex(it.toByteArray()) },
        )
    }

    private fun archiveInfo(path: String): PackageInfo? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            // On API 28-29 the archive's certificates are collected only when GET_SIGNATURES is
            // asked for too; without it signingInfo stays null (measured on API 29).
            @Suppress("DEPRECATION")
            packageManager.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES)
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageArchiveInfo(path, PackageManager.GET_SIGNATURES)
        }
    } catch (e: RuntimeException) {
        // A damaged file can make the parser throw instead of returning null.
        Log.w(TAG, "APK not readable: ${e.javaClass.simpleName}")
        null
    }

    /** The certificates that sign the APK now (not the ones it rotated from). */
    private fun signaturesOf(info: PackageInfo): List<Signature>? = if (Build.VERSION.SDK_INT >= 28) {
        info.signingInfo?.apkContentsSigners?.toList()
    } else {
        @Suppress("DEPRECATION")
        info.signatures?.toList()
    }?.takeIf { it.isNotEmpty() }
}

/** The running app's versionName and versionCode. */
fun installedApp(context: Context): InstalledApp = try {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    InstalledApp(info.versionName, PackageInfoCompat.getLongVersionCode(info))
} catch (e: PackageManager.NameNotFoundException) {
    InstalledApp(null, Long.MAX_VALUE)
}

/** Whether Nezh may ask Android to install apps, and where the user allows it. */
object UpdateInstaller {

    /** Whether Android lets Nezh ask to install apps (from API 26 a per-app setting). */
    fun mayRequestInstalls(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** Android's page where the user allows Nezh to install apps (a per-app setting from API 26). */
    @RequiresApi(26)
    fun installPermissionSettings(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
}
