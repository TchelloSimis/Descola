package com.tchello.descola

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun CutPanel(s: EditorSession, panel: EditorPanel) {
    val e = s.edit
    val mask = e.mask
    val video = !s.blank && s.work.animated && s.work.sourceMs > 0
    fun apply(next: Mask) {
        s.playing = false
        s.commit(e.copy(mask = next))
    }
    if (s.cutPreview.opacity == 100) CutNote("Área removida visível a 100%. Ajuste em Prévia.")
    when (panel.page) {
        EditorPage.Mask -> {
            ToolChoices {
                Option("Inverter máscara", mask.inverted) { apply(mask.copy(inverted = !mask.inverted)) }
                TextButton(onClick = { apply(Mask()); panel.show(null) }) { Text("Redefinir recorte") }
            }
            s.Adjust("Suavizar", mask.softness, 0f..12f) { e.copy(mask = mask.copy(softness = it)) }
            if (mask.auto) s.Adjust("Limiar", mask.threshold, 0f..1f, percent(mask.threshold)) {
                e.copy(mask = mask.copy(threshold = it))
            }
        }
        EditorPage.Brush, EditorPage.Lasso -> if (!mask.isContinuous) {
            val brush = s.cutBrush
            ToolChoices {
                Option("Apagar", brush.erase) { s.cutBrush = brush.copy(erase = true) }
                Option("Restaurar", !brush.erase) { s.cutBrush = brush.copy(erase = false) }
            }
            if (panel.page == EditorPage.Brush) {
                Gauge("Tamanho", brush.size, 1f..120f) { s.cutBrush = brush.copy(size = it) }
                Gauge("Dureza", brush.hardness, 0f..1f, percent(brush.hardness)) { s.cutBrush = brush.copy(hardness = it) }
            }
            if (video) CutNote("Os traços valem para todo o vídeo.")
            ZoomControls(s)
        }
        EditorPage.Refine -> if (s.canHint) RefinePanel(s, panel)
        else -> {
            ToolChoices {
                Option("Automático", mask.auto || s.predicting, Icons.Rounded.AutoFixHigh) {
                    if (mask.auto) apply(mask.copy(auto = false))
                    else {
                        s.playing = false
                        s.original = false
                        s.predicting = true
                    }
                }
                PageButton(panel, EditorPage.Mask, "Ajustes", Icons.Rounded.Tune)
            }
            if (mask.auto && video) {
                ToolChoices {
                    Option("Fixa", !mask.perFrame) { apply(mask.copy(perFrame = false, continuous = false)) }
                    Option("Por quadro", mask.perFrame && !mask.continuous) { apply(mask.copy(perFrame = true, continuous = false)) }
                    Option("Contínua", mask.isContinuous) { apply(mask.copy(perFrame = true, continuous = true)) }
                }
            } else if (mask.auto && mask.perFrame) {
                TextButton(onClick = { apply(mask.copy(perFrame = false, continuous = false)) }) { Text("Usar máscara fixa") }
            }
            if (!mask.isContinuous) ToolChoices {
                PageButton(panel, EditorPage.Brush, "Pincel", Icons.Rounded.Brush)
                PageButton(panel, EditorPage.Lasso, "Laço", Icons.Rounded.Gesture)
                if (s.canHint) PageButton(panel, EditorPage.Refine, "Refinar", Icons.Rounded.AddLocationAlt)
            }
            if (mask.auto && mask.perFrame && video) {
                CutNote(when {
                    !mask.isContinuous -> "Cada quadro é recortado à parte. Os traços valem para todo o vídeo."
                    mask.strokes.isNotEmpty() -> "Traços guardados. Volte a Fixa ou Por quadro para usá-los."
                    else -> "O recorte acompanha o movimento. Para retocar, escolha Fixa ou Por quadro."
                })
                Option("Mais detalhes", mask.detailed) { apply(mask.copy(detailed = !mask.detailed)) }
            } else if (video && (mask.auto || mask.strokes.isNotEmpty())) CutNote("O recorte fica na mesma posição em todo o vídeo.")
            if (mask.hints.isNotEmpty() && !s.canHint) CutNote("Os pontos só aparecem no recorte automático de imagem fixa.")
            if (s.zoom > 1f) ResetZoom(s)
        }
    }
}

@Composable
private fun CutNote(text: String) {
    Text(text, Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun RefinePanel(s: EditorSession, panel: EditorPanel) {
    val mask = s.edit.mask
    val count = mask.hints.size
    val cursor = panel.cursor
    ToolChoices {
        Option("Manter", panel.keep, Icons.Rounded.Add) { panel.keep = true }
        Option("Remover", !panel.keep, Icons.Rounded.Remove) { panel.keep = false }
    }
    if (count >= MAX_HINTS) CutNote("Limite de $MAX_HINTS pontos. Desfaça ou limpe os pontos para continuar.")
    else if (cursor == null) CutNote("Toque na imagem para marcar um ponto.")
    if (cursor != null) {
        Gauge("Horizontal", cursor.x, 0f..512f) { panel.cursor = cursor.copy(x = it.roundToInt().toFloat()) }
        Gauge("Vertical", cursor.y, 0f..512f) { panel.cursor = cursor.copy(y = it.roundToInt().toFloat()) }
        ToolChoices {
            FilledTonalButton(enabled = count < MAX_HINTS && !s.original, onClick = {
                s.addHint(cursor)
                panel.cursor = null
            }) { Text("Adicionar ponto") }
            TextButton(onClick = { panel.cursor = null }) { Text("Cancelar") }
        }
    } else ToolChoices {
        if (count < MAX_HINTS) TextButton(onClick = {
            s.original = false
            panel.cursor = Offset(256f, 256f) - s.pan / s.zoom
        }) { Text("Posicionar ponto") }
        if (count > 0) TextButton(onClick = { s.commit(s.edit.copy(mask = mask.copy(hints = emptyList()))) }) {
            Text("Limpar pontos ($count)")
        }
    }
    ZoomControls(s)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CutPreviewPanel(s: EditorSession) {
    val view = s.cutPreview
    Text("Fundo da prévia", style = MaterialTheme.typography.labelLarge)
    FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (paper in CutPaper.entries) {
            Option(paper.label, view.paper == paper) {
                s.original = false
                view.paper = paper
                view.persist()
            }
        }
    }
    Gauge("Opacidade da área removida", view.opacity.toFloat(), 0f..100f, "${view.opacity}%",
        finish = view::persist, stackLabel = true) {
        s.original = false
        s.playing = false
        view.opacity = it.roundToInt()
    }
    if (view.opacity == 100) CutNote("A área removida está totalmente visível na prévia.")
    ZoomControls(s)
}

@Composable
private fun ResetZoom(s: EditorSession) {
    TextButton(onClick = { s.magnify(1f) }) {
        Icon(Icons.Rounded.ZoomOutMap, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Redefinir zoom")
    }
}

@Composable
internal fun ZoomControls(s: EditorSession) {
    Gauge("Zoom", s.zoom, 1f..8f, percent(s.zoom)) { s.magnify(it) }
    if (s.zoom > 1f) {
        val limit = 256f * (s.zoom - 1f)
        Gauge("Mover na horizontal", s.pan.x, -limit..limit, stackLabel = true) { s.pan = s.pan.copy(x = it) }
        Gauge("Mover na vertical", s.pan.y, -limit..limit, stackLabel = true) { s.pan = s.pan.copy(y = it) }
        ResetZoom(s)
    }
}
