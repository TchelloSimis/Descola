package com.tchello.descola

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import com.google.gson.Gson
import java.io.File
import java.io.InputStream

private val codec = Gson()
private const val MAX_MEDIA = 256L * 1024 * 1024

internal fun InputStream.copyBounded(file: File, limit: Long = MAX_MEDIA) {
    file.outputStream().buffered().use { out ->
        val buffer = ByteArray(65536)
        var total = 0L
        while (true) {
            val count = read(buffer)
            if (count == -1) break
            total += count
            require(total <= limit) { "O arquivo é grande demais. Escolha um trecho menor." }
            out.write(buffer, 0, count)
        }
        require(total != 0L) { "Arquivo vazio." }
    }
}

internal fun assetsFor(context: Context, sticker: Sticker): File = File(context.filesDir, "items/${sticker.revision}")
internal data class Session(val id: String, val pack: String?, val sticker: String?, val animated: Boolean, val sourceMs: Int)
internal data class Shelf(val packs: List<Pack> = emptyList(), val sent: List<Pack> = emptyList(), val session: Session? = null)
internal data class Project(val session: Session, val work: Work)

@Synchronized private fun readShelf(context: Context): Shelf {
    val file = AtomicFile(File(context.filesDir, "shelf.json"))
    return if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) codec.fromJson(String(file.readFully()), Shelf::class.java) else Shelf()
}

// Só o provedor vê a oferta em andamento. A biblioteca em disco contém apenas os aceites.
private class Offer(val pack: Pack, val token: String = newId())
private val offers = mutableMapOf<File, Offer>()
// Covers the gap between mkdir and the atomic shelf commit, across Store instances.
private val writers = mutableMapOf<File, Int>()
@Volatile private var publicationEpoch = 0L
internal fun publicationRevision(): Long = publicationEpoch

private fun List<Pack>.withPack(pack: Pack) = filterNot { it.id == pack.id } + pack

internal fun published(context: Context): List<Pack> = synchronized(offers) {
    val sent = readShelf(context).sent
    val offer = offers[context.filesDir]
    if (offer == null) sent else sent.withPack(offer.pack)
}

@Synchronized private fun atomic(dst: File, obj: Any) {
    val af = AtomicFile(dst)
    val stream = af.startWrite()
    try {
        stream.write(codec.toJson(obj).toByteArray())
        af.finishWrite(stream)
    } catch (e: Exception) { af.failWrite(stream); throw e }
    // AtomicFile may only log a failed rename. Do not prune old revisions on that path.
    if (File(dst.path + ".new").exists() || !dst.isFile) throw java.io.IOException("Falha ao concluir a gravação.")
}

@Synchronized fun checkpoint(work: Work, edit: Edit) {
    if (work.dir.isDirectory) atomic(File(work.dir, "edit.json"), edit)
}

