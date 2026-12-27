package com.tchello.descola

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.random.Random

private const val SIDE = 512
private const val BLOCK = 16

/** Corrompe a predição temporal sem deslocar a máscara do quadro atual. */
internal fun datamosh(bitmap: Bitmap, previous: Bitmap, intensity: Int, timeMs: Int, seed: Int) {
    val strength = intensity.coerceIn(0, 100)
    if (strength == 0 || bitmap === previous) return
    val current = IntArray(SIDE * SIDE)
    val past = IntArray(SIDE * SIDE)
    bitmap.getPixels(current, 0, SIDE, 0, 0, SIDE, SIDE)
    previous.getPixels(past, 0, SIDE, 0, 0, SIDE, SIDE)

    // Rajadas horizontais persistem por alguns quadros, inclusive ao voltar na linha do tempo.
    val random = Random(seed xor (timeMs / 180 * 7919))
    var changed = false
    for (y in BLOCK until SIDE - BLOCK step BLOCK) {
        for (start in BLOCK until SIDE - BLOCK step 3 * BLOCK) {
            if (random.nextInt(1000) >= strength * 9) continue
            val gain = if (random.nextBoolean()) 2 + strength / 25 else -1 - strength / 33
            val repeat = random.nextBoolean()
            val slip = if (random.nextBoolean()) BLOCK else -BLOCK
            for (x in start until start + 3 * BLOCK step BLOCK) {
                val origin = y * SIDE + x
                val match = matchBlock(current, past, x, y)
                if (match < 0) continue
                val dx = match % SIDE - x
                val dy = match / SIDE - y
                // Exagera ou inverte o vetor; em cortes, troca o bloco de referência.
                val offset = when {
                    dx == 0 && dy == 0 -> slip
                    repeat -> start - x
                    else -> 0
                }
                val sx = (x + gain * dx + offset).coerceIn(0, SIDE - BLOCK)
                val sy = (y + gain * dy).coerceIn(0, SIDE - BLOCK)
                val delta = sy * SIDE + sx - origin
                for (row in 0 until BLOCK) {
                    val line = origin + row * SIDE
                    for (i in line until line + BLOCK) {
                        val alpha = current[i] and 0xff000000.toInt()
                        if (alpha == 0) continue
                        val source = past[i + delta]
                        val color = if (source ushr 24 >= 16) source else past[i]
                        if (color ushr 24 < 16) continue
                        current[i] = alpha or (color and 0xffffff)
                        changed = true
                    }
                }
            }
        }
    }
    if (changed) bitmap.setPixels(current, 0, SIDE, 0, 0, SIDE, SIDE)
}

// Busca em grade de 4 px e refina até 1 px. Cada bloco atual só é lido antes da sua escrita.
private fun matchBlock(current: IntArray, past: IntArray, x: Int, y: Int): Int {
    val origin = y * SIDE + x
    var best = origin
    var error = blockError(current, past, origin, origin, Int.MAX_VALUE)
    if (error == 0) return -1
    var step = 4
    while (step > 0) {
        val centerX = best % SIDE
        val centerY = best / SIDE
        val radius = if (step == 4) BLOCK else step
        for (sy in centerY - radius..centerY + radius step step) {
            if (sy !in 0..SIDE - BLOCK) continue
            for (sx in centerX - radius..centerX + radius step step) {
                if (sx !in 0..SIDE - BLOCK || (sx == centerX && sy == centerY)) continue
                val candidate = sy * SIDE + sx
                val score = blockError(current, past, origin, candidate, error)
                if (score < error) {
                    if (score == 0) return candidate
                    best = candidate
                    error = score
                }
            }
        }
        step /= 2
    }
    return best
}

// Soma das diferenças absolutas em 4 × 4 amostras, incluindo o contorno do recorte.
private fun blockError(current: IntArray, past: IntArray, origin: Int, candidate: Int, limit: Int): Int {
    var error = 0
    for (y in 2 until BLOCK step 4) {
        for (x in 2 until BLOCK step 4) {
            val offset = y * SIDE + x
            val a = current[origin + offset]
            val b = past[candidate + offset]
            error += abs((a ushr 24) - (b ushr 24)) * 3 +
                abs((a ushr 16 and 255) - (b ushr 16 and 255)) +
                abs((a ushr 8 and 255) - (b ushr 8 and 255)) + abs((a and 255) - (b and 255))
            if (error >= limit) return error
        }
    }
    return error
}
