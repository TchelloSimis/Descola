package com.tchello.descola

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

private const val ENCODE_ERROR = "Não foi possível gerar o WebP. Tente outra imagem ou outro trecho."
private const val SIZE_ERROR = "A figurinha excede o limite do WhatsApp. Encurte o trecho ou simplifique o recorte e os efeitos."

object Webp {
    private const val STATIC_LIMIT = 100_000
    private const val ANIMATION_LIMIT = 500_000
    private const val BUDGET = ANIMATION_LIMIT - 44
    private data class Packet(val left: Int, val top: Int, val width: Int, val height: Int, val data: ByteArray) {
        val size get() = 24 + data.size
        fun same(other: Packet) = left == other.left && top == other.top && width == other.width &&
            height == other.height && data.contentEquals(other.data)
    }
    private class Level(val quality: Int, val detail: Int = 512, val alpha: Int = 100)
    private val levels = arrayOf(Level(82), Level(65), Level(48), Level(32), Level(21), Level(14),
        Level(9), Level(6), Level(4, 512, 95), Level(3, 512, 90), Level(2, 512, 85),
        Level(1, 400, 75), Level(0, 300, 65), Level(0, 192, 50), Level(0, 112, 35))

    init { System.loadLibrary("sticker") }
    private external fun encodePatch(bitmap: Bitmap, quality: Int, detail: Int, alphaQuality: Int): ByteArray?

    fun encode(out: File, animated: Boolean, motion: Motion, frame: (Int, Int) -> Bitmap, progress: (Float) -> Unit = {}) {
        progress(0f)
        val cores = Runtime.getRuntime().availableProcessors()
        val parallelism = if (animated) cores.coerceIn(1, 4) else 1
        val workers = Executors.newFixedThreadPool(parallelism)
        val bytes = try {
            if (animated) animation(motion, frame, progress, workers, parallelism)
            else still(frame(0, 1), progress, if (cores > 1) workers else null)
        } finally { workers.shutdown() }
        val tmp = File.createTempFile("sticker-", ".part", out.absoluteFile.parentFile)
        try {
            tmp.writeBytes(bytes)
            require(tmp.renameTo(out)) { "Não foi possível salvar a figurinha. Confira o espaço disponível." }
        } finally { tmp.delete() }
        progress(1f)
    }

    // A submitted task owns its bitmap, even if export stops with work queued.
    private fun <T> ExecutorService.submitFrame(bitmap: Bitmap, block: (Bitmap) -> T): Future<T> = try {
        submit<T> {
            try {
                if (isShutdown) throw CancellationException()
                block(bitmap)
            } finally { bitmap.recycle() }
        }
    } catch (e: Throwable) { bitmap.recycle(); throw e }

    private fun <T> Future<T>.result(): T = try { get() }
    catch (e: ExecutionException) { throw e.cause ?: e }

    // One byte over the limit is sufficient to reject a result. In particular,
    // don't grow and copy a full lossless stream that will never be published.
    private class StillBuffer : ByteArrayOutputStream(STATIC_LIMIT + 1) {
        override fun write(data: ByteArray, offset: Int, length: Int) {
            super.write(data, offset, minOf(length, STATIC_LIMIT + 1 - size()))
        }
        override fun write(value: Int) { if (size() <= STATIC_LIMIT) super.write(value) }
    }

    private fun StillBuffer.compressed(bitmap: Bitmap, q: Int, detail: Int = 512): ByteArray? {
        reset()
        val format = if (q < 0) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
        val input = if (detail == 512) bitmap else {
            val small = Bitmap.createScaledBitmap(bitmap, detail, detail, true)
            try { Bitmap.createScaledBitmap(small, 512, 512, true) } finally { small.recycle() }
        }
        try { require(input.compress(format, if (q < 0) 60 else q, this)) { ENCODE_ERROR } }
        finally { if (input !== bitmap) input.recycle() }
        return if (size() <= STATIC_LIMIT) toByteArray() else null
    }

    private fun still(bitmap: Bitmap, progress: (Float) -> Unit, worker: ExecutorService?): ByteArray {
        try {
            require(bitmap.width == 512 && bitmap.height == 512) { ENCODE_ERROR }
            // Overlap just the first photo fallback with the lossless attempt.
            // Each encoder owns its pixels and lossless still wins whenever it fits.
            val levels = intArrayOf(-1, 94, 83, 69, 48, 34, 24)
            val photo = if (worker != null && bitmap.config == Bitmap.Config.ARGB_8888) {
                bitmap.copy(Bitmap.Config.ARGB_8888, false)?.let { copy ->
                    if (copy.colorSpace == bitmap.colorSpace && copy.sameAs(bitmap)) {
                        worker.submitFrame(copy) { StillBuffer().compressed(it, levels[1]) }
                    } else { copy.recycle(); null }
                }
            } else null
            val out = StillBuffer()
            for ((i, q) in levels.withIndex()) {
                val bytes = if (i == 1 && photo != null) photo.result()
                    else out.compressed(bitmap, q, if (i == levels.lastIndex) 256 else 512)
                if (bytes != null) return bytes
                progress((i + 1f) / (levels.size + 1))
            }
            throw IllegalArgumentException(SIZE_ERROR)
        } finally { bitmap.recycle() }
    }

