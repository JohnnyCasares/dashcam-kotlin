package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.domain.RoutePoint
import dev.dashcam.poc.domain.TripSummary
import dev.dashcam.poc.presentation.ConfirmDialog
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.PanelShape
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.formatDistance
import dev.dashcam.poc.presentation.formatDuration
import dev.dashcam.poc.presentation.formatSpeed
import dev.dashcam.poc.presentation.formatTime
import dev.dashcam.poc.presentation.settings.Detail
import dev.dashcam.poc.presentation.settings.Warning
import dev.dashcam.poc.presentation.usesMiles

/** Where the trip went, how far and how fast. */
@Composable
internal fun TripLogCard(state: TripLogUiState, isRunning: Boolean, viewModel: TripLogViewModel) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().clip(PanelShape).background(DashCamColors.Surface).padding(16.dp),
    ) {
        Text(Strings.TRIP_LOG, color = DashCamColors.Text, style = MaterialTheme.typography.titleMedium)
        state.view?.let { view ->
            if (view.route.isEmpty()) Detail(Strings.NO_ROUTE) else Route(view.route)
            Figures(view.summary)
            if (view.summary.hasGaps) Detail(Strings.LOG_HAS_GAPS)
        }
        state.failure?.let { Warning(Strings.tripLogFailure(it)) }
        if (isRunning) {
            Detail(Strings.LOG_IS_RUNNING)
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.view != null) LogButton(Strings.SHARE_LOG) { viewModel.ask(TripLogRequest.Share) }
                LogButton(Strings.DELETE_LOG) { viewModel.ask(TripLogRequest.Delete) }
            }
        }
    }
    when (state.request) {
        TripLogRequest.Share -> ConfirmDialog(
            title = Strings.SHARE_LOG_TITLE,
            text = Strings.SHARE_LOG_DETAILS,
            confirm = Strings.SHARE,
            isDestructive = false,
            onConfirm = viewModel::confirm,
            onCancel = viewModel::cancel,
        )
        TripLogRequest.Delete -> ConfirmDialog(
            title = Strings.DELETE_LOG_TITLE,
            text = Strings.DELETE_LOG_DETAILS,
            confirm = Strings.DELETE,
            onConfirm = viewModel::confirm,
            onCancel = viewModel::cancel,
        )
        null -> Unit
    }
}

@Composable
private fun LogButton(text: String, onClick: () -> Unit) {
    TextButton(onClick, Modifier.heightIn(min = 48.dp)) { Text(text) }
}

@Composable
private fun Figures(summary: TripSummary) {
    val usesMiles = usesMiles(Locale.current.region)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        summary.averageSpeed?.let { Figure(Strings.DISTANCE, formatDistance(summary.distanceMeters, usesMiles)) }
        Figure(Strings.DURATION, formatDuration(summary.endMs - summary.startMs))
        summary.averageSpeed?.let { Figure(Strings.AVERAGE_SPEED, formatSpeed(it, usesMiles)) }
        summary.topSpeed?.let { Figure(Strings.TOP_SPEED, formatSpeed(it.toDouble(), usesMiles)) }
        Figure(Strings.START, formatTime(summary.startMs))
        Figure(Strings.END, formatTime(summary.endMs))
    }
}

@Composable
private fun Figure(name: String, value: String) {
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(name, color = DashCamColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
        Text(value, color = DashCamColors.Text, style = MaterialTheme.typography.titleMedium)
    }
}

/** North is up. An open dot marks the start and a filled one the end. */
@Composable
private fun Route(route: List<List<RoutePoint>>) {
    val points = remember(route) { route.flatten() }
    Canvas(
        Modifier.fillMaxWidth().height(200.dp).clip(PanelShape).background(DashCamColors.Background).padding(16.dp)
            .semantics { contentDescription = Strings.ROUTE },
    ) {
        val left = points.minOf { it.x }
        val top = points.maxOf { it.y }
        val width = points.maxOf { it.x } - left
        val height = top - points.minOf { it.y }
        // A route is never a single place, so one of the two is more than nothing.
        val scale = minOf(
            if (width > 0) size.width / width else Double.MAX_VALUE,
            if (height > 0) size.height / height else Double.MAX_VALUE,
        )
        val margin = Offset(((size.width - width * scale) / 2).toFloat(), ((size.height - height * scale) / 2).toFloat())
        fun place(point: RoutePoint) =
            margin + Offset(((point.x - left) * scale).toFloat(), ((top - point.y) * scale).toFloat())

        for (leg in route) drawLeg(leg.map(::place))
        val dot = 6.dp.toPx()
        val start = place(points.first())
        drawCircle(DashCamColors.Background, dot, start)
        drawCircle(DashCamColors.Text, dot, start, style = Stroke(3.dp.toPx()))
        drawCircle(DashCamColors.Text, dot, place(points.last()))
    }
}

private fun DrawScope.drawLeg(points: List<Offset>) {
    val path = Path()
    points.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
    drawPath(path, DashCamColors.Accent, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}
