package com.tchello.descola

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

private const val CONSUMER = "com.whatsapp"
private const val BUSINESS = "com.whatsapp.w4b"
private const val READ_STICKERS = "com.whatsapp.sticker.READ"
private const val MAX_PACKS = 10
private val Context.stickerAuthority get() = "$packageName.stickers"

object Whats {
    private fun target(business: Boolean) = if (business) BUSINESS else CONSUMER

    @Suppress("DEPRECATION")
    fun installed(context: Context, business: Boolean): Boolean = try {
        context.packageManager.getApplicationInfo(target(business), 0).enabled
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun intent(context: Context, pack: Pack, business: Boolean): Intent =
        Intent("com.whatsapp.intent.action.ENABLE_STICKER_PACK")
            .setPackage(target(business))
            .putExtra("sticker_pack_id", pack.id)
            .putExtra("sticker_pack_authority", context.stickerAuthority)
            .putExtra("sticker_pack_name", pack.name)

    fun validate(context: Context, pack: Pack) {
        val exports = published(context).take(MAX_PACKS)
        require(exports.size < MAX_PACKS || exports.any { it.id == pack.id }) {
            "O WhatsApp aceita até 10 pacotes por app. Remova um pacote publicado antes de adicionar outro."
        }
        prepareExport(context, pack).files.getOrThrow()
    }
}

private val metadataColumns = arrayOf(
    "sticker_pack_identifier", "sticker_pack_name", "sticker_pack_publisher", "sticker_pack_icon",
    "android_play_store_link", "ios_app_download_link", "sticker_pack_publisher_email",
    "sticker_pack_publisher_website", "sticker_pack_privacy_policy_website",
    "sticker_pack_license_agreement_website", "image_data_version",
    "whatsapp_will_not_cache_stickers", "animated_sticker_pack"
)
private val stickerColumns = arrayOf(
    "sticker_file_name", "sticker_emoji", "sticker_accessibility_text", "sticker_sound_file_name"
)

private class WhatsFile(val dir: File, val type: WhatsAsset, val label: String)
private class WhatsExport(
    val metadata: Array<Any>, val rows: List<Array<String?>>, entries: Map<String, WhatsFile>
) {
    // Valide o pacote inteiro no primeiro uso, sem decodificar os demais nem reter as edições.
    val files: Result<Map<String, VerifiedAsset>> by lazy {
        try {
            Result.success(entries.mapValues { (_, item) -> item.type.verify(item.dir, item.label) })
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        }
    }
}

private val idChars = Regex("[A-Za-z0-9_. -]{1,128}")
private fun validKey(id: String) = id.matches(idChars) && id.isNotBlank() && id != "." && ".." !in id

// As linhas e os únicos arquivos permitidos vêm da mesma revisão.
private fun prepareExport(context: Context, pack: Pack): WhatsExport {
    require(validKey(pack.id)) { "Identificador inválido. Crie outro pacote." }
    require(pack.name.isNotBlank() && pack.name.length <= 128) { "Use um nome de até 128 caracteres." }
    require(pack.author.isNotBlank() && pack.author.length <= 128) { "Informe o autor em até 128 caracteres." }
    require(pack.stickers.size in 3..30) { "O pacote precisa ter de 3 a 30 figurinhas." }
    val cover = pack.stickers.firstOrNull { it.id == pack.coverId } ?: pack.stickers.first()
    val descriptionLimit = if (pack.animated) 255 else 125
    val image = if (pack.animated) WhatsAsset.ANIMATED else WhatsAsset.STILL
    val files = mutableMapOf<String, WhatsFile>()
    val ids = mutableSetOf<String>()
    var tray = ""
    val rows = pack.stickers.mapIndexed { index, sticker ->
        val label = "Figurinha ${index + 1}"
        require(validKey(sticker.id) && validKey(sticker.revision) && ids.add(sticker.id)) {
            "$label: identificador inválido ou repetido. Salve a figurinha de novo."
        }
        val edit = sticker.edit
        require(edit.emojis.size in 1..3 && edit.emojis.all { it.length <= 64 && tags(it) == listOf(it) }) {
            "$label: escolha de 1 a 3 emojis."
        }
        require(edit.description.length <= descriptionLimit) {
            "$label: encurte a descrição para até $descriptionLimit caracteres."
        }
        val dir = assetsFor(context, sticker)
        val stem = UUID.nameUUIDFromBytes("${sticker.id}/${sticker.revision}".toByteArray())
        fun add(type: WhatsAsset): String {
            val name = "$stem.${type.localName.substringAfterLast('.')}"
            files[name] = WhatsFile(dir, type, label)
            return name
        }
        if (sticker.id == cover.id) tray = add(WhatsAsset.TRAY)
        val sound = if (edit.sound == null) null else add(WhatsAsset.SOUND)
        arrayOf(add(image), edit.emojis.joinToString(","), edit.description, sound)
    }
    val metadata = arrayOf<Any>(pack.id, pack.name, pack.author, tray, "", "", "", "", "", "",
        pack.version.toString(), 0, if (pack.animated) 1 else 0)
    return WhatsExport(metadata, rows, files)
}

class StickerProvider : ContentProvider() {
    override fun onCreate() = true

