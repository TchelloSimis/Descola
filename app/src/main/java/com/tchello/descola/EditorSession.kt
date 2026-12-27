package com.tchello.descola

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate

internal enum class Tool(val title: String) {
    Cut("Recorte"), Border("Borda"), Text("Texto"), Ink("Desenhar"),
    Image("Imagem"), Filter("Filtros"), Color("Cores"), Sound("Som"), Tags("Emojis"), Motion("Animar")
}

internal data class EditorNib(val size: Float, val color: Int = -1, val erase: Boolean = false,
                          val lasso: Boolean = false, val hardness: Float = 1f)

// Keep history across Activity recreation, not in the saved-state Bundle.
internal class EditorHolder : ViewModel() {
    var current: EditorSession? = null
}

internal class EditorSession(val work: Work) {
    private val past = mutableStateListOf<Edit>()
    private val future = mutableStateListOf<Edit>()
    var saved by mutableStateOf(work.initial)
        private set
    // Sliders and touch gestures preview many positions but create a single undo step.
    var live by mutableStateOf<Edit?>(null)
    val edit get() = live ?: saved
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()
    var tool by mutableStateOf<Tool?>(null)
    var original by mutableStateOf(false)
    var focusFilter by mutableStateOf<String?>(null)
    var layer by mutableIntStateOf(work.initial.texts.lastIndex)
    var writing by mutableStateOf<Int?>(null)
    var blank by mutableStateOf(false)
    var cutBrush by mutableStateOf(EditorNib(32f, erase = true))
    var pen by mutableStateOf(EditorNib(12f, 0xffff465c.toInt()))
    var zoom by mutableFloatStateOf(1f)
    var pan by mutableStateOf(Offset.Zero)
    var playing by mutableStateOf(work.animated)
    var time by mutableIntStateOf(0)
    var preview by mutableStateOf<ImageBitmap?>(null)
    var problem by mutableStateOf<String?>(null)
    var warning by mutableStateOf<String?>(null)
    var retry by mutableIntStateOf(0)
    var predicting by mutableStateOf(work.initial.mask.auto)
    var fitting by mutableStateOf(false)
    var audioPending by mutableStateOf(false)
    val busy get() = predicting || fitting || audioPending
    val messages = SnackbarHostState()

    fun commit(next: Edit = edit) {
        live = null
        if (next == saved) return
        original = false
        if (past.size >= 48) past.removeAt(0)
        past += saved
        future.clear()
        saved = next
        reconcile()
    }

    fun history(redo: Boolean) {
        if (busy) return
        val from = if (redo) future else past
        if (from.isEmpty()) return
        live = null
        if (redo) past += saved else future += saved
        saved = from.removeAt(from.lastIndex)
        original = false
        reconcile()
    }

    private fun reconcile() {
        layer = layer.coerceIn(if (saved.texts.isEmpty()) -1 else 0, saved.texts.lastIndex)
        time = time.coerceAtMost(saved.motion.durationMs - 1)
    }

    fun open(next: Tool?) {
        if (audioPending) return
        commit()
        original = false
        tool = next
        zoom = 1f
        pan = Offset.Zero
        if (next in listOf(Tool.Cut, Tool.Ink, Tool.Text, Tool.Sound, Tool.Tags)) playing = false
        if (blank && next in listOf(Tool.Ink, Tool.Text)) time = 0
        if (next == Tool.Text && edit.texts.isEmpty()) writing = -1
    }

    fun caption(c: Caption): Edit = edit.copy(texts = edit.texts.mapIndexed { i, old -> if (i == layer) c else old })

    fun autoFailed() {
        // Never leave an undo step pointing to a mask that doesn't exist.
        fun Edit.withoutAuto() = if (mask.auto) copy(mask = mask.copy(auto = false)) else this
        saved = saved.withoutAuto()
        live = live?.withoutAuto()
        for (i in past.indices) past[i] = past[i].withoutAuto()
        for (i in future.indices) future[i] = future[i].withoutAuto()
        predicting = false
    }
}

private data class Request(val edit: Edit, val ms: Int, val raw: Boolean, val cut: Boolean,
                           val predict: Boolean, val fit: Boolean)

