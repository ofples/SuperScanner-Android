package tools.supernote.scan

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Isolated synthetic session-history, migration, and recovery regressions. */
@RunWith(AndroidJUnit4::class)
class ScanHistoryInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var directoryName: String
    private lateinit var root: File
    private lateinit var store: SessionStore
    private val ownedViewModels = mutableListOf<AppViewModel>()
    private val viewModelStore = ViewModelStore()
    private var vmIndex = 0

    @Before fun setUp() {
        assumeTrue("History regressions run only on an Android emulator.",
            android.os.Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
                android.os.Build.HARDWARE.contains("goldfish", ignoreCase = true))
        directoryName = "scan-history-test-${UUID.randomUUID()}"
        root = File(context.filesDir, directoryName)
        store = SessionStore(context, directoryName)
    }

    @After fun tearDown() {
        instrumentation.runOnMainSync {
            ownedViewModels.forEach(AppViewModel::pauseMirror)
            viewModelStore.clear()
        }
        root.deleteRecursively()
    }

    @Test fun twoSuccessfulRecognitionsPersistEditableHistoryWithoutResurrectionAfterDeletion() = runBlocking {
        val mirror = RepeatingMirror()
        val recognition = SequencedRecognition()
        val vm = newViewModel(mirror, recognition, autoConnect = true)

        recognition.respond = { attempt -> if (attempt == 1) "First synthetic transcript" else "Second synthetic transcript" }
        awaitUi(vm) { it.canSnap }
        vm.snap()
        awaitUi(vm) { it.pages.size == 1 && !it.isSavingCapture }
        vm.recognize()
        val first = awaitUi(vm) { !it.isRecognizing && it.resultText == "First synthetic transcript" && it.history.size == 1 }
        val firstEntry = first.history.single()
        assertTrue(firstEntry.id.isNotBlank())
        assertTrue(checkNotNull(firstEntry.createdAt) > 0L)
        assertEquals(firstEntry.id, first.activeHistoryId)
        assertTrue(first.pages.isEmpty())
        assertTrue(first.hasEverCaptured)
        awaitSaved(vm) { it.history.singleOrNull()?.text == "First synthetic transcript" }

        vm.updateResultText("First transcript edited")
        awaitSaved(vm) { it.history.singleOrNull()?.text == "First transcript edited" }
        awaitUi(vm) { it.canSnap }
        vm.snap()
        awaitUi(vm) { it.pages.size == 1 && !it.isSavingCapture }
        vm.recognize()
        val second = awaitUi(vm) { !it.isRecognizing && it.resultText == "Second synthetic transcript" && it.history.size == 2 }
        assertEquals(listOf("First transcript edited", "Second synthetic transcript"), second.history.map { it.text })
        val secondEntryId = checkNotNull(second.activeHistoryId)
        assertEquals(second.history.last().id, secondEntryId)

        vm.updateResultText("Second transcript edited")
        awaitSaved(vm) { it.resultText == "Second transcript edited" && it.history.lastOrNull()?.text == "Second transcript edited" }
        var restored = recreate(vm, RepeatingMirror(), recognition)
        assertEquals(2, restored.ui.value.history.size)
        assertEquals("Second transcript edited", restored.ui.value.resultText)
        assertEquals(secondEntryId, restored.ui.value.activeHistoryId)

        restored.removeHistoryEntry(secondEntryId)
        val afterActiveDelete = awaitUi(restored) { it.history.size == 1 && it.activeHistoryId == null }
        assertEquals("Second transcript edited", afterActiveDelete.resultText)
        restored.updateResultText("Edited after deleting current history entry")
        awaitSaved(restored) { it.resultText == "Edited after deleting current history entry" && it.history.size == 1 }

        restored = recreate(restored, RepeatingMirror(), recognition)
        assertEquals(1, restored.ui.value.history.size)
        assertEquals("Edited after deleting current history entry", restored.ui.value.resultText)
        restored.removeHistoryEntry(restored.ui.value.history.single().id)
        awaitUi(restored) { it.history.isEmpty() }
        assertEquals("Edited after deleting current history entry", restored.ui.value.resultText)

        restored = recreate(restored, RepeatingMirror(), recognition)
        assertTrue("A deliberately empty history array must not remigrate the current text.",
            restored.ui.value.history.isEmpty())
        assertEquals("Edited after deleting current history entry", restored.ui.value.resultText)
        val durable = store.loadSession()
        assertTrue(durable.history.isEmpty())
        assertNull(durable.activeHistoryId)
        assertEquals("Edited after deleting current history entry", durable.resultText)
        assertEquals(2, recognition.calls.get())
    }

    @Test fun failedRecognitionKeepsPagesPriorTextAndHistoryWithoutAddingEntry() = runBlocking {
        val page = store.savePage(frame(COLOR_PAGE), emptyList())
        val prior = ScanHistoryEntry("history-prior", 1_700_000_000_000L, "Prior saved transcript")
        store.saveSession(listOf(page), null, prior.text, "failure-session", false,
            SessionStore.HistoryState(listOf(prior), hasEverCaptured = true, activeHistoryId = prior.id))
        val recognition = SequencedRecognition().apply { respond = { throw IOException("synthetic provider failure") } }
        val vm = newViewModel(EmptyMirror(), recognition, autoConnect = false)

        vm.recognize()
        val failed = awaitUi(vm) { !it.isRecognizing && it.recognitionError.isNotBlank() }
        assertEquals(listOf(page.id), failed.pages.map(CapturedPage::id))
        assertTrue(File(page.path).isFile)
        assertEquals(prior.text, failed.resultText)
        assertEquals(listOf(prior), failed.history)
        assertEquals(prior.id, failed.activeHistoryId)
        val durable = store.loadSession()
        assertEquals(listOf(page.id), durable.pages.map(CapturedPage::id))
        assertEquals(prior.text, durable.resultText)
        assertEquals(listOf(prior), durable.history)
        assertEquals(1, recognition.calls.get())
    }

    @Test fun legacyResultMigratesOnceWithUnknownTimestampAndExplicitDeletionStaysDeleted() {
        val legacyText = "Legacy transcript without a recorded time"
        val sessionFile = File(root, "session.json")
        sessionFile.parentFile?.mkdirs()
        val legacyBytes = JSONObject()
            .put("version", 2)
            .put("host", "")
            .put("resultText", legacyText)
            .put("sessionId", "legacy-session")
            .put("recognitionRunning", false)
            .put("pages", JSONArray())
            .put("pendingDeleteFiles", JSONArray())
            .toString().toByteArray(Charsets.UTF_8)
        sessionFile.writeBytes(legacyBytes)

        val migrated = store.loadSession()
        assertEquals(legacyText, migrated.resultText)
        assertEquals(1, migrated.history.size)
        val entry = migrated.history.single()
        assertEquals("legacy-result-v1", entry.id)
        assertNull(entry.createdAt)
        assertEquals(legacyText, entry.text)
        assertTrue(migrated.hasEverCaptured)
        val afterMigration = sessionFile.readBytes()
        assertFalse("The one-shot migration should durably add the schema marker.", afterMigration.contentEquals(legacyBytes))

        store.saveSession(emptyList(), migrated.host, legacyText, migrated.sessionId, false,
            SessionStore.HistoryState(emptyList(), hasEverCaptured = true, activeHistoryId = null))
        val deliberatelyDeleted = store.loadSession()
        assertTrue(deliberatelyDeleted.history.isEmpty())
        assertEquals(legacyText, deliberatelyDeleted.resultText)
        assertTrue(deliberatelyDeleted.hasEverCaptured)
        assertTrue("Loading an empty but present history must not resurrect legacy text.",
            store.loadSession().history.isEmpty())
    }

    @Test fun clearingPagesKeepsSavedTextHistoryAndFirstCaptureMarkerAcrossRestart() = runBlocking {
        val page = store.savePage(frame(COLOR_PAGE), emptyList())
        val entry = ScanHistoryEntry("history-kept", 1_700_000_001_000L, "Saved transcript")
        store.saveSession(listOf(page), null, entry.text, "clear-pages-session", false,
            SessionStore.HistoryState(listOf(entry), hasEverCaptured = true, activeHistoryId = entry.id))
        val vm = newViewModel(EmptyMirror(), SequencedRecognition(), autoConnect = false)

        assertTrue(vm.ui.value.hasEverCaptured)
        vm.requestClearPages()
        assertTrue(vm.ui.value.showDiscardDialog)
        vm.confirmClearPages()
        val cleared = awaitUi(vm) { it.pages.isEmpty() && !it.isSavingCapture }
        assertEquals("Saved transcript", cleared.resultText)
        assertEquals(listOf(entry), cleared.history)
        assertEquals(entry.id, cleared.activeHistoryId)
        assertTrue(cleared.hasEverCaptured)
        assertFalse(File(page.path).exists())

        val restored = recreate(vm, EmptyMirror(), SequencedRecognition())
        assertTrue("First-capture/sample guidance state must survive clear and relaunch.",
            restored.ui.value.hasEverCaptured)
        assertTrue(restored.ui.value.pages.isEmpty())
        assertEquals("Saved transcript", restored.ui.value.resultText)
        assertEquals(listOf(entry), restored.ui.value.history)
        assertEquals(entry.id, restored.ui.value.activeHistoryId)
        val durable = store.loadSession()
        assertTrue(durable.hasEverCaptured)
        assertTrue(durable.pages.isEmpty())
        assertEquals("Saved transcript", durable.resultText)
        assertEquals(listOf(entry), durable.history)
    }

    @Test fun completedSampleExperienceMarkerSurvivesClearAndRelaunch(): Unit = runBlocking {
        val mirror = RepeatingMirror()
        val vm = newViewModel(mirror, SequencedRecognition(), autoConnect = true)
        assertFalse(vm.ui.value.hasEverCaptured)

        // MainActivity calls this only after the isolated sample screen reports a saved capture.
        vm.markCaptureExperience()
        val marked = awaitUi(vm) { it.hasEverCaptured }
        assertTrue(store.loadSession().hasEverCaptured)
        assertTrue(marked.pages.isEmpty())

        awaitUi(vm) { it.canSnap }
        vm.snap()
        awaitUi(vm) { it.pages.size == 1 && !it.isSavingCapture }
        vm.requestClearPages()
        vm.confirmClearPages()
        val cleared = awaitUi(vm) { it.pages.isEmpty() && !it.isSavingCapture }
        assertTrue(cleared.hasEverCaptured)
        val restored = recreate(vm, EmptyMirror(), SequencedRecognition())
        assertTrue("Clearing captures must not re-enable the first-run sample CTA after relaunch.",
            restored.ui.value.hasEverCaptured)
        assertTrue(restored.ui.value.pages.isEmpty())
        assertTrue(store.loadSession().hasEverCaptured)
        assertTrue(store.loadSession().pages.isEmpty())
    }

    @Test fun malformedHistoryFailsClosedAndExplicitRecoveryArchivesOriginalMetadata() {
        val sessionFile = File(root, "session.json")
        sessionFile.parentFile?.mkdirs()
        val brokenBytes = JSONObject()
            .put("version", 2)
            .put("host", "")
            .put("resultText", "Protected malformed transcript")
            .put("sessionId", "broken-session")
            .put("recognitionRunning", false)
            .put("pages", JSONArray())
            .put("pendingDeleteFiles", JSONArray())
            .put("history", JSONArray().put(JSONObject().put("id", "missing-text")))
            .put("hasEverCaptured", true)
            .put("activeHistoryId", "")
            .toString().toByteArray(Charsets.UTF_8)
        sessionFile.writeBytes(brokenBytes)

        val broken = store.loadSession()
        assertTrue(broken.storageError.orEmpty().isNotBlank())
        assertArrayEquals(brokenBytes, sessionFile.readBytes())
        val writeFailure = runCatching {
            store.saveSession(emptyList(), null, "must not replace", "bad-write", false,
                SessionStore.HistoryState(emptyList(), hasEverCaptured = true, activeHistoryId = null))
        }.exceptionOrNull()
        assertTrue("Normal persistence must fail closed on malformed history.", writeFailure != null)
        assertArrayEquals(brokenBytes, sessionFile.readBytes())

        store.resetSavedSession(null, "recovered-session")
        val archive = root.listFiles().orEmpty().firstOrNull { it.name.startsWith("session-recovery-") }
        assertTrue("Explicit recovery should retain the original unreadable metadata in an archive.", archive?.isFile == true)
        assertArrayEquals(brokenBytes, checkNotNull(archive).readBytes())
        val recovered = store.loadSession()
        assertTrue(recovered.storageError.orEmpty().isBlank())
        assertTrue(recovered.pages.isEmpty())
        assertTrue(recovered.history.isEmpty())
        assertTrue(recovered.hasEverCaptured)
    }

    private fun newViewModel(mirror: MirrorSource, recognition: SequencedRecognition,
        autoConnect: Boolean): AppViewModel = track(AppViewModel(application(), mirror, recognition, store,
        autoConnect = autoConnect, resumeKnownMirror = false))

    private fun recreate(old: AppViewModel, mirror: MirrorSource, recognition: SequencedRecognition): AppViewModel {
        old.pauseMirror()
        instrumentation.runOnMainSync { viewModelStore.clear() }
        return newViewModel(mirror, recognition, autoConnect = false)
    }

    private fun track(vm: AppViewModel): AppViewModel {
        instrumentation.runOnMainSync { viewModelStore.put("history-vm-${vmIndex++}", vm) }
        ownedViewModels += vm
        return vm
    }

    private suspend fun awaitUi(vm: AppViewModel, predicate: (AppUiState) -> Boolean): AppUiState =
        withTimeout(8_000) { vm.ui.first(predicate) }

    private suspend fun awaitSaved(vm: AppViewModel, predicate: (SessionStore.SavedSession) -> Boolean) {
        withTimeout(5_000) {
            while (!predicate(store.loadSession())) delay(20)
        }
    }

    private fun application(): Application = context.applicationContext as Application

    private fun frame(color: Int): MirrorFrame {
        val bitmap = Bitmap.createBitmap(4, 5, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val bytes = ByteArrayOutputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            bitmap.recycle()
            output.toByteArray()
        }
        return MirrorFrame(bytes, "image/png", 4, 5, System.currentTimeMillis())
    }

    private class RepeatingMirror : MirrorSource {
        private val bytes = createFrameBytes()
        override suspend fun discover(manualHost: String?, cachedHost: String?) = listOf("history-fixture")
        override fun frames(host: String): Flow<MirrorFrame> = flow {
            while (kotlin.coroutines.coroutineContext.isActive) {
                emit(MirrorFrame(bytes, "image/png", 4, 5, System.currentTimeMillis()))
                delay(120)
            }
        }

        private fun createFrameBytes(): ByteArray {
            val bitmap = Bitmap.createBitmap(4, 5, Bitmap.Config.ARGB_8888).apply { eraseColor(COLOR_PAGE) }
            return ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                bitmap.recycle()
                output.toByteArray()
            }
        }
    }

    private class EmptyMirror : MirrorSource {
        override suspend fun discover(manualHost: String?, cachedHost: String?) = emptyList<String>()
        override fun frames(host: String): Flow<MirrorFrame> = flow { }
    }

    private class SequencedRecognition : RecognitionSource {
        val calls = AtomicInteger()
        @Volatile var respond: suspend (Int) -> String = { "Synthetic transcript $it" }
        override fun hasApiKey() = true
        override fun setApiKey(value: String) = Unit
        override fun subscriptionStatus() = "Fixture account"
        override fun isChatGptConnected() = false
        override suspend fun beginChatGptSignIn(openBrowser: (android.net.Uri) -> Unit) = Unit
        override fun cancelSignIn() = Unit
        override suspend fun disconnectChatGpt() = Unit
        override suspend fun listModels(provider: String) = emptyList<ModelChoice>()
        override suspend fun recognize(pages: List<CapturedPage>, settings: ScanSettings,
            onDelta: (String) -> Unit): String {
            val attempt = calls.incrementAndGet()
            return respond(attempt)
        }
    }

    companion object {
        private const val COLOR_PAGE = 0xff395a73.toInt()
    }
}
