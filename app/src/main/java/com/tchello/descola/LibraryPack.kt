package com.tchello.descola

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class GridTask { Browse, Cover, Reorder }

@Composable
fun PackPage(
    pack: Pack, onBack: () -> Unit, onUpdate: (Pack) -> Unit, onDelete: () -> Unit,
    onAdd: () -> Unit, onEdit: (Sticker) -> Unit, onDuplicate: (Sticker) -> Unit,
    onWhatsapp: (Boolean) -> Unit, onArchive: () -> Unit, onShare: (Sticker) -> Unit,
    onCopy: (Sticker) -> Unit
) {
    val list = pack.stickers
    val cover = pack.coverSticker()?.id
    val position = libraryPosition()
    val samePack = position.packId == pack.id
    val grid = rememberLazyGridState(if (samePack) position.sticker else 0, if (samePack) position.stickerOffset else 0)
    DisposableEffect(grid, pack.id) {
        onDispose {
            position.packId = pack.id
            position.sticker = grid.firstVisibleItemIndex
            position.stickerOffset = grid.firstVisibleItemScrollOffset
        }
    }
    var previewId by rememberSaveable(pack.id) { mutableStateOf<String?>(null) }
    var task by rememberSaveable(pack.id) { mutableStateOf(GridTask.Browse) }
    var movingId by rememberSaveable(pack.id) { mutableStateOf<String?>(null) }
    var rename by rememberSaveable(pack.id) { mutableStateOf(false) }
    var delete by rememberSaveable(pack.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val moving = list.indexOfFirst { it.id == movingId }
    val browsing = task == GridTask.Browse
    val title = when (task) {
        GridTask.Browse -> pack.name
        GridTask.Cover -> "Escolher capa"
        GridTask.Reorder -> if (moving < 0) "Escolha uma figurinha" else "Escolha a nova posição"
    }
    fun cancelTask() { task = GridTask.Browse; movingId = null }
    fun move(sticker: Sticker) { movingId = sticker.id; task = GridTask.Reorder }
    fun choose(index: Int, sticker: Sticker) {
        when (task) {
            GridTask.Browse -> previewId = sticker.id
            GridTask.Cover -> {
                cancelTask()
                if (cover != sticker.id) onUpdate(pack.copy(coverId = sticker.id))
            }
            GridTask.Reorder -> if (moving < 0) move(sticker) else {
                cancelTask()
                if (index != moving) {
                    val ordered = list.toMutableList().apply { add(index, removeAt(moving)) }
                    onUpdate(pack.copy(stickers = ordered, coverId = cover))
                }
            }
        }
    }
    BackHandler { if (browsing) onBack() else cancelTask() }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val gutter = if (maxWidth < 356.dp) 16.dp else 20.dp
        Column(Modifier.widthIn(max = 506.dp).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = gutter - 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (browsing) IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Voltar") }
                else IconButton({ cancelTask() }) { Icon(Icons.Rounded.Close, "Cancelar") }
                Text(title, Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (browsing) {
                    if (list.size in 3..29) FilledTonalIconButton(onAdd) { Icon(Icons.Rounded.Add, "Adicionar figurinha") }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Opções do pacote") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Editar pacote") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                                onClick = { menu = false; rename = true })
                            if (list.size > 1) {
                                DropdownMenuItem(text = { Text("Escolher capa") }, leadingIcon = { Icon(Icons.Rounded.Image, null) },
                                    onClick = { menu = false; task = GridTask.Cover })
                                DropdownMenuItem(text = { Text("Reordenar") }, leadingIcon = { Icon(Icons.Rounded.SwapVert, null) },
                                    onClick = { menu = false; task = GridTask.Reorder })
                            }
                            DropdownMenuItem(text = { Text("Salvar cópia editável") },
                                leadingIcon = { Icon(Icons.Rounded.SaveAlt, null) }, onClick = { menu = false; onArchive() })
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("Excluir pacote", color = MaterialTheme.colorScheme.error) },
                                leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = MaterialTheme.colorScheme.error) },
                                onClick = { menu = false; delete = true })
                        }
                    }
                } else if (moving >= 0) StickerPicture(list[moving], Modifier.size(48.dp))
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(90.dp), state = grid, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = gutter, end = gutter, top = 12.dp, bottom = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (browsing) item(span = { GridItemSpan(maxLineSpan) }) {
                    PackSummary(pack, onAdd, onWhatsapp) { task = GridTask.Cover }
                }
                itemsIndexed(list, key = { _, sticker -> sticker.id }) { index, sticker ->
                    val marked = when (task) {
                        GridTask.Cover -> sticker.id == cover
                        GridTask.Reorder -> index == moving
                        GridTask.Browse -> false
                    }
                    StickerCell(sticker, index, task, moving, marked,
                        modifier = Modifier.animateItem(placementSpec = spring(.8f, 380f)),
                        open = { choose(index, sticker) },
                        reorder = if (browsing && list.size > 1) ({ move(sticker) }) else null)
                }
            }
        }
    }
    if (rename) EditPackDetails(pack, dismiss = { rename = false }) { name, author ->
        rename = false
        if (name != pack.name || author != pack.author) onUpdate(pack.copy(name = name, author = author))
    }
    if (delete) ConfirmPackDeletion("Excluir pacote?", "O pacote “${pack.name}” será excluído do Descola com todas as suas figurinhas.",
        dismiss = { delete = false }, confirm = { delete = false; onDelete() })
    val initial = list.indexOfFirst { it.id == previewId }
    if (initial >= 0) StickerPreview(pack = pack, initial = initial, dismiss = { previewId = null },
        onUpdate = onUpdate, onEdit = onEdit, onDuplicate = onDuplicate, onShare = onShare, onCopy = onCopy,
        onMove = { move(it) })
}

