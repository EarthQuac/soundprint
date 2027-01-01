package digital.anchorstudio.soundprint

import android.content.Context
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.Data
import java.text.NumberFormat
import java.util.Date

/** Only monotonic deadlines travel between the worker and UI. Never reuse them after a wait. */
data class ScanProgressTime(
    val condition: ScanCondition = ScanCondition.NORMAL,
    val deadline: Long = 0L,
    val stageOnly: Boolean = false
) {
    fun encode(data: Data): Data = Data.Builder().putAll(data)
        .putString("condition", condition.name)
        .putLong("deadline", if (condition.waiting) 0L else deadline)
        .putBoolean("stageOnly", stageOnly).build()

    companion object {
        fun decode(data: Data): ScanProgressTime {
            val condition = ScanCondition.entries.find { it.name == data.getString("condition") } ?: ScanCondition.NORMAL
            return if (condition.waiting) ScanProgressTime(condition)
            else ScanProgressTime(condition, data.getLong("deadline", 0L), data.getBoolean("stageOnly", false))
        }
    }
}

/** Smooth the completion point rather than averaging a series of decreasing durations. */
internal class ScanClock {
    private var last = ScanProgressTime()
    fun update(estimate: ScanEstimate?, condition: ScanCondition, now: Long = SystemClock.elapsedRealtime()): ScanProgressTime {
        if (condition.waiting || estimate == null) {
            last = ScanProgressTime(condition)
            return last
        }
        val target = now + estimate.millis
        val deadline = if (last.deadline <= now || last.stageOnly != estimate.stageOnly ||
            last.condition != condition || estimate.millis < 10_000) target
            else last.deadline + (target - last.deadline) / 3
        last = ScanProgressTime(condition, deadline, estimate.stageOnly)
        return last
    }
}

internal fun Context.scanDuration(millis: Long): String {
    val seconds = (millis.coerceAtLeast(1) - 1) / 1000 + 1
    val minutes = (seconds + 59) / 60
    val format = MeasureFormat.getInstance(resources.configuration.locales[0], MeasureFormat.FormatWidth.SHORT)
    return when {
        seconds < 60 -> format.formatMeasures(Measure(seconds, MeasureUnit.SECOND))
        minutes < 60 -> format.formatMeasures(Measure(minutes, MeasureUnit.MINUTE))
        minutes % 60 == 0L -> format.formatMeasures(Measure(minutes / 60, MeasureUnit.HOUR))
        else -> format.formatMeasures(Measure(minutes / 60, MeasureUnit.HOUR), Measure(minutes % 60, MeasureUnit.MINUTE))
    }
}

internal fun Context.scanCondition(condition: ScanCondition): String {
    return getString(when (condition) {
        ScanCondition.NORMAL -> return ""
        ScanCondition.COOLING -> R.string.scan_cooling
        ScanCondition.WARM -> R.string.scan_warm
        ScanCondition.SAVER -> R.string.scan_saver
        ScanCondition.LOW -> R.string.scan_low
        ScanCondition.BATTERY -> R.string.scan_battery
        ScanCondition.PLAYBACK -> R.string.scan_music
        ScanCondition.LIMITED -> R.string.scan_limited
        ScanCondition.CHARGE -> R.string.scan_plug
        ScanCondition.BUSY -> R.string.scan_busy
        ScanCondition.PAUSED -> R.string.scan_paused
        ScanCondition.QUEUED -> R.string.scan_queued
    })
}

internal fun Context.scanTimingLabel(time: ScanProgressTime): String {
    val notice = scanCondition(time.condition)
    if (time.condition.waiting) return notice
    val left = time.deadline - SystemClock.elapsedRealtime()
    val eta = when {
        left <= 0 -> getString(R.string.scan_estimating_live)
        time.stageOnly -> getString(R.string.scan_stage_left, scanDuration(left))
        else -> {
            val now = System.currentTimeMillis()
            val end = Date(now + left)
            val local = DateFormat.getTimeFormat(this).format(end)
            val day = DateFormat.getDateFormat(this)
            val finish = if (day.format(Date(now)) == day.format(end)) local else "${day.format(end)} $local"
            getString(R.string.scan_left, scanDuration(left), finish)
        }
    }
    return if (notice.isEmpty()) eta else "$eta\n$notice"
}

@Composable
internal fun LiveScanTiming(time: ScanProgressTime) {
    val context = LocalContext.current
    val label by produceState(context.scanTimingLabel(time), time, context) {
        while (true) {
            value = context.scanTimingLabel(time)
            val left = time.deadline - SystemClock.elapsedRealtime()
            if (time.condition.waiting || left <= 0) break
            delay(if (left < 60_000) 1_000 else minOf(left - 59_000, 15_000))
        }
    }
    Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

internal fun Context.scanCounts(done: Int, total: Int, percent: Int): String {
    val locale = resources.configuration.locales[0]
    val numbers = NumberFormat.getIntegerInstance(locale)
    return getString(R.string.scan_counts, numbers.format(done), numbers.format(total),
        NumberFormat.getPercentInstance(locale).format(percent.coerceIn(0, 100) / 100.0))
}

data class ScanPreview(val count: Int, val estimate: ScanEstimate?, val condition: ScanCondition) {
    val lengthy get() = estimate?.lengthy == true
}

/** Inline content for the existing guided scan and TwinSense tab. No second dialog. */
@Composable
internal fun ScanForecast(preview: ScanPreview?, mood: Boolean, onStart: (Boolean) -> Unit, onCancel: () -> Unit) {
    val app = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val estimate = preview?.estimate
    val long = preview?.lengthy == true
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (long) Text(stringResource(R.string.scan_warning), fontWeight = FontWeight.SemiBold,
            color = colors.onSurface, fontSize = 14.sp)
        val duration = if (estimate == null) stringResource(R.string.scan_estimating) else {
            val low = app.scanDuration(estimate.lower)
            val high = app.scanDuration(estimate.upper)
            val range = if (estimate.spread < .15 || low == high) app.scanDuration(estimate.millis)
                else stringResource(R.string.scan_range, low, high)
            stringResource(when {
                estimate.stageOnly -> R.string.scan_first_stage
                mood -> R.string.scan_mood_duration
                else -> R.string.scan_twin_duration
            }, range)
        }
        Text(duration, fontSize = 12.sp, color = colors.onSurfaceVariant)
        if (preview != null) {
            val count = NumberFormat.getIntegerInstance(app.resources.configuration.locales[0]).format(preview.count)
            Text(app.resources.getQuantityString(if (mood) R.plurals.scan_pending else R.plurals.scan_sources,
                preview.count, count), fontSize = 12.sp, color = colors.onSurfaceVariant)
            if (preview.condition != ScanCondition.NORMAL) Text(app.scanCondition(preview.condition),
                fontSize = 12.sp, color = colors.onSurfaceVariant)
        }
        if (long) {
            Text(stringResource(R.string.scan_advice), fontSize = 12.sp, color = colors.onSurfaceVariant)
            SoundprintControlGroup(110.dp, 3) {
                SoundprintButton(SoundprintTabAction(stringResource(R.string.scan_now), { onStart(false) },
                    SoundprintTabActionStyle.PRIMARY), Modifier.weight(1f))
                SoundprintButton(SoundprintTabAction(stringResource(R.string.scan_charging), { onStart(true) }), Modifier.weight(1f))
                SoundprintButton(SoundprintTabAction(stringResource(android.R.string.cancel), onCancel), Modifier.weight(1f))
            }
        }
    }
}
