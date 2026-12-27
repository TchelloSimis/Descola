package com.tchello.descola

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import android.os.ParcelFileDescriptor
import java.nio.channels.FileChannel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlin.math.roundToInt

object Cutout {
    private const val FRAME = 512
    private const val SIDE = 320
    private const val AREA = SIDE * SIDE
    private enum class Model(val asset: String, val sha256: String) {
        PHOTO("models/u2net-fp16.onnx", "7536a1b29af4bc62f3431bf6aafb7371d5741b7fac505efa045dc40211225bba"),
        VIDEO("models/u2netp.onnx", "309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8")
    }
    private val cleanup = CoroutineScope(Dispatchers.IO)
    private var expiry: Job? = null
    private var videoSession: OrtSession? = null
    private var videoModel: Model? = null
    private const val NO_SUBJECT = "Não foi possível distinguir o objeto do fundo. Use o pincel para recortar."

    /** Blocking. The caller owns both the original frame and the returned white alpha mask. */
    fun predict(context: Context, raw: Bitmap): Bitmap = predict(context, raw, Model.PHOTO)

    internal fun predictFrame(context: Context, raw: Bitmap, detailed: Boolean): Bitmap =
        predict(context, raw, if (detailed) Model.PHOTO else Model.VIDEO, streaming = true)

    @Synchronized
    private fun predict(context: Context, raw: Bitmap, model: Model, streaming: Boolean = false): Bitmap {
        require(raw.width == FRAME && raw.height == FRAME) { "Quadro inválido para o recorte." }
        val pixels = IntArray(FRAME * FRAME)
        raw.getPixels(pixels, 0, FRAME, 0, 0, FRAME, FRAME)
        // The transparent sticker margins are not part of the photograph.
        val crop = Rect()
        for (y in 0 until FRAME) for (x in 0 until FRAME) {
            if (pixels[y * FRAME + x] ushr 24 != 0) crop.union(x, y, x + 1, y + 1)
        }
        require(!crop.isEmpty) { NO_SUBJECT }
        if (!streaming || model != videoModel) {
            expiry?.cancel()
            closeVideo()
        }
        context.getSystemService(ActivityManager::class.java)?.let { manager ->
            val memory = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(memory)
            // FP16 saves APK space, not the FP32 working set of the CPU backend.
            val reserve = if (model == Model.PHOTO && videoSession == null) 640L else 160L
            check(!memory.lowMemory && memory.availMem - memory.threshold >= reserve * 1024 * 1024) {
                "Libere memória e tente recortar de novo."
            }
        }
        val scores = try {
            val input = prepare(raw, crop)
            if (!streaming) {
                // Release the session as soon as a still mask is available.
                open(context, model).use { infer(it, input) }
            } else {
                expiry?.cancel()
                val session = videoSession ?: open(context, model).also { videoSession = it; videoModel = model }
                try {
                    infer(session, input)
                } finally {
                    // Never close a session in use, even if expiry was already waiting for the lock.
                    expiry = cleanup.launch {
                        delay(15_000L)
                        synchronized(Cutout) { if (isActive) closeVideo() }
                    }
                }
            }
        } catch (e: LinkageError) {
            throw IllegalStateException("O recorte automático não está disponível neste aparelho.", e)
        }
        return restore(scores, crop, pixels)
    }

    private fun closeVideo() {
        val session = videoSession
        videoSession = null
        videoModel = null
        session?.close()
    }

    private fun prepare(raw: Bitmap, crop: Rect): FloatBuffer {
        val rgb = IntArray(AREA)
        val image = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(Color.rgb(128, 128, 128))
            Canvas(image).drawBitmap(raw, crop, Rect(0, 0, SIDE, SIDE), Paint(Paint.FILTER_BITMAP_FLAG))
            image.getPixels(rgb, 0, SIDE, 0, 0, SIDE, SIDE)
        } finally {
            image.recycle()
        }
        // U²-Net normalizes by the image peak, not a fixed 255. Absolute writes keep position 0.
        val peak = rgb.maxOf { maxOf(Color.red(it), Color.green(it), Color.blue(it)) }.toFloat()
        require(peak > 0f && rgb.any { it != rgb[0] }) { NO_SUBJECT }
        val input = ByteBuffer.allocateDirect(3 * AREA * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in rgb.indices) {
            val c = rgb[i]
            input.put(i, (Color.red(c) / peak - 0.485f) / 0.229f)
            input.put(i + AREA, (Color.green(c) / peak - 0.456f) / 0.224f)
            input.put(i + 2 * AREA, (Color.blue(c) / peak - 0.406f) / 0.225f)
        }
        return input
    }

    private fun open(context: Context, model: Model): OrtSession {
        // Map the uncompressed asset in place. Avoid inflating and rewriting the full
        // model to storage for each still. The APK and its asset offsets are immutable.
        val bytes = context.assets.openFd(model.asset).use { asset ->
            val fd = ParcelFileDescriptor.dup(asset.fileDescriptor)
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { stream ->
                stream.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
            }
        }
        val sha = MessageDigest.getInstance("SHA-256")
        sha.update(bytes.duplicate())
        val digest = sha.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        check(digest == model.sha256) { "Modelo de recorte inválido. Reinstale o aplicativo." }
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            options.setCPUArenaAllocator(false)
            options.setMemoryPatternOptimization(false)
            OrtEnvironment.getEnvironment().createSession(bytes, options)
        }
    }

    private fun infer(session: OrtSession, input: FloatBuffer): FloatArray {
        val shape = longArrayOf(1, 3, SIDE.toLong(), SIDE.toLong())
        return OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), input, shape).use { tensor ->
            // Both exports: 1959 is sigmoid(outconv(concat(d1…d6))); 1960…1965 are side predictions.
            session.run(mapOf("input.1" to tensor), setOf("1959")).use { result ->
                val fused = result.get("1959").get() as OnnxTensor
                check(fused.info.shape.contentEquals(longArrayOf(1, 1, shape[2], shape[3])))
                FloatArray(AREA).also { fused.floatBuffer.get(it) }
            }
        }
    }

    private fun restore(scores: FloatArray, crop: Rect, pixels: IntArray): Bitmap {
        val low = scores.min()
        val high = scores.max()
        // Do not stretch noise in an empty or nearly constant probability map into a cutout.
        // A SIMD sigmoid may round to 1.0000001.
        require(low >= -1e-5f && high <= 1.00001f && high - low >= 0.1f) { NO_SUBJECT }
        val gain = 255f / (high - low)
        val sx = SIDE.toFloat() / crop.width()
        val sy = SIDE.toFloat() / crop.height()
        var visible = 0
        var foreground = 0
        // Map pixel centers back to raw coordinates, retaining soft edges for the editor.
        for (y in crop.top until crop.bottom) {
            val v = ((y - crop.top + 0.5f) * sy - 0.5f).coerceIn(0f, SIDE - 1f)
            val top = v.toInt() * SIDE
            val bottom = minOf(top + SIDE, AREA - SIDE)
            val fy = v - v.toInt()
            for (x in crop.left until crop.right) {
                val i = y * FRAME + x
                if (pixels[i] ushr 24 == 0) continue
                val u = ((x - crop.left + 0.5f) * sx - 0.5f).coerceIn(0f, SIDE - 1f)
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
}