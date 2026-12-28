package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.domain.BatteryUse
import dev.dashcam.poc.domain.LogPoint
import dev.dashcam.poc.domain.PhoneLogSummary
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.PanelShape
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.chartRange
import dev.dashcam.poc.presentation.formatDuration
import dev.dashcam.poc.presentation.formatRate
import dev.dashcam.poc.presentation.formatTemperature
import dev.dashcam.poc.presentation.formatTime
import dev.dashcam.poc.presentation.settings.Detail
import dev.dashcam.poc.presentation.settings.Warning
import dev.dashcam.poc.presentation.temperatureIn
import dev.dashcam.poc.presentation.temperatureUnit
import dev.dashcam.poc.presentation.usesFahrenheit
import kotlin.math.roundToInt

private val texts = LogTexts(
    title = Strings.PHONE_LOG,
    share = Strings.SHARE_PHONE_LOG,
    shareTitle = Strings.SHARE_PHONE_LOG_TITLE,
    shareDetails = Strings.SHARE_PHONE_LOG_DETAILS,
    delete = Strings.DELETE_PHONE_LOG,
    deleteTitle = Strings.DELETE_PHONE_LOG_TITLE,
)

/** What the recording did to the phone. */
@Composable
internal fun PhoneLogCard(state: LogUiState<PhoneLogView>, isRunning: Boolean, viewModel: PhoneLogViewModel) {
    LogCard(texts, state, isRunning, viewModel) { view ->
        val usesFahrenheit = usesFahrenheit(Locale.current.region)
        PhoneFigures(view.summary, usesFahrenheit)
        Notes(view.summary, isRunning)
        LineChart(
            title = "${Strings.TEMPERATURE}, ${temperatureUnit(usesFahrenheit)}",
            points = view.temperatures.map { it.copy(value = temperatureIn(it.value, usesFahrenheit)) },
            leastSpan = 4,
        )
        LineChart(title = "${Strings.BATTERY}, %", points = view.batteryLevels, leastSpan = 10, limits = 0..100)
    }
}

@Composable
internal fun PhoneLogQuestion(state: LogUiState<PhoneLogView>, viewModel: PhoneLogViewModel) =
    LogQuestion(texts, state, viewModel)

@Composable
private fun PhoneFigures(summary: PhoneLogSummary, usesFahrenheit: Boolean) = Figures {
    Figure(Strings.DURATION, formatDuration(summary.durationMs))
    val (from, to) = summary.batteryFrom to summary.batteryTo
    if (from != null && to != null) Figure(Strings.BATTERY, Strings.fromTo("$from %", "$to %"))
    (summary.batteryUse as? BatteryUse.PerHour)?.let { Figure(Strings.BATTERY_USE, Strings.percentPerHour(it)) }
    summary.highestTemperature?.let {
        Figure(Strings.HIGHEST_TEMPERATURE, formatTemperature(it.toDouble(), usesFahrenheit))
    }
    summary.averageTemperature?.let { Figure(Strings.AVERAGE_TEMPERATURE, formatTemperature(it, usesFahrenheit)) }
    summary.worstHeat?.let { Figure(Strings.HEAT_WARNINGS, Strings.heatStatus(it)) }
    summary.inFrontMs?.let { Figure(Strings.IN_FRONT, formatDuration(it)) }
    summary.behindMs?.let { Figure(Strings.BEHIND, formatDuration(it)) }
    summary.picturesPerSecond?.let { Figure(Strings.PICTURES_PER_SECOND, formatRate(it)) }
    summary.longestGapMs?.let { Figure(Strings.LONGEST_GAP, Strings.milliseconds(it)) }
}

@Composable
private fun Notes(summary: PhoneLogSummary, isRunning: Boolean) {
    if (summary.wasCharging) Warning(Strings.WAS_CHARGING)
    if (!isRunning && !summary.hasEnd) Warning(Strings.PHONE_LOG_ENDS_EARLY)
    when (summary.batteryUse) {
        BatteryUse.TooShort -> Detail(Strings.TOO_SHORT_FOR_BATTERY_USE)
        BatteryUse.LevelRose -> Detail(Strings.BATTERY_LEVEL_ROSE)
        else -> Unit
    }
    Detail(Strings.PHONE_LOG_IS_ABOUT_THE_PHONE)
    if (summary.testedImpacts) Detail(Strings.IMPACTS_WERE_TESTED)
    val normalRate = summary.wantedPicturesPerSecond?.toDouble() ?: summary.picturesPerSecond
    if (summary.longestGapMs != null && normalRate != null) Detail(Strings.normalGap(normalRate))
}

/** At least [leastSpan] high, so that a small change does not look like a large one. */
@Composable
private fun LineChart(title: String, points: List<LogPoint>, leastSpan: Int, limits: IntRange? = null) {
    val startMs = points.firstOrNull()?.timeMs ?: return
    val endMs = points.last().timeMs
    if (startMs == endMs) return
    val range = chartRange(points.map { it.value }, leastSpan, limits)
    val description = Strings.chart(title, points.first().value.roundToInt(), points.last().value.roundToInt())
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth().clip(PanelShape).background(DashCamColors.Background).padding(12.dp)
            .clearAndSetSemantics { contentDescription = description },
    ) {
        Text(title, color = DashCamColors.Text, style = MaterialTheme.typography.bodyMedium)
        Label("${range.last}")
        Canvas(Modifier.fillMaxWidth().height(72.dp)) {
            val edge = 1.dp.toPx()
            for (y in listOf(0f, size.height)) {
                drawLine(DashCamColors.Surface, Offset(0f, y), Offset(size.width, y), edge)
            }
            val path = Path()
            points.forEachIndexed { i, (timeMs, value) ->
                val x = (timeMs - startMs).toFloat() / (endMs - startMs) * size.width
                val y = ((range.last - value) / (range.last - range.first)).toFloat() * size.height
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, DashCamColors.Accent, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Label("${range.first}")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Label(formatTime(startMs))
            Label(formatTime(endMs))
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, color = DashCamColors.SecondaryText, style = MaterialTheme.typography.bodySmall)
}
