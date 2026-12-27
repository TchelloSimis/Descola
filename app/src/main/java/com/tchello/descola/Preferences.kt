package com.tchello.descola

import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.flow.first

internal data class Options(val mode: Int = 0, val palette: Int = 0, val auto: Boolean = true,
                            val edge: Boolean = true, val author: String = "") {
    fun persist(c: Context) {
        c.getSharedPreferences("options", 0).edit {
            putInt("mode", mode).putInt("palette", palette)
            putBoolean("auto", auto).putBoolean("edge", edge).putString("author", author)
        }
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
        1 -> listOf(0xff006b5b,0xff91f5df,0xff00201a,0xff75d9c4,0xff00382e,0xff005144,0xfff4fbf7,0xff0e1513,0xffdfebe6,0xff263530,0xffb3e7ff,0xff103446,0xff005f7d,0xff86d3f6)
        2 -> listOf(0xff96405b,0xffffd9e2,0xff3e001e,0xffffb1c6,0xff5e1031,0xff7a2847,0xfffff8f8,0xff1b1115,0xfff9e2e8,0xff3d2a31,0xffffdfad,0xff402b09,0xff815000,0xffffbc57)
        else -> listOf(0xff494ba5,0xffe3e1ff,0xff171552,0xffbfc2ff,0xff191970,0xff333580,0xfffbf8ff,0xff121219,0xffe6e5f3,0xff2b2b3b,0xffffd7ed,0xff491831,0xff82335b,0xffffadd7)
    }.map { Color(it) }
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val surface = palette[if (dark) 7 else 6]
    val panel = palette[if (dark) 9 else 8]
    val ink = palette[if (dark) 8 else 9]
    fun level(t: Float) = lerp(surface, panel, t)
    val main = palette[if (dark) 3 else 0]
    val inverse = palette[if (dark) 0 else 3]
    return base.copy(primary = main, onPrimary = if (dark) palette[4] else Color.White,
        primaryContainer = palette[if (dark) 5 else 1], onPrimaryContainer = palette[if (dark) 1 else 2],
        secondaryContainer = panel, onSecondaryContainer = ink, secondary = main,
        onSecondary = if (dark) palette[4] else Color.White,
        tertiary = palette[if (dark) 13 else 12], onTertiary = if (dark) palette[11] else Color.White,
        tertiaryContainer = palette[if (dark) 11 else 10], onTertiaryContainer = palette[if (dark) 10 else 11],
        background = surface, onBackground = ink, surface = surface, onSurface = ink, surfaceTint = main,
        surfaceVariant = panel, onSurfaceVariant = lerp(ink, surface, .20f),
        inverseSurface = ink, inverseOnSurface = surface, inversePrimary = inverse,
        outline = lerp(ink, surface, .36f), outlineVariant = lerp(ink, surface, .74f),
        surfaceDim = if (dark) surface else level(1f), surfaceBright = if (dark) level(1f) else surface,
        surfaceContainerLowest = if (dark) Color.Black else Color.White, surfaceContainerLow = level(.37f),
        surfaceContainer = level(.58f), surfaceContainerHigh = level(.80f), surfaceContainerHighest = panel)
}

