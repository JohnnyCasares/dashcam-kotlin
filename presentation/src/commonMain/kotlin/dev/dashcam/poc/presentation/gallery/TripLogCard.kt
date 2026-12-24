package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.PanelShape
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.formatDistance
import dev.dashcam.poc.presentation.formatDuration
import dev.dashcam.poc.presentation.formatSpeed
import dev.dashcam.poc.presentation.formatTime
import dev.dashcam.poc.presentation.settings.Detail
import dev.dashcam.poc.presentation.usesMiles

private val texts = LogTexts(
    title = Strings.TRIP_LOG,
    share = Strings.SHARE_LOG,
    shareTitle = Strings.SHARE_LOG_TITLE,
    shareDetails = Strings.SHARE_LOG_DETAILS,
    delete = Strings.DELETE_LOG,
    deleteTitle = Strings.DELETE_LOG_TITLE,
)

/** Where the trip went, how far and how fast. */
@Composable
internal fun TripLogCard(state: LogUiState<TripLogView>, isRunning: Boolean, viewModel: TripLogViewModel) {
    LogCard(texts, state, isRunning, viewModel) { view ->
        if (view.route.isEmpty()) Detail(Strings.NO_ROUTE) else Route(view.route)
        TripFigures(view.summary)
        if (view.summary.hasGaps) Detail(Strings.LOG_HAS_GAPS)
    }
}

@Composable
internal fun TripLogQuestion(state: LogUiState<TripLogView>, viewModel: TripLogViewModel) =
    LogQuestion(texts, state, viewModel)

@Composable
private fun TripFigures(summary: TripSummary) {
    val usesMiles = usesMiles(Locale.current.region)
    Figures {
        summary.averageSpeed?.let { Figure(Strings.DISTANCE, formatDistance(summary.distanceMeters, usesMiles)) }
        Figure(Strings.DURATION, formatDuration(summary.endMs - summary.startMs))
        summary.averageSpeed?.let { Figure(Strings.AVERAGE_SPEED, formatSpeed(it, usesMiles)) }
        summary.topSpeed?.let { Figure(Strings.TOP_SPEED, formatSpeed(it.toDouble(), usesMiles)) }
        Figure(Strings.START, formatTime(summary.startMs))
        Figure(Strings.END, formatTime(summary.endMs))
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
