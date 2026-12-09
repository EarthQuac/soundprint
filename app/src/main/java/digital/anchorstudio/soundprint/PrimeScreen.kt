package digital.anchorstudio.soundprint

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private suspend fun rampPrimeVolume(player: ExoPlayer?, target: Float) {
    if (player == null) return
    val start = player.volume
    repeat(8) { step ->
        player.volume = start + (target - start) * ((step + 1) / 8f)
        delay(16L)
    }
    player.volume = target
}

private suspend fun rampPrimePlayers(vocals: ExoPlayer?, beat: ExoPlayer?, vocalTarget: Float, beatTarget: Float) {
    kotlinx.coroutines.coroutineScope {
        launch { rampPrimeVolume(vocals, vocalTarget) }
        launch { rampPrimeVolume(beat, beatTarget) }
    }
}

/** The Prime page observes durable library preparation and only mixes cached stems. */
@Composable
internal fun PrimeScreen(track: MusicTrack, controller: MediaController?, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var stems by remember(track.id, track.modifiedAt, track.sizeBytes) { mutableStateOf<PrimeStemFiles?>(null) }
    var modelsInstalled by remember { mutableStateOf(false) }
    var status by remember(track.id) { mutableStateOf(PrimeQueueTrackStatus()) }
    var libraryTracks by remember { mutableStateOf(emptyList<MusicTrack>()) }
    var queueRunning by remember { mutableStateOf(false) }
    var queueRefreshTick by remember { mutableIntStateOf(0) }
    var automaticEnabled by remember { mutableStateOf(PrimeLibraryQueue.isAutomaticEnabled(context)) }
    var vocalLevel by remember(track.id) { mutableFloatStateOf(1f) }
    var beatLevel by remember(track.id) { mutableFloatStateOf(1f) }
    var previewing by remember(track.id) { mutableStateOf(false) }
    var originalPausedByPrime by remember(track.id) { mutableStateOf(false) }
    var originalWasPlaying by remember(track.id) { mutableStateOf(false) }
    var originalPositionMs by remember(track.id) { mutableLongStateOf(0L) }

    LaunchedEffect(track.id, track.modifiedAt, track.sizeBytes) {
        withContext(Dispatchers.IO) {
            modelsInstalled = PrimeModelInstaller.installed(context)
            stems = PrimeRepository.cached(context, track)
            libraryTracks = MusicLibraryRepository(context).tracks(availableOnly = true)
        }
        if (stems != null) PrimeLibraryQueue.markReady(context, track)
        while (isActive) {
            status = if (stems != null) PrimeQueueTrackStatus("ready", 100, "Vocals and beats are ready")
                else PrimeLibraryQueue.status(context, track.id)
            automaticEnabled = PrimeLibraryQueue.isAutomaticEnabled(context)
            queueRunning = withContext(Dispatchers.IO) {
                runCatching {
                    WorkManager.getInstance(context).getWorkInfosForUniqueWork(PrimeLibraryQueue.UNIQUE_WORK).get()
                        .any { !it.state.isFinished }
                }.getOrDefault(false)
            }
            val cached = withContext(Dispatchers.IO) { PrimeRepository.cached(context, track) }
            if (cached != null && stems == null) stems = cached
            if (cached == null && stems != null) stems = null
            queueRefreshTick++
            if (queueRefreshTick % 10 == 0) {
                val refreshed = withContext(Dispatchers.IO) {
                    MusicLibraryRepository(context).tracks(availableOnly = true)
                }
                libraryTracks = refreshed
            }
            delay(800L)
        }
    }

    val audioAttributes = remember {
        AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    }
    val vocalsPlayer = remember(stems?.vocals?.absolutePath) {
        stems?.takeIf { it.vocals.isFile }?.let {
            ExoPlayer.Builder(context).build().apply {
                setAudioAttributes(audioAttributes, false)
                setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(it.vocals)))
                prepare()
                volume = 0f
            }
        }
    }
    val beatPlayer = remember(stems?.accompaniment?.absolutePath) {
        stems?.takeIf { it.accompaniment.isFile }?.let {
            ExoPlayer.Builder(context).build().apply {
                setAudioAttributes(audioAttributes, false)
                setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(it.accompaniment)))
                prepare()
                volume = 0f
            }
        }
    }

    LaunchedEffect(previewing, vocalsPlayer, beatPlayer, vocalLevel, beatLevel) {
        val vocals = vocalsPlayer ?: return@LaunchedEffect
        val beats = beatPlayer ?: return@LaunchedEffect
        if (previewing) {
            if (!vocals.isPlaying && !beats.isPlaying) {
                vocals.play()
                beats.play()
            }
            rampPrimePlayers(vocals, beats, vocalLevel.coerceIn(0f, 1f), beatLevel.coerceIn(0f, 1f))
        } else rampPrimePlayers(vocals, beats, 0f, 0f)
    }

    LaunchedEffect(previewing, vocalsPlayer, beatPlayer) {
        val vocals = vocalsPlayer ?: return@LaunchedEffect
        val beats = beatPlayer ?: return@LaunchedEffect
        while (isActive && previewing) {
            if (vocals.playbackState == Player.STATE_ENDED || beats.playbackState == Player.STATE_ENDED) {
                vocals.pause()
                beats.pause()
                previewing = false
                break
            }
            if (abs(vocals.currentPosition - beats.currentPosition) > 70L) beats.seekTo(vocals.currentPosition)
            delay(250L)
        }
    }

    DisposableEffect(vocalsPlayer, beatPlayer) {
        onDispose {
            vocalsPlayer?.release()
            beatPlayer?.release()
        }
    }
    val latestPaused by rememberUpdatedState(originalPausedByPrime)
    val latestWasPlaying by rememberUpdatedState(originalWasPlaying)
    val latestPosition by rememberUpdatedState(originalPositionMs)
    DisposableEffect(controller) {
        onDispose {
            if (latestPaused) {
                controller?.seekTo(latestPosition.coerceAtLeast(0L))
                if (latestWasPlaying) controller?.play() else controller?.pause()
            }
        }
    }

    fun restoreOriginalPlayback(closeWhenDone: Boolean = false) {
        scope.launch {
            rampPrimePlayers(vocalsPlayer, beatPlayer, 0f, 0f)
            vocalsPlayer?.pause()
            beatPlayer?.pause()
            previewing = false
            if (originalPausedByPrime) {
                controller?.seekTo(originalPositionMs.coerceAtLeast(0L))
                if (originalWasPlaying) controller?.play() else controller?.pause()
                originalPausedByPrime = false
            }
            if (closeWhenDone) onClose()
        }
    }

    fun startPrimePlayback() {
        if (stems == null || !SoundprintProGate.require("Prime")) return
        if (!originalPausedByPrime) {
            originalPositionMs = controller?.currentPosition?.coerceAtLeast(0L) ?: 0L
            originalWasPlaying = controller?.playWhenReady == true
            controller?.pause()
            originalPausedByPrime = true
        }
        vocalsPlayer?.seekTo(originalPositionMs.coerceAtLeast(0L))
        beatPlayer?.seekTo(originalPositionMs.coerceAtLeast(0L))
        previewing = true
    }

    fun requestPreparation() {
        if (!SoundprintProGate.require("Prime")) return
        if (!track.isAvailable) {
            SoundprintNotificationCenter.error("Prime", "This song is no longer available in your library.")
            return
        }
        PrimeLibraryQueue.enqueueTrack(context, track.id)
        status = PrimeQueueTrackStatus("queued", 0, "Waiting in Prime queue")
        SoundprintNotificationCenter.info("Prime", "This song has been added to the preparation queue.")
    }

    val queueVersion = queueRefreshTick
    val queueStatuses = PrimeLibraryQueue.statuses(context)
    val activeTracks = libraryTracks.filter {
        val state = queueStatuses[it.id]?.state
        state == "processing" || state == "queued" || state == "failed"
    }
    val readyCount = libraryTracks.count { queueStatuses[it.id]?.state == "ready" }
    val processingCount = libraryTracks.count { queueStatuses[it.id]?.state == "processing" }
    val queuedCount = libraryTracks.count { queueStatuses[it.id]?.state == "queued" }
    val failedCount = libraryTracks.count { queueStatuses[it.id]?.state == "failed" }
    @Suppress("UNUSED_VARIABLE") val observedQueueVersion = queueVersion
    val stemsReady = stems != null
    val currentBusy = !stemsReady && (status.state == "queued" || status.state == "processing")
    val currentStatusText = when {
        stemsReady -> "Separation completed · ready to play"
        status.state == "processing" -> status.stage.ifBlank { "Stem separation in progress" }
        status.state == "queued" -> "Stem separation queued"
        status.state == "failed" -> "Separation failed · retry this song"
        status.state == "paused" -> "Preparation paused"
        else -> "This song hasn't been prepared yet"
    }

    SoundprintTab(
        title = "Prime",
        subtitle = "Prepare your library once. Mix vocals and beats instantly while listening.",
        icon = SoundprintIcons.AudioLines,
        context = SoundprintTabContext.AUDIO_EDITOR,
        maxWidthOverride = 560.dp,
        onDismissRequest = { restoreOriginalPlayback(closeWhenDone = true) },
        actions = listOf(SoundprintTabAction("Done", { restoreOriginalPlayback(closeWhenDone = true) }, SoundprintTabActionStyle.PRIMARY)),
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(track.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(currentStatusText, fontSize = 10.sp, color = if (stemsReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (currentBusy) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            CircularProgressIndicator(
                                progress = { (status.percent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.2.dp
                            )
                            Column(Modifier.weight(1f)) {
                                Text("Stem separation in progress", fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                Text(status.stage.ifBlank { "Preparing vocals and beats" } + " · " + status.percent + "%", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (status.state == "failed") Text(status.error ?: "Prime couldn't prepare this song.", fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
                }

                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Automatic library preparation", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("Prepare existing and newly imported songs in the background.", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        SoundprintSwitch(checked = automaticEnabled, onCheckedChange = { enabled ->
                            if (!SoundprintProGate.require("Prime")) return@SoundprintSwitch
                            automaticEnabled = enabled
                            PrimeLibraryQueue.setAutomaticEnabled(context, enabled)
                            if (enabled) SoundprintNotificationCenter.info("Prime enabled", "Your library has been added to the background preparation queue.")
                            else SoundprintNotificationCenter.info("Prime paused", "Automatic preparation has been turned off.")
                        })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(readyCount.toString() + " ready", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                        Text(processingCount.toString() + " processing", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(queuedCount.toString() + " queued", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (failedCount > 0) Text(failedCount.toString() + " failed", fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
                    }
                    if (queueRunning) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("Prime is preparing your library in the background. You can keep using SoundPrint.", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (failedCount > 0) {
                        TextButton(
                            onClick = { PrimeLibraryQueue.enqueueAll(context) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Retry failed songs") }
                    }
                    if (activeTracks.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text("Preparation queue", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            activeTracks.take(5).forEach { queuedTrack ->
                                val itemStatus = queueStatuses[queuedTrack.id] ?: PrimeQueueTrackStatus()
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text(queuedTrack.title, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(queuedTrack.artist, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Text(
                                        when (itemStatus.state) {
                                            "processing" -> "Processing " + itemStatus.percent + "%"
                                            "queued" -> "Queued"
                                            "failed" -> "Failed"
                                            else -> "Ready"
                                        },
                                        fontSize = 9.sp,
                                        color = if (itemStatus.state == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (activeTracks.size > 5) Text("+" + (activeTracks.size - 5) + " more songs in the queue", fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (!stemsReady && !currentBusy && (!automaticEnabled || !queueRunning)) {
                        Button(
                            onClick = {
                                if (automaticEnabled) PrimeLibraryQueue.enqueueAll(context) else requestPreparation()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                when {
                                    automaticEnabled && failedCount > 0 -> "Retry library preparation"
                                    automaticEnabled -> "Resume library preparation"
                                    modelsInstalled -> "Prepare this song"
                                    else -> "Install Prime and prepare this song"
                                }
                            )
                        }
                    }
                }

                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Text("Live mix controls", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (stemsReady) "Move either slider while Prime is playing. Changes are immediate; no AI processing is triggered."
                        else "These controls unlock as soon as this song's two stems are ready.",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("VOCALS", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Text((vocalLevel * 100).toInt().toString() + "%", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(value = vocalLevel, onValueChange = { vocalLevel = it }, valueRange = 0f..1f, enabled = stemsReady)
                        Text("Lower to 0% to mute the singer and hear the beat.", fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("BEATS", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Text((beatLevel * 100).toInt().toString() + "%", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(value = beatLevel, onValueChange = { beatLevel = it }, valueRange = 0f..1f, enabled = stemsReady)
                        Text("Lower to 0% to mute the instruments and hear the vocals.", fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        Button(
                            onClick = { if (previewing) restoreOriginalPlayback() else startPrimePlayback() },
                            enabled = stemsReady,
                            modifier = Modifier.weight(1f)
                        ) { Text(if (previewing) "Pause Prime" else "Play with Prime") }
                        TextButton(onClick = { vocalLevel = 1f; beatLevel = 1f }, enabled = stemsReady) { Text("Reset mix") }
                    }
                    if (previewing) {
                        Text("Prime is playing both stems together. The original player is paused and will be restored when you leave Prime.", fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    )
}
