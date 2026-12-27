package com.tchello.descola

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.util.LruCache
import java.io.DataInputStream
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val TRAY_SIZE = 96

fun writeTray(bitmap: Bitmap, out: File) {
    val tray = Bitmap.createBitmap(TRAY_SIZE, TRAY_SIZE, Bitmap.Config.ARGB_8888)
    try {
        val fit = Matrix().apply {
            setRectToRect(RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat()),
                RectF(0f, 0f, tray.width.toFloat(), tray.height.toFloat()), Matrix.ScaleToFit.CENTER)
        }
        Canvas(tray).drawBitmap(bitmap, fit, Paint(Paint.FILTER_BITMAP_FLAG))
        val saved = out.outputStream().use { tray.compress(Bitmap.CompressFormat.PNG, 100, it) }
        require(saved && out.length() in 1L..50_000L) { "Não foi possível gerar a capa. Escolha outra figurinha." }
    } finally {
        tray.recycle()
    }
}

// Os arquivos de uma revisão são imutáveis. Confira também o descritor que vai sair do app.
internal class VerifiedAsset(val file: File, val type: WhatsAsset, private val stamp: StructStat) {
    fun matches(stat: StructStat) = stamp.st_dev == stat.st_dev && stamp.st_ino == stat.st_ino &&
        stamp.st_size == stat.st_size && stamp.st_mtim == stat.st_mtim && stamp.st_ctim == stat.st_ctim

    fun current(fd: FileDescriptor? = null): Boolean = try {
        if (fd != null) matches(Os.fstat(fd))
        else OsConstants.S_ISDIR(Os.lstat(requireNotNull(file.parent)).st_mode) && matches(Os.lstat(file.path))
    } catch (_: ErrnoException) {
        false
    }
}

private val verified = LruCache<Pair<File, WhatsAsset>, VerifiedAsset>(10 * (30 * 2 + 1))

internal enum class WhatsAsset(val localName: String, val mime: String, val maxKb: Int, val requirement: String) {
    STILL("sticker.webp", "image/webp", 100, "imagem WebP estática de 512 × 512 px"),
    ANIMATED("sticker.webp", "image/webp", 500, "animação WebP de 512 × 512 px e até 10 s"),
    TRAY("tray.png", "image/png", 50, "capa PNG de 96 × 96 px"),
    SOUND("sound.opus", "audio/ogg", 256, "áudio Ogg Opus de até 10 s");

    fun checkedFile(dir: File, label: String): File = verify(dir, label).file

    fun verify(dir: File, label: String): VerifiedAsset {
        val file = File(dir, localName)
        try {
            require(OsConstants.S_ISDIR(Os.lstat(dir.path).st_mode))
            val stat = Os.lstat(file.path)
            require(OsConstants.S_ISREG(stat.st_mode) && stat.st_size in 1L..(maxKb * 1024L))
            val key = file to this
            verified.get(key)?.let { if (it.matches(stat)) return it }
            val asset = VerifiedAsset(file, this, stat)
            val bytes = ByteArray(stat.st_size.toInt())
            file.inputStream().use { input ->
                DataInputStream(input).readFully(bytes)
                require(asset.current(input.fd))
            }
            if (this == SOUND) checkOpus(bytes) else checkImage(bytes)
            verified.put(key, asset)
            return asset
        } catch (e: Exception) {
            throw IllegalArgumentException("$label: salve de novo. É necessário usar $requirement (até $maxKb KB).", e)
        }
    }

    private fun checkImage(data: ByteArray) {
        if (this != TRAY) checkWebp(data, this == ANIMATED)
        val size = if (this == TRAY) TRAY_SIZE else 512
        val source = ImageDecoder.createSource(ByteBuffer.wrap(data))
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            require(info.mimeType == mime && info.size.width == size && info.size.height == size)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (size == 512) decoder.setTargetSampleSize(4)
        }.recycle()
    }
}

private fun ByteArray.tag(at: Int, text: String) =
    at + text.length <= size && text.indices.all { this[at + it].toInt() == text[it].code }

// ImageDecoder decodes the first frame but does not expose the animation timing.
private fun checkWebp(data: ByteArray, animated: Boolean) {
    val bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    require(data.tag(0, "RIFF") && data.tag(8, "WEBP") && bytes.getInt(4) == data.size - 8)
    val animationFlag = data.tag(12, "VP8X") && (data[20].toInt() and 2) != 0
    require(animationFlag == animated)
    var at = 12
    var hasAnimation = false
    var frames = 0
    var totalMs = 0
    while (at < data.size) {
        val length = bytes.getInt(at + 4)
        require(length in 0..(data.size - at - 8))
        if (data.tag(at, "ANIM")) {
            require(animated && !hasAnimation && length == 6)
            hasAnimation = true
        } else if (data.tag(at, "ANMF")) {
            require(hasAnimation && length > 16)
            val ms = bytes.getInt(at + 8 + 12) and 0xffffff
            require(ms >= 8 && totalMs + ms <= 10_000)
            totalMs += ms
            frames++
        }
        at += 8 + length + (length and 1)
    }
    require(at == data.size && (!animated || frames >= 2))
}

// Ogg page boundaries come from the lacing table, not a search for "OggS" in compressed data.
private fun checkOpus(data: ByteArray) {
    val bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    require(data.size >= 47 && data.tag(28, "OpusHead"))
    val preSkip = bytes.getShort(38).toInt() and 0xffff
    val serial = bytes.getInt(14)
    var page = 0
    var at = 0
    var last = 0L
    while (at < data.size) {
        require(data.tag(at, "OggS") && data[at + 4].toInt() == 0)
        require(bytes.getInt(at + 14) == serial && bytes.getInt(at + 18) == page)
        val segments = data[at + 26].toInt() and 255
        val payload = at + 27 + segments
        var end = payload
        repeat(segments) { end += data[at + 27 + it].toInt() and 255 }
        val flags = data[at + 5].toInt()
        val finalPage = end == data.size
        require(end <= data.size && ((flags and 4) != 0) == finalPage)
        val granule = bytes.getLong(at + 6)
        when (page) {
            0 -> require(flags == 2 && segments == 1 && end >= 47 && granule == 0L)
            1 -> require(data.tag(payload, "OpusTags") && granule == 0L)
            else -> require(granule >= last || (!finalPage && granule == -1L))
        }
        if (granule >= 0) last = granule
        at = end
        page++
    }
    // The Ogg Opus clock is always 48 kHz, including streams with a different input rate.
    require(last - preSkip in 48L..480_000L)
}
