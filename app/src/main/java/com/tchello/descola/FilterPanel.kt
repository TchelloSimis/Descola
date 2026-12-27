package com.tchello.descola

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.content.edit
import androidx.core.graphics.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.gson.Gson
import kotlinx.coroutines.*
import kotlin.math.roundToInt

// One representative frame per visit. The strip never recursively previews its own effects.
@Composable
private fun swatches(s: EditorSession, keys: List<String>): Map<String, ImageBitmap> {
    val context = LocalContext.current.applicationContext
    val thumbs = remember(s) { mutableStateMapOf<String, ImageBitmap>() }
    LaunchedEffect(s) {
        val edit = s.edit
        val base = edit.copy(fx = emptyList())
        val ms = s.visualTime
        val shown = s.preview?.takeIf { edit.fx.isEmpty() && s.mode == PreviewMode.Result }?.asAndroidBitmap()
        withContext(Dispatchers.Default) {
            val matte = lazy { if (base.mask.auto) BitmapFactory.decodeFile(s.work.maskFile.path) else null }
            val reader = lazy { Frames(s.work.source) }
            fun sample(at: Int) = composite(context, s.work, reader.value, base, matte.value, at)
            try {
                // Playback already has this frame. Only a temporal effect needs a second reader.
                val first = if (shown == null) sample(ms) else shown.scale(512, 512)
                try {
                    for (key in keys) {
                        ensureActive()
                        val bitmap = first.copy(Bitmap.Config.ARGB_8888, true)
                        try {
                            applyFilters(bitmap, base.copy(fx = listOf(FilterStep(key, 74))), ms, reference = ::sample)
                            val thumb = bitmap.scale(144, 144).asImageBitmap()
                            withContext(Dispatchers.Main.immediate) { thumbs[key] = thumb }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { /* A failed temporal sample must not hide other filters. */ }
                        finally { bitmap.recycle() }
                    }
                } finally { if (first !== shown) first.recycle() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* The editor reports source errors separately. */ }
            finally {
                if (reader.isInitialized()) reader.value.close()
                if (matte.isInitialized()) matte.value?.recycle()
            }
        }
    }
    return thumbs
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilterPanel(s: EditorSession) {
    val steps = s.edit.fx
    val keys = remember(s) { filterNames.keys.filter { it != "mosh" || s.work.animated } }
    val thumbs = swatches(s, keys)
    val fallback = remember(s) { s.preview }
    val colors = MaterialTheme.colorScheme
    val current = steps.firstOrNull { it.key == s.focusFilter } ?: steps.lastOrNull()
    val index = steps.indexOf(current)
    fun apply(list: List<FilterStep>, focus: String? = current?.key) {
        s.focusFilter = focus
        s.commit(s.edit.copy(fx = list))
    }
    fun select(key: String) {
        s.original = false
        s.focusFilter = key
        if (steps.none { it.key == key }) {
            apply(steps + FilterStep(key, if (key == "jpeg") 83 else 65), key)
        }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (key in keys) {
            val active = key == current?.key
            val at = steps.indexOfFirst { it.key == key }
            val image = thumbs[key]
            val shape = RoundedCornerShape(18.dp)
            Column(Modifier.clip(shape)
                .then(if (active) Modifier.background(colors.primary) else Modifier)
                .clickable(role = Role.Button) { select(key) }.semantics {
                    selected = active
                    if (at >= 0) stateDescription = "Posição ${at + 1}, ${if (steps[at].enabled) "ativo" else "desativado"}"
                }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(72.dp).clip(RoundedCornerShape(14.dp))
                    .background(colors.surfaceContainerHigh).drawBehind {
                        val cell = size.width / 8
                        for (y in 0 until 8) for (x in y % 2 until 8 step 2) {
                            drawRect(colors.surfaceContainerHighest, Offset(x * cell, y * cell), Size(cell, cell))
                        }
                    }) {
                    if (image != null) Image(image, null, Modifier.fillMaxSize())
                    else fallback?.let { Image(it, null, Modifier.fillMaxSize(), alpha = .45f) }
                    if (at >= 0) Box(Modifier.align(Alignment.TopEnd)
                        .background(colors.inverseSurface, RoundedCornerShape(bottomStart = 12.dp))
                        .sizeIn(minWidth = 24.dp, minHeight = 24.dp).padding(horizontal = 4.dp)
                        .clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
                        if (steps[at].enabled) Text("${at + 1}", style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold, color = colors.inverseOnSurface)
                        else Icon(Icons.Rounded.VisibilityOff, null, Modifier.size(16.dp), tint = colors.inverseOnSurface)
                    }
                }
                Text(filterNames.getValue(key), Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelMedium, color = if (active) colors.onPrimary else colors.onSurface,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
    if (current == null) {
        Text("Toque nos filtros para combiná-los.", Modifier.padding(vertical = 16.dp),
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        return
    }
    fun replace(next: FilterStep) = s.edit.copy(fx = steps.toMutableList().apply { set(index, next) })
    fun move(by: Int) {
        val reordered = steps.toMutableList()
        reordered.removeAt(index)
        reordered.add(index + by, current)
        apply(reordered)
    }
    val name = filterNames.getValue(current.key)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (steps.size > 1 || !current.enabled) {
                val position = "Camada ${index + 1} de ${steps.size}"
                Text(if (current.enabled) position else "$position · Desativado",
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
        }
        IconButton({ s.commit(replace(current.copy(enabled = !current.enabled))) }) {
            if (current.enabled) Icon(Icons.Rounded.Visibility, "Desativar $name", tint = colors.primary)
            else Icon(Icons.Rounded.VisibilityOff, "Ativar $name")
        }
        IconButton({ apply(steps - current, null) }) { Icon(Icons.Rounded.DeleteOutline, "Remover $name") }
    }
    if (current.enabled) {
        s.Adjust(if (current.end == null) "Intensidade" else "Início", current.amount.toFloat(), 0f..100f, "${current.amount}%") {
            replace(current.copy(amount = it.roundToInt()))
        }
        current.end?.let { end ->
            s.Adjust("Fim", end.toFloat(), 0f..100f, "$end%") { replace(current.copy(end = it.roundToInt())) }
        }
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (steps.size > 1) {
            Row {
                FilledTonalIconButton({ move(-1) }, enabled = index > 0) { Icon(Icons.Rounded.ArrowUpward, "Aplicar antes") }
                FilledTonalIconButton({ move(1) }, enabled = index < steps.lastIndex) { Icon(Icons.Rounded.ArrowDownward, "Aplicar depois") }
            }
        }
        if (s.work.animated) {
            Option("Variar", current.end != null, Icons.Rounded.Timeline) {
                s.commit(replace(current.copy(end = if (current.end == null) 100 - current.amount else null)))
                s.autoplay()
            }
        }
    }
}

private val recipes = mapOf(
    "Repost de 2012" to listOf(FilterStep("jpeg", 91), FilterStep("fry", 71), FilterStep("split", 21)),
    "Câmera de posto" to listOf(FilterStep("fisheye", 76), FilterStep("vhs", 69), FilterStep("jpeg", 67)),
    "Panfleto" to listOf(FilterStep("xerox", 66), FilterStep("dither", 54)),
    "Febre" to listOf(FilterStep("melt", 59), FilterStep("heat", 43), FilterStep("sort", 48)),
    "Sinal perdido" to listOf(FilterStep("mosh", 39, 100), FilterStep("vhs", 59), FilterStep("split", 42))
)

@Composable
internal fun RecipeMenu(s: EditorSession) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("recipes", Context.MODE_PRIVATE) }
    val slot = if (s.work.animated) "motion" else "still"
    var open by remember { mutableStateOf(false) }
    var own by remember(slot) { mutableStateOf(runCatching {
        Gson().fromJson(prefs.getString(slot, null), Array<FilterStep>::class.java)?.toList()
            ?.also { validateFilters(it, s.work.animated) }
    }.getOrNull()) }
    fun load(list: List<FilterStep>) {
        open = false
        s.focusFilter = list.lastOrNull()?.key
        s.commit(s.edit.copy(fx = list))
    }
    Box {
        IconButton({ open = true }) { Icon(Icons.Rounded.CollectionsBookmark, "Combinações") }
        DropdownMenu(open, { open = false }) {
            own?.let { DropdownMenuItem({ Text("Minha combinação") }, { load(it) }, leadingIcon = { Icon(Icons.Rounded.Bookmark, null) }) }
            recipes.forEach { (title, steps) ->
                if (s.work.animated || steps.none { it.key == "mosh" }) DropdownMenuItem({ Text(title) }, { load(steps) })
            }
            if (s.edit.fx.isNotEmpty()) {
                HorizontalDivider()
                DropdownMenuItem({ Text(if (own == null) "Guardar combinação" else "Substituir minha combinação") }, {
                    own = s.edit.fx
                    prefs.edit { putString(slot, Gson().toJson(own)) }
                    open = false
                    s.warning = "Combinação guardada."
                }, leadingIcon = { Icon(Icons.Rounded.BookmarkAdd, null) })
                DropdownMenuItem({ Text("Limpar filtros") }, { load(emptyList()) }, leadingIcon = { Icon(Icons.Rounded.LayersClear, null) })
            }
        }
    }
}