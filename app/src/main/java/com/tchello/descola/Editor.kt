package com.tchello.descola

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
    val s = remember(holder) { holder.current?.takeIf { it.work.dir == work.dir } ?: EditorSession(work, activity.applicationContext) }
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
            s.showingPreviewOptions -> s.showingPreviewOptions = false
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
                val minWidth = 520.dp + 64.dp * (LocalDensity.current.fontScale - 1f).coerceIn(0f, 1f)
                val side = maxWidth >= 840.dp || (maxWidth >= minWidth && maxWidth > maxHeight)
                val cap = maxHeight
                val controlsWidth = (maxWidth * .46f).coerceIn(288.dp, 506.dp)
                if (side) {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        Stage(s, Modifier.weight(1f))
                        Controls(s, cap, true, Modifier.padding(end = 12.dp, bottom = 6.dp)
                            .width(controlsWidth).fillMaxHeight())
                    }
                } else {
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Stage(s, Modifier.weight(1f))
                        Controls(s, cap, false, Modifier.widthIn(max = 506.dp).fillMaxWidth())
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
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        val compact = maxWidth < 356.dp
        val iconOnly = maxWidth < 240.dp + 44.dp * scale
        val withIcon = maxWidth >= 300.dp + 48.dp * scale
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .padding(start = if (compact) 4.dp else 8.dp, end = if (compact) 12.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(enabled = !s.audioPending, onClick = close) { Icon(Icons.Rounded.Close, "Fechar editor") }
            Spacer(Modifier.weight(1f))
            Row(Modifier.background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(28.dp))) {
                IconButton(onClick = { s.history(false) }, enabled = s.canUndo && !s.busy) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, "Desfazer")
                }
                IconButton(onClick = { s.history(true) }, enabled = s.canRedo && !s.busy) {
                    Icon(Icons.AutoMirrored.Rounded.Redo, "Refazer")
                }
            }
            if (!s.blank) IconToggleButton(checked = s.original, onCheckedChange = { s.original = it },
                enabled = ready, colors = IconButtonDefaults.iconToggleButtonColors(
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
    BoxWithConstraints(Modifier.widthIn(max = 506.dp).fillMaxWidth().padding(horizontal = 8.dp)) {
        val scale = LocalDensity.current.fontScale
        val compact = maxWidth < 200.dp + 126.dp * scale
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (animated) {
                FilledTonalIconButton(onClick = { s.playing = !s.playing }, enabled = !s.busy) {
                    if (s.playing) Icon(Icons.Rounded.Pause, "Pausar") else Icon(Icons.Rounded.PlayArrow, "Reproduzir")
                }
            } else if (compact) {
                Icon(Icons.Rounded.Theaters, "Quadro", Modifier.size(40.dp).padding(8.dp))
            } else Text("Quadro", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelLarge)
            Slider(ms.toFloat(), { value ->
                s.playing = false
                if (animated) s.time = value.roundToInt()
                else s.live = s.edit.copy(motion = m.copy(startMs = value.roundToInt()))
            }, Modifier.weight(1f).semantics { contentDescription = "Posição" }, enabled = !s.busy,
                valueRange = 0f..(end - 1).coerceAtLeast(1).toFloat(), onValueChangeFinished = { if (!animated) s.commit() })
            Text(seconds(ms), Modifier.padding(horizontal = if (compact) 4.dp else 8.dp),
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
            if (animated && s.tool != Tool.Motion) {
                if (compact) {
                    IconButton(enabled = !s.busy, onClick = { s.open(Tool.Motion) }) {
                        Icon(Icons.Rounded.Animation, "Animar")
                    }
                } else TextButton(enabled = !s.busy, onClick = { s.open(Tool.Motion) }) {
                    Icon(Icons.Rounded.Animation, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Animar", maxLines = 1)
                }
            }
        }
    }
}

private val Tool.icon: ImageVector get() = when (this) {
    Tool.Cut -> Icons.Rounded.ContentCut
    Tool.Border -> Icons.Rounded.BorderStyle
    Tool.Text -> Icons.Rounded.TextFields
    Tool.Ink -> Icons.Rounded.Brush
    Tool.Image -> Icons.Rounded.CropRotate
    Tool.Color -> Icons.Rounded.Palette
    Tool.Filter -> Icons.Rounded.AutoAwesome
    Tool.Sound -> Icons.Rounded.GraphicEq
    Tool.Tags -> Icons.Rounded.EmojiEmotions
    Tool.Motion -> Icons.Rounded.Animation
}

@Composable
private fun ToolGrid(s: EditorSession) {
    val colors = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale
    val tools = if (s.blank) listOf(Tool.Ink, Tool.Text, Tool.Filter, Tool.Sound, Tool.Tags)
        else Tool.entries.filterNot { it == Tool.Motion }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 24.dp + 216.dp * scale) 3 else 2
        val tight = maxHeight < 240.dp || scale > 1.2f
        val gap = if (tight) 2.dp else 6.dp
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = if (tight) 6.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically)) {
            tools.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    val spare = (columns - row.size) / 2f
                    if (spare > 0f) Spacer(Modifier.weight(spare))
                    for (item in row) {
                        Column(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
                            .clickable(enabled = !s.busy, role = Role.Button) { s.open(item) }
                            .padding(vertical = if (tight) 4.dp else 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                            Icon(item.icon, null, Modifier.size(if (tight) 24.dp else 28.dp),
                                tint = if (s.busy) colors.onSurfaceVariant else colors.primary)
                            Text(item.title, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                                color = if (s.busy) colors.onSurfaceVariant else colors.onSurface)
                        }
                    }
                    if (spare > 0f) Spacer(Modifier.weight(spare))
                }
            }
        }
    }
}

