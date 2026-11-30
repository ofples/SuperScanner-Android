package tools.supernote.scan

import android.os.Build
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/** Opt-in Settings restore from an app-private two-field JSON payload; never runs in broad suites. */
class RestoreReferenceSettingsInstrumentedTest {
    @Test
    fun restorePromptAndGlossaryThroughAppSettingsPersistence() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val referenceMode = args.getString("superscannerRestoreReferenceSettings") == "true"
        val syntheticMode = args.getString("superscannerRestoreSynthetic") == "true"
        assumeTrue("Opt in only for a coordinated settings restore.", referenceMode.xor(syntheticMode))
        val emulator = Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
            Build.HARDWARE.contains("goldfish", ignoreCase = true)
        if (syntheticMode) assumeTrue("Synthetic restore dry run only on emulator.", emulator)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        if (referenceMode) {
            assumeTrue("Reference restore only on the Pixel phone.",
                Build.MODEL.contains("Pixel", ignoreCase = true) && !emulator)
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            val installedVersion = if (Build.VERSION.SDK_INT >= 28) packageInfo.longVersionCode else packageInfo.versionCode.toLong()
            assumeTrue("Refusing to restore reference fields into an app older than version code 16.", installedVersion >= 16)
        }
        val payloadFile = File(context.filesDir, PAYLOAD_FILE_NAME)
        val syntheticPayload = syntheticMode
        if (syntheticPayload) {
            assumeTrue("Refusing to overwrite an existing app-private restore payload.", !payloadFile.exists())
            val payload = JSONObject()
                .put("prompt", "Synthetic prompt fixture: preserve punctuation; do not translate.")
                .put("glossary", syntheticLongGlossary())
            payloadFile.writeText(payload.toString(), Charsets.UTF_8)
        }
        assumeTrue("The app-private restore payload is missing or too large.",
            payloadFile.isFile && payloadFile.length() in 1..MAX_PAYLOAD_BYTES)

        val payload = runCatching { JSONObject(payloadFile.readText(Charsets.UTF_8)) }.getOrNull()
            ?: throw AssertionError("Restore payload could not be parsed.")
        assertEquals("Restore payload must contain exactly the authorized fields.",
            setOf("prompt", "glossary"), payload.keys().asSequence().toSet())
        val prompt = payload.getString("prompt")
        val glossary = payload.getString("glossary")
        assertTrue("Prompt length is outside the app limit.", prompt.isNotBlank() && prompt.length <= MAX_RECOGNITION_PROMPT_CHARS)
        assertTrue("Glossary length is outside the app limit.", glossary.length <= MAX_GLOSSARY_CHARS)

        val expectedSettings = AtomicReference<ScanSettings>()
        val originalSettings = AtomicReference<ScanSettings>()
        val viewModel = AtomicReference<AppViewModel>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val vm = ViewModelProvider(activity)[AppViewModel::class.java]
                vm.openSettings()
                val before = vm.ui.value.settings
                originalSettings.set(before)
                expectedSettings.set(before.copy(prompt = prompt, glossary = glossary))
                vm.updateSettingsDraft { it.copy(prompt = prompt, glossary = glossary) }
                viewModel.set(vm)
                vm.saveSettings()
            }
            val vm = checkNotNull(viewModel.get())
            val saved = withTimeout(30_000) {
                vm.ui.first { state ->
                    !state.isSavingSettings &&
                        (state.settingsMessage == "Settings saved." || state.settingsError.isNotBlank())
                }
            }
            assertTrue("Settings save reported an error.", saved.settingsError.isBlank())
            assertTrue("Settings changed beyond the authorized fields or failed to match them.",
                expectedSettings.get() == saved.settings)
            assertTrue("The saved prompt did not round-trip exactly.", prompt == saved.settings.prompt)
            assertTrue("The saved glossary did not round-trip exactly.", glossary == saved.settings.glossary)

            val persisted = SessionStore(context).loadSettings()
            assertTrue("The app-owned Settings store did not retain the authorized fields.",
                expectedSettings.get() == persisted)
            assertTrue("The persisted prompt did not round-trip exactly.", prompt == persisted.prompt)
            assertTrue("The persisted glossary did not round-trip exactly.", glossary == persisted.glossary)

            val evidence = "RESTORE_SETTINGS_RESULT mode=${if (syntheticMode) "synthetic" else "reference"} " +
                "prompt_chars=${prompt.length} glossary_chars=${glossary.length} " +
                "prompt_sha256=${sha256(prompt)} glossary_sha256=${sha256(glossary)} " +
                "fields_match=true"
            InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                putString("restore_settings_result", evidence)
            })
            if (syntheticPayload) {
                val original = originalSettings.get()
                vm.openSettings()
                vm.updateSettingsDraft { it.copy(prompt = original.prompt, glossary = original.glossary) }
                vm.saveSettings()
                val restored = awaitSettingsSave(vm)
                assertTrue("Could not restore the emulator's pre-test settings.", restored.settingsError.isBlank())
                assertTrue("The emulator's pre-test settings did not restore.", original == restored.settings)
                assertTrue("The pre-test settings file did not restore.",
                    original == SessionStore(context).loadSettings())
            }
            if (referenceMode || syntheticPayload) {
                assertTrue("Could not remove the test-owned synthetic restore payload.", payloadFile.delete())
            }
        }
    }

    private suspend fun awaitSettingsSave(vm: AppViewModel): AppUiState = withTimeout(30_000) {
        vm.ui.first { state ->
            !state.isSavingSettings &&
                (state.settingsMessage == "Settings saved." || state.settingsError.isNotBlank())
        }
    }

    private fun syntheticLongGlossary(): String = buildString {
        while (length < SYNTHETIC_GLOSSARY_CHARS) append("धर्म — सम्भावित रूप; \n")
        setLength(SYNTHETIC_GLOSSARY_CHARS)
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    companion object {
        private const val PAYLOAD_FILE_NAME = "reference-settings-restore.json"
        private const val MAX_PAYLOAD_BYTES = 200_000L
        private const val SYNTHETIC_GLOSSARY_CHARS = 42_806
    }
}
