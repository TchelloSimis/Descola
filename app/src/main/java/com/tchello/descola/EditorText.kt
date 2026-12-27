package com.tchello.descola

import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.icu.text.BreakIterator
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt

@Composable
private fun FieldCount(count: Int, limit: Int) {
    Text("$count/$limit", Modifier.fillMaxWidth(), textAlign = TextAlign.End,
        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"))
}

@Composable
internal fun CaptionDialog(s: EditorSession, index: Int) {
    val old = s.edit.texts.getOrNull(index)
    var text by rememberSaveable(index) { mutableStateOf(old?.text.orEmpty()) }
    val focus = remember { FocusRequester() }
    fun close() { s.writing = null }
    AlertDialog(onDismissRequest = ::close, title = { Text(if (old == null) "Novo texto" else "Editar texto") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(text, { if (it.length <= 240) text = it }, Modifier.fillMaxWidth().focusRequester(focus),
                shape = RoundedCornerShape(16.dp), label = { Text("Texto ou emoji") }, minLines = 2, maxLines = 5,
                supportingText = { FieldCount(text.length, 240) })
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }, dismissButton = { TextButton(onClick = ::close) { Text("Cancelar") } }, confirmButton = {
        Button(enabled = text.isNotBlank(), onClick = {
            if (old == null) {
                val y = when (s.edit.texts.size) { 0 -> 384f; 1 -> 128f; else -> 256f }
                s.commit(s.edit.copy(texts = s.edit.texts + Caption(text = text, y = if (text.length > 20 || '\n' in text) 256f else y)))
                s.layer = s.edit.texts.lastIndex
            } else {
                s.layer = index
                s.commit(s.caption(old.copy(text = text)))
            }
            close()
        }) { Text(if (old == null) "Adicionar" else "Aplicar") }
    })
}

@Composable
internal fun CaptionPanel(s: EditorSession, panel: EditorPanel) {
    val e = s.edit
    val i = s.layer
    val c = e.texts.getOrNull(i)
    if (c != null && panel.page == EditorPage.Format) {
        ToolChoices {
            FilledIconToggleButton(c.bold, { s.commit(s.caption(c.copy(bold = it))) }) { Icon(Icons.Rounded.FormatBold, "Negrito") }
            FilledIconToggleButton(c.italic, { s.commit(s.caption(c.copy(italic = it))) }) { Icon(Icons.Rounded.FormatItalic, "Itálico") }
        }
        Strip {
            for ((font, label) in listOf("sans-serif" to "Padrão", "sans-serif-black" to "Pesada", "serif" to "Serifa",
                "cursive" to "Manuscrita", "monospace" to "Mono", "sans-serif-condensed" to "Estreita")) {
                Option(label, c.font == font) { s.commit(s.caption(c.copy(font = font))) }
            }
        }
        Palette("Contorno", c.edge, clear = true) { s.commit(s.caption(c.copy(edge = it))) }
        s.Adjust("Espessura", c.edgeWidth, 0f..18f) { s.caption(c.copy(edgeWidth = it)) }
        Palette("Fundo do texto", c.fill, clear = true) { s.commit(s.caption(c.copy(fill = it))) }
        return
    }
    if (c != null && panel.page == EditorPage.Layer) {
        s.Adjust("Giro", c.rotation, -180f..180f, "${c.rotation.roundToInt()}°") { s.caption(c.copy(rotation = it.roundToInt().toFloat())) }
        s.Adjust("Horizontal", c.x, 0f..512f) { s.caption(c.copy(x = it)) }
        s.Adjust("Vertical", c.y, 0f..512f) { s.caption(c.copy(y = it)) }
        ToolChoices {
            TextButton(enabled = e.texts.size < 100, onClick = {
                val duplicate = c.copy(x = (c.x + 16).coerceAtMost(460f), y = (c.y + 40).coerceAtMost(460f))
                s.commit(e.copy(texts = e.texts + duplicate))
                s.layer = s.edit.texts.lastIndex
            }) { Text("Duplicar") }
            TextButton(enabled = i != e.texts.lastIndex, onClick = {
                s.commit(e.copy(texts = e.texts.filterIndexed { at, _ -> at != i } + c))
                s.layer = s.edit.texts.lastIndex
            }) { Text("Trazer para frente") }
            IconButton(onClick = {
                s.commit(e.copy(texts = e.texts.filterIndexed { j, _ -> i != j }))
                panel.show(null)
            }) { Icon(Icons.Rounded.DeleteOutline, "Excluir texto") }
        }
        return
    }
    ToolChoices {
        FilledTonalButton(enabled = e.texts.size < 100, onClick = { s.original = false; s.writing = -1 },
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Nova camada")
        }
        if (c != null) TextButton(onClick = { s.original = false; s.writing = i }) { Text("Editar") }
    }
    if (c == null) return
    if (e.texts.size > 1) Strip {
        e.texts.forEachIndexed { at, layer ->
            val colors = MaterialTheme.colorScheme
            FilterChip(at == i, { s.original = false; s.layer = at }, label = {
                Text(layer.text, Modifier.widthIn(max = 108.dp), maxLines = 1,
                    fontWeight = FontWeight.SemiBold, overflow = TextOverflow.Ellipsis)
            }, modifier = Modifier.semantics { stateDescription = "Camada ${at + 1} de ${e.texts.size}" },
                shape = if (at == i) CircleShape else RoundedCornerShape(12.dp), border = null,
                colors = FilterChipDefaults.filterChipColors(containerColor = colors.surfaceContainerHigh,
                    labelColor = colors.onSurfaceVariant, selectedContainerColor = colors.primary,
                    selectedLabelColor = colors.onPrimary))
        }
    }
    Palette("Cor", c.color) { s.commit(s.caption(c.copy(color = it))) }
    s.Adjust("Tamanho", c.size, 10f..196f) { s.caption(c.copy(size = it)) }
    ToolChoices {
        PageButton(panel, EditorPage.Format, "Estilo", Icons.Rounded.FormatColorText)
        PageButton(panel, EditorPage.Layer, "Posição e camada", Icons.Rounded.Layers)
    }
}

// Count extended grapheme clusters, not UTF-16 units: flags, modifiers and ZWJ families stay intact.
internal fun tags(value: String): List<String>? {
    val groups = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(value) }
    val list = mutableListOf<String>()
    var from = groups.first()
    while (true) {
        val to = groups.next()
        if (to == BreakIterator.DONE) return list
        val item = value.substring(from, to)
        from = to
        if (item.isBlank()) continue
        val code = item.codePointAt(0)
        if (item.length > 64 || !UCharacter.hasBinaryProperty(code, UProperty.EMOJI) ||
            (code < 128 && '\u20e3' !in item)) return null
        list.add(item)
    }
}

