package com.tchello.descola

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.sqrt

internal sealed interface PreviewMode {
    data object Result : PreviewMode
    data object Original : PreviewMode
    data class Mask(val removedOpacity: Int) : PreviewMode
}

// Inverse of the encoder's integer timestamp i * duration / count, including
// fractional intervals: at 30 fps frame 1 already starts at 33 ms, not 34.
internal fun Motion.previewIndex(ms: Int, count: Int) =
    ((ms.coerceIn(0, durationMs - 1) + 1) * count - 1) / durationMs

/** A single edit, prepared in display order on the reader thread. Published images
 * are never mutated or recycled while Compose may still hold a display list. */
internal class PreviewBuffer(private val edit: Edit, private val mode: PreviewMode, private val work: Work? = null) {
    private fun visualKey(edit: Edit) = if (work == null) edit.visual() else edit.visual().forSource(work)
    private val key = visualKey(edit)
    @Volatile private var lastEdit = edit
    fun matches(other: Edit, view: PreviewMode): Boolean {
        if (mode != view) return false
        if (other === lastEdit) return true
        if (key != visualKey(other)) return false
        lastEdit = other
        return true
    }

    fun fullFrame(ms: Int): ImageBitmap? {
        if (side != 512) return null
        val index = edit.motion.previewIndex(ms, count)
        if (ms != index * edit.motion.durationMs / count) return null
        return get(index)
    }

    // Never pass the encoder a scaled image or an image still owned by Compose.
    fun copyForExport(ms: Int, grid: Int): Bitmap? {
        if (mode != PreviewMode.Result || grid != count) return null
        return fullFrame(ms)?.asAndroidBitmap()?.copy(Bitmap.Config.ARGB_8888, false)
    }

    private val count = frameCount(edit.motion)
    private val frames = AtomicReferenceArray<ImageBitmap>(count)
    private val side: Int
    var readyCount = 0
        private set

    init {
        // Reserve at most a quarter of the process heap, capped at 48 MiB. Only
        // playback may use smaller images; pause, gestures and export stay at 512.
        val budget = minOf(Runtime.getRuntime().maxMemory() / 4, 48L * 1024 * 1024)
        side = minOf(512, sqrt(budget.toDouble() / (count * 4)).toInt() / 4 * 4)
    }

    operator fun get(index: Int): ImageBitmap? = if (index in 0 until count) frames.get(index) else null

    fun put(index: Int, bitmap: Bitmap) {
        val display = if (side >= bitmap.width) bitmap else try {
            Bitmap.createScaledBitmap(bitmap, side, side, true)
        } finally { bitmap.recycle() }
        if (frames.getAndSet(index, display.asImageBitmap()) == null) readyCount++
    }
}
