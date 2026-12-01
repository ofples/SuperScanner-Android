package tools.supernote.scan

import android.app.Activity
import android.Manifest
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DateFormat
import java.util.Date
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.runtime.snapshotFlow
import kotlin.math.roundToInt

private data class CaptureFlightRequest(val token: Long, val pageId: String)
private data class CaptureFlight(
    val token: Long,
    val bitmap: android.graphics.Bitmap,
    val source: Rect,
    val destination: Rect,
)
private data class CaptureLayoutBounds(
    val root: Rect?,
    val preview: Rect?,
    val thumbnail: Rect?,
)

private fun Rect.isContainedIn(bounds: Rect): Boolean =
    left >= bounds.left && top >= bounds.top && right <= bounds.right && bottom <= bounds.bottom

private fun Rect.intersects(bounds: Rect): Boolean =
    left < bounds.right && right > bounds.left && top < bounds.bottom && bottom > bounds.top

private fun LayoutCoordinates.rectInRoot(): Rect {
    val position = positionInRoot()
    return Rect(position.x, position.y, position.x + size.width, position.y + size.height)
}

private enum class ActionIcon { SETTINGS, LINK, CLOSE, BACK, DELETE, DEVICE, MORE, EDIT }

@Composable
private fun ActionIconButton(
    onClick: () -> Unit,
    icon: ActionIcon,
    description: String,
    tag: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val tint = MaterialTheme.colorScheme.onSurface
    Box(modifier.size(48.dp).clip(RoundedCornerShape(50))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = description }
        .testTag(tag), contentAlignment = Alignment.Center) {
        if (icon == ActionIcon.LINK || icon == ActionIcon.EDIT) {
            Icon(painterResource(if (icon == ActionIcon.EDIT) R.drawable.ic_material_edit else R.drawable.ic_material_link), contentDescription = null,
                modifier = Modifier.size(24.dp), tint = tint)
        } else Canvas(Modifier.size(24.dp)) {
            val scale = size.minDimension / 24f
            val center = Offset(size.width / 2f, size.height / 2f)
            val stroke = 2f * scale
            fun point(x: Float, y: Float) = Offset(x * scale, y * scale)
            when (icon) {
                ActionIcon.LINK -> Unit
                ActionIcon.SETTINGS -> {
                    val gear = Path()
                    repeat(32) { index ->
                        val angle = (2.0 * PI * index / 32.0) - PI / 2.0
                        val radius = if (index % 4 < 2) 7.5f * scale else 10.5f * scale
                        val x = center.x + cos(angle).toFloat() * radius
                        val y = center.y + sin(angle).toFloat() * radius
                        if (index == 0) gear.moveTo(x, y) else gear.lineTo(x, y)
                    }
                    gear.close()
                    drawPath(gear, tint, style = Stroke(stroke))
                    drawCircle(tint, 3.2f * scale, center, style = Stroke(stroke))
                }
                ActionIcon.CLOSE -> {
                    drawLine(tint, point(6f, 6f), point(18f, 18f), strokeWidth = stroke)
                    drawLine(tint, point(18f, 6f), point(6f, 18f), strokeWidth = stroke)
                }
                ActionIcon.BACK -> {
                    drawLine(tint, point(19f, 12f), point(5f, 12f), strokeWidth = stroke)
                    drawLine(tint, point(5f, 12f), point(11f, 6f), strokeWidth = stroke)
                    drawLine(tint, point(5f, 12f), point(11f, 18f), strokeWidth = stroke)
                }
                ActionIcon.DELETE -> {
                    drawRoundRect(tint, point(6f, 8f), Size(12f * scale, 12f * scale),
                        CornerRadius(2f * scale), style = Stroke(stroke))
                    drawLine(tint, point(4f, 6f), point(20f, 6f), strokeWidth = stroke)
                    drawLine(tint, point(9f, 4f), point(15f, 4f), strokeWidth = stroke)
                    drawLine(tint, point(10f, 11f), point(10f, 17f), strokeWidth = stroke)
                    drawLine(tint, point(14f, 11f), point(14f, 17f), strokeWidth = stroke)
                }
                ActionIcon.DEVICE -> {
                    drawRoundRect(tint, point(3f, 5f), Size(13f * scale, 10f * scale),
                        CornerRadius(1.5f * scale), style = Stroke(stroke))
                    drawLine(tint, point(7f, 18f), point(13f, 18f), strokeWidth = stroke)
                    drawLine(tint, point(10f, 15f), point(10f, 18f), strokeWidth = stroke)
                    drawRoundRect(tint, point(16f, 9f), Size(6f * scale, 11f * scale),
                        CornerRadius(1.2f * scale), style = Stroke(stroke))
                }
                ActionIcon.MORE -> {
                    listOf(5f, 12f, 19f).forEach { x -> drawCircle(tint, 1.8f * scale, point(x, 12f)) }
                }
                ActionIcon.EDIT -> Unit
            }
        }
    }
}

