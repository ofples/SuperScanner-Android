package tools.supernote.scan

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Full-area page image viewer. `pageId` must be the stable identity of the captured page,
 * not a bitmap identity: bitmap decoding may finish after the user has already changed pages.
 */
@Composable
internal fun ZoomablePageImage(
    bitmap: Bitmap?,
    pageId: String,
    modifier: Modifier = Modifier,
    onTap: (() -> Unit)? = null,
    onZoomedChanged: ((Boolean) -> Unit)? = null,
) {
    var zoom by rememberSaveable(pageId) { mutableFloatStateOf(1f) }
    var panX by rememberSaveable(pageId) { mutableFloatStateOf(0f) }
    var panY by rememberSaveable(pageId) { mutableFloatStateOf(0f) }
    var viewport by remember(pageId) { mutableStateOf(IntSize.Zero) }
    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    val latestOnTap by rememberUpdatedState(onTap)
    val latestOnZoomedChanged by rememberUpdatedState(onZoomedChanged)

    fun fitScale(size: IntSize, image: Bitmap): Float = if (size.width <= 0 || size.height <= 0) 0f else
        min(size.width.toFloat() / image.width, size.height.toFloat() / image.height)

    fun clampPan(x: Float, y: Float, scale: Float = zoom): Offset {
        val image = bitmap ?: return Offset.Zero
        val fit = fitScale(viewport, image)
        if (fit == 0f || scale <= 1f) return Offset.Zero
        val maxX = max(0f, (image.width * fit * scale - viewport.width) / 2f)
        val maxY = max(0f, (image.height * fit * scale - viewport.height) / 2f)
        return Offset(x.coerceIn(-maxX, maxX), y.coerceIn(-maxY, maxY))
    }

    fun setZoom(requested: Float, focalPoint: Offset = Offset(viewport.width / 2f, viewport.height / 2f)) {
        val next = requested.coerceIn(1f, 5f)
        val previous = zoom
        if (next <= 1f) {
            zoom = 1f
            panX = 0f
            panY = 0f
            return
        }
        if (bitmap == null || viewport == IntSize.Zero) return
        val focalFromCenter = focalPoint - Offset(viewport.width / 2f, viewport.height / 2f)
        val ratio = next / previous
        val moved = Offset(panX, panY) * ratio + focalFromCenter * (1f - ratio)
        zoom = next
        val bounded = clampPan(moved.x, moved.y, next)
        panX = bounded.x
        panY = bounded.y
    }

    fun applyGesture(previousCentroid: Offset, centroidDelta: Offset, zoomDelta: Float) {
        val previous = zoom
        val next = (previous * zoomDelta).coerceIn(1f, 5f)
        if (next <= 1f) {
            zoom = 1f
            panX = 0f
            panY = 0f
            return
        }
        val focalFromCenter = previousCentroid - Offset(viewport.width / 2f, viewport.height / 2f)
        val ratio = next / previous
        val moved = Offset(panX, panY) * ratio + centroidDelta + focalFromCenter * (1f - ratio)
        zoom = next
        val bounded = clampPan(moved.x, moved.y, next)
        panX = bounded.x
        panY = bounded.y
    }

    LaunchedEffect(zoom > 1f, pageId) {
        latestOnZoomedChanged?.invoke(zoom > 1f)
    }
    LaunchedEffect(bitmap, viewport) {
        if (bitmap != null) {
            val bounded = clampPan(panX, panY)
            panX = bounded.x
            panY = bounded.y
        }
    }

    val roundedZoomPercent = ((zoom * 100f / 10f).toInt() * 10).coerceAtLeast(100)
    Box(
        modifier = modifier
            .clipToBounds()
            .onSizeChanged { size ->
                viewport = size
                if (bitmap != null) {
                    val bounded = clampPan(panX, panY)
                    panX = bounded.x
                    panY = bounded.y
                }
            }
            .pointerInput(pageId, viewport, bitmap) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var previousPositions = emptyMap<PointerId, Offset>()
                    var accumulatedPan = Offset.Zero
                    var isPanning = false
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        when {
                            pressed.size >= 2 -> {
                                val currentPoints = pressed.map { it.position }
                                if (pressed.any { it.id !in previousPositions }) {
                                    // A newly added finger starts the pinch; do not treat the
                                    // larger initial span as a zoom delta.
                                    pressed.forEach { it.consume() }
                                    previousPositions = pressed.associate { it.id to it.position }
                                    accumulatedPan = Offset.Zero
                                    isPanning = false
                                    continue
                                }
                                val previousPoints = pressed.map { previousPositions[it.id] ?: it.position }
                                val currentCentroid = currentPoints.centroid()
                                val previousCentroid = previousPoints.centroid()
                                val previousSpan = previousPoints.averageDistance(previousCentroid)
                                val currentSpan = currentPoints.averageDistance(currentCentroid)
                                val scaleChange = if (previousSpan > 0f) currentSpan / previousSpan else 1f
                                if (scaleChange != 1f || currentCentroid != previousCentroid) {
                                    applyGesture(previousCentroid, currentCentroid - previousCentroid, scaleChange)
                                    pressed.forEach { it.consume() }
                                }
                                accumulatedPan = Offset.Zero
                                isPanning = false
                            }

                            pressed.size == 1 && zoom > 1f -> {
                                val change = pressed.single()
                                val previous = previousPositions[change.id] ?: change.position
                                val delta = change.position - previous
                                accumulatedPan += delta
                                if (isPanning || accumulatedPan.getDistance() > viewConfiguration.touchSlop) {
                                    isPanning = true
                                    val bounded = clampPan(panX + accumulatedPan.x, panY + accumulatedPan.y)
                                    panX = bounded.x
                                    panY = bounded.y
                                    accumulatedPan = Offset.Zero
                                    change.consume()
                                }
                            }

                            else -> {
                                accumulatedPan = Offset.Zero
                                isPanning = false
                            }
                        }
                        previousPositions = pressed.associate { it.id to it.position }
                    } while (pressed.isNotEmpty())
                }
            }
            .pointerInput(pageId, bitmap, viewport) {
                detectTapGestures(
                    onTap = { latestOnTap?.invoke() },
                    onDoubleTap = { tap -> setZoom(if (zoom > 1f) 1f else 2f, tap) },
                )
            }
            .semantics {
                stateDescription = "Zoom $roundedZoomPercent percent"
                if (onTap != null) {
                    onClick(label = "Show or hide gallery controls") {
                        latestOnTap?.invoke()
                        true
                    }
                }
                customActions = listOf(
                    CustomAccessibilityAction("Zoom in") {
                        setZoom(zoom * 1.25f)
                        true
                    },
                    CustomAccessibilityAction("Zoom out") {
                        setZoom(zoom / 1.25f)
                        true
                    },
                    CustomAccessibilityAction("Reset zoom to fit") {
                        setZoom(1f)
                        true
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = "Captured page image",
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    translationX = panX
                    translationY = panY
                },
                contentScale = ContentScale.Fit,
            )
        }
    }
}

private fun List<Offset>.centroid(): Offset =
    Offset(
        sumOf { it.x.toDouble() }.div(size).toFloat(),
        sumOf { it.y.toDouble() }.div(size).toFloat(),
    )

private fun List<Offset>.averageDistance(center: Offset): Float =
    if (isEmpty()) 0f else sumOf {
        hypot((it.x - center.x).toDouble(), (it.y - center.y).toDouble())
    }.div(size).toFloat()