@Composable
internal fun TagsDialog(s: EditorSession) {
    val limit = if (s.work.animated) 255 else 125
    var value by rememberSaveable { mutableStateOf(s.edit.emojis.joinToString("")) }
    var description by rememberSaveable { mutableStateOf(s.edit.description) }
    val selected = remember(value) { tags(value) }
    val valid = selected != null && selected.size in 1..3
    fun close() { s.open(null) }
    AlertDialog(onDismissRequest = ::close, title = { Text("Emojis e descrição") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(value, { if (it.length <= 192) value = it }, Modifier.fillMaxWidth(), singleLine = true,
                shape = RoundedCornerShape(16.dp), label = { Text("Emojis de busca") }, isError = !valid,
                supportingText = { if (valid) FieldCount(selected.orEmpty().size, 3) else Text("Escolha de 1 a 3 emojis.") })
            Strip {
                for (item in listOf("🙂", "😂", "❤️", "🥰", "😭", "😍", "👍", "🤣", "😅", "😱", "😎", "😡", "🙏", "🥹", "🔥", "🎉")) {
                    val current = selected.orEmpty()
                    val has = item in current
                    val enabled = has || current.size < 3
                    val colors = MaterialTheme.colorScheme
                    Box(Modifier.clip(if (has) CircleShape else RoundedCornerShape(12.dp))
                        .background(if (has) colors.primary else colors.surfaceContainerHighest)
                        .toggleable(value = has, enabled = enabled, role = Role.Checkbox) {
                            value = (if (has) current - item else current + item).joinToString("")
                        }.sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(6.dp),
                        contentAlignment = Alignment.Center) {
                        Text(item, Modifier.alpha(if (enabled) 1f else .38f), style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(description, { if (it.length <= limit) description = it }, Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp), label = { Text("Descrição acessível") }, minLines = 2, maxLines = 5,
                supportingText = { FieldCount(description.length, limit) })
        }
    }, dismissButton = { TextButton(onClick = ::close) { Text("Cancelar") } }, confirmButton = {
        Button(enabled = valid && description.length <= limit, onClick = {
            s.commit(s.edit.copy(emojis = selected.orEmpty(), description = description))
            close()
        }) { Text("Aplicar") }
    })
}