@Composable internal fun Choices(names: List<String>, active: Int, action: (Int)->Unit) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
        .background(colors.surfaceContainer).padding(3.dp)) {
        val size = if (maxWidth < 336.dp) 13.sp else 14.sp
        Layout(modifier = Modifier.fillMaxWidth().selectableGroup(), content = {
            names.forEachIndexed { i, name ->
                val chosen = i == active
                Box(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(26.dp))
                    .background(if (chosen) colors.primary else Color.Transparent)
                    .selectable(chosen, role = Role.RadioButton) { action(i) }
                    .padding(horizontal = 6.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                    Text(name, color = if (chosen) colors.onPrimary else colors.onSurface,
                        fontSize = size, lineHeight = 20.sp, textAlign = TextAlign.Center,
                        fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }) { children, bounds ->
            val width = bounds.maxWidth
            val cell = width / children.size.coerceAtLeast(1)
            val stacked = children.any { it.maxIntrinsicWidth(Constraints.Infinity) > cell }
            val gap = if (stacked) 4.dp.roundToPx() else 0
            val items = children.mapIndexed { i, child ->
                val w = when {
                    stacked -> width
                    i == children.lastIndex -> width - cell * i
                    else -> cell
                }
                child.measure(Constraints.fixedWidth(w))
            }
            val h = if (stacked) items.sumOf { it.height } + gap * items.lastIndex
                else items.maxOfOrNull { it.height } ?: 0
            layout(width, h) {
                var y = 0
                items.forEachIndexed { i, item ->
                    if (stacked) { item.placeRelative(0, y); y += item.height + gap }
                    else item.placeRelative(i * cell, (h - item.height) / 2)
                }
            }
        }
    }
}

@Composable internal fun Heading(text: String) {
    Text(text, fontSize = if (LocalDensity.current.fontScale > 1.15f) 27.sp else 30.sp,
        fontWeight = FontWeight(680), lineHeight = 38.sp, modifier = Modifier.padding(vertical = 7.dp))
}

private enum class Detail(val title: String) {
    Palette("Paleta"), Signature("Assinatura dos pacotes"), Access("Pacotes no WhatsApp"),
    About("Sobre o Descola"), Updates("Atualizações")
}

@Composable private fun Group(name: String, first: Boolean = false) {
    Text(name, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight(640),
        modifier = Modifier.padding(top = if (first) 9.dp else 18.dp, bottom = 6.dp).semantics { heading() })
}

// Use the actual shaped text (including font scaling and the user's author name).
@Composable private fun LabelValue(label: String, value: String, modifier: Modifier, small: Boolean = false) {
    Layout(modifier = modifier, content = {
        Text(label, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight(550))
        if (value.isNotBlank()) Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            fontSize = if (small) 14.sp else 15.sp, lineHeight = 21.sp)
    }) { nodes, constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val name = nodes.first().measure(loose)
        val detail = nodes.getOrNull(1)?.measure(loose)
        val below = detail != null && name.width + detail.width + 14.dp.roundToPx() > width
        val height = if (below) name.height + (detail?.height ?: 0) else maxOf(name.height, detail?.height ?: 0)
        layout(width, height) {
            name.placeRelative(0, if (below) 0 else (height - name.height) / 2)
            if (detail != null) detail.placeRelative(if (below) 0 else width - detail.width,
                if (below) name.height else (height - detail.height) / 2)
        }
    }
}

@Composable private fun Swatch(sample: ColorScheme, expanded: Boolean = false) {
    if (expanded) {
        Box(Modifier.size(42.dp, 20.dp)) {
            listOf(sample.primary, sample.primaryContainer, lerp(sample.primary, sample.primaryContainer, .5f))
                .forEachIndexed { i, tone -> Box(Modifier.offset(x = (i * 11).dp).size(20.dp).background(tone, CircleShape)) }
        }
    } else Row(Modifier.size(17.dp).clip(CircleShape)) {
        Box(Modifier.weight(1f).fillMaxHeight().background(sample.primary))
        Box(Modifier.weight(1f).fillMaxHeight().background(sample.primaryContainer))
    }
}

@Composable private fun Entry(
    detail: Detail, focus: FocusRequester, open: (Detail) -> Unit, value: String = "",
    first: Boolean = true, last: Boolean = true
) {
    val c = MaterialTheme.colorScheme
    val top = if (first) 20.dp else 4.dp
    val bottom = if (last) 20.dp else 4.dp
    val update = detail == Detail.Updates
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom))
        .background(c.surfaceContainer).focusRequester(focus)
        .clickable(role = Role.Button) { open(detail) }.heightIn(min = if (update) 48.dp else 52.dp)
        .padding(horizontal = 14.dp, vertical = if (update) 10.dp else 7.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (detail == Detail.Palette) {
            Swatch(c)
            Spacer(Modifier.width(9.dp))
        }
        LabelValue(detail.title, value, Modifier.weight(1f), small = update)
        Spacer(Modifier.width(6.dp))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null,
            Modifier.size(if (update) 22.dp else 21.dp), tint = c.primary)
    }
    if (!last) Spacer(Modifier.height(3.dp))
}

