package tools.supernote.scan

import android.app.Application
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import java.io.File
import java.util.UUID
import tools.supernote.scan.network.MirrorClient

internal interface MirrorSource {
    suspend fun discover(manualHost: String? = null, cachedHost: String? = null): List<String>
    fun frames(host: String): kotlinx.coroutines.flow.Flow<MirrorFrame>
}

internal class RealMirrorSource(private val client: MirrorClient) : MirrorSource {
    override suspend fun discover(manualHost: String?, cachedHost: String?) = client.discover(manualHost, cachedHost)
    override fun frames(host: String) = client.frames(host)
}

internal interface RecognitionSource {
    fun hasApiKey(): Boolean
    fun setApiKey(value: String)
    fun subscriptionStatus(): String
    fun isChatGptConnected(): Boolean
    suspend fun beginChatGptSignIn(openBrowser: (Uri) -> Unit)
    fun setAppForeground(foreground: Boolean) {}
    fun cancelSignIn()
    suspend fun disconnectChatGpt()
    suspend fun listModels(provider: String): List<ModelChoice>
    suspend fun recognize(pages: List<CapturedPage>, settings: ScanSettings, onDelta: (String) -> Unit): String
    suspend fun generateTitle(transcript: String, provider: String): String? = null
}

internal class RealRecognitionSource(private val client: RecognitionClient) : RecognitionSource {
    override fun hasApiKey() = client.hasApiKey()
    override fun setApiKey(value: String) = client.setApiKey(value)
    override fun subscriptionStatus() = client.subscriptionStatus()
    override fun isChatGptConnected() = client.isChatGptConnected()
    override suspend fun beginChatGptSignIn(openBrowser: (Uri) -> Unit) = client.beginChatGptSignIn(openBrowser)
    override fun setAppForeground(foreground: Boolean) = client.setAppForeground(foreground)
    override fun cancelSignIn() = client.cancelSignIn()
    override suspend fun disconnectChatGpt() = client.disconnectChatGpt()
    override suspend fun listModels(provider: String) = client.listModels(provider)
    override suspend fun recognize(pages: List<CapturedPage>, settings: ScanSettings, onDelta: (String) -> Unit) =
        client.recognize(pages, settings, onDelta)
    override suspend fun generateTitle(transcript: String, provider: String): String? =
        client.generateTitle(transcript, provider)
}

internal enum class AppScreen { SCAN, RESULT, HISTORY, SETTINGS, PREVIEW, CLIPBOARD }
internal enum class SettingsFeedbackTarget { API_KEY, CHATGPT, MODEL, PROMPT, GLOSSARY, GUIDANCE, SAVE }

internal data class PageImage(val id: String, val bitmap: Bitmap)

internal data class AppUiState(
    val screen: AppScreen = AppScreen.SCAN,
    val pages: List<CapturedPage> = emptyList(),
    val thumbnails: Map<String, Bitmap> = emptyMap(),
    val selectedPreviewId: String? = null,
    val previewFromResult: Boolean = false,
    val livePreview: Bitmap? = null,
    val isConnected: Boolean = false,
    val isDiscovering: Boolean = false,
    val connectionMessage: String = "Disconnected",
    val canSnap: Boolean = false,
    val isSavingCapture: Boolean = false,
    val currentPageCount: Int = 0,
    val captureFeedbackToken: Long = 0,
    val captureFeedbackPageId: String? = null,
    val resultText: String = "",
    val history: List<ScanHistoryEntry> = emptyList(),
    val latestResultDetails: ResultDetails = ResultDetails(),
    val selectedHistoryId: String? = null,
    val resultThumbnails: Map<String, Bitmap> = emptyMap(),
    val reRecognitionHintsDraft: String = "",
    val hasEverCaptured: Boolean = false,
    val activeHistoryId: String? = null,
    val recognitionDraft: String = "",
    val isRecognizing: Boolean = false,
    val recognitionMessage: String = "",
    val recognitionError: String = "",
    val showRecognitionDisclosure: Boolean = false,
    val settings: ScanSettings = ScanSettings(),
    val settingsDraft: ScanSettings = ScanSettings(),
    val apiKeyDraft: String = "",
    val hasStoredApiKey: Boolean = false,
    val clearApiKey: Boolean = false,
    val chatGptConnected: Boolean = false,
    val isSigningIn: Boolean = false,
    val showPlanWelcome: Boolean = false,
    val subscription: String = "",
    val modelChoices: List<ModelChoice> = emptyList(),
    val discoveredHosts: List<String> = emptyList(),
    val showDeviceChooser: Boolean = false,
    val isLoadingModels: Boolean = false,
    val settingsMessage: String = "",
    val settingsMessageTarget: SettingsFeedbackTarget? = null,
    val settingsError: String = "",
    val settingsErrorTarget: SettingsFeedbackTarget? = null,
    val settingsFeedbackSequence: Long = 0,
    val isSavingSettings: Boolean = false,
    val showDiscardDialog: Boolean = false,
    val showDeletePageId: String? = null,
    val isSavingGallery: Boolean = false,
    val gallerySaveMessage: String = "",
    val gallerySaveError: String = "",
    val notice: String = "",
    val storageError: String = "",
) {
    private val selectedHistoryEntry: ScanHistoryEntry?
        get() = selectedHistoryId?.let { id -> history.firstOrNull { it.id == id } }
    val displayedResultText: String get() = selectedHistoryEntry?.text ?: resultText
    val displayedResultTitle: String get() = selectedHistoryEntry?.displayTitle ?:
        latestResultDetails.title.ifBlank { fallbackTranscriptTitle(resultText) }
    val displayedResultId: String? get() = selectedHistoryId ?: activeHistoryId
    val resultPages: List<CapturedPage> get() = selectedHistoryEntry?.sourcePages ?: latestResultDetails.pages
    val resultSourcesIncomplete: Boolean
        get() = selectedHistoryEntry?.sourcesIncomplete ?: latestResultDetails.sourcesIncomplete
    val previewPages: List<CapturedPage> get() = if (previewFromResult) resultPages else pages
    val previewThumbnails: Map<String, Bitmap> get() = if (previewFromResult) resultThumbnails else thumbnails
    val hasLatestResult: Boolean get() = resultText.isNotBlank() || activeHistoryId != null ||
        latestResultDetails.pages.isNotEmpty() || latestResultDetails.sourcesIncomplete
}

private data class RecognitionRequest(
    val pages: List<CapturedPage>,
    val settings: ScanSettings,
    val screen: AppScreen,
    val sessionId: String,
    val generation: Int,
    val reviseResult: Boolean = false,
    val historyId: String? = null,
)