internal suspend fun EditorSession.recoverableEdits() {
    snapshotFlow { saved }.collectLatest { snapshot ->
        delay(450)
        try {
            withContext(Dispatchers.IO) { checkpoint(work, snapshot) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { messages.showSnackbar("Não foi possível atualizar o rascunho.") }
    }
}

private suspend fun predict(context: Context, raw: Bitmap, work: Work): Bitmap {
    val result = Cutout.predict(context, raw)
    currentCoroutineContext().ensureActive()
    val tmp = File.createTempFile("mask-", ".png", work.dir)
    try {
        tmp.outputStream().buffered().use { check(result.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        currentCoroutineContext().ensureActive()
        check(tmp.renameTo(work.maskFile))
    } finally { tmp.delete() }
    return result
}

private fun Bitmap.emptySource(): Boolean {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    return pixels.none { it ushr 24 != 0 }
}

// One reader, one cached source frame, one pending request, even while scrubbing a video.
// Only fresh immutable results escape the worker. Compose may still draw a previous result.
internal suspend fun EditorSession.renderLoop(context: Context) = withContext(Dispatchers.IO) {
    var raw: Bitmap? = null
    var alpha: Bitmap? = null
    var frameMs = -1
    try {
        Frames(work.source).use { frames ->
            if (work.sourceMs == 0) {
                val still = frames.frame(0)
                raw = still
                frameMs = 0
                if (!blank && still.emptySource()) withContext(Dispatchers.Main.immediate) {
                    blank = true
                    if (predicting) autoFailed()
                    if (work.animated && !edit.animateLayers) commit(edit.copy(animateLayers = true))
                    open(Tool.Ink)
                }
            }
            if (work.maskFile.isFile) alpha = BitmapFactory.decodeFile(work.maskFile.path)
            if (alpha == null && edit.mask.auto) withContext(Dispatchers.Main.immediate) { predicting = true }
            snapshotFlow {
                Request(edit, time, original, tool == Tool.Cut, predicting, fitting)
            }.conflate().collect { r ->
                try {
                    val ms = if (work.sourceMs > 0) sourceTime(r.edit.motion, r.ms, work.sourceMs) else 0
                    val input = if (frameMs == ms && raw != null) checkNotNull(raw) else frames.frame(ms).also {
                        raw?.recycle(); raw = it; frameMs = ms
                    }
                    if (r.predict) {
                        if (!predicting) return@collect
                        if (alpha == null) {
                            if (preview == null) {
                                val first = checkNotNull(input.copy(Bitmap.Config.ARGB_8888, false)).asImageBitmap()
                                withContext(Dispatchers.Main.immediate) { preview = first }
                            }
                            try { alpha = predict(context, input, work) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) {
                                withContext(Dispatchers.Main.immediate) {
                                    autoFailed()
                                    warning = "O recorte automático falhou. Use o pincel ou tente de novo."
                                }
                                return@collect
                            }
                        }
                        withContext(Dispatchers.Main.immediate) {
                            predicting = false
                            if (!edit.mask.auto) commit(edit.copy(mask = edit.mask.copy(auto = true)))
                        }
                        return@collect
                    }
                    val dynamic = !r.raw && work.animated && work.sourceMs > 0 && r.edit.mask.auto && r.edit.mask.perFrame
                    val matte = if (dynamic && alpha != null) FrameMasks.mask(context, work, ms, input, checkNotNull(alpha)) else alpha
                    try {
                        if (r.fit) {
                            if (!fitting) return@collect
                            val cutout = Art.mask(input, r.edit.mask, matte)
                            val fit = try { Art.fitCutout(cutout) } finally { cutout.recycle() }
                            withContext(Dispatchers.Main.immediate) {
                                fitting = false
                                commit(edit.copy(transform = fit.copy(crop = edit.transform.crop)))
                            }
                            return@collect
                        }
                        val output = when {
                            r.raw -> checkNotNull(input.copy(Bitmap.Config.ARGB_8888, false))
                            r.cut -> {
                                // Keep the removed area faintly visible for precise restoration.
                                val cutout = Art.mask(input, r.edit.mask, matte)
                                val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
                                Canvas(bitmap).apply {
                                    drawBitmap(input, 0f, 0f, Paint().apply { this.alpha = 45 })
                                    drawBitmap(cutout, 0f, 0f, null)
                                }
                                cutout.recycle()
                                bitmap
                            }
                            else -> applyFilters(Art.render(input, r.edit, matte, r.ms), r.edit, r.ms) { prior ->
                                composite(context, work, frames, r.edit, alpha, prior)
                            }
                        }
                        val image = output.asImageBitmap()
                        withContext(Dispatchers.Main.immediate) { preview = image; problem = null }
                    } finally {
                        if (matte !== alpha) matte?.recycle()
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    withContext(Dispatchers.Main.immediate) {
                        playing = false
                        if (predicting) autoFailed()
                        fitting = false
                        problem = "Não foi possível gerar a prévia."
                    }
                }
            }
        }
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) {
        withContext(Dispatchers.Main.immediate) {
            playing = false
            predicting = false
            problem = "Não foi possível abrir a mídia."
        }
    } finally { raw?.recycle(); alpha?.recycle() }
}