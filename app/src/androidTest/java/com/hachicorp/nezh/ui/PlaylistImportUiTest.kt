package com.hachicorp.nezh.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.FolderStatus
import com.hachicorp.nezh.library.LibraryFolder
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.TitleOrder
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.db.NezhDatabase
import com.hachicorp.nezh.library.playlist.PlaylistImportEntry
import com.hachicorp.nezh.library.playlist.PlaylistResult
import com.hachicorp.nezh.library.playlist.PlaylistStore
import com.hachicorp.nezh.library.playlist.imports.ContentResolverImportFiles
import com.hachicorp.nezh.library.playlist.imports.ImportFiles
import com.hachicorp.nezh.library.playlist.imports.ImportNotice
import com.hachicorp.nezh.library.playlist.imports.ImportRejection
import com.hachicorp.nezh.library.playlist.imports.ImportStep
import com.hachicorp.nezh.library.playlist.imports.PlaylistImporter
import com.hachicorp.nezh.library.playlist.imports.reportLanguagesOf
import com.hachicorp.nezh.library.playlist.imports.reportTitle
import com.hachicorp.nezh.library.playlist.testCoverFiles
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.playback.StringLookup
import com.hachicorp.nezh.ui.theme.NezhTheme
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * «Importar playlist» on the Playlists screen, with an app-wide PlaylistImporter (as NezhApplication's)
 * that outlives the Activity: the picker, the progress and preview dialogs, cancelling, the playlist
 * opened after creating it, the report's «Save as», rotations (Activity recreations) at every step, and
 * leaving Playlists. The system pickers are stood in for by [FakePickers].
 */
@RunWith(AndroidJUnit4::class)
class PlaylistImportUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: NezhDatabase
    private lateinit var store: PlaylistStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val dir = File(context.cacheDir, "import-ui-test").apply { deleteRecursively(); mkdirs() }

    @Before
    fun open() {
        db = NezhDatabase.open(context, name = null)
        store = PlaylistStore(db, testCoverFiles())
    }

    /** The screen goes first: its Room flows must not query a closed database. */
    @After
    fun close() {
        compose.activityRule.scenario.onActivity { it.setContent {} }
        compose.waitForIdle()
        scope.cancel()
        db.close()
        dir.deleteRecursively()
    }

    private val folder = FolderKey("p", "Music")
    private fun track(innerPath: String) =
        Track(id = "id-$innerPath", documentUri = "content://p/$innerPath", title = innerPath.substringAfterLast('/').substringBeforeLast('.'),
            relativePath = "Music/$innerPath", folder = folder, innerPath = innerPath)

    /** Songs whose artist credit is composite: possible matches for M3U entries naming the first component. */
    private fun credited(innerPath: String, title: String, artist: String) = track(innerPath).copy(tagTitle = title, artist = artist)
    private val pero = credited("Kpaz/Pero.mp3", "Pero Te Vas A Arrepentir", "K-Paz De La Sierra / José Manuel Zamacona")
    private val locoA = credited("Kpaz/Loco A.mp3", "Ese Loco Soy Yo", "K-Paz De La Sierra / Juan Tavares")
    private val locoB = credited("Kpaz/Loco B.mp3", "Ese Loco Soy Yo", "K-Paz De La Sierra;Otro")
    /** 30 songs with a composite credit, for a long list of possible matches. */
    private val bulk = (1..30).map { credited("Bulk/Song $it.mp3", "Song $it", "Band / Guest $it") }
    private val longCredit = "Orquesta Sinfónica Nacional de México / Coro de la Universidad Nacional Autónoma de México / " +
        "Ensamble de Cámara del Conservatorio / Solista Invitada Extraordinariamente Conocida"
    private val longCredited = credited("Long/Obra.mp3", "Obra Larga", longCredit)

    private val library = TitleOrder.sort(listOf(track("Alpha.mp3"), track("Rock/Bravo.mp3"), pero, locoA, locoB, longCredited) + bulk).let { (sorted, sections) ->
        LibraryState(loaded = true, folders = listOf(LibraryFolder(folder, Uri.EMPTY, "Music", FolderStatus.READY, sorted.size)), tracks = sorted, sections = sections)
    }

    /** Answers the document picker with [picked] and «Save as» with [saveAs] (both null: cancelled); [deferSave] keeps «Save as» open. */
    private class FakePickers : ActivityResultRegistry() {
        var picked: Uri? = null
        var saveAs: Uri? = null
        var deferSave = false
        val asked = mutableListOf<Pair<String, Any?>>()
        private var pendingSave: Int? = null

        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            when (contract) {
                is ActivityResultContracts.OpenDocument -> {
                    asked += "open" to (input as Array<*>).toList()
                    dispatchResult(requestCode, picked)
                }
                is ActivityResultContracts.CreateDocument -> {
                    asked += "save" to input
                    if (deferSave) pendingSave = requestCode else dispatchResult(requestCode, saveAs)
                }
                else -> error("Unexpected launch: $contract")
            }
        }

        fun answerSave(uri: Uri?) = dispatchResult(pendingSave!!, uri)
    }

    private val pickers = FakePickers()
    private val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = pickers }

    private fun importer(
        files: ImportFiles = ContentResolverImportFiles(context.contentResolver),
        create: suspend (String, List<PlaylistImportEntry>) -> PlaylistResult = store::createImported,
    ) = PlaylistImporter(scope, files, { library }, create, StringLookup { id, args -> context.getString(id, *args) }, reportLanguagesOf(context))

    private fun actions(importer: PlaylistImporter) = PlaylistActions(
        observePlaylists = store::observePlaylists,
        observeEntries = store::observeEntries,
        onCreate = { name, onCreated -> scope.launch { (store.create(name) as? PlaylistResult.Created)?.let { onCreated(it.id) } } },
        importer = importer,
    )

    /** The screen in the current Activity (also after a recreation), on Playlists. */
    private fun show(importer: PlaylistImporter) {
        val actions = PlayerActions(playlists = actions(importer))
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    NezhTheme {
                        PlayerScreen(
                            playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED),
                            library = library,
                            actions = actions,
                            sections = SectionSettings(SectionLayout.Default),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun tab(section: Int) = compose.onNode(hasText(uiText(section)) and isTab).performClick()
    private fun shown(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = compose.waitUntil(5_000) { shown(text) }
    private fun tap(text: String) = compose.onNodeWithText(text).performClick()
    private fun dialogShown() = compose.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty()
    private fun rotate(importer: PlaylistImporter) {
        compose.activityRule.scenario.recreate()
        show(importer)
    }
    /** Back as the hardware key sends it: to the focused window (the dialog). */
    private fun systemBack() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }
    private fun names() = db.playlistDao().playlistPositions().map { db.playlistDao().playlist(it.id)!!.name }
    private fun plural(id: Int, n: Int) = context.resources.getQuantityString(id, n, n)

    private fun file(name: String, text: String): Uri = Uri.fromFile(File(dir, name).apply { writeText(text) })
    private val allResolved = "/music/Alpha.mp3\n/music/Bravo.mp3\n"
    private val withMissing = "/music/Alpha.mp3\n#EXTINF:1,Lost song\n/old/Lost.flac\n"

    private fun startImport(importer: PlaylistImporter, uri: Uri) {
        pickers.picked = uri
        show(importer)
        tab(R.string.section_playlists)
        chooseImport()
    }

    /** «Nueva playlist» › «Importar desde un archivo», the only way into an import. */
    private fun chooseImport() {
        waitFor(uiText(R.string.playlists_new))
        tap(uiText(R.string.playlists_new))
        waitFor(uiText(R.string.playlist_new_import))
        tap(uiText(R.string.playlist_new_import))
    }

    @Test
    fun theFileIsPickedWithTheDocumentPickerAndThePreviewIsCancelledWithoutCreatingAnything() {
        val importer = importer()
        startImport(importer, file("Road trip.m3u", withMissing))
        waitFor(uiText(R.string.action_import))
        assertEquals("open" to listOf("*/*"), pickers.asked.single())
        assertTrue(shown("Road trip"))
        assertTrue(shown(plural(R.plurals.import_preview_total, 2)))
        assertTrue(shown(plural(R.plurals.import_preview_available, 1)))
        assertTrue(shown(plural(R.plurals.import_preview_unavailable, 1)))
        assertTrue(shown(uiText(R.string.import_preview_report_note)))
        tap(uiText(R.string.action_cancel))
        compose.waitUntil(5_000) { !dialogShown() }
        assertEquals(ImportStep.Idle, importer.step.value)
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun cancellingThePickerDoesNothing() {
        val importer = importer()
        pickers.picked = null
        show(importer)
        tab(R.string.section_playlists)
        chooseImport()
        compose.waitForIdle()
        assertEquals(1, pickers.asked.size)
        assertEquals(ImportStep.Idle, importer.step.value)
        assertTrue(!dialogShown())
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun newPlaylistOffersAnEmptyOneOrAnImportAndThereIsNoSeparateImportRow() {
        val importer = importer()
        show(importer)
        tab(R.string.section_playlists)
        waitFor(uiText(R.string.playlists_new))
        assertTrue("no import row in the list", !shown(uiText(R.string.playlists_import)) && !shown(uiText(R.string.playlist_new_import)))
        tap(uiText(R.string.playlists_new))
        waitFor(uiText(R.string.playlist_new_import))
        for (text in listOf(R.string.playlist_new_empty, R.string.playlist_new_empty_hint, R.string.playlist_new_import, R.string.playlist_new_import_hint)) {
            assertTrue(uiText(text), shown(uiText(text)))
        }
        assertTrue("no name field before choosing", compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty())
        tap(uiText(R.string.action_cancel))
        compose.waitUntil(5_000) { !dialogShown() }

        // Back closes it at once (one press, also on API 23: the dialog has no text field).
        tap(uiText(R.string.playlists_new))
        waitFor(uiText(R.string.playlist_new_import))
        systemBack()
        compose.waitUntil(5_000) { !dialogShown() }
        assertEquals("nothing picked, nothing created", emptyList<Pair<String, Any?>>(), pickers.asked)
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun theEmptyChoiceAsksOnlyForANameAndOpensTheEmptyPlaylist() {
        val importer = importer()
        show(importer)
        tab(R.string.section_playlists)
        waitFor(uiText(R.string.playlists_new))
        tap(uiText(R.string.playlists_new))
        waitFor(uiText(R.string.playlist_new_empty))
        tap(uiText(R.string.playlist_new_empty))
        waitFor(uiText(R.string.playlist_create))
        compose.onNodeWithText(uiText(R.string.playlist_create)).assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextReplacement("Road trip")
        tap(uiText(R.string.playlist_create))
        waitFor(uiText(R.string.playlist_empty))
        assertTrue("its page, with its name", shown("Road trip"))
        assertEquals(listOf("Road trip"), names())
        assertEquals("no picker", emptyList<Pair<String, Any?>>(), pickers.asked)
        assertEquals(ImportStep.Idle, importer.step.value)
    }

    @Test
    fun aFileNezhDoesNotImportGivesANoticeAndNoDialog() {
        val importer = importer()
        startImport(importer, file("Mix.pls", "[playlist]\n"))
        compose.waitUntil(5_000) { importer.notice.value != null }
        assertEquals(ImportNotice.Rejected(ImportRejection.UNSUPPORTED_FORMAT), importer.notice.value)
        assertTrue(!dialogShown())
    }

    @Test
    fun confirmingCreatesTheEditedNameAndOpensThePlaylistWithoutAskingForAReport() {
        val importer = importer()
        startImport(importer, file("Mix.m3u", allResolved))
        waitFor(uiText(R.string.action_import))
        compose.onNode(hasSetTextAction()).performTextReplacement("  Viaje  ")
        tap(uiText(R.string.action_import))
        waitFor("Bravo")
        assertTrue("its page is open", shown("Viaje") && shown(plural(R.plurals.library_track_count, 2)))
        assertEquals(listOf("Viaje"), names())
        assertEquals("nothing to report: no «Save as»", listOf("open"), pickers.asked.map { it.first })
    }

    @Test
    fun aBlankNameCannotBeConfirmed() {
        val importer = importer()
        startImport(importer, file("Mix.m3u", allResolved))
        waitFor(uiText(R.string.action_import))
        compose.onNode(hasSetTextAction()).performTextReplacement("   ")
        tap(uiText(R.string.action_import))
        compose.waitForIdle()
        assertTrue(importer.step.value is ImportStep.Preview)
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun aFailedCreationShowsNoPlaylistAndAsksForNoReport() {
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER refuse BEFORE INSERT ON playlist_entries BEGIN SELECT RAISE(ABORT, 'refused'); END")
        val importer = importer()
        startImport(importer, file("Mix.m3u", withMissing))
        waitFor(uiText(R.string.action_import))
        tap(uiText(R.string.action_import))
        compose.waitUntil(5_000) { importer.notice.value == ImportNotice.CreateFailed }
        assertTrue(!dialogShown())
        assertEquals(emptyList<String>(), names())
        assertEquals(listOf("open"), pickers.asked.map { it.first })
    }

    @Test
    fun afterOpeningThePlaylistTheReportIsSavedWhereTheUserChooses() {
        val destination = File(dir, "report.txt")
        pickers.saveAs = Uri.fromFile(destination)
        val importer = importer()
        startImport(importer, file("Mix.m3u", withMissing))
        waitFor(uiText(R.string.action_import))
        tap(uiText(R.string.action_import))
        compose.waitUntil(5_000) { importer.notice.value == ImportNotice.ReportSaved }
        assertTrue("the playlist is open, with only the song found", shown("Alpha") && shown(plural(R.plurals.library_track_count, 1)))
        assertTrue("a song not found is only in the report", !shown("Lost song"))
        assertEquals("save" to uiText(R.string.import_report_file_name_suggestion, "Mix"), pickers.asked.last())
        val report = destination.readText()
        assertEquals(reportTitle(context), report.substringBefore('\n'))
        assertTrue("Lost.flac" in report)
        assertNull(importer.pendingReport.value)
    }

    @Test
    fun cancellingTheReportKeepsThePlaylist() {
        pickers.saveAs = null
        val importer = importer()
        startImport(importer, file("Mix.m3u", withMissing))
        waitFor(uiText(R.string.action_import))
        tap(uiText(R.string.action_import))
        compose.waitUntil(5_000) { importer.notice.value == ImportNotice.ReportNotSaved }
        assertEquals(listOf("Mix"), names())
        assertTrue("the playlist is open, with only the song found", shown("Alpha") && !shown("Lost song"))
        assertNull(importer.pendingReport.value)
    }

    @Test
    fun aReportThatCannotBeWrittenKeepsThePlaylist() {
        pickers.saveAs = Uri.fromFile(File(dir, "no/such/folder/report.txt"))
        val importer = importer()
        startImport(importer, file("Mix.m3u", withMissing))
        waitFor(uiText(R.string.action_import))
        tap(uiText(R.string.action_import))
        compose.waitUntil(5_000) { importer.notice.value == ImportNotice.ReportFailed }
        assertEquals(listOf("Mix"), names())
        assertTrue("the playlist is open, with only the song found", shown("Alpha") && !shown("Lost song"))
    }

    /** The preview is gone once confirmed, but the report waits for «Save as», across a rotation too, and is asked for once. */
    @Test
    fun theReportIsNotLostWithThePreviewNorAskedForTwice() {
        val destination = File(dir, "report.txt")
        pickers.deferSave = true
        val importer = importer()
        startImport(importer, file("Mix.m3u", withMissing))
        waitFor(uiText(R.string.action_import))
        tap(uiText(R.string.action_import))
        compose.waitUntil(5_000) { pickers.asked.any { it.first == "save" } }
        assertEquals(ImportStep.Idle, importer.step.value)
        assertTrue(!dialogShown())
        assertTrue(importer.pendingReport.value != null)
        rotate(importer)
        assertEquals("asked once", 1, pickers.asked.count { it.first == "save" })
        pickers.answerSave(Uri.fromFile(destination))
        compose.waitUntil(5_000) { importer.notice.value == ImportNotice.ReportSaved }
        assertTrue("Lost.flac" in destination.readText())
    }

    @Test
    fun aRotationDuringTheAnalysisKeepsItsProgressAndThenItsPreview() {
        val release = CountDownLatch(1)
        val real = ContentResolverImportFiles(context.contentResolver)
        val slow = object : ImportFiles by real {
            override fun read(uri: Uri): Pair<String, ByteArray?> {
                release.await(10, TimeUnit.SECONDS)
                return real.read(uri)
            }
        }
        val importer = importer(files = slow)
        startImport(importer, file("Mix.m3u", allResolved))
        waitFor(uiText(R.string.import_reading))
        rotate(importer)
        assertEquals(ImportStep.Analyzing, importer.step.value)
        waitFor(uiText(R.string.import_reading))
        release.countDown()
        waitFor(uiText(R.string.action_import))
    }

    @Test
    fun aRotationDuringThePreviewKeepsItAndItsEditedName() {
        val importer = importer()
        startImport(importer, file("Mix.m3u", allResolved))
        waitFor(uiText(R.string.action_import))
        compose.onNode(hasSetTextAction()).performTextReplacement("Edited")
        rotate(importer)
        waitFor(uiText(R.string.action_import))
        assertTrue("the edited name is kept", shown("Edited"))
        tap(uiText(R.string.action_import))
        compose.waitUntil(5_000) { names() == listOf("Edited") }
    }

    /** Created while the Activity is being recreated: the new one opens it. */
    @Test
    fun aRotationDuringTheCreationStillOpensThePlaylist() {
        val go = CompletableDeferred<Unit>()
        val importer = importer(create = { name, entries -> go.await(); store.createImported(name, entries) })
        startImport(importer, file("Mix.m3u", allResolved))
        waitFor(uiText(R.string.action_import))
        tap(uiText(R.string.action_import))
        waitFor(uiText(R.string.import_creating))
        compose.activityRule.scenario.recreate()
        go.complete(Unit)
        compose.waitUntil(5_000) { importer.pendingOpen.value != null }
        show(importer)
        tab(R.string.section_playlists)
        waitFor("Bravo")
        assertTrue("its page is open", shown(plural(R.plurals.library_track_count, 2)))
        assertNull(importer.pendingOpen.value)
    }

    /**
     * Playlists leaves the composition while the Activity stays (what switching sections does; the
     * dialog is modal, so here the screen is replaced): the preview is abandoned for good.
     */
    @Test
    fun leavingPlaylistsAbandonsThePreviewAndNothingIsPendingOnReturn() {
        val importer = importer()
        startImport(importer, file("Mix.m3u", allResolved))
        waitFor(uiText(R.string.action_import))
        compose.activityRule.scenario.onActivity { it.setContent {} }
        compose.waitForIdle()
        assertEquals(ImportStep.Idle, importer.step.value)
        show(importer)
        tab(R.string.section_playlists)
        waitFor(uiText(R.string.playlists_new))
        assertTrue(!dialogShown())
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun goingToTheBackgroundKeepsThePreview() {
        val importer = importer()
        startImport(importer, file("Mix.m3u", allResolved))
        waitFor(uiText(R.string.action_import))
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        assertTrue(importer.step.value is ImportStep.Preview)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitFor(uiText(R.string.action_import))
        assertTrue(importer.step.value is ImportStep.Preview)
    }

    @Test
    fun backDuringThePreviewOrTheAnalysisAbandonsTheImport() {
        val importer = importer()
        startImport(importer, file("Mix.m3u", allResolved))
        waitFor(uiText(R.string.action_import))
        systemBack()
        compose.waitUntil(5_000) { importer.step.value == ImportStep.Idle }
        assertTrue(!dialogShown())

        val release = CountDownLatch(1)
        val real = ContentResolverImportFiles(context.contentResolver)
        val slow = object : ImportFiles by real {
            override fun read(uri: Uri): Pair<String, ByteArray?> {
                release.await(10, TimeUnit.SECONDS)
                return real.read(uri)
            }
        }
        val second = importer(files = slow)
        startImport(second, file("Mix.m3u", allResolved))
        waitFor(uiText(R.string.import_reading))
        systemBack()
        compose.waitUntil(5_000) { second.step.value == ImportStep.Idle }
        release.countDown()
        compose.waitForIdle()
        assertEquals(ImportStep.Idle, second.step.value)
        assertEquals(emptyList<String>(), names())
    }

    // --- Possible matches through a composite artist credit (P6.8-C) ------------------------------------

    /** The row of entry [number] showing [text]: its description names the entry, its own texts the rest. */
    private fun choiceRow(number: Int, title: String, artist: String, text: String) =
        compose.onNode(hasContentDescription(uiText(R.string.import_preview_suggestion_entry, number, title, artist)) and hasText(text, substring = true))

    private fun credit(credit: String) = uiText(R.string.import_preview_composite_credit, credit)
    private fun header(selected: Int, total: Int) =
        context.resources.getQuantityString(R.plurals.import_preview_to_confirm_header, selected, selected, total)
    private val previewList get() = compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(isDialog()))

    @Test
    fun aPossibleMatchIsUncheckedUntilChosenSurvivesARotationAndIsImportedInOrder() {
        val importer = importer()
        startImport(importer, file("Mix.m3u", "#EXTINF:1,Pero Te Vas A Arrepentir - K-Paz De La Sierra\n/x/1-01 Pero.mp3\n/music/Alpha.mp3\n"))
        waitFor(uiText(R.string.action_import))
        assertTrue("the source entry", shown("#1 Pero Te Vas A Arrepentir — K-Paz De La Sierra"))
        assertTrue(shown(header(0, 1)))
        val row = choiceRow(1, "Pero Te Vas A Arrepentir", "K-Paz De La Sierra", credit("K-Paz De La Sierra / José Manuel Zamacona"))
        row.assertIsOff()
        row.performClick()
        row.assertIsOn()
        assertEquals(mapOf(1 to pero.id), (importer.step.value as ImportStep.Preview).chosen)

        rotate(importer)
        waitFor(uiText(R.string.action_import))
        choiceRow(1, "Pero Te Vas A Arrepentir", "K-Paz De La Sierra", credit("K-Paz De La Sierra / José Manuel Zamacona")).assertIsOn()
        assertTrue(shown(header(1, 1)))

        tap(uiText(R.string.action_import))
        compose.waitUntil(5_000) { importer.pendingOpen.value == null && names().isNotEmpty() }
        val id = db.playlistDao().playlistPositions().single().id
        assertEquals("the file's order", listOf(pero.id, "id-Alpha.mp3"), db.playlistDao().entries(id).map { it.trackId })
    }

    @Test
    fun aPossibleMatchLeftUncheckedIsNotImportedAndIsReported() {
        val destination = File(dir, "report.txt")
        pickers.saveAs = Uri.fromFile(destination)
        val importer = importer()
        startImport(importer, file("Mix.m3u", "#EXTINF:1,Pero Te Vas A Arrepentir - K-Paz De La Sierra\n/x/1-01 Pero.mp3\n/music/Alpha.mp3\n"))
        waitFor(uiText(R.string.action_import))
        tap(uiText(R.string.action_import))
        compose.waitUntil(5_000) { importer.notice.value == ImportNotice.ReportSaved }
        val id = db.playlistDao().playlistPositions().single().id
        assertEquals(listOf("id-Alpha.mp3"), db.playlistDao().entries(id).map { it.trackId })
        val english = reportLanguagesOf(context).english
        val report = destination.readText()
        assertTrue(english.get(R.string.import_reason_suggestion_not_confirmed) in report)
        assertTrue("K-Paz De La Sierra / José Manuel Zamacona" in report)
    }

    /** Several candidates: "Don't import" until one is picked; Back drops the preview and the choice. */
    @Test
    fun severalCandidatesStartAtDontImportAndBackDiscardsTheChoice() {
        val importer = importer()
        startImport(importer, file("Mix.m3u", "#EXTINF:1,Ese Loco Soy Yo - K-Paz De La Sierra\n/x/1-06 Ese Loco Soy Yo.mp3\n"))
        waitFor(uiText(R.string.action_import))
        val dontImport = choiceRow(1, "Ese Loco Soy Yo", "K-Paz De La Sierra", uiText(R.string.import_preview_dont_import))
        dontImport.assertIsSelected()
        val second = choiceRow(1, "Ese Loco Soy Yo", "K-Paz De La Sierra", credit(locoB.artist!!))
        second.assertIsNotSelected()
        second.performClick()
        second.assertIsSelected()
        dontImport.assertIsNotSelected()
        assertEquals(mapOf(1 to locoB.id), (importer.step.value as ImportStep.Preview).chosen)

        systemBack()
        compose.waitUntil(5_000) { importer.step.value == ImportStep.Idle }
        assertEquals(emptyList<String>(), names())
    }

    /**
     * 30 possible matches: the heading with the counter stays shown while the list scrolls, Import and
     * Cancel stay shown, the last one can be reached and selected, and a selection survives its row
     * leaving and re-entering composition.
     */
    @Test
    fun aLongListKeepsItsHeadingButtonsAndSelectionsWhileScrolling() {
        val importer = importer()
        startImport(importer, file("Mix.m3u", (1..30).joinToString("") { "#EXTINF:1,Song $it - Band\n/x/$it.mp3\n" }))
        waitFor(header(0, 30))
        compose.onNodeWithText(header(0, 30)).assertIsDisplayed()

        previewList.performScrollToNode(hasText("#30 Song 30 — Band"))
        compose.onNodeWithText(header(0, 30)).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.action_import)).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.action_cancel)).assertIsDisplayed()
        choiceRow(30, "Song 30", "Band", credit("Band / Guest 30")).performClick()
        choiceRow(30, "Song 30", "Band", credit("Band / Guest 30")).assertIsOn()
        compose.onNodeWithText(header(1, 30)).assertIsDisplayed()

        previewList.performScrollToNode(hasText("#1 Song 1 — Band"))
        compose.onNodeWithText(header(1, 30)).assertIsDisplayed()
        choiceRow(1, "Song 1", "Band", credit("Band / Guest 1")).performClick()
        compose.onNodeWithText(header(2, 30)).assertIsDisplayed()

        previewList.performScrollToNode(hasText("#30 Song 30 — Band"))
        choiceRow(30, "Song 30", "Band", credit("Band / Guest 30")).assertIsOn()
        compose.onNodeWithText(header(2, 30)).assertIsDisplayed()

        tap(uiText(R.string.action_import))
        compose.waitUntil(5_000) { importer.pendingOpen.value == null && names().isNotEmpty() }
        val id = db.playlistDao().playlistPositions().single().id
        assertEquals("only the two selected, in the file's order", listOf(bulk[0].id, bulk[29].id), db.playlistDao().entries(id).map { it.trackId })
    }

    /**
     * A long credit is shown whole (wrapped, never cut), and TalkBack gets each piece once: the row's
     * description names the source entry only; the credit and the place come from its own texts.
     */
    @Test
    fun aLongCreditIsShownWholeAndAnnouncedOnce() {
        val importer = importer()
        startImport(importer, file("Mix.m3u", "#EXTINF:1,Obra Larga - Orquesta Sinfónica Nacional de México\n/x/obra.mp3\n"))
        waitFor(uiText(R.string.action_import))
        val shownCredit = credit(longCredit)
        val text = compose.onNode(hasText(shownCredit), useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        text.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        assertFalse("not cut", layouts.single().hasVisualOverflow)
        assertTrue("wrapped", layouts.single().lineCount > 1)

        val entry = uiText(R.string.import_preview_suggestion_entry, 1, "Obra Larga", "Orquesta Sinfónica Nacional de México")
        val row = choiceRow(1, "Obra Larga", "Orquesta Sinfónica Nacional de México", shownCredit).fetchSemanticsNode()
        assertEquals(listOf(entry), row.config[SemanticsProperties.ContentDescription])
        val texts = row.config[SemanticsProperties.Text].map { it.text }
        assertEquals("the credit once", 1, (texts + entry).count { longCredit in it })
        assertEquals("the place once", 1, (texts + entry).count { "[1] Music/Long/Obra.mp3" in it })
        assertEquals(ToggleableState.Off, row.config[SemanticsProperties.ToggleableState])
        assertEquals(Role.Checkbox, row.config[SemanticsProperties.Role])
    }
}
