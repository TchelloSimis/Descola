package com.tchello.descola

import android.content.Context
import android.graphics.Bitmap
import kotlin.math.roundToInt

/** Wire keys are stable across renames. Missing fx in a 1.0 Edit defaults to an empty stack. */
data class FilterStep(val key: String, val amount: Int, val end: Int? = null,
                      val seed: Int = 17, val enabled: Boolean = true) {
    internal fun strength(ms: Int, lastFrameMs: Int): Int {
        if (!enabled) return 0
        val until = end ?: return amount
        val fraction = ms.toFloat() / lastFrameMs.coerceAtLeast(1)
        return (amount + (until - amount) * fraction.coerceIn(0f, 1f)).roundToInt()
    }
}

internal val filterNames = linkedMapOf(
    "fry" to "Deep fry", "jpeg" to "JPEG", "mosh" to "Datamosh", "sort" to "Pixel sort",
    "vhs" to "VHS", "melt" to "Derreter", "fisheye" to "Olho de peixe",
    "dither" to "1 bit", "xerox" to "Xerox", "split" to "RGB", "heat" to "Térmico"
)

internal fun validateFilters(steps: List<FilterStep>, animated: Boolean) {
    require(steps.size <= filterNames.size && steps.distinctBy { it.key }.size == steps.size)
    for (step in steps) {
        require(step.key in filterNames && step.amount in 0..100 && (step.end == null || step.end in 0..100))
        require(animated || (step.key != "mosh" && step.end == null))
    }
}

// The temporal reference is a pure function of the requested timestamp, not the last frame
// played. Scrubbing and dropped previews stay reproducible.
internal fun applyFilters(image: Bitmap, edit: Edit, timeMs: Int, count: Int = frameCount(edit.motion),
                          reference: (Int) -> Bitmap): Bitmap {
    if (edit.fx.isEmpty()) return image
    // Normalize ramps against the final visible sample, not the end of the clip.
    val lastFrameMs = (count - 1) * edit.motion.durationMs / count
    for ((index, step) in edit.fx.withIndex()) {
        val strength = step.strength(timeMs, lastFrameMs)
        if (strength == 0) continue
        if (step.key != "mosh") {
            pixelFilter(image, step, strength, timeMs)
            continue
        }
        val m = edit.motion
        // Sample the same time grid as the main stream. Subtracting truncated
        // milliseconds misses cached frames at fractional intervals (e.g. 30 fps).
        val samples = frameCount(m)
        val indexNow = (timeMs * samples + m.durationMs / 2) / m.durationMs
        val lag = (1 + strength / 30).coerceAtMost(samples / 2)
        val priorTime = Math.floorMod(indexNow - lag, samples) * m.durationMs / samples
        val prior = reference(priorTime)
        try {
            for (i in 0 until index) {
                val before = edit.fx[i]
                val amount = before.strength(priorTime, lastFrameMs)
                if (amount > 0) pixelFilter(prior, before, amount, priorTime)
            }
            datamosh(image, prior, strength, timeMs, step.seed)
        } finally { prior.recycle() }
    }
    return image
}

/** Render the same composite (including manual and per-frame masks) for export and motion references. */
internal fun composite(context: Context, work: Work, frames: Frames, edit: Edit, mask: Bitmap?, ms: Int): Bitmap {
    val sourceMs = sourceTime(edit.motion, ms, work.sourceMs)
    val raw = frames.frame(sourceMs)
    try {
        val matte = if (mask != null && edit.mask.auto && work.animated && work.sourceMs > 0 && edit.mask.perFrame)
            FrameMasks.mask(context, work, sourceMs, raw, mask, edit.mask.detailed) else mask
        try { return Art.render(raw, edit, matte, ms, frames.outline) }
        finally { if (matte !== mask) matte?.recycle() }
    } finally { raw.recycle() }
}

private fun pixelFilter(image: Bitmap, step: FilterStep, amount: Int, time: Int) {
    when (step.key) {
        "split" -> splitChannels(image, amount)
        "heat" -> thermal(image, amount)
        else -> memePixels(image, step.key, amount, time, step.seed)
    }
}

private fun splitChannels(image: Bitmap, amount: Int) {
    val pixels = IntArray(512 * 512)
    image.getPixels(pixels, 0, 512, 0, 0, 512, 512)
    val span = 1 + amount * amount / 160
    val output = pixels.copyOf()
    for (y in 8..503) for (x in 8..503) {
        val i = y * 512 + x
        val original = pixels[i]
        if (original ushr 24 == 0) continue
        val r = pixels[y * 512 + (x - span).coerceAtLeast(0)]
        val b = pixels[y * 512 + (x + span).coerceAtMost(511)]
        output[i] = (original and 0xff00ff00.toInt()) or (r and 0xff0000) or (b and 255)
    }
    image.setPixels(output, 0, 512, 0, 0, 512, 512)
}

private fun thermal(image: Bitmap, amount: Int) {
    val stops = intArrayOf(0x050318, 0x262193, 0x0085f8, 0x03efbe, 0xfcfb0e, 0xfe452a, 0xfffff3)
    val levels = IntArray(256) { luma ->
        val exposure = (luma * (65 + amount) / 100 + amount / 4).coerceIn(0, 255)
        val at = exposure * (stops.size - 1)
        val a = stops[at / 255]
        val b = stops[minOf(at / 255 + 1, stops.lastIndex)]
        val t = at % 255
        fun channel(shift: Int) = (((a shr shift and 255) * (255 - t) + (b shr shift and 255) * t) / 255) shl shift
        channel(16) or channel(8) or channel(0)
    }
    val pixels = IntArray(512 * 512)
    image.getPixels(pixels, 0, 512, 0, 0, 512, 512)
    for (i in pixels.indices) {
        val c = pixels[i]
        if (c ushr 24 == 0) continue
        val luma = (77 * (c shr 16 and 255) + 150 * (c shr 8 and 255) + 29 * (c and 255)) ushr 8
        pixels[i] = (c and 0xff000000.toInt()) or levels[luma]
    }
    image.setPixels(pixels, 0, 512, 0, 0, 512, 512)
}