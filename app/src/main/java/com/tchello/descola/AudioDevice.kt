package com.tchello.descola

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job

private fun pcmFormat(channels: Int) = AudioFormat.Builder()
    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(AUDIO_RATE).setChannelMask(channels).build()

/** Called on IO only after a direct request; keep the microphone inside this cancellable operation. */
internal suspend fun recordVoice(context: Context, file: File, stop: Deferred<Unit>, progress: (Int) -> Unit) {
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

internal suspend fun playAudio(context: Context, samples: ShortArray, progress: (Int) -> Unit) {
    val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    val manager = requireNotNull(context.getSystemService(AudioManager::class.java))
    val job = currentCoroutineContext().job
    val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes).setOnAudioFocusChangeListener { if (it < 0) job.cancel() }.build()
    if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
        throw AudioProblem("Não foi possível reproduzir agora. Tente novamente.")
    }
    try {
        val player = AudioTrack.Builder().setAudioAttributes(attributes)
            .setAudioFormat(pcmFormat(AudioFormat.CHANNEL_OUT_MONO))
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
        try {
            check(player.write(samples, 0, samples.size) == samples.size)
            job.ensureActive()
            player.play()
            val until = SystemClock.elapsedRealtime() + samples.size / PER_MS + 1000
            while (player.playbackHeadPosition < samples.size && SystemClock.elapsedRealtime() < until) {
                progress(player.playbackHeadPosition / PER_MS)
                delay(25)
            }
        } finally {
            player.release()
        }
    } finally {
        manager.abandonAudioFocusRequest(focus)
    }
}
