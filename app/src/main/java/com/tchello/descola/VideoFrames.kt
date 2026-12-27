package com.tchello.descola

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20.*
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

private const val REVERSE_US = 450_000L

/** Sequential reader. Only selected frames travel back from the GPU, already sticker-sized. */
internal class VideoFrames @JvmOverloads constructor(file: File, rate: Int = 30, auxiliary: Boolean = false) : Closeable {
    private class Output(val index: Int, val pts: Long)
    private class Thumb(val from: Long, val through: Long, val image: Bitmap)

    private val extractor = MediaExtractor()
    private lateinit var decoder: MediaCodec
    private lateinit var codecFormat: MediaFormat
    private lateinit var sink: VideoSurface
    private val info = MediaCodec.BufferInfo()
    private val cache = ArrayDeque<Thumb>()
    private val capacity = if (auxiliary) 6 else 16
    private val reverseWindow = minOf(REVERSE_US, (capacity - 1) * 1_000_000L / rate.coerceAtLeast(1))
    private var lastRequest = -1L
    private var origin = 0L
    private var lower = 0L
    private var pending: Output? = null
    private var inputEnded = false
    private var outputEnded = false
    private var closed = false

    init {
        try {
            open(file)
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun open(file: File) {
        file.inputStream().use { extractor.setDataSource(it.fd) }
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        }
        extractor.selectTrack(track)
        check(extractor.sampleTrackIndex == track)
        origin = extractor.sampleTime
        val format = extractor.getTrackFormat(track)
        sink = VideoSurface(format)
        // Apply container rotation once, after the decoder's crop / buffer transform.
        format.setInteger(MediaFormat.KEY_ROTATION, 0)
        when (format.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0)) {
            MediaFormat.COLOR_TRANSFER_HLG, MediaFormat.COLOR_TRANSFER_ST2084 ->
                format.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        // This is an offscreen consumer. Every buffer requested for rendering must
        // signal our SurfaceTexture before we release the next frame.
        format.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 0)
        codecFormat = format
        decoder = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
        decoder.configure(format, sink.surface, null, 0)
        decoder.start()
    }

    private fun cached(target: Long) = cache.lastOrNull { target in it.from..it.through }?.image

    // Read-only: even the seek direction and eviction order belong to the main stream.
    @Synchronized fun drawCached(canvas: Canvas, time: Int): Boolean {
        val image = cached(time * 1000L) ?: return false
        sink.draw(canvas, image)
        return true
    }

    @Synchronized fun draw(canvas: Canvas, time: Int) {
        check(!closed)
        val target = time.coerceAtLeast(0) * 1000L
        val image = cached(target) ?: decode(target)
        lastRequest = target
        sink.draw(canvas, image)
    }

