package com.tchello.descola

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import kotlin.math.roundToInt

@Composable
fun Editor(work: Work, rendering: Boolean, onSave: (Edit) -> Unit, onCancel: () -> Unit) {
    val activity = LocalActivity.current as ComponentActivity
    val holder = remember(activity) { ViewModelProvider(activity)[EditorHolder::class.java] }
    val s = remember(holder) { holder.current?.takeIf { it.work.dir == work.dir } ?: EditorSession(work, activity.applicationContext) }
    DisposableEffect(s, activity) {
        holder.current = s
        onDispose { if (!activity.isChangingConfigurations && holder.current === s) holder.current = null }
    }
    val context = LocalContext.current.applicationContext
    val panel = remember(s) { EditorPanel(s) }
    var discard by rememberSaveable { mutableStateOf(false) }
    fun exit() {
        if (s.audioPending || panel.touching || s.seeking) return
        s.playing = false
        if (s.tool == Tool.Sound) panel.open(null)
        if (work.recovered || s.edit != work.initial) discard = true else onCancel()
    }
    BackHandler {
        when {
            s.audioPending || s.seeking || panel.touching -> Unit
            s.original -> s.original = false
            s.showingPreviewOptions -> panel.preview(false)
            panel.cursor != null -> panel.cursor = null
            panel.page != null -> panel.show(null)
            s.tool != null -> panel.open(null)
            panel.more -> panel.more = false
            else -> exit()
        }
    }
    // The parent keys this screen by session. Keep the draft writer mounted while
    // saving or closing cancels the reader and hands its render gate to the exporter.
    LaunchedEffect(s, s.retry, rendering) {
        if (rendering) s.renderLoop(context)
    }
    EditorPlayback(s, rendering)
    LaunchedEffect(s) { s.recoverableEdits() }
    LaunchedEffect(s.warning) {
        s.warning?.let { s.messages.showSnackbar(it); s.warning = null }
    }
    panel.BindCutMode()
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxSize()) {
            EditorBar(s, panel, ::exit) {
                if (!s.ready || panel.touching || s.original) return@EditorBar
                s.playing = false
                if (s.tool == Tool.Sound) panel.open(null) else s.commit()
                onSave(s.saved)
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val minWidth = 520.dp + 64.dp * (LocalDensity.current.fontScale - 1f).coerceIn(0f, 1f)
                val side = maxWidth >= 840.dp || (maxWidth >= minWidth && maxWidth > maxHeight)
                val cap = maxHeight
                val controlsWidth = (maxWidth * .46f).coerceIn(288.dp, 506.dp)
                if (side) {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        Stage(s, panel, Modifier.weight(1f))
                        Controls(s, panel, cap, true, Modifier.padding(end = 12.dp, bottom = 6.dp)
                            .width(controlsWidth).fillMaxHeight())
                    }
                } else {
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Stage(s, panel, Modifier.weight(1f))
                        Controls(s, panel, cap, false, Modifier.widthIn(max = 506.dp).fillMaxWidth())
                    }
                }
            }
        }
        SnackbarHost(s.messages, Modifier.align(Alignment.TopCenter).padding(top = 60.dp))
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text("Descartar alterações?") },
        confirmButton = { TextButton(onClick = onCancel) { Text("Descartar", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { discard = false }) { Text("Continuar editando") } })
    s.writing?.let { CaptionDialog(s, it) }
    if (s.tool == Tool.Tags) TagsDialog(s)
}

@Composable
private fun EditorBar(s: EditorSession, panel: EditorPanel, close: () -> Unit, save: () -> Unit) {
    val ready = s.ready && !panel.touching
    fun history(redo: Boolean) {
        if (s.busy || panel.touching || s.seeking) return
        val before = s.saved.sound
        s.history(redo)
        if (before != s.saved.sound) {
            s.playing = false
            s.previewMuted = true
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        val compact = maxWidth < 356.dp
        val iconOnly = maxWidth < 240.dp + 44.dp * scale
        val withIcon = maxWidth >= 300.dp + 48.dp * scale
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .padding(start = if (compact) 4.dp else 8.dp, end = if (compact) 12.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(enabled = !s.audioPending && !panel.touching && !s.seeking, onClick = close) { Icon(Icons.Rounded.Close, "Fechar editor") }
            Spacer(Modifier.weight(1f))
            Row(Modifier.background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(28.dp))) {
                IconButton(onClick = { history(false) }, enabled = s.canUndo && !s.busy && !panel.touching && !s.seeking) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, "Desfazer")
                }
                IconButton(onClick = { history(true) }, enabled = s.canRedo && !s.busy && !panel.touching && !s.seeking) {
                    Icon(Icons.AutoMirrored.Rounded.Redo, "Refazer")
                }
            }
            if (!s.blank) IconToggleButton(checked = s.original, onCheckedChange = { s.original = it; s.playing = false },
                enabled = ready || (s.original && !s.busy && !s.seeking), colors = IconButtonDefaults.iconToggleButtonColors(
                    checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                    checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer)) {
                Icon(Icons.Rounded.Compare, "Ver original")
            }
            Spacer(Modifier.weight(1f))
            if (iconOnly) {
                FilledIconButton(enabled = ready && !s.original, onClick = save) {
                    Icon(Icons.Rounded.Save, "Salvar")
                }
            } else Button(enabled = ready && !s.original, onClick = save,
                contentPadding = PaddingValues(horizontal = if (compact) 12.dp else 16.dp, vertical = 8.dp)) {
                if (withIcon) {
                    Icon(Icons.Rounded.Save, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text("Salvar", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

internal val EditorSession.ready get() = hasPreview && problem == null && !busy && !seeking

@Composable
private fun Stage(s: EditorSession, panel: EditorPanel, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
            Artwork(s, panel, Modifier.fillMaxSize())
            CutPreparation(s, Modifier.align(Alignment.BottomCenter))
        }
        if (s.work.animated || s.work.sourceMs > 0) Transport(s, panel)
    }
}

@Composable
private fun CutPreparation(s: EditorSession, modifier: Modifier) {
    val progress = s.prepareFraction ?: return
    if (!s.ready || s.original) return
    LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) },
        modifier = modifier.widthIn(max = 506.dp).fillMaxWidth().padding(horizontal = 16.dp)
            .height(3.dp).semantics { contentDescription = "Preparando recorte" })
}

