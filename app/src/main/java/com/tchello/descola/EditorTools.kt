package com.tchello.descola

import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt

private val pt = Locale.forLanguageTag("pt-BR")
internal fun seconds(ms: Int) = String.format(pt, "%.2f s", ms / 1000f)
internal fun percent(value: Float) = "${(value * 100).roundToInt()}%"

@Composable
internal fun Strip(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), content = content)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ToolChoices(content: @Composable () -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) { content() }
}

@Composable
internal fun PageButton(panel: EditorPanel, page: EditorPage, label: String, icon: ImageVector) {
    val focus = remember { FocusRequester() }
    if (panel.returnPage == page && LocalInputModeManager.current.inputMode == InputMode.Keyboard) {
        LaunchedEffect(page) { focus.requestFocus() }
    }
    TextButton(onClick = { panel.show(page) }, modifier = Modifier.focusRequester(focus),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
        Icon(icon, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Option(title: String, active: Boolean, icon: ImageVector? = null, apply: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val corners by animateIntAsState(if (active) 50 else 28,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(), label = "Seleção")
    val shape = RoundedCornerShape(corners.coerceIn(0, 50))
    val tint = if (active) colors.onPrimary else colors.onSurfaceVariant
    Row(Modifier.clip(shape).clickable(role = Role.Button, onClick = apply).semantics { selected = active }
        .padding(vertical = 4.dp).background(if (active) colors.primary else colors.surfaceContainerHigh, shape)
        .heightIn(min = 40.dp).widthIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        if (icon != null) Icon(icon, null, Modifier.size(18.dp), tint = tint)
        Text(title, color = tint, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun Gauge(label: String, value: Float, range: ClosedFloatingPointRange<Float>,
                   display: String = value.roundToInt().toString(), finish: () -> Unit = {},
                   stackLabel: Boolean = false, change: (Float) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val text = MaterialTheme.typography.labelLarge
    val number = text.copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.Bold, color = scheme.primary)
    // Reserve both columns independently of the current value, even while crossing zero.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val labelWidth = 92.dp * scale
        val valueWidth = 68.dp * scale
        val stacked = stackLabel || scale > 1.2f || maxWidth < labelWidth + valueWidth + 120.dp
        Column {
            if (stacked) Row(Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), style = text)
                Text(display, style = number, textAlign = TextAlign.End)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!stacked) Text(label, Modifier.width(labelWidth), style = text)
                Slider(value.coerceIn(range), change, Modifier.weight(1f).semantics {
                    contentDescription = label
                    stateDescription = display
                }, valueRange = range, onValueChangeFinished = finish,
                    colors = SliderDefaults.colors(inactiveTrackColor = scheme.onSurfaceVariant.copy(alpha = .28f)))
                if (!stacked) Text(display, Modifier.width(valueWidth).padding(start = 4.dp),
                    style = number, textAlign = TextAlign.End)
            }
        }
    }
}

@Composable
internal fun EditorSession.Adjust(label: String, value: Float, range: ClosedFloatingPointRange<Float>,
                                  display: String = value.roundToInt().toString(), update: (Float) -> Edit) {
    Gauge(label, value, range, display, { commit() }) {
        original = false
        live = update(it)
    }
}

private val swatches = linkedMapOf(
    -1 to "Branco", 0xff16151a.toInt() to "Preto", 0xffff465c.toInt() to "Vermelho",
    0xfffe872f.toInt() to "Laranja", 0xffffd23c.toInt() to "Amarelo", 0xffbded56.toInt() to "Verde-limão",
    0xff07a96f.toInt() to "Verde", 0xff39e4dd.toInt() to "Turquesa", 0xff55bdff.toInt() to "Azul-claro",
    0xff3951e4.toInt() to "Azul", 0xff8a45e9.toInt() to "Violeta", 0xffeb4dc7.toInt() to "Magenta",
    0xffffadbf.toInt() to "Rosa", 0xffffdbb6.toInt() to "Pêssego"
)

private fun Color.contrastingInk() = if (luminance() > .179f) Color.Black else Color.White

@Composable
internal fun Palette(label: String, color: Int, clear: Boolean = false, apply: (Int) -> Unit) {
    var custom by remember { mutableStateOf(false) }
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Column(Modifier.fillMaxWidth()) {
        if (scale > 1.2f) Text(label, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelLarge)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (scale <= 1.2f) Text(label, Modifier.width(92.dp * scale), style = MaterialTheme.typography.labelLarge)
            ColorStrip(label, color, clear, { custom = true }, apply)
        }
    }
    if (custom) {
        val hsv = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(if (color == 0) -1 else color, it) } }
        var hue by remember { mutableFloatStateOf(hsv[0]) }
        var sat by remember { mutableFloatStateOf(hsv[1]) }
        var lum by remember { mutableFloatStateOf(hsv[2]) }
        val rgb = android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, lum))
        AlertDialog(onDismissRequest = { custom = false }, title = { Text(label) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Box(Modifier.fillMaxWidth().height(60.dp).background(Color(rgb), RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                    Text("#%06X".format(rgb and 0xffffff), color = Color(rgb).contrastingInk(),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                Gauge("Matiz", hue, 0f..360f, "${hue.roundToInt()}°") { hue = it }
                Gauge("Saturação", sat, 0f..1f, percent(sat)) { sat = it }
                Gauge("Brilho", lum, 0f..1f, percent(lum)) { lum = it }
            }
        }, confirmButton = { Button(onClick = { apply(rgb); custom = false }) { Text("Aplicar") } },
            dismissButton = { TextButton(onClick = { custom = false }) { Text("Cancelar") } })
    }
}