    private fun packet(bitmap: Bitmap, index: Int): Packet {
        val level = levels[index]
        val bytes = requireNotNull(encodePatch(bitmap, level.quality, level.detail, level.alpha)) { ENCODE_ERROR }
        // The first six bytes describe the cropped frame. WebP stores offsets in pairs of pixels.
        var start = 0
        var end = 0
        var image = false
        bytes.chunks(6) { type, p, size ->
            if (type == "ALPH" || type == "VP8 " || type == "VP8L") {
                if (start == 0) start = p - 8 else require(end == p - 8) { ENCODE_ERROR }
                end = p + size + (size and 1)
                if (type != "ALPH") image = true
            }
        }
        require(image) { ENCODE_ERROR }
        return Packet(bytes.le(0, 1), bytes.le(1, 1), bytes.le(2, 2), bytes.le(4, 2), bytes.copyOfRange(start, end))
    }

    private class Probe(val count: Int, val level: Int, val sample: Packet)

    private fun ExecutorService.probe(first: Bitmap, requested: Int, duration: Int): Probe {
        var count = requested
        var target = BUDGET / count
        var level = 0
        var sample = packet(first, level)
        while (sample.size > target && level < levels.lastIndex) {
            if (isShutdown) throw CancellationException()
            // Preserve full resolution until adjusting cadence is insufficient.
            if (level == 9 && sample.size > target * 1.12f) {
                val floor = minOf(count, maxOf(2, (duration * 15 + 999) / 1000))
                count = (BUDGET / sample.size).coerceIn(floor, count)
                target = BUDGET / count
                if (sample.size <= target) break
            }
            val step = if (sample.size > target * 2 && level < 6) 2 else 1
            level = minOf(level + step, levels.lastIndex)
            sample = packet(first, level)
        }
        return Probe(count, level, sample)
    }

    // Only the producer touches Frames/Canvas. Keep the initial probe and all
    // native scratch state on the export's workers, not the caller's thread.
    private fun animation(m: Motion, frame: (Int, Int) -> Bitmap, progress: (Float) -> Unit,
                          workers: ExecutorService, parallelism: Int): ByteArray {
        val duration = m.durationMs.coerceIn(100, 10_000)
        val requested = frameCount(m)
        val first = workers.submitFrame(frame(0, requested)) { workers.probe(it, requested, duration) }.result()
        val count = first.count
        val target = BUDGET / count
        var level = first.level
        val packets = ArrayList<Packet>(count)
        // A new grid changes Datamosh's wrapped reference even at time zero.
        // Keep the probed level, but seed feedback with the actual first packet.
        packets += if (count == requested) first.sample else {
            workers.submitFrame(frame(0, count)) { packet(it, first.level) }.result()
        }
        progress(1f / count)
        val pending = ArrayDeque<Future<Packet>>()
        var used = packets.first().size
        var average = used.toFloat()
        fun consume() {
            val item = pending.removeFirst().result()
            packets += item
            used += item.size
            average += .35f * (item.size - average)
            val left = count - packets.size
            if (left > 0 && packets.size % 4 == 0) {
                val aim = ((BUDGET - used) / left).coerceIn(target * 3 / 4, target * 5 / 4)
                if (average > aim * 1.015f && level < levels.lastIndex) level++
                else if (average < aim * .8f && level > 0) level--
            }
            progress(packets.size.toFloat() / (count + 1))
        }
        for (i in 1 until count) {
            val index = level
            pending += workers.submitFrame(frame(i * duration / count, count)) { bitmap ->
                val part = packet(bitmap, index)
                // A cut to a much busier scene cannot consume the entire budget.
                if (!workers.isShutdown && part.size > target * 2 && index < levels.lastIndex)
                    packet(bitmap, minOf(index + 3, levels.lastIndex)) else part
            }
            // Feedback after packets 0..3 first affects frame 5 (4 is already
            // dispatched). Drain in order up to, but not including, each boundary
            // frame. In between, only wait for capacity, never completion order.
            while (pending.size > 1 && (i % 4 == 0 || pending.size >= parallelism || pending.first().isDone)) {
                consume()
            }
        }
        while (pending.isNotEmpty()) consume()
        return mux(packets, duration)
    }

    private fun mux(packets: List<Packet>, duration: Int): ByteArray {
        // Only thin out already-compressed packets as a last resort. Retain both ramp
        // endpoints, distribute durations evenly and do not degrade into a slideshow.
        val minimum = minOf(packets.size, maxOf(2, (duration * 12 + 999) / 1000))
        for (count in packets.size downTo minimum) {
            val selected = ArrayList<Packet>(count)
            val delays = IntArray(count)
            var bytes = 44
            for (i in 0 until count) {
                val item = packets[(i * (packets.size - 1) + (count - 1) / 2) / (count - 1)]
                val previous = selected.lastOrNull()
                val delay = (i + 1) * duration / count - i * duration / count
                if (previous != null && (i < count - 1 || selected.size > 1) && previous.same(item)) {
                    delays[selected.lastIndex] += delay
                } else {
                    selected += item
                    delays[selected.lastIndex] = delay
                    bytes += item.size
                }
                if (bytes > ANIMATION_LIMIT) break
            }
            if (bytes > ANIMATION_LIMIT) continue
            val result = riff {
                extended(0x12, 512, 512)
                header("ANIM", 6); le(0); le(0, 2)
                selected.forEachIndexed { i, item ->
                    header("ANMF", 16 + item.data.size)
                    le(item.left, 3); le(item.top, 3); le(item.width - 1, 3); le(item.height - 1, 3)
                    le(delays[i], 3); write(3) // clear after display; replace rectangle without blending
                    write(item.data)
                }
            }
            require(result.size == bytes) { ENCODE_ERROR }
            return result
        }
        throw IllegalArgumentException(SIZE_ERROR)
    }
}
