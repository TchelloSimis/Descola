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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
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
        val base = s.edit.copy(fx = emptyList())
        val ms = s.time
        withContext(Dispatchers.Default) {
            val mask = if (base.mask.auto) BitmapFactory.decodeFile(s.work.maskFile.path) else null
            try {
                Frames(s.work.source).use { frames ->
                    fun sample(at: Int) = composite(context, s.work, frames, base, mask, at)
                    val first = sample(ms)
                    try {
                        for (key in keys) {
                            ensureActive()
                            val bitmap = first.copy(Bitmap.Config.ARGB_8888, true)
                            try {
                                applyFilters(bitmap, base.copy(fx = listOf(FilterStep(key, 74))), ms, reference = ::sample)
                                val thumb = Bitmap.createScaledBitmap(bitmap, 144, 144, true).asImageBitmap()
                                withContext(Dispatchers.Main.immediate) { thumbs[key] = thumb }
                            } finally { bitmap.recycle() }
                        }
                    } finally { first.recycle() }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* The full preview reports media errors. Controls remain usable. */ }
            finally { mask?.recycle() }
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
    val strip = rememberScrollState()
    Row(Modifier.fillMaxWidth().horizontalScroll(strip), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (key in keys) {
            val active = key == current?.key
            val at = steps.indexOfFirst { it.key == key }
            val shape = RoundedCornerShape(if (active) 20.dp else 12.dp)
            val image = thumbs[key]
            Column(Modifier.clip(shape).background(if (active) colors.primary else colors.surfaceContainerHigh)
                .clickable(role = Role.Button) { select(key) }.semantics {
                    selected = active
                    if (at >= 0) stateDescription = "Posição ${at + 1}, ${if (steps[at].enabled) "ativo" else "desativado"}"
                }.padding(horizontal = 7.dp, vertical = 5.dp).widthIn(min = 63.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(54.dp), contentAlignment = Alignment.Center) {
                    if (image != null) Image(image, null, Modifier.fillMaxSize())
                    if (at >= 0) Box(Modifier.align(Alignment.TopEnd).background(colors.surface, RoundedCornerShape(12.dp))
                        .size(20.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
                        if (steps[at].enabled) Text("${at + 1}", style = MaterialTheme.typography.labelSmall, color = colors.onSurface)
                        else Icon(Icons.Rounded.VisibilityOff, null, Modifier.size(15.dp), tint = colors.onSurface)
                    }
                }
                Text(filterNames.getValue(key), style = MaterialTheme.typography.labelMedium,
                    color = if (active) colors.onPrimary else colors.onSurface, fontWeight = FontWeight.SemiBold)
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
    if (current.enabled) {
        s.Adjust(if (current.end == null) "Intensidade" else "Início", current.amount.toFloat(), 0f..100f, "${current.amount}%") {
            replace(current.copy(amount = it.roundToInt()))
        }
        current.end?.let { end ->
            s.Adjust("Fim", end.toFloat(), 0f..100f, "$end%") { replace(current.copy(end = it.roundToInt())) }
        }
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(name, Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold)
        IconButton({ s.commit(replace(current.copy(enabled = !current.enabled))) }) {
            if (current.enabled) Icon(Icons.Rounded.Visibility, "Desativar $name")
            else Icon(Icons.Rounded.VisibilityOff, "Ativar $name")
        }
        IconButton({ apply(steps - current, null) }) { Icon(Icons.Rounded.DeleteOutline, "Remover $name") }
        if (steps.size > 1) {
            IconButton({ move(-1) }, enabled = index > 0) { Icon(Icons.Rounded.ArrowUpward, "Aplicar antes") }
            IconButton({ move(1) }, enabled = index < steps.lastIndex) { Icon(Icons.Rounded.ArrowDownward, "Aplicar depois") }
        }
        if (s.work.animated) {
            Option("Variar", current.end != null, Icons.Rounded.Timeline) {
                s.commit(replace(current.copy(end = if (current.end == null) 100 - current.amount else null)))
                s.playing = true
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
                DropdownMenuItem({ Text(if (own == null) "Guardar combinação" else "Substituir minha combinação") }, {
                    own = s.edit.fx
                    prefs.edit().putString(slot, Gson().toJson(own)).apply()
                    open = false
                    s.warning = "Combinação guardada."
                }, leadingIcon = { Icon(Icons.Rounded.BookmarkAdd, null) })
                DropdownMenuItem({ Text("Limpar filtros") }, { load(emptyList()) }, leadingIcon = { Icon(Icons.Rounded.LayersClear, null) })
            }
        }
    }
}