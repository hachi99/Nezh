package com.hachicorp.nezh.ui

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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

/** «Reproducir coincidencias» on disk: on by default, and what one store writes the next one reads. */
@RunWith(AndroidJUnit4::class)
class SearchSettingsStoreTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "search-store-test"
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

    private fun open(): Pair<SearchSettingsStore, Boolean> {
        val store = SearchSettingsStore(context, scope, name)
        return store to runBlocking { withTimeout(5_000) { store.playMatches.filterNotNull().first() } }
    }

    @Test
    fun onANewInstallItIsOn() {
        assertEquals(true, open().second)
    }

    @Test
    fun turnedOffItStaysOffForTheNextStoreAndOnAgainToo() {
        val (store, _) = open()
        store.setPlayMatches(false)
        assertEquals("the change is visible at once", false, store.playMatches.value)
        assertEquals(false, open().second)

        open().first.setPlayMatches(true)
        assertEquals(true, open().second)
    }

    /** The next process reads the file: read here from the XML itself, not the in-memory cache. */
    @Test
    fun theValueReachesTheFileOnDisk() {
        open().first.setPlayMatches(false)
        fun read(): String = try { file.readText() } catch (_: java.io.FileNotFoundException) { "" }
        val stored = """<boolean name="play_matches" value="false" />"""
        val deadline = System.currentTimeMillis() + 5_000
        while (!read().contains(stored) && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(true, read().contains(stored))
    }
}
