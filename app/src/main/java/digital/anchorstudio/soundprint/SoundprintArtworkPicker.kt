package digital.anchorstudio.soundprint

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Shared artwork source chooser for the metadata editor and the audio tag editor.
 * The catalogue is built from the same bundled covers used by Soundprint's library.
 */
@Composable
internal fun SoundprintArtworkPickerDialog(
    currentUri: String?,
    onDismiss: () -> Unit,
    onChooseFromDevice: () -> Unit,
    onSelect: (String) -> Unit
) {
    val context = LocalContext.current
    val catalogue = remember(context.packageName) { SoundprintArtwork.catalogueUris(context) }
    var showCatalogue by remember { mutableStateOf(false) }

    SoundprintTab(
        title = if (showCatalogue) "SoundPrint catalogue" else "Choose artwork",
        subtitle = if (showCatalogue) "Pick a cover from the SoundPrint collection" else "Choose where your song cover comes from",
        icon = SoundprintIcons.Image,
        context = SoundprintTabContext.AUDIO_EDITOR,
        onDismissRequest = onDismiss,
        content = {
            if (showCatalogue) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 470.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(catalogue) { index, uri ->
                        val selected = currentUri == uri
                        Column(
                            Modifier.clip(RoundedCornerShape(13.dp))
                                .clickable { onSelect(uri) }
                                .padding(3.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null
                            ) {
                                NativeArtwork(
                                    uri,
                                    "soundprint-catalogue-$index",
                                    Modifier.fillMaxWidth().aspectRatio(1f).padding(if (selected) 2.dp else 0.dp),
                                    10
                                )
                            }
                            Text(
                                "Artwork ${index + 1}",
                                fontSize = 10.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            } else {
                Surface(
                    modifier = Modifier.fillMaxWidth().clickable { showCatalogue = true },
                    shape = RoundedCornerShape(17.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f)
                ) {
                    SoundprintArtworkRow(
                        modifier = Modifier.padding(14.dp),
                        cover = {
                            Box(
                                Modifier.size(58.dp).clip(RoundedCornerShape(13.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                NativeArtwork(
                                    SoundprintArtwork.uri(context, "soundprint-artwork-picker"),
                                    "soundprint-artwork-picker",
                                    Modifier.fillMaxWidth().aspectRatio(1f),
                                    12
                                )
                            }
                        },
                        details = {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("SoundPrint catalogue", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                                Text("Browse all ${catalogue.size} built-in covers", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        action = {
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary.copy(alpha = 0.13f)) { Text("Browse", Modifier.padding(horizontal = 12.dp, vertical = 7.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold) }
                        }
                    )
                }
                Surface(
                    modifier = Modifier.fillMaxWidth().clickable(onClick = onChooseFromDevice),
                    shape = RoundedCornerShape(17.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f)
                ) {
                    SoundprintArtworkRow(
                        modifier = Modifier.padding(14.dp),
                        cover = {
                            Surface(
                                modifier = Modifier.size(58.dp),
                                shape = RoundedCornerShape(13.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text("＋", fontSize = 28.sp, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        },
                        details = {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Choose from device", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                                Text("Open your gallery or file manager", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        action = {
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary.copy(alpha = 0.13f)) { Text("Open", Modifier.padding(horizontal = 12.dp, vertical = 7.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold) }
                        }
                    )
                }
            }
        },
        actions = if (showCatalogue) listOf(
            SoundprintTabAction("Back", onClick = { showCatalogue = false }, style = SoundprintTabActionStyle.SECONDARY)
        ) else listOf(
            SoundprintTabAction("Cancel", onClick = onDismiss, style = SoundprintTabActionStyle.SECONDARY)
        )
    )
}
