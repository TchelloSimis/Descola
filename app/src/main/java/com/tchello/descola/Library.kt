package com.tchello.descola

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

// Root temporarily removes the pager when a pack or the editor takes over. Retain
// only navigation values across that gap, never view objects or decoded media.
internal class LibraryPosition : ViewModel() {
    var query = ""
    var order = 0
    var animated: Boolean? = null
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
    var animated by rememberSaveable { mutableStateOf(position.animated) }
    val grid = rememberLazyGridState(position.first, position.offset)
    DisposableEffect(grid) {
        onDispose {
            position.query = query
            position.order = order.ordinal
            position.animated = animated
            position.first = grid.firstVisibleItemIndex
            position.offset = grid.firstVisibleItemScrollOffset
        }
    }
    val mixed = remember(packs) { packs.any { it.animated } && packs.any { !it.animated } }
    val results = remember(packs, query, order) { shelves(packs, query, order) }
    val rows = remember(results, animated) {
        if (animated == null) results else results.filter { it.pack.animated == animated }
    }
    var searching by remember { mutableStateOf(false) }
    val dragging by grid.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging) { if (dragging && searching) focus.clearFocus() }
    val colors = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val inset = if (maxWidth < 356.dp) 16.dp else 20.dp
        val headroom = ((maxHeight - 456.dp) / 2).coerceIn(12.dp, 120.dp)
        val stackActions = maxWidth - inset * 2 < 150.dp * scale + 96.dp
        LazyVerticalGrid(
            columns = GridCells.Fixed(1), state = grid,
            modifier = Modifier.widthIn(max = 506.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = inset, end = inset, top = 12.dp, bottom = 104.dp)
        ) {
            item {
                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f).semantics { heading() }) { Heading("Pacotes") }
                        if (packs.isNotEmpty() && !stackActions) LibraryActions(onImport, onNew)
                    }
                    if (packs.isNotEmpty() && stackActions) {
                        Row(Modifier.align(Alignment.End)) { LibraryActions(onImport, onNew) }
                    }
                }
            }
            if (packs.isEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(top = headroom), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(100.dp).clip(packCoverShape).background(colors.secondaryContainer),
                            contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.Style, null, Modifier.size(52.dp), tint = colors.onSecondaryContainer)
                        }
                        Spacer(Modifier.height(24.dp))
                        Button({ focus.clearFocus(); query = ""; animated = null; onNew() }, Modifier.heightIn(min = 56.dp)) {
                            Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(8.dp)); Text("Novo pacote")
                        }
                        TextButton({ focus.clearFocus(); query = ""; animated = null; onImport() }) {
                            Icon(Icons.Rounded.Restore, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp)); Text("Restaurar cópia")
                        }
                    }
                }
            } else {
                item {
                    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        TextField(
                            value = query, onValueChange = {
                                query = it.take(150)
                                if (grid.firstVisibleItemIndex > 0) grid.requestScrollToItem(1)
                            },
                            modifier = Modifier.weight(1f).onFocusChanged { searching = it.isFocused }
                                .semantics { contentDescription = "Buscar nos pacotes" },
                            singleLine = true, shape = CircleShape,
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
                                focusedContainerColor = colors.secondaryContainer,
                                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
                            )
                        )
                        if (packs.size > 1) {
                            var menu by remember { mutableStateOf(false) }
                            Box(Modifier.padding(start = 6.dp)) {
                                IconButton({ focus.clearFocus(); menu = true },
                                    colors = IconButtonDefaults.iconButtonColors(
                                        containerColor = if (order == PackOrder.Original) Color.Transparent else colors.secondaryContainer,
                                        contentColor = if (order == PackOrder.Original) colors.onSurfaceVariant else colors.onSecondaryContainer
                                    )) {
                                    Icon(Icons.Rounded.SwapVert, "Ordenar: ${order.title}")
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
                if (mixed || animated != null) {
                    item {
                        PackFilters(animated) {
                            focus.clearFocus()
                            animated = it
                            grid.requestScrollToItem(0)
                        }
                    }
                }
                if (rows.isEmpty()) {
                    item {
                        Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Nenhum resultado", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                color = colors.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
                            val otherKind = results.isNotEmpty()
                            TextButton({
                                focus.clearFocus()
                                animated = null
                                if (!otherKind) query = ""
                                grid.requestScrollToItem(0)
                            }) { Text(if (otherKind) "Todos os tipos" else "Ver todos os pacotes") }
                        }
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
private fun LibraryActions(onImport: () -> Unit, onNew: () -> Unit) {
    val focus = LocalFocusManager.current
    IconButton({ focus.clearFocus(); onImport() }) { Icon(Icons.Rounded.Restore, "Restaurar cópia") }
    FilledIconButton({ focus.clearFocus(); onNew() }) { Icon(Icons.Rounded.Add, "Novo pacote") }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PackFilters(animated: Boolean?, choose: (Boolean?) -> Unit) {
    val colors = MaterialTheme.colorScheme
    FlowRow(Modifier.fillMaxWidth().selectableGroup().padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((kind, label) in listOf(null to "Todos", false to "Fixos", true to "Animados")) {
            val active = kind == animated
            Box(Modifier.clip(CircleShape).selectable(active, role = Role.RadioButton, onClick = { choose(kind) })
                .heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                Text(label, Modifier.background(if (active) colors.secondary else Color.Transparent, CircleShape)
                    .padding(horizontal = 14.dp, vertical = 9.dp), style = MaterialTheme.typography.labelLarge,
                    color = if (active) colors.onSecondary else colors.onSurfaceVariant,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
            }
        }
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
        else Icon(if (pack.animated) Icons.Rounded.Movie else Icons.Rounded.Style, null, Modifier.fillMaxSize(.5f),
            tint = if (pack.animated) colors.onTertiaryContainer else colors.onSecondaryContainer)
    }
}

@Composable
private fun PackRow(shelf: PackRowData, modifier: Modifier, open: () -> Unit) {
    val pack = shelf.pack
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val count = pack.stickers.size
    val large = LocalDensity.current.fontScale > 1.25f
    val summary = when (count) {
        0 -> "Vazio · ${pack.kindLabel()}"
        1 -> if (pack.animated) "1 figurinha animada" else "1 figurinha fixa"
        else -> if (pack.animated) "$count figurinhas animadas" else "$count figurinhas fixas"
    }
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
        .clickable(role = Role.Button, onClickLabel = "Abrir pacote", onClick = open)
        .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val size = if (large) 68.dp else 92.dp
        Box(Modifier.size(size)) {
            if (count > 1) {
                val spine = if (pack.animated) colors.tertiary else colors.secondary
                Spacer(Modifier.align(Alignment.TopEnd).size(size - 8.dp).background(spine, packCoverShape))
            }
            PackCover(pack, Modifier.align(Alignment.BottomStart).size(if (count > 1) size - 5.dp else size))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(pack.name, style = type.titleMedium, fontWeight = FontWeight.Bold,
                maxLines = if (large) 3 else 2, overflow = TextOverflow.Ellipsis)
            if (pack.author.isNotBlank()) {
                Text(pack.author, style = type.bodyMedium, color = colors.onSurfaceVariant,
                    maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis)
            }
            Text(summary, style = type.labelMedium,
                color = if (pack.animated) colors.tertiary else colors.secondary)
            if (shelf.samples.isNotEmpty()) {
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    shelf.samples.forEach { sticker ->
                        key(sticker.id) { StickerPicture(sticker, Modifier.size(40.dp)) }
                    }
                }
            }
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
    }
}