@Composable
private fun CaptureFlightOverlay(flight: CaptureFlight, progress: Float, viewport: Rect) {
    val left = flight.source.left + (flight.destination.left - flight.source.left) * progress
    val top = flight.source.top + (flight.destination.top - flight.source.top) * progress
    val widthPx = flight.source.width + (flight.destination.width - flight.source.width) * progress
    val heightPx = flight.source.height + (flight.destination.height - flight.source.height) * progress
    val density = LocalDensity.current
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.absoluteOffset { IntOffset((left - viewport.left).roundToInt(), (top - viewport.top).roundToInt()) }
            .size(with(density) { widthPx.toDp() }, with(density) { heightPx.toDp() })
            .shadow(8.dp, shape)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .zIndex(8f)
            .testTag("capture_flight_image"),
    ) {
        Image(flight.bitmap.asImageBitmap(), contentDescription = null,
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
}

class MainActivity : ComponentActivity() {
    private val appViewModel by viewModels<AppViewModel>()
    private val nativeLinkViewModel by viewModels<NativeLinkViewModel> { NativeLinkViewModel.factory(application) }
    private var signInActivityResumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val sampleLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) appViewModel.markCaptureExperience()
        }
        setContent {
            ScannerApp(
                appViewModel,
                nativeLinkVm = nativeLinkViewModel,
                openSample = { sampleLauncher.launch(Intent(this, SampleScanActivity::class.java)) },
            )
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                appViewModel.browser.collect { uri ->
                    try {
                        SignInBrowser.launch(this@MainActivity, uri,
                            beforeLaunch = { appViewModel.setAppForeground(false) },
                            stillRequested = { appViewModel.ui.value.isSigningIn })
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        appViewModel.failBrowserLaunch(error)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        signInActivityResumed = true
        appViewModel.setAppForeground(hasWindowFocus())
    }

    override fun onPause() {
        signInActivityResumed = false
        appViewModel.setAppForeground(false)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        appViewModel.setAppForeground(signInActivityResumed && hasFocus)
    }

    override fun onStart() {
        super.onStart()
        appViewModel.resumeMirror()
        if (appViewModel.ui.value.screen == AppScreen.CLIPBOARD) nativeLinkViewModel.enterScreen()
    }

    override fun onStop() {
        nativeLinkViewModel.onBackground()
        appViewModel.pauseMirror()
        super.onStop()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScannerApp(
    vm: AppViewModel,
    clipboardVm: ClipboardViewModel? = null,
    nativeLinkVm: NativeLinkViewModel? = null,
    openSample: (() -> Unit)? = null,
    exitSample: (() -> Unit)? = null,
    nextSamplePage: (() -> Unit)? = null,
) {
    val state by vm.ui.collectAsState()
    val context = LocalContext.current
    val sampleMode = vm.isSample || exitSample != null
    val coroutineScope = rememberCoroutineScope()
    var showPrivacy by remember { mutableStateOf(false) }
    var pendingGalleryPageId by remember { mutableStateOf<String?>(null) }
    var sharingPageId by remember { mutableStateOf<String?>(null) }
    var pageShareError by remember { mutableStateOf("") }
    var pageShareJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var pageShareGeneration by remember { mutableStateOf(0) }
    LaunchedEffect(state.screen, state.selectedPreviewId) {
        if (state.screen != AppScreen.PREVIEW || state.selectedPreviewId != sharingPageId) {
            pageShareGeneration++
            pageShareJob?.cancel()
            pageShareJob = null
            sharingPageId = null
        }
    }
    val shareOriginal: (String) -> Unit = { pageId ->
        val page = state.previewPages.firstOrNull { it.id == pageId }
        if (page != null && sharingPageId == null) {
            sharingPageId = pageId
            pageShareError = ""
            val requestGeneration = ++pageShareGeneration
            pageShareJob = coroutineScope.launch {
                try {
                    CaptureSharer.share(context, page, canLaunch = {
                        requestGeneration == pageShareGeneration &&
                            vm.ui.value.screen == AppScreen.PREVIEW && vm.ui.value.selectedPreviewId == pageId
                    })
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    if (vm.ui.value.screen == AppScreen.PREVIEW && vm.ui.value.selectedPreviewId == pageId)
                        pageShareError = error.message ?: "Could not prepare the original image for sharing."
                } finally {
                    if (requestGeneration == pageShareGeneration) {
                        if (sharingPageId == pageId) sharingPageId = null
                        pageShareJob = null
                    }
                }
            }
        }
    }
    val cancelOriginalShare: () -> Unit = {
        if (sharingPageId != null) {
            pageShareGeneration++
            pageShareJob?.cancel()
            pageShareJob = null
            sharingPageId = null
        }
    }
    val galleryPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val pageId = pendingGalleryPageId
        pendingGalleryPageId = null
        if (pageId != null) {
            if (granted) vm.savePageToGallery(pageId) else vm.galleryPermissionDenied(pageId)
        }
    }
    val requestGallerySave: (String) -> Unit = { pageId ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
            vm.savePageToGallery(pageId)
        } else {
            pendingGalleryPageId = pageId
            galleryPermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
    val leaveClipboard: () -> Unit = {
        clipboardVm?.cancelOperation()
        nativeLinkVm?.leaveScreen()
        vm.closeClipboard()
    }
    var immersiveViewer by rememberSaveable { mutableStateOf(false) }
    val activity = remember(context) { context.findActivity() }
    val systemBars = remember(activity) {
        activity?.let { WindowInsetsControllerCompat(it.window, it.window.decorView) }
    }
    LaunchedEffect(state.screen) {
        if (state.screen != AppScreen.PREVIEW) immersiveViewer = false
    }
    LaunchedEffect(systemBars, state.screen, immersiveViewer) {
        systemBars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (state.screen == AppScreen.PREVIEW && immersiveViewer) {
            systemBars?.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            systemBars?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(systemBars) {
        onDispose { systemBars?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    BackHandler(enabled = state.screen != AppScreen.SCAN) {
        when (state.screen) {
            AppScreen.RESULT -> vm.openScanFromResult()
            AppScreen.HISTORY -> vm.closeHistory()
            AppScreen.SETTINGS -> vm.cancelSettings()
            AppScreen.PREVIEW -> if (immersiveViewer) immersiveViewer = false else vm.closePreview()
            AppScreen.CLIPBOARD -> leaveClipboard()
            AppScreen.SCAN -> Unit
        }
    }
    BackHandler(enabled = sampleMode && state.screen == AppScreen.SCAN) { exitSample?.invoke() }

    SupernoteTheme {
        Scaffold(
            topBar = {
                if (state.screen !in setOf(AppScreen.SCAN, AppScreen.PREVIEW)) TopAppBar(
                    title = { Text(when (state.screen) {
                        AppScreen.SCAN -> if (sampleMode) "Sample scan" else "SuperScanner"
                        AppScreen.RESULT -> "Recognized text"
                        AppScreen.HISTORY -> "Scan history"
                        AppScreen.SETTINGS -> "Settings"
                        AppScreen.PREVIEW -> "Page ${state.pages.indexOfFirst { it.id == state.selectedPreviewId } + 1}"
                        AppScreen.CLIPBOARD -> if (nativeLinkVm != null) "Supernote Linking" else "Clipboard"
                    }) },
                    navigationIcon = {
                        when (state.screen) {
                            AppScreen.HISTORY -> ActionIconButton(onClick = vm::closeHistory,
                                icon = ActionIcon.BACK, description = "Back to scan", tag = "history_back")
                            AppScreen.RESULT -> ActionIconButton(onClick = vm::backFromResult,
                                icon = ActionIcon.BACK,
                                description = if (state.selectedHistoryId != null) "Back to history" else "Back to scan",
                                tag = "back_to_scan")
                            AppScreen.SETTINGS -> ActionIconButton(onClick = vm::cancelSettings,
                                icon = ActionIcon.BACK, description = "Back from settings", tag = "settings_back",
                                enabled = !state.isSavingSettings)
                            AppScreen.CLIPBOARD -> ActionIconButton(onClick = leaveClipboard,
                                icon = ActionIcon.BACK,
                                description = if (nativeLinkVm != null) "Back from Supernote Linking" else "Back from clipboard",
                                tag = "clipboard_back")
                            else -> Unit
                        }
                    },
                    actions = {
                        if (!sampleMode && state.screen in setOf(AppScreen.SCAN, AppScreen.RESULT, AppScreen.SETTINGS)) {
                            ActionIconButton(onClick = {
                                vm.openClipboard()
                                nativeLinkVm?.enterScreen()
                            }, icon = ActionIcon.LINK,
                                description = if (nativeLinkVm != null) "Open Supernote Linking" else "Open clipboard bridge",
                                tag = if (nativeLinkVm != null) "open_native_link" else "open_clipboard")
                        }
                    }
                )
            }
        ) { insets ->
            Surface(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets), color = MaterialTheme.colorScheme.background) {
                when (state.screen) {
                    AppScreen.SCAN -> ScanScreen(state, vm, openSample, sampleMode, nextSamplePage,
                        nativeLinkAvailable = nativeLinkVm != null,
                        onExitSample = { exitSample?.invoke() }, onOpenLink = {
                            vm.openClipboard()
                            nativeLinkVm?.enterScreen()
                        }, onOpenHistory = vm::openHistory)
                    AppScreen.RESULT -> ResultScreen(state, vm, context)
                    AppScreen.HISTORY -> HistoryScreen(state, vm)
                    AppScreen.SETTINGS -> SettingsScreen(state, vm, onPrivacyClick = { showPrivacy = true })
                    AppScreen.PREVIEW -> PagePreview(state, vm, requestGallerySave, shareOriginal,
                        sharingPageId != null, pageShareError, immersiveViewer,
                        onImmersiveChanged = { immersiveViewer = it },
                        onPageSwipeStarted = cancelOriginalShare)
                    AppScreen.CLIPBOARD -> if (nativeLinkVm != null) {
                        NativeLinkScreen(nativeLinkVm)
                    } else if (clipboardVm != null) {
                        ClipboardScreen(clipboardVm, context, state.resultText) {
                            vm.decodeClipboardPairingCode(clipboardVm::acceptScannedPairingCode)
                        }
                    } else {
                        Text("Clipboard bridge is unavailable.")
                    }
                }
            }
        }

    state.showDiscardDialog.let { show ->
        if (show) AlertDialog(
            onDismissRequest = { if (state.storageError.isNotBlank()) vm.cancelNewScan() else vm.cancelClearPages() },
            title = { Text(if (state.storageError.isNotBlank()) "Discard damaged scan?" else "Clear captured pages?") },
            text = { Text(if (state.storageError.isNotBlank())
                "The saved session could not be read. Starting fresh clears saved page files."
            else "This removes all captured pages from this scan.") },
            confirmButton = { TextButton(onClick = { if (state.storageError.isNotBlank()) vm.confirmNewScan() else vm.confirmClearPages() }) {
                Text(if (state.storageError.isNotBlank()) "Discard damaged scan and start fresh" else "Clear pages")
            } },
            dismissButton = { TextButton(onClick = { if (state.storageError.isNotBlank()) vm.cancelNewScan() else vm.cancelClearPages() }) { Text("Cancel") } },
        )
    }
    if (state.showRecognitionDisclosure) {
        val billingText = if (state.settings.provider == "chatgpt")
            "Processing may use your ChatGPT plan allowance."
        else "Processing is billed to your OpenAI API account."
        AlertDialog(
            onDismissRequest = vm::dismissRecognitionDisclosure,
            title = { Text("Send pages to OpenAI?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("OpenAI receives the selected images and your recognition instructions to transcribe the pages. After saving a new scan, the app may send a short excerpt of the transcript to suggest a title. $billingText")
                    TextButton(onClick = { showPrivacy = true }, modifier = Modifier.testTag("privacy_from_disclosure")) {
                        Text("Privacy policy")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = vm::confirmRecognitionDisclosure,
                    modifier = Modifier.testTag("recognition_disclosure_continue")) { Text("Continue") }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissRecognitionDisclosure,
                    modifier = Modifier.testTag("recognition_disclosure_cancel")) { Text("Cancel") }
            },
        )
    }
    if (showPrivacy) PrivacyPolicyDialog(onClose = { showPrivacy = false })
    if (state.isRecognizing) AlertDialog(
        onDismissRequest = { if (!state.isSavingCapture) vm.cancelRecognition() },
        title = { Text("Recognizing pages") },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Text(if (state.isSavingCapture) "Saving recognized text…"
                    else state.recognitionMessage.ifBlank { "Recognizing pages…" })
            }
        },
        confirmButton = {
            TextButton(onClick = vm::cancelRecognition, enabled = !state.isSavingCapture,
                modifier = Modifier.testTag("recognition_cancel")) { Text("Cancel") }
        },
        modifier = Modifier.testTag("recognition_progress"),
    )
    if (state.showPlanWelcome) {
        AlertDialog(
            onDismissRequest = vm::dismissPlanWelcome,
            title = { Text("Using your ChatGPT plan") },
            text = { Text("Eligible recognition requests use your ChatGPT plan or available credits. Manage usage in ChatGPT settings.") },
            confirmButton = { TextButton(onClick = vm::dismissPlanWelcome, modifier = Modifier.testTag("plan_welcome_done")) { Text("Got it") } },
        )
    }
    state.showDeletePageId?.let { id ->
        val pageNumber = state.pages.indexOfFirst { it.id == id } + 1
        AlertDialog(
            onDismissRequest = vm::cancelDeletePage,
            title = { Text(if (pageNumber > 0) "Delete page $pageNumber?" else "Delete page?") },
            confirmButton = { TextButton(onClick = vm::confirmDeletePage) { Text("Delete") } },
            dismissButton = { TextButton(onClick = vm::cancelDeletePage) { Text("Cancel") } },
        )
    }
    if (state.showDeviceChooser) AlertDialog(
        onDismissRequest = vm::dismissDeviceChooser,
        title = { Text("Choose a Supernote") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.discoveredHosts.forEachIndexed { index, host ->
                    OutlinedButton(onClick = { vm.chooseDiscoveredHost(host) }, modifier = Modifier.fillMaxWidth()
                        .testTag("device_choice_$index")) { Text(host) }
                }
            }
        },
        confirmButton = { TextButton(onClick = vm::dismissDeviceChooser) { Text("Cancel") } },
    )
    }
}

@Composable
private fun ScanScreen(
    state: AppUiState,
    vm: AppViewModel,
    openSample: (() -> Unit)?,
    sampleMode: Boolean,
    nextSamplePage: (() -> Unit)?,
    nativeLinkAvailable: Boolean,
    onExitSample: () -> Unit,
    onOpenLink: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    var scanMenuExpanded by rememberSaveable { mutableStateOf(false) }
    val pageListState = rememberLazyListState()
    val density = LocalDensity.current
    val lastSeenCaptureToken = remember { mutableStateOf(state.captureFeedbackToken) }
    val captureFlash = remember { Animatable(0f) }
    val flightProgress = remember { Animatable(0f) }
    var captureFeedback by remember { mutableStateOf("") }
    var captureFlightRequest by remember { mutableStateOf<CaptureFlightRequest?>(null) }
    var activeCaptureFlight by remember { mutableStateOf<CaptureFlight?>(null) }
    val rootBounds = remember { mutableStateOf<Rect?>(null) }
    val previewBounds = remember { mutableStateOf<Rect?>(null) }
    val thumbnailBounds = remember { mutableStateMapOf<String, Rect>() }
    var draggedPageId by remember { mutableStateOf<String?>(null) }
    var dragPointerX by remember { mutableStateOf(0f) }
    var dragPointerY by remember { mutableStateOf(0f) }
    var dragGrabOffsetY by remember { mutableStateOf(0f) }
    var pendingPageOrder by remember { mutableStateOf<List<String>?>(null) }
    val pageIds = state.pages.map { it.id }
    LaunchedEffect(state.captureFeedbackToken) {
        val token = state.captureFeedbackToken
        if (token <= lastSeenCaptureToken.value) return@LaunchedEffect
        lastSeenCaptureToken.value = token
        captureFeedback = "Page ${state.currentPageCount} saved."
        captureFlightRequest = state.captureFeedbackPageId?.let { CaptureFlightRequest(token, it) }
        if (ValueAnimator.areAnimatorsEnabled()) {
            captureFlash.snapTo(0.12f)
            captureFlash.animateTo(0f, animationSpec = tween(durationMillis = 180))
        } else {
            captureFlash.snapTo(0f)
        }
        delay(2_400)
        if (state.captureFeedbackToken == token) captureFeedback = ""
    }
    val flightRequest = captureFlightRequest
    LaunchedEffect(flightRequest, state.screen, state.isRecognizing, state.showRecognitionDisclosure, pageIds) {
        val request = flightRequest ?: return@LaunchedEffect
        try {
            if (state.screen != AppScreen.SCAN || state.isRecognizing || state.showRecognitionDisclosure ||
                !ValueAnimator.areAnimatorsEnabled() || pageListState.isScrollInProgress) {
                return@LaunchedEffect
            }
            val bitmap = withTimeoutOrNull(700) {
                vm.ui.first { it.thumbnails.containsKey(request.pageId) }.thumbnails[request.pageId]
            } ?: return@LaunchedEffect
            if (pageListState.isScrollInProgress) return@LaunchedEffect
            val currentPages = vm.ui.value.pages
            val targetIndex = currentPages.indexOfFirst { it.id == request.pageId }
            if (targetIndex < 0) return@LaunchedEffect
            val visibleTarget = pageListState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == request.pageId }
            if (visibleTarget == null || visibleTarget.offset < pageListState.layoutInfo.viewportStartOffset ||
                visibleTarget.offset + visibleTarget.size > pageListState.layoutInfo.viewportEndOffset) {
                pageListState.animateScrollToItem(targetIndex)
            }
            val bounds = withTimeoutOrNull(650) {
                snapshotFlow {
                    CaptureLayoutBounds(rootBounds.value, previewBounds.value,
                        thumbnailBounds[request.pageId])
                }.first { it.root != null && it.preview != null && it.thumbnail != null }
            } ?: return@LaunchedEffect
            val viewport = bounds.root ?: return@LaunchedEffect
            val thumbnail = bounds.thumbnail ?: return@LaunchedEffect
            if (!thumbnail.isContainedIn(viewport) || pageListState.isScrollInProgress) return@LaunchedEffect
            val root = bounds.root ?: return@LaunchedEffect
            val source = bounds.preview ?: return@LaunchedEffect
            val destination = bounds.thumbnail ?: return@LaunchedEffect
            if (!source.intersects(root) || !destination.isContainedIn(root) ||
                pageListState.layoutInfo.visibleItemsInfo.none { it.key == request.pageId }) return@LaunchedEffect

            activeCaptureFlight = CaptureFlight(request.token, bitmap, source, destination)
            flightProgress.snapTo(0f)
            flightProgress.animateTo(1f, animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing))
        } finally {
            if (activeCaptureFlight?.token == request.token) activeCaptureFlight = null
            if (captureFlightRequest?.token == request.token) captureFlightRequest = null
        }
    }
    LaunchedEffect(pendingPageOrder, pageIds, state.isSavingCapture, state.storageError) {
        val pending = pendingPageOrder ?: return@LaunchedEffect
        if (pageIds.toSet() != pending.toSet() || pageIds == pending ||
            (!state.isSavingCapture && !vm.ui.value.isSavingCapture)) {
            pendingPageOrder = null
        }
    }
    LaunchedEffect(pageIds) {
        val currentIds = pageIds.toSet()
        thumbnailBounds.keys.filterNot(currentIds::contains).forEach(thumbnailBounds::remove)
    }
    LaunchedEffect(pageListState.isScrollInProgress) {
        if (pageListState.isScrollInProgress) activeCaptureFlight = null
    }
    val pagesById = state.pages.associateBy { it.id }
    val displayedPages = pendingPageOrder?.mapNotNull(pagesById::get) ?: state.pages
    val reorderEnabled = !state.isSavingCapture && !state.isSavingGallery && !state.isRecognizing && state.storageError.isBlank()

    LaunchedEffect(draggedPageId, reorderEnabled) {
        if (draggedPageId == null || !reorderEnabled) return@LaunchedEffect
        val edge = with(density) { 56.dp.toPx() }
        while (draggedPageId != null) {
            val layout = pageListState.layoutInfo
            val direction = when {
                dragPointerX < layout.viewportStartOffset + edge -> -1f
                dragPointerX > layout.viewportEndOffset - edge -> 1f
                else -> 0f
            }
            if (direction != 0f) pageListState.scrollBy(direction * 18f)
            delay(16)
        }
    }

    fun finishPageDrag(pageId: String) {
        if (draggedPageId != pageId) return
        val pages = vm.ui.value.pages
        val currentIndex = pages.indexOfFirst { it.id == pageId }
        if (currentIndex >= 0 && reorderEnabled) {
            val others = pageListState.layoutInfo.visibleItemsInfo
                .filter { item -> item.index in pages.indices && pages[item.index].id != pageId }
                .sortedBy { it.index }
            val before = others.lastOrNull { item -> item.offset + item.size / 2f < dragPointerX }
            fun normalizedIndex(index: Int) = index - if (index > currentIndex) 1 else 0
            val after = others.firstOrNull { item -> item.offset + item.size / 2f >= dragPointerX }
            val targetIndex = when {
                after != null -> normalizedIndex(after.index)
                before != null -> normalizedIndex(before.index) + 1
                else -> currentIndex
            }.coerceIn(0, pages.lastIndex)
            if (targetIndex != currentIndex) {
                val orderedIds = pages.map { it.id }.toMutableList()
                orderedIds.removeAt(currentIndex)
                orderedIds.add(targetIndex.coerceAtMost(orderedIds.size), pageId)
                if (vm.reorderPages(orderedIds)) pendingPageOrder = orderedIds
            }
        }
        draggedPageId = null
        dragPointerX = 0f
        dragPointerY = 0f
        dragGrabOffsetY = 0f
    }

    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()
        .onGloballyPositioned { rootBounds.value = it.rectInRoot() }) {
        val landscape = maxWidth > maxHeight
        val statusBar: @Composable (Modifier, Boolean) -> Unit = { modifier, compact ->
            Row(modifier.height(if (compact) 44.dp else 48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (sampleMode) ActionIconButton(onClick = onExitSample, icon = ActionIcon.BACK,
                    description = "Exit sample scan", tag = "exit_sample_scan")
                Text(if (sampleMode && compact) "Sample" else if (sampleMode) "Offline sample" else state.connectionMessage,
                    Modifier.weight(1f).semantics {
                        contentDescription = if (sampleMode) "Offline sample" else "Mirror connection status: ${state.connectionMessage}"
                    }, style = MaterialTheme.typography.labelLarge, maxLines = 1,
                    color = if (state.canSnap) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                if (sampleMode && nextSamplePage != null) {
                    OutlinedButton(onClick = nextSamplePage, enabled = state.canSnap,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("next_sample_page")) { Text(if (compact) "Next example" else "Next sample page") }
                }
                if (!sampleMode && !state.isConnected && !state.isDiscovering && state.discoveredHosts.size > 1) {
                    ActionIconButton(onClick = vm::showDeviceChooser, icon = ActionIcon.DEVICE,
                        description = "Choose a Supernote", tag = "choose_device")
                }
                if (!sampleMode) {
                    Box {
                        ActionIconButton(onClick = { scanMenuExpanded = true }, icon = ActionIcon.MORE,
                            description = "More scan actions", tag = "scan_overflow")
                        DropdownMenu(expanded = scanMenuExpanded, onDismissRequest = { scanMenuExpanded = false }) {
                            if (state.pages.isNotEmpty()) DropdownMenuItem(
                                text = { Text("New scan") }, leadingIcon = {
                                    Icon(painterResource(R.drawable.ic_material_document_scanner), contentDescription = null)
                                }, onClick = {
                                    scanMenuExpanded = false
                                    vm.requestClearPages()
                                }, enabled = !state.isSavingCapture && !state.isRecognizing &&
                                    !state.isSavingGallery && state.storageError.isBlank(),
                                modifier = Modifier.testTag("new_scan_menu"))
                            DropdownMenuItem(text = { Text("Scan history") }, leadingIcon = {
                                Icon(painterResource(R.drawable.ic_material_history), contentDescription = null)
                            }, onClick = {
                                scanMenuExpanded = false; onOpenHistory()
                            }, modifier = Modifier.testTag("history_button"))
                            DropdownMenuItem(text = { Text("Settings") }, leadingIcon = {
                                Icon(painterResource(R.drawable.ic_material_settings), contentDescription = null)
                            }, onClick = {
                                scanMenuExpanded = false; vm.openSettings()
                            }, modifier = Modifier.testTag("open_settings"))
                            DropdownMenuItem(text = { Text(if (nativeLinkAvailable) "Supernote Linking" else "Clipboard bridge") }, leadingIcon = {
                                Icon(painterResource(R.drawable.ic_material_link), contentDescription = null)
                            }, onClick = {
                                scanMenuExpanded = false; onOpenLink()
                            }, modifier = Modifier.testTag(if (nativeLinkAvailable) "open_native_link" else "open_clipboard"))
                        }
                    }
                }
            }
        }
        val livePreview: @Composable (Modifier) -> Unit = { modifier ->
            Box(modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                .onGloballyPositioned { previewBounds.value = it.rectInRoot() }
                .semantics { contentDescription = "Live Supernote screen preview" }, contentAlignment = Alignment.Center) {
                state.livePreview?.let { bitmap ->
                    Image(bitmap.asImageBitmap(), contentDescription = "Latest mirror frame",
                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                } ?: Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val showSample = !sampleMode && !state.hasEverCaptured && state.pages.isEmpty() && openSample != null
                    if (showSample) {
                        Text("Turn on Screen Mirroring on the same Wi-Fi.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                        OutlinedButton(onClick = openSample, modifier = Modifier.testTag("try_sample_scan")) {
                            Text("Try a sample scan")
                        }
                    } else {
                        Text("Waiting for Supernote", style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Turn on Screen Mirroring on the same Wi-Fi.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (captureFlash.value > 0f) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = captureFlash.value))
                        .clearAndSetSemantics { })
                }
            }
        }
        val captureControls: @Composable (Modifier, Boolean) -> Unit = { modifier, compact ->
            Row(modifier.height(if (compact) 68.dp else 72.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    Text("${state.pages.size} ${if (state.pages.size == 1) "page" else "pages"}",
                        Modifier.semantics { contentDescription = "${state.pages.size} captured pages" },
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
                        maxLines = 1)
                }
                val snapEnabled = state.canSnap && !state.isSavingCapture && !state.isRecognizing &&
                    !state.isSavingGallery && state.storageError.isBlank()
                Box(Modifier.size(if (compact) 64.dp else 72.dp).clip(RoundedCornerShape(50))
                    .semantics { contentDescription = "Snap current page" }.testTag("snap_button")
                    .clickable(role = Role.Button, enabled = snapEnabled, onClick = vm::snap),
                    contentAlignment = Alignment.Center) {
                    val shutterColor = if (snapEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                    Box(Modifier.size(if (compact) 58.dp else 64.dp).background(shutterColor, RoundedCornerShape(50)),
                        contentAlignment = Alignment.Center) {
                        val shutterCenter = if (snapEnabled) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.surfaceVariant
                        Box(Modifier.size(if (compact) 46.dp else 52.dp).background(shutterCenter, RoundedCornerShape(50)))
                    }
                    if (state.isSavingCapture) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    if (state.pages.isNotEmpty()) {
                        Button(onClick = { state.pages.lastOrNull()?.let { vm.openPage(it.id) } },
                            enabled = !state.isRecognizing && !state.isSavingCapture &&
                                !state.isSavingGallery && state.storageError.isBlank(),
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier.size(48.dp).semantics {
                                contentDescription = "Review captured pages"
                            }.testTag("recognize_button"),
                            shape = RoundedCornerShape(16.dp)) {
                            Icon(painterResource(R.drawable.ic_material_arrow_forward), contentDescription = null,
                                modifier = Modifier.size(24.dp))
                        }
                    }
                }
            }
        }
        val auxiliary: @Composable (Modifier, Boolean) -> Unit = { modifier, _ ->
            Box(modifier.height(20.dp), contentAlignment = Alignment.CenterStart) {
                if (captureFeedback.isNotBlank()) {
                    Spacer(Modifier.size(1.dp).semantics {
                        contentDescription = captureFeedback
                        liveRegion = LiveRegionMode.Polite
                    }.testTag("capture_feedback"))
                } else if (sampleMode) {
                    Text("No account or network needed.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                        modifier = Modifier.semantics { contentDescription = "No account or network needed." }
                            .testTag("sample_offline_note"))
                }
            }
        }
        val thumbnailTray: @Composable (Modifier, Boolean) -> Unit = { modifier, compact ->
            Row(modifier.height(if (compact) 112.dp else 132.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.weight(1f).fillMaxHeight()
                    .pointerInput(reorderEnabled) {
                        if (reorderEnabled) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                val pointerId = down.id
                                val start = down.position
                                val longPressReached = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == pointerId }
                                        if (change == null || !change.pressed) return@withTimeoutOrNull false
                                        if ((change.position - start).getDistance() > viewConfiguration.touchSlop)
                                            return@withTimeoutOrNull false
                                    }
                                    false
                                } == null
                                if (!longPressReached) return@awaitEachGesture
                                val item = pageListState.layoutInfo.visibleItemsInfo.firstOrNull {
                                    start.x >= it.offset && start.x < it.offset + it.size
                                }
                                val id = item?.key as? String
                                if (id == null || vm.ui.value.pages.none { it.id == id }) return@awaitEachGesture
                                draggedPageId = id
                                dragPointerX = start.x
                                dragPointerY = start.y
                                dragGrabOffsetY = start.y
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == pointerId }
                                        if (change == null) {
                                            draggedPageId = null
                                            dragPointerX = 0f
                                            dragPointerY = 0f
                                            dragGrabOffsetY = 0f
                                            break
                                        }
                                        if (!change.pressed) {
                                            change.consume()
                                            dragPointerX = change.position.x
                                            dragPointerY = change.position.y
                                            finishPageDrag(id)
                                            break
                                        }
                                        dragPointerX = change.position.x
                                        dragPointerY = change.position.y
                                        change.consume()
                                    }
                                } finally {
                                    if (draggedPageId == id) {
                                        draggedPageId = null
                                        dragPointerX = 0f
                                        dragPointerY = 0f
                                        dragGrabOffsetY = 0f
                                    }
                                }
                            }
                        }
                    }
                    .semantics { contentDescription = "Captured pages. Long press and drag a thumbnail to reorder." }
                    .testTag("page_thumbnail_row")) {
                    if (state.pages.isNotEmpty()) LazyRow(state = pageListState, horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        itemsIndexed(displayedPages, key = { _, page -> page.id }) { index, page ->
                            PageThumbnail(page = page, number = index + 1, bitmap = state.thumbnails[page.id],
                                index = index, allPages = state.pages, vm = vm, canReorder = reorderEnabled,
                                isDragged = draggedPageId == page.id, compact = compact,
                                onBounds = { id, rect -> thumbnailBounds[id] = rect })
                        }
                    }
                    val ghostPage = draggedPageId?.let { id -> state.pages.firstOrNull { it.id == id } }
                    if (ghostPage != null) {
                        val ghostIndex = state.pages.indexOfFirst { it.id == ghostPage.id }
                        val ghostBitmap = state.thumbnails[ghostPage.id]
                        val thumbSize = if (compact) 100.dp else 120.dp
                        val aspect = if (ghostPage.width > 0 && ghostPage.height > 0)
                            ghostPage.width.toFloat() / ghostPage.height.toFloat() else 0.75f
                        val cardWidth = thumbSize * aspect + 10.dp
                        val cardHeight = thumbSize + 10.dp
                        Box(Modifier.offset(x = with(density) { (dragPointerX - cardWidth.toPx() / 2).toDp() },
                            y = with(density) { (dragPointerY - dragGrabOffsetY).toDp() })
                            .width(cardWidth).height(cardHeight).zIndex(2f)
                            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
                            .padding(5.dp).clearAndSetSemantics { }) {
                            Column {
                                Box(Modifier.fillMaxWidth().height(thumbSize).clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                                    ghostBitmap?.let { Image(it.asImageBitmap(), contentDescription = null,
                                        Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                                        ?: Spacer(Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                }
                if (state.pages.isNotEmpty()) ActionIconButton(onClick = vm::requestClearPages,
                    icon = ActionIcon.DELETE, enabled = !state.isSavingCapture && !state.isRecognizing &&
                        !state.isSavingGallery && state.storageError.isBlank(),
                    description = "Clear all scanned pages", tag = "clear_pages")
            }
        }
        val trailingMessages: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val actionableNotice = state.notice.takeIf { notice -> notice.isNotBlank() && (
                    notice.contains("could not", true) || notice.contains("failed", true) ||
                        notice.contains("not saved", true) || notice.contains("unavailable", true)
                    ) }
                val visibleMessage = state.storageError.ifBlank { actionableNotice.orEmpty() }
                if (visibleMessage.isNotBlank()) {
                    Text(visibleMessage, color = if (state.storageError.isNotBlank()) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.semantics { contentDescription = visibleMessage })
                }
                if (state.storageError.isNotBlank()) {
                    OutlinedButton(onClick = vm::requestNewScan, modifier = Modifier.fillMaxWidth()) {
                        Text("Discard damaged saved scan and start fresh")
                    }
                }
            }
        }

        if (landscape) {
            Row(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                livePreview(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(236.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    statusBar(Modifier.fillMaxWidth(), true)
                    captureControls(Modifier.fillMaxWidth(), true)
                    auxiliary(Modifier.fillMaxWidth(), true)
                    thumbnailTray(Modifier.fillMaxWidth().weight(1f).heightIn(min = 110.dp), true)
                    trailingMessages(Modifier.fillMaxWidth())
                }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                statusBar(Modifier.fillMaxWidth(), false)
                livePreview(Modifier.fillMaxWidth().weight(1f))
                captureControls(Modifier.fillMaxWidth(), false)
                auxiliary(Modifier.fillMaxWidth(), false)
                thumbnailTray(Modifier.fillMaxWidth(), false)
                trailingMessages(Modifier.fillMaxWidth())
            }
        }
        val flight = activeCaptureFlight
        val viewport = rootBounds.value
        if (flight != null && viewport != null && !pageListState.isScrollInProgress) {
            CaptureFlightOverlay(flight, flightProgress.value, viewport)
        }
    }
}

@Composable
private fun PageThumbnail(
    page: CapturedPage,
    number: Int,
    bitmap: android.graphics.Bitmap?,
    index: Int,
    allPages: List<CapturedPage>,
    vm: AppViewModel,
    canReorder: Boolean,
    isDragged: Boolean,
    compact: Boolean,
    onBounds: (String, Rect) -> Unit,
) {
    val id = page.id
    val imageHeight = if (compact) 100.dp else 120.dp
    val aspectRatio = if (page.width > 0 && page.height > 0)
        page.width.toFloat() / page.height.toFloat() else 0.75f
    Box(Modifier.height(imageHeight).aspectRatio(aspectRatio)
        .clickable(role = Role.Button) { vm.openPage(id) }
        .graphicsLayer { alpha = if (isDragged) 0.24f else 1f }
        .semantics {
            contentDescription = "Open captured page $number. Long press and drag to reorder."
            customActions = buildList {
                if (canReorder && index > 0) add(CustomAccessibilityAction("Move page $number earlier") {
                    vm.movePage(id, -1); true
                })
                if (canReorder && index < allPages.lastIndex) add(CustomAccessibilityAction("Move page $number later") {
                    vm.movePage(id, 1); true
                })
            }
        }
        .onGloballyPositioned { onBounds(id, it.rectInRoot()) }
        .testTag("scan_thumbnail_$id"), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(), contentDescription = "Captured page thumbnail",
            Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Fit) }
            ?: Box(Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant))
        ActionIconButton(onClick = { vm.askDeletePage(id) }, icon = ActionIcon.CLOSE,
            description = "Remove page $number from scan", tag = "remove_page_$id",
            modifier = Modifier.align(Alignment.TopEnd))
    }
}