    private fun path(uri: Uri): List<String> {
        val app = requireContext()
        if (Binder.getCallingUid() != Process.myUid()) {
            val caller = callingPackage
            if ((caller != CONSUMER && caller != BUSINESS) ||
                app.checkCallingPermission(READ_STICKERS) != PackageManager.PERMISSION_GRANTED
            ) throw SecurityException("Leitura restrita ao WhatsApp.")
        }
        if (uri.scheme != "content" || uri.encodedAuthority != app.stickerAuthority ||
            uri.encodedQuery != null || uri.encodedFragment != null) return emptyList()
        return uri.pathSegments
    }

    private class Index(val revision: Long, val packs: Map<String, WhatsExport>) {
        fun current() = revision == publicationRevision()
    }

    private var cached: Index? = null

    @Synchronized private fun index(): Index {
        val revision = publicationRevision()
        cached?.let { if (it.revision == revision) return it }
        val app = requireContext()
        val packs = published(app).take(MAX_PACKS).distinctBy { it.id }.mapNotNull { pack ->
            try {
                pack.id to prepareExport(app, pack)
            } catch (_: IllegalArgumentException) {
                null
            }
        }.toMap()
        return Index(revision, packs).also { cached = it }
    }

    private inline fun <T> withAsset(path: List<String>, read: (VerifiedAsset, Index) -> T?): T? {
        if (path.size != 3 || path[0] != "stickers_asset") return null
        val index = index()
        val asset = index.packs[path[1]]?.files?.getOrNull()?.get(path[2]) ?: return null
        return if (asset.current() && index.current()) read(asset, index) else null
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val path = path(uri)
        val columns = when {
            path.size in 1..2 && path[0] == "metadata" -> metadataColumns
            path.size == 2 && path[0] == "stickers" -> stickerColumns
            else -> throw IllegalArgumentException("Consulta de figurinhas inválida.")
        }
        val index = index()
        val id = path.getOrNull(1)
        val packs = if (id == null) index.packs.values else listOfNotNull(index.packs[id])
        val complete = packs.filter { pack -> pack.files.getOrNull()?.values?.all { it.current() } == true }
        return MatrixCursor(columns).apply {
            setNotificationUri(requireContext().contentResolver, uri)
            if (index.current()) complete.forEach { pack ->
                if (path[0] == "metadata") addRow(pack.metadata) else pack.rows.forEach { addRow(it) }
            }
        }
    }

    override fun getTypeAnonymous(uri: Uri): String? = null

    override fun getType(uri: Uri): String? {
        val path = path(uri)
        val authority = requireContext().stickerAuthority
        return when {
            path.size == 1 && path[0] == "metadata" -> "vnd.android.cursor.dir/vnd.$authority.metadata"
            path.size == 2 && path[0] == "metadata" -> "vnd.android.cursor.item/vnd.$authority.metadata"
            path.size == 2 && path[0] == "stickers" -> "vnd.android.cursor.dir/vnd.$authority.stickers"
            else -> withAsset(path) { asset, _ -> asset.type.mime }
        }
    }

    // openAssetFile usa o descritor inteiro, com deslocamento zero e UNKNOWN_LENGTH.
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Somente leitura.")
        return withAsset(path(uri)) { asset, index ->
            val fd = ParcelFileDescriptor.open(asset.file, ParcelFileDescriptor.MODE_READ_ONLY)
            // Uma revogação durante a abertura também deve barrar a entrega do descritor.
            if (asset.current(fd.fileDescriptor) && index.current()) fd else {
                fd.close()
                null
            }
        } ?: throw FileNotFoundException("Arquivo indisponível.")
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
