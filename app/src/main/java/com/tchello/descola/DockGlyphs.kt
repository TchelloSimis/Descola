package com.tchello.descola

import android.graphics.Matrix
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke as Outline
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.cos
import kotlin.math.sin

internal class DockGlyph(private val tab: DockTab) {
    private val icon = when (tab) {
        DockTab.CREATE -> null
        DockTab.COLLECTION -> Icons.AutoMirrored.Rounded.LibraryBooks
        DockTab.SETTINGS -> Icons.Rounded.Settings
    }
    private val nodes = (icon?.root?.get(0) as? VectorPath)?.pathData
    private val rest = nodes?.toPath() ?: pencil()
    private val fixed = Path()
    private val moving = mutableListOf<Path>()
    private val frame = Path()
    private val matrix = Matrix()

    init {
        if (nodes != null) {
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
        if (tab == DockTab.CREATE) return@with write(ink, phase)
        val mirror = icon?.autoMirror == true && layoutDirection == LayoutDirection.Rtl
        scale(if (mirror) -1f else 1f, 1f, Offset(12f, 12f)) {
            when {
                phase <= 0f || phase >= 1f -> drawPath(rest, ink)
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
        if (t <= 0f || t >= 1f) {
            drawPath(rest, ink, style = outline)
            return
        }
        // Interpole as poses do lápis e o comprimento da linha no mesmo relógio.
        val step = t * poses.lastIndex
        val i = step.toInt().coerceAtMost(poses.lastIndex - 1)
        val a = poses[i]
        val b = poses[i + 1]
        fun mix(x: Float, y: Float) = x + (y - x) * (step - i)
        val turn = mix(a.turn, b.turn)
        matrix.setSinCos(mix(a.sine, b.sine), mix(a.cosine, b.cosine), 3f, 21f)
        matrix.postTranslate(6f * turn, -2.1f * turn)
        frame.rewind()
        frame.asAndroidPath().addPath(rest.asAndroidPath(), matrix)
        drawPath(frame, ink, style = outline)
        drawLine(ink, Offset(3f, 21f), Offset(3f + mix(a.line, b.line), 21f), 1.65f)
    }
}

private val outline = Outline(2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val poses = Array(17) { PencilPose(it / 16f) }

private class PencilPose(t: Float) {
    val turn = ramp(t / .4f) - ramp((t - .43f) / .57f)
    private val angle = Math.toRadians(-30.0 * turn)
    val sine = sin(angle).toFloat()
    val cosine = cos(angle).toFloat()
    val line = if (t == 0f) 0f else (8f * ramp(t / .57f) + .024f) * ramp((1f - t) / .36f)
}

private fun pencil() = Path().apply {
    moveTo(3.293f, 15.707f)
    lineTo(14.293f, 4.707f)
    cubicTo(15.2357f, 3.7642f, 16.7643f, 3.7642f, 17.707f, 4.707f)
    lineTo(19.293f, 6.293f)
    cubicTo(20.2358f, 7.2357f, 20.2358f, 8.7643f, 19.293f, 9.707f)
    lineTo(8.293f, 20.707f)
    cubicTo(8.1055f, 20.8945f, 7.8512f, 20.9999f, 7.586f, 21f)
    lineTo(4f, 21f)
    cubicTo(3.4477f, 21f, 3f, 20.5523f, 3f, 20f)
    lineTo(3f, 16.414f)
    cubicTo(3.0001f, 16.1488f, 3.1055f, 15.8945f, 3.293f, 15.707f)
    close()
    moveTo(12f, 7f)
    lineTo(17f, 12f)
}

private fun ramp(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}