@Composable
private fun ColorStrip(label: String, color: Int, clear: Boolean, customize: () -> Unit, apply: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(onClick = customize) { Icon(Icons.Rounded.Colorize, "Personalizar: $label") }
        val choices = if (clear) listOf(0) + swatches.keys else swatches.keys.toList()
        for (argb in if (color in choices) choices else listOf(color) + choices) {
            val chosen = color == argb
            val name = if (argb == 0) "Transparente" else swatches[argb] ?: "#%06X".format(argb and 0xffffff)
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { apply(argb) }
                .semantics { contentDescription = "$label: $name"; selected = chosen }, contentAlignment = Alignment.Center) {
                val ink = Color(argb)
                if (chosen) Box(Modifier.size(42.dp).border(2.dp, scheme.primary, CircleShape))
                Box(Modifier.size(32.dp).background(ink, CircleShape).border(1.dp, scheme.outline.copy(.4f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    if (argb == 0) Icon(Icons.Rounded.Block, null, Modifier.size(32.dp), tint = scheme.onSurfaceVariant)
                    else if (chosen) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = ink.contrastingInk())
                }
            }
        }
    }
}

@Composable
internal fun BorderPanel(s: EditorSession, panel: EditorPanel) {
    val e = s.edit
    val l = e.look
    if (panel.page == EditorPage.Backdrop) {
        s.Adjust("Sombra", l.shadow, 0f..24f) { e.copy(look = l.copy(shadow = it)) }
        Palette("Fundo", l.background, clear = true) { s.commit(e.copy(look = l.copy(background = it))) }
        return
    }
    s.Adjust("Espessura", l.outline, 0f..32f) { e.copy(look = l.copy(outline = it.roundToInt().toFloat())) }
    Palette("Cor", l.outlineColor) { s.commit(e.copy(look = l.copy(outlineColor = it))) }
    PageButton(panel, EditorPage.Backdrop, "Sombra e fundo", Icons.Rounded.Layers)
}

@Composable
internal fun InkPanel(s: EditorSession, panel: EditorPanel) {
    val e = s.edit
    val brush = s.pen
    if (panel.page == EditorPage.Pen) {
        Gauge("Dureza", brush.hardness, 0f..1f, percent(brush.hardness)) { s.pen = brush.copy(hardness = it) }
        ZoomControls(s)
        TextButton(onClick = { s.commit(e.copy(ink = emptyList())) }, enabled = e.ink.isNotEmpty()) { Text("Limpar desenho") }
        return
    }
    ToolChoices {
        Option("Pincel", !brush.erase) { s.pen = brush.copy(erase = false) }
        Option("Borracha", brush.erase) { s.pen = brush.copy(erase = true) }
        PageButton(panel, EditorPage.Pen, "Ajustes", Icons.Rounded.Tune)
    }
    Palette("Cor", brush.color) { s.pen = brush.copy(color = it, erase = false) }
    Gauge("Tamanho", brush.size, 1f..120f) { s.pen = brush.copy(size = it) }
    if (s.blank) Palette("Fundo", e.look.background, clear = true) { s.commit(e.copy(look = e.look.copy(background = it))) }
}

@Composable
internal fun ImagePanel(s: EditorSession, panel: EditorPanel) {
    val e = s.edit
    val t = e.transform
    if (panel.page != EditorPage.Position) {
        ToolChoices {
            TextButton(onClick = { s.playing = false; s.original = false; s.fitting = true }) { Text("Enquadrar") }
            FilledIconToggleButton(t.flipX, { s.commit(e.copy(transform = t.copy(flipX = it))) }) { Icon(Icons.Rounded.Flip, "Espelhar na horizontal") }
            FilledIconToggleButton(t.flipY, { s.commit(e.copy(transform = t.copy(flipY = it))) }) { Icon(Icons.Rounded.Flip, "Espelhar na vertical", Modifier.rotate(90f)) }
            IconButton(onClick = { s.commit(e.copy(transform = t.copy(rotation = (t.rotation + 630f) % 360f - 180f))) }) {
                Icon(Icons.AutoMirrored.Rounded.RotateRight, "Girar 90 graus")
            }
        }
        Strip {
            for ((key, label) in listOf("none" to "Livre", "circle" to "Círculo", "heart" to "Coração", "round" to "Arredondado", "square" to "Quadrado")) {
                Option(label, t.crop == key) { s.commit(e.copy(transform = t.copy(crop = key))) }
            }
        }
        PageButton(panel, EditorPage.Position, "Posição e escala", Icons.Rounded.OpenWith)
        return
    }
    s.Adjust("Escala", t.scale, .1f..6f, percent(t.scale)) { e.copy(transform = t.copy(scale = it)) }
    s.Adjust("Giro", t.rotation, -180f..180f, "${t.rotation.roundToInt()}°") { e.copy(transform = t.copy(rotation = it.roundToInt().toFloat())) }
    val limit = 230f + t.scale * 240f
    s.Adjust("Horizontal", t.dx, -limit..limit) { e.copy(transform = t.copy(dx = it)) }
    s.Adjust("Vertical", t.dy, -limit..limit) { e.copy(transform = t.copy(dy = it)) }
    TextButton(onClick = { s.commit(e.copy(transform = Transform())) }) { Text("Redefinir imagem") }
}

