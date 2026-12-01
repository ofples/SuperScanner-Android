package tools.supernote.scan

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic UI checks for the 0.6.0 scanner, review, and recent-history interactions. */
@RunWith(AndroidJUnit4::class)
class ScanPresentationInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var directoryName: String
    private lateinit var root: File
    private lateinit var store: SessionStore
    private val viewModels = mutableListOf<AppViewModel>()
    private val viewModelStore = ViewModelStore()
    private var state: MutableState<AppViewModel>? = null
    private var contentSet = false

    @Before fun setUp() {
        assumeTrue("Presentation fixtures run only on an Android emulator.",
            android.os.Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
                android.os.Build.HARDWARE.contains("goldfish", ignoreCase = true))
        directoryName = "scan-presentation-${UUID.randomUUID()}"
        root = File(context.filesDir, directoryName)
        store = SessionStore(context, directoryName)
    }

    @After fun tearDown() {
        instrumentation.runOnMainSync {
            viewModels.forEach(AppViewModel::pauseMirror)
            viewModelStore.clear()
            compose.activity.viewModelStore.clear()
        }
        root.deleteRecursively()
    }

    @Test fun scanOverflowOpensSettingsAndHistoryActions() {
        val vm = launchVm()
        compose.onNodeWithTag("scan_overflow").assertExists().performClick()
        compose.onNodeWithTag("open_settings").assertExists().performClick()
        compose.waitUntil(5_000) { vm.ui.value.screen == AppScreen.SETTINGS }
        compose.onNodeWithText("Settings").assertExists()
        compose.onNodeWithTag("settings_back").assertExists().performClick()
        compose.waitUntil(5_000) { vm.ui.value.screen == AppScreen.SCAN }
        compose.onNodeWithTag("scan_overflow").performClick()
        compose.onNodeWithTag("history_button").assertExists().performClick()
        compose.onNodeWithTag("history_screen").assertExists()
        compose.onNodeWithText("No saved results yet.").assertExists()
    }

    @Test fun newScanIsFirstConditionalMenuActionAndUsesConfirmedBatchClear() {
        val page = savePage("pending new scan fixture")
        val vm = launchVm()
        compose.onNodeWithTag("scan_overflow").performClick()
        compose.onNodeWithTag("new_scan_menu").assertExists()
        compose.onNodeWithText("New scan").performClick()
        compose.onNodeWithText("Clear captured pages?").assertExists()
        assertEquals(listOf(page.id), vm.ui.value.pages.map { it.id })
        compose.onNodeWithText("Cancel").performClick()
        assertFalse(vm.ui.value.showDiscardDialog)
        assertEquals(listOf(page.id), vm.ui.value.pages.map { it.id })

        compose.onNodeWithTag("scan_overflow").performClick()
        compose.onNodeWithTag("new_scan_menu").performClick()
        compose.onNodeWithText("Clear pages").performClick()
        compose.waitUntil(5_000) { vm.ui.value.pages.isEmpty() }
        compose.onNodeWithTag("scan_overflow").performClick()
        compose.onNodeWithTag("new_scan_menu").assertDoesNotExist()
    }

    @Test fun historyExpandsAndRemovesOnlyEntryWhileCurrentTextAndPagesRemain() {
        val page = savePage("pending scan page")
        val older = ScanHistoryEntry("older-${UUID.randomUUID()}", 1_800_000_000_000L, "Older transcript\nsecond line")
        val active = ScanHistoryEntry("active-${UUID.randomUUID()}", 1_800_000_001_000L,
            "Current transcript\nfull current text", sourcePages = listOf(page))
        store.saveSession(listOf(page), null, active.text, "history-ui", false,
            SessionStore.HistoryState(listOf(older, active), true, active.id))
        val vm = launchVm()

        compose.onNodeWithTag("scan_overflow").performClick()
        compose.onNodeWithTag("history_button").performClick()
        compose.onNodeWithTag("history_open_${active.id}").performClick()
        compose.waitUntil(5_000) { vm.ui.value.screen == AppScreen.RESULT }
        compose.onNodeWithContentDescription("Back to history").assertExists()
        compose.onNodeWithTag("recognition_result_text").assertExists()
        compose.onNodeWithTag("recognize_retry").assertExists()
        compose.onNodeWithTag("rerecognition_hints").assertDoesNotExist()
        compose.onNodeWithTag("result_source_page_0").performClick()
        compose.waitUntil(5_000) { vm.ui.value.screen == AppScreen.PREVIEW }
        compose.onNodeWithTag("delete_review_page").assertDoesNotExist()
        compose.onNodeWithTag("review_recognize").assertDoesNotExist()
        compose.onNodeWithTag("back_to_scan").performClick()
        compose.waitUntil(5_000) { vm.ui.value.screen == AppScreen.RESULT }
        compose.onNodeWithTag("recognize_retry").performClick()
        compose.onNodeWithTag("rerecognition_hints").performTextInput("Use the supplied glossary.")
        compose.onNodeWithTag("submit_rerecognition").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("rerecognition_hints").assertDoesNotExist()
        compose.onNodeWithTag("edit_result_title").performClick()
        compose.onNodeWithTag("result_title_field").performTextClearance()
        compose.onNodeWithTag("result_title_field").performTextInput("Edited title")
        compose.onNodeWithTag("save_result_title").performClick()
        compose.onNodeWithText("Edited title").assertExists()
        compose.waitUntil(5_000) {
            store.loadSession().history.firstOrNull { it.id == active.id }?.title == "Edited title"
        }
        assertEquals("Edited title", store.loadSession().history.first { it.id == active.id }.title)
        compose.onNodeWithTag("back_to_scan").performClick()
        compose.waitUntil(5_000) { vm.ui.value.screen == AppScreen.HISTORY }
        saveSyntheticHistoryScreenshot()
        compose.onNodeWithTag("history_remove_${active.id}").performClick()
        compose.onNodeWithTag("confirm_history_remove").performClick()
        compose.waitUntil(5_000) { vm.ui.value.history.map { it.id } == listOf(older.id) }

        assertEquals(active.text, vm.ui.value.resultText)
        assertEquals(null, vm.ui.value.activeHistoryId)
        assertEquals(listOf(page.id), vm.ui.value.pages.map { it.id })
        compose.onNodeWithTag("history_open_${older.id}").performClick()
        compose.waitUntil(5_000) { vm.ui.value.screen == AppScreen.RESULT }
        compose.onNodeWithTag("recognition_result_text").assertExists()
        val durable = store.loadSession()
        assertEquals(active.text, durable.resultText)
        assertEquals(listOf(page.id), durable.pages.map(CapturedPage::id))
        assertEquals(listOf(older.id), durable.history.map(ScanHistoryEntry::id))
    }

    @Test fun firstCaptureKeepsPreviewAndFilmstripBoundsAndThumbnailCenterOpensReview() {
        val vm = launchVm(mirror = LiveMirror(frameBytes()), autoConnect = true)
        compose.waitUntil(8_000) { vm.ui.value.canSnap }
        val previewBefore = compose.onNodeWithContentDescription("Live Supernote screen preview")
            .fetchSemanticsNode().boundsInRoot
        val trayBefore = compose.onNodeWithTag("page_thumbnail_row").fetchSemanticsNode().boundsInRoot

        compose.onNodeWithTag("snap_button").performClick()
        compose.waitUntil(8_000) { vm.ui.value.pages.size == 1 && !vm.ui.value.isSavingCapture }
        val firstPage = vm.ui.value.pages.single()
        compose.waitUntil(8_000) { runCatching {
            compose.onNodeWithTag("scan_thumbnail_${firstPage.id}").assertExists()
        }.isSuccess }
        val previewAfter = compose.onNodeWithContentDescription("Live Supernote screen preview")
            .fetchSemanticsNode().boundsInRoot
        val trayAfter = compose.onNodeWithTag("page_thumbnail_row").fetchSemanticsNode().boundsInRoot
        assertEquals(previewBefore.top, previewAfter.top, 1f)
        assertEquals(previewBefore.height, previewAfter.height, 1f)
        assertEquals(trayBefore.top, trayAfter.top, 1f)
        assertEquals(trayBefore.height, trayAfter.height, 1f)
        assertTrue(vm.ui.value.hasEverCaptured)
        compose.onNodeWithTag("try_sample_scan").assertDoesNotExist()
        compose.onNodeWithText("Page 1 saved.").assertDoesNotExist()
        compose.onNodeWithText("Page 1").assertDoesNotExist()

        compose.onNodeWithTag("scan_thumbnail_${firstPage.id}").performTouchInput { click() }
        compose.waitUntil(5_000) { vm.ui.value.screen == AppScreen.PREVIEW }
        assertEquals(firstPage.id, vm.ui.value.selectedPreviewId)
        compose.onNodeWithTag("back_to_scan").performClick()
        compose.waitUntil(5_000) { vm.ui.value.screen == AppScreen.SCAN }
    }

    @Test fun sampleCaptureExperienceFlagHidesFirstUseCalloutAcrossRestart() {
        val vm = launchVm()
        compose.onNodeWithTag("try_sample_scan").assertExists()
        vm.markCaptureExperience()
        compose.waitUntil(5_000) { vm.ui.value.hasEverCaptured }
        compose.onNodeWithTag("try_sample_scan").assertDoesNotExist()
        assertTrue(vm.ui.value.pages.isEmpty())
        assertEquals("", vm.ui.value.resultText)
        assertTrue(store.loadSession().hasEverCaptured)

        vm.pauseMirror()
        val restored = launchVm()
        compose.waitUntil(5_000) { restored.ui.value.hasEverCaptured }
        compose.onNodeWithTag("try_sample_scan").assertDoesNotExist()
        assertTrue(restored.ui.value.pages.isEmpty())
        assertTrue(restored.ui.value.history.isEmpty())
    }

    private fun launchVm(mirror: MirrorSource = EmptyMirror(), autoConnect: Boolean = false): AppViewModel {
        val vm = AppViewModel(context.applicationContext as Application, mirror, NoRecognition(), store,
            autoConnect = autoConnect, resumeKnownMirror = false)
        viewModels += vm
        instrumentation.runOnMainSync {
            compose.activity.viewModelStore.put("scan-presentation-${viewModels.size}", vm)
        }
        val currentState = state ?: mutableStateOf(vm).also { state = it }
        currentState.value = vm
        if (!contentSet) {
            compose.setContent { ScannerApp(checkNotNull(state).value, openSample = {}) }
            contentSet = true
        }
        return vm
    }

    private fun savePage(text: String): CapturedPage {
        val bytes = frameBytes()
        val page = store.savePage(MirrorFrame(bytes, "image/png", 40, 60, System.currentTimeMillis()), emptyList())
        store.saveSession(listOf(page), null, text, "history-page-${UUID.randomUUID()}", false)
        return page
    }

    private fun frameBytes(): ByteArray {
        val bitmap = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff345c74.toInt()) }
        return ByteArrayOutputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            bitmap.recycle()
            output.toByteArray()
        }
    }

    private fun saveSyntheticHistoryScreenshot() {
        val screenshot = instrumentation.uiAutomation.takeScreenshot()
        val evidenceDirectory = File(context.filesDir, "synthetic-evidence")
        check(evidenceDirectory.isDirectory || evidenceDirectory.mkdirs())
        File(evidenceDirectory, "history-expanded.png").outputStream().use { output ->
            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        screenshot.recycle()
    }

    private class EmptyMirror : MirrorSource {
        override suspend fun discover(manualHost: String?, cachedHost: String?) = emptyList<String>()
        override fun frames(host: String): Flow<MirrorFrame> = flow { }
    }

    private class LiveMirror(private val bytes: ByteArray) : MirrorSource {
        override suspend fun discover(manualHost: String?, cachedHost: String?) = listOf("presentation-host")
        override fun frames(host: String): Flow<MirrorFrame> = flow {
            while (kotlin.coroutines.coroutineContext.isActive) {
                emit(MirrorFrame(bytes, "image/png", 40, 60, System.currentTimeMillis()))
                delay(100)
            }
        }
    }

    private class NoRecognition : RecognitionSource {
        override fun hasApiKey() = false
        override fun setApiKey(value: String) = Unit
        override fun subscriptionStatus() = ""
        override fun isChatGptConnected() = false
        override suspend fun beginChatGptSignIn(openBrowser: (Uri) -> Unit) = Unit
        override fun cancelSignIn() = Unit
        override suspend fun disconnectChatGpt() = Unit
        override suspend fun listModels(provider: String) = emptyList<ModelChoice>()
        override suspend fun recognize(pages: List<CapturedPage>, settings: ScanSettings,
            onDelta: (String) -> Unit): String = error("Recognition is not expected in this presentation test.")
    }
}
