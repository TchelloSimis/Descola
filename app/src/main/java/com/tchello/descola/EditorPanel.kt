package com.tchello.descola

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal enum class EditorPage(val title: String) {
    Brush("Pincel"), Lasso("Laço"), Refine("Refinar"), Mask("Ajustes"), Pen("Ajustes"),
    Position("Posição"), Format("Estilo"), Layer("Camada"), Backdrop("Fundo"),
    Tones("Ajustes"), Playback("Vídeo")
}

// Only a tool change resets the viewport. Preview covers the current page rather
// than replacing it, so returning to e.g. a lasso preserves its brush and zoom.
@Stable
internal class EditorPanel(private val s: EditorSession) {
    var more by mutableStateOf(false)
    var expanded by mutableStateOf(s.tool == Tool.Sound)
    var touching by mutableStateOf(false)
    var page by mutableStateOf<EditorPage?>(null)
        private set
    var keep by mutableStateOf(true)
    var cursor by mutableStateOf<Offset?>(null)
    var returnPage by mutableStateOf<EditorPage?>(null)
        private set
    var returnTo by mutableStateOf<Tool?>(null)
        private set

    fun open(next: Tool?, done: Boolean = false) {
        if (s.audioPending || s.seeking || touching) return
        if (next != null) returnTo = next
        if (done || next in mainTools) more = false
        expanded = next == Tool.Sound
        show(null)
        s.open(next)
    }

    fun show(next: EditorPage?) {
        s.original = false
        if (s.tool == Tool.Cut || s.tool == Tool.Ink) s.playing = false
        returnPage = if (next == null) page else null
        page = next
        cursor = null
        keep = true
    }

    fun preview(on: Boolean) {
        s.original = false
        s.showingPreviewOptions = on
    }

    // Revalidate on undo, redo, prediction failure and Activity recreation.
    // Neither null hints nor a previously selected brush imply permission to draw.
    @Composable
    fun BindCutMode() {
        val valid = when (page) {
            EditorPage.Brush, EditorPage.Lasso -> !s.edit.mask.isContinuous
            EditorPage.Refine -> s.canHint
            EditorPage.Format, EditorPage.Layer -> s.layer in s.edit.texts.indices
            else -> true
        }
        val active = valid && s.tool == Tool.Cut && s.ready && !s.original && !s.showingPreviewOptions
        val drawing = active && (page == EditorPage.Brush || page == EditorPage.Lasso)
        val hint = if (active && page == EditorPage.Refine) keep else null
        SideEffect {
            if (!valid) show(null)
            s.cutDrawing = drawing
            s.hintKeep = hint
        }
    }
}

private val mainTools = listOf(Tool.Cut, Tool.Text, Tool.Filter, Tool.Sound)
private val blankTools = listOf(Tool.Ink, Tool.Text, Tool.Filter, Tool.Sound, Tool.Tags)
private val extraTools = Tool.entries.filterNot { it in mainTools || it == Tool.Motion }
    .sortedBy { listOf(Tool.Image, Tool.Color, Tool.Border, Tool.Ink, Tool.Tags).indexOf(it) }

