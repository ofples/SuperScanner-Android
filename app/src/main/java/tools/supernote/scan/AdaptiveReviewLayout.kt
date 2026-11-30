package tools.supernote.scan

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.min
import kotlin.math.roundToInt

/** Measures the controls before the viewer without moving the viewer's composition. */
@Composable
internal fun AdaptiveReviewLayout(
    immersive: Boolean,
    portraitViewerAspectRatio: Float?,
    portraitViewerExtraHeight: Dp = 0.dp,
    header: @Composable () -> Unit,
    viewer: @Composable () -> Unit,
    actions: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(
        modifier = modifier.fillMaxSize(),
        content = {
            Box { if (!immersive) header() }
            Box(Modifier.fillMaxSize()) { viewer() }
            Box { if (!immersive) actions() }
        },
    ) { children, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        if (immersive) {
            val headerPlaceable = children[0].measure(Constraints.fixed(0, 0))
            val viewerPlaceable = children[1].measure(Constraints.fixed(width, height))
            val actionsPlaceable = children[2].measure(Constraints.fixed(0, 0))
            layout(width, height) {
                headerPlaceable.placeRelative(0, 0)
                viewerPlaceable.placeRelative(0, 0)
                actionsPlaceable.placeRelative(0, 0)
            }
        } else {
            val gap = min(8.dp.roundToPx(), height)
            val headerPlaceable = children[0].measure(
                Constraints(minWidth = width, maxWidth = width, maxHeight = min(48.dp.roundToPx(), height)),
            )
            val bodyTop = (headerPlaceable.height + gap).coerceAtMost(height)
            val bodyHeight = (height - bodyTop).coerceAtLeast(0)
            val landscape = width > height
            if (landscape) {
                val railWidth = min(280.dp.roundToPx(), (width * 0.45f).roundToInt())
                val bodyGap = min(gap, (width - railWidth).coerceAtLeast(0))
                val viewerWidth = (width - railWidth - bodyGap).coerceAtLeast(0)
                val actionsPlaceable = children[2].measure(
                    Constraints(minWidth = railWidth, maxWidth = railWidth, maxHeight = bodyHeight),
                )
                val viewerPlaceable = children[1].measure(Constraints.fixed(viewerWidth, bodyHeight))
                layout(width, height) {
                    headerPlaceable.placeRelative(0, 0)
                    viewerPlaceable.placeRelative(0, bodyTop)
                    actionsPlaceable.placeRelative(viewerWidth + bodyGap, height - actionsPlaceable.height)
                }
            } else {
                val minimumViewerHeight = min(96.dp.roundToPx(), bodyHeight / 3)
                val availableForViewer = (bodyHeight - minimumViewerHeight - gap).coerceAtLeast(0)
                val desiredViewerHeight = portraitViewerAspectRatio
                    ?.takeIf { it > 0f }
                    ?.let { (width / it).roundToInt() + portraitViewerExtraHeight.roundToPx() }
                    ?: Int.MAX_VALUE
                val actionsMaxHeight = (bodyHeight - minimumViewerHeight - gap).coerceAtLeast(0)
                val actionsPlaceable = children[2].measure(
                    Constraints(minWidth = width, maxWidth = width, maxHeight = actionsMaxHeight),
                )
                val remainingForViewer = (bodyHeight - actionsPlaceable.height - gap).coerceAtLeast(0)
                val fittedViewerHeight = min(desiredViewerHeight, remainingForViewer)
                val viewerPlaceable = children[1].measure(Constraints.fixed(width, fittedViewerHeight))
                layout(width, height) {
                    headerPlaceable.placeRelative(0, 0)
                    viewerPlaceable.placeRelative(0, bodyTop)
                    actionsPlaceable.placeRelative(0, bodyTop + fittedViewerHeight + gap)
                }
            }
        }
    }
}