@Composable
private fun ResultScreen(state: AppUiState, vm: AppViewModel, context: Context) {
    val resultText = state.displayedResultText
    val title = state.displayedResultTitle
    val sources = state.resultPages
    val combinedHintsLength = listOf(state.settings.instructions, state.reRecognitionHintsDraft)
        .filter(String::isNotBlank).joinToString("\n\n").length
    val hintsTooLong = combinedHintsLength > MAX_ADDITIONAL_GUIDANCE_CHARS
    var showTitleEditor by rememberSaveable(state.displayedResultId) { mutableStateOf(false) }
    var titleDraft by rememberSaveable(state.displayedResultId) { mutableStateOf(title) }
    var showHintsEditor by rememberSaveable(state.displayedResultId) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title.ifBlank { "Recognized text" }, Modifier.weight(1f).testTag("result_title"),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            ActionIconButton(onClick = { titleDraft = title; showTitleEditor = true },
                icon = ActionIcon.EDIT, description = "Edit title", tag = "edit_result_title")
        }
        if (vm.isSample) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Text("Sample transcript · no AI request", Modifier.fillMaxWidth().padding(12.dp)
                    .testTag("sample_transcript_label"), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
        OutlinedTextField(value = resultText, onValueChange = vm::updateResultText,
            modifier = Modifier.fillMaxWidth().heightIn(min = 176.dp, max = 224.dp)
                .semantics { contentDescription = "Editable recognized text" }.testTag("recognition_result_text"),
            enabled = !state.isRecognizing && state.storageError.isBlank(),
            label = { Text("Recognized text") }, placeholder = { Text("A completed transcription will appear here.") },
            minLines = 7, maxLines = 12)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { copyText(context, resultText) }, enabled = resultText.isNotEmpty(),
                modifier = Modifier.weight(1f).height(48.dp).semantics { contentDescription = "Copy recognized text" }) { Text("Copy") }
            OutlinedButton(onClick = { shareText(context, resultText) }, enabled = resultText.isNotEmpty(),
                modifier = Modifier.weight(1f).height(48.dp).semantics { contentDescription = "Share recognized text" }) { Text("Share") }
        }
        if (sources.isNotEmpty()) {
            Text("${sources.size} source page${if (sources.size == 1) "" else "s"}",
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyRow(Modifier.fillMaxWidth().height(112.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                itemsIndexed(sources, key = { _, page -> page.id }) { index, page ->
                    Box(Modifier.width(74.dp).fillMaxHeight().clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(role = Role.Button) { vm.openResultPage(page.id) }
                        .semantics { contentDescription = "Open source page ${index + 1} of ${sources.size}" }
                        .testTag("result_source_page_$index"), contentAlignment = Alignment.Center) {
                        state.resultThumbnails[page.id]?.let { bitmap ->
                            Image(bitmap.asImageBitmap(), contentDescription = null, Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit)
                        } ?: Text("${index + 1}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (state.resultSourcesIncomplete) Text("Some original page images are no longer available.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("result_sources_incomplete"))
        }
        if (state.recognitionError.isNotBlank()) {
            Text(state.recognitionError, color = MaterialTheme.colorScheme.error, maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { contentDescription = "Recognition error: ${state.recognitionError}" })
            if (state.settings.provider == "chatgpt" &&
                Regex("usage|quota|credit|allowance|plan limit", RegexOption.IGNORE_CASE)
                    .containsMatchIn(state.recognitionError)) {
                TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(CHATGPT_USAGE_URL))) }
                }, modifier = Modifier.testTag("recognition_manage_usage")) { Text("Manage ChatGPT usage") }
            }
        }
        if (sources.isNotEmpty() && !state.resultSourcesIncomplete) {
            Button(onClick = { showHintsEditor = true }, enabled = !state.isSavingCapture && state.storageError.isBlank(),
                modifier = Modifier.fillMaxWidth().height(46.dp).testTag("recognize_retry")) {
                Text(if (sources.size == 1) "Re-recognize page" else "Re-recognize all ${sources.size} pages")
            }
        }
    }
    if (showTitleEditor) AlertDialog(
        onDismissRequest = { showTitleEditor = false },
        title = { Text("Edit title") },
        text = {
            OutlinedTextField(value = titleDraft, onValueChange = { titleDraft = it }, singleLine = true,
                label = { Text("Result title") }, modifier = Modifier.testTag("result_title_field"))
        },
        confirmButton = { TextButton(onClick = {
            vm.updateResultTitle(titleDraft.trim())
            showTitleEditor = false
        }, modifier = Modifier.testTag("save_result_title")) { Text("Save") } },
        dismissButton = { TextButton(onClick = { showTitleEditor = false }) { Text("Cancel") } },
    )
    if (showHintsEditor) AlertDialog(
        onDismissRequest = { showHintsEditor = false },
        title = { Text("Add recognition guidance") },
        text = {
            OutlinedTextField(value = state.reRecognitionHintsDraft,
                onValueChange = vm::updateReRecognitionHintsDraft, minLines = 3, maxLines = 6,
                label = { Text("Extra guidance for this request") },
                isError = hintsTooLong,
                supportingText = if (hintsTooLong) {
                    { Text("Combined guidance exceeds $MAX_ADDITIONAL_GUIDANCE_CHARS characters.") }
                } else null,
                modifier = Modifier.testTag("rerecognition_hints"))
        },
        confirmButton = { TextButton(onClick = {
            showHintsEditor = false
            vm.reRecognize(state.reRecognitionHintsDraft)
        }, enabled = !hintsTooLong && !state.isSavingCapture && state.storageError.isBlank(),
            modifier = Modifier.testTag("submit_rerecognition")) {
            Text(if (sources.size == 1) "Re-recognize page" else "Re-recognize all ${sources.size} pages")
        } },
        dismissButton = { TextButton(onClick = { showHintsEditor = false }) { Text("Cancel") } },
    )
}

