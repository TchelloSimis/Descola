package com.tchello.descola

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest
import kotlin.math.roundToInt

object Cutout {
    private const val FRAME = 512
    private const val SIDE = 320
    private const val AREA = SIDE * SIDE
    private const val NO_SUBJECT = "Não foi possível distinguir o objeto do fundo. Use o pincel para recortar."
    private const val INVALID_MODEL = "Modelo de recorte inválido. Reinstale o aplicativo."
    private enum class Model(val asset: String, val sha256: String) {
        PHOTO("models/u2net-fp16.onnx", "7536a1b29af4bc62f3431bf6aafb7371d5741b7fac505efa045dc40211225bba"),
        VIDEO("models/u2netp.onnx", "309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8")
    }
    private val cleanup = CoroutineScope(Dispatchers.IO)
    private var expiry: Job? = null
    private var engine: Engine? = null

    /** Blocking. The caller owns both the original frame and the returned white alpha mask. */
    fun predict(context: Context, raw: Bitmap): Bitmap = predict(context, raw, Model.PHOTO)

    internal fun predictFrame(context: Context, raw: Bitmap, detailed: Boolean): Bitmap =
        predict(context, raw, if (detailed) Model.PHOTO else Model.VIDEO, streaming = true)

    @Synchronized
    private fun predict(context: Context, raw: Bitmap, model: Model, streaming: Boolean = false): Bitmap {
        require(raw.width == FRAME && raw.height == FRAME) { "Quadro inválido para o recorte." }
        val pixels = engine?.pixels ?: IntArray(FRAME * FRAME)
        raw.getPixels(pixels, 0, FRAME, 0, 0, FRAME, FRAME)
        // Only the first and last non-transparent pixel of each row affect the crop.
        val crop = Rect()
        for (y in 0 until FRAME) {
            val row = y * FRAME
            var left = 0
            while (left < FRAME && pixels[row + left] ushr 24 == 0) left++
            if (left == FRAME) continue
            var right = FRAME - 1
            while (pixels[row + right] ushr 24 == 0) right--
            crop.union(left, y, right + 1, y + 1)
        }
        require(!crop.isEmpty) { NO_SUBJECT }
        if (engine?.model != model) release()
        context.getSystemService(ActivityManager::class.java)?.let { manager ->
            val memory = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(memory)
            // FP16 saves APK space, not the FP32 working set of the CPU backend.
            val reserve = if (model == Model.PHOTO && engine == null) 640L else 160L
            if (memory.lowMemory || memory.availMem - memory.threshold < reserve * 1024 * 1024) {
                release()
                error("Libere memória e tente recortar de novo.")
            }
        }
        val current = engine ?: Engine(model, pixels).also { engine = it }
        expiry?.cancel()
        try {
            return current.predict(context, raw, crop)
        } catch (e: LinkageError) {
            throw IllegalStateException("O recorte automático não está disponível neste aparelho.", e)
        } finally {
            if (!current.ready) release()
            else expiry = cleanup.launch {
                // A still and a detailed frame can share weights, but don't keep them indefinitely.
                delay(if (streaming) 15_000L else 5_000L)
                synchronized(Cutout) { if (isActive && engine === current) release() }
            }
        }
    }

    private fun release() {
        expiry?.cancel()
        expiry = null
        val old = engine
        engine = null
        old?.close()
    }

    private fun open(context: Context, model: Model): OrtSession {
        // Map and verify the uncompressed APK asset once per session, without a heap copy.
        val bytes = context.assets.openFd(model.asset).use { asset ->
            val fd = ParcelFileDescriptor.dup(asset.fileDescriptor)
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { stream ->
                stream.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
            }
        }
        val sha = MessageDigest.getInstance("SHA-256")
        sha.update(bytes.duplicate())
        val digest = sha.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        check(digest == model.sha256) { INVALID_MODEL }
        return OrtSession.SessionOptions().use { options ->
            // Keep the FP32 CPU kernels. Parallelize within convolutions, not across frames.
            options.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            options.setInterOpNumThreads(1)
            options.addConfigEntry("session.force_spinning_stop", "1")
            // Reuse the fixed-shape plan without retaining an idle arena. Avoid its large
            // contiguous allocation on low-RAM devices.
            val manager = context.getSystemService(ActivityManager::class.java)
            options.setMemoryPatternOptimization(manager?.isLowRamDevice == false)
            options.setCPUArenaAllocator(false)
            OrtEnvironment.getEnvironment().createSession(bytes, options)
        }
    }

    private class Port(private val name: String, channels: Int) : AutoCloseable {
        private val shape = longArrayOf(1, channels.toLong(), SIDE.toLong(), SIDE.toLong())
        val buffer = ByteBuffer.allocateDirect(channels * AREA * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        private var tensor: OnnxTensor? = null
        lateinit var binding: Map<String, OnnxTensor>
            private set

        fun bind(nodes: Map<String, NodeInfo>) {
            val info = nodes[name]?.info
            check(info is TensorInfo && info.type == OnnxJavaType.FLOAT && info.shape.contentEquals(shape)) {
                INVALID_MODEL
            }
            val value = OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), buffer, shape)
            tensor = value
            check(!value.ownsBuffer()) // Both directions must alias our direct buffers.
            binding = mapOf(name to value)
        }

