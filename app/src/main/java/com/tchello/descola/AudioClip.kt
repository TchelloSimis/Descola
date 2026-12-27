package com.tchello.descola

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive

internal const val AUDIO_RATE = 48_000
internal const val AUDIO_LIMIT_MS = 10_000
internal const val AUDIO_MIN_MS = 100
internal const val PER_MS = AUDIO_RATE / 1000
internal class AudioProblem(message: String) : IllegalArgumentException(message)

/** Only one ten-second window is decoded, even for a long video. */
internal class AudioWindow(val file: String, val offsetMs: Int, val totalMs: Int, private val pcm: ShortArray) {
    val lengthMs = pcm.size / PER_MS
    val peaks = FloatArray((lengthMs + 9) / 10) { i ->
        var peak = 0
        for (j in i * 480 until min(pcm.size, (i + 1) * 480)) peak = maxOf(peak, abs(pcm[j].toInt()))
        peak / 32768f
    }

    fun contains(sound: Sound) = file == sound.file && sound.durationMs in AUDIO_MIN_MS..AUDIO_LIMIT_MS &&
        sound.startMs >= offsetMs &&
        sound.startMs.toLong() + sound.durationMs <= offsetMs.toLong() + lengthMs

    /** Identical sample selection and amplitude envelope for playback and export. */
    fun render(sound: Sound): ShortArray {
        val start = sound.startMs.toLong() - offsetMs
        if (start !in 0L until lengthMs.toLong() || sound.durationMs !in AUDIO_MIN_MS..AUDIO_LIMIT_MS ||
            !sound.volume.isFinite()) throw AudioProblem("Ajuste o corte do som e tente de novo.")
        val from = start.toInt() * PER_MS
        val size = min(sound.durationMs * PER_MS, pcm.size - from)
        if (size < AUDIO_MIN_MS * PER_MS) throw AudioProblem("Escolha um trecho de pelo menos 0,1 s.")
        return ShortArray(size) { i ->
            (pcm[from + i] * sound.gainAt(i, size)).toInt().coerceIn(-32768, 32767).toShort()
        }
    }
}

internal fun Sound.gainAt(index: Int, size: Int): Float {
    val ramp = min(250 * PER_MS, size / 2).coerceAtLeast(1)
    val distance = when {
        fadeIn && index < ramp -> index
        fadeOut && size - 1 - index < ramp -> size - 1 - index
        else -> ramp
    }
    return volume.coerceIn(0f, 2f) * distance / ramp
}

object AudioClip {
    /** Blocking. The destination is written only after encoding and checking the complete stream. */
    fun encode(work: Work, sound: Sound, out: File) {
        try {
            val clip = window(work, sound.file, sound.startMs)
            val samples = clip.render(sound)
            val ogg = encodeOpus(samples)
            out.writeBytes(ogg)
        } catch (e: AudioProblem) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException("Não foi possível salvar o som em Opus. Tente outro trecho ou remova o som.", e)
        }
    }

    // The exported Opus already includes the cut, gain and ramps. Some decoders
    // return the last packet's padding, so also enforce the saved selection length.
    internal fun exported(file: File, durationMs: Int, job: Job): ShortArray = track(file) { ex, format ->
        require(durationMs in AUDIO_MIN_MS..AUDIO_LIMIT_MS)
        val samples = decode(ex, format, 0, job)
        check(samples.isNotEmpty())
        if (samples.size > durationMs * PER_MS) samples.copyOf(durationMs * PER_MS) else samples
    }

    internal fun hasTrack(file: File) = runCatching { track(file) { _, _ -> true } }.getOrDefault(false)

    internal fun window(work: Work, name: String, startMs: Int, job: Job? = null): AudioWindow {
        val file = File(work.dir, name)
        if (name.isBlank() || '/' in name || '\\' in name || ".." in name ||
            file.canonicalFile.parentFile != work.dir.canonicalFile || !file.isFile) {
            throw AudioProblem("Som não encontrado. Escolha o arquivo de novo.")
        }
        try {
            return track(file) { ex, format ->
                val duration = (format.getLong(MediaFormat.KEY_DURATION, 0L) / 1000)
                    .coerceIn(0L, (Int.MAX_VALUE - AUDIO_LIMIT_MS).toLong()).toInt()
                val offset = startMs.coerceIn(0, (duration - AUDIO_LIMIT_MS).coerceAtLeast(0))
                val samples = decode(ex, format, offset, job)
                if (samples.size < AUDIO_MIN_MS * PER_MS) throw AudioProblem("Escolha um som de pelo menos 0,1 s.")
                AudioWindow(name, offset, maxOf(duration, offset + samples.size / PER_MS), samples)
            }
        } catch (e: Exception) {
            job?.ensureActive()
            if (e is AudioProblem) throw e
            throw AudioProblem("Não foi possível ler o som. Escolha outro áudio ou vídeo.")
        }
    }

    private inline fun <T> track(file: File, use: (MediaExtractor, MediaFormat) -> T): T {
        val ex = MediaExtractor()
        try {
            file.inputStream().use { ex.setDataSource(it.fd) }
            for (i in 0 until ex.trackCount) {
                val format = ex.getTrackFormat(i)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    ex.selectTrack(i)
                    return use(ex, format)
                }
            }
            throw AudioProblem("O arquivo não tem faixa de áudio. Escolha outro.")
        } finally {
            ex.release()
        }
    }

    private fun decode(ex: MediaExtractor, format: MediaFormat, offsetMs: Int, job: Job?): ShortArray {
        val origin = ex.sampleTime
        val startUs = offsetMs * 1000L
        // Give predictive codecs some pre-roll, then cut at the decoded sample, not the sync point.
        if (startUs > 250_000) ex.seekTo(origin + startUs - 250_000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val sink = MonoPcm(startUs)
        fun next(input: ByteBuffer): Long? {
            val pts = ex.sampleTime
            val bytes = ex.readSampleData(input, 0)
            if (bytes < 0) return null
            input.position(0).limit(bytes)
            ex.advance()
            return (pts - origin).coerceAtLeast(0L)
        }
        val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
        if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
            val buffer = ByteBuffer.allocateDirect(256 * 1024).order(ByteOrder.LITTLE_ENDIAN)
            val until = SystemClock.elapsedRealtime() + 15_000
            while (true) {
                job?.ensureActive()
                check(SystemClock.elapsedRealtime() < until)
                buffer.clear()
                val pts = next(buffer) ?: break
                if (sink.append(buffer, pts, format)) break
            }
        } else {
            var decoded = format
            runAudioCodec(format, encoding = false, job = job, input = ::next, onFormat = { decoded = it }) { data, info ->
                info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 &&
                    sink.append(data, info.presentationTimeUs, decoded)
            }
        }
        return sink.finish()
    }
}

