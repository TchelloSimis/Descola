package com.tchello.descola

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal enum class Entry { FILE, CAMERA, BLANK }

@Composable internal fun CreatePage(moving: Boolean, setMoving: (Boolean)->Unit, pick: (Entry)->Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val inset = if (maxWidth < 356.dp) 16.dp else 20.dp
        val height = maxHeight
        val compact = height < 570.dp || (height < 700.dp && LocalDensity.current.fontScale > 1.32f)
        val paper = if (compact) 120.dp else minOf(height - 380.dp, height * .42f).coerceIn(184.dp, 356.dp)
        Column(Modifier.widthIn(max = 506.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = inset).padding(top = 12.dp, bottom = 108.dp)) {
            Box(Modifier.semantics { heading() }) { Heading("Nova figurinha") }
            Spacer(Modifier.height(12.dp))
            StickerType(moving, setMoving)
            Spacer(Modifier.height(if (compact) 16.dp else (height * .055f).coerceIn(20.dp, 48.dp)))
            EntryButtons(paper, compact, pick)
        }
    }
}

@Composable
private fun StickerType(moving: Boolean, select: (Boolean) -> Unit, plural: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = maxWidth.value / LocalDensity.current.fontScale < (if (plural) 292f else 272f)
        val labels = if (plural) listOf("Fixas", "Animadas") else listOf("Fixa", "Animada")
        Row(Modifier.fillMaxWidth().selectableGroup().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            labels.forEachIndexed { index, text ->
                val active = moving == (index == 1)
                val inner by animateDpAsState(if (active) 28.dp else 8.dp, label = "Tipo")
                val shape = if (index == 0) RoundedCornerShape(28.dp, inner, inner, 28.dp)
                    else RoundedCornerShape(inner, 28.dp, 28.dp, inner)
                val ink = if (active) colors.onPrimary else colors.onSurfaceVariant
                Row(Modifier.weight(1f).fillMaxHeight().heightIn(min = 52.dp).clip(shape)
                    .background(if (active) colors.primary else colors.surfaceContainerHigh)
                    .selectable(active, role = Role.RadioButton) { select(index == 1) }
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    if (!narrow) {
                        Icon(if (index == 0) Icons.Rounded.Image else Icons.Rounded.Animation,
                            null, Modifier.size(20.dp), tint = ink)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(text, color = ink, style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun EntryButtons(paper: Dp, compact: Boolean, pick: (Entry) -> Unit) {
    PaperButton(paper, compact) { pick(Entry.FILE) }
    Spacer(Modifier.height(6.dp))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth.value / LocalDensity.current.fontScale < (if (compact) 292f else 244f)
        val inline = compact || stacked
        @Composable fun Action(text: String, icon: ImageVector, entry: Entry, modifier: Modifier) {
            val left = if (stacked) entry == Entry.BLANK else entry == Entry.CAMERA
            val right = entry == Entry.BLANK
            val shape = RoundedCornerShape(12.dp, 12.dp, if (right) 32.dp else 12.dp,
                if (left) 32.dp else 12.dp)
            FilledTonalButton({ pick(entry) }, modifier.heightIn(min = if (inline) 60.dp else 108.dp),
                shape = shape, contentPadding = PaddingValues(8.dp)) {
                if (inline) {
                    Icon(icon, null, Modifier.size(24.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(text, textAlign = TextAlign.Center)
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(icon, null, Modifier.size(32.dp))
                        Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    }
                }
            }
        }
        if (stacked) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Action("Tirar foto", Icons.Rounded.PhotoCamera, Entry.CAMERA, Modifier.fillMaxWidth())
            Action("Em branco", Icons.Rounded.Draw, Entry.BLANK, Modifier.fillMaxWidth())
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Action("Tirar foto", Icons.Rounded.PhotoCamera, Entry.CAMERA, Modifier.weight(1f))
            Action("Em branco", Icons.Rounded.Draw, Entry.BLANK, Modifier.weight(1f))
        }
    }
}

@Composable
private fun PaperButton(height: Dp, compact: Boolean, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val rest = if (compact) 36.dp else 64.dp
    val fold by animateDpAsState(if (pressed) rest * 1.4f else rest, label = "Ponta")
    val density = LocalDensity.current
    val edge = with(density) { fold.toPx() }
    // O recorte delimita também a área de toque e a resposta de pressão.
    val paper = remember(edge, density) {
        val radius = with(density) { 40.dp.toPx() }
        val foot = with(density) { 12.dp.toPx() }
        GenericShape { size, _ ->
            val w = size.width
            val h = size.height
            val r = minOf(radius, w / 2, h / 2)
            moveTo(0f, r)
            cubicTo(0f, r * .44f, r * .44f, 0f, r, 0f)
            lineTo(w - r, 0f)
            cubicTo(w - r * .44f, 0f, w, r * .44f, w, r)
            lineTo(w, h - edge)
            quadraticTo(w, h - edge * .80f, w - edge * .40f, h - edge * .40f)
            quadraticTo(w - edge * .80f, h, w - edge, h)
            lineTo(foot, h)
            quadraticTo(0f, h, 0f, h - foot)
            close()
        }
    }
    Column(Modifier.fillMaxWidth().heightIn(min = height).clip(paper).background(colors.primary)
        .drawBehind {
            val w = size.width
            val h = size.height
            val flap = Path().apply {
                moveTo(w, h - edge)
                cubicTo(w, h - edge * .64f, w - edge * .88f, h - edge * 1.10f,
                    w - edge * .88f, h - edge * .48f)
                quadraticTo(w - edge * .88f, h, w - edge, h)
                lineTo(w, h)
                close()
            }
            drawPath(flap, lerp(colors.primary, colors.onPrimary, .65f))
        }
        .clickable(interactionSource = interaction, indication = LocalIndication.current,
            role = Role.Button, onClick = open)
        .padding(horizontal = 24.dp).padding(top = 20.dp, bottom = if (compact) 28.dp else 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 16.dp, Alignment.CenterVertically)) {
        Icon(Icons.Rounded.AddPhotoAlternate, null, Modifier.size(if (compact) 36.dp else 72.dp), tint = colors.onPrimary)
        Text("Foto ou vídeo", color = colors.onPrimary, textAlign = TextAlign.Center,
            style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreationSheet(close: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        BoxWithConstraints(Modifier.fillMaxWidth().imePadding(), contentAlignment = Alignment.TopCenter) {
            val inset = if (maxWidth < 356.dp) 16.dp else 20.dp
            Box(Modifier.widthIn(max = 506.dp).fillMaxWidth().padding(horizontal = inset)) { content() }
        }
    }
}

@Composable
private fun SheetHeading(title: String) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.SemiBold)
}

@Composable internal fun StarterSheet(close: ()->Unit, pick: (Entry)->Unit) {
    CreationSheet(close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            EntryButtons(136.dp, compact = true, pick = pick)
        }
    }
}

@Composable internal fun NewPack(opt: Options, fixed: Boolean?, close: ()->Unit, save: (Pack)->Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var author by rememberSaveable { mutableStateOf(opt.author) }
    var moving by rememberSaveable { mutableStateOf(fixed ?: false) }
    CreationSheet(close) {
        val focus = LocalFocusManager.current
        val authorFocus = remember { FocusRequester() }
        val ready = name.isNotBlank() && author.isNotBlank()
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SheetHeading("Novo pacote")
            if (fixed == null) StickerType(moving, { moving = it }, plural = true)
            OutlinedTextField(name, { name = it.take(128) }, label = { Text("Nome do pacote") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { authorFocus.requestFocus() }))
            OutlinedTextField(author, { author = it.take(128) }, label = { Text("Autor") },
                singleLine = true, modifier = Modifier.fillMaxWidth().focusRequester(authorFocus),
                shape = RoundedCornerShape(16.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
            Button({
                focus.clearFocus()
                save(Pack(name = name.trim(), author = author.trim(), animated = moving))
            }, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = ready) {
                Text(if (fixed != null) "Criar e salvar" else "Criar pacote", textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable internal fun Destination(packs: List<Pack>, close: ()->Unit, new: ()->Unit, pick: (Pack)->Unit) {
    CreationSheet(close) {
        val colors = MaterialTheme.colorScheme
        val large = LocalDensity.current.fontScale > 1.3f
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SheetHeading("Salvar em")
                    FilledTonalButton(new, Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Icon(Icons.Rounded.Add, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Novo pacote", textAlign = TextAlign.Center)
                    }
                }
            }
            itemsIndexed(packs, key = { _, pack -> pack.id }) { index, pack ->
                val top = if (index == 0) 24.dp else 8.dp
                val bottom = if (index == packs.lastIndex) 24.dp else 8.dp
                Surface(onClick = { pick(pack) }, shape = RoundedCornerShape(top, top, bottom, bottom),
                    color = colors.surfaceContainerHigh) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PackCover(pack, Modifier.size(52.dp))
                        Column(Modifier.weight(1f)) {
                            Text(pack.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            if (large) PackCount(pack)
                        }
                        if (!large) PackCount(pack)
                    }
                }
            }
        }
    }
}

@Composable
private fun PackCount(pack: Pack) {
    Text("${pack.stickers.size}/30", style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}