        override fun close() { tensor?.close() }
    }

    /** All mutable storage is confined to the Cutout lock. Only a fresh mask escapes. */
    private class Engine(val model: Model, val pixels: IntArray) : AutoCloseable {
        private var session: OrtSession? = null
        private val input = Port("input.1", 3)
        // Both exports: 1959 is sigmoid(outconv(concat(d1…d6))); 1960…1965 are side predictions.
        private val output = Port("1959", 1)
        private val scores = FloatArray(AREA)
        private val channel = FloatArray(AREA)
        private val lookup = FloatArray(256)
        private var rgb = IntArray(AREA)
        private var previous = IntArray(AREA)
        private val image = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(image)
        private val dest = Rect(0, 0, SIDE, SIDE)
        private val filter = Paint(Paint.FILTER_BITMAP_FLAG)
        private val columns = FloatArray(FRAME)
        var ready = false
            private set

        fun predict(context: Context, raw: Bitmap, crop: Rect): Bitmap {
            image.eraseColor(Color.rgb(128, 128, 128))
            canvas.drawBitmap(raw, crop, dest, filter)
            image.getPixels(rgb, 0, SIDE, 0, 0, SIDE, SIDE)
            // Identical model inputs can share scores, never the caller's bitmap or alpha geometry.
            if (!ready || !rgb.contentEquals(previous)) {
                prepare()
                // A partial initialization or failed native run must invalidate both bindings.
                ready = false
                val active = session ?: open(context, model).also {
                    session = it
                    input.bind(it.inputInfo)
                    output.bind(it.outputInfo)
                }
                // Pinned outputs belong to the engine, not to the per-run Result.
                active.run(input.binding, output.binding).use { result ->
                    check(!result.isResultOwner(0))
                    output.buffer.get(scores)
                    output.buffer.rewind()
                }
                val spare = previous
                previous = rgb
                rgb = spare
                ready = true
            }
            return restore(crop)
        }

        private fun prepare() {
            // U²-Net normalizes by the image peak, not a fixed 255. Preserve FP32 operation order.
            val peak = rgb.maxOf { maxOf(Color.red(it), Color.green(it), Color.blue(it)) }.toFloat()
            require(peak > 0f && rgb.any { it != rgb[0] }) { NO_SUBJECT }
            input.buffer.clear()
            plane(16, peak, 0.485f, 0.229f)
            plane(8, peak, 0.456f, 0.224f)
            plane(0, peak, 0.406f, 0.225f)
            input.buffer.rewind()
        }

        private fun plane(shift: Int, peak: Float, mean: Float, deviation: Float) {
            for (v in lookup.indices) lookup[v] = (v / peak - mean) / deviation
            for (i in rgb.indices) channel[i] = lookup[(rgb[i] ushr shift) and 255]
            input.buffer.put(channel)
        }

        private fun restore(crop: Rect): Bitmap {
            val low = scores.min()
            val high = scores.max()
            // Do not stretch noise in a nearly constant map. A SIMD sigmoid may round to 1.0000001.
            require(low >= -1e-5f && high <= 1.00001f && high - low >= 0.1f) { NO_SUBJECT }
            val gain = 255f / (high - low)
            val sx = SIDE.toFloat() / crop.width()
            val sy = SIDE.toFloat() / crop.height()
            var visible = 0
            var foreground = 0
            // Map pixel centers back to raw coordinates, retaining soft edges for the editor.
            for (x in crop.left until crop.right) {
                columns[x] = ((x - crop.left + 0.5f) * sx - 0.5f).coerceIn(0f, SIDE - 1f)
            }
            for (y in crop.top until crop.bottom) {
                val v = ((y - crop.top + 0.5f) * sy - 0.5f).coerceIn(0f, SIDE - 1f)
                val top = v.toInt() * SIDE
                val bottom = minOf(top + SIDE, AREA - SIDE)
                val fy = v - v.toInt()
                for (x in crop.left until crop.right) {
                    val i = y * FRAME + x
                    if (pixels[i] ushr 24 == 0) continue
                    val u = columns[x]
                    val left = u.toInt()
                    val right = minOf(left + 1, SIDE - 1)
                    val fx = u - left
                    val a = scores[top + left] * (1f - fx) + scores[top + right] * fx
                    val b = scores[bottom + left] * (1f - fx) + scores[bottom + right] * fx
                    val alpha = ((a + (b - a) * fy - low) * gain).roundToInt().coerceIn(0, 255)
                    // Art applies the original alpha once. Only exclude fully transparent pixels here.
                    pixels[i] = (alpha shl 24) or 0x00ffffff
                    visible++
                    if (alpha >= 128) foreground++
                }
            }
            require(foreground > visible / 1000) { NO_SUBJECT }
            return Bitmap.createBitmap(pixels, FRAME, FRAME, Bitmap.Config.ARGB_8888)
        }

        override fun close() {
            try {
                session.use { input.use { output.close() } }
            } finally {
                canvas.setBitmap(null)
                image.recycle()
            }
        }
    }
}