/** Interleaved PCM to mono, with a continuous fractional resampling phase across buffers. */
private class MonoPcm(private val startUs: Long) {
    private val samples = ShortArray(AUDIO_LIMIT_MS * PER_MS)
    private var count = 0
    private var phase = 0
    private var previous = 0

    fun append(data: ByteBuffer, pts: Long, format: MediaFormat): Boolean {
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        require(rate in 8000..192000 && channels in 1..8)
        val encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        val stride = channels * when (encoding) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
            else -> throw AudioProblem("Formato de áudio incompatível. Escolha outro arquivo.")
        }
        if (count == 0 && pts < startUs) {
            val skip = ((startUs - pts) * rate + 500_000) / 1_000_000
            if (skip >= data.remaining() / stride) return false
            data.position(data.position() + skip.toInt() * stride)
        }
        while (data.remaining() >= stride) {
            var sum = 0
            repeat(channels) {
                sum += when (encoding) {
                    AudioFormat.ENCODING_PCM_16BIT -> data.short.toInt()
                    AudioFormat.ENCODING_PCM_FLOAT -> (data.float.coerceIn(-1f, 1f) * 32767).toInt()
                    AudioFormat.ENCODING_PCM_8BIT -> ((data.get().toInt() and 255) - 128) shl 8
                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> { data.get(); data.short.toInt() }
                    else -> data.int shr 16
                }
            }
            val value = sum / channels
            if (count == 0) previous = value else phase -= AUDIO_RATE
            while (phase <= 0) {
                samples[count++] = (value + (value - previous) * (phase.toFloat() / AUDIO_RATE)).toInt().toShort()
                if (count == samples.size) return true
                phase += rate
            }
            previous = value
        }
        return false
    }

    fun finish() = if (count == samples.size) samples else samples.copyOf(count)
}

/** Feed and drain without blocking on one side while the other has pending buffers. */
internal fun runAudioCodec(
    format: MediaFormat, encoding: Boolean, job: Job? = null,
    input: (ByteBuffer) -> Long?, onFormat: (MediaFormat) -> Unit,
    output: (ByteBuffer, MediaCodec.BufferInfo) -> Boolean
) {
    val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
    val codec = if (encoding) MediaCodec.createEncoderByType(mime) else MediaCodec.createDecoderByType(mime)
    try {
        codec.configure(format, null, null, if (encoding) MediaCodec.CONFIGURE_FLAG_ENCODE else 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        val until = SystemClock.elapsedRealtime() + 20_000
        var ended = false
        while (true) {
            job?.ensureActive()
            check(SystemClock.elapsedRealtime() < until)
            val slot = if (!ended) codec.dequeueInputBuffer(0) else -1
            if (slot >= 0) {
                val data = requireNotNull(codec.getInputBuffer(slot)).order(ByteOrder.LITTLE_ENDIAN)
                data.clear()
                val pts = input(data)
                ended = pts == null
                codec.queueInputBuffer(slot, 0, if (ended) 0 else data.limit(), pts ?: 0L,
                    if (ended) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
            }
            val index = codec.dequeueOutputBuffer(info, if (slot >= 0) 0L else 5000L)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) onFormat(codec.outputFormat)
            if (index < 0) continue
            try {
                if (info.size > 0) {
                    val data = requireNotNull(codec.getOutputBuffer(index)).order(ByteOrder.LITTLE_ENDIAN)
                    data.limit(info.offset + info.size).position(info.offset)
                    if (output(data, info)) break
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            } finally {
                codec.releaseOutputBuffer(index, false)
            }
        }
    } finally {
        codec.release()
    }
}