/** Keep the edit source separate from the files currently accessible to WhatsApp. */
internal class Store(private val app: Context) {
    private val items = File(app.filesDir, "items")
    private val drafts = File(app.filesDir, "drafts")
    fun load(): Shelf = readShelf(app)
    fun recover(s: Session): Project {
        val dir = File(drafts, s.id)
        val edit = codec.fromJson(String(AtomicFile(File(dir, "edit.json")).readFully()), Edit::class.java)
        return Project(s, Work(dir, s.animated, s.sourceMs, edit, recovered = true))
    }
    // A preparação do rascunho pode demorar. Não sobrescreva um aceite ou uma retirada nesse intervalo.
    private fun write(shelf: Shelf) = synchronized(offers) {
        val current = load()
        require(current.session == null) { "Termine a edição em aberto primeiro." }
        atomic(File(app.filesDir, "shelf.json"), current.copy(session = shelf.session))
    }
    private fun change(id: String? = null, transform: (Shelf) -> Shelf): Shelf = synchronized(offers) {
        val current = load()
        val next = transform(current)
        atomic(File(app.filesDir, "shelf.json"), next)
        val revoked = id != null && offers[app.filesDir]?.pack?.id == id
        if (revoked) offers.remove(app.filesDir)
        if (revoked || current.sent != next.sent) publicationEpoch++
        // Não apague um rascunho ou uma figurinha que outra operação ainda está preparando.
        prune(next, current)
        next
    }
    private fun Shelf.revisions() = (packs + sent).flatMap { it.stickers }.mapTo(hashSetOf()) { it.revision }
    fun <T> preparing(action: () -> T): T {
        val root = app.filesDir
        synchronized(offers) { writers[root] = (writers[root] ?: 0) + 1 }
        try { return action() } finally {
            synchronized(offers) {
                val remaining = writers.getValue(root) - 1
                if (remaining == 0) writers.remove(root) else writers[root] = remaining
            }
        }
    }
    fun clean(shelf: Shelf): Unit = synchronized(offers) {
        if (app.filesDir !in writers && shelf == load()) prune(shelf, null)
    }
    private fun prune(shelf: Shelf, previous: Shelf?) {
        val live = shelf.revisions()
        val old = previous?.revisions()
        items.listFiles()?.filter { it.name !in live && (old == null || it.name in old) }?.forEach { it.deleteRecursively() }
        drafts.listFiles()?.filter { it.name != shelf.session?.id && (previous == null || it.name == previous.session?.id) }
            ?.forEach { it.deleteRecursively() }
        File(app.cacheDir, "share").listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86400000L }?.forEach { it.delete() }
    }
    fun discard(sessionId: String): Shelf = synchronized(offers) {
        val shelf = load()
        if (shelf.session?.id != sessionId) shelf else change { it.copy(session = null) }
    }
    fun delete(pack: Pack): Shelf = change(pack.id) { shelf ->
        shelf.copy(packs = shelf.packs.filterNot { it.id == pack.id },
            sent = shelf.sent.filterNot { it.id == pack.id })
    }
    fun update(pack: Pack, closeSession: String? = null): Shelf = change(pack.id) { shelf ->
        require(closeSession == null || closeSession == shelf.session?.id) { "Outra edição foi aberta." }
        require(pack.stickers.all { File(assetsFor(app, it), "sticker.webp").isFile }) {
            "A figurinha mudou. Abra o pacote de novo."
        }
        val current = shelf.packs.find { it.id == pack.id }
        require(current == null || current.version == pack.version) { "O pacote mudou. Abra de novo para continuar." }
        require(pack.name.isNotBlank() && pack.author.isNotBlank() && pack.name.length <= 128 && pack.author.length <= 128)
        require(pack.stickers.size <= 30) { "O pacote já tem 30 figurinhas." }
        val next = pack.copy(coverId = pack.coverId?.takeIf { id -> pack.stickers.any { it.id == id } },
            version = (current?.version ?: 0L) + 1L)
        val all = if (current == null) listOf(next) + shelf.packs else shelf.packs.map { if (it.id == pack.id) next else it }
        shelf.copy(packs = all, session = if (closeSession != null) null else shelf.session)
    }
    private fun checked(shelf: Shelf, pack: Pack): Pack {
        val current = shelf.packs.firstOrNull { it.id == pack.id }
        require(current != null && current == pack) { "O pacote mudou. Abra de novo para continuar." }
        Whats.validate(app, current)
        return current
    }
    fun stagePublication(pack: Pack): String = synchronized(offers) {
        require(app.filesDir !in offers) { "Aguarde a resposta do WhatsApp." }
        val offer = Offer(checked(load(), pack))
        offers[app.filesDir] = offer
        publicationEpoch++
        offer.token
    }
    fun cancelPublication(token: String): Unit = synchronized(offers) {
        if (offers[app.filesDir]?.token == token) {
            offers.remove(app.filesDir)
            publicationEpoch++
        }
    }
    fun confirmPublication(token: String): Shelf = synchronized(offers) {
        val offer = offers[app.filesDir]
        require(offer != null && offer.token == token) { "O pacote ou o acesso mudou. Adicione de novo." }
        try { publish(offer.pack) } finally { cancelPublication(token) }
    }
    fun publish(pack: Pack): Shelf = change(pack.id) { shelf ->
        shelf.copy(sent = shelf.sent.withPack(checked(shelf, pack)))
    }
    fun unpublish(id: String): Shelf = change(id) { shelf ->
        shelf.copy(sent = shelf.sent.filterNot { it.id == id })
    }
    fun begin(pack: Pack?, moving: Boolean?, cut: Boolean, border: Float,
              sticker: Sticker? = null, base: Edit? = null, input: (File) -> Unit = {}): Project = preparing {
        val shelf = load()
        require(shelf.session == null) { "Termine a edição em aberto primeiro." }
        require(pack == null || sticker != null || pack.stickers.size < 30) { "O pacote está cheio." }
        val id = newId()
        val dir = File(drafts, id)
        check(dir.mkdirs())
        try {
            if (sticker != null) copyOriginals(assetsFor(app, sticker), dir, sticker.edit)
            else input(File(dir, "source"))
            val (ms, fps) = Frames(File(dir, "source")).use { it.durationMs to it.fps }
            val animated = pack?.animated ?: moving ?: (ms > 0)
            val edit = sticker?.edit ?: base ?: Edit(look = Look(outline = border), mask = Mask(auto = cut && ms == 0))
            val initial = if (sticker != null || !animated) edit else edit.copy(motion =
                if (ms > 0) Motion(durationMs = ms.coerceIn(100, 10000), fps = fps) else Motion(effect = "swing"))
            val session = Session(id, pack?.id, sticker?.id, animated, ms)
            val work = Work(dir, animated, ms, initial).apply { origin = sticker?.revision }
            checkpoint(work, initial)
            write(shelf.copy(session = session))
            Project(session, work)
        } catch (e: Exception) { dir.deleteRecursively(); throw e }
    }
    private fun copyOriginals(from: File, into: File, edit: Edit) {
        fun copy(name: String) = File(from, name).copyTo(File(into, name))
        copy("source")
        if (File(from, "mask.png").isFile) copy("mask.png")
        edit.sound?.file?.takeUnless { it == "source" }?.let { copy(it) }
    }
    fun save(project: Project, edit: Edit, pack: Pack, progress: (Float)->Unit): Shelf = preparing {
        require(project.session.id == load().session?.id && project.work.animated == pack.animated)
        val previous = project.session.sticker?.let { id -> pack.stickers.first { it.id == id } }
        val reusable = previous?.takeIf {
            project.work.origin == it.revision && it.edit.visual() == edit.visual()
        }
        val sticker = renderRevision(project.work, edit, reusable, progress)
            .copy(id = previous?.id ?: newId(), favorite = previous?.favorite ?: false)
        val next = if (previous == null) pack.stickers + sticker else pack.stickers.map { if (it.id == sticker.id) sticker else it }
        update(pack.copy(stickers = next), closeSession = project.session.id)
    }
    fun render(work: Work, edit: Edit, progress: (Float) -> Unit) = renderRevision(work, edit, null, progress)

    private fun renderRevision(work: Work, edit: Edit, previous: Sticker?, progress: (Float) -> Unit): Sticker {
        validateFilters(edit.fx, work.animated)
        val sticker = Sticker(newId(), newId(), edit)
        val out = assetsFor(app, sticker)
        check(out.mkdirs())
        try {
            copyOriginals(work.dir, out, edit)
            // A sound or metadata change should not transcode an unchanged image. Only
            // reuse the immutable revision from which this live draft was opened.
            val existing = previous?.let {
                val source = assetsFor(app, it)
                val type = if (work.animated) WhatsAsset.ANIMATED else WhatsAsset.STILL
                runCatching {
                    val image = type.checkedFile(source, "Figurinha")
                    val tray = WhatsAsset.TRAY.checkedFile(source, "Capa")
                    image to tray
                }.getOrNull()
            }
            if (existing != null) {
                existing.first.copyTo(File(out, "sticker.webp"))
                existing.second.copyTo(File(out, "tray.png"))
                progress(1f)
            } else renderImage(work, edit, out, progress)
            edit.sound?.let { AudioClip.encode(work, it, File(out, "sound.opus")) }
            return sticker
        } catch (e: Exception) { out.deleteRecursively(); throw e }
    }

    private fun renderImage(work: Work, edit: Edit, out: File, progress: (Float) -> Unit) {
        val mask = if (edit.mask.auto) requireNotNull(BitmapFactory.decodeFile(work.maskFile.path)) {
            "Refaça o recorte antes de salvar."
        } else null
        val prepared = work.prepared?.takeIf { it.matches(edit, PreviewMode.Result) }
        val history = FilterHistory()
        val photo = if (work.sourceMs == 0 && work.animated) PhotoLayer() else null
        val reader = lazy { Frames(work.source) }
        try {
            fun frame(ms: Int, count: Int): Bitmap {
                prepared?.copyForExport(ms, count)?.let { return it }
                val frames = reader.value
                val image = photo?.render(frames, edit, mask, ms) ?: composite(app, work, frames, edit, mask, ms)
                return applyFilters(image, edit, ms, count, history) { prior ->
                    photo?.render(frames, edit, mask, prior)
                        ?: composite(app, work, frames, edit, mask, prior, reference = true)
                }
            }
            Webp.encode(File(out, "sticker.webp"), work.animated, edit.motion, { ms, count ->
                val image = frame(ms, count)
                // A size probe can change the time grid and thus the first temporal reference.
                if (ms == 0) {
                    try { writeCover(image, out) } catch (e: Exception) { image.recycle(); throw e }
                }
                image
            }, progress)
        } finally {
            history.close()
            photo?.close()
            mask?.recycle()
            if (reader.isInitialized()) reader.value.close()
        }
    }
    private fun writeCover(first: Bitmap, out: File) {
        val pixels = IntArray(512 * 512)
        first.getPixels(pixels, 0, 512, 0, 0, 512, 512)
        require(pixels.any { (it ushr 24) > 12 }) { "A figurinha ficou vazia. Confira o recorte e a posição." }
        writeTray(first, File(out, "tray.png"))
    }
}
