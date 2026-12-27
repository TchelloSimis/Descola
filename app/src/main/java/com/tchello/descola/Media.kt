@file:Suppress("DEPRECATION") // Movie allows deterministic seeking in GIFs, unlike AnimatedImageDrawable.

package com.tchello.descola

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.RectF
import androidx.exifinterface.media.ExifInterface
import android.media.MediaMetadataRetriever
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.roundToInt

/** startMs is the low edge even when reversed. A bounce uses half the output time per leg. */
fun sourceTime(m: Motion, t: Int, sourceMs: Int): Int {
    if (sourceMs <= 1) return 0
    val start = m.startMs.coerceIn(0, sourceMs - 1)
    val duration = m.durationMs.coerceIn(100, 10_000)
    val elapsed = t.coerceIn(0, duration)
    val leg = if (m.bounce) duration / 2 else duration
    val travel = if (m.bounce) minOf(elapsed, duration - elapsed) else elapsed
    val speed = m.speed.takeIf { it.isFinite() && it > 0f } ?: 1f
    val last = ((leg * speed).toInt() - 1).coerceIn(0, sourceMs - 1 - start)
    val offset = minOf(last, (travel * speed).toInt())
    return start + if (m.reverse) last - offset else offset
}

internal fun frameCount(m: Motion) = ((m.durationMs.coerceIn(100, 10_000) * m.fps.coerceIn(1, 30) + 500) / 1000).coerceIn(2, 300)

private const val INVALID = "Não foi possível ler a mídia. Tente outra imagem ou um vídeo MP4."
private const val LARGE = "Animação muito grande. Reduza a resolução ou recorte o trecho antes de importar."
private const val ENCODE_ERROR = "Não foi possível gerar o WebP. Tente outra imagem ou outro trecho."
private const val SIZE_ERROR = "A figurinha excede o limite do WhatsApp. Encurte o trecho ou simplifique o recorte e os efeitos."

private class Clip(val duration: Int, val release: () -> Unit = {}, val fps: Int = 24, val draw: (Canvas, Int) -> Unit)

/** Blocking. Each call hands the caller a new, independent software bitmap. */
class Frames(file: File) : Closeable {
    internal val outline = OutlineCache()
    private var clip: Clip? = try {
        val header = ByteArray(30)
        DataInputStream(file.inputStream()).use { it.readFully(header, 0, minOf(30L, file.length()).toInt()) }
        when {
            header.tag(0).startsWith("GIF") -> gif(animationBytes(file))
            header.tag(0) == "RIFF" && header.tag(8) == "WEBP" && header.tag(12) == "VP8X" &&
                header[20].toInt() and 2 != 0 -> animatedWebp(animationBytes(file))
            else -> photoOrVideo(file)
        }
    } catch (e: IOException) {
        throw IllegalArgumentException(INVALID, e)
    }
    val durationMs: Int = checkNotNull(clip).duration
    val fps: Int = checkNotNull(clip).fps.coerceIn(3, 30)

    @Synchronized fun frame(atMs: Int): Bitmap {
        val reader = checkNotNull(clip) { "Leitor de mídia fechado." }
        val result = blank()
        try {
            reader.draw(Canvas(result), atMs.coerceIn(0, maxOf(0, durationMs - 1)))
            return result
        } catch (e: Exception) {
            result.recycle()
            throw IllegalArgumentException(INVALID, e)
        }
    }

    @Synchronized override fun close() {
        val reader = clip ?: return
        clip = null
        reader.release()
    }
}

private fun blank() = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)

private fun fit(width: Int, height: Int): RectF {
    val scale = 480f / maxOf(width, height)
    val x = (512f - width * scale) / 2f
    val y = (512f - height * scale) / 2f
    return RectF(x, y, 512f - x, 512f - y)
}

private fun decode(source: ImageDecoder.Source): Bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
    // ImageDecoder applies EXIF orientation, including mirroring, before the canvas fit.
    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    val w = info.size.width
    val h = info.size.height
    val scale = 480f / maxOf(w, h)
    if (scale < 1f) decoder.setTargetSize(maxOf(1, (w * scale).roundToInt()), maxOf(1, (h * scale).roundToInt()))
}

