package com.tchello.descola

import android.graphics.ImageDecoder
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

// Root temporarily removes the pager when a pack or the editor takes over. Retain
// only navigation values across that gap, never view objects or decoded media.
internal class LibraryPosition : ViewModel() {
    var query = ""
    var order = 0
    var first = 0
    var offset = 0
    var packId: String? = null
    var sticker = 0
    var stickerOffset = 0
}

@Composable
internal fun libraryPosition(): LibraryPosition {
    val owner = LocalActivity.current as? ViewModelStoreOwner
    return remember(owner) { if (owner == null) LibraryPosition() else ViewModelProvider(owner)[LibraryPosition::class.java] }
}

private enum class PackOrder(val title: String) {
    Original("Ordem original"), Name("Nome (A–Z)"), Size("Mais figurinhas"), Stars("Mais favoritas")
}

private val accents = Regex("\\p{M}+")
private fun String.foldSearch() = Normalizer.normalize(lowercase(), Normalizer.Form.NFD).replace(accents, "")

private data class PackRowData(val pack: Pack, val samples: List<Sticker>)

// Keep the cover recognizable even when a match comes from a caption deep in the pack.
private fun shelves(packs: List<Pack>, query: String, order: PackOrder): List<PackRowData> {
    val term = query.trim().foldSearch()
    val found = packs.mapNotNull { pack ->
        val cover = pack.coverSticker()
        val matches = if (term.isEmpty() || term in pack.name.foldSearch() || term in pack.author.foldSearch()) {
            emptyList()
        } else {
            pack.stickers.filter { sticker ->
                val edit = sticker.edit
                term in edit.description.foldSearch() || edit.emojis.any { term in it.foldSearch() } ||
                    edit.texts.any { term in it.text.foldSearch() }
            }.ifEmpty { return@mapNotNull null }
        }
        val others = if (order == PackOrder.Stars) pack.stickers.sortedByDescending { it.favorite } else pack.stickers
        val samples = (matches.asSequence() + others.asSequence()).filterNot { it.id == cover?.id }
            .distinctBy { it.id }.take(3).toList()
        PackRowData(pack, samples)
    }
    return when (order) {
        PackOrder.Original -> found
        PackOrder.Name -> {
            val pt = Collator.getInstance(Locale.forLanguageTag("pt-BR"))
            found.sortedWith { a, b -> pt.compare(a.pack.name, b.pack.name) }
        }
        PackOrder.Size -> found.sortedByDescending { it.pack.stickers.size }
        PackOrder.Stars -> found.sortedByDescending { shelf -> shelf.pack.stickers.count { it.favorite } }
    }
}

