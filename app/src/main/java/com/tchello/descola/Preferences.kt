package com.tchello.descola

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

internal data class Options(val mode: Int = 0, val palette: Int = 0, val auto: Boolean = true,
                            val edge: Boolean = true, val author: String = "") {
    fun persist(c: Context) {
        c.getSharedPreferences("options", 0).edit().putInt("mode", mode).putInt("palette", palette)
            .putBoolean("auto", auto).putBoolean("edge", edge).putString("author", author).apply()
    }
    companion object {
        fun load(c: Context) = c.getSharedPreferences("options", 0).run {
            Options(getInt("mode", 0), getInt("palette", 0), getBoolean("auto", true),
                getBoolean("edge", true), getString("author", "").orEmpty())
        }
    }
}

private val tones = listOf("Cores do Android", "Maré", "Goiaba", "Íris")
@Composable internal fun scheme(index: Int, dark: Boolean): ColorScheme {
    val context = LocalContext.current
    if (index == 0) return if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    val palette = when (index) {
        1 -> listOf(0xff006b5b,0xff91f5df,0xff00201a,0xff75d9c4,0xff00382e,0xff005144,0xfff4fbf7,0xff0e1513,0xffdfebe6,0xff263530,0xffb3e7ff,0xff103446)
        2 -> listOf(0xff96405b,0xffffd9e2,0xff3e001e,0xffffb1c6,0xff5e1031,0xff7a2847,0xfffff8f8,0xff1b1115,0xfff9e2e8,0xff3d2a31,0xffffdfad,0xff402b09)
        else -> listOf(0xff494ba5,0xffe3e1ff,0xff171552,0xffbfc2ff,0xff191970,0xff333580,0xfffbf8ff,0xff121219,0xffe6e5f3,0xff2b2b3b,0xffffd7ed,0xff491831)
    }.map { Color(it) }
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val surface = palette[if (dark) 7 else 6]
    val panel = palette[if (dark) 9 else 8]
    val ink = palette[if (dark) 8 else 9]
    fun level(t: Float) = androidx.compose.ui.graphics.lerp(surface, panel, t)
    val main = palette[if (dark) 3 else 0]
    return base.copy(primary = main, onPrimary = if (dark) palette[4] else Color.White,
        primaryContainer = palette[if (dark) 5 else 1], onPrimaryContainer = palette[if (dark) 1 else 2],
        secondaryContainer = panel, onSecondaryContainer = ink, secondary = main,
        onSecondary = if (dark) palette[4] else Color.White,
        tertiaryContainer = palette[if (dark) 11 else 10], onTertiaryContainer = palette[if (dark) 10 else 11],
        background = surface, onBackground = ink, surface = surface, onSurface = ink, surfaceTint = main,
        surfaceVariant = panel, onSurfaceVariant = androidx.compose.ui.graphics.lerp(ink, surface, .20f),
        surfaceContainerLowest = if (dark) Color.Black else Color.White, surfaceContainerLow = level(.37f),
        surfaceContainer = level(.58f), surfaceContainerHigh = level(.80f), surfaceContainerHighest = panel)
}

