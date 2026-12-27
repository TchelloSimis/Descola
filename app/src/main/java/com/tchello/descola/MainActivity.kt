package com.tchello.descola

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
class MainActivity : ComponentActivity() {
    private val studio by viewModels<Studio>()
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge()
        if (state == null) deliver(intent)
        else if (studio.opened == null) studio.opened = state.getString("open")
        setContent {
            val options = studio.options
            val dark = if (options.mode == 0) isSystemInDarkTheme() else options.mode == 2
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark
                }
            }
            MaterialTheme(colorScheme = scheme(options.palette, dark), motionScheme = MotionScheme.expressive()) {
                Surface(Modifier.fillMaxSize()) { Root(studio, dark) }
            }
        }
    }
    override fun onResume() {
        super.onResume()
        studio.updates.refresh()
    }
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("open", studio.opened); super.onSaveInstanceState(outState) }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); deliver(intent) }
    @Suppress("DEPRECATION") private fun deliver(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) runCatching { i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) }
            .getOrNull()?.takeIf { it.scheme == "content" }?.let(studio::receive)
    }
}

@Composable private fun Root(vm: Studio, dark: Boolean) {
    val context = LocalContext.current
    val pager = rememberPagerState { 3 }
    val scope = rememberCoroutineScope()
    // A restored tab or a partially visible neighbour isn't a new visit.
    LaunchedEffect(pager, vm) {
        snapshotFlow { pager.settledPage }.drop(1).collect { page ->
            if (page == 2) vm.updates.check()
        }
    }
    val snack = remember { SnackbarHostState() }
    val stateHolder = rememberSaveableStateHolder()
    val project = vm.project
    val pack = vm.active
    var camera by rememberSaveable { mutableStateOf("") }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri -> if (uri != null) vm.begin(uri = uri) }
    val photo = rememberLauncherForActivityResult(TakePicture()) { ok ->
        if (camera.isNotEmpty()) {
            val tmp = File(context.cacheDir, "work/$camera")
            if (ok) vm.begin(camera = tmp) else tmp.delete()
            camera = ""
        }
    }
    val backup = rememberLauncherForActivityResult(CreateDocument("application/zip")) { uri ->
        val selected = vm.shelf.packs.firstOrNull { it.id == exporting }
        if (selected != null && uri != null) vm.export(selected, uri)
        else if (uri != null) vm.notice = "Abra o pacote e salve a cópia novamente."
        exporting = null
    }
    val restore = rememberLauncherForActivityResult(OpenDocument()) { uri -> if (uri != null) vm.importAlbum(uri) }
    val request = vm.whatsRequest
    if (request != null) key(request.token) {
        val add = rememberLauncherForActivityResult(StartActivityForResult()) { request.finish(it) }
        LaunchedEffect(request) { request.launch { add.launch(it) } }
    }
    LaunchedEffect(vm) {
        for (intent in vm.shares) try { context.startActivity(intent) }
        catch (_: Exception) { vm.notice = "Não foi possível abrir o aplicativo escolhido." }
    }
    LaunchedEffect(vm.notice) {
        vm.notice?.let { message ->
            if (!vm.fatal) { snack.currentSnackbarData?.dismiss(); snack.showSnackbar(message); vm.notice = null }
        }
    }
    fun choose(entry: Entry) {
        vm.sheet = Sheet.NONE
        try {
            when (entry) {
                Entry.FILE -> picker.launch(arrayOf("image/*", "video/*"))
                Entry.CAMERA -> {
                    camera = "${newId()}.jpg"
                    val tmp = File(context.cacheDir, "work").also { it.mkdirs() }
                    photo.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", File(tmp, camera)))
                }
                Entry.BLANK -> vm.begin(blank = true)
            }
        } catch (_: Exception) { vm.notice = if (entry == Entry.CAMERA) "Câmera indisponível. Escolha uma foto." else "Não foi possível abrir o seletor." }
    }
    BackHandler(enabled = project == null && (pack != null || pager.currentPage != 0)) {
        if (pack != null) vm.opened = null else scope.launch { pager.animateScrollToPage(0) }
    }
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        when {
            project != null -> key(project.session.id) { Editor(project.work, vm.busy == null, vm::finish) { vm.discard(project.session.id) } }
            pack != null -> stateHolder.SaveableStateProvider(pack.id) {
                PackPage(pack, { vm.opened = null }, vm::update, { vm.remove(pack) }, { vm.sheet = Sheet.SOURCE },
                    { vm.begin(sticker = it) }, { vm.duplicate(pack, it) }, { vm.send(pack, it) },
                    { vm.sheet = Sheet.ARCHIVE }, vm::share, vm::copy)
            }
            else -> stateHolder.SaveableStateProvider("root") {
                HorizontalPager(pager, Modifier.fillMaxSize(), pageSpacing = 12.dp,
                    flingBehavior = PagerDefaults.flingBehavior(pager, snapPositionalThreshold = .30f)) { page ->
                    when (page) {
                        0 -> CreatePage(vm.animated, { vm.animated = it }, ::choose)
                        1 -> Library(vm.shelf.packs, { vm.opened = it.id }, { vm.sheet = Sheet.NEW },
                            { restore.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) })
                        2 -> Preferences(vm.options, dark, vm.shelf.sent, vm::preferences, vm::withdraw, vm.updates)
                    }
                }
                Dock(pager, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                    updateAvailable = vm.updates.state.available != null)
            }
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = if (pack == null && project == null) 92.dp else 12.dp))
    }
    when (vm.sheet) {
        Sheet.NONE -> Unit
        Sheet.SOURCE -> StarterSheet(vm::cancelSheet, ::choose)
        Sheet.NEW -> NewPack(vm.options, vm.pendingType(), vm::cancelSheet, vm::target)
        Sheet.TARGET -> Destination(vm.destinations, vm::cancelSheet, { vm.sheet = Sheet.NEW }, vm::target)
        Sheet.ARCHIVE -> if (pack != null) AlertDialog(onDismissRequest = vm::cancelSheet,
            title = { Text("Salvar cópia de “${pack.name}”?") },
            text = { Text("A cópia inclui as fotos, vídeos e áudios originais, mesmo as partes que você cortou.") },
            confirmButton = { TextButton({ vm.cancelSheet(); exporting = pack.id; backup.launch("${pack.name.replace('/', '-')}.zip") }) { Text("Salvar cópia") } },
            dismissButton = { TextButton(vm::cancelSheet) { Text("Cancelar") } })
    }
    vm.busy?.let { status -> Dialog(onDismissRequest = {}) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (vm.progress in 0f..1f) CircularProgressIndicator(progress = { vm.progress }, modifier = Modifier.size(30.dp))
                else CircularProgressIndicator(Modifier.size(30.dp))
                Text(status)
            }
        }
    } }
    if (vm.fatal && vm.busy == null) AlertDialog(onDismissRequest = {}, text = { Text(vm.notice.orEmpty()) },
        confirmButton = { TextButton({ vm.notice = null; vm.start() }) { Text("Tentar de novo") } })
}