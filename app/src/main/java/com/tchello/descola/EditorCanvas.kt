package com.tchello.descola

import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke as Line
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.*

private val pivot = Offset(256f, 256f)
private fun Offset.turn(degrees: Float): Offset {
    val a = Math.toRadians(degrees.toDouble()).toFloat()
    return Offset(x * cos(a) - y * sin(a), x * sin(a) + y * cos(a))
}
private fun angle(value: Float) = ((value % 360f + 540f) % 360f) - 180f

private fun Caption.bounds(): Size {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size
        typeface = this@bounds.face()
    }
    val pad = 14f + if (edge == 0) 0f else edgeWidth * 2
    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, (496f - pad).toInt())
        .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).setUseLineSpacingFromFallbacks(true)
        .setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build()
    val width = (0 until layout.lineCount).maxOf { layout.getLineMax(it) } + pad
    val height = layout.height + pad
    val fit = min(1f, 496f / max(width, height))
    return Size(max(40f, width * fit), max(40f, height * fit))
}
private fun Caption.hit(point: Offset): Boolean {
    val local = (point - Offset(x, y)).turn(-rotation)
    val box = bounds()
    return abs(local.x) <= box.width / 2 && abs(local.y) <= box.height / 2
}

// Keep the point under the fingers fixed when zoom and rotation change together.
private fun EditorSession.move(layerIndex: Int, center: Offset, shift: Offset, zoomBy: Float, turn: Float) {
    fun reposition(at: Offset, ratio: Float) = center + shift + (at - center).turn(turn) * ratio
    val c = edit.texts.getOrNull(layerIndex)
    if (c != null) {
        val size = (c.size * zoomBy).coerceIn(10f, 196f)
        val at = reposition(Offset(c.x, c.y), size / c.size)
        layer = layerIndex
        live = caption(c.copy(x = at.x.coerceIn(0f, 512f), y = at.y.coerceIn(0f, 512f),
            size = size, rotation = angle(c.rotation + turn)))
    } else {
        val t = edit.transform
        val scale = (t.scale * zoomBy).coerceIn(.1f, 6f)
        val delta = reposition(pivot + Offset(t.dx, t.dy), scale / t.scale) - pivot
        val limit = 230f + 240f * scale
        live = edit.copy(transform = t.copy(dx = delta.x.coerceIn(-limit, limit), dy = delta.y.coerceIn(-limit, limit),
            scale = scale, rotation = angle(t.rotation + turn)))
    }
}

internal fun EditorSession.magnify(value: Float, at: Offset = pivot, shift: Offset = Offset.Zero) {
    val target = value.coerceIn(1f, 8f)
    val offset = at + shift - pivot + (pivot + pan - at) * (target / zoom)
    val limit = 256f * (target - 1f)
    pan = Offset(offset.x.coerceIn(-limit, limit), offset.y.coerceIn(-limit, limit))
    zoom = target
}

private fun EditorSession.paint(stroke: Stroke, cut: Boolean) {
    live = if (cut) saved.copy(mask = saved.mask.copy(strokes = saved.mask.strokes + stroke))
           else saved.copy(ink = saved.ink + stroke)
}

