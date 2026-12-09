package digital.anchorstudio.soundprint

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private suspend fun rampPrimeVolume(player: ExoPlayer?, target: Float) {
    if (player == null) return
    val start = player.volume
    repeat(8) { step ->
        val fraction = (step + 1) / 8f
        player.volume = start + (target - start) * fraction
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

private enum class PrimeMixMode(val title: String, val description: String) {
    ORIGINAL("Original", "Return to the original track"),
    VOCALS("Prime Vocals", "Remove the beat"),
    BEAT("Prime Beat", "Remove the vocals")
}

/**
 * Prime is a dedicated page opened from Audio Lab. Separation runs in WorkManager and the
 * original MediaSession queue is never replaced. Preview uses two temporary players and restores
 * the original service position/play state when the page is closed.
 */
@Composable
internal fun PrimeScreen(
    track: MusicTrack,
    controller: MediaController?,
    onClose: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var stems by remember(track.id, track.modifiedAt, track.sizeBytes) { mutableStateOf<PrimeStemFiles?>(null) }
    var modelsInstalled by remember { mutableStateOf(false) }
    var workId by remember(track.id) { mutableStateOf<UUID?>(null) }
    var workProgress by remember(track.id) { mutableFloatStateOf(0f) }
    var workStage by remember(track.id) { mutableStateOf("Ready to separate") }
    var workRunning by remember(track.id) { mutableStateOf(false) }
    var errorMessage by remember(track.id) { mutableStateOf<String?>(null) }
    var mixMode by remember(track.id) { mutableStateOf(PrimeMixMode.ORIGINAL) }
    var vocalLevel by remember(track.id) { mutableFloatStateOf(0.75f) }
    var pitchSemitones by remember(track.id) { mutableFloatStateOf(0f) }
    var previewing by remember(track.id) { mutableStateOf(false) }
    var originalPausedByPrime by remember(track.id) { mutableStateOf(false) }
    var originalWasPlaying by remember(track.id) { mutableStateOf(false) }
    var originalPositionMs by remember(track.id) { mutableLongStateOf(0L) }

    LaunchedEffect(track.id, track.modifiedAt, track.sizeBytes) {
        modelsInstalled = withContext(Dispatchers.IO) { PrimeModelInstaller.installed(context) }
        stems = withContext(Dispatchers.IO) { PrimeRepository.cached(context, track) }
        val pending = withContext(Dispatchers.IO) {
            runCatching {
                WorkManager.getInstance(context).getWorkInfosForUniqueWork(PrimeRepository.workName(track.id)).get()
                    .firstOrNull { !it.state.isFinished }
            }.getOrNull()
        }
        if (pending != null) {
            workId = pending.id
            workRunning = true
        }
    }

    LaunchedEffect(workId) {
        val id = workId ?: return@LaunchedEffect
        while (true) {
            val info = withContext(Dispatchers.IO) {
                runCatching { WorkManager.getInstance(context).getWorkInfoById(id).get() }.getOrNull()
            } ?: break
            workProgress = info.progress.getInt(PrimeSeparationWorker.KEY_PROGRESS, workProgress.toInt()).toFloat()
            workStage = info.progress.getString(PrimeSeparationWorker.KEY_STAGE) ?: workStage
            when (info.state) {
                WorkInfo.State.SUCCEEDED -> {
                    val result = withContext(Dispatchers.IO) {
                        PrimeRepository.cached(context, track) ?: run {
                            val vocals = info.outputData.getString(PrimeSeparationWorker.KEY_VOCALS_PATH)
                            val accompaniment = info.outputData.getString(PrimeSeparationWorker.KEY_ACCOMPANIMENT_PATH)
                            if (vocals != null && accompaniment != null) PrimeStemFiles(File(vocals), File(accompaniment)) else null
                        }
                    }
                    stems = result
                    workRunning = false
                    workProgress = 100f
                    modelsInstalled = withContext(Dispatchers.IO) { PrimeModelInstaller.installed(context) }
                    workStage = if (result != null) "Both stems are ready" else "Prime finished without usable stem files"
                    if (result == null) errorMessage = "Prime finished, but the separated audio files could not be found. Please try again."
                    workId = null
                    break
                }
                WorkInfo.State.FAILED -> {
                    errorMessage = info.outputData.getString(PrimeSeparationWorker.KEY_ERROR)
                        ?: "Prime could not separate this track."
                    workRunning = false
                    workId = null
                    break
                }
                WorkInfo.State.CANCELLED -> {
                    workRunning = false
                    workStage = "Separation cancelled"
                    workId = null
                    break
                }
                else -> {
                    workRunning = true
                    delay(450L)
                }
            }
        }
    }

    val audioAttributes = remember {
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
    }
    val vocalsPlayer = remember(stems?.vocals?.absolutePath) {
        stems?.takeIf { it.vocals.isFile }?.let {
            ExoPlayer.Builder(context).build().apply {
                setAudioAttributes(audioAttributes, false)
                setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(it.vocals)))
                prepare()
            }
        }
    }
    val accompanimentPlayer = remember(stems?.accompaniment?.absolutePath) {
        stems?.takeIf { it.accompaniment.isFile }?.let {
            ExoPlayer.Builder(context).build().apply {
                setAudioAttributes(audioAttributes, false)
                setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(it.accompaniment)))
                prepare()
            }
        }
    }

    LaunchedEffect(vocalsPlayer, accompanimentPlayer, pitchSemitones) {
        val ratio = 2.0.pow(pitchSemitones.toDouble() / 12.0).toFloat().coerceIn(0.5f, 2f)
        vocalsPlayer?.playbackParameters = PlaybackParameters(1f, ratio)
    }
    LaunchedEffect(vocalsPlayer, accompanimentPlayer, mixMode, vocalLevel, previewing) {
        val vocals = vocalsPlayer ?: return@LaunchedEffect
        val beat = accompanimentPlayer ?: return@LaunchedEffect
        if (previewing && mixMode != PrimeMixMode.ORIGINAL) {
            if (!vocals.isPlaying && !beat.isPlaying) {
                vocals.volume = 0f
                beat.volume = 0f
                vocals.play()
                beat.play()
            }
            val vocalTarget = if (mixMode == PrimeMixMode.VOCALS) vocalLevel.coerceIn(0f, 1f) else 0f
            val beatTarget = if (mixMode == PrimeMixMode.BEAT) 1f else 0f
            rampPrimePlayers(vocals, beat, vocalTarget, beatTarget)
        } else if (!previewing) {
            vocals.volume = 0f
            beat.volume = 0f
        }
    }
    LaunchedEffect(previewing, vocalsPlayer, accompanimentPlayer) {
        val vocals = vocalsPlayer ?: return@LaunchedEffect
        val beat = accompanimentPlayer ?: return@LaunchedEffect
        while (isActive && previewing) {
            if (vocals.playbackState == Player.STATE_ENDED) {
                vocals.pause()
                beat.pause()
                previewing = false
                break
            }
            val drift = abs(vocals.currentPosition - beat.currentPosition)
            if (drift > 70L) beat.seekTo(vocals.currentPosition)
            delay(250L)
        }
    }

    DisposableEffect(vocalsPlayer, accompanimentPlayer) {
        onDispose {
            vocalsPlayer?.release()
            accompanimentPlayer?.release()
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

    fun startWork() {
        if (!SoundprintProGate.require("Prime")) return
        if (!track.isAvailable) {
            errorMessage = "This track is not currently available in your library."
            return
        }
        if (!PrimeRepository.hasEnoughStorage(context, track.durationMs, modelsInstalled)) {
            errorMessage = "Free up storage before separating this track. Prime needs room for two audio stems."
            return
        }
        errorMessage = null
        workProgress = 0f
        workStage = "Waiting for Prime"
        workRunning = true
        val request = OneTimeWorkRequestBuilder<PrimeSeparationWorker>()
            .setInputData(
                workDataOf(
                    PrimeSeparationWorker.KEY_TRACK_ID to track.id,
                    PrimeSeparationWorker.KEY_URI to track.uri,
                    PrimeSeparationWorker.KEY_MODIFIED_AT to track.modifiedAt,
                    PrimeSeparationWorker.KEY_SIZE_BYTES to track.sizeBytes,
                    PrimeSeparationWorker.KEY_DURATION_MS to track.durationMs
                )
            )
            .addTag("soundprint-prime")
            .build()
        val workName = PrimeRepository.workName(track.id)
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName,
            ExistingWorkPolicy.KEEP,
            request
        )
        // KEEP may attach us to an already-running request, so observe the actual unique-work ID.
        scope.launch {
            val activeId = withContext(Dispatchers.IO) {
                runCatching {
                    WorkManager.getInstance(context).getWorkInfosForUniqueWork(workName).get()
                        .firstOrNull { !it.state.isFinished }?.id
                }.getOrNull()
            }
            workId = activeId ?: request.id
        }
    }

    fun restoreOriginalPlayback(closeWhenDone: Boolean = false) {
        if (previewing) {
            scope.launch {
                rampPrimePlayers(vocalsPlayer, accompanimentPlayer, 0f, 0f)
                vocalsPlayer?.pause()
                accompanimentPlayer?.pause()
                previewing = false
                if (originalPausedByPrime) {
                    controller?.seekTo(originalPositionMs.coerceAtLeast(0L))
                    if (originalWasPlaying) controller?.play() else controller?.pause()
                    originalPausedByPrime = false
                }
                if (closeWhenDone) onClose()
            }
        } else {
            if (originalPausedByPrime) {
                controller?.seekTo(originalPositionMs.coerceAtLeast(0L))
                if (originalWasPlaying) controller?.play() else controller?.pause()
                originalPausedByPrime = false
            }
            if (closeWhenDone) onClose()
        }
    }

    fun closePage() {
        restoreOriginalPlayback(closeWhenDone = true)
    }

    fun selectMode(option: PrimeMixMode) {
        if (option != PrimeMixMode.ORIGINAL && !SoundprintProGate.require("Prime")) return
        if (option == PrimeMixMode.ORIGINAL) restoreOriginalPlayback()
        mixMode = option
    }

    fun togglePreview() {
        if (mixMode == PrimeMixMode.ORIGINAL) return
        if (!SoundprintProGate.require("Prime")) return
        val vocals = vocalsPlayer ?: return
        val beat = accompanimentPlayer ?: return
        if (previewing) {
            scope.launch {
                rampPrimePlayers(vocals, beat, 0f, 0f)
                vocals.pause()
                beat.pause()
                previewing = false
            }
        } else {
            if (!originalPausedByPrime) {
                originalPositionMs = controller?.currentPosition?.coerceAtLeast(0L) ?: 0L
                originalWasPlaying = controller?.playWhenReady == true
                controller?.pause()
                originalPausedByPrime = true
            }
            val start = if (vocals.playbackState == Player.STATE_ENDED) 0L else vocals.currentPosition
            vocals.seekTo(start)
            beat.seekTo(start)
            previewing = true
        }
    }

    SoundprintTab(
        title = "Prime",
        subtitle = "Separate vocals and instrumentals, then shape the vocal stem.",
        icon = SoundprintIcons.AudioLines,
        context = SoundprintTabContext.AUDIO_EDITOR,
        maxWidthOverride = 560.dp,
        onDismissRequest = ::closePage,
        actions = listOf(SoundprintTabAction("Done", ::closePage, SoundprintTabActionStyle.PRIMARY)),
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(track.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (modelsInstalled) "On-device models installed" else "First run downloads the separation models",
                        Modifier.padding(top = 4.dp),
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (stems == null) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Stem separation", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Prime separates this track on your phone. The audio stays on-device; the first run downloads about 40 MB of licensed Spleeter models.",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (workRunning) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                CircularProgressIndicator(progress = { (workProgress / 100f).coerceIn(0f, 1f) }, modifier = Modifier.size(26.dp), strokeWidth = 2.5.dp)
                                Column(Modifier.weight(1f)) {
                                    Text(workStage, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                    Text("${workProgress.toInt()}% complete · You can leave this page while Prime works", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            TextButton(onClick = {
                                workId?.let { WorkManager.getInstance(context).cancelWorkById(it) }
                            }) { Text("Cancel separation") }
                        } else {
                            Button(onClick = ::startWork, modifier = Modifier.fillMaxWidth()) {
                                Text(if (modelsInstalled) "Separate this track" else "Install Prime and separate")
                            }
                        }
                        errorMessage?.let {
                            Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                } else {
                    Text("Choose what you want to hear", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        PrimeMixMode.entries.forEach { option ->
                            val selected = mixMode == option
                            Column(
                                Modifier.weight(1f).clip(RoundedCornerShape(13.dp))
                                    .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                                    .clickable { selectMode(option) }
                                    .padding(horizontal = 9.dp, vertical = 11.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(option.title, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface)
                                Text(option.description, Modifier.padding(top = 4.dp), fontSize = 9.sp, lineHeight = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Vocal level", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            Text("${(vocalLevel * 100).toInt()}%", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(value = vocalLevel, onValueChange = { vocalLevel = it }, valueRange = 0f..1f, enabled = mixMode == PrimeMixMode.VOCALS)
                        Text("Adjusts the isolated vocal stem in Prime Vocals mode.", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Vocal pitch", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            Text(if (pitchSemitones > 0f) "+${pitchSemitones.toInt()} st" else "${pitchSemitones.toInt()} st", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(value = pitchSemitones, onValueChange = { pitchSemitones = it }, valueRange = -6f..6f, steps = 11, enabled = mixMode == PrimeMixMode.VOCALS)
                        Text("Pitch changes the vocal stem only in Prime Vocals mode.", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = ::togglePreview, enabled = mixMode != PrimeMixMode.ORIGINAL && vocalsPlayer != null && accompanimentPlayer != null, modifier = Modifier.weight(1f)) {
                            Text(if (previewing) "Pause Prime preview" else "Play ${mixMode.title}")
                        }
                        TextButton(onClick = {
                            vocalsPlayer?.seekTo(0L)
                            accompanimentPlayer?.seekTo(0L)
                            pitchSemitones = 0f
                            vocalLevel = 0.75f
                            selectMode(PrimeMixMode.ORIGINAL)
                        }) { Text("Reset") }
                    }
                    Text(
                        "Prime previews temporarily pause the original player. Choose Original or close Prime to restore its queue and playback position.",
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    errorMessage?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    )
}
