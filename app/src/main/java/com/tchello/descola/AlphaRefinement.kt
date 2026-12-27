package com.tchello.descola

import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.roundToInt

// Path costs in quarter pixels. Even a perfectly flat region has finite reach.
private const val RADIUS = 64
private const val LIMIT = 4 * RADIUS

/** Refine only the working matte. Source transparency is a barrier, not an opacity multiplier. */
internal fun refineAlpha(raw: Bitmap, matte: Bitmap, hints: List<AlphaHint>) {
    val area = Rect()
    val seeds = mutableMapOf<Point, Boolean>()
    for (hint in hints.takeLast(MAX_HINTS)) {
        if (hint.x !in 0f..matte.width.toFloat() || hint.y !in 0f..matte.height.toFloat()) continue
        val x = minOf(hint.x.toInt(), matte.width - 1)
        val y = minOf(hint.y.toInt(), matte.height - 1)
        seeds[Point(x, y)] = hint.keep // The last tap on the same pixel wins.
        area.union(x - RADIUS, y - RADIUS, x + RADIUS + 1, y + RADIUS + 1)
    }
    if (!area.intersect(0, 0, matte.width, matte.height)) return

    // A transparent guard row/column on all sides also stops paths at the canvas edge.
    val stride = area.width() + 2
    val start = stride + 1
    val colors = IntArray(stride * (area.height() + 2))
    val pixels = IntArray(colors.size)
    val guide = if (raw.width == matte.width && raw.height == matte.height) raw
        else Bitmap.createScaledBitmap(raw, matte.width, matte.height, true)
    try {
        guide.getPixels(colors, start, stride, area.left, area.top, area.width(), area.height())
    } finally {
        if (guide !== raw) guide.recycle()
    }
    matte.getPixels(pixels, start, stride, area.left, area.top, area.width(), area.height())
    val keep = IntArray(colors.size) { LIMIT }
    val drop = IntArray(colors.size) { LIMIT }
    for ((p, foreground) in seeds) {
        val i = start + (p.y - area.top) * stride + p.x - area.left
        if (colors[i] ushr 24 == 0) continue
        if (foreground) keep[i] = 0 else drop[i] = 0
    }
    propagate(keep, colors, pixels, stride)
    propagate(drop, colors, pixels, stride)
    for (i in pixels.indices) {
        if (keep[i] == LIMIT && drop[i] == LIMIT) continue
        // Mix both labels with the original soft alpha as a unit-weight prior.
        val alpha = when {
            keep[i] == 0 -> 255
            drop[i] == 0 -> 0
            else -> {
                val fg = weight(keep[i])
                val bg = weight(drop[i])
                ((255f * fg + (pixels[i] ushr 24)) / (1f + fg + bg)).roundToInt()
            }
        }
        pixels[i] = (alpha shl 24) or 0x00ffffff
    }
    matte.setPixels(pixels, start, stride, area.left, area.top, area.width(), area.height())
}

private fun weight(cost: Int): Float {
    val ratio = (LIMIT - cost).toFloat() / cost
    return ratio * ratio
}

/** Multi-source shortest paths. Bounded integer costs allow buckets instead of a heap
 * of per-pixel objects. Only a connected route of similar colours carries a hint. */
private fun propagate(distance: IntArray, colors: IntArray, matte: IntArray, stride: Int) {
    if (0 !in distance) return
    val buckets = Array(LIMIT) { IntArray(8) }
    val sizes = IntArray(LIMIT)
    fun enqueue(i: Int, cost: Int) {
        val n = sizes[cost]++
        if (n == buckets[cost].size) buckets[cost] = buckets[cost].copyOf(n * 2)
        buckets[cost][n] = i
        distance[i] = cost
    }
    for (i in distance.indices) if (distance[i] == 0) enqueue(i, 0)
    val steps = intArrayOf(-1, 1, -stride, stride, -stride - 1, -stride + 1, stride - 1, stride + 1)
    for (cost in buckets.indices) {
        for (n in 0 until sizes[cost]) {
            val i = buckets[cost][n]
            if (distance[i] != cost) continue // A cheaper path superseded this one.
            val from = colors[i]
            for (k in steps.indices) {
                val j = i + steps[k]
                val travel = cost + if (k < 4) 4 else 6
                if (travel >= distance[j]) continue
                val to = colors[j]
                if (to ushr 24 == 0) continue
                val r = (from shr 16 and 255) - (to shr 16 and 255)
                val g = (from shr 8 and 255) - (to shr 8 and 255)
                val b = (from and 255) - (to and 255)
                // Penalize sharp colour transitions more than texture; a predicted
                // contour adds resistance but can still be corrected across it.
                val edge = (r * r + g * g + b * b) / 96 + abs((matte[i] ushr 24) - (matte[j] ushr 24)) / 8
                val next = travel + edge
                if (next < distance[j]) enqueue(j, next)
            }
        }
    }
}