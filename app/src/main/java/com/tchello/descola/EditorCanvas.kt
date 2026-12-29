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
import androidx.compose.ui.graphics.ColorFilter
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
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.*

private val pivot = Offset(Art.CENTER, Art.CENTER)
private fun Offset.turn(degrees: Float): Offset {
    if (degrees == 0f) return this
    val a = Math.toRadians(degrees.toDouble()).toFloat()
    return Offset(x * cos(a) - y * sin(a), x * sin(a) + y * cos(a))
}
private fun angle(value: Float) = ((value % 360f + 540f) % 360f) - 180f

private fun Art.Pose.project(point: Offset): Offset {
    if (this === Art.still) return point
    val p = point - pivot
    return pivot + Offset(dx, dy) + Offset(p.x * scaleX, p.y * scaleY).turn(rotation)
}

private fun Art.Pose.inverse(point: Offset): Offset {
    if (this === Art.still) return point
    val p = (point - pivot - Offset(dx, dy)).turn(-rotation)
    return pivot + Offset(p.x / scaleX, p.y / scaleY)
}

private fun Caption.bounds(): Size {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size.coerceIn(1f, 1024f)
        typeface = this@bounds.face()
    }
    val pad = 14f + if (edge ushr 24 == 0) 0f else edgeWidth.coerceIn(0f, 128f) * 2
    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, (496f - pad).toInt())
        .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).setUseLineSpacingFromFallbacks(true)
        .setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build()
    val width = 2f * ceil((0 until layout.lineCount).maxOf { layout.getLineMax(it) } * .5f) + pad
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
private fun EditorSession.move(layerIndex: Int, pose: Art.Pose, unit: Float, event: PointerEvent,
                               from: Offset, to: Offset) {
    fun local(point: Offset) = pose.inverse(framePoint(point / unit))
    val center = local(from)
    val target = local(to)
    // Uniform scale and rotation preserve pinch ratios and angle differences.
    // During the jump's squash, measure both fingers in uncompressed space.
    val pinch = when {
        event.changes.size == 1 -> null
        pose.scaleX == pose.scaleY -> event
        else -> PointerEvent(event.changes.map {
            it.copy(currentPosition = local(it.position), previousPosition = local(it.previousPosition))
        })
    }
    val zoomBy = pinch?.calculateZoom()?.takeIf { it.isFinite() && it > 0f } ?: 1f
    val turn = pinch?.calculateRotation() ?: 0f
    if (center == target && zoomBy == 1f && turn == 0f) return
    fun reposition(at: Offset, ratio: Float) = target + (at - center).turn(turn) * ratio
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

private enum class CanvasAction { None, Original, Transform, Inspect, Paint, Hint }

private fun EditorSession.action(panel: EditorPanel): CanvasAction = when {
    !ready || writing != null -> CanvasAction.None
    original -> CanvasAction.Original
    tool == Tool.Cut -> when {
        blank || showingPreviewOptions || edit.mask.isContinuous -> CanvasAction.Inspect
        panel.page == EditorPage.Refine && canHint && hintKeep == panel.keep && !cutDrawing -> CanvasAction.Hint
        (panel.page == EditorPage.Brush || panel.page == EditorPage.Lasso) && cutDrawing && hintKeep == null -> CanvasAction.Paint
        else -> CanvasAction.Inspect
    }
    tool == Tool.Ink -> if (panel.page == null) CanvasAction.Paint else CanvasAction.Inspect
    tool == Tool.Tags -> CanvasAction.None
    // More only changes the tool strip. Other panels keep the media draggable
    // unless a modal editor, scrub, recording or live control owns the input.
    else -> CanvasAction.Transform
}

private fun EditorSession.framePoint(position: Offset) = pivot + (position - pivot - pan) / zoom

private fun Offset.bounded() = Offset(x.coerceIn(0f, 512f), y.coerceIn(0f, 512f))

internal fun EditorSession.addHint(position: Offset) {
    val keep = hintKeep ?: return
    if (!ready || !canHint || tool != Tool.Cut || original || showingPreviewOptions || cutDrawing) return
    val mask = saved.mask
    if (mask.hints.size >= MAX_HINTS) {
        warning = "Limite de $MAX_HINTS pontos. Desfaça ou limpe os pontos para continuar."
        return
    }
    val hint = AlphaHint(position.x.coerceIn(0f, 512f), position.y.coerceIn(0f, 512f), keep xor mask.inverted)
    playing = false
    commit(saved.copy(mask = mask.copy(hints = mask.hints + hint)))
}

private fun EditorSession.paint(stroke: Stroke, cut: Boolean, ink: List<Stroke>) {
    if (cut && (!cutDrawing || showingPreviewOptions || hintKeep != null || saved.mask.isContinuous)) return
    live = if (cut) saved.copy(mask = saved.mask.copy(strokes = saved.mask.strokes + stroke))
           else saved.copy(ink = ink + stroke)
}

private fun Modifier.gestures(s: EditorSession, panel: EditorPanel, action: CanvasAction, trace: (Stroke?) -> Unit) =
    pointerInput(s, s.tool, action, panel.page, s.original, s.showingPreviewOptions, s.hintKeep,
        s.cutDrawing, s.saved, s.saved.mask.isContinuous, s.ready) {
        if (action == CanvasAction.None) return@pointerInput
        awaitEachGesture {
            val first = awaitFirstDown()
            if (action != s.action(panel) || s.live != null || size.width == 0) return@awaitEachGesture
            first.consume()
            if (action == CanvasAction.Original) { s.original = false; return@awaitEachGesture }
            s.playing = false
            val initial = s.saved
            val unit = size.width / 512f
            val cut = s.tool == Tool.Cut
            val paint = action == CanvasAction.Paint
            val transform = action == CanvasAction.Transform
            val brush = if (cut) s.cutBrush.copy(lasso = panel.page == EditorPage.Lasso) else s.pen
            // Lock the displayed pose on DOWN, not the transport's sub-frame time.
            // Cut edits the source; independent ink and captions stay in frame space.
            val scene = if (cut) Art.still else Art.pose(initial.motion, s.visualTime)
            val layers = if (initial.animateLayers) scene else Art.still
            val selected = s.layer
            val hit = if (transform && (s.tool == null || s.tool == Tool.Text || s.blank)) {
                val point = layers.inverse(s.framePoint(first.position / unit))
                initial.texts.indexOfLast { it.hit(point) }
            } else -1
            val layer = if (hit < 0 && s.tool == Tool.Text) selected else hit
            val target = if (layer >= 0) layers else scene
            val canMove = transform && (layer >= 0 || (!s.blank && s.tool != Tool.Text))
            val erase = brush.erase xor (cut && initial.mask.inverted)
            val empty = Stroke(emptyList(), brush.size, brush.color, erase, brush.hardness, brush.lasso)
            var stroke = empty
            var ink = initial.ink
            fun mark(position: Offset) {
                val point = layers.inverse(s.framePoint(position / unit))
                val p = point.bounded()
                // A rotated or shrunken sheet can expose non-drawable space.
                // Don't snap to its edge or bridge a gap when the pen re-enters.
                if (layers !== Art.still && point != p) {
                    if (stroke.points.isNotEmpty()) {
                        ink = ink + stroke
                        stroke = empty
                        trace(null)
                    }
                    return
                }
                val last = stroke.points.lastOrNull()
                if (last != null && hypot((last.x - p.x) * layers.scaleX, (last.y - p.y) * layers.scaleY) < .65f / s.zoom) return
                if (stroke.points.size >= 4096) return
                stroke = stroke.copy(points = stroke.points + Pt(p.x, p.y))
                trace(stroke)
                if (!brush.lasso) s.paint(stroke, cut, ink)
            }
            var multi = false
            var moved = false
            var done = false
            panel.touching = true
            try {
                if (paint) mark(first.position)
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.changes.any { it.isConsumed } || initial !== s.saved || s.action(panel) != action) break
                    // Once a second finger joins, no mark can survive or restart until all fingers lift.
                    if (!multi && event.changes.any { it.id != first.id }) {
                        multi = true
                        if (paint) { s.live = null; trace(null) }
                    }
                    val pos = event.changes.first().position
                    val distance = pos - first.position
                    val dragged = distance.getDistance() > viewConfiguration.touchSlop
                    if (canMove && (moved || multi || dragged)) {
                        val from = when {
                            multi -> event.calculateCentroid(useCurrent = false)
                            moved -> event.changes.first().previousPosition
                            else -> first.position
                        }
                        val to = if (multi) event.calculateCentroid() else pos
                        if (from.isSpecified && to.isSpecified) s.move(layer, target, unit, event, from, to)
                        moved = true
                    }
                    if (event.changes.none { it.pressed }) {
                        if (paint && !multi) {
                            mark(pos)
                            if (brush.lasso && stroke.points.size >= 3) s.paint(stroke, cut, ink)
                        }
                        if (action == CanvasAction.Hint && !multi && !dragged && !moved) {
                            val point = s.framePoint(pos / unit).bounded()
                            if (panel.cursor != null) panel.cursor = point else s.addHint(point)
                        }
                        if ((paint || transform) && s.live != null) s.commit()
                        done = true
                        if (transform && layer >= 0 && (hit >= 0 || moved)) {
                            val sameLayer = s.layer == layer
                            s.layer = layer
                            if (s.tool == null) {
                                panel.touching = false
                                panel.open(Tool.Text)
                            } else if (s.tool == Tool.Text && sameLayer && !moved && !multi && hit >= 0) s.writing = layer
                        }
                        break
                    }
                    if (paint && !multi) mark(pos)
                    else if (!transform && (moved || multi || dragged)) {
                        val center = event.calculateCentroid(useCurrent = false)
                        if (center.isSpecified) {
                            val scale = event.calculateZoom().takeIf { it.isFinite() && it > 0 } ?: 1f
                            val shift = if (moved || multi) event.calculatePan() else distance
                            s.magnify(s.zoom * scale, center / unit, shift / unit)
                            moved = true
                        }
                    }
                    event.changes.forEach { it.consume() }
                }
            } finally {
                if (!done && initial === s.saved && (paint || transform)) {
                    s.live = null
                    if (transform) s.layer = selected
                }
                panel.touching = false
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

private fun DrawScope.loupe(image: ImageBitmap, stroke: Stroke, pose: Art.Pose, origin: Offset, unit: Float,
                            color: Color?, checks: ImageBitmap) {
    val point = stroke.points.last()
    val at = pose.project(Offset(point.x, point.y))
    val cursor = origin + at * unit
    val radius = min(42.dp.toPx(), size.width * .16f)
    val inset = radius + 12.dp.toPx()
    val center = Offset(if (cursor.x < size.width / 2) size.width - inset else inset, inset)
    val diameter = Size(pose.scaleX * stroke.size, pose.scaleY * stroke.size)
    val scale = min(unit * 2.4f, radius * 1.6f / diameter.maxDimension)
    clipPath(Path().apply { addOval(Rect(center, radius)) }) {
        paper(color, checks)
        frame(image, center - at * scale, scale)
        val brush = if (stroke.lasso) Size(6.dp.toPx(), 6.dp.toPx()) else diameter * scale
        val start = center - brush.center
        rotate(pose.rotation, center) {
            drawOval(Color.Black, start, brush, style = Line(2.5.dp.toPx()))
            drawOval(Color.White, start, brush, style = Line(1.dp.toPx()))
        }
    }
    drawCircle(Color.Black.copy(.32f), radius, center, style = Line(4.dp.toPx()))
    drawCircle(Color.White, radius, center, style = Line(2.dp.toPx()))
}

private fun DrawScope.hint(at: Offset, sign: Painter, fill: Color, ink: Color, cursor: Boolean = false) {
    val radius = (if (cursor) 12.dp else 8.dp).toPx()
    drawCircle(Color.Black, radius + 2.dp.toPx(), at)
    drawCircle(Color.White, radius + 1.dp.toPx(), at)
    drawCircle(fill, radius, at)
    translate(at.x - radius, at.y - radius) {
        with(sign) { draw(Size(radius * 2, radius * 2), colorFilter = ColorFilter.tint(ink)) }
    }
}

@Composable
internal fun Artwork(s: EditorSession, panel: EditorPanel, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    var trace by remember { mutableStateOf<Stroke?>(null) }
    val action = s.action(panel)
    val add = rememberVectorPainter(AppGlyphs.Add)
    val remove = rememberVectorPainter(AppGlyphs.Remove)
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
    val spoken = when (action) {
        CanvasAction.Original -> "Original"
        CanvasAction.Inspect -> "${s.tool?.title}. Arraste para mover a prévia e use dois dedos para ampliar."
        CanvasAction.Hint -> if (s.hintKeep == true) "Refinar. Marque onde manter." else "Refinar. Marque onde remover."
        CanvasAction.Paint -> {
            val name = if (s.tool == Tool.Ink) (if (s.pen.erase) "Borracha" else "Pincel")
                else "${panel.page?.title} para ${if (s.cutBrush.erase) "apagar" else "restaurar"}"
            "$name. Use dois dedos para ampliar e mover."
        }
        CanvasAction.Transform -> s.edit.description.ifBlank { "Figurinha. Arraste para mover, use dois dedos para ampliar e girar." }
        CanvasAction.None -> s.edit.description.ifBlank { "Figurinha" }
    }
    Box(modifier.padding(horizontal = 12.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().semantics { contentDescription = spoken }.gestures(s, panel, action) { trace = it }) {
                paper(background, checks)
                val image = s.preview ?: return@Canvas
                val unit = size.width / 512f
                val scale = unit * s.zoom
                val origin = (pivot + s.pan) * unit - pivot * scale
                frame(image, origin, scale)
                if (s.original) return@Canvas
                val layers = if (s.tool != Tool.Cut && s.edit.animateLayers && (caption != null || trace != null))
                    Art.pose(s.edit.motion, s.visualTime) else Art.still
                fun screen(point: Offset) = origin + layers.project(point) * scale
                val dash = Line(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))
                if (caption != null && bounds != null) {
                    // A rotated caption in a squashed frame is a parallelogram.
                    val center = Offset(caption.x, caption.y)
                    val x = Offset(bounds.width / 2, 0f).turn(caption.rotation)
                    val y = Offset(0f, bounds.height / 2).turn(caption.rotation)
                    val box = Path().apply {
                        val start = screen(center - x - y)
                        moveTo(start.x, start.y)
                        screen(center + x - y).let { lineTo(it.x, it.y) }
                        screen(center + x + y).let { lineTo(it.x, it.y) }
                        screen(center - x + y).let { lineTo(it.x, it.y) }
                        close()
                    }
                    drawPath(box, Color.Black.copy(.5f), style = Line(2.dp.toPx()))
                    drawPath(box, Color.White, style = dash)
                }
                if (action == CanvasAction.Hint) {
                    val mask = s.edit.mask
                    for (point in mask.hints) {
                        val keep = point.keep xor mask.inverted
                        hint(origin + Offset(point.x, point.y) * scale, if (keep) add else remove,
                            if (keep) colors.primary else colors.tertiary, if (keep) colors.onPrimary else colors.onTertiary)
                    }
                    panel.cursor?.let { hint(origin + it * scale, if (panel.keep) add else remove,
                        colors.inverseSurface, colors.inverseOnSurface, true) }
                }
                if (action == CanvasAction.Paint) trace?.let { stroke ->
                    if (stroke.lasso) {
                        val path = Path().apply {
                            stroke.points.forEachIndexed { i, pt ->
                                val p = screen(Offset(pt.x, pt.y))
                                if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
                            }
                            close()
                        }
                        drawPath(path, colors.primary.copy(.24f))
                        drawPath(path, Color.Black.copy(.6f), style = Line(2.dp.toPx()))
                        drawPath(path, Color.White, style = dash)
                    }
                    loupe(image, stroke, layers, origin, scale, background, checks)
                }
            }
            when {
                s.problem != null -> Column(Modifier.background(colors.surface).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(s.problem.orEmpty(), color = colors.error)
                    TextButton(onClick = { s.preview = null; s.problem = null; s.retry++ }) { Text("Tentar de novo") }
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