private val Tool.label get() = when (this) {
    Tool.Border -> "Borda e fundo"
    Tool.Tags -> "Emojis e descrição"
    else -> title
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
private fun ToolStrip(s: EditorSession, panel: EditorPanel, side: Boolean) {
    val colors = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val more = panel.more && !s.blank
    // null is the reversible More shortcut, not an editor mode.
    val items: List<Tool?> = when {
        s.blank -> blankTools
        more -> extraTools + null
        else -> mainTools + null
    }
    val enabled = s.ready && !panel.touching
    val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val focus = remember { FocusRequester() }
    val restore = panel.returnTo
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = when {
            !side && !more && maxWidth >= 16.dp + (if (s.blank) 328.dp else 288.dp) * scale -> 5
            maxWidth >= 16.dp + 264.dp * scale -> 3
            else -> 2
        }
        val labelStyle = if (columns == 5 && maxWidth < 350.dp) MaterialTheme.typography.labelMedium
            else MaterialTheme.typography.labelLarge
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
            for (row in items.chunked(columns)) {
                Row(Modifier.fillMaxWidth()) {
                    val spare = (columns - row.size) / 2f
                    if (spare > 0f) Spacer(Modifier.weight(spare))
                    for (tool in row) {
                        val label = tool?.label ?: if (more) "Voltar" else "Mais"
                        val icon = tool?.icon ?: if (more) Icons.AutoMirrored.Rounded.ArrowBack else Icons.Rounded.MoreHoriz
                        val target = if (restore in items) restore else null
                        val request = keyboard && restore != null && tool == target && enabled
                        Column(Modifier.weight(1f).heightIn(min = 64.dp).clip(RoundedCornerShape(16.dp))
                            .then(if (request) Modifier.focusRequester(focus) else Modifier)
                            .clickable(enabled = enabled, role = Role.Button) {
                                if (tool != null) panel.open(tool) else panel.more = !more
                            }.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                            Icon(icon, null, Modifier.size(26.dp), tint = if (enabled) colors.primary else colors.onSurfaceVariant)
                            val short = s.blank && tool == Tool.Tags
                            Text(if (short) "Emojis" else label,
                                modifier = if (short) Modifier.clearAndSetSemantics { contentDescription = label } else Modifier,
                                style = labelStyle, textAlign = TextAlign.Center, color = colors.onSurface)
                        }
                        if (request) LaunchedEffect(tool) { focus.requestFocus() }
                    }
                    if (spare > 0f) Spacer(Modifier.weight(spare))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Controls(s: EditorSession, panel: EditorPanel, cap: Dp, side: Boolean, modifier: Modifier) {
    val tool = s.tool?.takeUnless { it == Tool.Tags }
    val scale = LocalDensity.current.fontScale
    val normal = minOf(cap * .47f, if (scale > 1.25f) 316.dp else 268.dp)
    val tall = cap * .63f
    val height by animateDpAsState(if (panel.expanded) tall else normal,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(), label = "Altura do painel")
    val extent = when {
        side -> modifier
        tool == null -> modifier.heightIn(max = normal)
        else -> modifier.height(height.coerceIn(normal, tall))
    }
    val shape = if (side) RoundedCornerShape(28.dp) else RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
    Surface(extent, shape = shape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        if (tool == null) key(panel.more) { ToolStrip(s, panel, side) }
        else key(tool) {
            val preview = s.showingPreviewOptions
            val lock = s.busy && tool != Tool.Sound
            val scroll = key(preview, panel.page) { rememberScrollState() }
            Column(Modifier.fillMaxWidth().padding(horizontal = if (side || scale > 1.25f) 12.dp else 16.dp)) {
                PanelHeader(s, panel, tool, side)
                val guard = if (!lock) Modifier else Modifier.alpha(.5f)
                    .clearAndSetSemantics { disabled() }.onPreviewKeyEvent { true }
                Column(Modifier.fillMaxWidth().weight(1f).then(guard).pointerInput(s, panel, tool) {
                    // Don't let a second hand operate a control over an uncommitted gesture.
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (panel.touching || s.seeking || (s.busy && tool != Tool.Sound)) {
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
                }.verticalScroll(scroll).padding(bottom = 16.dp)) {
                    when {
                        // Recording, permission and trim actions must keep their owner mounted.
                        tool == Tool.Sound -> AudioPanel(s.work, s.edit.sound, { s.audioPending = it }) {
                            s.previewMuted = true
                            s.playing = false
                            s.commit(s.edit.copy(sound = it))
                        }
                        !s.hasPreview -> Unit
                        tool == Tool.Cut && preview -> CutPreviewPanel(s)
                        tool == Tool.Cut -> CutPanel(s, panel)
                        tool == Tool.Ink -> InkPanel(s, panel)
                        tool == Tool.Text -> CaptionPanel(s, panel)
                        tool == Tool.Border -> BorderPanel(s, panel)
                        tool == Tool.Image -> ImagePanel(s, panel)
                        tool == Tool.Color -> ColorPanel(s, panel)
                        tool == Tool.Motion -> MotionPanel(s, panel)
                        tool == Tool.Filter -> FilterPanel(s)
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelHeader(s: EditorSession, panel: EditorPanel, tool: Tool, side: Boolean) {
    val scale = LocalDensity.current.fontScale
    val preview = s.showingPreviewOptions
    val title = if (preview) "Prévia" else panel.page?.title ?: tool.title
    val enabled = !s.busy && !panel.touching && !s.seeking
    val handle = if (side) Modifier else Modifier.pointerInput(panel) {
        var distance = 0f
        detectVerticalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
            if (distance < -12.dp.toPx()) panel.expanded = true
            if (distance > 12.dp.toPx()) panel.expanded = false
        }, onVerticalDrag = { _, delta -> distance += delta })
    }
    Column(Modifier.fillMaxWidth().then(handle)) {
        if (!side) Spacer(Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp)
            .size(32.dp, 4.dp).background(MaterialTheme.colorScheme.outline, RoundedCornerShape(2.dp)))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val back = preview || panel.page != null
            val roomy = maxWidth >= 218.dp + 116.dp * scale && !back
            val buttons = (if (back) 1 else 0) + (if (side) 1 else 2) +
                (if ((tool == Tool.Cut && !preview) || tool == Tool.Filter || (tool == Tool.Ink && s.blank)) 1 else 0)
            val tight = maxWidth < 48.dp * buttons + 92.dp * scale
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                if (back) IconButton(enabled = enabled, onClick = {
                    if (preview) panel.preview(false) else panel.show(null)
                }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Voltar") }
                Text(title, Modifier.weight(1f).semantics { heading() },
                    style = when {
                        tight || scale > 1.5f -> MaterialTheme.typography.labelLarge
                        side || scale > 1.15f -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleLarge
                    }, fontWeight = FontWeight.SemiBold)
                if (tool == Tool.Cut && !preview) {
                    if (roomy) TextButton(enabled = enabled, onClick = { panel.preview(true) }) {
                        Icon(Icons.Rounded.Visibility, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Prévia")
                    } else IconButton(enabled = enabled, onClick = { panel.preview(true) }) {
                        Icon(Icons.Rounded.Visibility, "Prévia")
                    }
                }
                if (tool == Tool.Filter) RecipeMenu(s)
                if (tool == Tool.Ink && s.blank) {
                    if (roomy) TextButton(enabled = enabled, onClick = { panel.open(Tool.Text) }) { Text("Texto") }
                    else IconButton(enabled = enabled, onClick = { panel.open(Tool.Text) }) {
                        Icon(Tool.Text.icon, Tool.Text.title)
                    }
                }
                if (!side) IconButton(onClick = { panel.expanded = !panel.expanded }) {
                    if (panel.expanded) Icon(Icons.Rounded.ExpandMore, "Recolher painel")
                    else Icon(Icons.Rounded.ExpandLess, "Ampliar painel")
                }
                FilledTonalIconButton(enabled = enabled, onClick = { panel.open(null, done = true) }) {
                    Icon(Icons.Rounded.Check, "Concluir ${tool.title}")
                }
            }
        }
    }
}
