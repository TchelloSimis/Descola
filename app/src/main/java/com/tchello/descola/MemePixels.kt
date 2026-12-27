package com.tchello.descola

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

private const val PAD = 8
private const val W = 512 - 2 * PAD
private const val RGB = 0xffffff
private val Int.a get() = this ushr 24
private val Int.r get() = (this ushr 16) and 255
private val Int.g get() = (this ushr 8) and 255
private val Int.b get() = this and 255
private val Int.luma get() = (77 * r + 150 * g + 29 * b + 128) ushr 8
private fun Int.byte() = coerceIn(0, 255)
private fun Int.tint(red: Int, green: Int, blue: Int) =
    (this and RGB.inv()) or (red.byte() shl 16) or (green.byte() shl 8) or blue.byte()

// Ruído por coordenada: buscar um quadro fora de ordem não muda a textura.
private fun noise(index: Int): Int {
    val n = (index xor (index ushr 16)) * 0x45d9f3b
    return ((n xor (n ushr 16)) * 0x45d9f3b) ushr 24
}

internal fun memePixels(bitmap: Bitmap, key: String, intensity: Int, timeMs: Int, seed: Int) {
    val k = intensity.coerceIn(0, 100)
    if (k == 0) return
    val p = IntArray(W * W)
    bitmap.getPixels(p, 0, W, PAD, PAD, W, W)
    if (p.none { it.a != 0 }) {
        bitmap.eraseColor(0)
        return
    }
    when (key) {
        "fry" -> {
            develop(p, k, seed, fry = true)
            jpeg(p, 7 + (100 - k) * 85 / 100, W)
        }
        "jpeg" -> jpeg(p, 3 + 94 * (100 - k) * (100 - k) / 10000, W - 5 * maxOf(0, k - 40))
        "sort" -> sortPixels(p, k, seed)
        "vhs" -> tape(p, k, timeMs, seed)
        "melt" -> melt(p, k, seed)
        "dither" -> dither(p, k)
        "fisheye" -> fisheye(p, k)
        "xerox" -> develop(p, k, seed, fry = false)
        else -> error("Filtro desconhecido: $key")
    }
    bitmap.eraseColor(0)
    bitmap.setPixels(p, 0, W, PAD, PAD, W, W)
}

private class JpegBuffer : ByteArrayOutputStream(32 * 1024) {
    fun decode(): Bitmap = checkNotNull(BitmapFactory.decodeByteArray(buf, 0, count))
}

// Estenda a cor dos contornos sob a transparência. Separe só o alfa real:
// o byte alto de p passa a indicar a proximidade de uma cor visível.
private fun jpeg(p: IntArray, quality: Int, side: Int) {
    val alpha = ByteArray(p.size)
    for (y in 0 until W) {
        var left = 0
        for (x in 0 until W) {
            val i = y * W + x
            val c = p[i]
            alpha[i] = c.a.toByte()
            left = if (c.a != 0) c or RGB.inv() else {
                val above = if (y == 0) 0 else p[i - W]
                val near = if (left.a > above.a) left else above
                if (near.a > 1) near - (1 shl 24) else 0
            }
            p[i] = left
        }
    }
    // Guarde a linha de baixo com as distâncias para já deixar p opaco na volta.
    val below = IntArray(W)
    for (y in W - 1 downTo 0) {
        var right = 0
        for (x in W - 1 downTo 0) {
            val i = y * W + x
            val c = p[i]
            right = if (c.a == 255) c else {
                val near = if (right.a > below[x].a) right else below[x]
                if (near.a > c.a + 1) near - (1 shl 24) else c
            }
            below[x] = right
            p[i] = right or RGB.inv()
        }
    }
    val out = JpegBuffer()
    val full = Bitmap.createBitmap(p, W, W, Bitmap.Config.ARGB_8888)
    try {
        val input = if (side == W) full else Bitmap.createScaledBitmap(full, side, side, true)
        try {
            check(input.compress(Bitmap.CompressFormat.JPEG, quality, out)) { "Falha ao comprimir JPEG." }
        } finally { if (input !== full) input.recycle() }
    } finally { full.recycle() }
    val decoded = out.decode()
    try { decoded.getPixels(p, 0, side, 0, 0, side, side) } finally { decoded.recycle() }
    if (side == W) {
        for (i in p.indices) {
            val a = alpha[i].toInt()
            p[i] = if (a == 0) 0 else (a shl 24) or (p[i] and RGB)
        }
        return
    }
    // side < W: cada amostra fica em um índice <= ao destino. Amplie de trás
    // para a frente para não sobrescrever cores ainda necessárias.
    val sample = IntArray(W) { (2 * it + 1) * side / (2 * W) }
    for (y in W - 1 downTo 0) {
        val row = sample[y] * side
        for (x in W - 1 downTo 0) {
            val i = y * W + x
            val a = alpha[i].toInt()
            p[i] = if (a == 0) 0 else (a shl 24) or (p[row + sample[x]] and RGB)
        }
    }
}

