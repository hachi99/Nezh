package com.nezhlabs.nezh.update

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** A downloaded APK that passed every check, kept until it is installed or superseded. */
data class VerifiedApk(val version: Version, val sha256: String)

/** What survives the process: the last successful check, the update found, its verified APK. */
data class StoredUpdates(
    val lastSuccessfulCheck: Long? = null,
    val available: AvailableUpdate? = null,
    val verified: VerifiedApk? = null,
)

/** Blocking storage: call it off the main thread. */
interface UpdateStore {
    fun load(): StoredUpdates
    fun saveLastSuccessfulCheck(time: Long)
    fun saveAvailable(update: AvailableUpdate?)
    fun saveVerified(apk: VerifiedApk?)
}

/**
 * [UpdateStore] in SharedPreferences "updates". Values are checked again when read (a damaged or
 * partial entry reads as absent). Writes go through [SharedPreferences.Editor.commit]: the caller
 * is already off the main thread, and the next opening must see them.
 */
class PreferencesUpdateStore(context: Context, prefsName: String = PREFS_NAME) : UpdateStore {

    private val prefs: SharedPreferences by lazy { context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE) }

    override fun load(): StoredUpdates = StoredUpdates(
        lastSuccessfulCheck = prefs.getLong(KEY_LAST_CHECK, -1).takeIf { it >= 0 },
        available = readAvailable(),
        verified = readVerified(),
    )

    override fun saveLastSuccessfulCheck(time: Long) {
        prefs.edit(commit = true) { putLong(KEY_LAST_CHECK, time) }
    }

    override fun saveAvailable(update: AvailableUpdate?) {
        prefs.edit(commit = true) {
            if (update == null) {
                AVAILABLE_KEYS.forEach(::remove)
            } else {
                putString(KEY_TAG, update.tag)
                putString(KEY_PUBLISHED, update.publishedAt)
                putString(KEY_NOTES, update.notes)
                putString(KEY_APK_NAME, update.apk.name)
                putString(KEY_APK_URL, update.apk.url)
                putLong(KEY_APK_SIZE, update.apk.size)
                putString(KEY_SUM_NAME, update.checksum.name)
                putString(KEY_SUM_URL, update.checksum.url)
                putLong(KEY_SUM_SIZE, update.checksum.size)
            }
        }
    }

    override fun saveVerified(apk: VerifiedApk?) {
        prefs.edit(commit = true) {
            if (apk == null) {
                remove(KEY_VERIFIED_VERSION)
                remove(KEY_VERIFIED_SHA)
            } else {
                putString(KEY_VERIFIED_VERSION, apk.version.toString())
                putString(KEY_VERIFIED_SHA, apk.sha256)
            }
        }
    }

    /** The stored update, accepted only if its data still describes a valid update. */
    private fun readAvailable(): AvailableUpdate? {
        val tag = prefs.getString(KEY_TAG, null) ?: return null
        val version = Version.ofTag(tag) ?: return null
        val release = GithubRelease(
            tagName = tag,
            draft = false,
            prerelease = false,
            publishedAt = prefs.getString(KEY_PUBLISHED, null),
            body = prefs.getString(KEY_NOTES, null),
            assets = listOf(
                GithubAsset(prefs.getString(KEY_APK_NAME, null) ?: return null, prefs.getString(KEY_APK_URL, null) ?: return null, prefs.getLong(KEY_APK_SIZE, -1)),
                GithubAsset(prefs.getString(KEY_SUM_NAME, null) ?: return null, prefs.getString(KEY_SUM_URL, null) ?: return null, prefs.getLong(KEY_SUM_SIZE, -1)),
            ),
        )
        return (describeUpdate(release, tag, version) as? ReleaseCheck.Newer)?.update
    }

    private fun readVerified(): VerifiedApk? {
        val version = prefs.getString(KEY_VERIFIED_VERSION, null)?.let(Version::parse) ?: return null
        val sha = prefs.getString(KEY_VERIFIED_SHA, null)?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: return null
        return VerifiedApk(version, sha)
    }

    private companion object {
        const val PREFS_NAME = "updates"
        const val KEY_LAST_CHECK = "last_successful_check"
        const val KEY_TAG = "update_tag"
        const val KEY_PUBLISHED = "update_published_at"
        const val KEY_NOTES = "update_notes"
        const val KEY_APK_NAME = "update_apk_name"
        const val KEY_APK_URL = "update_apk_url"
        const val KEY_APK_SIZE = "update_apk_size"
        const val KEY_SUM_NAME = "update_checksum_name"
        const val KEY_SUM_URL = "update_checksum_url"
        const val KEY_SUM_SIZE = "update_checksum_size"
        const val KEY_VERIFIED_VERSION = "verified_version"
        const val KEY_VERIFIED_SHA = "verified_sha256"
        val AVAILABLE_KEYS = listOf(KEY_TAG, KEY_PUBLISHED, KEY_NOTES, KEY_APK_NAME, KEY_APK_URL, KEY_APK_SIZE, KEY_SUM_NAME, KEY_SUM_URL, KEY_SUM_SIZE)
    }
}
