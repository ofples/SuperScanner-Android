package tools.supernote.scan

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Local-only guard against OkHttp replaying one-use token form posts after Retry-After: 0. */
@RunWith(AndroidJUnit4::class)
class OkHttpTokenOneShotInstrumentedTest {
    @Test fun authorizationCodePostIsNotRetriedAfterZeroDelay503() = runBlocking {
        assertTokenPostIsNotRetried("grant_type=authorization_code&code=synthetic-code")
    }

    @Test fun refreshTokenPostIsNotRetriedAfterZeroDelay503() = runBlocking {
        assertTokenPostIsNotRetried("grant_type=refresh_token&refresh_token=synthetic-refresh")
    }

    private suspend fun assertTokenPostIsNotRetried(body: String) {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After", "0").setBody("synthetic fixture"))
        // A second successful response makes an accidental OkHttp follow-up visible.
        server.enqueue(MockResponse().setResponseCode(200).setBody("synthetic retry fixture"))
        server.start()
        try {
            val client = OkHttpClient.Builder()
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .followSslRedirects(false)
                .addInterceptor { chain ->
                    val original = chain.request()
                    val localUrl = server.url(original.url.encodedPath)
                    chain.proceed(original.newBuilder().url(localUrl).build())
                }
                .build()
            val transport = OkHttpRecognitionTransport(jsonClient = client)
            val reply = transport.request(
                SignInProtocol.TOKEN,
                "POST",
                mapOf("Content-Type" to "application/x-www-form-urlencoded"),
                body,
            )

            assertEquals("The original retryable status should be returned.", 503, reply.status)
            assertEquals("A one-use token POST must reach the local server exactly once.", 1, server.requestCount)
            assertEquals("POST", server.takeRequest().method)
        } finally {
            server.shutdown()
        }
    }
}