@Composable
internal fun ColorPanel(s: EditorSession, panel: EditorPanel) {
    val e = s.edit
    val l = e.look
    if (panel.page != EditorPage.Tones) {
        val base = l.copy(brightness = 0f, contrast = 1f, warmth = 0f, saturation = 1f)
        ToolChoices {
            for ((title, look) in listOf("Natural" to base, "P&B" to base.copy(saturation = 0f, contrast = 1.15f),
                "Vivo" to base.copy(saturation = 1.4f, contrast = 1.1f), "Pôr do sol" to base.copy(warmth = .48f, brightness = .08f),
                "Frio" to base.copy(warmth = -.5f, saturation = .85f))) {
                Option(title, look == l) { s.commit(e.copy(look = look)) }
            }
        }
        PageButton(panel, EditorPage.Tones, "Ajustar cores", Icons.Rounded.Tune)
        return
    }
    s.Adjust("Brilho", l.brightness, -1f..1f, percent(l.brightness)) { e.copy(look = l.copy(brightness = it)) }
    s.Adjust("Contraste", l.contrast, 0f..2f, percent(l.contrast)) { e.copy(look = l.copy(contrast = it)) }
    s.Adjust("Saturação", l.saturation, 0f..2f, percent(l.saturation)) { e.copy(look = l.copy(saturation = it)) }
    s.Adjust("Calor", l.warmth, -1f..1f, percent(l.warmth)) { e.copy(look = l.copy(warmth = it)) }
}

private fun Motion.limit(source: Int): Int = if (source == 0) 10000 else
    ((source - startMs) / speed * (if (bounce) 2 else 1)).toInt().coerceIn(100, 10000)

@Composable
internal fun MotionPanel(s: EditorSession, panel: EditorPanel) {
    val e = s.edit
    val m = e.motion
    val source = s.work.sourceMs
    fun adjusted(next: Motion): Edit {
        val start = s.saved.motion
        val rate = if (start.bounce) start.speed / 2 else start.speed
        val nextRate = if (next.bounce) next.speed / 2 else next.speed
        val duration = (next.durationMs * rate / nextRate).roundToInt().coerceIn(100, next.limit(source))
        return e.copy(motion = next.copy(durationMs = duration))
    }
    if (source > 0 && panel.page == EditorPage.Playback) {
        if (source > 1) {
            val startMax = (source - (100 * m.speed / (if (m.bounce) 2 else 1)).roundToInt()).coerceAtLeast(1)
            s.Adjust("Início", m.startMs.toFloat(), 0f..startMax.toFloat(), seconds(m.startMs)) {
                s.playing = false
                s.time = 0
                adjusted(s.saved.motion.copy(startMs = it.roundToInt()))
            }
        }
        ToolChoices {
            Option("Reproduzir ao contrário", m.reverse) { s.commit(adjusted(m.copy(reverse = !m.reverse))) }
            Option("Ida e volta", m.bounce) { s.commit(adjusted(m.copy(bounce = !m.bounce))) }
        }
        s.Adjust("Velocidade", m.speed, .25f..3f, String.format(pt, "%.2f×", m.speed)) {
            adjusted(s.saved.motion.copy(speed = (it * 20).roundToInt() / 20f))
        }
        return
    }
    Strip {
        for ((effect, label) in listOf("none" to "Sem efeito", "pulse" to "Pulsar", "swing" to "Balançar", "jump" to "Pular",
            "spin" to "Girar", "shake" to "Tremer", "zoom" to "Zoom")) {
            if (source == 0 && effect == "none") continue
            Option(label, m.effect == effect) {
                s.commit(e.copy(motion = m.copy(effect = effect)))
                s.time = 0
                s.autoplay()
            }
        }
    }
    val max = m.limit(source)
    if (max > 100) s.Adjust("Duração", m.durationMs.toFloat(), 100f..max.toFloat(), seconds(m.durationMs)) {
        adjusted(m.copy(durationMs = it.roundToInt()))
    }
    if (m.effect != "none") s.Adjust("Intensidade", m.intensity, .1f..2f, percent(m.intensity)) { e.copy(motion = m.copy(intensity = it)) }
    s.Adjust("Quadros/s", m.fps.toFloat(), 3f..30f) { e.copy(motion = m.copy(fps = it.roundToInt())) }
    if (source > 0) PageButton(panel, EditorPage.Playback, "Reprodução do vídeo", Icons.Rounded.Speed)
}
