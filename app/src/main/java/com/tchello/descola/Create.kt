package com.tchello.descola

import android.graphics.BitmapFactory
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke as Line
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlin.math.*

internal enum class Entry { FILE, CAMERA, BLANK, ART }

@Composable private fun Artwork(i: Int, modifier: Modifier) {
    val c = LocalContext.current
    val image by produceState<ImageBitmap?>(null, i) {
        value = withContext(Dispatchers.IO) { c.assets.open("drawings/$i.png").use { BitmapFactory.decodeStream(it).asImageBitmap() } }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        image?.let { Image(it, null, Modifier.fillMaxSize()) }
    }
}

@Composable private fun Fan(moving: Boolean, open: (Int)->Unit) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val reduced = scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f
    val phase = remember { Animatable(0f) }
    LaunchedEffect(moving, reduced) {
        if (!moving || reduced) phase.animateTo(0f, spring())
        else { phase.snapTo(0f); phase.animateTo(1f, infiniteRepeatable(tween(1800, easing = LinearEasing))) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1.36f), contentAlignment = Alignment.Center) {
        val w = maxWidth
        val shape = remember { GenericShape { size, _ ->
            for (i in 0..240) {
                val a = i * Math.PI / 120
                val r = (.466 + .023 * sin(12 * a)).toFloat()
                val x = size.width * (.5f + r * cos(a).toFloat())
                val y = size.height * (.5f + r * sin(a).toFloat())
                if (i == 0) moveTo(x,y) else lineTo(x,y)
            }; close()
        } }
        Box(Modifier.size(w * .72f).background(colors.primaryContainer.copy(alpha = .75f), shape))
        @Composable fun Piece(i: Int, size: Float, x: Float, y: Float, tilt: Float) {
            Artwork(i, Modifier.offset(x = w * x, y = w * y).size(w * size).graphicsLayer {
                rotationZ = tilt + if (moving || phase.value > 0) 8f * sin(phase.value * 2f * PI.toFloat() + x * 3f) else 0f
            }.clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Usar ilustração") { open(i) }
                .semantics { contentDescription = "Capivara $i" })
        }
        Piece(2, .39f, -.30f, -.095f, -15f)
        Piece(3, .41f, .29f, -.028f, 13f)
        Piece(1, .56f, -.024f, .07f, -5f)
    }
}

@Composable internal fun CreatePage(moving: Boolean, setMoving: (Boolean)->Unit, pick: (Entry, Int)->Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val width = maxWidth
        val height = maxHeight
        val large = LocalDensity.current.fontScale > 1.32f
        Column(Modifier.widthIn(max = 486.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = if (width < 356.dp) 16.dp else 20.dp).padding(top = 12.dp, bottom = 112.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth()) { Heading("Nova figurinha") }
            Spacer(Modifier.height(12.dp))
            Choices(listOf("Fixa", "Animada"), if (moving) 1 else 0) { setMoving(it == 1) }
            val air = ((height - 630.dp) / 4).coerceIn(8.dp, 64.dp)
            Spacer(Modifier.height(air))
            val fanWidth = if (large) ((height - 405.dp) * 1.25f).coerceIn(150.dp, 330.dp)
                else (height * .56f).coerceIn(280.dp, 440.dp)
            Box(Modifier.widthIn(max = fanWidth)) { Fan(moving) { pick(Entry.ART, it) } }
            Spacer(Modifier.height(air))
            EntryButtons(pick)
        }
    }
}

@Composable internal fun EntryButtons(pick: (Entry, Int)->Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ pick(Entry.FILE, 0) }, Modifier.weight(1f).heightIn(min = 68.dp), contentPadding = PaddingValues(12.dp)) {
            Icon(Icons.Rounded.AddPhotoAlternate, null, Modifier.size(26.dp))
            Spacer(Modifier.width(10.dp))
            Text("Foto ou vídeo", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
        FilledTonalIconButton({ pick(Entry.CAMERA, 0) }, Modifier.size(68.dp), shape = RoundedCornerShape(24.dp),
            colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = c.tertiaryContainer, contentColor = c.onTertiaryContainer)) {
            Icon(Icons.Rounded.PhotoCamera, "Tirar foto", Modifier.size(28.dp))
        }
    }
    Spacer(Modifier.height(10.dp))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth.value / LocalDensity.current.fontScale < 221
        @Composable fun Action(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, entry: Entry, modifier: Modifier) {
            TextButton({ pick(entry, 0) }, modifier.heightIn(min = if (stacked) 48.dp else 56.dp), contentPadding = PaddingValues(4.dp)) {
                Icon(icon, null, Modifier.size(21.dp)); Spacer(Modifier.width(7.dp)); Text(text)
            }
        }
        if (stacked) Column {
            Action("Em branco", Icons.Rounded.Gesture, Entry.BLANK, Modifier.fillMaxWidth())
            Action("Ilustrações", Icons.Rounded.Interests, Entry.ART, Modifier.fillMaxWidth())
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Action("Em branco", Icons.Rounded.Gesture, Entry.BLANK, Modifier.weight(1f))
            Action("Ilustrações", Icons.Rounded.Interests, Entry.ART, Modifier.weight(1f))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun StarterSheet(art: Boolean, close: ()->Unit, pick: (Entry, Int)->Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            if (art) {
                Text("Capivaras", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(12.dp))
                repeat(2) { row ->
                    Row(Modifier.fillMaxWidth()) {
                        repeat(3) { col ->
                            val id = row * 3 + col + 1
                            Artwork(id, Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(20.dp))
                                .clickable(role = Role.Button) { pick(Entry.ART, id) }.padding(4.dp)
                                .semantics { contentDescription = "Capivara $id" })
                        }
                    }
                }
            } else EntryButtons(pick)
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
