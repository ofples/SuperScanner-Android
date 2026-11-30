package tools.supernote.scan

import android.app.Application
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tools.supernote.scan.network.MirrorClient
import tools.supernote.scan.network.isPrivateIpv4

/** Synthetic recovery tests; the optional socket case binds only to this emulator's private Wi-Fi address. */
@RunWith(AndroidJUnit4::class)
class AutomaticMirrorRecoveryInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var directoryName: String
    private lateinit var root: java.io.File
    private lateinit var store: SessionStore
    private val ownedViewModels = mutableListOf<AppViewModel>()
    private val viewModelStore = ViewModelStore()
    private var viewModelSequence = 0

    @Before fun setUp() {
        assumeTrue("Automatic mirror regressions run only on an Android emulator.",
            android.os.Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
                android.os.Build.HARDWARE.contains("goldfish", ignoreCase = true))
        directoryName = "scan-mirror-recovery-${UUID.randomUUID()}"
        root = java.io.File(context.filesDir, directoryName)
        store = SessionStore(context, directoryName)
    }

    @After fun tearDown() {
        instrumentation.runOnMainSync {
            ownedViewModels.forEach(AppViewModel::pauseMirror)
            viewModelStore.clear()
        }
        root.deleteRecursively()
    }

    @Test fun foregroundSearchRetriesWhenNoHostIsFoundAndKeepsExistingSession(): Unit = runBlocking {
        val cachedHost = "192.168.1.73"
        val manualHost = "192.168.1.74"
        val savedPage = seedSavedPage("saved transcript", cachedHost, manualHost)
        val retry = RetryGate()
        val mirror = ScriptedMirrorSource { attempt ->
            if (attempt == 1) emptyList() else listOf("192.168.1.75")
        }
        val vm = newViewModel(mirror, retry, autoConnect = false, resumeKnownMirror = true)

        // MainActivity calls this on its first foreground onStart, even with no cached host.
        vm.resumeMirror()
        assertTrue("A first foreground search should use the remembered manual and cached host arguments.",
            withTimeoutOrNull(2_000) { mirror.discoveryStarted.receive() } != null)
        val requestedDelay = retry.nextRequest()
        assertTrue("The retry should be delayed, not a tight discovery loop.", requestedDelay > 0)
        assertEquals(1, mirror.discoveryCount.get())
        assertEquals(DiscoveryArgs(manualHost, cachedHost), mirror.arguments.first())
        assertFalse(vm.ui.value.isConnected)
        assertEquals(listOf(savedPage.id), vm.ui.value.pages.map(CapturedPage::id))
        assertEquals("saved transcript", vm.ui.value.resultText)

        retry.releaseNext()
        awaitCondition { mirror.discoveryCount.get() == 2 }
        val stream = mirror.nextStream()
        assertEquals("192.168.1.75", stream.host)
        stream.send(frame(COLOR_FIRST))
        awaitUi(vm) { it.isConnected && it.canSnap && it.livePreview != null }

        vm.snap()
        val captured = awaitUi(vm) { it.pages.size == 2 && !it.isSavingCapture }
        assertEquals(listOf(savedPage.id), captured.pages.take(1).map(CapturedPage::id))
        assertEquals("saved transcript", captured.resultText)
        val durable = SessionStore(context, directoryName).loadSession()
        assertEquals(captured.pages.map(CapturedPage::id), durable.pages.map(CapturedPage::id))
        assertEquals("saved transcript", durable.resultText)

        // A repeated identical frame is ordinary stream traffic, not a reason to restart discovery or recapture.
        stream.send(frame(COLOR_FIRST))
        delay(120)
        assertEquals(2, mirror.discoveryCount.get())
        assertEquals(2, vm.ui.value.pages.size)
        assertEquals("saved transcript", vm.ui.value.resultText)
    }

    @Test fun mirrorStreamErrorAutomaticallyRediscoversAndAcceptsFreshFrameOnly(): Unit = runBlocking {
        val savedPage = seedSavedPage("previous result", cachedHost = null, manualHost = "")
        val retry = RetryGate()
        val mirror = ScriptedMirrorSource { listOf("192.168.1.80") }
        val vm = newViewModel(mirror, retry, autoConnect = true, resumeKnownMirror = false)

        val oldStream = mirror.nextStream()
        oldStream.send(frame(COLOR_FIRST))
        awaitUi(vm) { it.canSnap && it.livePreview != null }
        oldStream.fail(IOException("synthetic stream EOF"))
        retry.nextRequest()
        awaitUi(vm) { !it.isConnected && !it.canSnap && it.livePreview == null }

        retry.releaseNext()
        awaitCondition { mirror.discoveryCount.get() == 2 }
        val recovered = mirror.nextStream()
        assertEquals("192.168.1.80", recovered.host)
        assertFalse("The previous stream must not leave a snap-ready frame after reconnect.", vm.ui.value.canSnap)
        assertFalse("Canceled stream cannot push a late frame into the new connection.", oldStream.trySend(frame(COLOR_STALE)))

        recovered.send(frame(COLOR_SECOND))
        val ready = awaitUi(vm) { it.canSnap && it.livePreview != null }
        assertEquals(COLOR_SECOND, ready.livePreview!!.getPixel(0, 0))
        vm.snap()
        val captured = awaitUi(vm) { it.pages.size == 2 && !it.isSavingCapture }
        assertEquals(savedPage.id, captured.pages.first().id)
        assertEquals("previous result", captured.resultText)
        assertEquals(2, SessionStore(context, directoryName).loadSession().pages.size)
        assertEquals("previous result", SessionStore(context, directoryName).loadSession().resultText)
    }

    @Test fun pauseCancelsPendingRetryAndRepeatedResumeStartsOneSearch(): Unit = runBlocking {
        val retry = RetryGate()
        val mirror = ScriptedMirrorSource { attempt ->
            if (attempt == 1) throw IOException("synthetic discovery error")
            listOf("192.168.1.81")
        }
        val vm = newViewModel(mirror, retry, autoConnect = false, resumeKnownMirror = true)
        vm.resumeMirror()
        retry.nextRequest()
        assertEquals(1, mirror.discoveryCount.get())

        vm.pauseMirror()
        awaitCondition { retry.cancelledCount.get() == 1 }
        delay(100)
        assertEquals("A paused screen must not continue discovery retries.", 1, mirror.discoveryCount.get())
        assertFalse(retry.hasWaitingRetry())

        vm.resumeMirror()
        vm.resumeMirror()
        vm.resumeMirror()
        awaitCondition { mirror.discoveryCount.get() == 2 }
        val stream = mirror.nextStream()
        assertEquals("192.168.1.81", stream.host)
        vm.resumeMirror()
        vm.resumeMirror()
        delay(120)
        assertEquals("Repeated foreground callbacks must not open parallel discovery attempts.", 2,
            mirror.discoveryCount.get())
        stream.send(frame(COLOR_FIRST))
        awaitUi(vm) { it.canSnap }
    }

    @Test fun discoveryIOExceptionAndChildTimeoutBothRetryBeforeHostAppears(): Unit = runBlocking {
        val retry = RetryGate()
        val mirror = ScriptedMirrorSource { attempt ->
            when (attempt) {
                1 -> throw IOException("synthetic discovery failure")
                2 -> withTimeout(1) {
                    delay(25)
                    emptyList()
                }
                else -> listOf("192.168.1.79")
            }
        }
        val vm = newViewModel(mirror, retry, autoConnect = false, resumeKnownMirror = true)
        vm.resumeMirror()

        assertEquals(3_000L, retry.nextRequest())
        assertEquals(1, mirror.discoveryCount.get())
        retry.releaseNext()

        awaitCondition { mirror.discoveryCount.get() == 2 }
        assertEquals(6_000L, retry.nextRequest())
        assertFalse("A timed-out discovery cannot leave an old live frame snap-ready.", vm.ui.value.canSnap)
        retry.releaseNext()

        awaitCondition { mirror.discoveryCount.get() == 3 }
        val stream = mirror.nextStream()
        assertEquals("192.168.1.79", stream.host)
        stream.send(frame(COLOR_SECOND))
        val connected = awaitUi(vm) { it.isConnected && it.canSnap && it.livePreview != null }
        assertEquals(COLOR_SECOND, connected.livePreview!!.getPixel(0, 0))
        assertEquals(3, mirror.discoveryCount.get())
        vm.pauseMirror()
    }

    @Test fun repeatedNoHostSearchesUseCappedBackoffInsteadOfPollingAggressively(): Unit = runBlocking {
        val retry = RetryGate()
        val mirror = ScriptedMirrorSource { emptyList() }
        val vm = newViewModel(mirror, retry, autoConnect = false, resumeKnownMirror = true)
        vm.resumeMirror()

        val expected = listOf(3_000L, 6_000L, 10_000L, 10_000L, 10_000L)
        expected.forEachIndexed { index, expectedDelay ->
            assertEquals(expectedDelay, retry.nextRequest())
            assertEquals(index + 1, mirror.discoveryCount.get())
            if (index < expected.lastIndex) retry.releaseNext()
        }
        vm.pauseMirror()
        awaitCondition { retry.cancelledCount.get() == 1 }
        assertEquals(expected.size, mirror.discoveryCount.get())
    }

    @Test fun savingManualAddressInForegroundRestartsDiscoveryWithNewSettings(): Unit = runBlocking {
        val retry = RetryGate()
        val mirror = ScriptedMirrorSource { listOf("192.168.1.100") }
        val vm = newViewModel(mirror, retry, autoConnect = true, resumeKnownMirror = false)
        val firstStream = mirror.nextStream()
        firstStream.send(frame(COLOR_FIRST))
        awaitUi(vm) { it.canSnap && it.isConnected }

        vm.openSettings()
        vm.updateSettingsDraft { it.copy(manualIp = "192.168.1.101") }
        vm.saveSettings()
        awaitUi(vm) { !it.isSavingSettings && it.screen == AppScreen.SCAN && it.settings.manualIp == "192.168.1.101" }
        awaitCondition { mirror.discoveryCount.get() == 2 }
        assertEquals(DiscoveryArgs("192.168.1.101", "192.168.1.100"), mirror.arguments.last())

        val restartedStream = mirror.nextStream()
        assertEquals("192.168.1.100", restartedStream.host)
        restartedStream.send(frame(COLOR_SECOND))
        awaitUi(vm) { it.canSnap && it.isConnected && it.livePreview != null }
        assertEquals(2, mirror.discoveryCount.get())
    }

    @Test fun canceledLateDiscoveryCannotReplaceNewForegroundConnection(): Unit = runBlocking {
        val late = AtomicReference<Continuation<List<String>>?>(null)
        val mirror = ScriptedMirrorSource { attempt ->
            if (attempt == 1) suspendCoroutine { continuation -> late.set(continuation) }
            else listOf("192.168.1.82")
        }
        val retry = RetryGate()
        val vm = newViewModel(mirror, retry, autoConnect = true, resumeKnownMirror = true)
        awaitCondition { mirror.discoveryCount.get() == 1 && late.get() != null }

        vm.pauseMirror()
        vm.resumeMirror()
        val currentStream = mirror.nextStream()
        assertEquals("192.168.1.82", currentStream.host)
        currentStream.send(frame(COLOR_SECOND))
        val currentState = awaitUi(vm) { it.canSnap && it.livePreview != null }
        assertEquals(COLOR_SECOND, currentState.livePreview!!.getPixel(0, 0))

        // Deliberately resume a non-cooperative synthetic discovery after cancellation.
        late.get()!!.resume(listOf("192.168.1.83"))
        delay(150)
        assertEquals(2, mirror.discoveryCount.get())
        assertEquals("Live · 192.168.1.82", vm.ui.value.connectionMessage)
        assertTrue(vm.ui.value.canSnap)
        assertEquals(COLOR_SECOND, vm.ui.value.livePreview!!.getPixel(0, 0))
        assertTrue("The late result must not create another stream session.", mirror.streams.tryReceive().isFailure)
    }

    @Test fun multiDeviceChooserDoesNotStormAndExplicitReconnectCanSelectHost(): Unit = runBlocking {
        val retry = RetryGate()
        val mirror = ScriptedMirrorSource { listOf("192.168.1.90", "192.168.1.91") }
        val vm = newViewModel(mirror, retry, autoConnect = true, resumeKnownMirror = false)
        awaitUi(vm) { it.showDeviceChooser && it.discoveredHosts.size == 2 }
        delay(150)
        assertEquals(1, mirror.discoveryCount.get())
        assertFalse("A chooser is not itself an auto-retry condition.", retry.hasWaitingRetry())

        vm.dismissDeviceChooser()
        delay(100)
        assertEquals(1, mirror.discoveryCount.get())
        assertFalse(vm.ui.value.showDeviceChooser)
        assertEquals(listOf("192.168.1.90", "192.168.1.91"), vm.ui.value.discoveredHosts)

        vm.showDeviceChooser()
        awaitUi(vm) { it.showDeviceChooser }
        assertEquals("Reopening the cached chooser should not rediscover or prompt repeatedly.", 1,
            mirror.discoveryCount.get())
        vm.chooseDiscoveredHost("192.168.1.91")
        val selected = mirror.nextStream()
        assertEquals("192.168.1.91", selected.host)
        selected.send(frame(COLOR_FIRST))
        awaitUi(vm) { it.canSnap && it.isConnected }
        delay(100)
        assertEquals(1, mirror.discoveryCount.get())
    }

    @Test fun productionMirrorClientReconnectsAfterRealLoopbackMjpegEof(): Unit = runBlocking {
        val localIp = wifiIpv4() ?: run {
            assumeTrue("Owned emulator has no private Wi-Fi route for the loopback mirror fixture.", false)
            error("unreachable")
        }
        store.saveSettings(ScanSettings(manualIp = localIp))
        val savedPage = seedSavedPage("network fixture result", cachedHost = null, manualHost = localIp)
        val retry = RetryGate()
        val vm = track(AppViewModel(application(), RealMirrorSource(MirrorClient(context)), FakeRecognition(), store,
            autoConnect = false, resumeKnownMirror = true, waitBeforeMirrorRetry = retry::wait))
        val image1 = png(COLOR_FIRST)
        val image2 = png(COLOR_SECOND)
        val probeBody = multipartImage(image1)
        val probe2Body = multipartImage(image2)
        val firstStreamBody = multipartImage(image1)
        val secondStreamBody = multipartImage(image2)
        val accepts = AtomicInteger()
        val streamClosedByClient = AtomicInteger()

        ServerSocket(MirrorClient.MIRROR_PORT, 4, InetAddress.getByName(localIp)).use { server ->
            server.soTimeout = 10_000
            val serverJob = async(Dispatchers.IO) {
                repeat(4) { index ->
                    server.accept().use { socket ->
                        accepts.incrementAndGet()
                        socket.soTimeout = 15_000
                        readRequest(socket)
                        when (index) {
                            0 -> writeResponse(socket, probeBody)
                            1 -> writeStreamResponse(socket, firstStreamBody)
                            2 -> writeResponse(socket, probe2Body)
                            else -> {
                                writeStreamResponse(socket, secondStreamBody)
                                val closedByClient = try {
                                    socket.getInputStream().read() == -1
                                } catch (_: Exception) {
                                    false
                                }
                                streamClosedByClient.set(if (closedByClient) 1 else 0)
                            }
                        }
                    }
                }
            }

            try {
                vm.resumeMirror()
                val firstReady = awaitUi(vm) { it.canSnap && it.livePreview != null }
                assertEquals(COLOR_FIRST, firstReady.livePreview!!.getPixel(0, 0))
                retry.nextRequest()
                retry.releaseNext()
                val recovered = awaitUi(vm) { it.canSnap && it.livePreview != null &&
                    it.livePreview.getPixel(0, 0) == COLOR_SECOND }
                assertTrue(recovered.isConnected)
                assertEquals("network fixture result", recovered.resultText)
                assertEquals(listOf(savedPage.id), recovered.pages.map(CapturedPage::id))
                vm.snap()
                val saved = awaitUi(vm) { it.pages.size == 2 && !it.isSavingCapture }
                assertEquals("network fixture result", saved.resultText)
                vm.pauseMirror()
                awaitCondition { streamClosedByClient.get() == 1 }
                assertEquals("Expected discovery probe + stream, then discovery probe + stream.", 4, accepts.get())
                serverJob.await()
            } finally {
                vm.pauseMirror()
                server.close()
                serverJob.cancel()
            }
        }
    }

    private fun seedSavedPage(text: String, cachedHost: String?, manualHost: String): CapturedPage {
        val settings = store.loadSettings().copy(manualIp = manualHost)
        store.saveSettings(settings)
        val page = store.savePage(frame(COLOR_SAVED), emptyList())
        store.saveSession(listOf(page), cachedHost, text, "recovery-session-${UUID.randomUUID()}", false)
        return page
    }

    private fun newViewModel(
        mirror: MirrorSource,
        retry: RetryGate,
        autoConnect: Boolean,
        resumeKnownMirror: Boolean,
    ): AppViewModel = track(AppViewModel(application(), mirror, FakeRecognition(), store,
        autoConnect = autoConnect, resumeKnownMirror = resumeKnownMirror,
        waitBeforeMirrorRetry = retry::wait))

    private fun track(vm: AppViewModel): AppViewModel {
        val key = "mirror-recovery-${viewModelSequence++}"
        instrumentation.runOnMainSync { viewModelStore.put(key, vm) }
        ownedViewModels += vm
        return vm
    }

    private suspend fun awaitUi(vm: AppViewModel, predicate: (AppUiState) -> Boolean): AppUiState =
        withTimeout(8_000) { vm.ui.first(predicate) }

    private suspend fun awaitCondition(predicate: () -> Boolean) {
        withTimeout(5_000) { while (!predicate()) delay(10) }
    }

    private fun application(): Application = context.applicationContext as Application

    private fun frame(color: Int): MirrorFrame = MirrorFrame(png(color), "image/png", IMAGE_WIDTH, IMAGE_HEIGHT,
        System.currentTimeMillis())

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(3, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            bitmap.recycle()
            output.toByteArray()
        }
    }

    private fun multipartImage(image: ByteArray): ByteArray =
        ("--frame\r\nContent-Type: image/png\r\nContent-Length: ${image.size}\r\n\r\n").toByteArray(Charsets.US_ASCII) +
            image + "\r\n--frame--\r\n".toByteArray(Charsets.US_ASCII)

    private fun writeResponse(socket: Socket, body: ByteArray) {
        socket.getOutputStream().apply {
            write(("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n" +
                "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
            write(body)
            flush()
        }
    }

    private fun writeStreamResponse(socket: Socket, body: ByteArray) {
        socket.getOutputStream().apply {
            write(("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n" +
                "Connection: keep-alive\r\n\r\n").toByteArray(Charsets.US_ASCII))
            write(body)
            flush()
        }
    }

    private fun readRequest(socket: Socket) {
        val buffer = ByteArrayOutputStream()
        var matched = 0
        val ending = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (buffer.size() < 8 * 1024) {
            val value = socket.getInputStream().read()
            if (value < 0) error("Mirror client closed before request headers.")
            buffer.write(value)
            matched = if (value.toByte() == ending[matched]) matched + 1
                else if (value.toByte() == ending[0]) 1 else 0
            if (matched == ending.size) {
                assertTrue(buffer.toString(Charsets.US_ASCII.name()).startsWith("GET ${MirrorClient.MIRROR_PATH} HTTP/1.1"))
                return
            }
        }
        error("Mirror client request headers exceeded the fixture limit.")
    }

    private fun wifiIpv4(): String? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        return connectivity.allNetworks.firstNotNullOfOrNull { network ->
            val capabilities = connectivity.getNetworkCapabilities(network) ?: return@firstNotNullOfOrNull null
            if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@firstNotNullOfOrNull null
            connectivity.getLinkProperties(network)?.linkAddresses
                ?.mapNotNull { it.address as? Inet4Address }
                ?.firstOrNull { isPrivateIpv4(it.hostAddress.orEmpty()) }
                ?.hostAddress
        }
    }

    private data class DiscoveryArgs(val manualHost: String?, val cachedHost: String?)

    private class ScriptedMirrorSource(
        private val onDiscover: suspend (Int) -> List<String>,
    ) : MirrorSource {
        val discoveryCount = AtomicInteger()
        val discoveryStarted = Channel<Unit>(Channel.UNLIMITED)
        val arguments = ConcurrentLinkedQueue<DiscoveryArgs>()
        val streams = Channel<StreamSession>(Channel.UNLIMITED)

        override suspend fun discover(manualHost: String?, cachedHost: String?): List<String> {
            val attempt = discoveryCount.incrementAndGet()
            arguments += DiscoveryArgs(manualHost, cachedHost)
            discoveryStarted.send(Unit)
            return onDiscover(attempt)
        }

        override fun frames(host: String): Flow<MirrorFrame> = flow {
            val stream = StreamSession(host)
            streams.send(stream)
            try {
                stream.frames.consumeAsFlow().collect { emit(it) }
            } finally {
                stream.frames.cancel()
            }
        }

        suspend fun nextStream(): StreamSession = withTimeout(5_000) { streams.receive() }
    }

    private class StreamSession(val host: String) {
        val frames = Channel<MirrorFrame>(Channel.UNLIMITED)
        suspend fun send(frame: MirrorFrame) { frames.send(frame) }
        fun trySend(frame: MirrorFrame): Boolean = frames.trySend(frame).isSuccess
        fun fail(error: Throwable) { frames.close(error) }
    }

    private class RetryGate {
        private val requests = Channel<Long>(Channel.UNLIMITED)
        private val permissions = Channel<Unit>(Channel.UNLIMITED)
        val cancelledCount = AtomicInteger()

        suspend fun wait(delayMillis: Long) {
            requests.send(delayMillis)
            try {
                permissions.receive()
            } catch (cancelled: CancellationException) {
                cancelledCount.incrementAndGet()
                throw cancelled
            }
        }

        suspend fun nextRequest(): Long = withTimeout(5_000) { requests.receive() }
        suspend fun releaseNext() { permissions.send(Unit) }
        fun hasWaitingRetry(): Boolean = requests.tryReceive().isSuccess
    }

    private class FakeRecognition : RecognitionSource {
        override fun hasApiKey() = false
        override fun setApiKey(value: String) = Unit
        override fun subscriptionStatus() = "Not connected"
        override fun isChatGptConnected() = false
        override suspend fun beginChatGptSignIn(openBrowser: (android.net.Uri) -> Unit) = Unit
        override fun cancelSignIn() = Unit
        override suspend fun disconnectChatGpt() = Unit
        override suspend fun listModels(provider: String) = emptyList<ModelChoice>()
        override suspend fun recognize(pages: List<CapturedPage>, settings: ScanSettings,
            onDelta: (String) -> Unit) = error("Recovery tests must not call recognition.")
    }

    companion object {
        private const val IMAGE_WIDTH = 3
        private const val IMAGE_HEIGHT = 4
        private const val COLOR_FIRST = 0xff336699.toInt()
        private const val COLOR_SECOND = 0xff247a55.toInt()
        private const val COLOR_SAVED = 0xff775533.toInt()
        private const val COLOR_STALE = 0xffaa2244.toInt()
    }
}
