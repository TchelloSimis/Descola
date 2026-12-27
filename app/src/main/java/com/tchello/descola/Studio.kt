package com.tchello.descola

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.result.ActivityResult
import androidx.compose.runtime.*
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.channels.Channel
import java.io.File
import java.io.IOException

internal enum class Sheet { NONE, SOURCE, NEW, TARGET, ARCHIVE }

internal enum class PublicationResult(val message: String? = null) {
    ACCEPTED,
    NOT_OPENED("Não foi possível abrir o WhatsApp."),
    REFUSED("O WhatsApp recusou o pacote. Confira a versão do aplicativo e as figurinhas."),
    UNCONFIRMED("O WhatsApp não confirmou a adição do pacote.")
}

// A consulta de inclusão do WhatsApp identifica o pacote, não a versão oferecida.
internal fun publicationResult(result: ActivityResult?): PublicationResult = try {
    when {
        result == null -> PublicationResult.NOT_OPENED
        result.data?.hasExtra("validation_error") == true -> PublicationResult.REFUSED
        result.resultCode == Activity.RESULT_OK -> PublicationResult.ACCEPTED
        else -> PublicationResult.UNCONFIRMED
    }
} catch (_: RuntimeException) { PublicationResult.UNCONFIRMED }

internal class WhatsRequest(val token: String, private val intent: Intent, private val store: Store) {
    private val answer = CompletableDeferred<PublicationResult>()
    private var launched = false

    fun launch(open: (Intent) -> Unit) {
        if (launched) return
        launched = true
        try { open(intent) } catch (_: Exception) { finish(null) }
    }
    fun finish(result: ActivityResult?) {
        if (!launched || answer.isCompleted) return
        val outcome = publicationResult(result)
        if (outcome != PublicationResult.ACCEPTED) store.cancelPublication(token)
        answer.complete(outcome)
    }
    suspend fun await() = answer.await()
}