private fun photoOrVideo(file: File): Clip {
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val image = try { decode(ImageDecoder.createSource(file)) } catch (_: IOException) { null }
    if (image != null) {
        val rect = fit(image.width, image.height)
        return Clip(0, image::recycle) { canvas, _ -> canvas.drawBitmap(image, null, rect, paint) }
    }
    val video = MediaMetadataRetriever()
    try {
        file.inputStream().use { video.setDataSource(it.fd) }
        require(video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes") { INVALID }
        val duration = video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
        require(duration > 0) { INVALID }
        val count = video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull()
        val rate = if (count != null && count > 0) (count * 1000.0 / duration).roundToInt() else 30
        var decoder: VideoFrames? = null
        var fallback = false
        return Clip(duration, { try { decoder?.close() } finally { video.release() } }, rate) { canvas, time ->
            if (!fallback) {
                try {
                    val reader = decoder ?: VideoFrames(file).also { decoder = it }
                    reader.draw(canvas, time)
                    return@Clip
                } catch (e: Exception) {
                    android.util.Log.w("VideoFrames", "Using system frame reader: ${e.javaClass.simpleName}")
                    // Retain the framework path for codecs without usable output surfaces.
                    runCatching { decoder?.close() }
                    decoder = null
                    fallback = true
                    canvas.drawColor(0, BlendMode.CLEAR)
                }
            }
            val us = time * 1000L
            val frame = video.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, 480, 480)
                ?: video.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC, 480, 480)
                ?: throw IllegalArgumentException(INVALID)
            try { canvas.drawBitmap(frame, null, fit(frame.width, frame.height), paint) }
            finally { frame.recycle() }
        }
    } catch (e: Exception) {
        video.release()
        throw IllegalArgumentException(INVALID, e)
    }
}

private fun animationBytes(file: File): ByteArray {
    require(file.length() <= 32L * 1024 * 1024) { LARGE }
    return file.readBytes()
}

private fun gif(data: ByteArray): Clip {
    // Movie expands all indexed frames. Check the GIF blocks before allowing that allocation.
    fun palette(flags: Int) = if (flags and 128 == 0) 0 else 6 shl (flags and 7)
    val area = data.le(6, 2).toLong() * data.le(8, 2)
    require(area in 1..8_000_000L) { LARGE }
    var p = 13 + palette(data.le(10, 1))
    var pixels = 0L
    var frames = 0
    while (p < data.size) {
        when (data.le(p++, 1)) {
            0x3b -> break
            0x21 -> p++ // extension label
            0x2c -> {
                pixels += data.le(p + 4, 2).toLong() * data.le(p + 6, 2)
                require(pixels <= 48_000_000L && ++frames <= 4000) { LARGE }
                p += 10 + palette(data.le(p + 8, 1)) // descriptor, local palette, LZW code size
            }
            else -> throw IllegalArgumentException(INVALID)
        }
        do {
            val size = data.le(p++, 1)
            p += size
        } while (size != 0)
    }
    val movie = requireNotNull(Movie.decodeByteArray(data, 0, data.size)) { INVALID }
    val rect = fit(movie.width(), movie.height())
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    return Clip(if (frames <= 1) 0 else movie.duration(), fps = (frames * 1000f / movie.duration().coerceAtLeast(1)).roundToInt()) { canvas, time ->
        movie.setTime(time)
        canvas.translate(rect.left, rect.top)
        canvas.scale(rect.width() / movie.width(), rect.height() / movie.height())
        movie.draw(canvas, 0f, 0f, paint)
    }
}

// RIFF sizes exclude the 8-byte chunk header and odd-byte padding. ANMF embeds image chunks,
// not a whole WebP, so wrap them for decoding and strip the wrapper again when exporting.
private fun ByteArray.tag(p: Int) = String(this, p, 4, Charsets.US_ASCII)
private fun ByteArray.le(p: Int, bytes: Int = 4): Int {
    require(p in 0..size - bytes) { INVALID }
    var value = 0
    repeat(bytes) { value = value or ((this[p + it].toInt() and 255) shl (it * 8)) }
    return value
}

private inline fun ByteArray.chunks(offset: Int = 0, block: (String, Int, Int) -> Unit) {
    val length = le(offset + 4)
    require(length in 4..size - offset - 8 && tag(offset) == "RIFF" && tag(offset + 8) == "WEBP") { INVALID }
    val end = offset + length + 8
    var p = offset + 12
    while (p < end) {
        val size = le(p + 4)
        require(size in 0..end - p - 8) { INVALID }
        block(tag(p), p + 8, size)
        p += 8 + size + (size and 1)
    }
    require(p == end) { INVALID }
}

private fun ByteArrayOutputStream.le(value: Int, bytes: Int = 4) {
    repeat(bytes) { write(value ushr (it * 8)) }
}

private fun ByteArrayOutputStream.header(type: String, size: Int) {
    write(type.toByteArray(Charsets.US_ASCII))
    le(size)
}

private fun ByteArrayOutputStream.extended(flags: Int, w: Int, h: Int) {
    header("VP8X", 10)
    le(flags); le(w - 1, 3); le(h - 1, 3)
}

private fun riff(body: ByteArrayOutputStream.() -> Unit): ByteArray {
    val out = ByteArrayOutputStream()
    out.write("RIFF....WEBP".toByteArray(Charsets.US_ASCII))
    out.body()
    return out.toByteArray().also { bytes ->
        repeat(4) { bytes[4 + it] = ((bytes.size - 8) ushr (8 * it)).toByte() }
    }
}

