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
import android.media.MediaMetadataRetriever
import android.util.Size
import androidx.exifinterface.media.ExifInterface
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

internal fun frameCount(m: Motion) = ((m.durationMs.coerceIn(100, 10_000) * m.fps.coerceIn(1, 30) + 500) / 1000).coerceIn(2, 300)

internal const val INVALID = "Não foi possível ler a mídia. Tente outra imagem ou um vídeo MP4."
private const val LARGE = "Animação muito grande. Reduza a resolução ou recorte o trecho antes de importar."

private class Clip(
    val duration: Int, val release: () -> Unit = {}, val fps: Int = 24,
    val sample: ((Canvas, Int) -> Boolean)? = null,
    val draw: (Canvas, Int) -> Unit
) {
    val outline = OutlineCache()
}

/** Blocking. Each call hands the caller a new, independent software bitmap. */
class Frames @JvmOverloads constructor(private val file: File, private val sticker: Boolean = false) : Closeable {
    private var usesMasks = false
    private var webp: ByteArray? = null
    private var clip: Clip? = open(auxiliary = false)
    private var other: Clip? = null
    private fun current() = checkNotNull(clip) { "Leitor de mídia fechado." }
    val durationMs: Int = current().duration
    val fps: Int = current().fps.coerceIn(3, 30)
    @get:Synchronized internal val outline get() = current().outline

    private fun open(auxiliary: Boolean): Clip {
        // Both WebP cursors can share the compressed bytes, not their composites.
        webp?.let { return animatedWebp(it, sticker) }
        try {
            val header = ByteArray(30)
            DataInputStream(file.inputStream()).use { it.readFully(header, 0, minOf(30L, file.length()).toInt()) }
            val animated = header.tag(0) == "RIFF" && header.tag(8) == "WEBP" && header.tag(12) == "VP8X" &&
                header[20].toInt() and 2 != 0
            require(!sticker || animated) { INVALID }
            return when {
                header.tag(0).startsWith("GIF") -> {
                    check(!auxiliary) { INVALID }
                    gif(animationBytes(file))
                }
                animated -> animatedWebp(animationBytes(file).also { webp = it }, sticker)
                else -> photoOrVideo(file, auxiliary)
            }
        } catch (e: IOException) {
            throw IllegalArgumentException(INVALID, e)
        }
    }

    @Synchronized fun frame(atMs: Int): Bitmap = read(atMs, false)

    // Stateful streaming decoders need a separate cursor on a cache miss.
    @Synchronized internal fun neighbor(atMs: Int): Bitmap = read(atMs, true)

    // Lock the reader before the shared matte cache, including during close. A
    // prediction can then read both neighbors without racing decoder teardown.
    @Synchronized internal fun <T> withMasks(block: () -> T): T {
        current()
        usesMasks = true
        return block()
    }

    private fun read(atMs: Int, neighbor: Boolean): Bitmap {
        val reader = current()
        val time = atMs.coerceIn(0, maxOf(0, durationMs - 1))
        val result = blank()
        try {
            val canvas = Canvas(result)
            if (!neighbor) reader.draw(canvas, time)
            else if (reader.sample?.invoke(canvas, time) != true) {
                val independent = other ?: open(auxiliary = true).also { other = it }
                independent.draw(canvas, time)
            }
            return result
        } catch (e: Exception) {
            result.recycle()
            throw IllegalArgumentException(INVALID, e)
        }
    }

    @Synchronized override fun close() {
        val reader = clip ?: return
        val independent = other
        clip = null
        other = null
        webp = null
        if (usesMasks) FrameMasks.release(this)
        try { independent?.release() } finally { reader.release() }
    }
}

private fun blank() = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)

private fun fit(width: Int, height: Int): RectF {
    val scale = 480f / maxOf(width, height)
    val x = (512f - width * scale) / 2f
    val y = (512f - height * scale) / 2f
    return RectF(x, y, 512f - x, 512f - y)
}

private fun decode(source: ImageDecoder.Source, exact: Size? = null): Bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
    // ImageDecoder applies EXIF orientation, including mirroring, before the canvas fit.
    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    if (exact != null) {
        require(info.size == exact) { INVALID }
    } else {
        val w = info.size.width
        val h = info.size.height
        val scale = 480f / maxOf(w, h)
        if (scale < 1f) decoder.setTargetSize(maxOf(1, (w * scale).roundToInt()), maxOf(1, (h * scale).roundToInt()))
    }
}

