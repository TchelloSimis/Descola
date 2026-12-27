package com.tchello.descola

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Software pixels throughout. No frame, input bitmap or drawing state survives a call. */
object Art {
    private const val SIDE = 512
    private const val CENTER = 256f
    private const val MARGIN = 8f
    private fun frame() = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)

    private fun Mask.active(autoMask: Bitmap?) = inverted || strokes.isNotEmpty() || (auto && autoMask != null)

    /** Build the matte in source space, then multiply by the *original* alpha exactly once. */
    fun mask(raw: Bitmap, mask: Mask, autoMask: Bitmap?, previewPercent: Int = 0): Bitmap {
        val result = frame()
        val canvas = Canvas(result)
        val bounds = Rect(0, 0, SIDE, SIDE)
        if (!mask.active(autoMask)) {
            canvas.drawBitmap(raw, null, bounds, null)
            return result
        }
        if (mask.auto && autoMask != null) {
            val t = mask.threshold.coerceIn(.01f, .99f)
            val p = Paint(Paint.FILTER_BITMAP_FLAG)
            // Move the midpoint without losing pure black/white. At .5 the model's
            // fractional alpha (including hair and translucent edges) passes unchanged.
            if (t != .5f) {
                val gain = .5f / min(t, 1f - t)
                p.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply {
                    array[18] = gain
                    array[19] = 255f * (.5f - gain * t)
                })
            }
            canvas.drawBitmap(autoMask, null, bounds, p)
        } else {
            canvas.drawColor(Color.WHITE)
        }
        canvas.strokes(mask.strokes, matte = true)
        if (mask.softness > 0f) {
            val offset = IntArray(2)
            val blurred = result.extractAlpha(Paint().apply {
                maskFilter = BlurMaskFilter(mask.softness.coerceAtMost(12f), BlurMaskFilter.Blur.NORMAL)
            }, offset)
            try {
                result.eraseColor(Color.TRANSPARENT)
                canvas.drawBitmap(blurred, offset[0].toFloat(), offset[1].toFloat(), null)
            } finally {
                blurred.recycle()
            }
        }
        // Reveal a fraction of what's missing, before applying the source alpha.
        // A second copy of the source underneath would thicken translucent edges.
        if (previewPercent > 0) {
            val amount = (previewPercent.coerceAtMost(100) * 255 + 50) / 100
            canvas.drawColor(Color.argb(amount, 255, 255, 255),
                if (mask.inverted) BlendMode.DST_OUT else BlendMode.DST_OVER)
        }
        canvas.drawBitmap(raw, null, bounds, Paint().apply {
            blendMode = if (mask.inverted) BlendMode.SRC_OUT else BlendMode.SRC_IN
        })
        return result
    }

    fun fitCutout(bitmap: Bitmap): Transform {
        val alpha = bitmap.extractAlpha()
        val stride = alpha.rowBytes
        val bytes = ByteArray(alpha.byteCount)
        try {
            alpha.copyPixelsToBuffer(ByteBuffer.wrap(bytes))
        } finally {
            alpha.recycle()
        }
        var left = bitmap.width
        var top = bitmap.height
        var right = 0
        var bottom = 0
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                if ((bytes[y * stride + x].toInt() and 255) <= 16) continue
                left = min(left, x)
                top = min(top, y)
                right = max(right, x + 1)
                bottom = max(bottom, y + 1)
            }
        }
        val side = max(right - left, bottom - top)
        if (side <= 0) return Transform()
        val scale = (448f / side).coerceIn(.1f, 6f)
        return Transform(scale, (CENTER - (left + right) * .5f) * scale,
            (CENTER - (top + bottom) * .5f) * scale)
    }

    internal fun render(raw: Bitmap, edit: Edit, autoMask: Bitmap?, timeMs: Int = 0, outline: OutlineCache? = null): Bitmap {
        val look = edit.look
        val t = edit.transform
        val border = if (Color.alpha(look.outlineColor) == 0) 0f else look.outline.coerceIn(0f, 128f)
        val inset = MARGIN + ceil(border)
        val crop = shape(t.crop, max(24f, inset))
        val subject = frame()
        val source = if (edit.mask.active(autoMask)) mask(raw, edit.mask, autoMask) else raw
        try {
            Canvas(subject).apply {
                val saved = save()
                clipRect(inset, inset, SIDE - inset, SIDE - inset)
                translate(CENTER, CENTER)
                motion(edit.motion, timeMs)
                translate(t.dx, t.dy)
                rotate(t.rotation)
                val zoom = t.scale.coerceIn(.1f, 6f)
                scale(if (t.flipX) -zoom else zoom, if (t.flipY) -zoom else zoom)
                drawBitmap(source, null, Rect(-256, -256, 256, 256), look.imagePaint())
                restoreToCount(saved)
                // An antialiased cut in canvas space: moving the photo pans inside the frame.
                if (crop != null) {
                    val outside = Path(crop).apply { fillType = Path.FillType.INVERSE_EVEN_ODD }
                    drawPath(outside, Paint(Paint.ANTI_ALIAS_FLAG).apply { blendMode = BlendMode.CLEAR })
                }
            }
        } finally {
            if (source !== raw) source.recycle()
        }
        addOutline(subject, border, look.outlineColor, outline)
        val result = if (Color.alpha(look.background) == 0 && look.shadow <= 0f) subject else {
            val composite = frame()
            try {
                Canvas(composite).apply {
                    margin()
                    if (Color.alpha(look.background) != 0) {
                        drawPath(crop ?: checkNotNull(shape("round", 16f)),
                            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = look.background })
                    }
                    val shadow = look.shadow.coerceIn(0f, 128f)
                    drawBitmap(subject, 0f, 0f, Paint().apply {
                        if (shadow > 0f) setShadowLayer(shadow, 0f, shadow * .46f, 0x780e0a19)
                    })
                }
            } finally {
                subject.recycle()
            }
            composite
        }
        Canvas(result).apply {
            margin()
            if (edit.animateLayers) {
                translate(CENTER, CENTER)
                motion(edit.motion, timeMs)
                translate(-CENTER, -CENTER)
            }
            if (edit.ink.isNotEmpty()) {
                // An ink eraser must never punch through the photo or its backdrop.
                val layer = if (edit.ink.any { it.erase }) saveLayer(null, null) else save()
                strokes(edit.ink, matte = false)
                restoreToCount(layer)
            }
            for (text in edit.texts) caption(text)
        }
        return result
    }

    private fun Canvas.margin() { clipRect(MARGIN, MARGIN, SIDE - MARGIN, SIDE - MARGIN) }

    private fun shape(kind: String, inset: Float): Path? {
        val r = CENTER - inset
        val end = SIDE - inset
        return Path().apply {
            when (kind) {
                "circle" -> addCircle(CENTER, CENTER, r, Path.Direction.CW)
                "square" -> addRect(inset, inset, end, end, Path.Direction.CW)
                "round" -> addRoundRect(inset, inset, end, end, r * .27f, r * .27f, Path.Direction.CW)
                "heart" -> {
                    moveTo(CENTER, CENTER + .94f * r)
                    cubicTo(CENTER - .19f * r, CENTER + .76f * r, inset, CENTER + .26f * r, inset, CENTER - .33f * r)
                    cubicTo(inset, CENTER - .99f * r, CENTER - .33f * r, CENTER - 1.08f * r, CENTER, CENTER - .65f * r)
                    cubicTo(CENTER + .33f * r, CENTER - 1.08f * r, end, CENTER - .99f * r, end, CENTER - .33f * r)
                    cubicTo(end, CENTER + .26f * r, CENTER + .19f * r, CENTER + .76f * r, CENTER, CENTER + .94f * r)
                    close()
                }
                else -> return null
            }
        }
    }

    private fun Look.imagePaint(): Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        if (brightness != 0f || contrast != 1f || saturation != 1f || warmth != 0f) {
            val c = contrast.coerceIn(0f, 2f)
            val w = warmth.coerceIn(-1f, 1f) * 42f
            val offset = 127.5f * (1f - c) + brightness.coerceIn(-1f, 1f) * 160f
            val matrix = ColorMatrix().apply { setSaturation(saturation.coerceIn(0f, 2f)) }
            matrix.postConcat(ColorMatrix(floatArrayOf(
                c, 0f, 0f, 0f, offset + w,
                0f, c, 0f, 0f, offset + .12f * w,
                0f, 0f, c, 0f, offset - w,
                0f, 0f, 0f, 1f, 0f
            )))
            colorFilter = ColorMatrixColorFilter(matrix)
        }
    }

    // One periodic pose around the fitted composition, not the original photo's center.
    // The frame, captions and ink stay registered in final canvas coordinates.
    private fun Canvas.motion(m: Motion, timeMs: Int) {
        val k = m.intensity.coerceIn(0f, 2f)
        if (m.effect == "none" || k == 0f) return
        val duration = m.durationMs.coerceIn(100, 10_000)
        val phase = Math.floorMod(timeMs, duration).toFloat() / duration
        val a = phase * (2 * Math.PI).toFloat()
        val wave = sin(a)
        val beat = .5f - .5f * cos(a)
        when (m.effect) {
            "pulse" -> {
                val s = 1f - .15f * k * beat * beat
                scale(s, s)
            }
            "swing" -> {
                val s = 1f - .09f * k * wave * wave
                rotate(12f * k * wave)
                scale(s, s)
            }
            "jump" -> {
                // Anticipate and land with a compression about the feet, then lift.
                val lift = ((beat - .24f) / .76f).coerceAtLeast(0f)
                val prep = (beat / .24f).coerceAtMost(1f)
                val squash = .4f * k * prep * (1f - prep)
                translate(0f, 220f * squash - 44f * k * lift)
                scale(1f - .19f * k * lift, 1f - .19f * k * lift - squash)
            }
            "spin" -> {
                // Make room for the diagonal once, not four pulses per revolution.
                // Strength changes the acceleration, never the number of turns.
                val angle = a - (.9f - .4f * k) * wave
                val ease = (beat * 8f).coerceAtMost(1f)
                val room = 1f - .293f * ease * (2f - ease)
                rotate(Math.toDegrees(angle.toDouble()).toFloat())
                scale(room, room)
            }
            "shake" -> {
                val force = k * beat
                translate(14f * force * sin(4f * a + .6f), 6f * force * sin(3f * a))
                rotate(4f * force * sin(3f * a - .5f))
                scale(1f - .08f * force, 1f - .08f * force)
            }
            "zoom" -> {
                val s = 1f + .32f * k * beat
                scale(s, s)
            }
        }
    }
}
