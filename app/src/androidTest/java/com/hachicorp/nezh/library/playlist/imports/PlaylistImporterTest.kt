package com.hachicorp.nezh.library.playlist.imports

import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.FolderStatus
import com.hachicorp.nezh.library.LibraryFolder
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.db.NezhDatabase
import com.hachicorp.nezh.library.playlist.PlaylistImportEntry
import com.hachicorp.nezh.library.playlist.PlaylistResult
import com.hachicorp.nezh.library.playlist.PlaylistStore
import com.hachicorp.nezh.library.playlist.testCoverFiles
import com.hachicorp.nezh.playback.StringLookup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * PlaylistImporter with real files (read and written through the ContentResolver), a real
 * PlaylistStore and a fixed library: its steps, the playlist to open, the report and the notices.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistImporterTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: NezhDatabase
    private lateinit var store: PlaylistStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir = File(context.cacheDir, "import-test").apply { deleteRecursively(); mkdirs() }

    @Before
    fun open() {
        db = NezhDatabase.open(context, name = null)
        store = PlaylistStore(db, testCoverFiles())
    }

    @After
    fun close() {
        scope.cancel()
        db.close()
        dir.deleteRecursively()
    }

    private val music = FolderKey("p", "Music")
    private val more = FolderKey("p", "More")
    private fun track(folder: FolderKey, innerPath: String) =
        Track(id = "${folder.treeDocumentId}/$innerPath", documentUri = "content://p/$innerPath", title = innerPath.substringAfterLast('/'),
            relativePath = "${folder.treeDocumentId}/$innerPath", folder = folder, innerPath = innerPath)

    private val creep = track(music, "Rock/02 Creep.mp3")
    private val ready = LibraryState(
        loaded = true,
        folders = listOf(LibraryFolder(music, Uri.EMPTY, "Music", FolderStatus.READY), LibraryFolder(more, Uri.EMPTY, "More", FolderStatus.READY)),
        tracks = listOf(creep, track(music, "x.mp3"), track(more, "Live/x.mp3")),
    )
    private var library = ready

    private val strings = StringLookup { id, args -> context.getString(id, *args) }

    private fun importer(
        files: ImportFiles = ContentResolverImportFiles(context.contentResolver),
        create: suspend (String, List<PlaylistImportEntry>) -> PlaylistResult = store::createImported,
    ) = PlaylistImporter(scope, files, { library }, create, strings, reportLanguagesOf(context))

    private fun file(name: String, text: String): Uri = Uri.fromFile(File(dir, name).apply { writeText(text) })
    private fun waitUntil(what: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 5_000
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > end) throw AssertionError("Timed out waiting for $what")
            SystemClock.sleep(10)
        }
    }

    private fun PlaylistImporter.previewed(): ImportPreview {
        waitUntil("the preview") { step.value is ImportStep.Preview }
        return (step.value as ImportStep.Preview).preview
    }

    private fun PlaylistImporter.idleWith(notice: ImportNotice) {
        waitUntil("$notice") { this.notice.value == notice }
        assertEquals(ImportStep.Idle, step.value)
    }

    private fun names() = db.playlistDao().playlistPositions().map { db.playlistDao().playlist(it.id)!!.name }

    private val allResolved = "/music/02 Creep.mp3\n"
    private val withProblems = "#EXTINF:1,Lost\n/m/lost.flac\nhttp://radio/live\n/m/x.mp3\n/m/02 Creep.mp3\n"

    @Test
    fun aValidFileGivesItsPreviewAndCancellingCreatesNothing() {
        val importer = importer()
        assertTrue(importer.canStart())
        importer.analyze(file("Road trip.m3u", withProblems))
        val preview = importer.previewed()
        assertEquals("Road trip", preview.proposedName)
        assertEquals("Road trip.m3u", preview.sourceName)
        assertEquals(listOf(4, 2, 2, 1), listOf(preview.total, preview.available, preview.unavailable.size, preview.duplicates.size))
        importer.abandon()
        assertEquals(ImportStep.Idle, importer.step.value)
        assertEquals(emptyList<String>(), names())
        assertNull(importer.pendingReport.value)
    }

    @Test
    fun aRejectedOrUnreadableFileGivesANoticeAndNoPreview() {
        val importer = importer()
        importer.analyze(file("Mix.pls", "[playlist]\n"))
        importer.idleWith(ImportNotice.Rejected(ImportRejection.UNSUPPORTED_FORMAT))
        importer.dismissNotice()
        importer.analyze(file("Mix.m3u8", "#EXT-X-VERSION:3\n"))
        importer.idleWith(ImportNotice.Rejected(ImportRejection.HLS_PLAYLIST))
        importer.dismissNotice()
        importer.analyze(Uri.fromFile(File(dir, "missing.m3u")))
        importer.idleWith(ImportNotice.FileUnreadable)
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun aFileOverTenMebibytesIsRejectedWithoutReadingItAll() {
        val big = File(dir, "Big.m3u").apply { outputStream().use { out -> out.write(ByteArray(MAX_IMPORT_BYTES + 1) { '#'.code.toByte() }) } }
        val importer = importer()
        importer.analyze(Uri.fromFile(big))
        importer.idleWith(ImportNotice.Rejected(ImportRejection.TOO_LARGE))
    }

    @Test
    fun nothingStartsWhileTheLibraryLoadsOrScans() {
        library = LibraryState(loaded = false)
        val importer = importer()
        assertFalse(importer.canStart())
        assertEquals(ImportNotice.LibraryBusy, importer.notice.value)
        library = ready.copy(folders = ready.folders.map { it.copy(status = FolderStatus.SCANNING) })
        assertFalse(importer.canStart())
        library = ready
        assertTrue(importer.canStart())
    }

    @Test
    fun confirmingCreatesThePlaylistToOpenWithoutAReportWhenNothingIsWrong() {
        val importer = importer()
        importer.analyze(file("Mix.m3u", allResolved))
        importer.previewed()
        importer.confirm("  Mi mezcla ")
        waitUntil("the playlist to open") { importer.pendingOpen.value != null }
        val id = importer.pendingOpen.value!!
        assertEquals("Mi mezcla", db.playlistDao().playlist(id)!!.name)
        assertEquals(listOf(creep.id), db.playlistDao().entries(id).map { it.trackId })
        assertEquals(ImportStep.Idle, importer.step.value)
        assertNull("no empty report", importer.pendingReport.value)
        importer.opened(id)
        assertNull(importer.pendingOpen.value)
    }

    @Test
    fun theReportOutlivesThePreviewAndIsSavedAsUtf8() {
        val importer = importer()
        importer.analyze(file("Mix.m3u", withProblems))
        importer.previewed()
        importer.confirm("Viaje")
        waitUntil("the report") { importer.pendingReport.value != null }
        assertEquals("the preview is gone, the report is not", ImportStep.Idle, importer.step.value)
        val report = importer.pendingReport.value!!
        assertEquals(context.getString(R.string.import_report_file_name_suggestion, "Viaje"), report.fileName)
        assertEquals("English first, then Spanish, whatever the device's language", reportTitle(context), report.text.substringBefore('\n'))
        assertTrue("lost.flac" in report.text && "[" in report.text && "More/Live/x.mp3" in report.text)

        importer.reportRequested()
        assertTrue(importer.pendingReport.value!!.requested)
        val destination = File(dir, "report.txt")
        importer.saveReport(Uri.fromFile(destination))
        importer.idleWith(ImportNotice.ReportSaved)
        assertEquals(report.text, destination.readText(Charsets.UTF_8))
        assertNull(importer.pendingReport.value)
    }

    @Test
    fun onlyTheSongsFoundAreStoredInTheFilesOrderWithTheirRepeats() {
        val importer = importer()
        importer.analyze(file("Mix.m3u", "/m/02 Creep.mp3\n/m/lost.flac\n/m/x.mp3\nhttp://radio/live\n/m/02 Creep.mp3\n"))
        val preview = importer.previewed()
        assertEquals("the preview counts every entry", listOf(5, 3, 2), listOf(preview.total, preview.available, preview.unavailable.size))
        importer.confirm("Mix")
        waitUntil("the report") { importer.pendingReport.value != null }
        val id = importer.pendingOpen.value!!
        val entries = db.playlistDao().entries(id)
        assertEquals(listOf(creep.id, "Music/x.mp3", creep.id), entries.map { it.trackId })
        assertEquals(listOf("02 Creep.mp3", "x.mp3", "02 Creep.mp3"), entries.map { it.sourceFileName })
        val report = importer.pendingReport.value!!.text
        assertTrue("the songs not found are in the report", "lost.flac" in report && "http://radio/live" in report)
    }

    /**
     * An iTunes TXT export read through the ContentResolver: a file name the library lacks is found by
     * its three tags (twice: two entries), and a song with no such tags is only in the report.
     */
    @Test
    fun anItunesTextExportFindsSongsByTheirTagsWhenTheFileNameDiffers() {
        val tagged = creep.copy(tagTitle = "Creep", artist = "Radiohead", album = "Pablo Honey")
        library = ready.copy(tracks = listOf(tagged, track(music, "x.mp3"), track(more, "Live/x.mp3")))
        val txt = "Name\tArtist\tAlbum\tLocation\r" +
            "Creep\tRadiohead\tPablo Honey\tC:\\Music\\1-02 Creep.mp3\r" +
            "Lost\tNobody\tNowhere\tC:\\Music\\lost.mp3\r" +
            "creep\tRADIOHEAD\tPablo Honey\tC:\\Music\\1-02 Creep.mp3\r"
        val importer = importer()
        importer.analyze(file("Mix.txt", txt))
        val preview = importer.previewed()
        assertEquals(listOf(3, 2, 1), listOf(preview.total, preview.available, preview.unavailable.size))
        importer.confirm("Mix")
        waitUntil("the report") { importer.pendingReport.value != null }
        val entries = db.playlistDao().entries(importer.pendingOpen.value!!)
        assertEquals(listOf(creep.id, creep.id), entries.map { it.trackId })
        assertEquals(listOf("1-02 Creep.mp3", "1-02 Creep.mp3"), entries.map { it.sourceFileName })
        assertEquals("one entry per appearance", 2, entries.map { it.entryId }.toSet().size)
        val report = importer.pendingReport.value!!.text
        val english = reportLanguagesOf(context).english.get(R.string.import_reason_no_tag_match)
        assertTrue("lost.mp3" in report && english in report)
    }

    /**
     * An iTunes M3U8 read through the ContentResolver: a file name the library lacks is found by its
     * #EXTINF title and artist, and the report says it was found that way only.
     */
    @Test
    fun anItunesM3uFindsASongByTitleAndArtistAndReportsHow() {
        val tagged = creep.copy(tagTitle = "Creep", artist = "Radiohead")
        library = ready.copy(tracks = listOf(tagged, track(music, "x.mp3"), track(more, "Live/x.mp3")))
        val m3u = "#EXTM3U\r#EXTINF:238,Creep - Radiohead\r/Users/me/Music/Radiohead/Pablo Honey/1-02 Creep.mp3\r#EXTINF:200,Lost - Nobody\r/m/lost.mp3\r"
        val importer = importer()
        importer.analyze(file("Mix.m3u8", m3u))
        val preview = importer.previewed()
        assertEquals(listOf(2, 1, 1, 1), listOf(preview.total, preview.available, preview.byTitleAndArtist.size, preview.unavailable.size))
        importer.confirm("Mix")
        waitUntil("the report") { importer.pendingReport.value != null }
        assertEquals(listOf(creep.id), db.playlistDao().entries(importer.pendingOpen.value!!).map { it.trackId })
        val report = importer.pendingReport.value!!.text
        val english = reportLanguagesOf(context).english
        assertTrue(english.get(R.string.import_report_title_artist_header) in report)
        assertTrue(english.get(R.string.import_reason_no_title_artist_match) in report)
    }

    /**
     * Possible matches through a composite credit: kept with the preview as entry number to track id;
     * only a selected one (one of that entry's candidates) is stored, in the file's order; repeated
     * entries are decided one by one; a new importer (the process restarted) has no preview, no
     * decision and has created nothing.
     */
    @Test
    fun onlyTheSelectedPossibleMatchesAreStoredAndNothingSurvivesTheProcess() {
        val credited = creep.copy(tagTitle = "Creep", artist = "Radiohead / Guest")
        library = ready.copy(tracks = listOf(credited, track(music, "x.mp3"), track(more, "Live/x.mp3")))
        val m3u = "#EXTINF:238,Creep - Radiohead\r/m/1-02 Creep.mp3\r/m/x.mp3\r#EXTINF:238,Creep - Radiohead\r/m/1-02 Creep.mp3\r"
        val importer = importer()
        importer.analyze(file("Mix.m3u", m3u))
        val preview = importer.previewed()
        assertEquals(listOf(1, 3), preview.suggestions.map { it.number })
        assertEquals("only the automatic match counts", listOf(3, 1), listOf(preview.total, preview.available))

        importer.choose(3, credited.id)
        importer.choose(1, "not-a-candidate")
        assertEquals("each entry on its own, only candidates", mapOf(3 to credited.id), (importer.step.value as ImportStep.Preview).chosen)
        importer.choose(3, null)
        importer.choose(1, credited.id)
        importer.confirm("Mix")
        waitUntil("the report") { importer.pendingReport.value != null }
        assertEquals(listOf(creep.id, "Music/x.mp3"), db.playlistDao().entries(importer.pendingOpen.value!!).map { it.trackId })

        val restarted = importer()
        restarted.analyze(file("Again.m3u", m3u))
        restarted.previewed()
        val afterRestart = importer()
        assertEquals(ImportStep.Idle, afterRestart.step.value)
        assertEquals("only the confirmed import exists", 1, db.playlistDao().playlistPositions().size)
    }

    /** The same song twice, both appearances confirmed: two entries in the file's order, both reported as confirmed. */
    @Test
    fun aRepeatedPossibleMatchConfirmedTwiceIsStoredAndReportedTwice() {
        val credited = creep.copy(tagTitle = "Creep", artist = "Radiohead / Guest")
        library = ready.copy(tracks = listOf(credited, track(music, "x.mp3"), track(more, "Live/x.mp3")))
        val m3u = "#EXTINF:238,Creep - Radiohead\r/m/1-02 Creep.mp3\r/m/x.mp3\r#EXTINF:238,Creep - Radiohead\r/m/1-02 Creep.mp3\r"
        val importer = importer()
        importer.analyze(file("Mix.m3u", m3u))
        importer.previewed()
        importer.choose(1, credited.id)
        importer.choose(3, credited.id)
        assertEquals(mapOf(1 to credited.id, 3 to credited.id), (importer.step.value as ImportStep.Preview).chosen)
        importer.confirm("Mix")
        waitUntil("the report") { importer.pendingReport.value != null }

        val entries = db.playlistDao().entries(importer.pendingOpen.value!!)
        assertEquals("no deduplication, the file's order", listOf(creep.id, "Music/x.mp3", creep.id), entries.map { it.trackId })
        assertEquals(3, entries.map { it.entryId }.toSet().size)
        val report = importer.pendingReport.value!!.text
        val confirmed = report.substringAfter(reportLanguagesOf(context).english.get(R.string.import_report_confirmed_header))
        assertTrue("#1 Creep - Radiohead" in confirmed && "#3 Creep - Radiohead" in confirmed)
    }

    @Test
    fun whenNothingIsFoundThePlaylistIsEmptyAndTheReportListsEverySong() {
        val importer = importer()
        importer.analyze(file("Nada.m3u", "#EXTINF:1,Lost\n/m/lost.flac\nhttp://radio/live\n"))
        assertEquals(listOf(2, 0, 2), importer.previewed().let { listOf(it.total, it.available, it.unavailable.size) })
        importer.confirm("Nada")
        waitUntil("the report") { importer.pendingReport.value != null }
        val id = importer.pendingOpen.value!!
        assertEquals("Nada", db.playlistDao().playlist(id)!!.name)
        assertEquals(emptyList<Any>(), db.playlistDao().entries(id))
        val report = importer.pendingReport.value!!.text
        assertTrue("lost.flac" in report && "http://radio/live" in report)
        assertEquals(context.getString(R.string.import_report_file_name_suggestion, "Nada"), importer.pendingReport.value!!.fileName)
    }

    @Test
    fun cancellingOrFailingToSaveTheReportKeepsThePlaylist() {
        val importer = importer()
        importer.analyze(file("Mix.m3u", withProblems))
        importer.previewed()
        importer.confirm("Uno")
        waitUntil("the report") { importer.pendingReport.value != null }
        importer.saveReport(null)
        importer.idleWith(ImportNotice.ReportNotSaved)
        assertNull(importer.pendingReport.value)

        importer.dismissNotice()
        importer.analyze(file("Mix2.m3u", withProblems))
        importer.previewed()
        importer.confirm("Dos")
        waitUntil("the second report") { importer.pendingReport.value != null }
        importer.saveReport(Uri.fromFile(File(dir, "no/such/folder/report.txt")))
        importer.idleWith(ImportNotice.ReportFailed)
        assertNull(importer.pendingReport.value)
        assertEquals(listOf("Uno", "Dos"), names())
    }

    @Test
    fun aFailedCreationLeavesNothingAndNoReport() {
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse_entry BEFORE INSERT ON playlist_entries BEGIN SELECT RAISE(ABORT, 'refused by the test'); END"
        )
        val importer = importer()
        importer.analyze(file("Mix.m3u", withProblems))
        importer.previewed()
        importer.confirm("Mix")
        importer.idleWith(ImportNotice.CreateFailed)
        assertNull(importer.pendingOpen.value)
        assertNull(importer.pendingReport.value)
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun abandoningTheAnalysisLeavesNoPreviewEvenWhenItEndsLater() {
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val real = ContentResolverImportFiles(context.contentResolver)
        val slow = object : ImportFiles by real {
            override fun read(uri: Uri): Pair<String, ByteArray?> {
                reading.countDown()
                release.await(5, TimeUnit.SECONDS)
                return real.read(uri)
            }
        }
        val importer = importer(files = slow)
        importer.analyze(file("Mix.m3u", allResolved))
        assertTrue(reading.await(5, TimeUnit.SECONDS))
        assertEquals(ImportStep.Analyzing, importer.step.value)
        importer.abandon()
        release.countDown()
        SystemClock.sleep(300)
        assertEquals(ImportStep.Idle, importer.step.value)
        assertTrue("a new import can start", importer.canStart())
    }

    @Test
    fun aConfirmedImportIsNotAbandoned() {
        val go = CompletableDeferred<Unit>()
        val importer = importer(create = { name, entries -> go.await(); store.createImported(name, entries) })
        importer.analyze(file("Mix.m3u", allResolved))
        importer.previewed()
        importer.confirm("Mix")
        assertEquals(ImportStep.Creating, importer.step.value)
        importer.abandon()
        assertEquals(ImportStep.Creating, importer.step.value)
        go.complete(Unit)
        waitUntil("the playlist to open") { importer.pendingOpen.value != null }
        assertEquals(listOf("Mix"), names())
    }
}

/** The report's two languages as the app makes them (NezhApplication): English, then Spanish. */
internal fun reportLanguagesOf(context: Context) = ReportLanguages(stringsIn(context, "en"), stringsIn(context, "es"))

/** The report's first line: "<English title> / <Spanish title>", two different texts. */
internal fun reportTitle(context: Context): String {
    val english = stringsIn(context, "en").get(com.hachicorp.nezh.R.string.import_report_title)
    val spanish = stringsIn(context, "es").get(com.hachicorp.nezh.R.string.import_report_title)
    check(english != spanish) { "the two languages must differ" }
    return "$english / $spanish"
}

private fun stringsIn(context: Context, language: String): StringLookup {
    val configuration = Configuration(context.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag(language)) }
    val localized = context.createConfigurationContext(configuration)
    return StringLookup { id, args -> localized.getString(id, *args) }
}