private fun animatedWebp(data: ByteArray): Clip {
    class Part(val start: Int, val size: Int, val endMs: Int, val rect: RectF, val flags: Int,
               val width: Int, val height: Int, val key: Boolean)
    val w = data.le(24, 3) + 1
    val h = data.le(27, 3) + 1
    val bounds = fit(w, h)
    val scale = 480f / maxOf(w, h)
    // Repackaging individual patches drops container-level EXIF. Orient the whole canvas once.
    val orientation = if (data[20].toInt() and 8 == 0) 1 else try {
        ExifInterface(data.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
    } catch (_: IOException) { 1 }
    var duration = 0
    val parts = ArrayList<Part>()
    data.chunks { type, p, size ->
        if (type == "ANMF") {
            require(size >= 24) { INVALID }
            require(size <= 8_388_608 && parts.size < 4000) { LARGE }
            val x = data.le(p, 3) * 2
            val y = data.le(p + 3, 3) * 2
            val width = data.le(p + 6, 3) + 1
            val height = data.le(p + 9, 3) + 1
            require(x + width <= w && y + height <= h) { INVALID }
            val delay = data.le(p + 12, 3).coerceAtLeast(1)
            require(delay <= Int.MAX_VALUE - duration) { LARGE }
            duration += delay
            val flags = data.le(p + 15, 1)
            val rect = RectF(x * scale, y * scale, (x + width) * scale, (y + height) * scale)
            rect.offset(bounds.left, bounds.top)
            // After a replacement followed by full disposal, even a small rectangle
            // can be sought directly if the canvas was already empty before it.
            val key = (width == w && height == h && flags and 2 != 0) ||
                (parts.lastOrNull()?.let { it.key && it.flags and 1 != 0 } ?: true)
            parts += Part(p + 16, size - 16, duration, rect, flags, width, height, key)
        }
    }
    require(parts.isNotEmpty()) { INVALID }
    val composite = blank()
    val surface = Canvas(composite)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val clear = Paint().apply { blendMode = BlendMode.CLEAR }
    var cursor = -1
    return Clip(duration, composite::recycle, (parts.size * 1000f / duration).roundToInt()) { canvas, time ->
        val target = parts.indexOfFirst { it.endMs > time }
        // Forward seeks reuse the composite. On rewinds restart at the nearest full replacement.
        if (target < cursor) cursor = -1
        var first = target
        while (first > cursor + 1 && !parts[first].key) first--
        if (cursor < 0 || first > cursor + 1) {
            composite.eraseColor(0)
            cursor = first - 1
        }
        while (cursor < target) {
            val part = parts[cursor + 1]
            val image = riff {
                if (data.tag(part.start) == "ALPH") extended(0x10, part.width, part.height)
                write(data, part.start, part.size)
            }
            val patch = decode(ImageDecoder.createSource(ByteBuffer.wrap(image)))
            try {
                if (cursor >= 0 && parts[cursor].flags and 1 != 0) surface.drawRect(parts[cursor].rect, clear)
                paint.blendMode = if (part.flags and 2 != 0) BlendMode.SRC else BlendMode.SRC_OVER
                surface.drawBitmap(patch, null, part.rect, paint)
                cursor++
            } finally { patch.recycle() }
        }
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> canvas.scale(-1f, 1f, 256f, 256f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> canvas.scale(1f, -1f, 256f, 256f)
            ExifInterface.ORIENTATION_ROTATE_180 -> canvas.rotate(180f, 256f, 256f)
            ExifInterface.ORIENTATION_ROTATE_270 -> canvas.rotate(-90f, 256f, 256f)
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE -> {
                canvas.rotate(90f, 256f, 256f)
                if (orientation == ExifInterface.ORIENTATION_TRANSPOSE) canvas.scale(1f, -1f, 256f, 256f)
                if (orientation == ExifInterface.ORIENTATION_TRANSVERSE) canvas.scale(-1f, 1f, 256f, 256f)
            }
        }
        canvas.drawBitmap(composite, 0f, 0f, null)
    }
}

object Webp {
    private const val STATIC_LIMIT = 100_000
    private const val ANIMATION_LIMIT = 500_000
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
        val bytes = if (animated) animation(motion, frame, progress) else still(frame(0, 1), progress)
        val tmp = File.createTempFile("sticker-", ".part", out.absoluteFile.parentFile)
        try {
            tmp.writeBytes(bytes)
            require(tmp.renameTo(out)) { "Não foi possível salvar a figurinha. Confira o espaço disponível." }
        } finally { tmp.delete() }
        progress(1f)
    }

    private fun compressed(bitmap: Bitmap, q: Int, detail: Int = 512): ByteArray {
        require(bitmap.width == 512 && bitmap.height == 512) { ENCODE_ERROR }
        val out = ByteArrayOutputStream()
        val format = if (q < 0) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
        val input = if (detail == 512) bitmap else {
            val small = Bitmap.createScaledBitmap(bitmap, detail, detail, true)
            try { Bitmap.createScaledBitmap(small, 512, 512, true) } finally { small.recycle() }
        }
        try { require(input.compress(format, if (q < 0) 60 else q, out)) { ENCODE_ERROR } }
        finally { if (input !== bitmap) input.recycle() }
        return out.toByteArray()
    }

    private fun still(bitmap: Bitmap, progress: (Float) -> Unit): ByteArray {
        try {
            // Lossless first for illustrations, text and flat colours.
            val levels = intArrayOf(-1, 94, 83, 69, 48, 34, 24)
            for ((i, q) in levels.withIndex()) {
                val bytes = compressed(bitmap, q, if (i == levels.lastIndex) 256 else 512)
                if (bytes.size <= STATIC_LIMIT) return bytes
                progress((i + 1f) / (levels.size + 1))
            }
            throw IllegalArgumentException(SIZE_ERROR)
        } finally { bitmap.recycle() }
    }

    private fun packet(bitmap: Bitmap, index: Int): Packet {
        val level = levels[index]
        val bytes = requireNotNull(encodePatch(bitmap, level.quality, level.detail, level.alpha)) { ENCODE_ERROR }
        // The first six bytes describe the cropped frame. WebP stores offsets in pairs of pixels.
        val out = ByteArrayOutputStream(bytes.size)
        var image = false
        bytes.chunks(6) { type, p, size ->
            if (type == "ALPH" || type == "VP8 " || type == "VP8L") {
                out.write(bytes, p - 8, 8 + size + (size and 1))
                if (type != "ALPH") image = true
            }
        }
        require(image) { ENCODE_ERROR }
        return Packet(bytes.le(0, 1), bytes.le(1, 1), bytes.le(2, 2), bytes.le(4, 2), out.toByteArray())
    }

    // Probe a single sample, then steer quality by rolling packet size. Never run the
    // decoder, segmentation, layers or filters again to meet the file-size budget.
    private fun animation(m: Motion, frame: (Int, Int) -> Bitmap, progress: (Float) -> Unit): ByteArray {
        val duration = m.durationMs.coerceIn(100, 10_000)
        var count = frameCount(m)
        val packets = ArrayList<Packet>(count)
        val budget = ANIMATION_LIMIT - 44
        var target = budget / count
        val first = frame(0, count)
        var level = 0
        try {
            var sample = packet(first, level)
            while (sample.size > target && level < levels.lastIndex) {
                // On long clips, avoid decoding hundreds of samples that could never
                // fit. Preserve full resolution until adjusting cadence is insufficient.
                if (level == 9 && sample.size > target * 1.12f) {
                    val floor = minOf(count, maxOf(2, (duration * 15 + 999) / 1000))
                    count = (budget / sample.size).coerceIn(floor, count)
                    target = budget / count
                    if (sample.size <= target) break
                }
                val step = if (sample.size > target * 2 && level < 6) 2 else 1
                level = minOf(level + step, levels.lastIndex)
                sample = packet(first, level)
            }
            packets += sample
        } finally { first.recycle() }
        progress(1f / count)
        // At most two in-flight encodes and one bitmap on the producer. Only the
        // producer touches Frames/Canvas, so temporal dependencies stay ordered.
        val workers = Executors.newFixedThreadPool(2)
        val pending = ArrayDeque<Future<Packet>>()
        var used = packets.first().size
        var average = used.toFloat()
        fun consume() {
            val item = pending.removeFirst().get()
            packets += item
            used += item.size
            average += .35f * (item.size - average)
            val left = count - packets.size
            if (left > 0 && packets.size % 4 == 0) {
                val aim = ((ANIMATION_LIMIT - 44 - used) / left).coerceIn(target * 3 / 4, target * 5 / 4)
                if (average > aim * 1.015f && level < levels.lastIndex) level++
                else if (average < aim * .8f && level > 0) level--
            }
            progress(packets.size.toFloat() / (count + 1))
        }
        try {
            for (i in 1 until count) {
                val bitmap = frame(i * duration / count, count)
                val index = level
                pending += workers.submit<Packet> {
                    try {
                        val part = packet(bitmap, index)
                        // A cut to a much busier scene cannot consume the entire budget.
                        if (part.size > target * 2 && index < levels.lastIndex)
                            packet(bitmap, minOf(index + 3, levels.lastIndex)) else part
                    } finally { bitmap.recycle() }
                }
                if (pending.size >= 2) consume()
            }
            while (pending.isNotEmpty()) consume()
        } finally { workers.shutdown() }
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
