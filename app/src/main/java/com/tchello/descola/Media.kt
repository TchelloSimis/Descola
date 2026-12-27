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

internal fun frameCount(m: Motion) = ((m.durationMs.coerceIn(100, 10_000) * m.fps.coerceIn(1, 30) + 500) / 1000).coerceIn(2, 240)

private const val INVALID = "Não foi possível ler a mídia. Tente outra imagem ou um vídeo MP4."
private const val LARGE = "Animação muito grande. Reduza a resolução ou recorte o trecho antes de importar."
private const val ENCODE_ERROR = "Não foi possível gerar o WebP. Tente outra imagem ou outro trecho."
private const val SIZE_ERROR = "A figurinha excede o limite do WhatsApp. Encurte o trecho ou simplifique o recorte e os efeitos."

private class Clip(val duration: Int, val release: () -> Unit = {}, val draw: (Canvas, Int) -> Unit)

/** Blocking. Each call hands the caller a new, independent software bitmap. */
class Frames(file: File) : Closeable {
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
        return Clip(duration, video::release) { canvas, time ->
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
    return Clip(if (frames <= 1) 0 else movie.duration()) { canvas, time ->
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

private inline fun ByteArray.chunks(block: (String, Int, Int) -> Unit) {
    val length = le(4)
    require(length in 4..size - 8 && tag(0) == "RIFF" && tag(8) == "WEBP") { INVALID }
    val end = length + 8
    var p = 12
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
            val key = width == w && height == h && flags and 2 != 0
            parts += Part(p + 16, size - 16, duration, rect, flags, width, height, key)
        }
    }
    require(parts.isNotEmpty()) { INVALID }
    val composite = blank()
    val surface = Canvas(composite)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val clear = Paint().apply { blendMode = BlendMode.CLEAR }
    var cursor = -1
    return Clip(duration, composite::recycle) { canvas, time ->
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
    private class Packet(val data: ByteArray, var delay: Int)
    private class Level(val quality: Int, val minFps: Int, val detail: Int = 512)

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

    private fun payload(bitmap: Bitmap, level: Level): ByteArray {
        val bytes = try { compressed(bitmap, level.quality, level.detail) } finally { bitmap.recycle() }
        val out = ByteArrayOutputStream()
        var image = false
        bytes.chunks { type, p, size ->
            if (type == "ALPH" || type == "VP8 " || type == "VP8L") {
                out.write(bytes, p - 8, 8 + size + (size and 1))
                if (type != "ALPH") image = true
            }
        }
        require(image) { ENCODE_ERROR }
        return out.toByteArray()
    }

    private fun animation(m: Motion, frame: (Int, Int) -> Bitmap, progress: (Float) -> Unit): ByteArray {
        val duration = m.durationMs.coerceIn(100, 10_000)
        val requested = frameCount(m)
        val levels = listOf(Level(84, 1), Level(66, 8), Level(48, 6),
            Level(38, 4, 384), Level(30, 2, 256), Level(24, 1, 256))
        var count = requested
        var estimate = requested
        var reported = 0f
        for (level in levels) {
            val floor = maxOf(2, (duration * level.minFps + 999) / 1000)
            count = estimate.coerceIn(minOf(count, floor), count)
            val packets = ArrayList<Packet>()
            var size = 44 // RIFF + VP8X + ANIM
            val base = reported
            for (i in 0 until count) {
                val t = i * duration / count
                val delay = (i + 1) * duration / count - t
                val data = payload(frame(t, count), level)
                val previous = packets.lastOrNull()
                if (previous != null && (i < count - 1 || packets.size > 1) && data.contentEquals(previous.data)) {
                    previous.delay += delay
                } else {
                    packets += Packet(data, delay)
                    size += 24 + data.size
                }
                reported = base + (1f - base) * 0.85f * (i + 1) / count
                progress(reported)
                if (size > ANIMATION_LIMIT) {
                    // Quality cuts usually save colour bytes but not lossless alpha. On the last
                    // passes reduce frame count even if a full pass was only slightly overweight.
                    val factor = if (level.detail == 512) 1.4 else 0.95
                    estimate = ((i + 1) * factor * ANIMATION_LIMIT / size).roundToInt()
                    break
                }
            }
            if (size > ANIMATION_LIMIT) continue
            val result = riff {
                extended(0x12, 512, 512) // alpha + animation
                header("ANIM", 6); le(0); le(0, 2) // transparent background, infinite loop
                for (packet in packets) {
                    header("ANMF", 16 + packet.data.size)
                    le(0, 3); le(0, 3); le(511, 3); le(511, 3)
                    le(packet.delay, 3); write(2) // replace full canvas, including transparent pixels
                    write(packet.data)
                }
            }
            require(result.size == size && result.size <= ANIMATION_LIMIT) { SIZE_ERROR }
            return result
        }
        throw IllegalArgumentException(SIZE_ERROR)
    }
}