package tools.supernote.scan

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.test.runner.AndroidJUnitRunner

/** Stops accidental broad instrumentation runs on personal phones before test discovery. */
class SafeAndroidJUnitRunner : AndroidJUnitRunner() {
    private var rejection: String? = null

    override fun onCreate(arguments: Bundle?) {
        val args = arguments.toStringMap()
        val decision = PhysicalInstrumentationPolicy.decide(isEmulator(), args)
        if (!decision.allowed) {
            rejection = decision.message
            Log.e(TAG, REJECTION_LOG)
            finish(Activity.RESULT_CANCELED, Bundle().apply {
                putString("shortMsg", REJECTION_MESSAGE)
                putString("stream", "$REJECTION_MESSAGE\n")
            })
            return
        }
        super.onCreate(arguments)
    }

    override fun onStart() {
        val message = rejection
        if (message == null) {
            super.onStart()
            return
        }

        // Do not call super: this instrumentation process must not discover or execute tests.
        finish(Activity.RESULT_CANCELED, Bundle().apply {
            putString("shortMsg", message)
            putString("stream", "$message\n")
        })
    }

    private fun isEmulator(): Boolean =
        Build.HARDWARE.equals("ranchu", ignoreCase = true) ||
            Build.HARDWARE.equals("goldfish", ignoreCase = true)

    private fun Bundle?.toStringMap(): Map<String, String?> {
        if (this == null) return emptyMap()
        return keySet().associateWith { key -> get(key) as? String }
    }

    private companion object {
        const val TAG = "SafeAndroidJUnitRunner"
        const val REJECTION_LOG = "Blocked physical-device instrumentation by safety policy."
        const val REJECTION_MESSAGE = "Physical-device instrumentation blocked by safety policy."
    }
}

/** Pure argument policy, kept separate so physical-device cases can be tested safely on an AVD. */
internal object PhysicalInstrumentationPolicy {
    private const val CLASS_KEY = "class"
    private const val ALLOW_KEY = "superscannerAllowPhysicalInstrumentation"
    private const val RESTORE_FLAG = "superscannerRestoreReferenceSettings"
    private const val METADATA_FLAG = "superscannerPublicAuthProbe"
    private const val TOKEN_FLAG = "superscannerPublicTokenProbe"

    private const val RESTORE_METHOD =
        "tools.supernote.scan.RestoreReferenceSettingsInstrumentedTest#restorePromptAndGlossaryThroughAppSettingsPersistence"
    private const val METADATA_METHOD =
        "tools.supernote.scan.AuthEndpointProbeInstrumentedTest#publicMetadataStatusOnPhoneRoute"
    private const val TOKEN_METHOD =
        "tools.supernote.scan.AuthEndpointProbeInstrumentedTest#invalidGrantPostStatusOnPhoneRoute"

    data class Decision(val allowed: Boolean, val message: String)

    fun decide(isEmulator: Boolean, arguments: Map<String, String?>): Decision {
        if (isEmulator) return Decision(true, "")

        fun deny() = Decision(false, "Physical-device instrumentation blocked by safety policy.")
        if (arguments.values.any { it == null }) return deny()
        val args = arguments.mapValues { it.value!! }
        if (args[ALLOW_KEY] != "true") return deny()

        val selector = args[CLASS_KEY] ?: return deny()
        val permitted = when (selector) {
            RESTORE_METHOD -> setOf(CLASS_KEY, ALLOW_KEY, RESTORE_FLAG).also {
                if (args[RESTORE_FLAG] != "true") return deny()
            }
            METADATA_METHOD -> setOf(CLASS_KEY, ALLOW_KEY, METADATA_FLAG).also {
                if (args[METADATA_FLAG] != "true") return deny()
            }
            TOKEN_METHOD -> setOf(CLASS_KEY, ALLOW_KEY, TOKEN_FLAG).also {
                if (args[TOKEN_FLAG] != "true") return deny()
            }
            else -> return deny()
        }
        if (args.keys != permitted) return deny()
        return Decision(true, "")
    }
}