@Composable private fun SettingSwitch(title: String, checked: Boolean, modifier: Modifier = Modifier,
                                      inset: Dp = 14.dp, change: (Boolean) -> Unit) {
    Row(modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change)
        .heightIn(min = 52.dp).padding(horizontal = inset, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, Modifier.weight(1f), fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight(550))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable internal fun Preferences(opt: Options, isDark: Boolean, sent: List<Pack>, change: (Options)->Unit,
                                     withdraw: (String)->Unit, updates: AppUpdates) {
    var shown by rememberSaveable { mutableStateOf<Detail?>(null) }
    var returning by rememberSaveable { mutableStateOf<Detail?>(null) }
    val links = remember { Detail.entries.associateWith { FocusRequester() } }
    val open: (Detail) -> Unit = { returning = null; shown = it }
    val close: () -> Unit = { returning = shown; shown = null }
    val c = MaterialTheme.colorScheme
    val update = updates.state
    val palette = opt.palette.takeIf { it in tones.indices } ?: tones.lastIndex
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val gutter = if (maxWidth < 356.dp) 16.dp else 20.dp
        Column(Modifier.widthIn(max = 506.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = gutter).padding(top = 12.dp, bottom = 112.dp)) {
            Box(Modifier.semantics { heading() }) { Heading("Ajustes") }
            Group("Aparência", first = true)
            Choices(listOf("Sistema", "Claro", "Escuro"), opt.mode) { change(opt.copy(mode = it)) }
            Spacer(Modifier.height(8.dp))
            Entry(Detail.Palette, links.getValue(Detail.Palette), open, tones[palette])

            Group("Novas figurinhas")
            SettingSwitch("Recortar fotos ao abrir", opt.auto, Modifier
                .clip(RoundedCornerShape(20.dp, 20.dp, 4.dp, 4.dp)).background(c.surfaceContainer)) {
                change(opt.copy(auto = it))
            }
            Spacer(Modifier.height(3.dp))
            SettingSwitch("Borda branca", opt.edge, Modifier
                .clip(RoundedCornerShape(4.dp)).background(c.surfaceContainer)) { change(opt.copy(edge = it)) }
            Spacer(Modifier.height(3.dp))
            Entry(Detail.Signature, links.getValue(Detail.Signature), open, opt.author, first = false)

            if (sent.isNotEmpty()) {
                Spacer(Modifier.height(18.dp))
                Entry(Detail.Access, links.getValue(Detail.Access), open)
            }
            Group("Aplicativo")
            Entry(Detail.About, links.getValue(Detail.About), open, last = false)
            Entry(Detail.Updates, links.getValue(Detail.Updates), open,
                update.available?.let { "$it disponível" } ?: BuildConfig.VERSION_NAME, first = false)
        }
    }
    returning?.let { target ->
        val window = LocalWindowInfo.current
        LaunchedEffect(target, sent.isEmpty()) {
            snapshotFlow { window.isWindowFocused }.first { it }
            withFrameNanos { }
            val row = if (target == Detail.Access && sent.isEmpty()) Detail.About else target
            links.getValue(row).requestFocus()
            returning = null
        }
    }
    shown?.let { detail ->
        DetailSheet(if (detail == Detail.Signature) "Assinatura" else detail.title, close) {
            when (detail) {
                Detail.Palette -> PaletteList(palette, isDark) { change(opt.copy(palette = it)); close() }
                Detail.Signature -> {
                    var author by rememberSaveable { mutableStateOf(opt.author) }
                    OutlinedTextField(author, { author = it.take(128) }, label = { Text("Autor") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button({ change(opt.copy(author = author.trim())); close() },
                        Modifier.align(Alignment.End).heightIn(min = 48.dp)) { Text("Salvar") }
                }
                Detail.Access -> AccessList(sent) { id -> close(); withdraw(id) }
                Detail.About -> AboutApp()
                Detail.Updates -> UpdateDetails(update, updates)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun DetailSheet(title: String, close: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    val c = MaterialTheme.colorScheme
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = close, sheetState = state, sheetMaxWidth = 540.dp,
        containerColor = c.surface, contentColor = c.onSurface, dragHandle = null,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.weight(1f).semantics { heading() }, fontSize = 21.sp,
                lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = close, modifier = Modifier.size(48.dp).focusRequester(focus)) {
                Icon(Icons.Rounded.Close, "Fechar", tint = c.primary)
            }
        }
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp), content = body)
    }
}

@Composable private fun PaletteList(active: Int, dark: Boolean, select: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.selectableGroup()) {
        tones.forEachIndexed { i, name ->
            val chosen = active == i
            val sample = scheme(i, dark)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(if (chosen) c.secondaryContainer else Color.Transparent)
                .selectable(chosen, role = Role.RadioButton) { select(i) }
                .heightIn(min = 52.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Swatch(sample, expanded = true)
                Text(name, Modifier.weight(1f), color = if (chosen) c.onSecondaryContainer else c.onSurface,
                    fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable private fun AccessList(sent: List<Pack>, withdraw: (String) -> Unit) {
    var requested by rememberSaveable { mutableStateOf<String?>(null) }
    if (sent.isEmpty()) Text("Nenhum pacote com acesso ativo.")
    else Text("Para enviar alterações ao WhatsApp, adicione o pacote de novo.")
    sent.forEach { pack ->
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 14.dp, vertical = 6.dp)) {
            Text(pack.name, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 6.dp))
            TextButton(onClick = { requested = pack.id }, modifier = Modifier.align(Alignment.End)
                .semantics { contentDescription = "Retirar acesso a ${pack.name}" }) { Text("Retirar acesso") }
        }
    }
    sent.firstOrNull { it.id == requested }?.let { pack ->
        AlertDialog(onDismissRequest = { requested = null }, title = { Text("Retirar acesso?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("“${pack.name}” fica no Descola. Para tirá-lo da sua lista de figurinhas, remova-o também no WhatsApp.")
                }
            },
            confirmButton = { TextButton({ requested = null; withdraw(pack.id) }) { Text("Retirar acesso") } },
            dismissButton = { TextButton({ requested = null }) { Text("Cancelar") } })
    }
}

@Composable private fun AboutApp() {
    Text("Versão ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
    Text("Os originais ficam neste aparelho. A cópia editável inclui fotos, vídeos e sons inteiros, mesmo após o recorte.")
    Text("Ao adicionar um pacote, o WhatsApp recebe as figurinhas, os sons, a capa e os dados do pacote, não os originais.")
    Text("A busca de versões consulta o GitHub sem enviar suas figurinhas.")
    Text("Licenças", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    Text("U²-Net e U²-NetP · ONNX Runtime · libwebp", style = MaterialTheme.typography.bodyMedium)
    val context = LocalContext.current
    val license by produceState("") {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            context.assets.open("notices.txt").bufferedReader().use { it.readText() }
        }
    }
    Text(license, style = MaterialTheme.typography.bodySmall)
}

@Composable private fun UpdateDetails(state: UpdateState, updates: AppUpdates) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    LabelValue("Versão instalada", BuildConfig.VERSION_NAME,
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 8.dp))
    state.available?.let { available ->
        var failed by rememberSaveable(available) { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(c.primaryContainer).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CompositionLocalProvider(LocalContentColor provides c.onPrimaryContainer) {
                Text("Versão $available disponível", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            Button(onClick = {
                updates.refresh()
                if (updates.state.available == available) {
                    failed = try {
                        val page = releasePage(available).toUri()
                        context.startActivity(Intent(Intent.ACTION_VIEW, page))
                        false
                    } catch (_: android.content.ActivityNotFoundException) {
                        true
                    } catch (_: SecurityException) {
                        true
                    }
                }
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Ver no GitHub", textAlign = TextAlign.Center)
                Spacer(Modifier.width(6.dp))
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
            }
        }
        if (failed) Text("Não foi possível abrir o GitHub. Verifique o navegador e tente de novo.",
            color = c.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    SettingSwitch("Busca automática", state.automatic, inset = 0.dp, change = updates::setAutomatic)
    val status = when {
        state.checking -> "Verificando…"
        !state.message.isNullOrBlank() -> state.message
        state.available == null -> "Nenhuma consulta recente."
        else -> null
    }
    if (status != null) Text(status, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    TextButton(onClick = { updates.check(manual = true) }, enabled = !state.checking,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text("Buscar agora", textAlign = TextAlign.Center)
    }
}
