package com.tchello.descola

import android.content.Context
import android.graphics.BitmapFactory
import com.google.gson.Gson
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val MIB = 1024L * 1024
private const val MAX_ALBUM = 512 * MIB
private const val MAX_MANIFEST = 8 * MIB
private const val TOO_LARGE = "A cópia é grande demais. Separe as figurinhas em pacotes menores."
private const val NO_SPACE = "Libere espaço no aparelho antes de restaurar a cópia."
private const val INVALID_ARCHIVE = "Cópia incompleta ou de outro aplicativo."
private const val CLIP = "clip.media"
private val audioName = Regex("[A-Za-z0-9_-]{1,128}\\.(media|wav)")

private data class Album(val schema: Int, val name: String, val author: String, val animated: Boolean,
                         val cover: Int, val list: List<Piece>)
private data class Piece(val edit: Edit, val favorite: Boolean, val hasMatte: Boolean = false)
private data class Original(val key: String, val file: File, val bytes: Long)

private inline fun Piece.originals(visit: (key: String, file: String, limit: Long) -> Unit) {
    visit("source", "source", 256 * MIB)
    if (hasMatte || edit.mask.auto) visit("mask.png", "mask.png", 2 * MIB)
    val sound = edit.sound
    if (sound != null && sound.file != "source") visit("audio", sound.file, 64 * MIB)
}

// Read to EOF only on success. One extra byte detects overflow even without ZIP sizes.
private inline fun InputStream.copyEntry(out: OutputStream, limit: Long, space: (Long) -> Long = { Long.MAX_VALUE }): Long {
    val buffer = ByteArray(65536)
    var copied = 0L
    var room = 0L
    while (true) {
        val n = read(buffer, 0, minOf(buffer.size.toLong(), limit - copied + 1).toInt())
        if (n < 0) break
        require(n > 0 && copied + n <= limit) { TOO_LARGE }
        if (room < n) {
            room = minOf(4 * MIB, space(copied))
            require(room >= n) { NO_SPACE }
        }
        out.write(buffer, 0, n)
        copied += n
        room -= n
    }
    require(copied > 0) { INVALID_ARCHIVE }
    return copied
}

/** An editable backup contains originals. It is never served by the sticker provider. */
internal fun backup(c: Context, pack: Pack, target: OutputStream) {
    val pieces = pack.stickers.map { Piece(it.edit, it.favorite, File(assetsFor(c, it), "mask.png").isFile) }
    val schema = when {
        pieces.any { it.edit.mask.run { continuous || hints.isNotEmpty() || (it.hasMatte && !auto) } } -> 3
        pieces.any { it.edit.fx.isNotEmpty() } -> 2
        else -> 1
    }
    val album = Album(schema, pack.name, pack.author, pack.animated, pack.stickers.indexOfFirst { it.id == pack.coverId },
        pieces).checked()
    val json = Gson().toJson(album).toByteArray()
    require(json.size <= MAX_MANIFEST) { "Há traços demais para a cópia. Separe em dois pacotes." }
    val originals = buildList {
        pack.stickers.forEachIndexed { index, s ->
            val dir = assetsFor(c, s)
            pieces[index].originals { key, name, limit ->
                val file = File(dir, name)
                val bytes = file.length()
                require(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && bytes > 0) { INVALID_ARCHIVE }
                require(bytes <= limit) { TOO_LARGE }
                add(Original("$index/$key", file, bytes))
            }
        }
    }
    require(json.size + originals.sumOf { it.bytes } <= MAX_ALBUM) { TOO_LARGE }
    ZipOutputStream(target.buffered()).use { zip ->
        zip.putNextEntry(ZipEntry("album.json")); zip.write(json); zip.closeEntry()
        for ((key, file, bytes) in originals) {
            zip.putNextEntry(ZipEntry(key))
            require(file.inputStream().use { it.copyEntry(zip, bytes) } == bytes) { INVALID_ARCHIVE }
            zip.closeEntry()
        }
    }
}

private fun Album.checked(): Album {
    require(schema in 1..3 && list.size <= 30 && (cover == -1 || cover in list.indices)) { INVALID_ARCHIVE }
    require(name.isNotBlank() && name.length <= 128 && author.isNotBlank() && author.length <= 128)
    return copy(list = list.map { piece ->
        require(schema >= 2 || piece.edit.fx.isEmpty()) { INVALID_ARCHIVE }
        val mask = piece.edit.mask
        if (schema < 3) {
            require(!mask.continuous && mask.hints.isEmpty() && (!piece.hasMatte || mask.auto)) { INVALID_ARCHIVE }
        } else {
            require(piece.hasMatte || (!mask.auto && mask.hints.isEmpty())) { INVALID_ARCHIVE }
            require(!mask.continuous || animated) { INVALID_ARCHIVE }
        }
        require(mask.hints.size <= MAX_HINTS && mask.hints.all { it.x in 0f..512f && it.y in 0f..512f }) { INVALID_ARCHIVE }
        piece.copy(edit = piece.edit.checked(animated))
    })
}