@Composable
private fun SettingsScreen(state: AppUiState, vm: AppViewModel, onPrivacyClick: () -> Unit) {
    val context = LocalContext.current
    var usageLinkError by remember { mutableStateOf("") }
    var promptExpanded by rememberSaveable { mutableStateOf(false) }
    var glossaryExpanded by rememberSaveable { mutableStateOf(false) }
    var guidanceExpanded by rememberSaveable { mutableStateOf(false) }
    var connectionExpanded by rememberSaveable { mutableStateOf(false) }
    var modelMenuExpanded by rememberSaveable { mutableStateOf(false) }
    var explicitEditorReveal by remember { mutableStateOf<SettingsFeedbackTarget?>(null) }
    val apiKeyRequest = remember { BringIntoViewRequester() }
    val chatGptRequest = remember { BringIntoViewRequester() }
    val modelRequest = remember { BringIntoViewRequester() }
    val promptRequest = remember { BringIntoViewRequester() }
    val glossaryRequest = remember { BringIntoViewRequester() }
    val guidanceRequest = remember { BringIntoViewRequester() }
    val promptEditorRequest = remember { BringIntoViewRequester() }
    val glossaryEditorRequest = remember { BringIntoViewRequester() }
    val guidanceEditorRequest = remember { BringIntoViewRequester() }
    val saveRequest = remember { BringIntoViewRequester() }

    LaunchedEffect(state.settingsFeedbackSequence, state.settingsErrorTarget) {
        when (state.settingsErrorTarget) {
            SettingsFeedbackTarget.PROMPT -> promptExpanded = true
            SettingsFeedbackTarget.GLOSSARY -> glossaryExpanded = true
            SettingsFeedbackTarget.GUIDANCE -> guidanceExpanded = true
            else -> Unit
        }
    }
    LaunchedEffect(state.settingsFeedbackSequence, state.settingsErrorTarget) {
        val request = when (state.settingsErrorTarget) {
            SettingsFeedbackTarget.API_KEY -> apiKeyRequest
            SettingsFeedbackTarget.CHATGPT -> chatGptRequest
            SettingsFeedbackTarget.MODEL -> modelRequest
            SettingsFeedbackTarget.PROMPT -> promptRequest
            SettingsFeedbackTarget.GLOSSARY -> glossaryRequest
            SettingsFeedbackTarget.GUIDANCE -> guidanceRequest
            SettingsFeedbackTarget.SAVE -> saveRequest
            null -> null
        }
        if (request != null) {
            delay(100)
            request.bringIntoView()
        }
    }
    LaunchedEffect(explicitEditorReveal, promptExpanded, glossaryExpanded, guidanceExpanded,
        state.settingsFeedbackSequence, state.settingsErrorTarget) {
        val reveal = explicitEditorReveal
        val autoErrorOwnsScroll = state.settingsErrorTarget == reveal
        val request = if (autoErrorOwnsScroll) null else when (reveal) {
            SettingsFeedbackTarget.PROMPT -> promptEditorRequest.takeIf { promptExpanded }
            SettingsFeedbackTarget.GLOSSARY -> glossaryEditorRequest.takeIf { glossaryExpanded }
            SettingsFeedbackTarget.GUIDANCE -> guidanceEditorRequest.takeIf { guidanceExpanded }
            else -> null
        }
        if (autoErrorOwnsScroll) explicitEditorReveal = null
        if (request != null) {
            delay(100)
            request.bringIntoView()
            explicitEditorReveal = null
        }
    }

    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsSection(title = "Recognition", summary = "Provider, account and model",
            modifier = Modifier.testTag("settings_recognition_section")) {
            Text("Selected page images and instructions go to OpenAI. ChatGPT uses eligible plan allowance; API calls may be billed.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = onPrivacyClick, modifier = Modifier.heightIn(min = 48.dp).testTag("privacy_policy")) {
                Text("Privacy policy")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProviderButton("OpenAI API", selected = state.settingsDraft.provider == "api") {
                    vm.updateSettingsDraft { it.copy(provider = "api") }
                }
                ProviderButton("ChatGPT plan", selected = state.settingsDraft.provider == "chatgpt") {
                    vm.updateSettingsDraft { it.copy(provider = "chatgpt") }
                }
            }

            if (state.settingsDraft.provider == "api") {
                Text(if (state.hasStoredApiKey) "Saved key · leave blank to keep" else "Add an API key to use the OpenAI API.",
                    style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(value = state.apiKeyDraft, onValueChange = vm::updateApiKeyDraft,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "OpenAI API key" },
                    label = { Text("API key") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false), singleLine = true)
                SettingsFeedback(state, SettingsFeedbackTarget.API_KEY, apiKeyRequest)
                if (state.hasStoredApiKey && !state.clearApiKey)
                    TextButton(onClick = vm::requestClearApiKey,
                        modifier = Modifier.semantics { contentDescription = "Clear stored API key" }) { Text("Clear saved API key") }
                if (state.clearApiKey)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("The saved API key will be cleared.", Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = vm::cancelClearApiKey) { Text("Undo") }
                    }
            } else {
                if (state.chatGptConnected) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        modifier = Modifier.fillMaxWidth().testTag("chatgpt_connected_status")) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Connected", style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary)
                            Text(state.subscription.ifBlank { "ChatGPT plan" }, Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    Text("Sign in to use your ChatGPT plan.", style = MaterialTheme.typography.bodyMedium)
                }
                if (state.chatGptConnected) OutlinedButton(onClick = {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(CHATGPT_USAGE_URL)))
                        usageLinkError = ""
                    } catch (_: Throwable) {
                        usageLinkError = "Could not open ChatGPT usage settings."
                    }
                }, modifier = Modifier.heightIn(min = 48.dp).testTag("manage_chatgpt_usage")) { Text("Manage usage") }
                if (usageLinkError.isNotBlank()) SettingsInlineMessage(usageLinkError, error = true, tag = "settings_manage_usage_error")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = vm::signInToChatGpt, enabled = !state.isSigningIn,
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("chatgpt_sign_in")) {
                        Text(if (state.isSigningIn) "Signing in…" else if (state.chatGptConnected) "Reconnect" else "Continue with ChatGPT")
                    }
                    if (state.isSigningIn) OutlinedButton(onClick = vm::cancelChatGptSignIn,
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("cancel_sign_in")) { Text("Cancel sign-in") }
                    if (state.chatGptConnected) OutlinedButton(onClick = vm::disconnectChatGpt,
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("Disconnect") }
                }
                SettingsFeedback(state, SettingsFeedbackTarget.CHATGPT, chatGptRequest)
            }

            Text("Model", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(value = state.settingsDraft.model,
                onValueChange = { value -> vm.updateSettingsDraft { it.copy(model = value) } },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Model ID" },
                label = { Text("Model ID") }, singleLine = true)
            Text("The selected model must accept image input.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = vm::loadModels, enabled = !state.isLoadingModels &&
                    !(state.settingsDraft.provider == "api" && state.apiKeyDraft.isNotBlank()),
                    modifier = Modifier.heightIn(min = 48.dp)
                        .semantics { contentDescription = "Load models from account" }.testTag("load_models")) {
                    if (state.isLoadingModels) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Text("Load account models")
                }
                if (state.modelChoices.isNotEmpty()) {
                    Box {
                        OutlinedButton(onClick = { modelMenuExpanded = true },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("choose_model")) {
                            Text("Choose model")
                        }
                        DropdownMenu(expanded = modelMenuExpanded, onDismissRequest = { modelMenuExpanded = false }) {
                            Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                                state.modelChoices.take(30).forEach { choice ->
                                    DropdownMenuItem(
                                        modifier = Modifier.heightIn(min = 56.dp),
                                        text = { Text(choice.name) },
                                        onClick = {
                                            vm.updateSettingsDraft { it.copy(model = choice.id) }
                                            modelMenuExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            SettingsFeedback(state, SettingsFeedbackTarget.MODEL, modelRequest)
        }

        SettingsSection(title = "Transcription", summary = "Prompt, glossary and extra guidance",
            modifier = Modifier.testTag("settings_transcription_section")) {
            SettingsEditorSummary(
                title = "Base prompt",
                summary = if (state.settingsDraft.prompt == DEFAULT_RECOGNITION_PROMPT) "Default prompt"
                    else "Custom · ${state.settingsDraft.prompt.length} characters",
                expanded = promptExpanded,
                onToggle = {
                    if (promptExpanded) {
                        promptExpanded = false
                        if (explicitEditorReveal == SettingsFeedbackTarget.PROMPT) explicitEditorReveal = null
                    } else {
                        promptExpanded = true
                        explicitEditorReveal = SettingsFeedbackTarget.PROMPT
                    }
                },
                tag = "edit_prompt",
                feedback = { SettingsFeedback(state, SettingsFeedbackTarget.PROMPT, promptRequest) },
                editor = if (promptExpanded) {
                    {
                        Column(Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Used with every scan. Maximum $MAX_RECOGNITION_PROMPT_CHARS characters.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedTextField(value = state.settingsDraft.prompt,
                                onValueChange = vm::updateRecognitionPromptDraft,
                                modifier = Modifier.fillMaxWidth().bringIntoViewRequester(promptEditorRequest)
                                    .heightIn(min = 220.dp, max = 320.dp)
                                    .semantics { contentDescription = "Editable recognition prompt" }.testTag("recognition_prompt"),
                                label = { Text("Base recognition prompt") }, minLines = 8, maxLines = 12)
                            Text("${state.settingsDraft.prompt.length} / $MAX_RECOGNITION_PROMPT_CHARS characters",
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = vm::restoreDefaultRecognitionPrompt, enabled = !state.isSavingSettings,
                                modifier = Modifier.semantics { contentDescription = "Restore default recognition prompt" }
                                    .testTag("restore_default_prompt")) { Text("Restore default prompt") }
                        }
                    }
                } else null,
            )
            SettingsEditorSummary(
                title = "Glossary",
                summary = if (state.settingsDraft.glossary.isBlank()) "Not added"
                    else "${state.settingsDraft.glossary.length} characters",
                expanded = glossaryExpanded,
                onToggle = {
                    if (glossaryExpanded) {
                        glossaryExpanded = false
                        if (explicitEditorReveal == SettingsFeedbackTarget.GLOSSARY) explicitEditorReveal = null
                    } else {
                        glossaryExpanded = true
                        explicitEditorReveal = SettingsFeedbackTarget.GLOSSARY
                    }
                },
                tag = "edit_glossary",
                feedback = { SettingsFeedback(state, SettingsFeedbackTarget.GLOSSARY, glossaryRequest) },
                editor = if (glossaryExpanded) {
                    {
                        Column(Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Optional spelling and terminology guide. Maximum $MAX_GLOSSARY_CHARS characters.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedTextField(value = state.settingsDraft.glossary,
                                onValueChange = { value -> vm.updateSettingsDraft { it.copy(glossary = value) } },
                                modifier = Modifier.fillMaxWidth().bringIntoViewRequester(glossaryEditorRequest)
                                    .heightIn(min = 88.dp, max = 220.dp)
                                    .semantics { contentDescription = "Optional glossary" },
                                label = { Text("Glossary (optional)") }, minLines = 3, maxLines = 8)
                        }
                    }
                } else null,
            )
            SettingsEditorSummary(
                title = "Additional guidance",
                summary = if (state.settingsDraft.instructions.isBlank()) "Not added"
                    else "${state.settingsDraft.instructions.length} characters",
                expanded = guidanceExpanded,
                onToggle = {
                    if (guidanceExpanded) {
                        guidanceExpanded = false
                        if (explicitEditorReveal == SettingsFeedbackTarget.GUIDANCE) explicitEditorReveal = null
                    } else {
                        guidanceExpanded = true
                        explicitEditorReveal = SettingsFeedbackTarget.GUIDANCE
                    }
                },
                tag = "edit_guidance",
                feedback = { SettingsFeedback(state, SettingsFeedbackTarget.GUIDANCE, guidanceRequest) },
                editor = if (guidanceExpanded) {
                    {
                        Column(Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Optional instructions sent with the base prompt. Maximum $MAX_ADDITIONAL_GUIDANCE_CHARS characters.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedTextField(value = state.settingsDraft.instructions,
                                onValueChange = { value -> vm.updateSettingsDraft { it.copy(instructions = value) } },
                                modifier = Modifier.fillMaxWidth().bringIntoViewRequester(guidanceEditorRequest)
                                    .heightIn(min = 132.dp, max = 240.dp)
                                    .semantics { contentDescription = "Additional recognition guidance" },
                                label = { Text("Additional guidance (optional)") }, minLines = 5, maxLines = 10)
                        }
                    }
                } else null,
            )
        }

        SettingsSection(title = "Connection", summary = if (state.settingsDraft.manualIp.isBlank())
            "Auto on Wi-Fi" else "Manual address set",
            modifier = Modifier.testTag("settings_connection_section")) {
            Text("Supernote screen mirroring uses your local Wi-Fi connection.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = { connectionExpanded = !connectionExpanded },
                modifier = Modifier.heightIn(min = 48.dp).testTag("advanced_connection")) {
                Text(if (connectionExpanded) "Hide manual address" else "Use manual address")
            }
            if (connectionExpanded) {
                OutlinedTextField(value = state.settingsDraft.manualIp,
                    onValueChange = { value -> vm.updateSettingsDraft { it.copy(manualIp = value) } },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Manual Supernote IP address" },
                    label = { Text("Manual Supernote IP (optional)") }, singleLine = true)
            }
        }

        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingsFeedback(state, SettingsFeedbackTarget.SAVE, saveRequest)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = vm::cancelSettings, enabled = !state.isSavingSettings,
                    modifier = Modifier.height(54.dp).testTag("cancel_settings")) { Text("Cancel") }
                Button(onClick = vm::saveSettings, enabled = !state.isSavingSettings,
                    modifier = Modifier.weight(1f).height(54.dp).testTag("save_settings")) {
                    Text(if (state.isSavingSettings) "Saving…" else "Save settings")
                }
            }
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    summary: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(modifier = modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            content()
        }
    }
}

@Composable
private fun RowScope.ProviderButton(label: String, selected: Boolean, onClick: () -> Unit) {
    val modifier = Modifier.weight(1f).heightIn(min = 48.dp)
    if (selected) Button(onClick = onClick, modifier = modifier) { Text(label) }
    else OutlinedButton(onClick = onClick, modifier = modifier) { Text(label) }
}

@Composable
private fun SettingsEditorSummary(
    title: String,
    summary: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    tag: String,
    feedback: @Composable () -> Unit,
    editor: (@Composable () -> Unit)?,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = onToggle, modifier = Modifier.heightIn(min = 44.dp).testTag(tag)) {
                Text(if (expanded) "Hide" else "Edit")
            }
        }
        feedback()
        if (expanded) editor?.invoke()
    }
}

