package tools.supernote.scan

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Store-level checks for history text and the result/page retirement commit boundary. */
@RunWith(AndroidJUnit4::class)
class ScanHistoryStoreInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var directoryName: String
    private lateinit var root: File
    private lateinit var store: SessionStore

    @Before fun setUp() {
        assumeTrue("History store fixtures run only on an Android emulator.",
            android.os.Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
                android.os.Build.HARDWARE.contains("goldfish", ignoreCase = true))
        directoryName = "scan-history-store-test-${UUID.randomUUID()}"
        root = File(context.filesDir, directoryName)
        store = SessionStore(context, directoryName)
    }

    @After fun tearDown() {
        root.deleteRecursively()
    }

    @Test fun intentionalEmptyEditRoundTripsWithoutDroppingTheHistoryEntry() {
        val entry = ScanHistoryEntry("edited-entry", 1_800_000_000_000L, "")
        store.saveSession(emptyList(), null, "", "blank-edit-session", false,
            SessionStore.HistoryState(listOf(entry), hasEverCaptured = true, activeHistoryId = entry.id))

        val saved = SessionStore(context, directoryName).loadSession()

        assertEquals("", saved.resultText)
        assertEquals(listOf(entry), saved.history)
        assertEquals(entry.id, saved.activeHistoryId)
        assertTrue(saved.hasEverCaptured)
    }

    @Test fun committedRecognitionPersistsResultAndHistoryWhenOriginalCleanupIsBlocked() {
        val originalBytes = byteArrayOf(9, 4, 1, 7, 2, 8)
        val page = store.savePage(MirrorFrame(originalBytes, "image/png", 3, 2, 123L), emptyList())
        store.saveSession(listOf(page), "192.0.2.10", "previous result", "before-recognition", false)
        val pagePath = File(page.path)
        assertTrue(pagePath.delete())
        assertTrue(pagePath.mkdir())
        val blocker = File(pagePath, "fixture-only")
        blocker.writeBytes(originalBytes)

        val entry = ScanHistoryEntry("committed-entry", 1_800_000_000_100L, "new recognized result")
        val cleanupPending = store.saveSessionAndRetirePages(
            pages = emptyList(),
            host = "192.0.2.10",
            resultText = entry.text,
            sessionId = "after-recognition",
            recognitionRunning = false,
            retiredPages = listOf(page),
            historyState = SessionStore.HistoryState(listOf(entry), hasEverCaptured = true,
                activeHistoryId = entry.id),
        )

        assertTrue("The synthetic directory should leave cleanup pending.", cleanupPending)
        assertTrue("The synthetic original remains present while cleanup is blocked.", blocker.isFile)
        assertArrayEquals(originalBytes, blocker.readBytes())
        val durable = SessionStore(context, directoryName).loadSession()
        assertTrue(durable.pages.isEmpty())
        assertEquals(entry.text, durable.resultText)
        assertEquals(listOf(entry), durable.history)
        assertEquals(entry.id, durable.activeHistoryId)
        assertTrue(durable.hasEverCaptured)
    }

    @Test fun invalidTimestampRejectsRecognitionCommitBeforeChangingSessionOrRetiringOriginal() {
        val originalBytes = byteArrayOf(3, 1, 4, 1, 5, 9)
        val page = store.savePage(MirrorFrame(originalBytes, "image/png", 3, 2, 456L), emptyList())
        val prior = ScanHistoryEntry("prior-entry", 1_800_000_000_200L, "prior recognized result")
        store.saveSession(listOf(page), "192.0.2.11", prior.text, "prior-session", false,
            SessionStore.HistoryState(listOf(prior), hasEverCaptured = true, activeHistoryId = prior.id))
        val sessionFile = File(root, "session.json")
        val priorSessionBytes = sessionFile.readBytes()
        val invalid = ScanHistoryEntry("invalid-entry", -1L, "must not commit")

        val failure = runCatching {
            store.saveSessionAndRetirePages(
                pages = emptyList(),
                host = "192.0.2.11",
                resultText = invalid.text,
                sessionId = "rejected-session",
                recognitionRunning = false,
                retiredPages = listOf(page),
                historyState = SessionStore.HistoryState(listOf(invalid), hasEverCaptured = true,
                    activeHistoryId = invalid.id),
            )
        }

        assertTrue("A negative history timestamp must reject the write.", failure.isFailure)
        assertArrayEquals("A rejected recognition transaction must preserve session bytes.",
            priorSessionBytes, sessionFile.readBytes())
        assertArrayEquals("A rejected recognition transaction must preserve source image bytes.",
            originalBytes, File(page.path).readBytes())
        val retained = SessionStore(context, directoryName).loadSession()
        assertEquals("prior-session", retained.sessionId)
        assertEquals(prior.text, retained.resultText)
        assertEquals(listOf(prior), retained.history)
        assertEquals(listOf(page.id), retained.pages.map(CapturedPage::id))
    }
}
