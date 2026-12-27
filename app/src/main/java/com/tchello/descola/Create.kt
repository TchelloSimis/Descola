package com.tchello.descola

import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal enum class Entry { FILE, CAMERA, BLANK }

@Composable internal fun CreatePage(moving: Boolean, setMoving: (Boolean)->Unit, pick: (Entry)->Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val inset = if (maxWidth < 356.dp) 16.dp else 20.dp
        val compact = maxHeight < 530.dp || LocalDensity.current.fontScale > 1.32f
        val gap = if (compact) 16.dp else ((maxHeight - 410.dp) / 3).coerceIn(24.dp, 152.dp)
        Column(Modifier.widthIn(max = 486.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = inset).padding(top = 12.dp, bottom = 112.dp)) {
            Box(Modifier.semantics { heading() }) { Heading("Nova figurinha") }
            Spacer(Modifier.height(12.dp))
            Choices(listOf("Fixa", "Animada"), if (moving) 1 else 0) { setMoving(it == 1) }
            Spacer(Modifier.height(gap))
            EntryButtons(compact, pick)
        }
    }
}

@Composable private fun EntryButtons(compact: Boolean, pick: (Entry)->Unit) {
    val colors = MaterialTheme.colorScheme
    Button({ pick(Entry.FILE) }, Modifier.fillMaxWidth().heightIn(min = if (compact) 88.dp else 164.dp),
        shape = RoundedCornerShape(36.dp, 36.dp, 12.dp, 36.dp), contentPadding = PaddingValues(16.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.AddPhotoAlternate, null, Modifier.size(if (compact) 28.dp else 48.dp))
            Text("Foto ou vídeo", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center)
        }
    }
    Spacer(Modifier.height(10.dp))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth.value / LocalDensity.current.fontScale < 280f
        @Composable fun Action(text: String, icon: ImageVector, entry: Entry, modifier: Modifier) {
            FilledTonalButton({ pick(entry) }, modifier.heightIn(min = if (stacked || compact) 56.dp else 72.dp),
                shape = RoundedCornerShape(24.dp), contentPadding = PaddingValues(8.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer)) {
                Icon(icon, null, Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(text, textAlign = TextAlign.Center)
            }
        }
        if (stacked) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Action("Tirar foto", Icons.Rounded.PhotoCamera, Entry.CAMERA, Modifier.fillMaxWidth())
            Action("Em branco", Icons.Rounded.Gesture, Entry.BLANK, Modifier.fillMaxWidth())
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Action("Tirar foto", Icons.Rounded.PhotoCamera, Entry.CAMERA, Modifier.weight(1f))
            Action("Em branco", Icons.Rounded.Gesture, Entry.BLANK, Modifier.weight(1f))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun StarterSheet(close: ()->Unit, pick: (Entry)->Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 446.dp).fillMaxWidth()) { EntryButtons(compact = true, pick = pick) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun NewPack(opt: Options, fixed: Boolean?, close: ()->Unit, save: (Pack)->Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var author by rememberSaveable { mutableStateOf(opt.author) }
    var moving by rememberSaveable { mutableStateOf(fixed ?: false) }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Novo pacote", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            if (fixed == null) Choices(listOf("Fixas", "Animadas"), if (moving) 1 else 0) { moving = it == 1 }
            OutlinedTextField(name, { name = it.take(128) }, label = { Text("Nome do pacote") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
            OutlinedTextField(author, { author = it.take(128) }, label = { Text("Autor") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
            Button({ save(Pack(name = name.trim(), author = author.trim(), animated = moving)) },
                Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = name.isNotBlank() && author.isNotBlank()) {
                Text(if (fixed != null) "Criar e salvar" else "Criar pacote")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun Destination(packs: List<Pack>, close: ()->Unit, new: ()->Unit, pick: (Pack)->Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
            Text("Salvar em", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(12.dp))
            packs.forEach { p ->
                Surface(onClick = { pick(p) }, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        Text("${p.stickers.size}/30", style = MaterialTheme.typography.labelLarge)
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
            TextButton(new, Modifier.heightIn(min = 52.dp)) { Icon(Icons.Rounded.Add, null); Text("Novo pacote") }
        }
    }
}