@Composable
private fun SettingsFeedback(
    state: AppUiState,
    target: SettingsFeedbackTarget,
    requester: BringIntoViewRequester,
) {
    val error = state.settingsError.takeIf { state.settingsErrorTarget == target }.orEmpty()
    val message = state.settingsMessage.takeIf { state.settingsMessageTarget == target }.orEmpty()
    SettingsInlineMessage(error.ifBlank { message }, error = error.isNotBlank(),
        tag = "settings_feedback_${target.name.lowercase()}", requester = requester)
}

@Composable
private fun SettingsInlineMessage(
    message: String,
    error: Boolean,
    tag: String,
    requester: BringIntoViewRequester? = null,
) {
    if (message.isNotBlank()) {
        Text(message, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            modifier = Modifier.fillMaxWidth().then(
                if (requester == null) Modifier else Modifier.bringIntoViewRequester(requester)
            ).semantics {
                contentDescription = message
                liveRegion = if (error) LiveRegionMode.Assertive else LiveRegionMode.Polite
            }.testTag(tag))
    }
}

@Composable
private fun HistoryScreen(state: AppUiState, vm: AppViewModel) {
    var pendingRemoval by remember { mutableStateOf<String?>(null) }
    val currentIsListed = state.activeHistoryId?.let { active -> state.history.any { it.id == active } } == true
    val showCurrentFallback = state.hasLatestResult && !currentIsListed
    LazyColumn(Modifier.fillMaxSize().testTag("history_screen"),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.history.isEmpty() && !showCurrentFallback) item(key = "empty") {
            Text("No saved results yet.", Modifier.testTag("history_empty"),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (showCurrentFallback) item(key = "current") {
            HistoryListRow(id = "current", title = state.displayedResultTitle, text = state.resultText,
                timestamp = null, onOpen = vm::showExistingResult, onRemove = null)
        }
        items(state.history.asReversed(), key = ScanHistoryEntry::id) { entry ->
            HistoryListRow(id = entry.id, title = entry.displayTitle, text = entry.text,
                timestamp = entry.createdAt, onOpen = { vm.openHistoryResult(entry.id) },
                onRemove = { pendingRemoval = entry.id })
        }
    }
    pendingRemoval?.let { id ->
        val entry = state.history.firstOrNull { it.id == id } ?: return@let
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("Remove from history?") },
            text = { Text(if (entry.id == state.activeHistoryId)
                "This saved result and its retained source pages will be removed from history. The current result remains available."
                else "This saved result and its retained source pages will be removed from history.") },
            confirmButton = {
                TextButton(onClick = { vm.removeHistoryEntry(id); pendingRemoval = null },
                    modifier = Modifier.testTag("confirm_history_remove")) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { pendingRemoval = null }) { Text("Cancel") } },
            modifier = Modifier.testTag("history_remove_dialog_${entry.id}"),
            containerColor = MaterialTheme.colorScheme.surface,
        )
    }
}

