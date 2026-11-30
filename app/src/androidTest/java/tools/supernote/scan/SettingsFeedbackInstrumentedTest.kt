package tools.supernote.scan

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic routing and draft-preservation checks for the compact Settings screen. */
@RunWith(AndroidJUnit4::class)
class SettingsFeedbackInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var directoryName: String
    private lateinit var root: File
    private lateinit var store: SessionStore
    private lateinit var original: ScanSettings
    private lateinit var recognition: FakeRecognition
    private lateinit var vm: AppViewModel

    @Before fun setUp() {
        assumeTrue("Settings UI fixtures run only on an Android emulator.",
            Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
                Build.HARDWARE.contains("goldfish", ignoreCase = true))
        directoryName = "scan-settings-feedback-${UUID.randomUUID()}"
        root = File(context.filesDir, directoryName)
        store = SessionStore(context, directoryName)
        original = ScanSettings(
            glossary = "PRIVATE_SYNTHETIC_GLOSSARY_SENTINEL\n" + "ā".repeat(42_780),
            instructions = "PRIVATE_SYNTHETIC_GUIDANCE_SENTINEL\nKeep the supplied terminology.",
        )
        store.saveSettings(original)
        recognition = FakeRecognition()
        vm = AppViewModel(context.applicationContext as Application, EmptyMirror(), recognition, store,
            autoConnect = false, resumeKnownMirror = false)
        vm.openSettings()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            compose.activity.viewModelStore.put("settings-feedback-test-vm", vm)
        }
        compose.setContent { ScannerApp(vm) }
    }

    @After fun tearDown() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            compose.activity.viewModelStore.clear()
        }
        root.deleteRecursively()
    }

    @Test fun longEditorsStayCollapsedEditPreservesDraftCancelDiscardsAndSavePersistsExactText() {
        val sentinel = "PRIVATE_SYNTHETIC_GLOSSARY_SENTINEL"
        compose.onNodeWithTag("edit_glossary").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText(sentinel, substring = true).assertCountEquals(0)
        compose.onNodeWithContentDescription("Editable recognition prompt").assertDoesNotExist()
        compose.onNodeWithContentDescription("Additional recognition guidance").assertDoesNotExist()

        compose.onNodeWithTag("edit_glossary").performClick()
        val glossaryEditor = compose.onNodeWithContentDescription("Optional glossary")
        compose.waitUntil(5_000) { editorIntersectsViewport(glossaryEditor) }
        assertTrue("Expanding the glossary should reveal an editable portion without opening the keyboard.",
            editorIntersectsViewport(glossaryEditor))
        glossaryEditor.performScrollTo().assertIsDisplayed()
        glossaryEditor.assertTextContains(sentinel, substring = true)
        assertTrue("The collapsed glossary draft changed before editing.",
            original.glossary == vm.ui.value.settingsDraft.glossary)

        vm.updateSettingsDraft { it.copy(glossary = "PRIVATE_CANCELLED_GLOSSARY_SENTINEL") }
        compose.onNodeWithTag("cancel_settings").performScrollTo().performClick()
        compose.waitUntil(5_000) { vm.ui.value.screen == AppScreen.SCAN }
        assertTrue("Cancel should leave the original glossary unchanged.",
            original.glossary == vm.ui.value.settingsDraft.glossary)

        vm.openSettings()
        compose.waitUntil(5_000) { vm.ui.value.screen == AppScreen.SETTINGS }
        vm.updateSettingsDraft { it.copy(glossary = "PRIVATE_SAVED_GLOSSARY_SENTINEL\nनमः") }
        compose.onNodeWithTag("save_settings").performScrollTo().performClick()
        compose.waitUntil(8_000) { vm.ui.value.screen == AppScreen.SCAN && !vm.ui.value.isSavingSettings }
        val saved = SessionStore(context, directoryName).loadSettings()
        assertTrue("The edited glossary did not persist exactly.",
            "PRIVATE_SAVED_GLOSSARY_SENTINEL\nनमः" == saved.glossary)
        assertTrue("The unchanged guidance draft did not persist exactly.",
            "PRIVATE_SYNTHETIC_GUIDANCE_SENTINEL\nKeep the supplied terminology." == saved.instructions)
    }

    @Test fun signInAndModelFailuresScrollTheirOwnFeedbackIntoView() {
        vm.updateSettingsDraft { it.copy(provider = "chatgpt") }
        compose.onNodeWithTag("settings_connection_section").performScrollTo()
        vm.signInToChatGpt()
        waitForVisibleFeedback("settings_feedback_chatgpt", SettingsFeedbackTarget.CHATGPT)

        vm.updateSettingsDraft { it.copy(provider = "api") }
        compose.onNodeWithTag("settings_connection_section").performScrollTo()
        vm.loadModels()
        waitForVisibleFeedback("settings_feedback_model", SettingsFeedbackTarget.MODEL)
    }

    @Test fun saveValidationExpandsAndScrollsGlossaryAndGuidanceErrorsWithoutOpeningIme() {
        compose.onNodeWithTag("settings_connection_section").performScrollTo()
        val oversizedGlossary = "PRIVATE_OVERSIZED_GLOSSARY" + "ā".repeat(MAX_GLOSSARY_CHARS)
        vm.updateSettingsDraft { it.copy(glossary = oversizedGlossary) }
        vm.saveSettings()
        waitForVisibleFeedback("settings_feedback_glossary", SettingsFeedbackTarget.GLOSSARY)
        compose.onNodeWithContentDescription("Optional glossary").assertExists()
        assertImeHidden()

        val oversizedGuidance = "PRIVATE_OVERSIZED_GUIDANCE" + "x".repeat(MAX_ADDITIONAL_GUIDANCE_CHARS)
        vm.updateSettingsDraft { it.copy(glossary = "valid glossary", instructions = oversizedGuidance) }
        vm.saveSettings()
        waitForVisibleFeedback("settings_feedback_guidance", SettingsFeedbackTarget.GUIDANCE)
        compose.onNodeWithContentDescription("Additional recognition guidance").assertExists()
        assertImeHidden()
    }

    @Test fun invalidApiKeyErrorReturnsBesideItsFieldAfterSave() {
        compose.onNodeWithTag("settings_connection_section").performScrollTo()
        vm.updateApiKeyDraft("not-a-valid-key")
        vm.saveSettings()
        waitForVisibleFeedback("settings_feedback_api_key", SettingsFeedbackTarget.API_KEY)
        assertImeHidden()
    }

    @Test fun boundedAccountModelMenuUpdatesDraftAndKeepsCustomModelEditable() {
        recognition.modelChoicesToReturn = listOf(ModelChoice("fixture-vision-model", "Synthetic vision"))
        vm.loadModels()
        compose.waitUntil(5_000) { vm.ui.value.modelChoices.size == 1 && !vm.ui.value.isLoadingModels }
        val loadModels = compose.onNodeWithTag("load_models").performScrollTo()
        val chooseModel = compose.onNodeWithTag("choose_model").performScrollTo()
        val loadBounds = loadModels.fetchSemanticsNode().boundsInRoot
        val chooseBounds = chooseModel.fetchSemanticsNode().boundsInRoot
        val viewport = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("The model actions are clipped by the Settings viewport.",
            loadBounds.left >= viewport.left && loadBounds.right <= viewport.right &&
                chooseBounds.left >= viewport.left && chooseBounds.right <= viewport.right)
        assertTrue("The model action buttons overlap or wrap into separate rows.",
            loadBounds.right <= chooseBounds.left && kotlin.math.abs(loadBounds.center.y - chooseBounds.center.y) < 24f)
        saveSyntheticSettingsScreenshot()
        compose.onNodeWithTag("choose_model").performScrollTo().performClick()
        val choice = compose.onNodeWithText("Synthetic vision")
        choice.assertIsDisplayed()
        compose.onNodeWithText("Synthetic vision · fixture-vision-model").assertDoesNotExist()
        choice.performClick()
        assertTrue("Choosing an account model did not update the editable model draft.",
            vm.ui.value.settingsDraft.model == "fixture-vision-model")
        compose.onNodeWithContentDescription("Model ID").performScrollTo().performTextClearance()
        compose.onNodeWithContentDescription("Model ID").performTextInput("custom-fixture-model")
        compose.waitUntil(3_000) { vm.ui.value.settingsDraft.model == "custom-fixture-model" }
        assertTrue("The custom model ID is no longer editable.",
            vm.ui.value.settingsDraft.model == "custom-fixture-model")
    }

    private fun waitForVisibleFeedback(tag: String, target: SettingsFeedbackTarget) {
        compose.waitUntil(5_000) {
            vm.ui.value.settingsErrorTarget == target && runCatching {
                compose.onNodeWithTag(tag).assertIsDisplayed()
            }.isSuccess
        }
    }

    private fun editorIntersectsViewport(editor: androidx.compose.ui.test.SemanticsNodeInteraction): Boolean =
        runCatching {
            val viewport = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val bounds = editor.fetchSemanticsNode().boundsInRoot
            bounds.top < viewport.bottom && bounds.bottom > viewport.top
        }.getOrDefault(false)

    private fun saveSyntheticSettingsScreenshot() {
        val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val output = File(context.cacheDir, "synthetic-settings-model-row.png")
        output.outputStream().use { stream ->
            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, stream))
        }
        screenshot.recycle()
    }

    private fun assertImeHidden() {
        val visible = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
            ?.isVisible(WindowInsetsCompat.Type.ime()) ?: false
        assertFalse("Validation should not open the keyboard automatically.", visible)
    }

    private class EmptyMirror : MirrorSource {
        override suspend fun discover(manualHost: String?, cachedHost: String?) = emptyList<String>()
        override fun frames(host: String): Flow<MirrorFrame> = emptyFlow()
    }

    private class FakeRecognition : RecognitionSource {
        var modelChoicesToReturn: List<ModelChoice>? = null
        override fun hasApiKey() = false
        override fun setApiKey(value: String) = Unit
        override fun subscriptionStatus() = "Not connected"
        override fun isChatGptConnected() = false
        override suspend fun beginChatGptSignIn(openBrowser: (Uri) -> Unit) {
            throw IllegalStateException("Synthetic sign-in failure")
        }
        override fun cancelSignIn() = Unit
        override suspend fun disconnectChatGpt() = Unit
        override suspend fun listModels(provider: String): List<ModelChoice> {
            return modelChoicesToReturn ?: throw IllegalStateException("Synthetic model load failure")
        }
        override suspend fun recognize(pages: List<CapturedPage>, settings: ScanSettings, onDelta: (String) -> Unit) = ""
    }
}
