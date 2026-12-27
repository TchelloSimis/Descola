package com.tchello.descola

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val LOOKAHEAD_MS = 160
private const val MAX_PICTURES = 6
private class Picture(val image: ImageBitmap, val endMs: Long)

/** Frame boundaries in output time, including zero and the exclusive end. */
internal class PreviewTimeline(val boundaries: IntArray) {
    val duration = boundaries.last()
    val count = boundaries.lastIndex

    init {
        require(duration in 1..AUDIO_LIMIT_MS && boundaries.first() == 0)
        require((0 until count).all { boundaries[it] < boundaries[it + 1] })
    }

    fun indexAt(ms: Int) = boundaries.indexOfLast { it <= ms }

    // The source supplies consecutive pictures or null while rendering. Never
    // submit PCM past the last contiguous picture, including over a loop seam.
    suspend fun play(
        context: Context, start: Int, sound: ShortArray?, current: () -> Boolean,
        frame: (Int) -> ImageBitmap?, present: (Int, ImageBitmap) -> Unit
    ) {
        require(start in 0 until duration)
        var next = indexAt(start)
        var readyUntil = start.toLong()
        var position = readyUntil
        val pictures = ArrayDeque<Picture>(MAX_PICTURES)
        fun primed() = pictures.size == MAX_PICTURES || readyUntil - position >= LOOKAHEAD_MS
        fun prepare() {
            while (!primed()) {
                val image = frame(next) ?: break
                readyUntil += boundaries[next + 1] - readyUntil % duration
                pictures.addLast(Picture(image, readyUntil))
                next = (next + 1) % count
            }
        }
        suspend fun display(output: PreviewOutput?) {
            var previous = withFrameMillis { it }
            while (current()) {
                val now = withFrameMillis { it }
                if (!current()) return
                // With sound, vsync only schedules drawing; time comes from the
                // device, not from wall time or the number of samples submitted.
                position = output?.positionMs() ?: minOf(readyUntil, position + (now - previous).coerceAtLeast(0))
                previous = now
                while (pictures.isNotEmpty() && pictures.first().endMs <= position) pictures.removeFirst()
                prepare()
                pictures.firstOrNull()?.let { present((position % duration).toInt(), it.image) }
                output?.feed(readyUntil)
            }
        }
        if (sound == null) return display(null)
        // Wait for a short runway before requesting focus. A slow first render
        // neither eats the start of the soundtrack nor leaves the canvas blank.
        while (current()) {
            prepare()
            pictures.firstOrNull()?.let { present(start, it.image) }
            if (primed()) break
            withFrameMillis { }
        }
        if (current()) withPreviewOutput(context, sound.copyOf(duration * PER_MS), start) { display(it) }
    }
}

private data class EditorRun(val edit: Edit, val mode: PreviewMode, val sound: Sound?)

private fun EditorSession.runRequest(): EditorRun? {
    if (!work.animated || !playing || busy || !hasPreview || problem != null || seeking ||
        live != null || writing != null || tool == Tool.Sound || tool == Tool.Tags) return null
    return EditorRun(edit, mode, edit.sound.takeUnless { previewMuted })
}

@Composable
internal fun EditorPlayback(s: EditorSession, rendering: Boolean) {
    if (!rendering) return
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val window = LocalWindowInfo.current
    // Automatic playback triggered by an edit must not replay a previous take.
    DisposableEffect(s, s.saved, s.tool, s.original) {
        onDispose { s.previewMuted = true }
    }
    LifecycleResumeEffect(s) {
        val job = scope.launch {
            snapshotFlow { if (window.isWindowFocused) s.runRequest() else null }.collectLatest { run ->
                if (!window.isWindowFocused) s.previewMuted = true
                // This flag asks the renderer to fill the buffer. Don't wait for
                // a buffer (or for sequence, which depends on it) before setting it.
                s.presenting = run != null
                if (run == null) return@collectLatest
                fun current() = window.isWindowFocused && s.sequence && s.runRequest() == run
                try {
                    val m = run.edit.motion
                    val count = frameCount(m)
                    val timeline = PreviewTimeline(IntArray(count + 1) { it * m.durationMs / count })
                    val samples = run.sound?.let { sound ->
                        withContext(Dispatchers.IO) {
                            AudioClip.window(s.work, sound.file, sound.startMs, coroutineContext.job).render(sound)
                        }
                    }
                    timeline.play(context, s.time.coerceIn(0, m.durationMs - 1), samples, ::current,
                        frame = { index -> s.playback?.takeIf { it.matches(s.edit, s.mode) }?.get(index) }
                    ) { ms, image ->
                        if (s.preview !== image) s.preview = image
                        s.time = ms
                    }
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (current()) {
                        s.previewMuted = true
                        s.playing = false
                        s.warning = (e as? AudioProblem)?.message ?: "Não foi possível reproduzir a prévia."
                    }
                }
            }
        }
        onPauseOrDispose {
            job.cancel()
            s.presenting = false
            s.previewMuted = true
        }
    }
}
