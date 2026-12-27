package com.tchello.descola

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.WeakHashMap
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/** The working copy owns its cache. Only independent model predictions go to disk. */
internal object FrameMasks {
    private const val SIDE = 512
    private const val AREA = SIDE * SIDE
    private const val MAX_BYTES = 24L * 1024 * 1024
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private var active: Cache? = null

    // Share the disk index and hot predictions, never a temporal window across
    // readers. Closing a short-lived consumer must not evict a live editor's cache.
    @Synchronized
    fun release(frames: Frames) {
        val cache = active ?: return
        cache.readers.remove(frames)
        if (cache.window?.reader?.get() === frames) cache.window = null
        if (cache.readers.isEmpty()) active = null
    }

    fun mask(context: Context, work: Work, sourceMs: Int, input: Bitmap, fallback: Bitmap, detailed: Boolean): Bitmap =
        mask(context, work, sourceMs, input, fallback, detailed, continuous = false)

    fun mask(context: Context, work: Work, sourceMs: Int, raw: Bitmap, fallback: Bitmap, detailed: Boolean,
             continuous: Boolean = false, frames: Frames? = null): Bitmap {
        fun render() = synchronized(this) {
            val dir = work.dir.absoluteFile
            val cache = active?.takeIf { it.dir == dir } ?: Cache(dir)
            // Legacy calls without a reader can borrow a cache but cannot pin one.
            if (frames != null) {
                cache.readers[frames] = Unit
                active = cache
            }
            cache.resolve(context, sourceMs, raw, fallback, detailed, continuous, frames)
        }
        return if (frames == null) render() else frames.withMasks(::render)
    }

    private fun Cache.resolve(context: Context, sourceMs: Int, raw: Bitmap, fallback: Bitmap, detailed: Boolean,
                              continuous: Boolean, frames: Frames?): Bitmap {
        val key = identify(raw, detailed)
        if (!continuous) {
            if (window?.reader?.get() === frames) window = null
            read(key)?.let { return bitmap(it) }
            return predict(context, key, raw, detailed)?.bitmap ?: fallback
        }
        val reader = requireNotNull(frames) { "Abra o vídeo para usar o recorte contínuo." }
        require(reader.durationMs > 0) { "O recorte contínuo precisa de um vídeo ou uma animação." }
        val window = this.window?.takeIf { it.reader.get() === reader && it.detailed == detailed }
            ?: Window(reader, detailed).also { this.window = it }
        val timeKey = "$sourceMs:$key"
        window.results.get(timeKey)?.let { return bitmap(it) }
        // Only the auxiliary samples use the source cadence. The target is always the
        // exact supplied frame, even between ticks, in reverse or on a retimed loop.
        val fps = reader.fps
        val count = maxOf(2L, (reader.durationMs.toLong() * fps + 500) / 1000)
        val tick = ((sourceMs.toLong() * fps + 500) / 1000).coerceIn(0L, count - 1)
        val prefetched = window.at(tick)?.takeIf { it.key == key }?.frame
        val alpha = prefetched?.alpha ?: intrinsic(context, key, raw, detailed) ?: return fallback
        var complete = true
        fun neighbor(index: Long): TemporalMatte.Frame? {
            if (index !in 0L until count) return null
            window.at(index)?.let { return it.frame }
            val at = minOf(index * 1000 / fps, reader.durationMs - 1L).toInt()
            val image = reader.neighbor(at)
            try {
                val id = identify(image, detailed)
                val independent = intrinsic(context, id, image, detailed)
                if (independent == null) {
                    complete = false
                    return null
                }
                return frame(image, independent, IntArray(AREA)).also { window.save(Sample(index, id, it)) }
            } finally { image.recycle() }
        }
        val before = neighbor(tick - 1)
        val after = neighbor(tick + 1)
        val result = if (before == null && after == null) alpha
            else window.motion.refine(prefetched ?: frame(raw, alpha, scratch), before, after)
        if (complete) window.results.put(timeKey, result)
        return bitmap(result)
    }

    // Hash the entire decoded input, not just the timestamp or the asset name. Adjacent
    // requests can share a prediction iff the actual model input and model match.
    private fun Cache.identify(image: Bitmap, detailed: Boolean): String {
        require(image.width == SIDE && image.height == SIDE) { "Quadro inválido para o recorte." }
        bytes.clear()
        val native = image.config == Bitmap.Config.ARGB_8888 && image.byteCount == bytes.capacity()
        if (native) image.copyPixelsToBuffer(bytes) else {
            image.getPixels(scratch, 0, SIDE, 0, 0, SIDE, SIDE)
            bytes.asIntBuffer().put(scratch)
        }
        val model = if (detailed) "full" else "fast"
        val format = if (native) "rgba" else "argb"
        return "${BuildConfig.VERSION_CODE}-$model-$format-" + encoder.encodeToString(digest.digest(bytes.array()))
    }

