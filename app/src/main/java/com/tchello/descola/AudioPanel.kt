package com.tchello.descola

import android.Manifest
import android.content.ContentResolver
import android.content.pm.PackageManager
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*

private sealed interface AudioRequest {
    data object Permission : AudioRequest
    data object Picker : AudioRequest
    class Adjust : AudioRequest
    sealed class Read : AudioRequest { var job: Job? = null }
    class Video : Read()
    class Pick(val uri: Uri) : Read()
    class Record : Read() {
        val stop = CompletableDeferred<Unit>()
        var elapsed by mutableIntStateOf(0)
    }
    class Move(val start: Int, val selection: Sound) : Read()
}

private class Playback {
    var job: Job? = null
    var elapsed by mutableIntStateOf(0)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioPanel(work: Work, sound: Sound?, onPending: (Boolean) -> Unit, update: (Sound?) -> Unit) = key(work.dir) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val publish by rememberUpdatedState(update)
    val pending by rememberUpdatedState(onPending)
    var window by remember { mutableStateOf<AudioWindow?>(null) }
    var request by remember(sound) { mutableStateOf<AudioRequest?>(null) }
    var preview by remember(sound) { mutableStateOf<Playback?>(null) }
    var generation by remember(sound) { mutableIntStateOf(0) }
    var error by remember(sound) { mutableStateOf<String?>(null) }
    val hasVideoSound by produceState(false) {
        if (work.sourceMs > 0) value = withContext(Dispatchers.IO) { AudioClip.hasTrack(work.source) }
    }
    fun stopPreview() {
        preview?.job?.cancel()
        preview = null
    }
    // Block saving in the event itself, not a frame later in LaunchedEffect.
    fun transition(next: AudioRequest?) {
        val wasPending = request != null
        request = next
        if (wasPending != (next != null)) pending(next != null)
    }
    fun begin(next: AudioRequest): Boolean {
        if (request != null) return false
        stopPreview()
        error = null
        transition(next)
        return true
    }
    fun cancel() {
        stopPreview()
        val old = request ?: return
        generation++
        transition(null)
        (old as? AudioRequest.Read)?.job?.cancel()
    }
    val permission = key(sound, generation) {
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (request === AudioRequest.Permission) {
                if (!granted) error = "Para gravar, permita o acesso ao microfone nos ajustes do app."
                transition(if (granted) AudioRequest.Record() else null)
            }
        }
    }
    val picker = key(sound, generation) {
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (request === AudioRequest.Picker) transition(uri?.let { AudioRequest.Pick(it) })
        }
    }
    DisposableEffect(lifecycle, sound) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                // The permission dialog and document picker also pause the activity.
                if (request is AudioRequest.Record || request is AudioRequest.Adjust) cancel() else stopPreview()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); cancel() }
    }
    BackHandler(enabled = request != null || preview != null) { cancel() }

    val action = request
    LaunchedEffect(action, sound, generation) {
        if (request !== action || (action != null && action !is AudioRequest.Read)) return@LaunchedEffect
        if (action == null && (sound == null || window?.contains(sound) == true)) {
            if (sound == null) window = null
            return@LaunchedEffect
        }
        (action as? AudioRequest.Read)?.job = coroutineContext.job
        val file = when (action) {
            is AudioRequest.Record -> File(work.dir, "voz-${newId()}.wav")
            is AudioRequest.Pick -> File(work.dir, "som-${newId()}.media")
            is AudioRequest.Video -> work.source
            else -> File(work.dir, requireNotNull(sound).file)
        }
        val offset = when (action) {
            is AudioRequest.Move -> action.start
            null -> requireNotNull(sound).startMs
            else -> 0
        }
        var keep = false
        try {
            if (action is AudioRequest.Record) lifecycle.withResumed { Unit }
            val result = withContext(Dispatchers.IO) {
                when (action) {
                    is AudioRequest.Record -> recordVoice(context, file, action.stop) { action.elapsed = it }
                    is AudioRequest.Pick -> importSound(context.contentResolver, action.uri, file)
                    else -> Unit
                }
                ensureActive()
                AudioClip.window(work, file.name, offset, coroutineContext.job)
            }
            // Never replace the previous take on a cancelled pick, a failed decode or a failed seek.
            if (request !== action) return@LaunchedEffect
            if (action == null && !result.contains(requireNotNull(sound))) {
                throw AudioProblem("O trecho salvo não está disponível. Escolha o som de novo.")
            }
            val next = if (action is AudioRequest.Move) {
                val available = result.offsetMs + result.lengthMs - action.selection.startMs
                if (available < AUDIO_MIN_MS) throw AudioProblem("Não há som nesse ponto. Tente um pouco antes.")
                action.selection.copy(durationMs = minOf(action.selection.durationMs, available))
            } else Sound(file.name, durationMs = result.lengthMs)
            if (action != null) publish(next)
            window = result
            keep = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (request !== action) return@LaunchedEffect
            error = when {
                e is AudioProblem -> e.message
                action is AudioRequest.Record -> "Não foi possível gravar. Verifique se o microfone está livre."
                else -> "Não foi possível abrir o som. Escolha outro arquivo."
            }
        } finally {
            if (action != null && request === action) transition(null)
            if (!keep && (action is AudioRequest.Record || action is AudioRequest.Pick)) {
                withContext(NonCancellable + Dispatchers.IO) { file.delete() }
            }
        }
    }

    val ready = window?.takeIf { sound != null && it.contains(sound) }
    val playing = preview
    // A save/discard dialog may cover this panel without pausing the Activity.
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(playing, ready, sound, focused) {
        if (playing == null || preview !== playing || ready == null || sound == null) return@LaunchedEffect
        if (!focused || lifecycle.currentState != Lifecycle.State.RESUMED) {
            stopPreview()
            return@LaunchedEffect
        }
        error = null
        playing.job = coroutineContext.job
        try {
            withContext(Dispatchers.IO) { playAudio(context, ready.render(sound)) { playing.elapsed = it } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (preview === playing) error = (e as? AudioProblem)?.message ?: "Não foi possível ouvir o trecho. Tente novamente."
        } finally {
            if (preview === playing) preview = null
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val colors = MaterialTheme.colorScheme
        val recording = action as? AudioRequest.Record
        val moving = action as? AudioRequest.Move
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = if (maxWidth < 104.dp + 150.dp * scale) 1 else 2,
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = {
                    if (recording != null) recording.stop.complete(Unit)
                    else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        begin(AudioRequest.Record())
                    } else if (begin(AudioRequest.Permission)) {
                        runCatching { permission.launch(Manifest.permission.RECORD_AUDIO) }.onFailure {
                            error = "Não foi possível solicitar acesso ao microfone."
                            transition(null)
                        }
                    }
                }, enabled = action == null || recording != null, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
                    colors = if (recording != null) ButtonDefaults.buttonColors(containerColor = colors.tertiary,
                        contentColor = colors.onTertiary) else if (sound != null) ButtonDefaults.filledTonalButtonColors()
                        else ButtonDefaults.buttonColors()) {
                    Icon(if (recording != null) Icons.Rounded.Stop else Icons.Rounded.Mic, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (recording != null) "Parar" else "Gravar")
                }
                if (action == null) {
                    FilledTonalButton(onClick = {
                        if (begin(AudioRequest.Picker)) {
                            runCatching { picker.launch(arrayOf("audio/*", "video/*", "application/ogg")) }.onFailure {
                                error = "Não foi possível abrir o seletor de arquivos."
                                transition(null)
                            }
                        }
                    }, modifier = Modifier.weight(1f).heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp)) {
                        Icon(Icons.Rounded.FolderOpen, "Escolher áudio ou vídeo", Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Arquivo")
                    }
                } else {
                    TextButton({ if (request === action) cancel() }, Modifier.weight(1f).heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp)) { Text("Cancelar") }
                }
            }
        }
        if (recording != null) {
            FlowRow(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.Center) {
                Text(clipTime(recording.elapsed), Modifier.alignByBaseline(),
                    style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold, color = colors.tertiary)
                Text(" / 10 s", Modifier.alignByBaseline(), style = MaterialTheme.typography.titleMedium, color = colors.onSurfaceVariant)
            }
            LinearProgressIndicator(progress = { recording.elapsed.toFloat() / AUDIO_LIMIT_MS },
                modifier = Modifier.fillMaxWidth(), color = colors.tertiary)
        } else if (action != null && moving == null && action !is AudioRequest.Adjust) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            if (hasVideoSound && sound?.file != "source") {
                TextButton(modifier = Modifier.align(Alignment.CenterHorizontally), enabled = action == null, onClick = { begin(AudioRequest.Video()) }) {
                    Icon(Icons.Rounded.VideoFile, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Usar som do vídeo")
                }
            }
            if (sound != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledIconButton(onClick = {
                        if (request == null) {
                            if (preview != null) stopPreview() else preview = Playback()
                        }
                    }, modifier = Modifier.size(48.dp), enabled = ready != null && action == null) {
                        if (playing != null) Icon(Icons.Rounded.Stop, "Parar prévia")
                        else Icon(Icons.Rounded.PlayArrow, "Ouvir trecho inteiro")
                    }
                    val name = when {
                        sound.file == "source" -> "Som do vídeo"
                        sound.file.startsWith("voz-") -> "Gravação"
                        else -> "Som importado"
                    }
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                        Text(if (moving != null) "Lendo trecho…" else clipTime(playing?.elapsed ?: sound.durationMs),
                            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                            color = if (playing != null) colors.primary else colors.onSurface,
                            fontWeight = FontWeight.SemiBold)
                    }
                    IconButton(enabled = action == null, onClick = {
                        if (request == null) { stopPreview(); publish(null) }
                    }) {
                        Icon(Icons.Rounded.DeleteOutline, "Remover som")
                    }
                }
                if (ready != null) key(ready, sound, generation) {
                    val adjust = remember { AudioRequest.Adjust() }
                    AudioTrim(ready, sound, playing?.elapsed, moving?.start, begin = { begin(adjust) },
                        move = { offset ->
                            if (request === adjust) {
                                val selection = sound.copy(startMs = offset + (sound.startMs - ready.offsetMs))
                                transition(if (offset == ready.offsetMs) null else AudioRequest.Move(offset, selection))
                            }
                        },
                        update = {
                            if (request === adjust) {
                                publish(it)
                                transition(null)
                            }
                        })
                } else if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        error?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium, color = colors.error) }
    }
}

private suspend fun importSound(resolver: ContentResolver, uri: Uri, file: File) = coroutineScope {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val signal = CancellationSignal()
    val stream = AtomicReference<InputStream?>()
    // A provider can block either while opening the document or while reading a pipe.
    val closer = launch(start = CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally {
            signal.cancel()
            runCatching { stream.getAndSet(null)?.close() }
        }
    }
    try {
        requireNotNull(resolver.openAssetFileDescriptor(uri, "r", signal)).use { descriptor ->
            descriptor.createInputStream().use { input ->
                stream.set(input)
                ensureActive()
                file.outputStream().use { output ->
                    val bytes = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        ensureActive()
                        val n = input.read(bytes)
                        if (n < 0) break
                        total += n
                        if (total > 64L * 1024 * 1024) throw AudioProblem("Escolha um áudio ou vídeo de até 64 MB.")
                        output.write(bytes, 0, n)
                    }
                }
            }
        }
    } finally {
        stream.set(null)
        closer.cancel()
    }
}