@Composable
private fun Transport(s: EditorSession, panel: EditorPanel) {
    val m = s.edit.motion
    val animated = s.work.animated
    val sound = s.edit.sound?.file
    var mutedByUser by rememberSaveable(sound) { mutableStateOf(false) }
    val enabled = !s.busy && !panel.touching && s.hasPreview && s.problem == null && s.tool != Tool.Sound
    // Pause on seek; a still from a video is the one case where scrubbing edits the sticker.
    val ms by remember(s) { derivedStateOf {
        when {
            !animated -> s.edit.motion.startMs
            s.playing -> s.time / 100 * 100
            else -> s.time
        }
    } }
    val end = if (animated) m.durationMs else s.work.sourceMs
    @Composable fun Seek(modifier: Modifier) {
        DisposableEffect(s, enabled) {
            onDispose {
                if (s.seeking && !animated) s.live = null
                s.seeking = false
            }
        }
        Slider(ms.toFloat(), { value ->
            s.playing = false
            s.seeking = true
            if (animated) s.time = value.roundToInt()
            else s.live = s.edit.copy(motion = m.copy(startMs = value.roundToInt()))
        }, modifier.semantics {
            contentDescription = if (animated) "Posição na animação" else "Quadro do vídeo"
            stateDescription = "${seconds(ms)} de ${seconds(end)}"
        }, enabled = enabled, valueRange = 0f..(end - 1).coerceAtLeast(1).toFloat(),
            onValueChangeFinished = {
                if (!animated && s.seeking) s.commit()
                s.seeking = false
            })
    }
    BoxWithConstraints(Modifier.widthIn(max = 506.dp).fillMaxWidth().padding(horizontal = 8.dp)) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val withSound = sound != null && animated
        val stacked = maxWidth < (if (withSound) 220.dp else 152.dp) + 64.dp * scale
        val compact = !stacked && maxWidth < (if (withSound) 262.dp else 214.dp) + 116.dp * scale
        val canPlay = enabled && !s.seeking
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                if (animated) {
                    FilledTonalIconButton(enabled = canPlay, onClick = {
                        if (!s.playing && withSound && !s.original && !mutedByUser) s.previewMuted = false
                        s.playing = !s.playing
                    }) {
                        if (s.playing) Icon(Icons.Rounded.Pause, "Pausar") else Icon(Icons.Rounded.PlayArrow, "Reproduzir")
                    }
                } else Text("Quadro", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelLarge)
                if (stacked) Spacer(Modifier.weight(1f)) else Seek(Modifier.weight(1f))
                Text(seconds(ms), Modifier.widthIn(min = 68.dp * scale).padding(horizontal = 6.dp), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
                if (withSound) IconToggleButton(checked = !s.previewMuted, enabled = canPlay && !s.original, onCheckedChange = { audible ->
                    mutedByUser = !audible
                    s.previewMuted = !audible
                }) {
                    if (s.previewMuted) Icon(Icons.Rounded.VolumeOff, "Ativar som da prévia")
                    else Icon(Icons.Rounded.VolumeUp, "Silenciar prévia")
                }
                if (animated) {
                    val open = { panel.open(if (s.tool == Tool.Motion) null else Tool.Motion) }
                    val onMotion = s.tool == Tool.Motion
                    if (compact || (stacked && scale > 1.3f)) {
                        IconToggleButton(checked = onMotion, onCheckedChange = { open() }, enabled = canPlay) {
                            Icon(Icons.Rounded.Animation, "Animar")
                        }
                    } else TextButton(enabled = canPlay, onClick = open, modifier = Modifier.semantics { selected = onMotion }) {
                        Icon(Icons.Rounded.Animation, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Animar", maxLines = 1, fontWeight = if (onMotion) FontWeight.Bold else FontWeight.Medium)
                    }
                }
            }
            if (stacked) Seek(Modifier.fillMaxWidth())
        }
    }
}
