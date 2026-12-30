package com.nezhlabs.nezh.castgateway

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.cast.MediaMetadata
import com.nezhlabs.nezh.playback.cast.RemoteMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Point 4: what the SDK call gets for a load's meta (`musicTrackMetadata`), with the real Cast SDK classes. */
@RunWith(AndroidJUnit4::class)
class CastMusicMetadataTest {

    @Test
    fun everyFieldAndTheCoverReachTheSdkMetadata() {
        val metadata = musicTrackMetadata(RemoteMeta("Song", "Artist", "Album", "Album Artist", "http://192.168.1.5:4000/m/cover"))
        assertEquals(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK, metadata.mediaType)
        assertEquals("Song", metadata.getString(MediaMetadata.KEY_TITLE))
        assertEquals("Artist", metadata.getString(MediaMetadata.KEY_ARTIST))
        assertEquals("Album", metadata.getString(MediaMetadata.KEY_ALBUM_TITLE))
        assertEquals("Album Artist", metadata.getString(MediaMetadata.KEY_ALBUM_ARTIST))
        assertEquals(1, metadata.images.size)
        assertEquals("http://192.168.1.5:4000/m/cover", metadata.images.single().url.toString())
    }

    @Test
    fun missingFieldsAreOmittedAndNoImageIsSentWithoutACover() {
        val metadata = musicTrackMetadata(RemoteMeta("Song", null, null))
        assertEquals("Song", metadata.getString(MediaMetadata.KEY_TITLE))
        listOf(MediaMetadata.KEY_ARTIST, MediaMetadata.KEY_ALBUM_TITLE, MediaMetadata.KEY_ALBUM_ARTIST).forEach {
            assertFalse(it, metadata.containsKey(it))
        }
        assertTrue(metadata.images.isEmpty())
    }
}
