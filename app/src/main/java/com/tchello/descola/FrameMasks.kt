package com.tchello.descola

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.IOException

/** The key is source time (not loop time): reversing a clip can reuse previous mattes.
 * This bounded cache lives only in the private working copy, never in an export. */
internal object FrameMasks {
    private const val MAX_BYTES = 24L * 1024 * 1024

    @Synchronized
    fun mask(context: Context, work: Work, sourceMs: Int, input: Bitmap, fallback: Bitmap, detailed: Boolean): Bitmap {
        val cache = File(work.dir, "mattes")
        val target = File(cache, if (detailed) "full-$sourceMs.png" else "$sourceMs.png")
        if (target.isFile) BitmapFactory.decodeFile(target.path)?.let { return it }
        val result = try { Cutout.predictFrame(context, input, detailed) } catch (_: IllegalArgumentException) {
            // On a completely flat frame the model has no subject. Keep the reference.
            return fallback
        }
        try {
            if (work.dir.isDirectory && (cache.isDirectory || cache.mkdir())) {
                val temp = File(cache, "render.part")
                try {
                    val done = temp.outputStream().buffered().use { result.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    if (done && temp.renameTo(target)) {
                        val entries = cache.listFiles().orEmpty()
                        var used = entries.sumOf { it.length() }
                        if (used > MAX_BYTES || entries.size > 300) {
                            for ((i, file) in entries.sortedBy { it.lastModified() }.withIndex()) {
                                if (used <= MAX_BYTES && entries.size - i <= 300) break
                                val bytes = file.length()
                                if (file.delete()) used -= bytes
                            }
                        }
                    }
                } finally { temp.delete() }
            }
        } catch (_: IOException) { /* A disposable cache must not abort a valid edit. */ }
        return result
    }
}
