package com.tchello.descola

import kotlin.math.abs

/** Pull independent predictions into the current source frame. Never feed a stabilized
 * matte back into tracking: a seek or a change in playback direction has no history. */
internal class TemporalMatte {
    private companion object {
        const val SIDE = 512
        const val TILE = 16
        const val GRID = SIDE / TILE
        const val RANGE = 32
        const val CENTER_WEIGHT = 40 * TILE * TILE
    }

    class Frame(val pixels: IntArray, val alpha: ByteArray) {
        val luminance = ByteArray(SIDE * SIDE)
        val colors = IntArray(512)
        val columns = IntArray(SIDE)
        val rows = IntArray(SIDE)
        val tiles = IntArray(GRID * GRID)
        var visible = 0
            private set

        init {
            for (y in 0 until SIDE) for (x in 0 until SIDE) {
                val i = y * SIDE + x
                val c = pixels[i]
                if (c ushr 24 == 0) continue
                visible++
                val r = c shr 16 and 255
                val g = c shr 8 and 255
                val b = c and 255
                colors[(r shr 5) * 64 + (g shr 5) * 8 + (b shr 5)]++
                val l = (r + g * 2 + b) shr 2
                luminance[i] = l.toByte()
                val a = alpha[i].toInt() and 255
                val tile = (y / TILE) * GRID + x / TILE
                if (a > 2) tiles[tile] = tiles[tile] or 1
                if (a < 253) tiles[tile] = tiles[tile] or 2
                // Projections of foreground image detail seed the search even on thin
                // limbs or a moving subject against a much larger stationary background.
                if (x > 0) columns[x] += abs(l - (luminance[i - 1].toInt() and 255)) * a shr 8
                if (y > 0) rows[y] += abs(l - (luminance[i - SIDE].toInt() and 255)) * a shr 8
            }
        }
    }

    private val weights = IntArray(SIDE * SIDE)
    private val sums = IntArray(SIDE * SIDE)

    fun refine(target: Frame, before: Frame?, after: Frame?): ByteArray {
        weights.fill(0)
        sums.fill(0)
        if (before != null) align(target, before)
        if (after != null) align(target, after)
        return ByteArray(target.alpha.size) { i ->
            if (weights[i] == 0) return@ByteArray target.alpha[i]
            val total = CENTER_WEIGHT + weights[i]
            val current = (target.alpha[i].toInt() and 255) * CENTER_WEIGHT
            ((current + sums[i] + total / 2) / total).toByte()
        }
    }

    private fun shift(a: IntArray, b: IntArray): Int {
        var best = 0
        var score = 0
        for (d in -RANGE..RANGE) {
            var overlap = 0
            for (i in maxOf(0, -d) until minOf(SIDE, SIDE - d)) overlap += minOf(a[i], b[i + d])
            if (overlap > score || (overlap == score && abs(d) < abs(best))) {
                best = d
                score = overlap
            }
        }
        return best
    }

    private fun align(a: Frame, b: Frame) {
        // Ignore transparent letterboxing. Reject cuts by palette first, then require
        // enough locally supported matches even if the two shots share colors.
        var common = 0
        for (i in a.colors.indices) common += minOf(a.colors[i], b.colors[i])
        if (common * 2 < maxOf(a.visible, b.visible)) return
        val dx = shift(a.columns, b.columns)
        val dy = shift(a.rows, b.rows)
        val matches = ArrayList<Match>()
        var tested = 0
        for (tile in a.tiles.indices) {
            if (a.tiles[tile] != 3) continue // only tiles with an edge or fractional alpha
            tested++
            val x = tile % GRID * TILE
            val y = tile / GRID * TILE
            val match = Match(x, y, a.luminance, b.luminance, dx, dy)
            if (match.confidence > 0) matches.add(match)
        }
        if (matches.size * 2 < tested) return
        for (m in matches) vote(a, b, m)
    }

    /** Bounded full-resolution block search. Truncated SAD limits the influence of
     * outliers; the zero-displacement candidate keeps static background stationary. */
    private class Match(val x: Int, val y: Int, a: ByteArray, b: ByteArray, seedX: Int, seedY: Int) {
        var dx = 0
        var dy = 0
        private var best = Int.MAX_VALUE
        val confidence: Int

        init {
            consider(a, b, 0, 0)
            consider(a, b, seedX, seedY)
            var step = 8
            while (step > 0 && best > 0) {
                val u = dx
                consider(a, b, u - step, dy)
                consider(a, b, u + step, dy)
                val v = dy
                consider(a, b, dx, v - step)
                consider(a, b, dx, v + step)
                step /= 2
            }
            val error = best / (TILE * TILE)
            confidence = minOf(32, (24 - error) * 2)
        }

        private fun consider(a: ByteArray, b: ByteArray, u: Int, v: Int) {
            if (abs(u) > RANGE || abs(v) > RANGE || x + u !in 0..SIDE - TILE || y + v !in 0..SIDE - TILE) return
            val offset = v * SIDE + u
            var cost = 0
            for (row in y until y + TILE) {
                val start = row * SIDE + x
                for (i in start until start + TILE) {
                    val d = (a[i].toInt() and 255) - (b[i + offset].toInt() and 255)
                    cost += minOf(48, abs(d))
                }
                if (cost >= best) return
            }
            best = cost
            dx = u
            dy = v
        }
    }

    // Overlapping triangular windows avoid block seams. Test the warped pixel itself:
    // a good block match is not evidence for a newly occluded or revealed pixel.
    private fun vote(a: Frame, b: Frame, m: Match) {
        val cx = m.x + TILE / 2
        val cy = m.y + TILE / 2
        val left = maxOf(0, -m.dx, cx - TILE + 1)
        val right = minOf(SIDE, SIDE - m.dx, cx + TILE)
        val offset = m.dy * SIDE + m.dx
        for (y in maxOf(0, -m.dy, cy - TILE + 1) until minOf(SIDE, SIDE - m.dy, cy + TILE)) {
            val wy = TILE - abs(y - cy)
            for (x in left until right) {
                val i = y * SIDE + x
                val j = i + offset
                val p = a.pixels[i]
                val q = b.pixels[j]
                if (p ushr 24 == 0 || q ushr 24 == 0) continue
                val other = b.alpha[j].toInt() and 255
                val delta = abs((a.alpha[i].toInt() and 255) - other)
                val color = maxOf(abs((p shr 16 and 255) - (q shr 16 and 255)),
                    abs((p shr 8 and 255) - (q shr 8 and 255)), abs((p and 255) - (q and 255)))
                val difference = maxOf(color, abs((p ushr 24) - (q ushr 24)))
                val confidence = minOf(m.confidence, 42 - difference, (255 - delta) / 4)
                if (confidence <= 0) continue
                val w = confidence * wy * (TILE - abs(x - cx))
                weights[i] += w
                sums[i] += other * w
            }
        }
    }
}
