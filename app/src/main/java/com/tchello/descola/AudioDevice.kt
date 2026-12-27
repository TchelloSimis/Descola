package com.tchello.descola

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job

private fun pcmFormat(channels: Int) = AudioFormat.Builder()
    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(AUDIO_RATE).setChannelMask(channels).build()

/** Called on IO only after a direct request; keep the microphone inside this cancellable operation. */
internal suspend fun recordVoice(context: Context, file: File, stop: Deferred<Unit>, progress: (Int) -> Unit) =
    withAudioFocus(context, recording = true) { capture(context, file, stop, progress) }

private suspend fun capture(context: Context, file: File, stop: Deferred<Unit>, progress: (Int) -> Unit) {
    if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
        throw AudioProblem("Permita o uso do microfone para gravar.")
    }
    val pcm = ShortArray(AUDIO_LIMIT_MS * PER_MS)
    var count = 0
    val recorder = AudioRecord.Builder()
        .setAudioSource(MediaRecorder.AudioSource.MIC)
        .setAudioFormat(pcmFormat(AudioFormat.CHANNEL_IN_MONO))
        .setBufferSizeInBytes(AUDIO_RATE / 2) // 250 ms of headroom for scheduling jitter
        .build()
    try {
        currentCoroutineContext().ensureActive()
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        val started = SystemClock.elapsedRealtime()
        while (!stop.isCompleted && count < pcm.size) {
            currentCoroutineContext().ensureActive()
            val n = recorder.read(pcm, count, minOf(4800, pcm.size - count), AudioRecord.READ_NON_BLOCKING)
            check(n >= 0)
            count += n
            progress(count / PER_MS)
            val elapsed = SystemClock.elapsedRealtime() - started
            if (elapsed > AUDIO_LIMIT_MS + 300) break
            if (elapsed > count / PER_MS + 1500) throw AudioProblem("O microfone parou de responder. Tente gravar de novo.")
            if (count < pcm.size) delay(20)
        }
    } finally {
        recorder.release()
    }
    currentCoroutineContext().ensureActive()
    if (count < AUDIO_MIN_MS * PER_MS) throw AudioProblem("Gravação muito curta. Tente de novo.")
    if (pcm.all { it.toInt() == 0 }) throw AudioProblem("O microfone não captou som. Verifique o acesso e grave de novo.")
    // Lossless, independently editable source; Opus compression happens just once, on export.
    val data = ByteBuffer.allocate(44 + count * 2).order(ByteOrder.LITTLE_ENDIAN)
    data.put("RIFF".toByteArray()).putInt(36 + count * 2).put("WAVEfmt ".toByteArray())
        .putInt(16).putShort(1).putShort(1).putInt(AUDIO_RATE).putInt(AUDIO_RATE * 2)
        .putShort(2).putShort(16).put("data".toByteArray()).putInt(count * 2)
    data.asShortBuffer().put(pcm, 0, count)
    file.writeBytes(data.array())
}

// Wait for the previous device to be released, including when switching directly
// from a preview to recording. A lost focus cancels only this use, never its owner.
private val device = Mutex()

private suspend fun withAudioFocus(
    context: Context, recording: Boolean = false, use: suspend (AudioAttributes) -> Unit
) = device.withLock {
    val manager = requireNotNull(context.getSystemService(AudioManager::class.java))
    val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    try {
        coroutineScope {
            val owner = coroutineContext.job
            val gain = if (recording) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            val focus = AudioFocusRequest.Builder(gain).setAudioAttributes(attributes)
                .setWillPauseWhenDucked(true).setOnAudioFocusChangeListener { if (it < 0) owner.cancel() }.build()
            if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                throw AudioProblem("Som indisponível no momento. Tente de novo.")
            }
            try {
                owner.ensureActive()
                use(attributes)
            } finally { manager.abandonAudioFocusRequest(focus) }
        }
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        throw AudioProblem(if (recording) "Gravação interrompida." else "Som interrompido.")
    }
}

internal suspend fun playAudio(context: Context, samples: ShortArray, progress: (Int) -> Unit) =
    withAudioFocus(context) { attributes ->
        val player = AudioTrack.Builder().setAudioAttributes(attributes)
            .setAudioFormat(pcmFormat(AudioFormat.CHANNEL_OUT_MONO))
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
        try {
            check(player.write(samples, 0, samples.size) == samples.size)
            currentCoroutineContext().ensureActive()
            player.play()
            val until = SystemClock.elapsedRealtime() + samples.size / PER_MS + 1500
            while (player.playbackHeadPosition < samples.size) {
                check(SystemClock.elapsedRealtime() < until)
                progress(player.playbackHeadPosition / PER_MS)
                delay(25)
            }
        } finally { player.release() }
    }

/** Stream only the part of the loop for which we actually have pictures. All
 * positions are absolute sample counts from play/seek, even across loop seams. */
internal class PreviewOutput(private val track: AudioTrack, private val pcm: ShortArray, startMs: Int) {
    private val offset = startMs * PER_MS
    private val stamp = AudioTimestamp()
    private var written = 0L
    private var played = 0L
    private var lastProgress = SystemClock.elapsedRealtime()

    fun feed(untilMs: Long) {
        val limit = minOf(untilMs * PER_MS - offset, played + 200 * PER_MS)
        while (written < limit) {
            val from = ((offset + written) % pcm.size).toInt()
            val n = minOf(pcm.size - from, (limit - written).toInt())
            val sent = track.write(pcm, from, n, AudioTrack.WRITE_NON_BLOCKING)
            check(sent >= 0)
            written += sent
            if (sent < n) break
        }
        if (written > 0 && track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
    }

    // Extend the track's wrapping 32-bit counter relative to the bounded queue.
    private fun absolute(counter: Long) = written - ((written - counter) and 0xffff_ffffL)

    fun positionMs(): Long {
        if (written == 0L) return (offset / PER_MS).toLong()
        val head = absolute(track.playbackHeadPosition.toLong())
        // Prefer the presentation timestamp (includes route latency). During
        // warmup or a route change only the hardware read head may be available.
        val position = if (track.getTimestamp(stamp)) {
            val us = (System.nanoTime() - stamp.nanoTime) / 1000
            minOf(head, absolute(stamp.framePosition) + us * AUDIO_RATE / 1_000_000)
        } else head
        val now = SystemClock.elapsedRealtime()
        if (position > played || written - played < 20 * PER_MS) lastProgress = now
        check(now - lastProgress < 2000)
        played = maxOf(played, position)
        return (offset + played) / PER_MS
    }
}

internal suspend fun withPreviewOutput(
    context: Context, pcm: ShortArray, startMs: Int, play: suspend (PreviewOutput) -> Unit
) = withAudioFocus(context) { attributes ->
    var player: AudioTrack? = null
    try {
        withContext(Dispatchers.IO) {
            // Assign before returning across the cancellable dispatcher boundary.
            player = AudioTrack.Builder().setAudioAttributes(attributes)
                .setAudioFormat(pcmFormat(AudioFormat.CHANNEL_OUT_MONO))
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(200 * PER_MS * 2).build()
        }
        val track = checkNotNull(player)
        track.setStartThresholdInFrames(1)
        play(PreviewOutput(track, pcm, startMs))
    } finally {
        player?.let { track ->
            // stop() alone drains queued sound after a seek or a page change.
            try { track.pause(); track.flush() } finally { track.release() }
        }
    }
}