private fun Modifier.gestures(s: EditorSession, trace: (Stroke?) -> Unit) =
    pointerInput(s, s.tool, s.busy, s.original, !s.hasPreview) {
        if (s.busy || !s.hasPreview) return@pointerInput
        awaitEachGesture {
            val first = awaitFirstDown()
            first.consume()
            if (s.original) { s.original = false; return@awaitEachGesture }
            s.playing = false
            val unit = size.width / 512f
            val cut = s.tool == Tool.Cut
            val paint = cut || s.tool == Tool.Ink
            val brush = if (cut) s.cutBrush else s.pen
            val hit = if (s.tool == null || s.tool == Tool.Text) s.edit.texts.indexOfLast { it.hit(first.position / unit) } else -1
            val layer = if (hit < 0 && s.tool == Tool.Text) s.layer else hit
            var multi = false
            var moved = false
            val erase = if (cut && s.edit.mask.inverted) !brush.erase else brush.erase
            var stroke = Stroke(emptyList(), brush.size, brush.color, erase, brush.hardness, brush.lasso)
            fun mark(position: Offset) {
                val p = pivot + (position / unit - pivot - s.pan) / s.zoom
                val pt = Pt(p.x.coerceIn(0f, 512f), p.y.coerceIn(0f, 512f))
                val last = stroke.points.lastOrNull()
                if (last != null && hypot(last.x - pt.x, last.y - pt.y) < .65f / s.zoom) return
                if (stroke.points.size >= 4096) return
                stroke = stroke.copy(points = stroke.points + pt)
                trace(stroke)
                if (!brush.lasso) s.paint(stroke, cut)
            }
            var done = false
            try {
                if (paint) mark(first.position)
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.changes.any { it.isConsumed }) break
                    val count = event.changes.count { it.pressed }
                    if (count == 0) {
                        if (paint && !multi) {
                            mark(event.changes.first().position)
                            if (brush.lasso && stroke.points.size >= 3) s.paint(stroke, cut)
                        }
                        s.commit()
                        done = true
                        if (!paint && layer >= 0 && (hit >= 0 || moved)) {
                            val sameLayer = s.layer == layer
                            s.layer = layer
                            if (s.tool == null) s.open(Tool.Text)
                            else if (sameLayer && !moved && hit >= 0) s.writing = layer
                        }
                        break
                    }
                    if (count > 1 && !multi) {
                        multi = true
                        if (paint) { s.live = null; trace(null) }
                    }
                    val center = event.calculateCentroid(useCurrent = false)
                    if (center.isSpecified) {
                        val delta = event.calculatePan() / unit
                        val scale = event.calculateZoom().takeIf { it.isFinite() && it > 0 } ?: 1f
                        if (paint && multi) s.magnify(s.zoom * scale, center / unit, delta)
                        else if (paint) mark(event.changes.first().position)
                        else {
                            val distance = event.changes.first().position - first.position
                            val shift = if (moved || multi) delta else distance / unit
                            if (!moved && (multi || distance.getDistance() > viewConfiguration.touchSlop)) {
                                moved = true
                                if (layer < 0 && s.edit.motion.effect != "none" && s.work.sourceMs == 0) s.time = 0
                            }
                            if (moved && (!s.blank || layer >= 0)) s.move(layer, center / unit, shift, scale, event.calculateRotation())
                        }
                    }
                    event.changes.forEach { it.consume() }
                }
            } finally {
                if (!done) s.live = null
                trace(null)
            }
        }
    }

private fun DrawScope.frame(image: ImageBitmap, origin: Offset, unit: Float) {
    val side = (512 * unit).roundToInt().coerceAtLeast(1)
    drawImage(image, dstOffset = IntOffset(origin.x.roundToInt(), origin.y.roundToInt()), dstSize = IntSize(side, side))
}

private fun DrawScope.paper(color: Color?, checks: ImageBitmap) {
    if (color != null) drawRect(color) else drawImage(checks,
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.None)
}

private fun DrawScope.loupe(image: ImageBitmap, stroke: Stroke, origin: Offset, unit: Float,
                            color: Color?, checks: ImageBitmap) {
    val point = stroke.points.last()
    val raw = Offset(point.x, point.y)
    val cursor = origin + raw * unit
    val radius = min(42.dp.toPx(), size.width * .16f)
    val inset = radius + 12.dp.toPx()
    val center = Offset(if (cursor.x < size.width / 2) size.width - inset else inset, inset)
    val scale = min(unit * 2.4f, radius * 1.6f / stroke.size)
    clipPath(Path().apply { addOval(Rect(center, radius)) }) {
        paper(color, checks)
        frame(image, center - raw * scale, scale)
        val brush = if (stroke.lasso) 3.dp.toPx() else stroke.size * scale / 2
        drawCircle(Color.Black, brush, center, style = Line(2.5.dp.toPx()))
        drawCircle(Color.White, brush, center, style = Line(1.dp.toPx()))
    }
    drawCircle(Color.Black.copy(.32f), radius, center, style = Line(4.dp.toPx()))
    drawCircle(Color.White, radius, center, style = Line(2.dp.toPx()))
}

