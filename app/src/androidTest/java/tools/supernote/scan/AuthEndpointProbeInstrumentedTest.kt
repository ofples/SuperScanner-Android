package tools.supernote.scan

import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URI

/** One explicitly opted-in, phone-only probe of public OpenID metadata over the app's HTTP transport. */
@RunWith(AndroidJUnit4::class)
class AuthEndpointProbeInstrumentedTest {
    @Test
    fun publicMetadataStatusOnPhoneRoute() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Opt in only for the coordinated public metadata probe.",
            arguments.getString("superscannerPublicAuthProbe") == "true")
        assumeTrue("This probe must run on the Pixel phone, never an emulator.",
            Build.MODEL.contains("Pixel", ignoreCase = true) &&
                !Build.HARDWARE.contains("ranchu", ignoreCase = true) &&
                !Build.HARDWARE.contains("goldfish", ignoreCase = true))

        val transport = OkHttpRecognitionTransport()
        val issuer = SignInProtocol.ISSUER
        val discovery = requestSafely(transport, "$issuer/.well-known/openid-configuration")
        val discoveryJson = discovery.body?.takeIf { discovery.status == 200 }
            ?.let { body -> runCatching { JSONObject(body) }.getOrNull() }
        val issuerMatches = discoveryJson?.optString("issuer") == issuer
        val discoveredJwksUri = discoveryJson?.optString("jwks_uri")
            ?.takeIf { issuerMatches && it.isNotBlank() && isTrustedIssuerMetadataUri(it) }
        val jwksSource = if (discoveredJwksUri != null) "discovery" else "known_public_endpoint"
        val jwksUri = discoveredJwksUri ?: "$issuer/.well-known/jwks.json"
        val jwks = requestSafely(transport, jwksUri)
        val jwksJson = jwks.body?.takeIf { jwks.status == 200 }
            ?.let { body -> runCatching { JSONObject(body) }.getOrNull() }
        val keyCount = jwksJson?.optJSONArray("keys")?.length()

        val report = buildString {
            append("AUTH_PUBLIC_METADATA_PROBE ")
            append("discovery_status=").append(discovery.status ?: "none").append(' ')
            append("discovery_error=").append(discovery.exceptionClass ?: "none").append(' ')
            append("discovery_json=").append(discoveryJson != null).append(' ')
            append("issuer_matches=").append(issuerMatches).append(' ')
            append("jwks_source=").append(jwksSource).append(' ')
            append("jwks_status=").append(jwks.status ?: "none").append(' ')
            append("jwks_error=").append(jwks.exceptionClass ?: "none").append(' ')
            append("jwks_json=").append(jwksJson != null).append(' ')
            append("jwks_key_count=").append(keyCount ?: "none")
        }
        Log.i("AuthEndpointProbe", report)
        instrumentation.sendStatus(0, Bundle().apply { putString("auth_public_metadata", report) })
    }

    @Test
    fun invalidGrantPostStatusOnPhoneRoute() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Opt in only for the coordinated invalid-grant transport probe.",
            arguments.getString("superscannerPublicTokenProbe") == "true")
        assumeTrue("This probe must run on the Pixel phone, never an emulator.",
            Build.MODEL.contains("Pixel", ignoreCase = true) &&
                !Build.HARDWARE.contains("ranchu", ignoreCase = true) &&
                !Build.HARDWARE.contains("goldfish", ignoreCase = true))

        // This deliberately invalid public grant contains no account, client, authorization-code,
        // PKCE, or credential material. The response body is discarded without inspection.
        val report = try {
            val reply = withTimeout(50_000) {
                OkHttpRecognitionTransport().request(
                    SignInProtocol.TOKEN,
                    "POST",
                    mapOf("Content-Type" to "application/x-www-form-urlencoded"),
                    "grant_type=superscanner_invalid_diagnostic",
                )
            }
            "status=${reply.status} cause_classes=none"
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            val categories = generateSequence(error as Throwable?) { it.cause }
                .take(6)
                .map { it.javaClass.simpleName.replace(Regex("[^A-Za-z0-9_]"), "").take(64) }
                .joinToString(",")
            "status=none cause_classes=${categories.ifBlank { "UnknownException" }}"
        }
        val safeReport = "AUTH_PUBLIC_TOKEN_PROBE $report"
        Log.i("AuthEndpointProbe", safeReport)
        instrumentation.sendStatus(0, Bundle().apply { putString("auth_public_token_probe", safeReport) })
    }

    private suspend fun requestSafely(transport: RecognitionTransport, url: String): SafeReply = try {
        val reply = withTimeout(50_000) { transport.request(url, "GET") }
        SafeReply(status = reply.status, body = reply.body)
    } catch (error: Throwable) {
        if (error is CancellationException) throw error
        SafeReply(exceptionClass = error.javaClass.simpleName.ifBlank { "UnknownException" })
    }

    private fun isTrustedIssuerMetadataUri(raw: String): Boolean = runCatching {
        val uri = URI(raw)
        uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("auth.openai.com", ignoreCase = true) &&
            uri.port in setOf(-1, 443) &&
            uri.userInfo == null && uri.query == null && uri.fragment == null &&
            uri.path.startsWith("/")
    }.getOrDefault(false)

    private data class SafeReply(
        val status: Int? = null,
        val body: String? = null,
        val exceptionClass: String? = null,
    )
}
