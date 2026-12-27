package com.tchello.descola

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A video usually changes colour without changing its silhouette. This cache is
 * scoped to one media reader and compares alpha bytes, not just image bounds. */
internal class OutlineCache {
    private var radius = -1f
    private var rowBytes = 0
    private var previous: ByteArray? = null
    private var expanded: ByteArray? = null

    @Synchronized
    fun outline(pixels: ByteArray, stride: Int, height: Int, edge: Float): ByteArray {
        if (radius == edge && rowBytes == stride && pixels.contentEquals(previous)) return checkNotNull(expanded)
        val result = pixels.copyOf()
        expand(result, stride, height, edge)
        previous = pixels
        expanded = result
        radius = edge
        rowBytes = stride
        return result
    }
}

internal fun addOutline(subject: Bitmap, radius: Float, color: Int, cache: OutlineCache?) {
    if (radius <= 0f || color ushr 24 == 0) return
    val mask = Bitmap.createBitmap(subject.width, subject.height, Bitmap.Config.ALPHA_8)
    try {
        Canvas(mask).drawBitmap(subject, 0f, 0f, null)
        val pixels = ByteArray(mask.byteCount)
        mask.copyPixelsToBuffer(ByteBuffer.wrap(pixels))
        val expanded = cache?.outline(pixels, mask.rowBytes, mask.height, radius)
            ?: pixels.also { expand(it, mask.rowBytes, mask.height, radius) }
        mask.copyPixelsFromBuffer(ByteBuffer.wrap(expanded))
        Canvas(subject).drawBitmap(mask, 0f, 0f, Paint().apply {
            this.color = color
            blendMode = BlendMode.DST_OVER
        })
    } finally {
        mask.recycle()
    }
}

/** A round offset from the actual foreground, holes included. Distances are squared, so
 *  the horizontal and vertical passes give a disk, not a box or a polygon of bitmap copies.
 *  Only project a seed until a nearer one takes over, and never farther than the stroke. */
private fun expand(alpha: ByteArray, w: Int, h: Int, radius: Float) {
    val range = ceil(radius).toInt()
    val far = (range + 1) * (range + 1)
    // A fractional edge pixel moves the outer edge by a fraction of a pixel. Reject
    // near-transparent segmentation noise rather than growing a circle around each speck.
    val cost = IntArray(256) { a ->
        val loss = ((240 - a) / 208f).coerceIn(0f, 1f)
        if (a <= 32) far else (loss * (2f * radius + loss)).roundToInt()
    }
    val coverage = IntArray(far + 1) { d ->
        ((radius + 1f - sqrt(d.toFloat())) * 255f).roundToInt().coerceIn(0, 255)
    }
    // At the maximum radius (128 px), even the sentinel 129² fits in a Short.
    val horizontal = ShortArray(alpha.size)
    val repeated = BooleanArray(h)
    for (y in 0 until h) {
        val start = y * w
        val end = start + w
        // Rectangular subjects and empty margins often repeat entire alpha rows.
        if (y > 0) {
            var x = start
            while (x < end && alpha[x] == alpha[x - w]) x++
            if (x == end) {
                repeated[y] = true
                horizontal.copyInto(horizontal, start, start - w, start)
                continue
            }
        }
        for (i in start until end) horizontal[i] = cost[alpha[i].toInt() and 255].toShort()
        for (i in start until end) {
            val seed = cost[alpha[i].toInt() and 255]
            if (seed == far) continue
            var step = 1
            while (i - step >= start) {
                val d = seed + step * step
                if (d >= horizontal[i - step]) break
                horizontal[i - step] = d.toShort()
                step++
            }
            step = 1
            while (i + step < end) {
                val d = seed + step * step
                if (d >= cost[alpha[i + step].toInt() and 255]) break
                if (d < horizontal[i + step]) horizontal[i + step] = d.toShort()
                step++
            }
        }
    }
    for (y in 0 until h) {
        val start = y * w
        if (repeated[y]) alpha.copyInto(alpha, start, start - w, start)
        else for (i in start until start + w) alpha[i] = coverage[horizontal[i].toInt()].toByte()
    }
    val directions = intArrayOf(-w, w)
    for (y in 0 until h) for (direction in directions) {
        // An identical adjacent row always wins at step 1. Still allow other
        // rows to project through this one: horizontal remains unchanged.
        if (direction < 0 && (y == 0 || repeated[y])) continue
        if (direction > 0 && (y == h - 1 || repeated[y + 1])) continue
        val start = y * w
        for (i in start until start + w) {
            val seed = horizontal[i].toInt()
            if (seed == far) continue
            var j = i + direction
            var step = 1
            while (j in alpha.indices) {
                val d = seed + step * step
                if (d >= horizontal[j]) break
                val opacity = coverage[d]
                if (opacity > (alpha[j].toInt() and 255)) alpha[j] = opacity.toByte()
                j += direction
                step++
            }
        }
    }
}