private fun photoOrVideo(file: File, auxiliary: Boolean): Clip {
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val image = try { decode(ImageDecoder.createSource(file)) } catch (_: IOException) { null }
    if (image != null) {
        val rect = fit(image.width, image.height)
        val draw: (Canvas, Int) -> Unit = { canvas, _ -> canvas.drawBitmap(image, null, rect, paint) }
        return Clip(0, image::recycle, sample = { canvas, time -> draw(canvas, time); true }, draw = draw)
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
        return Clip(duration, { try { decoder?.close() } finally { video.release() } }, rate,
            sample = { canvas, time -> decoder?.drawCached(canvas, time) == true }) { canvas, time ->
            if (!fallback) {
                try {
                    val reader = decoder ?: VideoFrames(file, rate, auxiliary).also { decoder = it }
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
    val width = movie.width()
    val height = movie.height()
    val duration = movie.duration()
    val rect = fit(width, height)
    val scaleX = rect.width() / width
    val scaleY = rect.height() / height
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val rate = (frames * 1000f / duration.coerceAtLeast(1)).roundToInt()
    // Movie already holds every indexed frame. Both paths seek explicitly under
    // the reader lock; restore playback time without drawing a second composite.
    var playbackTime = 0
    fun draw(canvas: Canvas, time: Int) {
        movie.setTime(time)
        canvas.translate(rect.left, rect.top)
        canvas.scale(scaleX, scaleY)
        movie.draw(canvas, 0f, 0f, paint)
    }
    return Clip(if (frames <= 1) 0 else duration, fps = rate, sample = { canvas, time ->
        try { draw(canvas, time) } finally { movie.setTime(playbackTime) }
        true
    }) { canvas, time ->
        draw(canvas, time)
        playbackTime = time
    }
}

// RIFF sizes exclude the 8-byte chunk header and odd-byte padding. ANMF embeds image chunks,
// not a whole WebP, so wrap them for decoding and strip the wrapper again when exporting.
internal fun ByteArray.tag(p: Int) = String(this, p, 4, Charsets.US_ASCII)
internal fun ByteArray.le(p: Int, bytes: Int = 4): Int {
    require(p in 0..size - bytes) { INVALID }
    var value = 0
    repeat(bytes) { value = value or ((this[p + it].toInt() and 255) shl (it * 8)) }
    return value
}

internal inline fun ByteArray.chunks(offset: Int = 0, block: (String, Int, Int) -> Unit) {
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

internal fun ByteArrayOutputStream.le(value: Int, bytes: Int = 4) {
    repeat(bytes) { write(value ushr (it * 8)) }
}

internal fun ByteArrayOutputStream.header(type: String, size: Int) {
    write(type.toByteArray(Charsets.US_ASCII))
    le(size)
}

internal fun ByteArrayOutputStream.extended(flags: Int, w: Int, h: Int) {
    header("VP8X", 10)
    le(flags); le(w - 1, 3); le(h - 1, 3)
}

internal fun riff(body: ByteArrayOutputStream.() -> Unit): ByteArray {
    val out = ByteArrayOutputStream()
    out.write("RIFF....WEBP".toByteArray(Charsets.US_ASCII))
    out.body()
    return out.toByteArray().also { bytes ->
        repeat(4) { bytes[4 + it] = ((bytes.size - 8) ushr (8 * it)).toByte() }
    }
}

private fun animatedWebp(data: ByteArray, sticker: Boolean): Clip {
    class Part(val start: Int, val size: Int, val endMs: Int, val rect: RectF, val flags: Int,
               val width: Int, val height: Int, val key: Boolean)
    val w = data.le(24, 3) + 1
    val h = data.le(27, 3) + 1
    // An exported sticker already includes its margins. Only imported media is fitted.
    require(!sticker || (data.le(16) == 10 && w == 512 && h == 512)) { INVALID }
    val bounds = if (sticker) RectF(0f, 0f, 512f, 512f) else fit(w, h)
    val scale = if (sticker) 1f else 480f / maxOf(w, h)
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
            val ms = data.le(p + 12, 3)
            require(!sticker || ms > 0) { INVALID }
            val delay = ms.coerceAtLeast(1)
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
    val rate = (parts.size * 1000f / duration).roundToInt()
    fun index(time: Int): Int {
        // Find the first exclusive end strictly after this millisecond.
        val i = parts.binarySearchBy(time + 1) { it.endMs }
        return if (i < 0) i.inv() else i
    }
    fun decodePart(part: Part): Bitmap {
        val image = riff {
            if (data.tag(part.start) == "ALPH") extended(0x10, part.width, part.height)
            write(data, part.start, part.size)
        }
        val exact = if (sticker) Size(part.width, part.height) else null
        return decode(ImageDecoder.createSource(ByteBuffer.wrap(image)), exact)
    }
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    if (sticker && orientation == ExifInterface.ORIENTATION_NORMAL && parts.all { it.flags == 3 }) {
        // The encoder replaces a patch and clears it on disposal. Draw that patch
        // straight onto the fresh output rather than copying a second 512² canvas.
        paint.blendMode = BlendMode.SRC
        return Clip(duration, fps = rate) { canvas, time ->
            val part = parts[index(time)]
            val patch = decodePart(part)
            try { canvas.drawBitmap(patch, null, part.rect, paint) } finally { patch.recycle() }
        }
    }
    val composite = blank()
    val surface = Canvas(composite)
    val clear = Paint().apply { blendMode = BlendMode.CLEAR }
    var cursor = -1
    return Clip(duration, composite::recycle, rate) { canvas, time ->
        val target = index(time)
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
            val patch = decodePart(part)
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
