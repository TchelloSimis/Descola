package com.tchello.descola

import android.graphics.Bitmap
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.random.Random

private const val SIDE = 512
private const val BLOCK = 16

// Um único par de buffers para a sequência toda. Chamadas simultâneas nunca
// dividem os pixels, nem mantêm uma cópia por thread depois da renderização.
private class BlockPixels {
    val current = IntArray(SIDE * SIDE)
    val past = IntArray(SIDE * SIDE)
}

private val spare = AtomicReference<BlockPixels?>()

/** Corrompe a predição temporal sem deslocar a máscara do quadro atual. */
internal fun datamosh(bitmap: Bitmap, previous: Bitmap, intensity: Int, timeMs: Int, seed: Int) {
    val strength = intensity.coerceIn(0, 100)
    if (strength == 0 || bitmap === previous) return
    val pixels = spare.getAndSet(null) ?: BlockPixels()
    try {
        bitmap.getPixels(pixels.current, 0, SIDE, 0, 0, SIDE, SIDE)
        previous.getPixels(pixels.past, 0, SIDE, 0, 0, SIDE, SIDE)
        if (replaceBlocks(pixels.current, pixels.past, strength, timeMs, seed)) {
            bitmap.setPixels(pixels.current, 0, SIDE, 0, 0, SIDE, SIDE)
        }
    } finally {
        pixels.current.fill(0)
        pixels.past.fill(0)
        spare.compareAndSet(null, pixels)
    }
}

private fun replaceBlocks(current: IntArray, past: IntArray, strength: Int, timeMs: Int, seed: Int): Boolean {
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
    return changed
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
        // O centro e os limites são múltiplos do passo. Recorte a grade uma
        // vez, mantendo a ordem de desempate de cima para baixo e da esquerda para a direita.
        val left = maxOf(0, centerX - radius)
        val right = minOf(SIDE - BLOCK, centerX + radius)
        val bottom = minOf(SIDE - BLOCK, centerY + radius)
        val center = best
        var sy = maxOf(0, centerY - radius)
        while (sy <= bottom) {
            var sx = left
            while (sx <= right) {
                val candidate = sy * SIDE + sx
                sx += step
                if (candidate == center) continue
                val score = blockError(current, past, origin, candidate, error)
                if (score < error) {
                    if (score == 0) return candidate
                    best = candidate
                    error = score
                }
            }
            sy += step
        }
        step /= 2
    }
    return best
}

// Mesmas 4 × 4 amostras em todos os candidatos, incluindo o contorno do recorte.
private val offsets = IntArray(16) { (2 + it / 4 * 4) * SIDE + 2 + it % 4 * 4 }

private fun blockError(current: IntArray, past: IntArray, origin: Int, candidate: Int, limit: Int): Int {
    var error = 0
    for (offset in offsets) {
        val a = current[origin + offset]
        val b = past[candidate + offset]
        if (a == b) continue
        error += abs((a ushr 24) - (b ushr 24)) * 3 +
            abs((a ushr 16 and 255) - (b ushr 16 and 255)) +
            abs((a ushr 8 and 255) - (b ushr 8 and 255)) + abs((a and 255) - (b and 255))
        if (error >= limit) return error
    }
    return error
}
