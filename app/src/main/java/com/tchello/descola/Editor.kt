package com.tchello.descola

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

@Composable
fun Editor(work: Work, onSave: (Edit) -> Unit, onCancel: () -> Unit): Unit = key(work.dir) {
    val activity = LocalActivity.current as ComponentActivity
    val holder = remember(activity) { ViewModelProvider(activity)[EditorHolder::class.java] }
    val s = remember(holder) { holder.current?.takeIf { it.work.dir == work.dir } ?: EditorSession(work) }
    DisposableEffect(s, activity) {
        holder.current = s
        onDispose { if (!activity.isChangingConfigurations && holder.current === s) holder.current = null }
    }
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var discard by remember { mutableStateOf(false) }
    fun exit() {
        if (s.audioPending) return
        s.playing = false
        if (work.recovered || s.edit != work.initial) discard = true else onCancel()
    }
    BackHandler {
        when {
            s.original -> s.original = false
            s.tool != null -> s.open(null)
            else -> exit()
        }
    }
    LaunchedEffect(s.retry) { s.renderLoop(context) }
    LaunchedEffect(s) { s.recoverableEdits() }
    LaunchedEffect(s.warning) {
        s.warning?.let { s.messages.showSnackbar(it); s.warning = null }
    }
    val m = s.edit.motion
    val running = s.playing && !s.busy && s.hasPreview
    LaunchedEffect(running, m.durationMs, m.fps, lifecycle) {
        if (running) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val count = frameCount(m)
            var origin = withFrameMillis { it } - s.time
            var last = -1
            s.presenting = true
            try {
                while (isActive) withFrameMillis { now ->
                    val elapsed = (now - origin).coerceAtLeast(0) % m.durationMs
                    val index = m.previewIndex(elapsed.toInt(), count)
                    val image = if (s.sequence) s.playback?.takeIf { it.matches(s.edit, s.mode) }?.get(index) else null
                    if (s.sequence && image == null) {
                        // Don't race the playhead ahead of slow effects or segmentation.
                        origin = now - s.time
                        last = -1
                    } else if (index != last || (image != null && s.preview !== image)) {
                        if (image != null) s.preview = image
                        s.time = index * m.durationMs / count
                        last = index
                    }
                }
            } finally { s.presenting = false }
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxSize()) {
            EditorBar(s, ::exit) {
                if (s.busy) return@EditorBar
                s.playing = false
                s.commit()
                onSave(s.saved)
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val side = maxWidth >= 600.dp && (maxWidth > maxHeight || maxWidth >= 840.dp)
                val cap = maxHeight
                val controlsWidth = (maxWidth * .43f).coerceIn(304.dp, 430.dp)
                if (side) {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        Stage(s, Modifier.weight(1f))
                        Controls(s, cap, true, Modifier.width(controlsWidth))
                    }
                } else {
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Stage(s, Modifier.weight(1f))
                        Controls(s, cap, false, Modifier.widthIn(max = 600.dp).fillMaxWidth())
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
private fun EditorBar(s: EditorSession, close: () -> Unit, save: () -> Unit) {
    val ready = !s.busy && s.hasPreview && s.problem == null
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(enabled = !s.audioPending, onClick = close) { Icon(Icons.Rounded.Close, "Fechar editor") }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = { s.history(false) }, enabled = s.canUndo && !s.busy) {
            Icon(Icons.AutoMirrored.Rounded.Undo, "Desfazer")
        }
        IconButton(onClick = { s.history(true) }, enabled = s.canRedo && !s.busy) {
            Icon(Icons.AutoMirrored.Rounded.Redo, "Refazer")
        }
        if (!s.blank) IconToggleButton(checked = s.original, onCheckedChange = { s.original = it }, enabled = ready) {
            Icon(Icons.Rounded.Compare, "Ver original")
        }
        Spacer(Modifier.weight(1f))
        Button(enabled = ready && !s.original, onClick = save, contentPadding = PaddingValues(horizontal = 16.dp)) {
            Text("Salvar", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun Stage(s: EditorSession, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Artwork(s, Modifier.fillMaxWidth().weight(1f))
        if (s.work.animated || s.work.sourceMs > 0) Transport(s)
    }
}

@Composable
private fun Transport(s: EditorSession) {
    val m = s.edit.motion
    val animated = s.work.animated
    // Don't remeasure the slider and its label on every video frame. Keep
    // the precise playhead for the canvas, scrubbing and paused edits.
    val ms by remember(s) { derivedStateOf {
        when {
            !animated -> s.edit.motion.startMs
            s.playing -> s.time / 100 * 100
            else -> s.time
        }
    } }
    val end = if (animated) m.durationMs else s.work.sourceMs
    Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (animated) {
            IconButton(onClick = { s.playing = !s.playing }, enabled = !s.busy) {
                if (s.playing) Icon(Icons.Rounded.Pause, "Pausar") else Icon(Icons.Rounded.PlayArrow, "Reproduzir")
            }
        } else Text("Quadro", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelLarge)
        Slider(ms.toFloat(), { value ->
            s.playing = false
            if (animated) s.time = value.roundToInt()
            else s.live = s.edit.copy(motion = m.copy(startMs = value.roundToInt()))
        }, Modifier.weight(1f).semantics { contentDescription = "Posição" }, enabled = !s.busy,
            valueRange = 0f..(end - 1).coerceAtLeast(1).toFloat(), onValueChangeFinished = { if (!animated) s.commit() })
        Text(seconds(ms), Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
        if (animated && s.tool != Tool.Motion) {
            if (LocalDensity.current.fontScale > 1.4f) {
                IconButton(enabled = !s.busy, onClick = { s.open(Tool.Motion) }) {
                    Icon(Icons.Rounded.Animation, "Animar")
                }
            } else TextButton(enabled = !s.busy, onClick = { s.open(Tool.Motion) }) {
                Icon(Icons.Rounded.Animation, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Animar", maxLines = 1)
            }
        }
    }
}

private val Tool.icon: ImageVector get() = when (this) {
    Tool.Cut -> Icons.Rounded.ContentCut
    Tool.Border -> Icons.Rounded.BorderOuter
    Tool.Text -> Icons.Rounded.TextFields
    Tool.Ink -> Icons.Rounded.Brush
    Tool.Image -> Icons.Rounded.CropRotate
    Tool.Color -> Icons.Rounded.Palette
    Tool.Filter -> Icons.Rounded.FilterBAndW
    Tool.Sound -> Icons.Rounded.GraphicEq
    Tool.Tags -> Icons.Rounded.EmojiEmotions
    Tool.Motion -> Icons.Rounded.Animation
}

@Composable
private fun ToolGrid(s: EditorSession) {
    val compactGrid = LocalDensity.current.fontScale > 1.18f
    val columns = when {
        LocalDensity.current.fontScale > 1.55f -> 2
        else -> 3
    }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = if (compactGrid) 6.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (compactGrid) 2.dp else 6.dp)) {
        val tools = if (s.blank) listOf(Tool.Ink, Tool.Text, Tool.Filter, Tool.Sound, Tool.Tags) else Tool.entries.filterNot { it == Tool.Motion }
        tools.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                for (item in row) {
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                        .clickable(enabled = !s.busy, role = Role.Button) { s.open(item) }.padding(vertical = if (compactGrid) 3.dp else 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val top = item == Tool.Filter
                        Box(Modifier.size(52.dp, if (compactGrid) 30.dp else 36.dp).background(if (top) colors.primaryContainer else colors.surfaceContainerHigh,
                            RoundedCornerShape(if (top) 16.dp else 12.dp)), contentAlignment = Alignment.Center) {
                            Icon(item.icon, null, tint = if (top) colors.onPrimaryContainer else colors.onSurfaceVariant)
                        }
                        Text(item.title, style = MaterialTheme.typography.labelLarge)
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Controls(s: EditorSession, cap: Dp, side: Boolean, modifier: Modifier) {
    val tool = s.tool?.takeUnless { it == Tool.Tags }
    var expanded by remember(tool) { mutableStateOf(tool == Tool.Sound) }
    val max = when {
        side -> cap
        tool == null && LocalDensity.current.fontScale > 1.18f -> minOf(380.dp, cap * .66f)
        tool == Tool.Filter && !expanded -> minOf(304.dp, cap * .52f)
        expanded && tool != null -> cap * .65f
        else -> minOf(256.dp, cap * .46f)
    }
    val shape = if (side) RoundedCornerShape(28.dp) else RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
    Surface(modifier.heightIn(max = max).animateContentSize(), shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow) {
        if (!s.hasPreview) Spacer(Modifier.height(172.dp))
        else if (tool == null) ToolGrid(s) else key(tool) {
            val scroll = rememberScrollState()
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    val compact = LocalDensity.current.fontScale > 1.25f
                    Column(Modifier.weight(1f)) {
                        Text(tool.title, style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold)
                        if (tool == Tool.Cut && s.work.sourceMs > 0 && s.work.animated) {
                            Text(if (s.edit.mask.auto && s.edit.mask.perFrame) "Traços manuais valem para todo o vídeo" else "Máscara fixa em todos os quadros", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (tool == Tool.Filter) RecipeMenu(s)
                    if (tool == Tool.Ink && s.blank) TextButton(onClick = { s.open(Tool.Text) }) { Text("Texto") }
                    else if (s.zoom > 1f) IconButton(onClick = { s.magnify(1f) }) { Icon(Icons.Rounded.ZoomOutMap, "Redefinir zoom") }
                    if (!side && (expanded || scroll.maxValue > 0)) IconButton(onClick = { expanded = !expanded }) {
                        if (expanded) Icon(Icons.Rounded.ExpandMore, "Recolher painel")
                        else Icon(Icons.Rounded.ExpandLess, "Ampliar painel")
                    }
                    FilledTonalIconButton(enabled = !s.audioPending, onClick = { s.open(null) }) { Icon(Icons.Rounded.Check, "Concluir ${tool.title}") }
                }
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(scroll).padding(bottom = 12.dp)) {
                    when (tool) {
                        Tool.Border -> BorderPanel(s)
                        Tool.Cut -> BrushPanel(s, true)
                        Tool.Text -> CaptionPanel(s)
                        Tool.Ink -> BrushPanel(s, false)
                        Tool.Image -> ImagePanel(s)
                        Tool.Color -> ColorPanel(s)
                        Tool.Motion -> MotionPanel(s)
                        Tool.Filter -> FilterPanel(s)
                        Tool.Sound -> AudioPanel(s.work, s.edit.sound, { s.audioPending = it }) {
                            s.commit(s.edit.copy(sound = it))
                        }
                        Tool.Tags -> Unit
                    }
                }
            }
        }
    }
}