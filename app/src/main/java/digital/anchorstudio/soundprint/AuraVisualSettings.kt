package digital.anchorstudio.soundprint

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun AuraVisualSettings(
    world: AuraWorld, settling: Boolean, strength: AuraStrength, quality: AuraQuality,
    reduced: Boolean, primary: Color, secondary: Color, playing: Boolean, dismiss: () -> Unit,
    onSelect: (AuraWorld) -> Unit, onStrength: (AuraStrength) -> Unit,
    onQuality: (AuraQuality) -> Unit, onReduced: (Boolean) -> Unit
) {
    SoundprintTab(
        title = "Visualizer", subtitle = "Swipe across Aura to change worlds.",
        context = SoundprintTabContext.NOW_PLAYING,
        presentation = SoundprintTabPresentation.BOTTOM_SHEET, onDismissRequest = dismiss,
        content = {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AuraWorld.entries.forEach { item ->
                    val selected = item == world
                    val shape = RoundedCornerShape(16.dp)
                    Column(
                        Modifier.width(112.dp).clip(shape).background(Color(0xFF030309))
                            .border(1.dp, if (selected) primary else Color.Transparent, shape)
                            .selectable(selected, enabled = !settling, role = Role.RadioButton, onClick = { onSelect(item) })
                            .padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        AuraPreview(item, primary, secondary, selected && playing && !reduced)
                        Text(item.label, color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Text("Intensity", Modifier.padding(top = 18.dp), style = MaterialTheme.typography.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AuraStrength.entries.forEach { item ->
                    FilterChip(selected = strength == item, onClick = { onStrength(item) }, label = { Text(item.label) })
                }
            }
            Text("Quality", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AuraQuality.entries.forEach { item ->
                    FilterChip(selected = quality == item, onClick = { onQuality(item) }, label = { Text(item.label) })
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Reduce motion", Modifier.weight(1f))
                SoundprintSwitch(checked = reduced, onCheckedChange = onReduced)
            }
        }
    )
}

/** Small illustrative thumbnails. Only the selected tile ticks, at ~15 Hz. */
@Composable
private fun AuraPreview(world: AuraWorld, first: Color, second: Color, animate: Boolean) {
    val clock = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(animate) {
        if (animate) while (true) {
            delay(66)
            clock.floatValue += .066f
        }
    }
    Spacer(Modifier.fillMaxWidth().height(80.dp).drawWithCache {
        val path = Path()
        val a = lerp(first, Color.Cyan, .25f)
        val b = lerp(second, Color(0xFFB36AFF), .25f)
        val brush = Brush.horizontalGradient(listOf(a, b))
        val mist = Brush.radialGradient(listOf(a.copy(alpha = .46f), b.copy(alpha = .14f), Color.Transparent))
        val stroke = Stroke(.8.dp.toPx())
        onDrawBehind {
            val t = clock.floatValue
            val r = size.minDimension * .31f
            drawRect(mist)
            when (world) {
                AuraWorld.SILK -> repeat(13) { i ->
                    path.rewind()
                    path.moveTo(0f, center.y + r * .5f * sin(t + i * .14f))
                    path.cubicTo(center.x, r * (sin(t) + i * .15f),
                        center.x, size.height + r * cos(t + i * .29f), size.width, center.y - i * r * .04f)
                    drawPath(path, brush, alpha = .56f, style = stroke)
                }
                AuraWorld.DREAMSPACE -> repeat(92) { i ->
                    val p = center + Offset(sin(i * 7.71f + .18f * t), cos(i * 4.47f + .21f * t)) * (r * (i % 19) * .096f)
                    drawCircle(if (i % 2 == 0) a else b, (.44f + (i % 4) * .15f).dp.toPx(), p)
                }
                else -> {
                    repeat(12) { i ->
                        val radius = when (world) {
                            AuraWorld.ECLIPSE -> r * (1f + i * .012f)
                            AuraWorld.PULSE -> r * (.92f + .1f * sin(t * 2f))
                            else -> r * (.18f + (i + t) % 12f * .115f)
                        }
                        path.rewind()
                        for (k in 0..64) {
                            val angle = k * .09817477f
                            val d = radius * (1f + .085f * sin(angle * 5f + t + i * .38f))
                            val x = center.x + d * cos(angle)
                            val y = center.y + d * sin(angle) * if (world == AuraWorld.PULSE) cos(i * .14f + t) else 1f
                            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(path, brush, alpha = .57f, style = stroke)
                    }
                    if (world == AuraWorld.ECLIPSE) drawCircle(Color.Black, r)
                }
            }
        }
    })
}