private fun Int.orCenter(center: Int) = if (a == 0) center else this
private fun Int.orLight(center: Int) = if (this < 0) center else this

// A mesma máscara de nitidez alimenta duas curvas: cor estourada e tinta sobre papel.
private fun develop(p: IntArray, k: Int, seed: Int, fry: Boolean) {
    val radius = 1 + k / 30
    // Só as linhas dentro do raio precisam da luminância original. -1 indica
    // transparência; nesses pontos a vizinhança usa a luz do próprio centro.
    val rows = Array(2 * radius + 1) { IntArray(W) }
    var next = 0
    for (y in 0 until W) {
        val bottom = minOf(W - 1, y + radius)
        while (next <= bottom) {
            val row = rows[next % rows.size]
            for (x in 0 until W) {
                val c = p[next * W + x]
                row[x] = if (c.a == 0) -1 else c.luma
            }
            next++
        }
        val above = rows[maxOf(0, y - radius) % rows.size]
        val current = rows[y % rows.size]
        val below = rows[bottom % rows.size]
        val streak = noise(seed + y) - 128
        for (x in 0 until W) {
            val i = y * W + x
            val l = current[x]
            if (l < 0) continue
            val c = p[i]
            val avg = (above[x].orLight(l) + below[x].orLight(l) +
                current[maxOf(0, x - radius)].orLight(l) + current[minOf(W - 1, x + radius)].orLight(l)) / 4
            val edge = l - avg
            val grain = noise(seed xor i) - 128
            if (fry) {
                val burn = 2 * (l - 120) + 4 * edge + grain / 2
                p[i] = c.tint(c.r + k * (burn + 3 * (c.r - l) + 58) / 100,
                    c.g + k * (burn + 3 * (c.g - l) - 6) / 100,
                    c.b + k * (burn + 3 * (c.b - l) - 65) / 100)
            } else {
                val toner = noise(seed + (y / 3) * W + x / 3) - 128
                val exposure = l + k * (edge + grain / 4 + toner / 6 + streak / 14 - 12) / 100
                val ink = (exposure + (exposure - 128) * k * k / 900).byte()
                val paper = 12 + ink * 231 / 255 + (grain + streak / 2) * k / 1500
                p[i] = c.tint(paper + 3, paper, paper - 6)
            }
        }
    }
}

// Ordene só trechos contíguos. O alfa de cada posição, inclusive o de fios finos, não viaja.
private fun sortPixels(p: IntArray, k: Int, seed: Int) {
    val run = IntArray(W)
    val cutoff = (100 - k) * 3 / 4
    for (y in 0 until W) {
        val band = noise(seed + y / 5)
        val end = (y + 1) * W
        var i = y * W
        while (i < end) {
            while (i < end && p[i].a < 24) i++
            if (i == end) break
            val span = minOf(end - i, 4 + k * (128 + noise(seed xor i)) / 100)
            var n = 0
            while (n < span) {
                val c = p[i + n]
                if (c.a < 24) break
                val light = c.luma
                if (light !in cutoff..255 - cutoff) break
                run[n++] = ((light - 128) shl 24) or (c and RGB)
            }
            if (n > 1) {
                run.sort(0, n)
                for (j in 0 until n) {
                    val c = run[if (band < 128) j else n - 1 - j]
                    p[i + j] = (p[i + j] and RGB.inv()) or (c and RGB)
                }
            }
            // Se a sequência terminou antes do limite, já vimos o pixel que a interrompeu.
            i += if (n < span) n + 1 else n
        }
    }
}

private fun tape(p: IntArray, k: Int, timeMs: Int, seed: Int) {
    val row = IntArray(W)
    val frame = seed xor (timeMs / 40 * 7919)
    val tracking = (noise(seed) + timeMs / 7) % (W / 2)
    val bleed = 1 + k / 10
    for (y in 0 until W) {
        val start = y * W
        p.copyInto(row, 0, start, start + W)
        val dist = abs(Math.floorMod(y + W / 4 - tracking, W / 2) - W / 4)
        val tear = maxOf(0, 8 + k / 5 - dist)
        val jitter = noise(frame + y) - 128
        val wave = sin(y * .055 + timeMs * .006) * 3 + sin(y * .17 - timeMs * .003) * 1.5
        val shift = ((wave + jitter / 58.0 + tear * (1.3 + jitter / 100.0)) * k / 100).roundToInt()
        val dark = if (y % 3 == 0) k / 4 else 0
        val first = maxOf(0, shift)
        val end = minOf(W, W + shift)
        if (first > 0) p.fill(0, start, start + first)
        if (end < W) p.fill(0, start + end, start + W)
        var pair = -1
        var signal = 0
        for (x in first until end) {
            val sx = x - shift
            val c = row[sx]
            if (c.a == 0) {
                p[start + x] = 0
                continue
            }
            val left = row[maxOf(0, sx - bleed)].orCenter(c)
            val right = row[minOf(W - 1, sx + bleed)].orCenter(c)
            if (pair != x / 2) {
                pair = x / 2
                val snow = noise(frame xor (start + pair)) - 128
                signal = (snow * (5 + tear) / 32 + jitter / 16 + tear) * k / 100 - dark
            }
            p[start + x] = c.tint(c.r + (left.r - c.r) * k / 125 + signal,
                c.g + (left.g - c.g) * k / 500 + signal, c.b + (right.b - c.b) * k / 115 + signal)
        }
    }
}

