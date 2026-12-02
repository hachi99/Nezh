package com.hachicorp.nezh.ui

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.ui.Section.ALBUMS
import com.hachicorp.nezh.ui.Section.ARTISTS
import com.hachicorp.nezh.ui.Section.GENRES
import com.hachicorp.nezh.ui.Section.MORE
import com.hachicorp.nezh.ui.Section.MUSIC
import com.hachicorp.nezh.ui.Section.PLAYLISTS
import com.hachicorp.nezh.ui.Section.SEARCH
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The sections' configuration on disk: what one store writes, a store created later reads back. */
@RunWith(AndroidJUnit4::class)
class SectionStoreTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "sections-store-test"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val file get() = File(context.applicationInfo.dataDir, "shared_prefs/$name.xml")

    @Before
    fun clear() {
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        clear()
        scope.cancel()
    }

    private fun open(): Pair<SectionStore, SectionSettings> {
        val store = SectionStore(context, scope, name)
        return store to runBlocking { withTimeout(5_000) { store.settings.filterNotNull().first() } }
    }

    @Test
    fun withNothingStoredTheDefaultsAreUsed() {
        assertEquals(SectionSettings(), open().second)
    }

    @Test
    fun orderVisibilityAndLastSectionAreReadBackByTheNextStore() {
        val (store, _) = open()
        val layout = SectionLayout.Default.moved(5, 0).withVisible(ALBUMS, false).withVisible(MUSIC, false)
        store.setLayout(layout)
        store.setLastVisited(PLAYLISTS)
        assertEquals("the change is visible at once", SectionSettings(layout, PLAYLISTS), store.settings.value)

        assertEquals(SectionSettings(layout, PLAYLISTS), open().second)
    }

    /**
     * The values reach the file on disk (written asynchronously), which is what the next process
     * reads: read here from the XML itself, not through the in-memory SharedPreferences cache.
     */
    @Test
    fun theValuesReachTheFileOnDisk() {
        val (store, _) = open()
        val layout = SectionLayout.Default.moved(0, 4).withVisible(SEARCH, false)
        store.setLayout(layout)
        store.setLastVisited(MORE)
        // SharedPreferences replaces the file when it writes (it can be missing for an instant), and
        // the two writes may land separately: read the whole file again until it has the last one.
        fun read(): String = try { file.readText() } catch (_: java.io.FileNotFoundException) { "" }
        fun String.stored(key: String) = Regex("""<string name="$key">([^<]*)</string>""").find(this)?.groupValues?.get(1)
        val deadline = System.currentTimeMillis() + 5_000
        var xml = read()
        while (xml.stored("last_visited") != MORE.key && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            xml = read()
        }
        assertEquals(SectionSettings(layout, MORE), decodeSections(xml.stored("order"), xml.stored("hidden"), xml.stored("last_visited")))
    }

    @Test
    fun damagedStoredValuesGiveAValidConfiguration() {
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            .putString("order", "search,,nope,search,more")
            .putString("hidden", "more,albums")
            .putString("last_visited", "gone")
            .commit()
        val settings = open().second
        assertEquals(listOf(SEARCH, MORE, MUSIC, ARTISTS, ALBUMS, GENRES, PLAYLISTS), settings.layout.order)
        assertEquals(setOf(ALBUMS, GENRES), settings.layout.hidden)
        assertEquals(null, settings.lastVisited)
    }

    /** What an existing user has on disk from before Géneros: their bar stays as it was, Géneros comes last and hidden. */
    @Test
    fun aConfigurationSavedBeforeGenresExistedGetsGenresHiddenAtTheEnd() {
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            .putString("order", "more,music,artists,albums,playlists,search")
            .putString("hidden", "albums")
            .putString("last_visited", "playlists")
            .commit()
        val settings = open().second
        assertEquals(listOf(MORE, MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH, GENRES), settings.layout.order)
        assertEquals(listOf(MORE, MUSIC, ARTISTS, PLAYLISTS, SEARCH), settings.layout.bar)
        assertEquals(listOf(ALBUMS, GENRES), settings.layout.hiddenInOrder)
        assertEquals(PLAYLISTS, settings.lastVisited)
    }

    @Test
    fun genresShownAndMovedIsReadBackAsSuch() {
        val (store, _) = open()
        val layout = SectionLayout.Default.withVisible(GENRES, true).moved(3, 0)
        store.setLayout(layout)
        store.setLastVisited(GENRES)
        assertEquals(SectionSettings(layout, GENRES), open().second)
        assertEquals(GENRES, layout.bar.first())
    }
}
