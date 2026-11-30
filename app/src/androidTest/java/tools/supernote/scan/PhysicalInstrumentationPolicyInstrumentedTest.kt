package tools.supernote.scan

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the physical-device guard using fabricated arguments; this test is AVD-only. */
class PhysicalInstrumentationPolicyInstrumentedTest {
    @Test
    fun physicalRunsFailClosedUnlessOneExactApprovedMethodAndOptInAreProvided() {
        val missingSelector = mapOf(ALLOW to "true", RESTORE to "true")
        assertRejected(missingSelector)
        assertRejected(mapOf(ALLOW to "true", "class" to "tools.supernote.scan.*", RESTORE to "true"))
        assertRejected(mapOf(ALLOW to "true", "class" to "$RESTORE_METHOD,tools.supernote.scan.MainActivitySmokeTest" , RESTORE to "true"))
        assertRejected(mapOf(ALLOW to "true", "package" to "tools.supernote.scan", RESTORE to "true"))
        assertRejected(mapOf("class" to RESTORE_METHOD, RESTORE to "true"))
        assertRejected(mapOf(ALLOW to "true", "class" to RESTORE_METHOD, RESTORE to "false"))
        assertRejected(mapOf(ALLOW to "true", "class" to "$RESTORE_METHOD#extra", RESTORE to "true"))
        assertRejected(mapOf(ALLOW to "true", "class" to RESTORE_METHOD, RESTORE to "true", "unknown" to "value"))
        assertRejected(mapOf(ALLOW to "true", "class" to METADATA_METHOD, RESTORE to "true"))
    }

    @Test
    fun exactApprovedMethodsAndEmulatorSuitesAreAllowed() {
        assertAllowed(mapOf(ALLOW to "true", "class" to RESTORE_METHOD, RESTORE to "true"))
        assertAllowed(mapOf(ALLOW to "true", "class" to METADATA_METHOD, METADATA to "true"))
        assertAllowed(mapOf(ALLOW to "true", "class" to TOKEN_METHOD, TOKEN to "true"))
        assertTrue(PhysicalInstrumentationPolicy.decide(isEmulator = true, arguments = emptyMap()).allowed)
        assertTrue(PhysicalInstrumentationPolicy.decide(
            isEmulator = true,
            arguments = mapOf("package" to "tools.supernote.scan"),
        ).allowed)
    }

    private fun assertRejected(arguments: Map<String, String?>) {
        assertFalse(PhysicalInstrumentationPolicy.decide(isEmulator = false, arguments = arguments).allowed)
    }

    private fun assertAllowed(arguments: Map<String, String?>) {
        assertTrue(PhysicalInstrumentationPolicy.decide(isEmulator = false, arguments = arguments).allowed)
    }

    private companion object {
        const val ALLOW = "superscannerAllowPhysicalInstrumentation"
        const val RESTORE = "superscannerRestoreReferenceSettings"
        const val METADATA = "superscannerPublicAuthProbe"
        const val TOKEN = "superscannerPublicTokenProbe"
        const val RESTORE_METHOD = "tools.supernote.scan.RestoreReferenceSettingsInstrumentedTest#restorePromptAndGlossaryThroughAppSettingsPersistence"
        const val METADATA_METHOD = "tools.supernote.scan.AuthEndpointProbeInstrumentedTest#publicMetadataStatusOnPhoneRoute"
        const val TOKEN_METHOD = "tools.supernote.scan.AuthEndpointProbeInstrumentedTest#invalidGrantPostStatusOnPhoneRoute"
    }
}
