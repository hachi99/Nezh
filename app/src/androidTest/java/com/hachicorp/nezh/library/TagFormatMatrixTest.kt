package com.hachicorp.nezh.library

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * What the platform's MediaMetadataRetriever returns, raw, for the collection fields of each tag
 * fixture (tools/fixtures/make_tag_fixtures.py). Logged under NezhTags: the format matrix of
 * CLAUDE.md comes from it, per API level.
 */
@RunWith(AndroidJUnit4::class)
class TagFormatMatrixTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val dir = File(instrumentation.targetContext.cacheDir, "tag-fixtures").apply { mkdirs() }

    private val keys = listOf(
        "ARTIST" to MediaMetadataRetriever.METADATA_KEY_ARTIST,
        "ALBUMARTIST" to MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST,
        "ALBUM" to MediaMetadataRetriever.METADATA_KEY_ALBUM,
        "GENRE" to MediaMetadataRetriever.METADATA_KEY_GENRE,
        "YEAR" to MediaMetadataRetriever.METADATA_KEY_YEAR,
        "DATE" to MediaMetadataRetriever.METADATA_KEY_DATE,
        "CD_TRACK_NUMBER" to MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER,
        "DISC_NUMBER" to MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER,
        "NUM_TRACKS" to MediaMetadataRetriever.METADATA_KEY_NUM_TRACKS,
    )

    @Test
    fun logRawPlatformValues() {
        val names = instrumentation.context.assets.list("tags").orEmpty().sorted()
        for (name in names) {
            val file = File(dir, name)
            instrumentation.context.assets.open("tags/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(instrumentation.targetContext, Uri.fromFile(file))
                val values = keys.joinToString(" ") { (label, key) -> "$label=[${retriever.extractMetadata(key)}]" }
                Log.i("NezhTags", "api=${Build.VERSION.SDK_INT} $name $values")
            } catch (e: RuntimeException) {
                Log.i("NezhTags", "api=${Build.VERSION.SDK_INT} $name unreadable ${e.javaClass.simpleName}")
            } finally {
                retriever.release()
            }
        }
    }
}