@Composable
internal fun Artwork(s: EditorSession, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    var trace by remember { mutableStateOf<Stroke?>(null) }
    val paint = s.tool == Tool.Cut || s.tool == Tool.Ink
    val background = when (if (s.tool == Tool.Cut) s.cutPreview.paper else CutPaper.Checks) {
        CutPaper.White -> Color.White
        CutPaper.Black -> Color.Black
        CutPaper.Checks -> null
    }
    val base = colors.surfaceContainer
    val tile = colors.onSurface.copy(alpha = .045f).compositeOver(base)
    val checks = remember(base, tile) {
        val pixels = IntArray(24 * 24) { i -> if ((i + i / 24) % 2 == 0) tile.toArgb() else base.toArgb() }
        android.graphics.Bitmap.createBitmap(pixels, 24, 24, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    val caption = if (s.tool == Tool.Text) s.edit.texts.getOrNull(s.layer) else null
    val bounds = caption?.let { c -> remember(c.text, c.size, c.font, c.bold, c.italic, c.edgeWidth, c.edge) { c.bounds() } }
    val spoken = when {
        s.original -> "Original"
        paint -> "${s.tool?.title}. Use dois dedos para ampliar e mover."
        else -> s.edit.description.ifBlank { "Figurinha. Arraste para mover, use dois dedos para ampliar e girar." }
    }
    Box(modifier.padding(horizontal = 12.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().semantics { contentDescription = spoken }.gestures(s) { trace = it }) {
                paper(background, checks)
                val image = s.preview ?: return@Canvas
                val unit = size.width / 512f
                val scale = unit * s.zoom
                val origin = (pivot + s.pan) * unit - pivot * scale
                frame(image, origin, scale)
                if (s.original) return@Canvas
                val dash = Line(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))
                if (caption != null && bounds != null) {
                    val box = bounds * unit
                    val center = Offset(caption.x, caption.y) * unit
                    rotate(caption.rotation, center) {
                        val start = center - Offset(box.width, box.height) / 2f
                        drawRect(Color.Black.copy(.5f), start, box, style = Line(2.dp.toPx()))
                        drawRect(Color.White, start, box, style = dash)
                    }
                }
                trace?.let { stroke ->
                    if (stroke.lasso) {
                        val path = Path().apply {
                            stroke.points.forEachIndexed { i, pt ->
                                val p = origin + Offset(pt.x, pt.y) * scale
                                if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
                            }
                            close()
                        }
                        drawPath(path, colors.primary.copy(.24f))
                        drawPath(path, Color.Black.copy(.6f), style = Line(2.dp.toPx()))
                        drawPath(path, Color.White, style = dash)
                    }
                    loupe(image, stroke, origin, scale, background, checks)
                }
            }
            when {
                s.problem != null -> Column(Modifier.background(colors.surface).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(s.problem.orEmpty(), color = colors.error)
                    TextButton(onClick = { s.problem = null; s.retry++ }) { Text("Tentar de novo") }
                }
                !s.hasPreview -> CircularProgressIndicator()
                s.busy || s.original -> Surface(Modifier.align(Alignment.BottomCenter).padding(8.dp),
                    shape = RoundedCornerShape(24.dp), color = colors.inverseSurface) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (s.busy) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = colors.inverseOnSurface, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(when { s.predicting -> "Recortando…"; s.fitting -> "Enquadrando…"; s.audioPending -> "Preparando som…"; else -> "Original" }, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}