@Composable
private fun HistoryListRow(
    id: String,
    title: String,
    timestamp: Long?,
    text: String,
    onOpen: () -> Unit,
    onRemove: (() -> Unit)?,
) {
    Card(Modifier.fillMaxWidth().testTag("history_item_$id"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable(role = Role.Button, onClick = onOpen)
                    .semantics { contentDescription = "Open result $title" }
                    .testTag("history_open_$id").padding(vertical = 6.dp)) {
                    Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(timestamp?.let { DateFormat.getDateTimeInstance().format(Date(it)) } ?: "Current result",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (text.isBlank()) Text("Empty", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (onRemove != null) ActionIconButton(onClick = onRemove, icon = ActionIcon.DELETE,
                    description = "Remove this result from history", tag = "history_remove_$id")
        }
    }
}

@Composable
private fun PagePreview(
    state: AppUiState,
    vm: AppViewModel,
    onSaveToGallery: (String) -> Unit,
    onShareOriginal: (String) -> Unit,
    isSharingOriginal: Boolean,
    shareError: String,
    immersive: Boolean,
    onImmersiveChanged: (Boolean) -> Unit,
    onPageSwipeStarted: () -> Unit,
) {
    val context = LocalContext.current
    val pages = state.previewPages
    val thumbnails = state.previewThumbnails
    val onBack = vm::closePreview
    if (pages.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Text("No captured pages are available.")
            OutlinedButton(onClick = onBack, modifier = Modifier.testTag("back_to_scan")) {
                Text(if (state.previewFromResult) "Back to result" else "Back to scan")
            }
        }
        return
    }

    val pageIds = pages.map { it.id }
    val initialPage = (state.selectedPreviewId?.let(pageIds::indexOf) ?: 0)
        .coerceIn(pages.indices)
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { pages.size })
    var zoomedPageIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val currentIndex = pagerState.settledPage.coerceIn(pages.indices)
    val selectedPage = pages[currentIndex]
    val isCurrentPageZoomed = selectedPage.id in zoomedPageIds
    var synchronizedPageIds by remember { mutableStateOf(pageIds) }

    LaunchedEffect(pageIds) {
        zoomedPageIds = zoomedPageIds.intersect(pageIds.toSet())
    }
    LaunchedEffect(pagerState.isScrollInProgress) {
        if (pagerState.isScrollInProgress) onPageSwipeStarted()
    }
    LaunchedEffect(pageIds, pagerState.settledPage, state.selectedPreviewId) {
        if (synchronizedPageIds != pageIds) {
            synchronizedPageIds = pageIds
            val selectedIndex = pageIds.indexOf(state.selectedPreviewId)
            if (selectedIndex >= 0 && selectedIndex != pagerState.settledPage) {
                pagerState.scrollToPage(selectedIndex)
            }
            return@LaunchedEffect
        }
        pages.getOrNull(pagerState.settledPage)?.let { page ->
            if (page.id != state.selectedPreviewId) vm.openPage(page.id)
        }
    }

    AdaptiveReviewLayout(
        immersive = immersive,
        header = {
            if (!immersive) {
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                ActionIconButton(onClick = onBack, icon = ActionIcon.BACK,
                    description = if (state.previewFromResult) "Back to result" else "Back to scan", tag = "back_to_scan")
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text("${currentIndex + 1} / ${pages.size}",
                        Modifier.semantics { contentDescription = "Page ${currentIndex + 1} of ${pages.size}" }
                            .testTag("review_page_count"), style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.size(48.dp))
            }
            }
        },
        viewer = {
            Column(Modifier.fillMaxSize()) {
                HorizontalPager(
                    state = pagerState,
                    key = { pageIds[it] },
                    userScrollEnabled = !isCurrentPageZoomed,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                        .testTag(if (immersive) "gallery_fullscreen" else "gallery_review_pager"),
                ) { pageIndex ->
                    val page = pages[pageIndex]
                    GalleryPageImage(page, pageIndex, pageIndex == pagerState.settledPage,
                        thumbnails[page.id], vm, immersive, onImmersiveChanged) { id, zoomed ->
                            zoomedPageIds = if (zoomed) zoomedPageIds + id else zoomedPageIds - id
                        }
                }
                if (!immersive && pages.size > 1) {
                    Row(Modifier.fillMaxWidth().height(24.dp).semantics {
                        contentDescription = "Page ${currentIndex + 1} of ${pages.size}"
                    }.testTag("review_page_dots"), horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically) {
                        pages.indices.forEach { index ->
                            Box(Modifier.padding(horizontal = 4.dp).size(if (index == currentIndex) 9.dp else 7.dp)
                                .clip(RoundedCornerShape(50))
                                .background(if (index == currentIndex) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant)
                                .testTag("review_page_dot_$index"))
                        }
                    }
                }
            }
        },
        actions = {
            if (!immersive) Column(Modifier.fillMaxWidth().padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { onSaveToGallery(selectedPage.id) },
                    enabled = !state.isSavingGallery && !isSharingOriginal && !state.isRecognizing,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("save_page_to_gallery")) {
                    if (state.isSavingGallery) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Save image")
                }
                OutlinedButton(onClick = { onShareOriginal(selectedPage.id) },
                    enabled = !state.isSavingGallery && !isSharingOriginal && !state.isRecognizing,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f).height(48.dp)
                        .semantics { contentDescription = "Share original page image" }.testTag("share_page_original")) {
                    if (isSharingOriginal) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Share image")
                }
                if (!state.previewFromResult) ActionIconButton(onClick = { vm.askDeletePage(selectedPage.id) }, icon = ActionIcon.DELETE,
                    enabled = !state.isSavingGallery && !isSharingOriginal && !state.isRecognizing &&
                        !state.isSavingCapture && state.storageError.isBlank(),
                    description = "Delete this scan page", tag = "delete_review_page")
            }
            if (!state.previewFromResult) Button(onClick = vm::recognize,
                enabled = pages.isNotEmpty() && !state.isRecognizing && !state.isSavingCapture &&
                    !state.isSavingGallery && !isSharingOriginal && state.storageError.isBlank(),
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("review_recognize")) {
                if (state.isRecognizing) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(8.dp))
                }
                Text(when {
                    state.isRecognizing -> "Recognizing…"
                    state.recognitionError.isNotBlank() && pages.size == 1 -> "Retry page"
                    state.recognitionError.isNotBlank() -> "Retry all ${pages.size} pages"
                    pages.size == 1 -> "Recognize page"
                    else -> "Recognize all ${pages.size} pages"
                })
            }
            if (state.isRecognizing || state.recognitionError.isNotBlank()) {
                Text(state.recognitionError.ifBlank { state.recognitionMessage },
                    color = if (state.recognitionError.isNotBlank()) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { contentDescription =
                        state.recognitionError.ifBlank { state.recognitionMessage } })
            }
            if (state.recognitionError.isNotBlank() && state.settings.provider == "chatgpt" &&
                Regex("usage|quota|credit|allowance|plan limit", RegexOption.IGNORE_CASE)
                    .containsMatchIn(state.recognitionError)) {
                TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(CHATGPT_USAGE_URL))) }
                }, modifier = Modifier.testTag("recognition_manage_usage")) { Text("Manage ChatGPT usage") }
            }
            if (state.storageError.isNotBlank()) {
                Text(state.storageError, color = MaterialTheme.colorScheme.error, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { contentDescription = state.storageError })
            }
            if (shareError.isNotBlank()) Text(shareError, color = MaterialTheme.colorScheme.error,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { contentDescription = "Image share error: $shareError" })
            if (state.gallerySaveError.isNotBlank()) Text(state.gallerySaveError, maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { contentDescription = "Gallery save error: ${state.gallerySaveError}" })
            if (state.gallerySaveMessage.isNotBlank()) Text(state.gallerySaveMessage,
                color = MaterialTheme.colorScheme.primary, maxLines = 1,
                modifier = Modifier.semantics { contentDescription = state.gallerySaveMessage })
            if (state.isSavingGallery) {
                TextButton(onClick = vm::cancelGallerySave, modifier = Modifier.testTag("cancel_gallery_save")) {
                    Text("Cancel save")
                }
            }
            }
        },
        modifier = Modifier.fillMaxSize().then(
            if (immersive) Modifier else Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
        ),
    )
}

