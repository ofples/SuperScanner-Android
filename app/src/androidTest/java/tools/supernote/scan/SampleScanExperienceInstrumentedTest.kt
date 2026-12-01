package tools.supernote.scan

import android.graphics.Bitmap
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.pm.ActivityInfo
import android.view.accessibility.AccessibilityNodeInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.WindowInsets
import android.view.View
import android.animation.ValueAnimator
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.Intents.intended
import androidx.test.espresso.intent.Intents.intending
import androidx.test.espresso.intent.matcher.IntentMatchers.anyIntent
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.min
import org.junit.After
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Drives the real scanner UI only with the bundled fictitious sample pages and offline OCR. */
@RunWith(AndroidJUnit4::class)
class SampleScanExperienceInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<SampleScanActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = SessionStore(context, SessionStore.SAMPLE_DIRECTORY)
    private val syntheticGalleryUris = mutableListOf<Uri>()

    @Test
    fun committedThumbnailFlightUsesSavedBitmapWhenMotionIsEnabled() {
        val previousAnimatorScale = shell("settings get global animator_duration_scale").trim()
        try {
            shell("settings put global animator_duration_scale 1.0")
            compose.waitUntil(5_000) { ValueAnimator.areAnimatorsEnabled() }
            assertTrue("This focused visual regression must run with motion enabled.", ValueAnimator.areAnimatorsEnabled())
            compose.mainClock.autoAdvance = false

            compose.onNodeWithTag("snap_button").performClick()
            val deadline = SystemClock.uptimeMillis() + 10_000
            while (store.loadSession().pages.isEmpty() && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(20)
            }
            val page = store.loadSession().pages.singleOrNull()
                ?: error("The capture did not commit before the visual-flight check.")
            assertArrayEquals("The committed original must remain byte-for-byte unchanged.",
                SampleNotes.pages.first().image, File(page.path).readBytes())

            var flightVisible = false
            val flightDeadline = SystemClock.uptimeMillis() + 5_000
            while (!flightVisible && SystemClock.uptimeMillis() < flightDeadline) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                flightVisible = runCatching {
                    compose.onNodeWithTag("capture_flight_image").assertExists()
                }.isSuccess
                if (!flightVisible) SystemClock.sleep(16)
            }
            assertTrue("The committed thumbnail bitmap should briefly fly into the saved-page strip.", flightVisible)
            compose.mainClock.advanceTimeBy(120, ignoreFrameDuration = true)
            compose.waitForIdle()
            compose.onNodeWithTag("capture_flight_image").assertExists()
            captureEvidence("capture-flight-mid-motion")

            compose.mainClock.advanceTimeBy(220, ignoreFrameDuration = true)
            compose.waitForIdle()
            compose.onNodeWithTag("capture_flight_image").assertDoesNotExist()
            compose.onNodeWithTag("capture_feedback").assertContentDescriptionEquals("Page 1 saved.")
            compose.onNodeWithText("Page 1 captured.").assertDoesNotExist()
            assertEquals(1, store.loadSession().pages.size)
            assertArrayEquals(SampleNotes.pages.first().image, File(page.path).readBytes())
        } finally {
            compose.mainClock.autoAdvance = true
            if (previousAnimatorScale.isBlank() || previousAnimatorScale == "null") {
                shell("settings delete global animator_duration_scale")
            } else {
                shell("settings put global animator_duration_scale $previousAnimatorScale")
            }
        }
    }

    @Test
    fun reducedMotionKeepsCaptureFeedbackAndExactSavedImageWithoutFlight() {
        val previousAnimatorScale = shell("settings get global animator_duration_scale").trim()
        try {
            shell("settings put global animator_duration_scale 0")
            compose.waitUntil(5_000) { !ValueAnimator.areAnimatorsEnabled() }
            assertEquals("0", shell("settings get global animator_duration_scale").trim())
            compose.onNodeWithTag("snap_button").performClick()
            compose.waitUntil(15_000) { store.loadSession().pages.size == 1 }
            val page = store.loadSession().pages.single()
            assertArrayEquals(SampleNotes.pages.first().image, File(page.path).readBytes())
            compose.waitForIdle()
            compose.onNodeWithTag("capture_flight_image").assertDoesNotExist()
            compose.onNodeWithTag("capture_feedback").assertContentDescriptionEquals("Page 1 saved.")
        } finally {
            if (previousAnimatorScale.isBlank() || previousAnimatorScale == "null") {
                shell("settings delete global animator_duration_scale")
            } else {
                shell("settings put global animator_duration_scale $previousAnimatorScale")
            }
        }
    }

    @Test
    fun landscapeScanKeepsSnapNextAndTwoPageTrayVisible() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        try {
            compose.waitUntil(5_000) {
                val bounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
                bounds.width > bounds.height
            }
            compose.onNodeWithTag("snap_button").assertIsDisplayed().performClick()
            compose.waitUntil(15_000) { store.loadSession().pages.size == 1 }
            compose.onNodeWithTag("next_sample_page").assertIsDisplayed().assertIsEnabled().performClick()
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithTag("snap_button").assertIsEnabled() }.isSuccess
            }
            compose.onNodeWithTag("snap_button").assertIsDisplayed().performClick()
            compose.waitUntil(15_000) { store.loadSession().pages.size == 2 }
            compose.onNodeWithTag("page_thumbnail_row").assertIsDisplayed()
            compose.onNodeWithTag("recognize_button").assertIsDisplayed().assertIsEnabled()
            val viewport = compose.onRoot().fetchSemanticsNode().boundsInRoot
            assertTrue("The rendered Compose viewport must be landscape: $viewport", viewport.width > viewport.height)
            val preview = compose.onNodeWithContentDescription("Live Supernote screen preview")
                .fetchSemanticsNode().boundsInRoot
            val (width, height) = captureEvidence("sample-scan-landscape-two-pages")
            assertTrue("The landscape screenshot should be wide: ${width}x$height", width > height)
            assertTrue("The live preview should retain a usable landscape area: $preview", preview.height >= 80f)

            val firstPage = store.loadSession().pages.first()
            compose.onNodeWithTag("scan_thumbnail_${firstPage.id}").performTouchInput { click() }
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithTag("gallery_review_pager").assertExists() }.isSuccess
            }
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithContentDescription("Captured page image").assertIsDisplayed() }.isSuccess
            }
            val reviewImage = compose.onNodeWithTag("page_zoom_viewer")
                .fetchSemanticsNode().boundsInRoot
            android.util.Log.i("ScanLayoutEvidence", "Landscape review image bounds=$reviewImage")
            val screenBounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val aspectRatio = firstPage.width.toFloat() / firstPage.height.toFloat()
            val fittedImageHeight = min(reviewImage.height, reviewImage.width / aspectRatio)
            assertTrue("Landscape fitted photo height $fittedImageHeight should use at least half of $screenBounds; viewport=$reviewImage",
                fittedImageHeight >= screenBounds.height * 0.5f)
            val viewerSlot = compose.onNodeWithTag("gallery_review_pager").fetchSemanticsNode().boundsInRoot
            val actionBounds = listOf("save_page_to_gallery", "share_page_original", "delete_review_page", "review_recognize")
                .associateWith { compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot }
            android.util.Log.i("ScanLayoutEvidence", "Landscape root=$screenBounds viewer=$viewerSlot actions=$actionBounds")
            assertTrue("Landscape review actions should sit to the right of the page viewport: viewer=$viewerSlot actions=$actionBounds",
                actionBounds.values.all { it.left >= viewerSlot.right - 1f })
            assertTrue("Landscape review action bounds must fit inside the screen: screen=$screenBounds actions=$actionBounds",
                actionBounds.values.all { it.left >= screenBounds.left && it.right <= screenBounds.right })
            compose.onNodeWithTag("back_to_scan").assertIsDisplayed()
            compose.onNodeWithTag("save_page_to_gallery").assertIsDisplayed()
            compose.onNodeWithTag("share_page_original").assertIsDisplayed()
            compose.onNodeWithTag("delete_review_page").assertIsDisplayed()
            compose.onNodeWithTag("review_recognize").assertIsDisplayed()
            captureEvidence("sample-review-landscape")
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    @Test
    fun capturesPreviewsZoomsSharesSavesAndRecognizesOfflineSample() {
        compose.onNodeWithText("Offline sample").assertExists()
        compose.onNodeWithTag("exit_sample_scan").assertIsDisplayed()
        compose.onNodeWithText("No account or network needed.").assertExists()
        compose.onNodeWithContentDescription("Offline sample").assertExists()
        compose.onNodeWithTag("snap_button").assertExists()
        compose.onNodeWithContentDescription("Snap current page").assertExists()

        // Capture two original, reproducible handwritten-looking sample pages and verify the exact
        // encoded originals stored by the production ViewModel.
        compose.onNodeWithTag("snap_button").performClick()
        compose.waitUntil(15_000) { store.loadSession().pages.size == 1 }
        val first = store.loadSession().pages.single()
        assertArrayEquals(SampleNotes.pages[0].image, File(first.path).readBytes())
        compose.onNodeWithTag("scan_thumbnail_${first.id}").assertExists()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithTag("capture_feedback").assertContentDescriptionEquals("Page 1 saved.") }.isSuccess
        }

        // Wait out the short save confirmation, then request the next sample page. Snap only
        // after its frame is ready; the exact saved image bytes below verify the selected page.
        SystemClock.sleep(1_250)
        compose.waitForIdle()
        compose.onNodeWithTag("next_sample_page").assertExists()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithTag("next_sample_page").assertIsEnabled() }.isSuccess
        }
        compose.onNodeWithTag("next_sample_page").performClick()
        compose.waitForIdle()
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithTag("snap_button").assertIsEnabled() }.isSuccess
        }
        compose.onNodeWithTag("snap_button").assertIsEnabled()
        compose.onNodeWithTag("snap_button").performClick()
        compose.waitUntil(15_000) { store.loadSession().pages.size == 2 }
        val capturedPages = store.loadSession().pages
        assertArrayEquals(SampleNotes.pages[0].image, File(capturedPages[0].path).readBytes())
        assertArrayEquals(SampleNotes.pages[1].image, File(capturedPages[1].path).readBytes())
        capturedPages.forEach { compose.onNodeWithTag("scan_thumbnail_${it.id}").assertExists() }
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithTag("capture_feedback").assertContentDescriptionEquals("Page 2 saved.") }.isSuccess
        }
        compose.onNodeWithTag("page_thumbnail_row").assertExists()
        captureEvidence("sample-scan-two-pages")
        compose.onNodeWithTag("scan_thumbnail_${capturedPages[1].id}").performTouchInput { click() }
        compose.onNodeWithTag("gallery_review_pager").assertExists()
        compose.waitUntil(15_000) {
            runCatching { compose.onNodeWithTag("page_zoom_viewer").assertExists() }.isSuccess
        }
        compose.onNodeWithTag("page_zoom_viewer").assertExists()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithContentDescription("Captured page image").assertExists() }.isSuccess
        }
        compose.onNodeWithContentDescription("Captured page image").assertExists()
        compose.onNodeWithTag("preview_zoom_in").assertDoesNotExist()
        compose.onNodeWithTag("preview_zoom_out").assertDoesNotExist()
        compose.onNodeWithTag("preview_zoom_reset").assertDoesNotExist()
        assertEquals("Zoom 100 percent", zoomDescription())
        captureEvidence("sample-preview-fit")

        compose.onNodeWithTag("page_zoom_viewer").performTouchInput { doubleClick() }
        compose.waitUntil(5_000) { zoomDescription() == "Zoom 200 percent" }
        val beforePan = captureZoomableImage()
        try {
            compose.onNodeWithContentDescription("Captured page image")
                .performTouchInput { swipeRight() }
            compose.waitUntil(3_000) { captureZoomableImage().useBitmap { !beforePan.sameAs(it) } }
        } finally {
            beforePan.recycle()
        }
        compose.onNodeWithTag("review_page_count").assertContentDescriptionEquals("Page 2 of 2")
        assertEquals("Zoom 200 percent", zoomDescription())
        captureEvidence("sample-preview-zoomed")
        compose.onNodeWithTag("page_zoom_viewer").performTouchInput { doubleClick() }
        compose.waitUntil(5_000) { zoomDescription() == "Zoom 100 percent" }

        // At fit scale the same one-finger gesture is available to the pager.
        compose.onNodeWithTag("gallery_review_pager").performTouchInput { swipeRight() }
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithTag("review_page_count").assertContentDescriptionEquals("Page 1 of 2") }.isSuccess
        }

        // Immersive entry/exit uses actual photo taps and keeps the same selected page and zoom.
        compose.onNodeWithTag("page_zoom_viewer").performTouchInput { doubleClick() }
        compose.waitUntil(5_000) { zoomDescription() == "Zoom 200 percent" }
        compose.onNodeWithTag("review_page_count").assertContentDescriptionEquals("Page 1 of 2")
        compose.onNodeWithTag("page_zoom_viewer").performTouchInput { click() }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("gallery_fullscreen").assertExists() }.isSuccess }
        compose.onNodeWithTag("back_to_scan").assertDoesNotExist()
        compose.onNodeWithTag("review_recognize").assertDoesNotExist()
        compose.onNodeWithTag("save_page_to_gallery").assertDoesNotExist()
        compose.onNodeWithTag("share_page_original").assertDoesNotExist()
        compose.onNodeWithTag("delete_review_page").assertDoesNotExist()
        compose.onNodeWithTag("review_page_count").assertDoesNotExist()
        compose.waitUntil(5_000) {
            compose.activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.systemBars()) == false
        }
        val hintDeadline = SystemClock.uptimeMillis() + 2_000
        while (!systemAccessibilityTextExists("Viewing full screen") && SystemClock.uptimeMillis() < hintDeadline) {
            SystemClock.sleep(40)
        }
        if (systemAccessibilityTextExists("Viewing full screen")) {
            assertTrue("Dismiss Android's one-time immersive-mode hint.", clickSystemAccessibilityText("Got it"))
            val dismissedDeadline = SystemClock.uptimeMillis() + 3_000
            while (systemAccessibilityTextExists("Viewing full screen") && SystemClock.uptimeMillis() < dismissedDeadline) {
                SystemClock.sleep(40)
            }
            assertEquals("The Android immersive-mode hint should be gone before app controls are tested.",
                false, systemAccessibilityTextExists("Viewing full screen"))
        }
        captureEvidence("sample-preview-immersive")
        compose.onNodeWithTag("page_zoom_viewer").performTouchInput { click() }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("gallery_review_pager").assertExists() }.isSuccess }
        // On API 36, rootWindowInsets can retain the hidden snapshot after the bars are visibly
        // restored. Capture the rendered system bars and assert the app's review controls/state.
        captureEvidence("sample-preview-controls-restored")
        compose.onNodeWithTag("review_page_count").assertContentDescriptionEquals("Page 1 of 2")
        compose.onNodeWithTag("page_zoom_viewer").assertExists()
        assertEquals("Fullscreen tap exit preserves zoom on the same page.", "Zoom 200 percent", zoomDescription())
        compose.onNodeWithTag("page_zoom_viewer").performTouchInput { click() }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("gallery_fullscreen").assertExists() }.isSuccess }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            compose.activity.onBackPressedDispatcher.onBackPressed()
        }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("gallery_review_pager").assertExists() }.isSuccess }
        compose.onNodeWithTag("back_to_scan").assertExists()
        compose.onNodeWithTag("review_page_count").assertContentDescriptionEquals("Page 1 of 2")
        assertEquals("Back from fullscreen preserves zoom on the same page.", "Zoom 200 percent", zoomDescription())

        // Exercise the chooser without handing the synthetic image to another application/person.
        Intents.init()
        try {
            intending(anyIntent()).respondWith(android.app.Instrumentation.ActivityResult(
                android.app.Activity.RESULT_OK, android.content.Intent()))
            compose.onNodeWithTag("share_page_original").performClick()
            intended(hasAction(android.content.Intent.ACTION_CHOOSER))
        } finally {
            Intents.release()
        }

        compose.onNodeWithTag("save_page_to_gallery").performClick()
        compose.waitUntil(15_000) {
            runCatching { compose.onNodeWithText("Saved a copy to Pictures/SuperScanner.").assertExists() }.isSuccess
        }
        assertOwnSyntheticGalleryExport(capturedPages[0])
        captureEvidence("sample-preview-saved")

        compose.onNodeWithTag("back_to_scan").performClick()
        compose.onNodeWithTag("recognize_button").performClick()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithTag("review_recognize").assertExists() }.isSuccess }
        assertTrue("Opening the sample pager must not trigger offline recognition.", store.loadSession().pages.size == 2)
        compose.onNodeWithTag("review_recognize").performClick()
        val expectedText = SampleNotes.pages.joinToString("\n\n") { it.transcript }
        compose.waitUntil(20_000) { store.loadSession().pages.isEmpty() && store.loadSession().resultText == expectedText }
        compose.onNodeWithTag("recognition_result_text").assertExists()
        compose.onNodeWithContentDescription("Editable recognized text").assertExists()
        val displayedTranscript = compose.onNodeWithTag("recognition_result_text")
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertTrue(displayedTranscript.contains("A slower morning"))
        assertTrue(displayedTranscript.contains("The weekend list"))
        captureEvidence("sample-result-offline")

        compose.onNodeWithTag("back_to_scan").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithTag("snap_button").assertExists() }.isSuccess
        }
        assertEquals(expectedText, store.loadSession().resultText)
        assertTrue("Sample recognition must be persisted as one history entry.",
            store.loadSession().history.any { it.text == expectedText })

        compose.onNodeWithTag("snap_button").performClick()
        compose.waitUntil(15_000) { store.loadSession().pages.size == 1 }
        assertEquals(1, store.loadSession().pages.size)
        assertEquals(expectedText, store.loadSession().resultText)
        assertTrue("A later sample capture must not replace or duplicate its saved transcript.",
            store.loadSession().history.any { it.text == expectedText })
    }

    @After
    fun cleanOnlySampleArtifacts() {
        runCatching { compose.activity.finish() }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        syntheticGalleryUris.forEach { uri -> runCatching { context.contentResolver.delete(uri, null, null) } }
        runCatching {
            store.saveSession(emptyList(), null, "", UUID.randomUUID().toString(), recognitionRunning = false)
            store.clearSavedPages()
        }
    }

    private fun assertOwnSyntheticGalleryExport(page: CapturedPage) {
        val formatted = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(page.capturedAt))
        val cursor = context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.DATE_TAKEN),
            "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?",
            arrayOf("SupernoteScan_${formatted}_%.png"),
            null,
        ) ?: error("Could not inspect this uniquely timestamped synthetic Gallery export.")
        cursor.use {
            assertTrue("Expected this sample page to appear in Pictures/SuperScanner", it.moveToFirst())
            assertTrue(it.getString(it.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME))
                .startsWith("SupernoteScan_${formatted}_"))
            assertEquals("Pictures/SuperScanner/", it.getString(
                it.getColumnIndexOrThrow(MediaStore.Images.Media.RELATIVE_PATH)))
            syntheticGalleryUris += Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                it.getLong(it.getColumnIndexOrThrow(MediaStore.Images.Media._ID)).toString())
            assertTrue("The selected sample timestamp must identify one export", !it.moveToNext())
        }
    }

    private fun captureEvidence(name: String): Pair<Int, Int> {
        compose.waitForIdle()
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            ?: error("Could not capture synthetic sample screen: $name")
        val folder = File(context.filesDir, "synthetic-evidence").apply { mkdirs() }
        FileOutputStream(File(folder, "$name.png")).use { output ->
            assertTrue("Synthetic evidence screenshot should be written", image.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        val dimensions = image.width to image.height
        image.recycle()
        return dimensions
    }

    private fun shell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
    }

    private fun systemAccessibilityTextExists(expected: String): Boolean =
        findSystemAccessibilityNode(expected) != null

    private fun clickSystemAccessibilityText(expected: String): Boolean =
        findSystemAccessibilityNode(expected)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true

    private fun findSystemAccessibilityNode(expected: String): AccessibilityNodeInfo? {
        val automation = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS)
        val roots = buildList {
            automation.rootInActiveWindow?.let(::add)
            automation.windows.forEach { window -> window.root?.let(::add) }
        }
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.text?.toString() == expected || node.contentDescription?.toString() == expected) return node
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { child -> find(child)?.let { return it } }
            }
            return null
        }
        return roots.firstNotNullOfOrNull(::find)
    }

    private fun captureZoomableImage(): Bitmap {
        val nodeBounds = compose.onNodeWithContentDescription("Captured page image")
            .fetchSemanticsNode().boundsInRoot
        val content = compose.activity.findViewById<View>(android.R.id.content)
        val location = IntArray(2).also(content::getLocationOnScreen)
        val density = compose.activity.resources.displayMetrics.density
        val screen = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            ?: error("Could not inspect the synthetic page preview.")
        val left = (location[0] + nodeBounds.left * density).toInt().coerceIn(0, screen.width - 1)
        val top = (location[1] + nodeBounds.top * density).toInt().coerceIn(0, screen.height - 1)
        val right = (location[0] + nodeBounds.right * density).toInt().coerceIn(left + 1, screen.width)
        val bottom = (location[1] + nodeBounds.bottom * density).toInt().coerceIn(top + 1, screen.height)
        return try { Bitmap.createBitmap(screen, left, top, right - left, bottom - top) }
        finally { screen.recycle() }
    }

    private fun zoomDescription(): String = compose.onNodeWithTag("page_zoom_viewer")
        .fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private inline fun <T> Bitmap.useBitmap(block: (Bitmap) -> T): T = try { block(this) } finally { recycle() }

    companion object {
        @JvmStatic
        @BeforeClass
        fun resetOnlyBundledSampleSession() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val store = SessionStore(context, SessionStore.SAMPLE_DIRECTORY)
            store.saveSession(emptyList(), null, "", UUID.randomUUID().toString(), recognitionRunning = false)
            store.clearSavedPages()
        }
    }
}
