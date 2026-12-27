package com.tchello.descola

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.edit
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

internal enum class CutPaper(val label: String) { Checks("Xadrez"), White("Branco"), Black("Preto") }

// View preferences belong to the editor, never to a sticker or its undo history.
internal class CutPreview(context: Context) {
    private val prefs = context.getSharedPreferences("cut_preview", Context.MODE_PRIVATE)
    var paper by mutableStateOf(CutPaper.entries.getOrNull(prefs.getInt("paper", 0)) ?: CutPaper.Checks)
    var opacity by mutableIntStateOf(prefs.getInt("opacity", 18).coerceIn(0, 100))
    fun persist() = prefs.edit {
        putInt("paper", paper.ordinal)
        putInt("opacity", opacity)
    }
}

internal class EditorSession(val work: Work, context: Context) {
    val cutPreview = CutPreview(context)
    var showingPreviewOptions by mutableStateOf(false)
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
    var presenting by mutableStateOf(false)
    @Volatile var playback: PreviewBuffer? = null
    val sequence get() = presenting && playing && !busy && live == null
    val mode get() = when {
        original -> PreviewMode.Original
        tool == Tool.Cut -> PreviewMode.Mask(cutPreview.opacity)
        else -> PreviewMode.Result
    }
    var time by mutableIntStateOf(0)
    var preview by mutableStateOf<ImageBitmap?>(null)
    val hasPreview by derivedStateOf(structuralEqualityPolicy()) { preview != null }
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
        showingPreviewOptions = false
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

private data class Request(val edit: Edit, val ms: Int?, val mode: PreviewMode,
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
                // The display clock reads prepared images directly. Advancing the
                // playhead must not keep seeking a long GOP or restarting inference.
                Request(edit, if (sequence) null else time, mode, predicting, fitting)
            }.conflate().collect { r ->
                try {
                    if (playback?.matches(r.edit, r.mode) == false) playback = null
                    val motion = r.edit.motion
                    val buffer = if (r.ms != null) null else {
                        playback ?: PreviewBuffer(r.edit, r.mode).also { playback = it }
                    }
                    val count = frameCount(motion)
                    val start = motion.previewIndex(time, count)
                    for (i in 0 until (if (buffer == null) 1 else count)) {
                        currentCoroutineContext().ensureActive()
                        val index = (start + i) % count
                        if (buffer != null) {
                            if (!sequence || !buffer.matches(edit, mode)) break
                            if (buffer[index] != null) continue
                        }
                        val at = r.ms ?: (index * motion.durationMs / count)
                        val ms = sourceTime(motion, at, work.sourceMs)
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
                        val dynamic = r.mode != PreviewMode.Original && work.animated && work.sourceMs > 0 && r.edit.mask.auto && r.edit.mask.perFrame
                        val matte = if (dynamic && alpha != null) FrameMasks.mask(context, work, ms, input, checkNotNull(alpha), r.edit.mask.detailed) else alpha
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
                            val output = when (r.mode) {
                                PreviewMode.Original -> checkNotNull(input.copy(Bitmap.Config.ARGB_8888, false))
                                is PreviewMode.Mask -> Art.mask(input, r.edit.mask, matte, r.mode.removedOpacity)
                                PreviewMode.Result -> applyFilters(Art.render(input, r.edit, matte, at, frames.outline), r.edit, at) { prior ->
                                    composite(context, work, frames, r.edit, alpha, prior)
                                }
                            }
                            if (buffer == null) {
                                val image = output.asImageBitmap()
                                withContext(Dispatchers.Main.immediate) { preview = image; problem = null }
                            } else buffer.put(index, output)
                        } finally {
                            if (matte !== alpha) matte?.recycle()
                        }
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
    } finally { playback = null; raw?.recycle(); alpha?.recycle() }
}