@Composable
fun Library(packs: List<Pack>, onOpen: (Pack) -> Unit, onNew: () -> Unit, onImport: () -> Unit) {
    val focus = LocalFocusManager.current
    val position = libraryPosition()
    var query by rememberSaveable { mutableStateOf(position.query) }
    var order by rememberSaveable { mutableStateOf(PackOrder.entries[position.order]) }
    val grid = rememberLazyGridState(position.first, position.offset)
    DisposableEffect(grid) {
        onDispose {
            position.query = query
            position.order = order.ordinal
            position.first = grid.firstVisibleItemIndex
            position.offset = grid.firstVisibleItemScrollOffset
        }
    }
    val rows = remember(packs, query, order) { shelves(packs, query, order) }
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val inset = if (maxWidth < 356.dp) 16.dp else 20.dp
        val headroom = ((maxHeight - 516.dp) / 2).coerceIn(20.dp, 124.dp)
        LazyVerticalGrid(
            columns = GridCells.Adaptive(300.dp), state = grid,
            modifier = Modifier.widthIn(max = 1000.dp).fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(start = inset, end = inset, top = 12.dp, bottom = 110.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).semantics { heading() }) { Heading("Pacotes") }
                    if (packs.isNotEmpty()) {
                        IconButton({ focus.clearFocus(); onImport() }) {
                            Icon(Icons.Rounded.Restore, "Restaurar cópia")
                        }
                        FilledIconButton({ focus.clearFocus(); onNew() }) { Icon(Icons.Rounded.Add, "Novo pacote") }
                    }
                }
            }
            if (packs.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth().padding(top = headroom), horizontalAlignment = Alignment.CenterHorizontally) {
                        EmptyCollection()
                        Spacer(Modifier.height(28.dp))
                        Button({ query = ""; onNew() }, Modifier.heightIn(min = 56.dp)) {
                            Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(8.dp)); Text("Novo pacote")
                        }
                        TextButton({ query = ""; onImport() }) { Text("Restaurar cópia") }
                    }
                }
            } else {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        TextField(
                            value = query, onValueChange = { query = it.take(150) },
                            modifier = Modifier.weight(1f), singleLine = true, shape = CircleShape,
                            placeholder = { Text("Buscar", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(Icons.Rounded.Search, null) },
                            trailingIcon = {
                                if (query.isNotEmpty()) IconButton({ query = ""; grid.requestScrollToItem(0) }) {
                                    Icon(Icons.Rounded.Close, "Limpar busca")
                                }
                            },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                            colors = TextFieldDefaults.colors(
                                unfocusedContainerColor = colors.surfaceContainerHigh,
                                focusedContainerColor = colors.surfaceContainerHigh,
                                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
                            )
                        )
                        if (packs.size > 1) {
                            var menu by remember { mutableStateOf(false) }
                            Box(Modifier.padding(start = 6.dp)) {
                                IconButton({ focus.clearFocus(); menu = true }) {
                                    Icon(Icons.Rounded.SwapVert, "Ordenar: ${order.title}",
                                        tint = if (order == PackOrder.Original) colors.onSurfaceVariant else colors.primary)
                                }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    PackOrder.entries.forEach { item ->
                                        DropdownMenuItem(
                                            text = { Text(item.title) },
                                            modifier = Modifier.semantics { selected = order == item },
                                            trailingIcon = { if (order == item) Icon(Icons.Rounded.Check, null) },
                                            onClick = { order = item; menu = false; grid.requestScrollToItem(0) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (rows.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("Nenhum resultado", Modifier.padding(vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                items(rows, key = { it.pack.id }) { shelf ->
                    PackRow(shelf, Modifier.animateItem()) { focus.clearFocus(); onOpen(shelf.pack) }
                }
            }
        }
    }
}

@Composable
private fun EmptyCollection() {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val illustration by produceState<ImageBitmap?>(null, context) {
        value = withContext(Dispatchers.IO) {
            val source = ImageDecoder.createSource(context.assets, "drawings/3.png")
            ImageDecoder.decodeBitmap(source) { decoder, _, _ -> decoder.setTargetSampleSize(2) }.asImageBitmap()
        }
    }
    Box(Modifier.size(180.dp), Alignment.Center) {
        Box(Modifier.size(146.dp).rotate(9f).background(colors.tertiaryContainer, packCoverShape))
        Box(Modifier.size(146.dp).rotate(-7f).background(colors.primaryContainer, packCoverShape))
        illustration?.let { Image(it, null, Modifier.fillMaxSize()) }
    }
}

internal fun Pack.coverSticker(): Sticker? = stickers.firstOrNull { it.id == coverId } ?: stickers.firstOrNull()
internal fun Pack.kindLabel() = if (animated) "Animadas" else "Fixas"
internal val packCoverShape = RoundedCornerShape(28.dp, 28.dp, 12.dp, 28.dp)

@Composable
internal fun PackCover(pack: Pack, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val cover = pack.coverSticker()
    val tone = if (pack.animated) colors.tertiaryContainer else colors.secondaryContainer
    Box(modifier.clip(packCoverShape).background(tone), contentAlignment = Alignment.Center) {
        if (cover != null) StickerPicture(cover, Modifier.fillMaxSize().padding(4.dp))
        else Icon(Icons.Rounded.Style, null, Modifier.fillMaxSize(.5f),
            tint = if (pack.animated) colors.onTertiaryContainer else colors.onSecondaryContainer)
    }
}

@Composable
private fun PackRow(shelf: PackRowData, modifier: Modifier, open: () -> Unit) {
    val pack = shelf.pack
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val count = pack.stickers.size
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(role = Role.Button, onClick = open)
        .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        PackCover(pack, Modifier.size(92.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(pack.name, style = type.titleMedium, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(pack.author, style = type.bodyMedium, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(when (count) {
                0 -> "Vazio · ${pack.kindLabel()}"
                1 -> if (pack.animated) "1 figurinha animada" else "1 figurinha fixa"
                else -> "$count figurinhas · ${pack.kindLabel()}"
            }, style = type.labelMedium, color = colors.onSurfaceVariant)
            if (shelf.samples.isNotEmpty()) {
                Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    shelf.samples.forEach { sticker ->
                        key(sticker.id) { StickerPicture(sticker, Modifier.size(40.dp)) }
                    }
                }
            }
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
    }
}