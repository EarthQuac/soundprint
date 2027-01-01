package digital.anchorstudio.soundprint

import android.content.Context
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.SystemClock
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.Data
import java.text.NumberFormat

/** Only monotonic deadlines travel between the worker and UI. Never reuse them after a wait. */
data class ScanProgressTime(
    val condition: ScanCondition = ScanCondition.NORMAL,
    val deadline: Long = 0L,
    val stageOnly: Boolean = false,
    val chargeMinutes: Int = 0
) {
    fun encode(data: Data): Data = Data.Builder().putAll(data)
        .putString("condition", condition.name)
        .putLong("deadline", if (condition.waiting) 0L else deadline)
        .putInt("chargeMinutes", if (condition == ScanCondition.CHARGE) chargeMinutes else 0)
        .putBoolean("stageOnly", stageOnly).build()

    companion object {
        fun decode(data: Data): ScanProgressTime {
            val condition = ScanCondition.entries.find { it.name == data.getString("condition") } ?: ScanCondition.NORMAL
            if (condition == ScanCondition.CHARGE) return ScanProgressTime(condition,
                chargeMinutes = data.getInt("chargeMinutes", 0))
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
    val minutes = seconds / 60
    val format = MeasureFormat.getInstance(resources.configuration.locales[0], MeasureFormat.FormatWidth.SHORT)
    return when {
        seconds < 60 -> format.formatMeasures(Measure(seconds, MeasureUnit.SECOND))
        minutes < 60 && seconds % 60 != 0L -> format.formatMeasures(Measure(minutes, MeasureUnit.MINUTE), Measure(seconds % 60, MeasureUnit.SECOND))
        minutes < 60 -> format.formatMeasures(Measure(minutes, MeasureUnit.MINUTE))
        minutes % 60 == 0L -> format.formatMeasures(Measure(minutes / 60, MeasureUnit.HOUR))
        else -> format.formatMeasures(Measure(minutes / 60, MeasureUnit.HOUR), Measure(minutes % 60, MeasureUnit.MINUTE))
    }
}

internal fun Context.scanCondition(condition: ScanCondition): String {
    return getString(when (condition) {
        ScanCondition.NORMAL, ScanCondition.WARM, ScanCondition.SAVER, ScanCondition.LOW,
        ScanCondition.PLAYBACK, ScanCondition.LIMITED -> return ""
        ScanCondition.COOLING -> R.string.scan_cooling
        ScanCondition.BATTERY -> R.string.scan_battery
        ScanCondition.CHARGE -> R.string.scan_plug
        ScanCondition.BUSY -> R.string.scan_busy
        ScanCondition.PAUSED -> R.string.scan_paused
        ScanCondition.QUEUED -> R.string.scan_queued
    })
}

private fun Context.scanEta(millis: Long, stageOnly: Boolean): String =
    if (millis <= 0) getString(R.string.scan_estimating)
    else getString(if (stageOnly) R.string.scan_stage_left else R.string.scan_left, scanDuration(millis))

internal fun Context.scanTimingLabel(time: ScanProgressTime): String {
    if (time.condition == ScanCondition.CHARGE && time.chargeMinutes > 0) {
        return getString(R.string.scan_charge_countdown, scanDuration(time.chargeMinutes * 60_000L))
    }
    if (time.condition.waiting) return scanCondition(time.condition)
    return scanEta(time.deadline - SystemClock.elapsedRealtime(), time.stageOnly)
}

@Composable
internal fun LiveScanTiming(time: ScanProgressTime) {
    val context = LocalContext.current
    val label by produceState(context.scanTimingLabel(time), time, context) {
        while (true) {
            value = context.scanTimingLabel(time)
            val left = time.deadline - SystemClock.elapsedRealtime()
            if (time.condition.waiting || left <= 0) break
            delay(if (left < 3_600_000) 1_000 else minOf(left - 3_599_000, 15_000))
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
internal fun ScanForecast(
    preview: ScanPreview?,
    chargingOnly: Boolean,
    onChargingChange: (Boolean) -> Unit,
    onStart: (Boolean) -> Unit,
    onCancel: () -> Unit
) {
    val app = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val estimate = preview?.estimate
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(app.scanEta(estimate?.millis ?: 0L, estimate?.stageOnly == true),
            fontSize = 12.sp, color = colors.onSurfaceVariant)
        ScanChargingCheckbox(chargingOnly, onChargingChange)
        if (preview?.lengthy == true) {
            SoundprintControlGroup(110.dp, 2) {
                SoundprintButton(SoundprintTabAction(stringResource(R.string.scan_now), { onStart(chargingOnly) },
                    SoundprintTabActionStyle.PRIMARY), Modifier.weight(1f))
                SoundprintButton(SoundprintTabAction(stringResource(android.R.string.cancel), onCancel), Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun ScanChargingCheckbox(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, role = Role.Checkbox, onValueChange = onChange),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(stringResource(R.string.scan_charging), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}