internal class AppViewModel internal constructor(
    application: Application,
    private val mirror: MirrorSource,
    private val recognition: RecognitionSource,
    private val store: SessionStore,
    autoConnect: Boolean = true,
    private val galleryExporter: GalleryExportSource = GalleryExporter(application),
    val isSample: Boolean = false,
    private val resumeKnownMirror: Boolean = false,
    private val recognitionDisclosure: RecognitionDisclosure? = null,
    private val waitBeforeMirrorRetry: suspend (Long) -> Unit = { delay(it) },
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application,
        RealMirrorSource(MirrorClient(application)),
        RealRecognitionSource(RecognitionClient(application)),
        SessionStore(application), autoConnect = false, resumeKnownMirror = true,
        recognitionDisclosure = RecognitionDisclosure(application))
    private val sessionWriteMutex = Mutex()
    private val captureMutex = Mutex()
    private val _ui = MutableStateFlow(AppUiState())
    val ui = _ui.asStateFlow()
    private val browserEvents = Channel<Uri>(Channel.BUFFERED)
    val browser = browserEvents.receiveAsFlow()
    private var currentFrame: MirrorFrame? = null
    private var lastFrameReceivedAt = 0L
    private var host: String? = null
    private var sessionId = UUID.randomUUID().toString()
    private var generation = 0
    private var mirrorJob: Job? = null
    private var discoveryJob: Job? = null
    private var retryJob: Job? = null
    private var mirrorRequested = false
    private var mirrorForeground = autoConnect
    private var chooserDismissed = false
    private var mirrorGeneration = 0L
    private var retryAttempt = 0
    private var recognitionJob: Job? = null
    private var galleryExportJob: Job? = null
    private var signInJob: Job? = null
    private var storageReadFailed = false
    private var captureGeneration = 0
    private var clipboardReturnScreen = AppScreen.SCAN
    private var settingsReturnScreen = AppScreen.SCAN
    private var pendingRecognition: RecognitionRequest? = null
    private var resultThumbnailJob: Job? = null

    init {
        val saved = store.loadSession()
        val settings = store.loadSettings()
        host = saved.host
        sessionId = saved.sessionId
        val wasInterrupted = saved.interruptedRecognition
        storageReadFailed = saved.storageError != null
        _ui.value = AppUiState(
            pages = saved.pages,
            currentPageCount = saved.pages.size,
            resultText = saved.resultText,
            history = saved.history,
            latestResultDetails = saved.resultDetails,
            hasEverCaptured = saved.hasEverCaptured,
            activeHistoryId = saved.activeHistoryId,
            settings = settings,
            settingsDraft = settings,
            hasStoredApiKey = recognition.hasApiKey(),
            chatGptConnected = recognition.isChatGptConnected(),
            subscription = recognition.subscriptionStatus(),
            recognitionMessage = if (wasInterrupted) "Recognition stopped when the app closed. Retry when ready." else "",
            storageError = saved.storageError.orEmpty(),
            notice = saved.storageError.orEmpty(),
        )
        if (!storageReadFailed) persist()
        refreshThumbnails(saved.pages)
        viewModelScope.launch {
            while (true) {
                updateSnapAvailability()
                delay(750)
            }
        }
        mirrorRequested = autoConnect || resumeKnownMirror
        if (autoConnect) resumeMirror()
    }

    fun openSettings() {
        val state = _ui.value
        if (state.isRecognizing || state.screen == AppScreen.SETTINGS) return
        settingsReturnScreen = state.screen
        _ui.update { it.copy(screen = AppScreen.SETTINGS, settingsDraft = it.settings,
            apiKeyDraft = "", clearApiKey = false, settingsMessage = "", settingsMessageTarget = null,
            settingsError = "", settingsErrorTarget = null) }
        refreshCredentialStatus()
    }

    fun openClipboard() {
        val current = _ui.value.screen
        if (_ui.value.isRecognizing || current == AppScreen.CLIPBOARD || current == AppScreen.PREVIEW) return
        clipboardReturnScreen = current
        _ui.update { it.copy(screen = AppScreen.CLIPBOARD) }
    }

    fun closeClipboard() {
        _ui.update { it.copy(screen = clipboardReturnScreen).also { clipboardReturnScreen = AppScreen.SCAN } }
    }

    fun decodeClipboardPairingCode(onResult: (String?) -> Unit) {
        val frame = currentFrame?.takeIf { _ui.value.isConnected &&
            System.currentTimeMillis() - lastFrameReceivedAt <= FRAME_FRESH_MS }
        if (frame == null) {
            onResult(null)
            return
        }
        val bytes = frame.bytes.copyOf()
        viewModelScope.launch(Dispatchers.IO) {
            val code = runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 1800 || bounds.outHeight / sample > 1800) sample *= 2
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample }) ?: return@runCatching null
                try {
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
                    MultiFormatReader().apply {
                        setHints(mapOf(DecodeHintType.TRY_HARDER to true))
                    }.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
                } finally { bitmap.recycle() }
            }.getOrNull()
            withContext(Dispatchers.Main) { onResult(code) }
        }
    }

    fun cancelSettings() {
        if (_ui.value.isSavingSettings) return
        _ui.update { it.copy(screen = settingsReturnScreen, settingsDraft = it.settings,
            apiKeyDraft = "", clearApiKey = false, settingsError = "", settingsErrorTarget = null,
            settingsMessage = "", settingsMessageTarget = null) }
    }

    fun updateSettingsDraft(transform: (ScanSettings) -> ScanSettings) {
        if (_ui.value.isSavingSettings) return
        _ui.update {
            val changed = transform(it.settingsDraft)
            val changedTarget = when {
                changed.prompt != it.settingsDraft.prompt -> SettingsFeedbackTarget.PROMPT
                changed.glossary != it.settingsDraft.glossary -> SettingsFeedbackTarget.GLOSSARY
                changed.instructions != it.settingsDraft.instructions -> SettingsFeedbackTarget.GUIDANCE
                changed.model != it.settingsDraft.model -> SettingsFeedbackTarget.MODEL
                changed.manualIp != it.settingsDraft.manualIp -> SettingsFeedbackTarget.SAVE
                else -> null
            }
            val providerChanged = changed.provider != it.settingsDraft.provider
            val clearError = it.settingsErrorTarget == changedTarget ||
                (providerChanged && it.settingsErrorTarget in setOf(
                    SettingsFeedbackTarget.API_KEY, SettingsFeedbackTarget.CHATGPT, SettingsFeedbackTarget.MODEL)) ||
                (changedTarget != null && it.settingsErrorTarget == SettingsFeedbackTarget.SAVE)
            it.copy(settingsDraft = changed,
                modelChoices = if (changed.provider != it.settingsDraft.provider) emptyList() else it.modelChoices,
                settingsError = if (clearError) "" else it.settingsError,
                settingsErrorTarget = if (clearError) null else it.settingsErrorTarget,
                settingsMessage = "", settingsMessageTarget = null)
        }
    }

    fun updateRecognitionPromptDraft(value: String) {
        if (_ui.value.isSavingSettings) return
        if (value.length > MAX_RECOGNITION_PROMPT_CHARS) {
            _ui.update { it.copy(settingsError = "Recognition prompt is limited to $MAX_RECOGNITION_PROMPT_CHARS characters. Nothing was cut off.",
                settingsErrorTarget = SettingsFeedbackTarget.PROMPT, settingsFeedbackSequence = it.settingsFeedbackSequence + 1) }
            return
        }
        updateSettingsDraft { it.copy(prompt = value) }
    }

    fun restoreDefaultRecognitionPrompt() {
        updateSettingsDraft { it.copy(prompt = DEFAULT_RECOGNITION_PROMPT) }
    }

    fun updateApiKeyDraft(value: String) {
        if (!_ui.value.isSavingSettings) _ui.update { it.copy(apiKeyDraft = value, clearApiKey = false,
            settingsError = if (it.settingsErrorTarget == SettingsFeedbackTarget.API_KEY) "" else it.settingsError,
            settingsErrorTarget = if (it.settingsErrorTarget == SettingsFeedbackTarget.API_KEY) null else it.settingsErrorTarget,
            settingsMessage = if (it.settingsMessageTarget == SettingsFeedbackTarget.API_KEY) "" else it.settingsMessage,
            settingsMessageTarget = if (it.settingsMessageTarget == SettingsFeedbackTarget.API_KEY) null else it.settingsMessageTarget) }
    }
    fun requestClearApiKey() { if (!_ui.value.isSavingSettings) _ui.update { it.copy(clearApiKey = true, apiKeyDraft = "",
        settingsError = if (it.settingsErrorTarget == SettingsFeedbackTarget.API_KEY) "" else it.settingsError,
        settingsErrorTarget = if (it.settingsErrorTarget == SettingsFeedbackTarget.API_KEY) null else it.settingsErrorTarget) } }
    fun cancelClearApiKey() { if (!_ui.value.isSavingSettings) _ui.update { it.copy(clearApiKey = false) } }

    fun saveSettings() {
        val state = _ui.value
        if (state.isSavingSettings) return
        val candidateKey = state.apiKeyDraft
        if (candidateKey.isNotBlank() &&
            (candidateKey != candidateKey.trim() || candidateKey.length > MAX_API_KEY_LENGTH || !candidateKey.startsWith("sk-"))) {
            _ui.update { it.copy(settingsError = "Enter a valid OpenAI API key, or clear the field to keep the saved key.",
                settingsErrorTarget = SettingsFeedbackTarget.API_KEY, settingsFeedbackSequence = it.settingsFeedbackSequence + 1) }
            return
        }
        if (state.settingsDraft.prompt.length > MAX_RECOGNITION_PROMPT_CHARS) {
            _ui.update { it.copy(settingsError = "Recognition prompt is limited to $MAX_RECOGNITION_PROMPT_CHARS characters. Nothing was cut off.",
                settingsErrorTarget = SettingsFeedbackTarget.PROMPT, settingsFeedbackSequence = it.settingsFeedbackSequence + 1) }
            return
        }
        if (state.settingsDraft.glossary.length > MAX_GLOSSARY_CHARS) {
            _ui.update { it.copy(settingsError = "Glossary is limited to $MAX_GLOSSARY_CHARS characters. Nothing was truncated.",
                settingsErrorTarget = SettingsFeedbackTarget.GLOSSARY, settingsFeedbackSequence = it.settingsFeedbackSequence + 1) }
            return
        }
        if (state.settingsDraft.instructions.length > MAX_ADDITIONAL_GUIDANCE_CHARS) {
            _ui.update { it.copy(settingsError = "Additional guidance is limited to $MAX_ADDITIONAL_GUIDANCE_CHARS characters. Nothing was truncated.",
                settingsErrorTarget = SettingsFeedbackTarget.GUIDANCE, settingsFeedbackSequence = it.settingsFeedbackSequence + 1) }
            return
        }
        val draft = state.settingsDraft.copy(
            provider = if (state.settingsDraft.provider == "chatgpt") "chatgpt" else "api",
            model = state.settingsDraft.model.trim().ifBlank { "gpt-6.1-sol" },
            manualIp = state.settingsDraft.manualIp.trim(),
            prompt = state.settingsDraft.prompt.takeIf { it.isNotBlank() } ?: DEFAULT_RECOGNITION_PROMPT,
        )
        val manualHostChanged = draft.manualIp != state.settings.manualIp
        _ui.update { it.copy(isSavingSettings = true, settingsError = "", settingsErrorTarget = null,
            settingsMessage = "Saving settings…", settingsMessageTarget = SettingsFeedbackTarget.SAVE) }
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    store.saveSettings(draft)
                    try {
                        when {
                            state.clearApiKey -> recognition.setApiKey("")
                            candidateKey.isNotBlank() -> recognition.setApiKey(candidateKey)
                        }
                    } catch (error: Throwable) {
                        runCatching { store.saveSettings(state.settings) }
                        throw error
                    }
                }
            }.onSuccess {
                _ui.update { it.copy(settings = draft, settingsDraft = draft, apiKeyDraft = "",
                    clearApiKey = false, hasStoredApiKey = recognition.hasApiKey(),
                    isSavingSettings = false, screen = settingsReturnScreen, settingsMessage = "Settings saved.",
                    settingsMessageTarget = SettingsFeedbackTarget.SAVE, settingsError = "", settingsErrorTarget = null) }
                persist()
                if (manualHostChanged && mirrorRequested && mirrorForeground) reconnect()
            }.onFailure { error ->
                _ui.update { it.copy(isSavingSettings = false, settingsMessage = "", settingsMessageTarget = null,
                    settingsError = error.message ?: "Could not save settings.",
                    settingsErrorTarget = SettingsFeedbackTarget.SAVE,
                    settingsFeedbackSequence = it.settingsFeedbackSequence + 1) }
            }
        }
    }

    fun loadModels() {
        if (_ui.value.isLoadingModels) return
        if (_ui.value.settingsDraft.provider == "api" && _ui.value.apiKeyDraft.isNotBlank()) {
            _ui.update { it.copy(settingsError = "", settingsErrorTarget = null,
                settingsMessage = "Save the API key first, then load account models.",
                settingsMessageTarget = SettingsFeedbackTarget.MODEL) }
            return
        }
        val provider = _ui.value.settingsDraft.provider
        _ui.update { it.copy(isLoadingModels = true, settingsError = "", settingsErrorTarget = null,
            settingsMessage = "Loading models…", settingsMessageTarget = SettingsFeedbackTarget.MODEL) }
        viewModelScope.launch {
            runCatching { recognition.listModels(provider) }
                .onSuccess { models -> _ui.update { current ->
                    if (current.settingsDraft.provider != provider) current.copy(isLoadingModels = false)
                    else current.copy(modelChoices = models, isLoadingModels = false,
                        settingsMessage = if (models.isEmpty()) "No models were returned." else "Loaded ${models.size} account models.",
                        settingsMessageTarget = SettingsFeedbackTarget.MODEL)
                } }
                .onFailure { error -> _ui.update { current ->
                    if (current.settingsDraft.provider != provider) current.copy(isLoadingModels = false)
                    else current.copy(isLoadingModels = false, settingsMessage = "", settingsMessageTarget = null,
                        settingsError = error.message ?: "Could not load models.",
                        settingsErrorTarget = SettingsFeedbackTarget.MODEL,
                        settingsFeedbackSequence = current.settingsFeedbackSequence + 1)
                } }
        }
    }

    fun signInToChatGpt() {
        if (_ui.value.isSigningIn) return
        _ui.update { it.copy(isSigningIn = true, settingsMessage = "Opening sign-in…",
            settingsMessageTarget = SettingsFeedbackTarget.CHATGPT, settingsError = "", settingsErrorTarget = null) }
        signInJob = viewModelScope.launch {
            try {
                recognition.beginChatGptSignIn { uri ->
                    // Close the gate before launching, including a very fast browser callback.
                    recognition.setAppForeground(false)
                    browserEvents.trySend(uri)
                }
                refreshCredentialStatus()
                _ui.update { it.copy(isSigningIn = false, settingsMessage = "ChatGPT sign-in complete.",
                    settingsMessageTarget = SettingsFeedbackTarget.CHATGPT, settingsError = "", settingsErrorTarget = null,
                    showPlanWelcome = it.chatGptConnected && recognitionDisclosure?.planWelcomeSeen() == false) }
            } catch (cancelled: CancellationException) {
                _ui.update { it.copy(isSigningIn = false) }
                throw cancelled
            } catch (error: Throwable) {
                _ui.update { it.copy(isSigningIn = false, settingsMessage = "", settingsMessageTarget = null,
                    settingsError = error.message ?: "Sign-in failed.", settingsErrorTarget = SettingsFeedbackTarget.CHATGPT,
                    settingsFeedbackSequence = it.settingsFeedbackSequence + 1) }
            }
        }
    }

    fun cancelChatGptSignIn() {
        recognition.cancelSignIn()
        signInJob?.cancel()
        _ui.update { it.copy(isSigningIn = false, settingsMessage = "Sign-in cancelled.",
            settingsMessageTarget = SettingsFeedbackTarget.CHATGPT) }
    }

    fun dismissPlanWelcome() {
        recognitionDisclosure?.dismissPlanWelcome()
        _ui.update { it.copy(showPlanWelcome = false) }
    }

    fun failBrowserLaunch(error: Throwable) {
        recognition.cancelSignIn()
        signInJob?.cancel()
        _ui.update { it.copy(isSigningIn = false, settingsMessage = "", settingsMessageTarget = null,
            settingsError = error.message ?: "Could not open the sign-in page.",
            settingsErrorTarget = SettingsFeedbackTarget.CHATGPT,
            settingsFeedbackSequence = it.settingsFeedbackSequence + 1) }
    }

    fun disconnectChatGpt() {
        viewModelScope.launch {
            runCatching { recognition.disconnectChatGpt() }
                .onSuccess { refreshCredentialStatus(); _ui.update { it.copy(settingsMessage = "ChatGPT disconnected.",
                    settingsMessageTarget = SettingsFeedbackTarget.CHATGPT, settingsError = "", settingsErrorTarget = null) } }
                .onFailure { error -> _ui.update { it.copy(settingsMessage = "", settingsMessageTarget = null,
                    settingsError = error.message ?: "Could not disconnect ChatGPT.",
                    settingsErrorTarget = SettingsFeedbackTarget.CHATGPT,
                    settingsFeedbackSequence = it.settingsFeedbackSequence + 1) } }
        }
    }

    private fun refreshCredentialStatus() {
        _ui.update { it.copy(hasStoredApiKey = recognition.hasApiKey(),
            chatGptConnected = recognition.isChatGptConnected(), subscription = recognition.subscriptionStatus()) }
    }

    fun setAppForeground(foreground: Boolean) {
        recognition.setAppForeground(foreground)
    }

    fun reconnect() {
        if (_ui.value.isDiscovering && discoveryJob?.isActive == true) return
        mirrorRequested = true
        chooserDismissed = false
        retryAttempt = 0
        mirrorGeneration++
        retryJob?.cancel()
        retryJob = null
        discoveryJob?.cancel()
        discoveryJob = null
        mirrorJob?.cancel()
        mirrorJob = null
        currentFrame = null
        lastFrameReceivedAt = 0L
        startDiscovery(mirrorGeneration, requireForeground = false)
    }

    private fun startDiscovery(expectedGeneration: Long, requireForeground: Boolean) {
        if (expectedGeneration != mirrorGeneration || !mirrorRequested || chooserDismissed) return
        if (requireForeground && !mirrorForeground) return
        if (discoveryJob?.isActive == true || mirrorJob?.isActive == true) return
        currentFrame = null
        lastFrameReceivedAt = 0L
        _ui.update { it.copy(isDiscovering = true, isConnected = false, canSnap = false, livePreview = null,
            showDeviceChooser = false, discoveredHosts = emptyList(),
            connectionMessage = if (isSample) "Opening sample…" else "Searching for Supernote…", notice = "") }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val addresses = mirror.discover(_ui.value.settings.manualIp.takeIf(String::isNotBlank), host)
                currentCoroutineContext().ensureActive()
                if (expectedGeneration != mirrorGeneration) return@launch
                val hosts = addresses.distinct()
                val selected = hosts.singleOrNull()
                if (hosts.isEmpty()) {
                    _ui.update { it.copy(isDiscovering = false, isConnected = false,
                        connectionMessage = "Searching again. Turn on Screen Mirroring on the same Wi-Fi.") }
                    scheduleMirrorRetry(expectedGeneration)
                } else if (selected == null) {
                    _ui.update { it.copy(isDiscovering = false, isConnected = false,
                        discoveredHosts = hosts, showDeviceChooser = true,
                        connectionMessage = "Choose a Supernote to connect.") }
                } else {
                    connectTo(selected, expectedGeneration)
                }
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                if (expectedGeneration == mirrorGeneration) {
                    _ui.update { it.copy(isDiscovering = false, isConnected = false,
                        connectionMessage = "Searching again. Turn on Screen Mirroring on the same Wi-Fi.") }
                    scheduleMirrorRetry(expectedGeneration)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (expectedGeneration == mirrorGeneration) {
                    _ui.update { it.copy(isDiscovering = false, isConnected = false,
                        connectionMessage = "Searching again. Turn on Screen Mirroring on the same Wi-Fi.",
                        notice = error.message.orEmpty()) }
                    scheduleMirrorRetry(expectedGeneration)
                }
            } finally {
                if (expectedGeneration == mirrorGeneration && discoveryJob === currentCoroutineContext()[Job]) {
                    discoveryJob = null
                }
            }
        }
        discoveryJob = job
        job.start()
    }

    /** Stop network and release the decoded mirror when the activity is no longer visible. */
    fun pauseMirror() {
        mirrorForeground = false
        mirrorGeneration++
        chooserDismissed = false
        retryAttempt = 0
        retryJob?.cancel()
        retryJob = null
        discoveryJob?.cancel()
        discoveryJob = null
        mirrorJob?.cancel()
        mirrorJob = null
        currentFrame = null
        lastFrameReceivedAt = 0L
        _ui.update { it.copy(isDiscovering = false, isConnected = false, canSnap = false, livePreview = null,
            showDeviceChooser = false, discoveredHosts = emptyList(),
            connectionMessage = if (mirrorRequested) "Mirror paused" else it.connectionMessage) }
    }

    fun resumeMirror() {
        mirrorForeground = true
        if (!mirrorRequested || isSample && mirrorJob?.isActive == true) return
        if (discoveryJob?.isActive != true && mirrorJob?.isActive != true && retryJob?.isActive != true &&
            !_ui.value.showDeviceChooser && !chooserDismissed) {
            startDiscovery(mirrorGeneration, requireForeground = true)
        }
    }

    fun advanceSamplePage() {
        val sample = mirror as? SampleMirrorSource ?: return
        if (!_ui.value.canSnap) return
        sample.nextPage()
        currentFrame = null
        lastFrameReceivedAt = 0L
        _ui.update { it.copy(canSnap = false, connectionMessage = "Loading sample page…") }
    }

    fun chooseDiscoveredHost(value: String) {
        if (value !in _ui.value.discoveredHosts) return
        _ui.update { it.copy(showDeviceChooser = false) }
        chooserDismissed = false
        connectTo(value, mirrorGeneration)
    }

    fun dismissDeviceChooser() {
        chooserDismissed = true
        retryJob?.cancel()
        retryJob = null
        _ui.update { it.copy(showDeviceChooser = false,
            connectionMessage = "Search paused. Tap to choose a Supernote.") }
    }

    /** Reopen the cached multi-device chooser without restarting discovery. */
    fun showDeviceChooser() {
        val state = _ui.value
        if (state.discoveredHosts.size < 2 || state.isConnected || state.isDiscovering) return
        _ui.update { it.copy(showDeviceChooser = true) }
    }

    /** Remember sample capture experience in the live session without importing sample data. */
    fun markCaptureExperience() {
        if (storageReadFailed || _ui.value.hasEverCaptured) return
        val expectedSession = sessionId
        viewModelScope.launch {
            try {
                sessionWriteMutex.withLock {
                    if (expectedSession != sessionId || storageReadFailed) return@withLock
                    val latest = _ui.value
                    if (latest.hasEverCaptured) return@withLock
                    val historyState = historyStateFor(latest).copy(hasEverCaptured = true)
                    withContext(Dispatchers.IO) {
                        store.saveSession(latest.pages, host, latest.resultText, expectedSession,
                            recognitionRunning = latest.isRecognizing, historyState = historyState)
                    }
                    if (expectedSession == sessionId) _ui.update { it.copy(hasEverCaptured = true) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (expectedSession == sessionId) {
                    val detail = error.message ?: "storage error"
                    _ui.update { it.copy(storageError = "Could not save capture experience: $detail",
                        notice = "Saved scan state could not be updated.", canSnap = false) }
                }
            }
        }
    }

    private fun connectTo(selected: String, expectedGeneration: Long) {
        if (expectedGeneration != mirrorGeneration) return
        retryJob?.cancel()
        retryJob = null
        host = selected
        persist()
        _ui.update { it.copy(isDiscovering = false, isConnected = true,
            connectionMessage = if (isSample) "Sample mirror" else "Waiting for the first frame…") }
        collectFrames(selected, expectedGeneration)
    }

    private fun collectFrames(selected: String, expectedGeneration: Long) {
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var endMessage = "Connection ended. Searching again. Turn on Screen Mirroring on the same Wi-Fi."
            try {
                var previousBytes: ByteArray? = null
                mirror.frames(selected).collect { frame ->
                    if (expectedGeneration != mirrorGeneration) return@collect
                    // Sample heartbeat frames reuse their encoded image. Live frames are independent.
                    val preview = if (frame.bytes === previousBytes) _ui.value.livePreview else
                        withContext(Dispatchers.IO) { decodeBytes(frame.bytes, 1280) }
                    currentCoroutineContext().ensureActive()
                    if (expectedGeneration != mirrorGeneration) return@collect
                    if (mirror is SampleMirrorSource && !mirror.isCurrent(frame)) return@collect
                    if (preview != null) {
                        previousBytes = frame.bytes
                        currentFrame = frame
                        lastFrameReceivedAt = System.currentTimeMillis()
                        retryAttempt = 0
                        retryJob?.cancel()
                        retryJob = null
                        _ui.update { it.copy(livePreview = preview, isConnected = true,
                            connectionMessage = if (isSample) "Sample mirror" else "Live · $selected") }
                        updateSnapAvailability()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                endMessage = "Connection lost. Searching again. Turn on Screen Mirroring on the same Wi-Fi."
            }
            if (expectedGeneration != mirrorGeneration) return@launch
            currentFrame = null
            lastFrameReceivedAt = 0L
            _ui.update { it.copy(isConnected = false, canSnap = false, livePreview = null,
                connectionMessage = endMessage) }
            if (mirrorJob === currentCoroutineContext()[Job]) mirrorJob = null
            scheduleMirrorRetry(expectedGeneration)
        }
        mirrorJob = job
        job.start()
    }

    private fun scheduleMirrorRetry(expectedGeneration: Long) {
        if (isSample || expectedGeneration != mirrorGeneration || !mirrorRequested || !mirrorForeground ||
            chooserDismissed || _ui.value.showDeviceChooser || retryJob?.isActive == true) return
        val delayIndex = retryAttempt.coerceAtMost(4)
        val delayMillis = (MIRROR_RETRY_BASE_MS * (1L shl delayIndex)).coerceAtMost(MIRROR_RETRY_MAX_MS)
        retryAttempt = (retryAttempt + 1).coerceAtMost(5)
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                waitBeforeMirrorRetry(delayMillis)
                currentCoroutineContext().ensureActive()
                if (expectedGeneration != mirrorGeneration || !mirrorRequested || !mirrorForeground ||
                    chooserDismissed || _ui.value.showDeviceChooser) return@launch
                yield()
                if (expectedGeneration != mirrorGeneration || !mirrorRequested || !mirrorForeground ||
                    chooserDismissed || _ui.value.showDeviceChooser) return@launch
                retryJob = null
                startDiscovery(expectedGeneration, requireForeground = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                if (retryJob === currentCoroutineContext()[Job]) retryJob = null
            }
        }
        retryJob = job
        job.start()
    }

    private fun updateSnapAvailability() {
        val fresh = currentFrame != null && System.currentTimeMillis() - lastFrameReceivedAt <= FRAME_FRESH_MS
        _ui.update { it.copy(canSnap = fresh && it.isConnected && !it.isDiscovering &&
            !it.isSavingCapture && !it.isSavingGallery && !it.isRecognizing && !storageReadFailed &&
            it.storageError.isBlank() &&
            it.pages.size < SessionStore.MAX_PAGES) }
    }

    fun snap() = captureCurrentFrame(recognizeAfterSave = false)

    /** Captures one fresh frame from an empty scan, then recognizes only after its session commit. */
    fun snapAndRecognize() = captureCurrentFrame(recognizeAfterSave = true)

    private fun requestRecognition(request: RecognitionRequest) {
        if (pendingRecognition != null || !canUseRecognitionRequest(request)) return
        val disclosure = recognitionDisclosure
        val state = _ui.value
        if (disclosure != null && !providerReady(request.settings.provider, state)) {
            openSettings()
            _ui.update { it.copy(settingsMessage = if (request.settings.provider == "chatgpt")
                "Connect your ChatGPT plan to recognize pages." else "Add your OpenAI API key to recognize pages.",
                settingsMessageTarget = if (request.settings.provider == "chatgpt")
                    SettingsFeedbackTarget.CHATGPT else SettingsFeedbackTarget.API_KEY) }
            return
        }
        if (disclosure != null && !disclosure.acknowledged()) {
            pendingRecognition = request
            _ui.update { it.copy(showRecognitionDisclosure = true, recognitionError = "") }
        } else startRecognition(request)
    }

    private fun providerReady(provider: String, state: AppUiState): Boolean =
        if (provider == "chatgpt") state.chatGptConnected else state.hasStoredApiKey

    private fun canUseRecognitionRequest(request: RecognitionRequest): Boolean {
        val state = _ui.value
        if (recognitionJob?.isActive == true || state.isRecognizing || state.isSavingCapture ||
            state.isSavingGallery || state.isSavingSettings || storageReadFailed || state.storageError.isNotBlank() ||
            request.pages.isEmpty()) return false
        return recognitionSelectionMatches(request, state)
    }

    private fun recognitionSelectionMatches(request: RecognitionRequest, state: AppUiState): Boolean {
        if (request.sessionId != sessionId || request.generation != generation || request.screen != state.screen)
            return false
        return if (request.reviseResult) state.screen == AppScreen.RESULT && !state.resultSourcesIncomplete &&
            request.historyId == state.displayedResultId && request.pages == state.resultPages
        else request.pages == state.pages
    }

    fun dismissRecognitionDisclosure() {
        pendingRecognition = null
        _ui.update { it.copy(showRecognitionDisclosure = false) }
    }

    fun confirmRecognitionDisclosure() {
        val request = pendingRecognition ?: return
        val disclosure = recognitionDisclosure ?: return
        dismissRecognitionDisclosure()
        if (!canUseRecognitionRequest(request) || !providerReady(request.settings.provider, _ui.value)) return
        disclosure.acknowledge()
        startRecognition(request)
    }

    private fun captureCurrentFrame(recognizeAfterSave: Boolean) {
        if (storageReadFailed) {
            _ui.update { it.copy(notice = "Saved scan state could not be read. Start a new scan to use storage again.") }
            return
        }
        val snapshot = _ui.value
        val frame = currentFrame
        if (snapshot.isSavingGallery) {
            _ui.update { it.copy(notice = "Wait for the Gallery save to finish before capturing another page.") }
            return
        }
        if (snapshot.storageError.isNotBlank()) {
            _ui.update { it.copy(notice = "Resolve the saved scan storage issue before capturing.") }
            return
        }
        if (recognizeAfterSave && snapshot.pages.isNotEmpty()) {
            _ui.update { it.copy(notice = "Clear the current pages before using Snap & recognize.") }
            return
        }
        if (!snapshot.isConnected || snapshot.isDiscovering || snapshot.isRecognizing || snapshot.isSavingCapture ||
            recognitionJob?.isActive == true ||
            frame == null || System.currentTimeMillis() - lastFrameReceivedAt > FRAME_FRESH_MS) {
            _ui.update { it.copy(notice = "Wait for a fresh mirror frame before snapping.") }
            return
        }
        if (snapshot.pages.size >= SessionStore.MAX_PAGES) {
            _ui.update { it.copy(notice = "This scan has reached ${SessionStore.MAX_PAGES} pages.") }
            return
        }
        _ui.update { it.copy(isSavingCapture = true, canSnap = false, notice = "Saving page…") }
        val expectedGeneration = captureGeneration
        val expectedSession = sessionId
        val expectedFrame = frame
        val expectedPages = snapshot.pages.toList()
        var savedPages: List<CapturedPage>? = null
        viewModelScope.launch {
            try {
                val pages = captureMutex.withLock {
                    val page = withContext(Dispatchers.IO) { store.savePage(expectedFrame, expectedPages) }
                    if (expectedGeneration != captureGeneration || expectedSession != sessionId || storageReadFailed) {
                        withContext(Dispatchers.IO) { store.deletePages(listOf(page)) }
                        return@withLock null
                    }
                    val candidate = expectedPages + page
                    sessionWriteMutex.withLock {
                        withContext(Dispatchers.IO) {
                            val latest = _ui.value
                            store.saveSession(candidate, host, latest.resultText,
                                expectedSession, recognitionRunning = false,
                                historyState = historyStateFor(latest).copy(hasEverCaptured = true))
                        }
                        if (expectedGeneration == captureGeneration && expectedSession == sessionId) {
                            _ui.update { it.copy(pages = candidate, currentPageCount = candidate.size,
                                hasEverCaptured = true,
                                captureFeedbackToken = it.captureFeedbackToken + 1,
                                captureFeedbackPageId = page.id, isSavingCapture = false, notice = "") }
                        }
                    }
                    candidate
                }
                savedPages = pages
                if (pages != null && expectedGeneration == captureGeneration && expectedSession == sessionId) {
                    refreshThumbnails(pages)
                } else if (expectedGeneration == captureGeneration && expectedSession == sessionId) {
                    _ui.update { it.copy(isSavingCapture = false, notice = "The scan changed before this page was saved.") }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (expectedGeneration == captureGeneration && expectedSession == sessionId) {
                    _ui.update { it.copy(isSavingCapture = false, canSnap = false,
                        storageError = "Could not save scan state: ${error.message ?: "storage error"}",
                        notice = "Could not save scan state. Captured originals are preserved.") }
                }
            }
            updateSnapAvailability()
            val committed = savedPages
            if (recognizeAfterSave && committed != null && expectedGeneration == captureGeneration &&
                expectedSession == sessionId && _ui.value.pages.any { it.id == committed.lastOrNull()?.id }) {
                recognize()
            }
        }
    }

    fun openPage(pageId: String) {
        val state = _ui.value
        val fromResult = state.screen == AppScreen.PREVIEW && state.previewFromResult
        openPage(pageId, fromResult)
    }

    fun openResultPage(pageId: String) {
        if (_ui.value.screen == AppScreen.RESULT) openPage(pageId, fromResult = true)
    }

    private fun openPage(pageId: String, fromResult: Boolean) {
        val state = _ui.value
        val pages = if (fromResult) state.resultPages else state.pages
        if (state.isSavingGallery || state.isRecognizing || pages.none { it.id == pageId }) return
        _ui.update { it.copy(selectedPreviewId = pageId, screen = AppScreen.PREVIEW,
            previewFromResult = fromResult, gallerySaveMessage = "", gallerySaveError = "") }
    }

    fun closePreview() {
        if (_ui.value.isRecognizing) return
        _ui.update { it.copy(screen = if (it.previewFromResult) AppScreen.RESULT else AppScreen.SCAN,
            previewFromResult = false, selectedPreviewId = null) }
    }

    private fun AppUiState.pageById(id: String): CapturedPage? =
        pages.firstOrNull { it.id == id } ?: resultPages.firstOrNull { it.id == id }

    fun savePageToGallery(pageId: String) {
        val state = _ui.value
        if (state.isSavingGallery || state.isSavingCapture || state.isRecognizing) return
        val page = state.pageById(pageId) ?: return
        val requestSession = sessionId
        _ui.update { it.copy(isSavingGallery = true, gallerySaveMessage = "Saving original image to Gallery…",
            gallerySaveError = "") }
        galleryExportJob = viewModelScope.launch {
            try {
                val exported = galleryExporter.export(page)
                if (requestSession == sessionId) {
                    _ui.update { it.copy(isSavingGallery = false,
                        gallerySaveMessage = "Saved a copy to ${exported.relativePath}.", gallerySaveError = "",
                        notice = "Saved ${exported.displayName} to ${exported.relativePath}.") }
                }
            } catch (cancelled: CancellationException) {
                if (requestSession == sessionId) _ui.update { it.copy(isSavingGallery = false,
                    gallerySaveMessage = "Gallery save cancelled.", gallerySaveError = "",
                    notice = "Gallery save cancelled.") }
                throw cancelled
            } catch (error: Throwable) {
                if (requestSession == sessionId) {
                    val message = error.message ?: "Could not save the image to Gallery."
                    _ui.update { it.copy(isSavingGallery = false,
                        gallerySaveMessage = "", gallerySaveError = message, notice = message) }
                }
            }
        }
    }
    fun cancelGallerySave() { galleryExportJob?.cancel() }
    fun galleryPermissionDenied(pageId: String) {
        if (_ui.value.selectedPreviewId != pageId) return
        val message = "Storage permission was denied. Allow it in Android Settings > Apps > Supernote Scan > Permissions, then try again."
        _ui.update { it.copy(gallerySaveMessage = "", gallerySaveError = message, notice = message) }
    }
    fun askDeletePage(pageId: String) {
        val state = _ui.value
        if (!state.isRecognizing && !state.isSavingCapture && !state.isSavingGallery &&
            !state.previewFromResult && state.pages.any { it.id == pageId })
            _ui.update { it.copy(showDeletePageId = pageId) }
    }
    fun cancelDeletePage() { _ui.update { it.copy(showDeletePageId = null) } }
    fun confirmDeletePage() {
        if (_ui.value.isRecognizing || _ui.value.isSavingCapture || _ui.value.isSavingGallery || storageReadFailed || _ui.value.storageError.isNotBlank()) return
        val id = _ui.value.showDeletePageId ?: return
        val removed = _ui.value.pages.firstOrNull { it.id == id } ?: return
        val removedIndex = _ui.value.pages.indexOf(removed)
        val pages = _ui.value.pages.filterNot { it.id == id }
        val expectedSession = sessionId
        _ui.update { it.copy(isSavingCapture = true, notice = "Removing page…") }
        viewModelScope.launch {
            try {
                captureMutex.withLock {
                    if (expectedSession != sessionId) return@withLock
                    sessionWriteMutex.withLock {
                        val latest = _ui.value
                        withContext(Dispatchers.IO) {
                            store.saveSession(pages, host, latest.resultText, expectedSession,
                                recognitionRunning = false, historyState = historyStateFor(latest))
                        }
                        _ui.update { current ->
                            val previewPage = if (current.screen == AppScreen.PREVIEW) {
                                pages.firstOrNull { it.id == current.selectedPreviewId }
                                    ?: pages.getOrNull(removedIndex.coerceAtMost(pages.lastIndex))
                            } else null
                            current.copy(pages = pages, currentPageCount = pages.size,
                                thumbnails = current.thumbnails - id, showDeletePageId = null,
                                selectedPreviewId = previewPage?.id,
                                screen = if (current.screen == AppScreen.PREVIEW && previewPage == null)
                                    AppScreen.SCAN else current.screen,
                                isSavingCapture = false, notice = "Page removed.")
                        }
                    }
                }
            } catch (error: Throwable) {
                _ui.update { it.copy(isSavingCapture = false, storageError = "Could not remove page: ${error.message ?: "storage error"}",
                    notice = "Page was kept because saved scan state could not be updated.") }
            }
        }
    }

    fun movePage(pageId: String, offset: Int) {
        val pageIds = _ui.value.pages.map { it.id }.toMutableList()
        val index = pageIds.indexOf(pageId)
        val target = index + offset
        if (index < 0 || target !in pageIds.indices) return
        val page = pageIds.removeAt(index)
        pageIds.add(target, page)
        reorderPages(pageIds)
    }

    /** Persist one completed drag as a validated, atomic page-order change. */
    fun reorderPages(orderedIds: List<String>): Boolean {
        val before = _ui.value
        val currentIds = before.pages.map { it.id }
        if (before.isRecognizing || before.isSavingCapture || before.isSavingGallery ||
            storageReadFailed || before.storageError.isNotBlank() ||
            orderedIds.size != currentIds.size || orderedIds.toSet() != currentIds.toSet() ||
            orderedIds == currentIds) return false
        val expectedSession = sessionId
        val expectedCaptureGeneration = captureGeneration
        _ui.update { it.copy(isSavingCapture = true, canSnap = false, notice = "Saving page order…") }
        viewModelScope.launch {
            try {
                val saved = captureMutex.withLock {
                    if (expectedSession != sessionId || expectedCaptureGeneration != captureGeneration) return@withLock false
                    val latest = _ui.value
                    val pagesById = latest.pages.associateBy { it.id }
                    if (latest.isRecognizing || latest.isSavingGallery || latest.storageError.isNotBlank() ||
                        orderedIds.size != latest.pages.size || orderedIds.toSet() != pagesById.keys) return@withLock false
                    val orderedPages = orderedIds.map { pagesById.getValue(it) }
                    sessionWriteMutex.withLock {
                        withContext(Dispatchers.IO) {
                            store.saveSession(orderedPages, host, latest.resultText, expectedSession,
                                recognitionRunning = latest.isRecognizing,
                                historyState = historyStateFor(latest))
                        }
                    }
                    if (expectedSession == sessionId && expectedCaptureGeneration == captureGeneration) {
                        _ui.update { it.copy(pages = orderedPages, currentPageCount = orderedPages.size,
                            isSavingCapture = false, notice = "Page order saved.") }
                        true
                    } else false
                }
                if (!saved && expectedSession == sessionId) {
                    _ui.update { it.copy(isSavingCapture = false, notice = "The scan changed before page order was saved.") }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (expectedSession == sessionId && expectedCaptureGeneration == captureGeneration) {
                    _ui.update { it.copy(isSavingCapture = false, storageError = "Could not save page order: ${error.message ?: "storage error"}",
                        notice = "Page order was not changed because scan state could not be saved.") }
                }
            } finally {
                if (expectedSession == sessionId) updateSnapAvailability()
            }
        }
        return true
    }

    fun openResult() {
        if (storageReadFailed || _ui.value.storageError.isNotBlank()) {
            _ui.update { it.copy(notice = "Saved scan storage needs a fresh session before recognition.") }
            return
        }
        recognize()
    }
    fun showExistingResult() {
        val state = _ui.value
        if (state.isRecognizing || state.isSavingGallery || !state.hasLatestResult) return
        showResult(null)
    }

    fun openHistory() {
        if (_ui.value.isRecognizing || _ui.value.isSavingGallery) return
        _ui.update { it.copy(screen = AppScreen.HISTORY, selectedHistoryId = null,
            recognitionError = "", recognitionMessage = "", reRecognitionHintsDraft = "") }
    }

    fun closeHistory() {
        if (_ui.value.screen == AppScreen.HISTORY) _ui.update { it.copy(screen = AppScreen.SCAN) }
    }

    fun openHistoryResult(id: String) {
        val state = _ui.value
        if (state.isRecognizing || state.isSavingGallery || state.history.none { it.id == id }) return
        showResult(id)
    }

    private fun showResult(historyId: String?) {
        _ui.update { it.copy(screen = AppScreen.RESULT, selectedHistoryId = historyId,
            selectedPreviewId = null, previewFromResult = false, resultThumbnails = emptyMap(),
            recognitionError = "", recognitionMessage = "", reRecognitionHintsDraft = "") }
        refreshResultThumbnails()
    }

    fun backFromResult() {
        val state = _ui.value
        if (state.isRecognizing) return
        _ui.update { it.copy(screen = if (it.selectedHistoryId != null) AppScreen.HISTORY else AppScreen.SCAN,
            selectedHistoryId = null, resultThumbnails = emptyMap(), reRecognitionHintsDraft = "",
            recognitionError = "", recognitionMessage = "") }
        resultThumbnailJob?.cancel()
    }

    fun openScanFromResult() = backFromResult()

    fun updateReRecognitionHintsDraft(value: String) {
        if (_ui.value.screen == AppScreen.RESULT && !_ui.value.isRecognizing) {
            _ui.update { it.copy(reRecognitionHintsDraft = value, recognitionError = "") }
        }
    }

    fun updateResultText(value: String) = editDisplayedResult(text = value)

    fun updateResultTitle(value: String) = editDisplayedResult(title = boundedTranscriptTitle(value))

    private fun editDisplayedResult(text: String? = null, title: String? = null) {
        if (_ui.value.isRecognizing || _ui.value.isSavingCapture || storageReadFailed ||
            _ui.value.storageError.isNotBlank()) return
        _ui.update { current ->
            val targetId = current.displayedResultId
            val history = current.history.map { entry ->
                if (entry.id == targetId) entry.copy(text = text ?: entry.text, title = title ?: entry.title,
                    titleEdited = title != null || entry.titleEdited) else entry
            }
            if (current.selectedHistoryId != null && current.selectedHistoryId != current.activeHistoryId) {
                current.copy(history = history)
            } else {
                val details = current.latestResultDetails
                current.copy(resultText = text ?: current.resultText, history = history,
                    latestResultDetails = details.copy(title = title ?: details.title,
                        titleEdited = title != null || details.titleEdited))
            }
        }
        persist()
    }

    /** Remove a saved transcript only after its history and original references are durably updated. */
    fun removeHistoryEntry(id: String) {
        val state = _ui.value
        if (isSample || state.isRecognizing || state.isSavingGallery ||
            storageReadFailed || state.storageError.isNotBlank()) return
        val expectedSession = sessionId
        viewModelScope.launch {
            try {
                sessionWriteMutex.withLock {
                    if (expectedSession != sessionId || storageReadFailed) return@withLock
                    val latest = _ui.value
                    val updatedHistory = latest.history.filterNot { it.id == id }
                    if (updatedHistory.size == latest.history.size) return@withLock
                    val nextHistoryState = historyStateFor(latest).copy(
                        history = updatedHistory,
                        activeHistoryId = latest.activeHistoryId.takeUnless { it == id },
                    )
                    withContext(Dispatchers.IO) {
                        store.saveSession(latest.pages, host, latest.resultText, expectedSession,
                            recognitionRunning = latest.isRecognizing, historyState = nextHistoryState)
                    }
                    if (expectedSession == sessionId) {
                        _ui.update { current ->
                            val removedDisplayedResult = current.selectedHistoryId == id
                            current.copy(
                                history = current.history.filterNot { it.id == id },
                                activeHistoryId = current.activeHistoryId.takeUnless { it == id },
                                selectedHistoryId = current.selectedHistoryId.takeUnless { it == id },
                                screen = if (removedDisplayedResult) AppScreen.HISTORY else current.screen,
                                selectedPreviewId = if (removedDisplayedResult) null else current.selectedPreviewId,
                                previewFromResult = !removedDisplayedResult && current.previewFromResult,
                                resultThumbnails = if (removedDisplayedResult) emptyMap() else current.resultThumbnails,
                            )
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (expectedSession == sessionId) {
                    val detail = error.message ?: "storage error"
                    _ui.update { it.copy(storageError = "Could not remove saved text: $detail",
                        notice = "The saved text was kept because the history update could not be saved.") }
                }
            }
        }
    }

    private fun historyStateFor(state: AppUiState): SessionStore.HistoryState = SessionStore.HistoryState(
        history = state.history,
        hasEverCaptured = state.hasEverCaptured,
        activeHistoryId = state.activeHistoryId,
        resultDetails = state.latestResultDetails,
    )

    fun recognize() {
        val state = _ui.value
        requestRecognition(RecognitionRequest(state.pages, state.settings, state.screen, sessionId, generation))
    }

    fun reRecognize(hints: String) {
        val state = _ui.value
        if (state.screen != AppScreen.RESULT || state.isRecognizing) return
        val guidance = listOf(state.settings.instructions, hints).filter(String::isNotBlank).joinToString("\n\n")
        if (guidance.length > MAX_ADDITIONAL_GUIDANCE_CHARS) {
            _ui.update { it.copy(reRecognitionHintsDraft = hints, recognitionMessage = "",
                recognitionError = "Saved guidance and extra hints must total at most $MAX_ADDITIONAL_GUIDANCE_CHARS characters.") }
            return
        }
        _ui.update { it.copy(reRecognitionHintsDraft = hints) }
        requestRecognition(RecognitionRequest(state.resultPages, state.settings.copy(instructions = guidance),
            state.screen, sessionId, generation, reviseResult = true, historyId = state.displayedResultId))
    }

    private fun startRecognition(request: RecognitionRequest) {
        _ui.update { it.copy(isRecognizing = true, canSnap = false, recognitionDraft = "",
            recognitionError = "", recognitionMessage = "Recognizing pages…", notice = "") }
        var resultCommitted = false
        recognitionJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                sessionWriteMutex.withLock {
                    val latest = _ui.value
                    check(recognitionSelectionMatches(request, latest)) {
                        "The selected pages changed before recognition started."
                    }
                    withContext(Dispatchers.IO) {
                        store.saveSession(latest.pages, host, latest.resultText, request.sessionId,
                            recognitionRunning = true, historyState = historyStateFor(latest))
                    }
                }
                val text = recognition.recognize(request.pages, request.settings) { _ -> Unit }
                if (text.isBlank()) throw IllegalStateException(
                    "Recognition returned no text. Your pages and previous text were kept.")
                currentCoroutineContext().ensureActive()
                if (request.generation != generation || request.sessionId != sessionId) return@launch
                _ui.update { it.copy(isSavingCapture = true, recognitionMessage = "Saving recognized text…") }
                currentCoroutineContext().ensureActive()
                val newEntry = withContext(NonCancellable) {
                    sessionWriteMutex.withLock {
                        if (request.generation != generation || request.sessionId != sessionId) return@withLock null
                        commitRecognition(request, text).also { resultCommitted = true }
                    }
                }
                if (newEntry != null && !request.reviseResult && !isSample &&
                    (recognitionDisclosure == null || recognitionDisclosure.acknowledged())) {
                    generateResultTitle(newEntry, request.settings.provider, request.sessionId)
                }
            } catch (cancelled: CancellationException) {
                if (!resultCommitted && request.generation == generation && request.sessionId == sessionId) {
                    _ui.update { it.copy(isRecognizing = false, recognitionDraft = "",
                        isSavingCapture = false, recognitionMessage = "Recognition cancelled.") }
                    updateSnapAvailability()
                    persist()
                }
                throw cancelled
            } catch (error: Throwable) {
                if (!resultCommitted && request.generation == generation && request.sessionId == sessionId) {
                    _ui.update { it.copy(isRecognizing = false, recognitionDraft = "", recognitionMessage = "",
                        isSavingCapture = false,
                        recognitionError = error.message ?: "Recognition failed. Your previous text is unchanged.") }
                    updateSnapAvailability()
                    persist()
                }
            }
        }
    }

    private suspend fun commitRecognition(request: RecognitionRequest, text: String): ScanHistoryEntry {
        val latest = _ui.value
        val previous = request.historyId?.let { id -> latest.history.firstOrNull { it.id == id } }
        check(request.historyId == null || previous != null) { "The saved result changed before recognition finished." }
        val title = if (request.reviseResult) latest.displayedResultTitle else fallbackTranscriptTitle(text)
        val titleEdited = previous?.titleEdited ?: (request.reviseResult && latest.latestResultDetails.titleEdited)
        val entry = previous?.copy(text = text, title = title) ?: ScanHistoryEntry(
            UUID.randomUUID().toString(), System.currentTimeMillis(), text, request.pages,
            title = title, titleEdited = titleEdited,
        )
        val history = if (previous == null) latest.history + entry else
            latest.history.map { if (it.id == previous.id) entry else it }
        val updatesLatest = !request.reviseResult || latest.selectedHistoryId == null ||
            latest.selectedHistoryId == latest.activeHistoryId
        val pendingPages = if (request.reviseResult) latest.pages else emptyList()
        val details = if (updatesLatest) ResultDetails(request.pages, title = title, titleEdited = titleEdited)
            else latest.latestResultDetails
        val newText = if (updatesLatest) text else latest.resultText
        val activeId = if (updatesLatest) entry.id else latest.activeHistoryId
        val historyState = SessionStore.HistoryState(history, true, activeId, details)
        val cleanup = withContext(Dispatchers.IO) {
            store.saveSessionAndRetirePages(pendingPages, host, newText, request.sessionId,
                recognitionRunning = false, retiredPages = emptyList(), historyState = historyState,
                resultPages = request.pages.takeIf { updatesLatest })
        }
        if (!request.reviseResult) captureGeneration++
        _ui.update { current ->
            current.copy(
                screen = AppScreen.RESULT,
                pages = pendingPages,
                thumbnails = if (request.reviseResult) current.thumbnails else emptyMap(),
                currentPageCount = pendingPages.size,
                selectedPreviewId = null,
                previewFromResult = false,
                selectedHistoryId = current.selectedHistoryId.takeIf { request.reviseResult },
                resultText = newText,
                latestResultDetails = details,
                resultThumbnails = if (request.reviseResult) current.resultThumbnails else current.thumbnails,
                history = history,
                hasEverCaptured = true,
                activeHistoryId = activeId,
                reRecognitionHintsDraft = "",
                recognitionDraft = "",
                isRecognizing = false,
                isSavingCapture = false,
                storageError = "",
                recognitionMessage = "Recognition complete.",
                recognitionError = "",
                notice = if (cleanup) "Recognition saved. Some unused originals will be cleaned up later." else "",
            )
        }
        if (!request.reviseResult) refreshResultThumbnails()
        updateSnapAvailability()
        return entry
    }

    private fun generateResultTitle(entry: ScanHistoryEntry, provider: String, expectedSession: String) {
        viewModelScope.launch {
            val title = try {
                recognition.generateTitle(entry.text, provider)?.let(::boundedTranscriptTitle)
                    ?.takeIf { it.isNotBlank() && it != entry.title } ?: return@launch
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@launch
            }
            sessionWriteMutex.withLock {
                val before = _ui.value
                if (!canUpdateGeneratedTitle(before, entry, expectedSession)) return@withLock
                val updated = before.withGeneratedTitle(entry, title)
                try {
                    withContext(Dispatchers.IO) {
                        store.saveSession(updated.pages, host, updated.resultText, expectedSession,
                            recognitionRunning = updated.isRecognizing, historyState = historyStateFor(updated))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return@withLock
                }
                _ui.update { current ->
                    if (canUpdateGeneratedTitle(current, entry, expectedSession))
                        current.withGeneratedTitle(entry, title) else current
                }
            }
        }
    }

    private fun canUpdateGeneratedTitle(state: AppUiState, entry: ScanHistoryEntry, expectedSession: String): Boolean =
        sessionId == expectedSession && !storageReadFailed && state.storageError.isBlank() &&
            !entry.titleEdited && state.history.any { it === entry } &&
            (state.activeHistoryId != entry.id || !state.latestResultDetails.titleEdited)

    private fun AppUiState.withGeneratedTitle(entry: ScanHistoryEntry, value: String): AppUiState =
        copy(history = history.map { if (it.id == entry.id) it.copy(title = value) else it },
            latestResultDetails = if (activeHistoryId == entry.id) latestResultDetails.copy(title = value)
                else latestResultDetails)

    fun cancelRecognition() {
        if (!_ui.value.isSavingCapture) recognitionJob?.cancel()
    }
    fun requestClearPages() {
        val state = _ui.value
        if (state.isSavingGallery || state.isSavingCapture || state.isRecognizing) {
            _ui.update { it.copy(notice = "Wait for the current operation to finish before clearing pages.") }
            return
        }
        if (state.pages.isEmpty()) {
            _ui.update { it.copy(notice = "There are no captured pages to clear.") }
            return
        }
        _ui.update { it.copy(showDiscardDialog = true) }
    }

    fun cancelClearPages() { _ui.update { it.copy(showDiscardDialog = false) } }

    fun confirmClearPages() {
        val before = _ui.value
        if (before.isSavingGallery || before.isSavingCapture || before.isRecognizing || storageReadFailed) return
        val retiredPages = before.pages.toList()
        if (retiredPages.isEmpty()) {
            _ui.update { it.copy(showDiscardDialog = false) }
            return
        }
        val expectedSession = sessionId
        _ui.update { it.copy(showDiscardDialog = false, isSavingCapture = true, canSnap = false,
            notice = "Clearing captured pages…") }
        viewModelScope.launch {
            try {
                currentCoroutineContext().ensureActive()
                val cleanupPending = withContext(NonCancellable) {
                    captureMutex.withLock {
                        if (expectedSession != sessionId) return@withLock null
                        sessionWriteMutex.withLock {
                            if (expectedSession != sessionId) return@withLock null
                            val latest = _ui.value
                            val retainedText = latest.resultText
                            val cleanup = withContext(Dispatchers.IO) {
                                store.saveSessionAndRetirePages(emptyList(), host, retainedText, expectedSession,
                                    recognitionRunning = false, retiredPages = retiredPages,
                                    historyState = historyStateFor(latest))
                            }
                            if (expectedSession == sessionId) {
                                captureGeneration++
                                _ui.update { it.copy(pages = emptyList(), thumbnails = emptyMap(), currentPageCount = 0,
                                    selectedPreviewId = null, screen = AppScreen.SCAN, isSavingCapture = false,
                                    storageError = "", notice = if (cleanup)
                                        "Pages cleared. Some original images will be cleaned up later." else "Pages cleared.") }
                                updateSnapAvailability()
                            }
                            cleanup
                        }
                    }
                }
                if (cleanupPending == null && expectedSession == sessionId) {
                    _ui.update { it.copy(isSavingCapture = false,
                        notice = "The scan changed before pages could be cleared.") }
                    updateSnapAvailability()
                }
            } catch (cancelled: CancellationException) {
                if (expectedSession == sessionId) _ui.update { it.copy(isSavingCapture = false) }
                throw cancelled
            } catch (error: Throwable) {
                if (expectedSession == sessionId) {
                    val detail = error.message ?: "storage error"
                    _ui.update { it.copy(isSavingCapture = false,
                        storageError = "Could not clear pages: $detail",
                        notice = "Pages and saved text were kept because the updated session could not be saved.") }
                }
            }
        }
    }

    /** Full reset retained only for damaged-storage recovery. */
    fun requestNewScan() {
        if (_ui.value.isSavingGallery) {
            _ui.update { it.copy(notice = "Wait for the Gallery save to finish before starting a new scan.") }
            return
        }
        _ui.update { it.copy(showDiscardDialog = true) }
    }
    fun cancelNewScan() { _ui.update { it.copy(showDiscardDialog = false) } }
    fun confirmNewScan() {
        if (_ui.value.isSavingGallery || _ui.value.isSavingCapture) return
        _ui.update { it.copy(showDiscardDialog = false, isSavingCapture = true, canSnap = false,
            isRecognizing = false, recognitionDraft = "", recognitionMessage = "", recognitionError = "",
            notice = "Starting a new scan…") }
        generation++
        captureGeneration++
        recognitionJob?.cancel()
        dismissRecognitionDisclosure()
        val nextSession = UUID.randomUUID().toString()
        viewModelScope.launch {
            try {
                withContext(NonCancellable) {
                    captureMutex.withLock {
                        sessionWriteMutex.withLock {
                            val resetOutcome = withContext(Dispatchers.IO) {
                                val cleanup = store.resetSavedSession(host, nextSession)
                                cleanup to store.loadSession()
                            }
                            val cleanupPending = resetOutcome.first
                            val persistedReset = resetOutcome.second
                            check(persistedReset.storageError == null) {
                                persistedReset.storageError ?: "The reset session could not be verified."
                            }
                            sessionId = nextSession
                            storageReadFailed = false
                            _ui.update { it.copy(pages = emptyList(), thumbnails = emptyMap(), currentPageCount = 0,
                                resultText = persistedReset.resultText, latestResultDetails = persistedReset.resultDetails,
                                resultThumbnails = emptyMap(), selectedHistoryId = null, selectedPreviewId = null,
                                previewFromResult = false, reRecognitionHintsDraft = "", screen = AppScreen.SCAN,
                                history = persistedReset.history, hasEverCaptured = persistedReset.hasEverCaptured,
                                activeHistoryId = persistedReset.activeHistoryId,
                                isSavingCapture = false, storageError = "", notice = if (cleanupPending)
                                    "New scan started. Some originals will be cleaned up later." else "New scan started.") }
                        }
                    }
                }
                updateSnapAvailability()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                storageReadFailed = true
                _ui.update { it.copy(isSavingCapture = false, storageError = "Could not reset saved scan: ${error.message ?: "storage error"}",
                    notice = "The previous scan was kept because the reset could not be saved.") }
            }
        }
    }

    fun clearNotice() { _ui.update { it.copy(notice = "") } }

    private fun persist() {
        if (storageReadFailed) return
        viewModelScope.launch {
            try {
                sessionWriteMutex.withLock {
                    if (storageReadFailed) return@withLock
                    val snapshot = _ui.value
                    val expectedSession = sessionId
                    withContext(Dispatchers.IO) {
                        store.saveSession(snapshot.pages, host, snapshot.resultText, expectedSession,
                            snapshot.isRecognizing, historyState = historyStateFor(snapshot))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _ui.update { it.copy(storageError = "Could not save scan state: ${error.message ?: "storage error"}",
                    notice = "Could not save scan state. Captured originals are preserved.", canSnap = false) }
            }
        }
    }

    private fun refreshThumbnails(pages: List<CapturedPage>) {
        val expectedGeneration = captureGeneration
        val expectedIds = pages.map { it.id }.toSet()
        viewModelScope.launch(Dispatchers.IO) {
            val thumbnails = pages.mapNotNull { page ->
                decodeFile(page.path, 320)?.let { page.id to it }
            }.toMap()
            if (expectedGeneration == captureGeneration && expectedIds == _ui.value.pages.map { it.id }.toSet())
                _ui.update { it.copy(thumbnails = thumbnails) }
        }
    }

    private fun refreshResultThumbnails() {
        resultThumbnailJob?.cancel()
        val pages = _ui.value.resultPages
        if (pages.isEmpty()) return
        resultThumbnailJob = viewModelScope.launch {
            val thumbnails = withContext(Dispatchers.IO) {
                pages.mapNotNull { page -> decodeFile(page.path, 320)?.let { page.id to it } }.toMap()
            }
            _ui.update { if (it.resultPages == pages) it.copy(resultThumbnails = thumbnails) else it }
        }
    }

    suspend fun loadPreview(pageId: String): Bitmap? {
        val page = _ui.value.pageById(pageId) ?: return null
        return withContext(Dispatchers.IO) { decodeFile(page.path, 2048) }
    }

    override fun onCleared() {
        super.onCleared()
        mirrorForeground = false
        mirrorGeneration++
        retryJob?.cancel()
        discoveryJob?.cancel()
        mirrorJob?.cancel()
        // A running request is marked in state so a process restart never repeats it silently.
    }

    private fun decodeFile(path: String, maxSide: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val sample = sampleSize(bounds.outWidth, bounds.outHeight, maxSide)
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    private fun decodeBytes(bytes: ByteArray, maxSide: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxSide) })
    }.getOrNull()

    private fun sampleSize(width: Int, height: Int, maxSide: Int): Int {
        var sample = 1
        while (width / sample > maxSide * 2 || height / sample > maxSide * 2) sample *= 2
        return sample
    }

    companion object {
        private const val FRAME_FRESH_MS = 5_000L
        private const val MIRROR_RETRY_BASE_MS = 3_000L
        private const val MIRROR_RETRY_MAX_MS = 10_000L
        private const val MAX_API_KEY_LENGTH = 4096
    }
}
