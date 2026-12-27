package com.tchello.descola

import android.graphics.Matrix
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.unit.LayoutDirection

// Os vetores Rounded usam uma única silhueta composta no espaço 24 × 24.
internal class DockGlyph(private val tab: DockTab) {
    private val icon = when (tab) {
        DockTab.CREATE -> Icons.Rounded.Edit
        DockTab.COLLECTION -> Icons.AutoMirrored.Rounded.LibraryBooks
        DockTab.SETTINGS -> Icons.Rounded.Settings
    }
    private val nodes = (icon.root[0] as VectorPath).pathData
    private val rest = nodes.toPath()
    private val fixed = Path()
    private val moving = mutableListOf<Path>()
    private val frame = Path()
    private val matrix = Matrix()

    init {
        if (tab != DockTab.CREATE) {
            // Separe pelos limites geométricos, não pela ordem das linhas no vetor.
            val starts = nodes.indices.filter { nodes[it] is PathNode.MoveTo } + nodes.size
            starts.zipWithNext { start, end ->
                val part = nodes.subList(start, end).toPath()
                val bounds = part.getBounds()
                val moves = if (tab == DockTab.SETTINGS) bounds.width > 12f else bounds.height < 4f
                if (moves) moving.add(part) else fixed.addPath(part)
            }
            moving.sortBy { it.getBounds().top }
        }
    }

    fun draw(scope: DrawScope, ink: Color, phase: Float) = with(scope) {
        val mirror = icon.autoMirror && layoutDirection == LayoutDirection.Rtl
        scale(if (mirror) -1f else 1f, 1f, Offset(12f, 12f)) {
            when {
                phase <= 0f || phase >= 1f -> drawPath(rest, ink)
                tab == DockTab.CREATE -> write(ink, phase)
                else -> drawPath(articulate(phase), ink)
            }
        }
    }

    // Reúna os contornos antes de pintar: os vazios mostram o próprio disco em trânsito.
    private fun articulate(t: Float): Path {
        frame.rewind()
        frame.addPath(fixed)
        moving.forEachIndexed { index, part ->
            if (tab == DockTab.SETTINGS) {
                // Avanço do aro e encaixe final, com o furo imóvel.
                val angle = 52f * ramp(t / .72f) + 8f * ramp((t - .72f) / .28f)
                matrix.setRotate(angle, 12f, 12f)
            } else {
                val local = (t - index * .1f) / .8f
                val wipe = ramp(local / .33f) - ramp((local - .33f) / .67f)
                matrix.setScale(1f - .96f * wipe, 1f, part.getBounds().left, 0f)
            }
            frame.asAndroidPath().addPath(part.asAndroidPath(), matrix)
        }
        return frame
    }

    private fun DrawScope.write(ink: Color, t: Float) {
        val tip = Offset(3f, 21f)
        val stroke = ramp(t / .59f) - ramp((t - .61f) / .39f)
        val turn = ramp(t / .42f) - ramp((t - .42f) / .58f)
        val lift = ramp((t - .59f) / .16f) - ramp((t - .75f) / .25f)
        val run = 8f * stroke
        drawLine(ink, tip, tip + Offset(run, 0f), 2f * ramp(run), StrokeCap.Round)
        translate(run, -2f * lift) {
            rotate(-28f * turn, tip) { drawPath(rest, ink) }
        }
    }
}

private fun ramp(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
