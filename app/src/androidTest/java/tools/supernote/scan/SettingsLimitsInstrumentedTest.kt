package tools.supernote.scan

import android.app.Application
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsLimitsInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var directoryName: String
    private lateinit var root: File
    private lateinit var store: SessionStore
    private lateinit var originalSettings: ScanSettings
    private lateinit var settingsBytesBefore: ByteArray
    private lateinit var recognition: FakeRecognitionSource
    private val viewModelStore = ViewModelStore()
    private lateinit var vm: AppViewModel

    @Before fun setUp() {
        assumeTrue("Settings storage fixtures run only on an Android emulator.",
            Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
                Build.HARDWARE.contains("goldfish", ignoreCase = true))
        directoryName = "scan-settings-limit-${UUID.randomUUID()}"
        root = File(context.filesDir, directoryName)
        store = SessionStore(context, directoryName)
        originalSettings = ScanSettings(model = "gpt-6-luna", glossary = "saved glossary", instructions = "saved guidance")
        store.saveSettings(originalSettings)
        settingsBytesBefore = File(root, "settings.json").readBytes()
        recognition = FakeRecognitionSource()
        vm = AppViewModel(context.applicationContext as Application, FakeMirrorSource(), recognition, store,
            autoConnect = false)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModelStore.put("settings-limit-view-model", vm)
        }
        vm.openSettings()
    }

    @After fun tearDown() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { viewModelStore.clear() }
        root.deleteRecursively()
    }

    @Test fun oversizedGlossaryAndGuidanceRemainInDraftAndDoNotWriteSettingsOrKey() {
        val oversizedGlossary = "ā".repeat(MAX_GLOSSARY_CHARS + 1)
        vm.updateSettingsDraft { it.copy(glossary = oversizedGlossary) }
        vm.updateApiKeyDraft("sk-synthetic-not-a-real-key")
        vm.saveSettings()

        val glossaryRejected = vm.ui.value
        assertTrue(glossaryRejected.settingsError.contains("$MAX_GLOSSARY_CHARS characters"))
        assertTrue(glossaryRejected.settingsError.contains("Nothing was truncated"))
        assertEquals(oversizedGlossary, glossaryRejected.settingsDraft.glossary)
        assertFalse(glossaryRejected.isSavingSettings)
        assertNoSettingsOrKeyChange()

        val oversizedGuidance = "guidance".repeat(MAX_ADDITIONAL_GUIDANCE_CHARS / 8 + 1)
        val exactOversizedGuidance = oversizedGuidance.take(MAX_ADDITIONAL_GUIDANCE_CHARS + 1)
        vm.updateSettingsDraft { it.copy(glossary = "valid", instructions = exactOversizedGuidance) }
        vm.saveSettings()

        val guidanceRejected = vm.ui.value
        assertTrue(guidanceRejected.settingsError.contains("$MAX_ADDITIONAL_GUIDANCE_CHARS characters"))
        assertTrue(guidanceRejected.settingsError.contains("Nothing was truncated"))
        assertEquals(exactOversizedGuidance, guidanceRejected.settingsDraft.instructions)
        assertFalse(guidanceRejected.isSavingSettings)
        assertNoSettingsOrKeyChange()
    }

    private fun assertNoSettingsOrKeyChange() {
        assertArrayEquals(settingsBytesBefore, File(root, "settings.json").readBytes())
        assertEquals(originalSettings, SessionStore(context, directoryName).loadSettings())
        assertEquals(0, recognition.setApiKeyCalls)
    }

    private class FakeMirrorSource : MirrorSource {
        override suspend fun discover(manualHost: String?, cachedHost: String?): List<String> = emptyList()
        override fun frames(host: String): Flow<MirrorFrame> = emptyFlow()
    }

    private class FakeRecognitionSource : RecognitionSource {
        var setApiKeyCalls = 0
        override fun hasApiKey() = false
        override fun setApiKey(value: String) { setApiKeyCalls++ }
        override fun subscriptionStatus() = "Not connected"
        override fun isChatGptConnected() = false
        override suspend fun beginChatGptSignIn(openBrowser: (Uri) -> Unit) = Unit
        override fun cancelSignIn() = Unit
        override suspend fun disconnectChatGpt() = Unit
        override suspend fun listModels(provider: String) = emptyList<ModelChoice>()
        override suspend fun recognize(pages: List<CapturedPage>, settings: ScanSettings, onDelta: (String) -> Unit) = ""
    }
}