@Composable
private fun PackSummary(pack: Pack, add: () -> Unit, whatsapp: (Boolean) -> Unit, changeCover: () -> Unit) {
    val count = pack.stickers.size
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val coverAction = if (count > 1) Modifier.clip(packCoverShape).clickable(
                role = Role.Button, onClick = changeCover
            ).semantics { contentDescription = "Alterar capa" } else Modifier
            PackCover(pack, Modifier.size(88.dp).then(coverAction))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(pack.author, style = type.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${pack.kindLabel()} · $count de 30", style = type.bodyMedium, color = colors.onSurfaceVariant)
                if (count < 3) {
                    val missing = 3 - count
                    Text(if (missing == 1) "Falta 1 para o WhatsApp" else "Faltam $missing para o WhatsApp",
                        style = type.labelLarge, color = colors.primary)
                }
            }
        }
        if (count < 3) {
            Button(add, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Icon(Icons.Rounded.Add, null)
                Spacer(Modifier.width(8.dp))
                Text("Adicionar figurinha", textAlign = TextAlign.Center)
            }
        } else WhatsappButton(whatsapp)
    }
}

@Composable
private fun WhatsappButton(send: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var choice by rememberSaveable { mutableStateOf<Boolean?>(null) }
    Button(onClick = {
        if (!checking) {
            checking = true
            scope.launch {
                val available = withContext(Dispatchers.IO) {
                    listOf(false, true).filter { business ->
                        try { Whats.installed(context, business) } catch (_: SecurityException) { false }
                    }
                }
                checking = false
                if (available.size == 1) send(available.single()) else choice = available.isNotEmpty()
            }
        }
    }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = !checking) {
        if (checking) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        else Icon(Icons.Rounded.Add, null)
        Spacer(Modifier.width(8.dp))
        Text("Adicionar ao WhatsApp", textAlign = TextAlign.Center)
    }
    when (choice) {
        true -> AlertDialog(onDismissRequest = { choice = null }, title = { Text("Escolha o aplicativo") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                listOf(false, true).forEach { business ->
                    TextButton({ choice = null; send(business) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(if (business) "WhatsApp Business" else "WhatsApp")
                    }
                }
            }
        }, confirmButton = { TextButton({ choice = null }) { Text("Cancelar") } })
        false -> AlertDialog(onDismissRequest = { choice = null }, title = { Text("WhatsApp não encontrado") },
            text = { Text("Instale o WhatsApp ou o WhatsApp Business e tente de novo.", Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({ choice = null }) { Text("Fechar") } })
        null -> Unit
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StickerCell(sticker: Sticker, index: Int, task: GridTask, moving: Int, marked: Boolean,
                        modifier: Modifier, open: () -> Unit, reorder: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(if (marked) 32.dp else 20.dp)
    val action = when (task) {
        GridTask.Browse -> "Ver figurinha"
        GridTask.Cover -> "Usar como capa"
        GridTask.Reorder -> if (moving < 0) "Mover figurinha" else "Mover para a posição ${index + 1}"
    }
    val label = buildList {
        add("Figurinha ${index + 1}")
        val description = sticker.edit.description.ifBlank {
            sticker.edit.texts.firstOrNull { it.text.isNotBlank() }?.text ?: sticker.edit.emojis.joinToString(" ")
        }
        if (description.isNotBlank()) add(description)
        if (sticker.favorite) add("Favorita")
        if (sticker.edit.sound != null) add("Com som")
    }.joinToString(", ")
    Box(modifier.aspectRatio(1f).clip(shape)
        .background(if (marked) colors.secondaryContainer else colors.surfaceContainer)
        .then(if (marked) Modifier.border(3.dp, colors.primary, shape) else Modifier)
        .combinedClickable(role = Role.Button, onClickLabel = action, onClick = open,
            onLongClickLabel = "Mover figurinha", onLongClick = reorder)
        .semantics { contentDescription = label; if (task != GridTask.Browse) selected = marked }) {
        StickerPicture(sticker, Modifier.fillMaxSize().padding(7.dp))
        if (task == GridTask.Reorder) {
            Text("${index + 1}", Modifier.align(Alignment.TopStart).padding(4.dp)
                .background(if (marked) colors.primary else colors.surfaceContainerHighest, CircleShape)
                .padding(horizontal = 7.dp, vertical = 2.dp).clearAndSetSemantics {},
                style = MaterialTheme.typography.labelMedium, color = if (marked) colors.onPrimary else colors.onSurface)
        } else if (marked) {
            Icon(Icons.Rounded.Check, null, Modifier.align(Alignment.TopEnd).padding(4.dp)
                .background(colors.primary, CircleShape).padding(3.dp).size(16.dp), tint = colors.onPrimary)
        } else if (task == GridTask.Browse) {
            if (sticker.favorite) Icon(Icons.Rounded.Star, null, Modifier.align(Alignment.TopEnd).padding(5.dp)
                .background(colors.tertiaryContainer, CircleShape).padding(4.dp).size(16.dp), tint = colors.onTertiaryContainer)
            if (sticker.edit.sound != null) Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, Modifier.align(Alignment.BottomStart).padding(5.dp)
                .background(colors.secondaryContainer, CircleShape).padding(4.dp).size(16.dp), tint = colors.onSecondaryContainer)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditPackDetails(pack: Pack, dismiss: () -> Unit, save: (String, String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(pack.name) }
    var author by rememberSaveable { mutableStateOf(pack.author) }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = 540.dp, containerColor = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Editar pacote", Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            IconButton(dismiss) { Icon(Icons.Rounded.Close, "Cancelar") }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)
            .padding(top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedTextField(name, { if (it.length <= 128) name = it }, label = { Text("Nome do pacote") },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
            OutlinedTextField(author, { if (it.length <= 128) author = it }, label = { Text("Autor") },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done))
            Button({ save(name.trim(), author.trim()) }, Modifier.fillMaxWidth().heightIn(min = 56.dp),
                enabled = name.isNotBlank() && author.isNotBlank()) { Text("Salvar") }
        }
    }
}

@Composable
internal fun ConfirmPackDeletion(title: String, message: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(confirm, colors = ButtonDefaults.textButtonColors(
            contentColor = MaterialTheme.colorScheme.error)) { Text("Excluir") } },
        dismissButton = { TextButton(dismiss) { Text("Cancelar") } })
}