    private fun decode(target: Long): Bitmap {
        val deadline = SystemClock.elapsedRealtime() + 2500
        val backwards = target < lower
        // The sync-point preroll stays fixed. A scrub jump needs only a small
        // correction window; reverse playback benefits from a full cache of frames.
        val seekFrom = if (backwards) target - REVERSE_US else target
        val keepFrom = when {
            !backwards -> target
            lastRequest - target in 1L..REVERSE_US -> target - reverseWindow
            else -> target - minOf(100_000L, reverseWindow)
        }
        if (backwards || target - lower > 1_000_000) {
            if (pending != null || outputEnded) {
                // Some codecs strand output buffers on flush while there is a held
                // lookahead frame. Start a fresh stream on discontinuities only.
                decoder.stop()
                decoder.configure(codecFormat, sink.surface, null, 0)
                decoder.start()
            }
            extractor.seekTo(origin + (seekFrom - 80_000).coerceAtLeast(0), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            check(extractor.sampleTrackIndex >= 0)
            lower = (extractor.sampleTime - origin).coerceIn(0, target)
            pending = null
            inputEnded = false
            outputEnded = false
        }
        // The extractor supplies decode order (possibly B-frames); only decoder output
        // establishes presentation order. One frame of lookahead gives nearest-PTS ranges
        // even for variable frame rates, without reading back skipped frames.
        var current = checkNotNull(pending ?: next(deadline))
        while (true) {
            val following = next(deadline)
            val through = if (following == null) Long.MAX_VALUE else {
                check(following.pts >= current.pts)
                current.pts + (following.pts - current.pts) / 2
            }
            val render = through >= keepFrom && through >= lower
            decoder.releaseOutputBuffer(current.index, render)
            pending = following
            if (render) {
                val reuse = if (cache.size >= capacity) cache.removeFirst().image else null
                cache.addLast(Thumb(lower, through, sink.read(reuse)))
            }
            lower = if (following == null) Long.MAX_VALUE else maxOf(lower, through + 1)
            if (through >= target) return cache.last().image
            current = checkNotNull(following)
        }
    }

    private fun next(deadline: Long): Output? {
        while (!outputEnded) {
            check(SystemClock.elapsedRealtime() < deadline) { "Video decode timeout" }
            val input = if (inputEnded) -1 else decoder.dequeueInputBuffer(0)
            if (input >= 0) {
                val buffer = checkNotNull(decoder.getInputBuffer(input))
                val bytes = extractor.readSampleData(buffer, 0)
                if (bytes < 0) {
                    decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputEnded = true
                } else {
                    decoder.queueInputBuffer(input, 0, bytes, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
            val index = decoder.dequeueOutputBuffer(info, if (input >= 0) 0L else 1000L)
            if (index < 0) continue
            outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                return Output(index, info.presentationTimeUs - origin)
            }
            decoder.releaseOutputBuffer(index, false)
        }
        return null
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        if (::decoder.isInitialized) runCatching { decoder.release() }
        runCatching { extractor.release() }
        if (::sink.isInitialized) sink.close()
        cache.forEach { it.image.recycle() }
        cache.clear()
    }
}

/** A private pbuffer, not a display surface. The reader may move between IO workers. */
private class VideoSurface(format: MediaFormat) : Closeable {
    private val rotation = format.getInteger(MediaFormat.KEY_ROTATION, 0)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val bounds: RectF
    private val width: Int
    private val height: Int
    private val pixels: ByteBuffer
    private val matrix = FloatArray(16)
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        rewind()
    }
    private val ready = Semaphore(0)
    private val callbacks = HandlerThread("VideoSurface")
    private val display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
    private var context = EGL_NO_CONTEXT
    private var buffer = EGL_NO_SURFACE
    private var transform = -1
    private lateinit var texture: SurfaceTexture
    lateinit var surface: Surface
        private set

    init {
        // The named KEY_CROP_* constants were added only in API 33.
        val w = format.getInteger("crop-right", format.getInteger(MediaFormat.KEY_WIDTH) - 1) + 1 -
            format.getInteger("crop-left", 0)
        val h = format.getInteger("crop-bottom", format.getInteger(MediaFormat.KEY_HEIGHT) - 1) + 1 -
            format.getInteger("crop-top", 0)
        require(w > 0 && h > 0 && rotation % 90 == 0)
        val aspect = w.toFloat() / h * format.getInteger(MediaFormat.KEY_PIXEL_ASPECT_RATIO_WIDTH, 1).coerceAtLeast(1) /
            format.getInteger(MediaFormat.KEY_PIXEL_ASPECT_RATIO_HEIGHT, 1).coerceAtLeast(1)
        val dx = minOf(240f, 240f * aspect)
        val dy = minOf(240f, 240f / aspect)
        bounds = RectF(256f - dx, 256f - dy, 256f + dx, 256f + dy)
        width = bounds.width().roundToInt().coerceAtLeast(1)
        height = bounds.height().roundToInt().coerceAtLeast(1)
        pixels = ByteBuffer.allocateDirect(width * height * 4)
        val version = IntArray(2)
        check(eglInitialize(display, version, 0, version, 1))
        try {
            val configs = arrayOfNulls<EGLConfig>(1)
            val attrs = intArrayOf(EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE)
            check(eglChooseConfig(display, attrs, 0, configs, 0, 1, IntArray(1), 0))
            val config = checkNotNull(configs[0])
            context = eglCreateContext(display, config, EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE), 0)
            check(context != EGL_NO_CONTEXT)
            buffer = eglCreatePbufferSurface(display, config, intArrayOf(EGL_WIDTH, width, EGL_HEIGHT, height, EGL_NONE), 0)
            check(buffer != EGL_NO_SURFACE)
            current { setup() }
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private inline fun current(block: () -> Unit) {
        val previous = eglGetCurrentContext()
        val owner = eglGetCurrentDisplay()
        val draw = eglGetCurrentSurface(EGL_DRAW)
        val read = eglGetCurrentSurface(EGL_READ)
        check(eglMakeCurrent(display, buffer, buffer, context))
        try { block() } finally {
            check(eglMakeCurrent(if (owner == EGL_NO_DISPLAY) display else owner, draw, read, previous))
        }
    }

    private fun setup() {
        val program = glCreateProgram()
        val status = IntArray(1)
        fun attach(type: Int, source: String) {
            val shader = glCreateShader(type)
            glShaderSource(shader, source)
            glCompileShader(shader)
            glGetShaderiv(shader, GL_COMPILE_STATUS, status, 0)
            check(status[0] != 0) { glGetShaderInfoLog(shader) }
            glAttachShader(program, shader)
            glDeleteShader(shader)
        }
        // glReadPixels starts at the bottom; make that the bitmap's top row. The
        // SurfaceTexture matrix separately accounts for producer flips and cropping.
        attach(GL_VERTEX_SHADER, """
            attribute vec2 position;
            uniform mat4 transform;
            varying mediump vec2 uv;
            void main() {
                gl_Position = vec4(position, 0.0, 1.0);
                vec2 p = position * vec2(0.5, -0.5) + 0.5;
                uv = (transform * vec4(p, 0.0, 1.0)).xy;
            }
        """)
        attach(GL_FRAGMENT_SHADER, """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying mediump vec2 uv;
            uniform samplerExternalOES video;
            void main() { gl_FragColor = vec4(texture2D(video, uv).rgb, 1.0); }
        """)
        glBindAttribLocation(program, 0, "position")
        glLinkProgram(program)
        glGetProgramiv(program, GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { glGetProgramInfoLog(program) }
        glUseProgram(program)
        transform = glGetUniformLocation(program, "transform")
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, quad)
        glEnableVertexAttribArray(0)
        glViewport(0, 0, width, height)
        val id = IntArray(1)
        glGenTextures(1, id, 0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, id[0])
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        check(glGetError() == GL_NO_ERROR)
        texture = SurfaceTexture(id[0])
        callbacks.start()
        texture.setOnFrameAvailableListener({ ready.release() }, Handler(callbacks.looper))
        surface = Surface(texture)
    }

    fun read(reuse: Bitmap?): Bitmap {
        check(ready.tryAcquire(750, TimeUnit.MILLISECONDS)) { "Video surface timeout" }
        current {
            texture.updateTexImage()
            texture.getTransformMatrix(matrix)
            glUniformMatrix4fv(transform, 1, false, matrix, 0)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            pixels.rewind()
            glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
            check(glGetError() == GL_NO_ERROR)
        }
        // The shader writes alpha 1 everywhere. Only the outer 512px canvas has
        // transparent margins; the cached video rectangle can use an opaque blit.
        val frame = reuse ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false)
        pixels.rewind()
        frame.copyPixelsFromBuffer(pixels)
        return frame
    }

    fun draw(canvas: Canvas, image: Bitmap) {
        if (rotation == 0) return canvas.drawBitmap(image, null, bounds, paint)
        val save = canvas.save()
        try {
            canvas.rotate(rotation.toFloat(), 256f, 256f)
            canvas.drawBitmap(image, null, bounds, paint)
        } finally { canvas.restoreToCount(save) }
    }

    override fun close() {
        if (::surface.isInitialized) surface.release()
        if (::texture.isInitialized) texture.release()
        callbacks.quit()
        if (buffer != EGL_NO_SURFACE) eglDestroySurface(display, buffer)
        if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context)
        eglTerminate(display)
    }
}