    private fun frame(image: Bitmap, alpha: ByteArray, rgb: IntArray): TemporalMatte.Frame {
        image.getPixels(rgb, 0, SIDE, 0, 0, SIDE, SIDE)
        return TemporalMatte.Frame(rgb, alpha)
    }

    private fun Cache.intrinsic(context: Context, key: String, raw: Bitmap, detailed: Boolean): ByteArray? {
        read(key)?.let { return it }
        val fresh = predict(context, key, raw, detailed) ?: return null
        fresh.bitmap.recycle()
        return fresh.alpha
    }

    private class Prediction(val bitmap: Bitmap, val alpha: ByteArray)

    private fun Cache.predict(context: Context, key: String, raw: Bitmap, detailed: Boolean): Prediction? {
        val result = try { Cutout.predictFrame(context, raw, detailed) } catch (_: IllegalArgumentException) {
            // No subject: neither persist the caller's fallback nor propagate it to another frame.
            return null
        }
        try {
            result.getPixels(scratch, 0, SIDE, 0, 0, SIDE, SIDE)
            val alpha = ByteArray(AREA) { (scratch[it] ushr 24).toByte() }
            write(key, alpha)
            return Prediction(result, alpha)
        } catch (e: Throwable) {
            result.recycle()
            throw e
        }
    }

    private fun Cache.bitmap(alpha: ByteArray): Bitmap {
        for (i in alpha.indices) scratch[i] = (alpha[i].toInt() shl 24) or 0x00ffffff
        return Bitmap.createBitmap(scratch, SIDE, SIDE, Bitmap.Config.ARGB_8888)
    }

    private class Sample(val tick: Long, val key: String, val frame: TemporalMatte.Frame)

    private class Window(frames: Frames, val detailed: Boolean) {
        val reader = WeakReference(frames)
        val motion = TemporalMatte()
        val results = LruCache<String, ByteArray>(8)
        // The three adjacent ticks never evict each other, in either direction.
        private val slots = arrayOfNulls<Sample>(3)
        fun at(tick: Long) = slots[(tick % slots.size).toInt()]?.takeIf { it.tick == tick }
        fun save(sample: Sample) { slots[(sample.tick % slots.size).toInt()] = sample }
    }

    /** Index the private directory once. A8 + fast DEFLATE retains every alpha level
     * without PNG color conversion or a directory scan on every miss. */
    private class Cache(val dir: File) {
        val readers = WeakHashMap<Frames, Unit>()
        val scratch = IntArray(AREA)
        val bytes = ByteBuffer.allocate(AREA * 4)
        val digest = MessageDigest.getInstance("SHA-256")
        var window: Window? = null
        private val hot = LruCache<String, ByteArray>(12)
        private val folder = File(dir, "mattes")
        private val sizes = LinkedHashMap<File, Long>(32, .75f, true)
        private var used = 0L

        init {
            for (file in folder.listFiles().orEmpty().sortedBy { it.lastModified() }) {
                if (file.isFile) sizes[file] = file.length()
            }
            used = sizes.values.sum()
            trim()
        }

        fun read(key: String): ByteArray? {
            hot.get(key)?.let { return it }
            val file = File(folder, "$key.a8z")
            if (sizes[file] == null) return null
            val data = ByteArray(AREA)
            try {
                DataInputStream(InflaterInputStream(file.inputStream().buffered())).use {
                    it.readFully(data)
                    if (it.read() != -1) return null // require exact size and valid checksum
                }
            } catch (_: IOException) { return null }
            hot.put(key, data)
            return data
        }

        fun write(key: String, data: ByteArray) {
            hot.put(key, data)
            if (!folder.isDirectory && !folder.mkdir()) return
            val temp = File(folder, "render.part")
            val file = File(folder, "$key.a8z")
            val compressor = Deflater(Deflater.BEST_SPEED)
            try {
                DeflaterOutputStream(temp.outputStream(), compressor, 16384).use { it.write(data) }
                if (temp.renameTo(file)) {
                    val size = file.length()
                    used += size - (sizes.put(file, size) ?: 0L)
                    trim()
                }
            } catch (_: IOException) { /* A disposable cache must not abort a valid edit. */ }
            finally { compressor.end(); temp.delete() }
        }

        private fun trim() {
            val entries = sizes.entries.iterator()
            while ((used > MAX_BYTES || sizes.size > 300) && entries.hasNext()) {
                val entry = entries.next()
                if (entry.key.delete() || !entry.key.exists()) {
                    used -= entry.value
                    entries.remove()
                }
            }
        }
    }
}