private fun Edit.checked(animated: Boolean): Edit {
    validateFilters(fx, animated)
    require(emojis.size in 1..3 && emojis.all { it.length <= 64 && tags(it) == listOf(it) })
    require(description.length <= (if (animated) 255 else 125))
    require(texts.size <= 100 && texts.all { it.text.length in 1..240 && it.size in 10f..196f &&
        it.edgeWidth in 0f..18f && it.font.length < 128 && it.rotation in -180f..180f &&
        it.x in 0f..512f && it.y in 0f..512f })
    require((ink + mask.strokes).all { stroke -> stroke.points.isNotEmpty() && stroke.size in 1f..120f &&
        stroke.points.all { it.x in 0f..512f && it.y in 0f..512f } && stroke.hardness in 0f..1f })
    require(mask.softness in 0f..12f && mask.threshold in 0f..1f && look.outline in 0f..32f && look.shadow in 0f..24f)
    require(look.brightness in -1f..1f && look.warmth in -1f..1f && look.contrast in 0f..2f && look.saturation in 0f..2f)
    require(transform.scale in .1f..6f && transform.dx in -1700f..1700f && transform.dy in -1700f..1700f &&
        transform.rotation in -180f..180f && transform.crop in setOf("none", "circle", "square", "round", "heart"))
    require(motion.durationMs in 100..10000 && motion.fps in 3..30 && motion.startMs >= 0 &&
        motion.speed in .25f..3f && motion.intensity in .1f..2f &&
        motion.effect in setOf("none", "pulse", "swing", "jump", "spin", "shake", "zoom"))
    val audio = sound ?: return this
    require(audio.durationMs in AUDIO_MIN_MS..AUDIO_LIMIT_MS && audio.startMs in 0..Int.MAX_VALUE - audio.durationMs &&
        audio.volume in 0f..2f)
    if (audio.file == "source") return this
    // Accept legacy recording/import names, but never export or restore a local file identity.
    require(audioName.matches(audio.file)) { INVALID_ARCHIVE }
    return copy(sound = audio.copy(file = CLIP))
}

internal fun restore(c: Context, store: Store, input: InputStream, maxBytes: Long = MAX_ALBUM,
                     progress: (Float) -> Unit): Pair<Shelf, String> {
    var remaining = minOf(maxBytes, MAX_ALBUM)
    require(remaining > 0) { TOO_LARGE }
    val cache = c.cacheDir
    val files = c.filesDir
    // Leave room for the atomic shelf rewrite, frame masks (24 MiB), derived files and filesystem overhead.
    val reserve = File(files, "shelf.json").length() + 64 * MIB
    fun available() = minOf(cache.usableSpace, files.usableSpace) - reserve
    require(available() > 0) { NO_SPACE }
    val tmp = File(cache, newId())
    check(tmp.mkdir())
    return try { store.preparing {
        val pack = ZipInputStream(input.buffered()).use { zip ->
            fun extract(key: String, file: File, limit: Long, staged: Long = 0L): Long {
                val entry = zip.nextEntry
                require(entry != null && entry.name == key) { INVALID_ARCHIVE }
                val cap = minOf(remaining, limit)
                require(cap > 0 && entry.size <= cap) { TOO_LARGE }
                val bytes = file.outputStream().buffered().use { out ->
                    zip.copyEntry(out, cap) { copied ->
                        // Store.render copies this whole sticker before the working directory can be removed.
                        (available() - staged - copied) / 2
                    }
                }
                remaining -= bytes
                return bytes
            }
            val manifest = File(tmp, "album.json")
            extract("album.json", manifest, MAX_MANIFEST)
            val album = manifest.reader().use { Gson().fromJson(it, Album::class.java) }.checked()
            val restored = album.list.mapIndexed { index, piece ->
                val edit = piece.edit
                val workDir = File(tmp, index.toString()).also { check(it.mkdir()) }
                var staged = 0L
                piece.originals { key, name, limit ->
                    staged += extract("$index/$key", File(workDir, name), limit, staged)
                }
                if (piece.hasMatte || edit.mask.auto) {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(File(workDir, "mask.png").path, opts)
                    require(opts.outWidth == 512 && opts.outHeight == 512)
                }
                val ms = Frames(File(workDir, "source")).use { it.durationMs }
                require(edit.motion.startMs < ms.coerceAtLeast(1))
                require((ms == 0 || edit.mask.hints.isEmpty()) && (ms > 0 || !edit.mask.continuous)) { INVALID_ARCHIVE }
                val work = Work(workDir, album.animated, ms, edit)
                require(available() >= staged) { NO_SPACE }
                store.render(work, edit) { progress((index + it) / album.list.size) }
                    .copy(favorite = piece.favorite).also { workDir.deleteRecursively() }
            }
            // Reject the header immediately; closeEntry() would inflate an unexpected payload.
            require(zip.nextEntry == null) { INVALID_ARCHIVE }
            Pack(name = album.name, author = album.author, animated = album.animated,
                stickers = restored, coverId = restored.getOrNull(album.cover)?.id)
        }
        require(available() > 0) { NO_SPACE }
        store.update(pack) to pack.id
    } } finally { tmp.deleteRecursively(); store.clean(store.load()) }
}