internal class Studio(private val app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    var shelf by mutableStateOf(Shelf()); private set
    var project by mutableStateOf<Project?>(null); private set
    var opened by mutableStateOf<String?>(null)
    var busy by mutableStateOf<String?>(null); private set
    var progress by mutableFloatStateOf(-1f); private set
    var notice by mutableStateOf<String?>(null)
    var options by mutableStateOf(Options.load(app)); private set
    var animated by mutableStateOf(false)
    var sheet by mutableStateOf(Sheet.NONE)
    var fatal by mutableStateOf(false); private set
    val shares = Channel<Intent>(Channel.BUFFERED)
    var whatsRequest by mutableStateOf<WhatsRequest?>(null); private set
    private var toSave: Edit? = null
    private var toCopy: Sticker? = null
    private var incoming: Uri? = null
    private var loaded = false
    val active get() = shelf.packs.find { it.id == opened }
    val type get() = project?.work?.animated ?: active?.animated ?: animated
    val destinations get() = shelf.packs.filter { it.animated == type && it.stickers.size < 30 && it.id != opened }

    val updates = AppUpdates.forApp(app)

    init {
        start()
        updates.check()
    }

    fun start() = runJob("Abrindo pacotes…") {
        val s = store.load()
        val p = s.session?.let { store.recover(it) }
        store.clean(s)
        return@runJob { shelf = s; project = p; opened = p?.session?.pack; loaded = true; fatal = false }
    }
    private fun runJob(label: String, action: suspend () -> (() -> Unit)) {
        if (busy != null) return
        busy = label
        progress = -1f
        viewModelScope.launch {
            try {
                val commit = withContext(Dispatchers.IO) { action() }
                commit()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                fatal = !loaded
                notice = when {
                    !loaded -> "Não foi possível abrir a biblioteca. Os arquivos foram preservados."
                    e is SecurityException -> "Sem acesso ao arquivo. Selecione-o novamente."
                    e is IOException -> "Não foi possível ler ou gravar o arquivo. Confira o espaço disponível."
                    e is IllegalArgumentException && e.message?.firstOrNull()?.isUpperCase() == true && e.message?.endsWith(".") == true -> e.message
                    else -> "Não foi possível concluir. Confira o formato do arquivo e tente novamente."
                }
                if (BuildConfig.DEBUG) android.util.Log.e("Descola", label, e)
            } finally {
                busy = null
                if (loaded) incoming?.let { incoming = null; receive(it) }
            }
        }
    }
    fun preferences(next: Options) { options = next; next.persist(app) }
    fun receive(uri: Uri) {
        if (!loaded) { incoming = uri; return }
        if (busy != null || project != null || sheet != Sheet.NONE) { notice = "Conclua a edição e compartilhe de novo."; return }
        opened = null
        begin(uri = uri, shared = true)
    }
    fun begin(uri: Uri? = null, blank: Boolean = false, sticker: Sticker? = null, camera: File? = null, shared: Boolean = false) {
        val dest = active
        val opts = options
        val edge = if (opts.edge) 8f else 0f
        val moving = if (shared) null else animated
        sheet = Sheet.NONE
        runJob("Abrindo mídia…") {
            val p = store.begin(dest, moving, opts.auto && !blank, edge, sticker,
                base = if (blank) Edit(animateLayers = true, look = Look(outline = 0f)) else null) { source ->
                when {
                    camera != null -> try { camera.inputStream().use { it.copyBounded(source) } } finally { camera.delete() }
                    uri != null -> {
                        require(uri.scheme == "content")
                        requireNotNull(app.contentResolver.openInputStream(uri)).use { it.copyBounded(source) }
                    }
                    blank -> Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).let { bitmap ->
                        try { source.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
                        finally { bitmap.recycle() }
                    }
                    else -> error("Missing source")
                }
            }
            val next = store.load()
            return@runJob { shelf = next; project = p }
        }
    }
    fun discard(sessionId: String) = runJob("Fechando…") {
        val next = store.discard(sessionId)
        val recovered = next.session?.let { store.recover(it) }
        return@runJob { shelf = next; project = recovered; cancelSheet() }
    }
    fun update(pack: Pack) = runJob("Salvando…") {
        val next = store.update(pack)
        return@runJob { shelf = next }
    }
    fun remove(pack: Pack) = runJob("Excluindo…") {
        val next = store.delete(pack)
        return@runJob { shelf = next; opened = null }
    }
    fun withdraw(id: String) = runJob("Retirando acesso…") {
        val next = store.unpublish(id)
        return@runJob { shelf = next }
    }
    fun cancelSheet() { sheet = Sheet.NONE; toSave = null; toCopy = null }
    fun pendingType(): Boolean? = if (toSave != null || toCopy != null) type else null
    fun finish(edit: Edit) {
        toSave = edit
        val dest = active
        if (dest != null) target(dest) else sheet = if (destinations.isEmpty()) Sheet.NEW else Sheet.TARGET
    }
    fun copy(sticker: Sticker) {
        toCopy = sticker; sheet = if (destinations.isEmpty()) Sheet.NEW else Sheet.TARGET
    }
    fun duplicate(pack: Pack, sticker: Sticker) {
        toCopy = sticker; target(pack)
    }
    fun target(pack: Pack) {
        val e = toSave
        val s = toCopy
        val p = project
        cancelSheet()
        runJob(if (e == null) "Salvando…" else "Preparando figurinha…") {
            val next = when {
                p != null && e != null -> {
                    p.work.renderGate.withLock {
                        checkpoint(p.work, e)
                        store.save(p, e, pack) { progress = it.coerceIn(0f, 1f) }
                    }
                }
                s != null -> store.update(pack.copy(stickers = pack.stickers + s.copy(id = newId(), favorite = false)))
                else -> store.update(pack)
            }
            return@runJob { shelf = next; opened = pack.id; project = null }
        }
    }
    fun export(pack: Pack, uri: Uri) = runJob("Criando cópia…") {
        requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { backup(app, pack, it) }
        return@runJob { notice = "Cópia salva." }
    }
    fun importAlbum(uri: Uri) = runJob("Restaurando pacote…") {
        val (next, id) = requireNotNull(app.contentResolver.openInputStream(uri)).use { stream ->
            restore(app, store, stream) { progress = it.coerceIn(0f, 1f) }
        }
        return@runJob { shelf = next; opened = id }
    }
    fun send(pack: Pack, business: Boolean) = runJob("Conferindo pacote…") {
        require(Whats.installed(app, business)) { if (business) "Instale o WhatsApp Business para adicionar este pacote." else "Instale o WhatsApp para adicionar este pacote." }
        val intent = Whats.intent(app, pack, business)
        val token = store.stagePublication(pack)
        try {
            val request = WhatsRequest(token, intent, store)
            val result = withContext(Dispatchers.Main.immediate) {
                whatsRequest = request
                busy = "Aguardando o WhatsApp…"
                try { request.await() } finally { whatsRequest = null }
            }
            val next = if (result == PublicationResult.ACCEPTED) store.confirmPublication(token) else store.load()
            return@runJob { shelf = next; notice = result.message }
        } finally { store.cancelPublication(token) }
    }
    fun share(sticker: Sticker) = runJob("Preparando imagem…") {
        val dir = File(app.cacheDir, "share").also { it.mkdirs() }
        val copy = File(assetsFor(app, sticker), "sticker.webp").copyTo(File(dir, "${newId()}.webp"))
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", copy)
        val intent = Intent(Intent.ACTION_SEND).setType("image/webp").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return@runJob { shares.trySend(Intent.createChooser(intent, null)) }
    }
}