@Composable
private fun GalleryPageImage(
    page: CapturedPage,
    pageIndex: Int,
    isCurrentPage: Boolean,
    thumbnail: android.graphics.Bitmap?,
    vm: AppViewModel,
    immersive: Boolean,
    onImmersiveChanged: (Boolean) -> Unit,
    onZoomedChanged: (String, Boolean) -> Unit,
) {
    var previewAttempt by remember(page.id) { mutableIntStateOf(0) }
    var previewFailed by remember(page.id) { mutableStateOf(false) }
    val bitmap by produceState<android.graphics.Bitmap?>(
        initialValue = if (isCurrentPage) null else thumbnail,
        page.id, isCurrentPage, thumbnail, previewAttempt,
    ) {
        previewFailed = false
        if (isCurrentPage) {
            try {
                value = vm.loadPreview(page.id)
                previewFailed = value == null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                value = null
                previewFailed = true
            }
        } else {
            value = thumbnail
        }
    }
    if (bitmap == null && previewFailed) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Text("This page preview could not be loaded.", color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { previewAttempt++ }, modifier = Modifier.testTag("retry_page_preview")) {
                Text("Try again")
            }
        }
    } else if (bitmap == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    } else {
        ZoomablePageImage(
            bitmap = bitmap,
            pageId = page.id,
            modifier = Modifier.fillMaxSize().testTag(
                if (isCurrentPage) "page_zoom_viewer" else "gallery_page_$pageIndex"),
            onTap = if (isCurrentPage) ({ onImmersiveChanged(!immersive) }) else null,
            onZoomedChanged = { onZoomedChanged(page.id, it) },
        )
    }
}

private fun copyText(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Supernote transcription", text))
}

private fun shareText(context: Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, "Share recognized text"))
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
