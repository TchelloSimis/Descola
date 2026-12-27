package com.tchello.descola

import android.animation.ValueAnimator
import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlin.math.roundToInt

// Export may merge adjacent pictures and change the frame count to fit the
// sticker. Neither edit.motion.fps nor an average delay describes this file.
private fun File.timeline(): PreviewTimeline {
    require(length() in 1..512_000L)
    val data = readBytes()
    val times = arrayListOf(0)
    data.chunks { type, p, size ->
        if (type == "ANMF") {
            require(size >= 24)
            val delay = data.le(p + 12, 3)
            require(delay in 1..AUDIO_LIMIT_MS - times.last())
            times += times.last() + delay
        }
    }
    return PreviewTimeline(times.toIntArray())
}

private enum class Transport { Paused, Silent, Audible, Listen }

internal class StickerPlayback(private val sticker: Sticker, private val animated: Boolean) {
    var playing by mutableStateOf(animated && ValueAnimator.areAnimatorsEnabled())
        private set
    var audible by mutableStateOf(false)
        private set
    var listening by mutableStateOf(false)
        private set
    var picture by mutableStateOf<ImageBitmap?>(null)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var duration by mutableIntStateOf(sticker.edit.motion.durationMs)
        private set
    var position by mutableIntStateOf(0)
        private set

    fun seek(value: Float) {
        listening = false
        playing = false
        position = value.roundToInt().coerceIn(0, duration - 1)
    }

    fun togglePlay() {
        listening = false
        playing = !playing
    }

    fun toggleSound() {
        listening = false
        audible = !audible
        if (audible) {
            // The visual autoplay may already be in the silent tail of the loop.
            if (playing) position = 0 // Keep a deliberate pause/seek position.
            playing = true
        }
    }

    fun toggleListen() {
        playing = false
        audible = false
        listening = !listening
    }

    fun interrupt() {
        audible = false
        listening = false
    }

    suspend fun observe(context: Context, active: () -> Boolean) {
        val dir = assetsFor(context, sticker)
        fun transport() = when {
            !active() -> null
            listening -> Transport.Listen
            !playing -> Transport.Paused
            audible -> Transport.Audible
            else -> Transport.Silent
        }
        snapshotFlow { transport() }.collectLatest { mode ->
            if (mode == null) {
                interrupt()
                return@collectLatest
            }
            val file = File(dir, "sticker.webp")
            try {
                if (mode == Transport.Paused) {
                    if (animated) paused(file) { transport() == mode }
                    return@collectLatest
                }
                problem = null
                val pcm = if (mode == Transport.Silent) null else withContext(Dispatchers.IO) {
                    val sound = requireNotNull(sticker.edit.sound)
                    AudioClip.exported(File(dir, "sound.opus"), sound.durationMs, coroutineContext.job)
                }
                if (transport() != mode) return@collectLatest
                if (mode == Transport.Listen) {
                    withContext(Dispatchers.IO) { playAudio(context, checkNotNull(pcm)) {} }
                    listening = false
                } else {
                    animate(context, file, pcm) { transport() == mode }
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (transport() != mode) return@collectLatest
                playing = false
                interrupt()
                problem = (e as? AudioProblem)?.message ?: if (mode == Transport.Silent || mode == Transport.Paused)
                    "Não foi possível animar a figurinha." else "Não foi possível reproduzir o som."
            }
        }
    }

    // Keep one reader while scrubbing. Only the newest requested position may
    // replace the paused picture, even if a previous decode finishes late.
    private suspend fun paused(file: File, current: () -> Boolean) = withContext(Dispatchers.IO) {
        Frames(file, sticker = true).use { frames ->
            require(frames.durationMs in 1..AUDIO_LIMIT_MS)
            withContext(Dispatchers.Main.immediate) { if (current()) duration = frames.durationMs }
            snapshotFlow { position }.conflate().collect { ms ->
                val image = frames.frame(ms).asImageBitmap()
                withContext(Dispatchers.Main.immediate) {
                    if (current() && position == ms) picture = image
                }
            }
        }
    }

    private suspend fun animate(context: Context, file: File, pcm: ShortArray?, current: () -> Boolean) = coroutineScope {
        val timeline = withContext(Dispatchers.IO) { file.timeline() }
        duration = timeline.duration
        val start = position.coerceIn(0, duration - 1)
        // A single sequential reader, back-pressured by the display queue. Only
        // very short animations can keep a complete loop of 512px pictures.
        val decoded = Channel<ImageBitmap>(1)
        val reader = launch(Dispatchers.IO) {
            Frames(file, sticker = true).use { frames ->
                check(frames.durationMs == timeline.duration)
                val cache = if (timeline.count <= 6) arrayOfNulls<ImageBitmap>(timeline.count) else null
                var index = timeline.indexAt(start)
                while (isActive) {
                    val image = cache?.get(index) ?: frames.frame(timeline.boundaries[index]).asImageBitmap()
                    cache?.set(index, image)
                    decoded.send(image)
                    index = (index + 1) % timeline.count
                }
            }
        }
        try {
            timeline.play(context, start, pcm, current, frame = { decoded.tryReceive().getOrNull() }) { ms, image ->
                position = ms
                picture = image
            }
        } finally { reader.cancel() }
    }
}

@Composable
internal fun rememberStickerPlayback(sticker: Sticker, animated: Boolean, active: () -> Boolean): StickerPlayback {
    val state = remember(sticker.id, sticker.revision) { StickerPlayback(sticker, animated) }
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val available by rememberUpdatedState(active)
    LifecycleResumeEffect(state) {
        val job = scope.launch { state.observe(context) { available() } }
        onPauseOrDispose { job.cancel(); state.interrupt() }
    }
    return state
}