@Composable
private fun Controls(s: EditorSession, cap: Dp, side: Boolean, modifier: Modifier) {
    val tool = s.tool?.takeUnless { it == Tool.Tags }
    var expanded by remember(tool) { mutableStateOf(tool == Tool.Sound) }
    val scale = LocalDensity.current.fontScale
    val limit = when {
        side -> cap
        tool == null && scale > 1.18f -> minOf(360.dp, cap * .55f)
        tool == null -> minOf(264.dp, cap * .46f)
        expanded -> cap * .65f
        tool == Tool.Filter -> minOf(336.dp, cap * .54f)
        else -> minOf(256.dp, cap * .46f)
    }
    val shape = if (side) RoundedCornerShape(28.dp) else RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
    Surface(modifier.animateContentSize().heightIn(max = limit), shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow) {
        if (!s.hasPreview) Spacer(Modifier.height(if (s.problem == null) 172.dp else 0.dp))
        else if (tool == null) ToolGrid(s) else key(tool) {
            val scroll = key(s.showingPreviewOptions) { rememberScrollState() }
            val overflows by remember(scroll) { derivedStateOf { scroll.maxValue in 1 until Int.MAX_VALUE } }
            val adjustable = !side && (expanded || overflows)
            val handle = if (!adjustable) Modifier else Modifier.pointerInput(tool) {
                var distance = 0f
                detectVerticalDragGestures(
                    onDragStart = { distance = 0f },
                    onDragEnd = {
                        if (distance < -12.dp.toPx()) expanded = true
                        if (distance > 12.dp.toPx()) expanded = false
                    },
                    onVerticalDrag = { _, delta -> distance += delta }
                )
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = if (side || scale > 1.3f) 12.dp else 16.dp)) {
                Column(Modifier.fillMaxWidth().then(handle)) {
                    if (adjustable) Spacer(Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp)
                        .size(32.dp, 4.dp).background(MaterialTheme.colorScheme.outline, RoundedCornerShape(2.dp)))
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(tool.title, Modifier.weight(1f).semantics { heading() },
                            style = when {
                                scale > 1.5f -> MaterialTheme.typography.labelLarge
                                side || scale > 1.15f -> MaterialTheme.typography.titleMedium
                                else -> MaterialTheme.typography.titleLarge
                            }, fontWeight = FontWeight.SemiBold)
                        if (tool == Tool.Cut) {
                            val options = s.showingPreviewOptions
                            val label = if (options) "Pincel" else "Prévia"
                            val icon = if (options) Icons.Rounded.Brush else Icons.Rounded.Visibility
                            val toggle = {
                                s.original = false
                                s.showingPreviewOptions = !options
                            }
                            if (scale > 1.15f || side || s.zoom > 1f) {
                                IconButton(onClick = toggle) { Icon(icon, label) }
                            } else TextButton(onClick = toggle) {
                                Icon(icon, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(label)
                            }
                        }
                        if (tool == Tool.Filter) RecipeMenu(s)
                        if (tool == Tool.Ink && s.blank) {
                            if (scale <= 1.15f && s.zoom <= 1f) {
                                TextButton(onClick = { s.open(Tool.Text) }) { Text(Tool.Text.title) }
                            } else IconButton(onClick = { s.open(Tool.Text) }) {
                                Icon(Tool.Text.icon, Tool.Text.title)
                            }
                        }
                        if (s.zoom > 1f) IconButton(onClick = { s.magnify(1f) }) {
                            Icon(Icons.Rounded.ZoomOutMap, "Redefinir zoom")
                        }
                        if (adjustable) IconButton(onClick = { expanded = !expanded },
                            colors = IconButtonDefaults.iconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                            if (expanded) Icon(Icons.Rounded.ExpandMore, "Recolher painel")
                            else Icon(Icons.Rounded.ExpandLess, "Ampliar painel")
                        }
                        FilledTonalIconButton(enabled = !s.audioPending, onClick = { s.open(null) }) {
                            Icon(Icons.Rounded.Check, "Concluir ${tool.title}")
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(scroll).padding(bottom = 16.dp)) {
                    if (tool == Tool.Cut && !s.showingPreviewOptions && s.work.sourceMs > 0 && s.work.animated) {
                        Text(if (s.edit.mask.auto && s.edit.mask.perFrame) "Traços manuais valem para todo o vídeo" else "Máscara fixa em todos os quadros",
                            Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    when (tool) {
                        Tool.Border -> BorderPanel(s)
                        Tool.Cut -> if (s.showingPreviewOptions) CutPreviewPanel(s) else BrushPanel(s, true)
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