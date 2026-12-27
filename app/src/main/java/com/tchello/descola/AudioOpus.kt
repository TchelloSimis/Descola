package com.tchello.descola

import android.media.MediaCodec
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

private const val OPUS_FRAME = 960 // 20 ms at 48 kHz
private const val FILE_LIMIT = 256_000

/** Use the platform Opus encoder, but count decoded samples rather than muxing codec PTS.
 * Ogg granules are packet END positions, including encoder delay (RFC 7845 §4). */
internal fun encodeOpus(samples: ShortArray): ByteArray {
    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, AUDIO_RATE, 1).apply {
        setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, OPUS_FRAME * 2)
    }
    // An extra zero frame drains the lookahead even on encoders that don't pad on EOS.
    val padded = samples.copyOf(((samples.size + OPUS_FRAME - 1) / OPUS_FRAME + 1) * OPUS_FRAME)
    var offset = 0
    var head: ByteArray? = null
    val packets = mutableListOf<ByteArray>()
    var bytes = 0
    runAudioCodec(format, encoding = true, input = { buffer ->
        if (offset == padded.size) null else {
            val pts = offset * 1_000_000L / AUDIO_RATE
            buffer.asShortBuffer().put(padded, offset, OPUS_FRAME)
            buffer.limit(OPUS_FRAME * 2)
            offset += OPUS_FRAME
            pts
        }
    }, onFormat = { head = it.getByteBuffer("csd-0")?.let(::opusHead) ?: head }) { data, info ->
        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
            head = opusHead(data) ?: head
        } else {
            bytes += data.remaining()
            check(bytes <= FILE_LIMIT && packets.size < 1024)
            packets += ByteArray(data.remaining()).also { data.get(it) }
        }
        false
    }
    val header = requireNotNull(head)
    val preSkip = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getShort(10).toInt() and 65535
    // Some phone extractors report the last granule as duration without subtracting pre-skip.
    val end = minOf(samples.size + preSkip, AUDIO_RATE * 10)
    val stream = OggStream()
    stream.page(header, 0, 2)
    val vendor = "Descola".toByteArray()
    val tags = ByteBuffer.allocate(16 + vendor.size).order(ByteOrder.LITTLE_ENDIAN)
        .put("OpusTags".toByteArray()).putInt(vendor.size).put(vendor).putInt(0).array()
    stream.page(tags, 0, 0)
    var granule = 0
    for (packet in packets) {
        granule += packetSamples(packet)
        val last = granule >= end
        stream.page(packet, minOf(granule, end), if (last) 4 else 0)
        if (last) return stream.bytes.toByteArray()
    }
    throw AudioProblem("O codificador interrompeu o som. Tente um trecho menor.")
}

// Android may supply either bare OpusHead or the unified AOPUSHDR / AOPUSDLY / AOPUSPRL CSD.
private fun opusHead(buffer: ByteBuffer): ByteArray? {
    val magic = "OpusHead".toByteArray()
    for (i in buffer.position()..buffer.limit() - 19) {
        if (magic.indices.all { buffer.get(i + it) == magic[it] }) {
            if (buffer.get(i + 9).toInt() != 1 || buffer.get(i + 18).toInt() != 0) return null
            return ByteArray(19) { buffer.get(i + it) }
        }
    }
    return null
}

private fun packetSamples(data: ByteArray): Int {
    val toc = data[0].toInt() and 255
    val config = toc ushr 3
    val perFrame = when {
        config >= 16 -> 120 shl (config and 3)
        config >= 12 -> 480 shl (config and 1)
        (config and 3) == 3 -> 2880
        else -> 480 shl (config and 3)
    }
    val count = when (toc and 3) {
        0 -> 1
        3 -> data[1].toInt() and 63
        else -> 2
    }
    return (count * perFrame).also { require(it in 120..5760) }
}

/** One complete packet per page, including a zero terminator for exact multiples of 255. */
private class OggStream {
    val bytes = ByteArrayOutputStream()
    private val serial = Random.nextInt()
    private var sequence = 0

    fun page(packet: ByteArray, granule: Int, flags: Int) {
        val segments = packet.size / 255 + 1
        require(segments <= 255)
        val page = ByteBuffer.allocate(27 + segments + packet.size).order(ByteOrder.LITTLE_ENDIAN)
        page.put("OggS".toByteArray()).put(0).put(flags.toByte()).putLong(granule.toLong())
            .putInt(serial).putInt(sequence++).putInt(0).put(segments.toByte())
        repeat(segments - 1) { page.put(255.toByte()) }
        page.put((packet.size % 255).toByte()).put(packet)
        // Ogg uses an unreflected CRC with zero initial value and no final XOR.
        var crc = 0
        for (byte in page.array()) {
            crc = crc xor (byte.toInt() shl 24)
            repeat(8) { crc = (crc shl 1) xor (if (crc < 0) 0x04c11db7 else 0) }
        }
        page.putInt(22, crc)
        if (bytes.size() + page.capacity() > FILE_LIMIT) throw AudioProblem("O som passou de 256 KB. Encurte o trecho.")
        bytes.write(page.array())
    }
}
