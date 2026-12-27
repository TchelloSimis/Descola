package com.tchello.descola

import android.graphics.BlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.ceil
import kotlin.math.min

internal fun Canvas.strokes(strokes: List<Stroke>, matte: Boolean) {
    if (strokes.isEmpty()) return
    val path = Path()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    for (stroke in strokes) {
        val pts = stroke.points
        val first = pts.firstOrNull() ?: continue
        if (stroke.lasso && pts.size < 3) continue
        val diameter = stroke.size.coerceIn(.1f, 1024f)
        val feather = (1f - stroke.hardness.coerceIn(0f, 1f)) * min(diameter * .32f, 48f)
        paint.color = if (matte || stroke.erase) Color.WHITE else stroke.color
        paint.blendMode = if (stroke.erase) BlendMode.DST_OUT else BlendMode.SRC_OVER
        paint.maskFilter = if (feather > .01f) BlurMaskFilter(feather, BlurMaskFilter.Blur.NORMAL) else null
        paint.strokeWidth = diameter - feather
        paint.style = if (stroke.lasso || pts.size == 1) Paint.Style.FILL else Paint.Style.STROKE
        if (pts.size == 1) {
            drawCircle(first.x, first.y, paint.strokeWidth * .5f, paint)
            continue
        }
        path.rewind()
        path.moveTo(first.x, first.y)
        if (stroke.lasso) {
            path.fillType = Path.FillType.EVEN_ODD
            for (i in 1 until pts.size) path.lineTo(pts[i].x, pts[i].y)
            path.close()
        } else {
            // Midpoint quadratics remove sampling corners without losing either endpoint.
            for (i in 1 until pts.lastIndex) {
                val a = pts[i]
                val b = pts[i + 1]
                path.quadTo(a.x, a.y, (a.x + b.x) * .5f, (a.y + b.y) * .5f)
            }
            path.lineTo(pts.last().x, pts.last().y)
        }
        drawPath(path, paint)
    }
}

internal fun Caption.face(): Typeface = Typeface.create(font, when {
    bold && italic -> Typeface.BOLD_ITALIC
    bold -> Typeface.BOLD
    italic -> Typeface.ITALIC
    else -> Typeface.NORMAL
})

/** Shape whole runs, including ZWJ emoji, with Android's fallback fonts. Draw every
 *  outline before any fill so adjacent lines and tight glyph pairs never cut each other. */
internal fun Canvas.caption(c: Caption) {
    if (c.text.isBlank()) return
    val edge = if (Color.alpha(c.edge) == 0) 0f else c.edgeWidth.coerceIn(0f, 128f)
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = c.face()
        textSize = c.size.coerceIn(1f, 1024f)
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        strokeWidth = edge * 2f
    }
    val pad = 7f + edge
    val width = (496f - 2f * pad).toInt()
    val layout = StaticLayout.Builder.obtain(c.text, 0, c.text.length, paint, width)
        .setAlignment(Layout.Alignment.ALIGN_CENTER)
        .setIncludePad(false)
        .setUseLineSpacingFromFallbacks(true)
        .setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED)
        .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
        .build()
    var widest = 0f
    for (line in 0 until layout.lineCount) widest = maxOf(widest, layout.getLineMax(line))
    val halfWidth = ceil(widest * .5f) + pad
    val halfHeight = layout.height * .5f + pad
    val fit = min(1f, 248f / maxOf(halfWidth, halfHeight))
    val saved = save()
    translate(c.x, c.y)
    rotate(c.rotation)
    scale(fit, fit)
    if (Color.alpha(c.fill) != 0) {
        val corner = min(halfHeight, paint.textSize * .32f + edge)
        drawRoundRect(-halfWidth, -halfHeight, halfWidth, halfHeight, corner, corner,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.fill })
    }
    translate(-width * .5f, -layout.height * .5f)
    if (edge > 0f) {
        paint.color = c.edge
        paint.style = Paint.Style.FILL_AND_STROKE
        layout.draw(this)
    }
    paint.color = c.color
    paint.style = Paint.Style.FILL
    layout.draw(this)
    restoreToCount(saved)
}