// Interpolação com cobertura: não misture preto transparente nas bordas da figurinha.
private fun mix(c: Int, d: Int, fraction: Float): Int {
    if (c == d || fraction <= 0f) return c
    if (fraction >= 1f) return d
    val alpha = c.a + fraction * (d.a - c.a)
    if (alpha < .5f) return 0
    val f = if (c.a == d.a) fraction else fraction * d.a / alpha
    return (alpha.roundToInt() shl 24).tint((c.r + f * (d.r - c.r)).roundToInt(),
        (c.g + f * (d.g - c.g)).roundToInt(), (c.b + f * (d.b - c.b)).roundToInt())
}

private fun fisheye(p: IntArray, k: Int) {
    val src = p.copyOf()
    val center = (W - 1) * .5f
    for (y in 0 until W) for (x in 0 until W) {
        val dx = x - center
        val dy = y - center
        val falloff = 1f - (dx * dx + dy * dy) / (center * center)
        if (falloff <= 0f) continue
        val scale = 1f / (1f + .034f * k * falloff * falloff)
        val sx = center + dx * scale
        val sy = center + dy * scale
        val i = sy.toInt() * W + sx.toInt()
        val f = sx - sx.toInt()
        p[y * W + x] = mix(mix(src[i], src[i + 1], f), mix(src[i + W], src[i + W + 1], f), sy - sy.toInt())
    }
}

private fun melt(p: IntArray, k: Int, seed: Int) {
    val phase = noise(seed) * .025
    for (x in 0 until W) {
        var top = 0
        var bottom = W - 1
        while (top < W && p[top * W + x].a == 0) top++
        while (bottom > top && p[bottom * W + x].a == 0) bottom--
        if (bottom - top < 4) continue
        val flow = .5 + .28 * sin(x * .095 + phase) + .16 * sin(x * .29 - phase) + .06 * sin(x * .73)
        val drop = ((.06 + flow * flow) * k * 1.85).roundToInt()
        if (drop == 0) continue
        val start = top + ((bottom - top) * (.38 + .16 * sin(x * .04 + phase))).toInt()
        val neck = start + minOf(14, (bottom - start) / 2)
        val room = W - 1 - bottom
        val extra = drop * room / (room + drop)
        val tip = bottom + extra
        val bend = minOf(neck + drop, tip - maxOf(1, (bottom - neck) / 4))
        // De baixo para cima: a fonte ainda não foi alterada. Estique o gargalo,
        // comprimindo a cauda quando o pingo se aproxima da margem.
        for (y in tip downTo start + 1) {
            val sy = if (y <= bend) start + (y - start) * (neck - start).toFloat() / (bend - start)
                else neck + (y - bend) * (bottom - neck).toFloat() / (tip - bend)
            val i = sy.toInt() * W + x
            p[y * W + x] = if (sy.toInt() == bottom) p[i] else mix(p[i], p[i + W], sy - sy.toInt())
        }
    }
}

// Floyd–Steinberg em serpentina. A intensidade muda o passo da retícula e o
// contraste de entrada; mesmo nos meios-tons a saída só usa preto ou branco.
private fun dither(p: IntArray, k: Int) {
    val cell = 1 + k / 28
    val count = (W + cell - 1) / cell
    var current = IntArray(count + 2)
    var next = IntArray(current.size)
    for (y in 0 until W step cell) {
        val dir = if ((y / cell) % 2 == 0) 1 else -1
        val columns = if (dir == 1) 0 until count else count - 1 downTo 0
        val bottom = minOf(y + cell, W)
        for (column in columns) {
            val x = column * cell
            val right = minOf(x + cell, W)
            var sum = 0
            var coverage = 0
            for (v in y until bottom) for (u in x until right) {
                val c = p[v * W + u]
                sum += c.luma * c.a
                coverage += c.a
            }
            if (coverage == 0) continue
            val i = column + 1
            val l = sum / coverage
            val light = (l + (l - 128) * k / 160 + current[i] / 16).byte()
            val bit = if (light < 128) 0 else 255
            val error = (light - bit) * coverage / ((bottom - y) * (right - x) * 255)
            current[i + dir] += error * 7
            next[i - dir] += error * 3
            next[i] += error * 5
            next[i + dir] += error
            for (v in y until bottom) for (u in x until right) {
                val j = v * W + u
                if (p[j].a != 0) p[j] = p[j].tint(bit, bit, bit)
            }
        }
        val previous = current
        current = next
        next = previous
        next.fill(0)
    }
}