@Composable internal fun Choices(names: List<String>, active: Int, action: (Int)->Unit) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(colors.surfaceContainer).padding(3.dp)) {
        val narrow = maxWidth < 336.dp
        val stack = maxWidth.value / LocalDensity.current.fontScale < 86 * names.size
        @Composable fun Option(i: Int, modifier: Modifier) {
            val selected = active == i
            Box(modifier.heightIn(min = 48.dp).clip(CircleShape)
                .background(if (selected) colors.primary else Color.Transparent)
                .selectable(selected, role = Role.RadioButton) { action(i) }.padding(horizontal = 4.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center) {
                Text(names[i], color = if (selected) colors.onPrimary else colors.onSurface,
                    fontSize = if (narrow) 13.sp else 14.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
            }
        }
        if (stack) Column(Modifier.selectableGroup()) { names.indices.forEach { Option(it, Modifier.fillMaxWidth()) } }
        else Row(Modifier.selectableGroup()) { names.indices.forEach { Option(it, Modifier.weight(1f)) } }
    }
}

@Composable internal fun Heading(text: String) {
    Text(text, fontSize = if (LocalDensity.current.fontScale > 1.15f) 27.sp else 30.sp,
        fontWeight = FontWeight(680), lineHeight = 38.sp, modifier = Modifier.padding(vertical = 7.dp))
}

@Composable private fun Group(name: String) {
    Text(name, fontSize = 18.sp, fontWeight = FontWeight(640), modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
}

@Composable private fun OptionRow(title: String, value: String? = null, icon: ImageVector? = null,
                                  first: Boolean = true, last: Boolean = true, enabled: Boolean? = null,
                                  sample: ColorScheme? = null, action: ()->Unit) {
    val c = MaterialTheme.colorScheme
    val a = if (first) 20.dp else 4.dp
    val b = if (last) 20.dp else 4.dp
    Surface(onClick = action, shape = RoundedCornerShape(a,a,b,b), color = c.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (sample != null) Swatch(sample) else icon?.let { Icon(it, null, tint = c.primary) }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                value?.takeIf { it.isNotBlank() }?.let { Text(it, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
            }
            if (enabled != null) Switch(checked = enabled, onCheckedChange = null)
            else Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.primary)
        }
    }
    if (!last) Spacer(Modifier.height(3.dp))
}

@Composable private fun Swatch(s: ColorScheme) {
    Row(Modifier.size(24.dp).clip(CircleShape)) {
        Box(Modifier.weight(1f).fillMaxHeight().background(s.primary))
        Box(Modifier.weight(1f).fillMaxHeight().background(s.primaryContainer))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun Preferences(opt: Options, isDark: Boolean, sent: List<Pack>, change: (Options)->Unit, withdraw: (String)->Unit) {
    var shown by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf<Pack?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 506.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = if (maxWidth < 356.dp) 16.dp else 20.dp).padding(top = 12.dp, bottom = 112.dp)) {
            Heading("Ajustes")
            Group("Aparência")
            Choices(listOf("Sistema", "Claro", "Escuro"), opt.mode) { change(opt.copy(mode = it)) }
            Spacer(Modifier.height(8.dp))
            OptionRow("Paleta", tones[opt.palette], sample = MaterialTheme.colorScheme) { shown = "Paleta" }
            Group("Novas figurinhas")
            OptionRow("Recortar fotos ao abrir", icon = Icons.Rounded.ContentCut, last = false, enabled = opt.auto) { change(opt.copy(auto = !opt.auto)) }
            OptionRow("Borda branca", icon = Icons.Rounded.Gesture, first = false, last = false, enabled = opt.edge) { change(opt.copy(edge = !opt.edge)) }
            OptionRow("Assinatura dos pacotes", opt.author, Icons.Rounded.Edit, first = false) { shown = "Assinatura" }
            Group("Aplicativo")
            if (sent.isNotEmpty()) OptionRow("Pacotes no WhatsApp", icon = Icons.Rounded.CollectionsBookmark, last = false) { shown = "Pacotes no WhatsApp" }
            OptionRow("Privacidade", icon = Icons.Rounded.Lock, first = sent.isEmpty(), last = false) { shown = "Privacidade" }
            OptionRow("Sobre o Descola", BuildConfig.VERSION_NAME, Icons.Rounded.Info, first = false) { shown = "Sobre o Descola" }
        }
    }
    if (shown.isNotEmpty()) ModalBottomSheet(onDismissRequest = { shown = "" }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(shown, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            when(shown) {
                "Paleta" -> tones.forEachIndexed { i, name ->
                    val sample = scheme(i, isDark)
                    Surface(onClick = { change(opt.copy(palette = i)); shown = "" }, color = if (i == opt.palette) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                        modifier = Modifier.semantics { selected = i == opt.palette }, shape = RoundedCornerShape(20.dp)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Swatch(sample); Text(name, Modifier.weight(1f)); if (i == opt.palette) Icon(Icons.Rounded.Check, null)
                        }
                    }
                }
                "Assinatura" -> {
                    var author by remember { mutableStateOf(opt.author) }
                    OutlinedTextField(author, { author = it.take(128) }, label = { Text("Autor") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button({ change(opt.copy(author = author.trim())); shown = "" }, Modifier.align(Alignment.End)) { Text("Salvar") }
                }
                "Pacotes no WhatsApp" -> sent.forEach { p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name, Modifier.weight(1f)); TextButton({ confirmation = p }) { Text("Retirar acesso") }
                    }
                }
                "Privacidade" -> {
                    Text("O Descola guarda os originais das imagens, vídeos e sons neste aparelho para você poder editar de novo. A cópia de segurança também inclui esses arquivos.")
                    Text("Ao adicionar um pacote, o WhatsApp recebe as figurinhas prontas, os sons, a capa e os dados do pacote. Novas edições só vão para lá quando você adicionar o pacote outra vez.")
                }
                else -> {
                    Text("Versão ${BuildConfig.VERSION_NAME}")
                    Text("U²-Net e U²-NetP · ONNX Runtime · libwebp")
                    Text("Licenças", style = MaterialTheme.typography.titleMedium)
                    val context = LocalContext.current
                    val license by produceState("") { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { context.assets.open("notices.txt").bufferedReader().use { it.readText() } } }
                    Text(license, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    confirmation?.let { p -> AlertDialog(onDismissRequest = { confirmation = null }, title = { Text("Retirar acesso a “${p.name}”?") },
        text = { Text("O pacote fica no Descola. Para tirá-lo da sua lista de figurinhas, remova-o também no WhatsApp.") },
        confirmButton = { TextButton({ withdraw(p.id); confirmation = null; shown = "" }) { Text("Retirar acesso") } },
        dismissButton = { TextButton({ confirmation = null }) { Text("Cancelar") } }) }
}
