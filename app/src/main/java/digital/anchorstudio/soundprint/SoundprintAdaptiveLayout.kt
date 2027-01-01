package digital.anchorstudio.soundprint

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Use the actual panel width, including in split screen. Weighted children share each line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SoundprintControlGroup(
    minCell: Dp,
    maxColumns: Int,
    modifier: Modifier = Modifier,
    gap: Dp = 8.dp,
    content: @Composable RowScope.() -> Unit
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val cell = minCell * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val columns = ((maxWidth + gap) / (cell + gap)).toInt().coerceIn(1, maxColumns)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            maxItemsInEachRow = columns,
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
            itemVerticalAlignment = Alignment.CenterVertically,
            content = content
        )
    }
}

/** Never leave the description in the sliver between a cover and an intrinsic-width action. */
@Composable
internal fun SoundprintArtworkRow(
    modifier: Modifier = Modifier,
    cover: @Composable () -> Unit,
    details: @Composable () -> Unit,
    action: @Composable () -> Unit
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val inlineAction = maxWidth >= 68.dp + 104.dp * scale
        if (maxWidth >= 84.dp + 268.dp * scale) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                cover()
                Column(Modifier.weight(1f)) { details() }
                action()
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (inlineAction) {
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        cover()
                        action()
                    }
                } else {
                    cover()
                    action()
                }
                details()
            }
        }
    }
}
