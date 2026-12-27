package com.tchello.descola

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.widget.ImageView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StickerPreview(
    pack: Pack, initial: Int, dismiss: () -> Unit, onUpdate: (Pack) -> Unit,
    onEdit: (Sticker) -> Unit, onDuplicate: (Sticker) -> Unit, onShare: (Sticker) -> Unit,
    onCopy: (Sticker) -> Unit, onMove: (Sticker) -> Unit
) {
    val items = pack.stickers
    val pager = rememberPagerState(initialPage = initial) { items.size }
    val scope = rememberCoroutineScope()
    val page = pager.settledPage
    val settled = !pager.isScrollInProgress
    val sticker = items[page]
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val many = items.size > 1
    val cover = pack.coverSticker()?.id == sticker.id
    val hasSound = sticker.edit.sound != null
    var menu by remember(sticker.id) { mutableStateOf(false) }
    var deleting by rememberSaveable(sticker.id) { mutableStateOf(false) }
    var animate by rememberSaveable { mutableStateOf(ValueAnimator.areAnimatorsEnabled()) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = lifecycle == Lifecycle.State.RESUMED && settled && !deleting && !menu
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = 540.dp, containerColor = colors.surface) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${page + 1} de ${items.size}", Modifier.weight(1f).clearAndSetSemantics {
                heading()
                contentDescription = "Figurinha ${page + 1} de ${items.size}"
            }, style = type.titleMedium, fontWeight = FontWeight.SemiBold)
            val scale by animateFloatAsState(if (sticker.favorite) 1.14f else 1f, spring(.6f, 800f), label = "Favorita")
            IconToggleButton(checked = sticker.favorite, enabled = settled, onCheckedChange = { favorite ->
                onUpdate(pack.copy(stickers = items.map { if (it.id == sticker.id) it.copy(favorite = favorite) else it }))
            }) {
                Icon(if (sticker.favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    if (sticker.favorite) "Remover dos favoritos" else "Favoritar", Modifier.scale(scale))
            }
            IconButton({ dismiss(); onShare(sticker) }, enabled = settled) {
                Icon(Icons.Rounded.Share, if (hasSound) "Compartilhar WebP sem som" else "Compartilhar WebP")
            }
            Box {
                IconButton({ menu = true }, enabled = settled) { Icon(Icons.Rounded.MoreVert, "Opções da figurinha") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (many) {
                        DropdownMenuItem(text = { Text(if (cover) "Capa atual" else "Usar como capa") },
                            enabled = !cover, leadingIcon = { Icon(Icons.Rounded.Image, null) },
                            onClick = { menu = false; dismiss(); onUpdate(pack.copy(coverId = sticker.id)) })
                        DropdownMenuItem(text = { Text("Mover figurinha") }, leadingIcon = { Icon(Icons.Rounded.SwapVert, null) },
                            onClick = { menu = false; dismiss(); onMove(sticker) })
                    }
                    DropdownMenuItem(text = { Text("Duplicar") }, enabled = items.size < 30,
                        leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                        onClick = { menu = false; dismiss(); onDuplicate(sticker) })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("Excluir figurinha", color = colors.error) },
                        leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = colors.error) },
                        onClick = { menu = false; deleting = true })
                }
            }
            IconButton(dismiss) { Icon(Icons.Rounded.Close, "Fechar prévia") }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(28.dp)).background(colors.surfaceContainer), contentAlignment = Alignment.Center) {
                val side = if (many) 76.dp else 24.dp
                HorizontalPager(state = pager, key = { items[it].id },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).height((maxWidth - side).coerceIn(96.dp, 336.dp))) { i ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        StickerPicture(items[i], Modifier.fillMaxHeight().aspectRatio(1f), full = true,
                            playing = animate && i == page && !deleting && !menu)
                    }
                }
                if (many) {
                    IconButton({ scope.launch { pager.animateScrollToPage(page - 1) } },
                        Modifier.align(Alignment.CenterStart), enabled = settled && page > 0) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Figurinha anterior")
                    }
                    IconButton({ scope.launch { pager.animateScrollToPage(page + 1) } },
                        Modifier.align(Alignment.CenterEnd), enabled = settled && page < items.lastIndex) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Próxima figurinha")
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                val stacked = maxWidth.value / LocalDensity.current.fontScale < 248f
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (sticker.edit.emojis.isNotEmpty()) {
                        Text(sticker.edit.emojis.joinToString("  "), style = type.titleLarge, textAlign = TextAlign.Center)
                    }
                    if (pack.animated || hasSound) {
                        PreviewActions(stacked) { button ->
                            if (pack.animated) TextButton({ animate = !animate }, button.heightIn(min = 48.dp)
                                .semantics { stateDescription = if (animate) "Animação ativa" else "Animação parada" },
                                contentPadding = PaddingValues(8.dp)) {
                                Icon(if (animate) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, null)
                                Spacer(Modifier.width(6.dp))
                                Text(if (animate) "Parar" else "Animar")
                            }
                            if (hasSound) key(sticker.id, sticker.revision) { StickerSound(sticker, active, button) }
                        }
                    }
                    PreviewActions(stacked) { button ->
                        Button({ dismiss(); onEdit(sticker) }, button.heightIn(min = 52.dp), enabled = settled,
                            contentPadding = PaddingValues(8.dp)) {
                            Icon(Icons.Rounded.Edit, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Editar")
                        }
                        FilledTonalButton({ dismiss(); onCopy(sticker) }, button.heightIn(min = 52.dp), enabled = settled,
                            contentPadding = PaddingValues(8.dp)) { Text("Copiar para…", textAlign = TextAlign.Center) }
                    }
                    if (sticker.edit.description.isNotBlank()) Text(sticker.edit.description,
                        style = type.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            }
        }
    }
    if (deleting) {
        val message = if (cover && many) "A primeira figurinha restante será a nova capa de “${pack.name}”."
            else "A figurinha será excluída de “${pack.name}”."
        ConfirmPackDeletion("Excluir figurinha?", message, dismiss = { deleting = false }) {
            val remaining = items.filterNot { it.id == sticker.id }
            deleting = false
            dismiss()
            onUpdate(pack.copy(stickers = remaining, coverId = if (cover) remaining.firstOrNull()?.id else pack.coverId))
        }
    }
}

@Composable
private fun PreviewActions(stacked: Boolean, content: @Composable (Modifier) -> Unit) {
    if (stacked) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        content(Modifier.fillMaxWidth())
    } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        content(Modifier.weight(1f))
    }
}

// Decode one frame per thumbnail. Only the open preview owns a running animation.
// O WebP é quadrado mesmo quando a foto não é. Arredonde a foto, não o espaço transparente.
private fun Bitmap.libraryPhoto(): Bitmap {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    var left = width
    var top = height
    var right = 0
    var bottom = 0
    var opaque = 0
    for (y in 0 until height) for (x in 0 until width) {
        val alpha = pixels[y * width + x] ushr 24
        if (alpha == 0) continue
        left = minOf(left, x)
        top = minOf(top, y)
        right = maxOf(right, x + 1)
        bottom = maxOf(bottom, y + 1)
        if (alpha >= 240) opaque++
    }
    val w = right - left
    val h = bottom - top
    // Preserve recortes, desenhos e transparências em vez de mascarar as pontas.
    if (minOf(w, h) < 8 || opaque < w * h * .96f) return this
    val radius = minOf(w, h) * .18f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = BitmapShader(this@libraryPhoto, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    val result = createBitmap(w, h)
    Canvas(result).apply {
        translate(-left.toFloat(), -top.toFloat())
        drawRoundRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), radius, radius, paint)
    }
    return result
}

@Composable
internal fun StickerPicture(sticker: Sticker, modifier: Modifier, full: Boolean = false,
    playing: Boolean = false, thumbnail: Boolean = false) {
    val context = LocalContext.current
    val resources = LocalResources.current
    key(sticker.revision, full, thumbnail) {
        val picture by produceState<Result<Drawable>?>(null) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val source = ImageDecoder.createSource(File(assetsFor(context, sticker), "sticker.webp"))
                    if (full) ImageDecoder.decodeDrawable(source) else {
                        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                            decoder.setTargetSampleSize(2)
                            if (thumbnail) decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        }
                        (if (thumbnail) bitmap.libraryPhoto() else bitmap).toDrawable(resources)
                    }
                }
            }
        }
        Box(modifier, contentAlignment = Alignment.Center) {
            when (val image = picture?.getOrNull()) {
                is BitmapDrawable -> Image(image.bitmap.asImageBitmap(), null, Modifier.fillMaxSize())
                is AnimatedImageDrawable -> {
                    AndroidView(factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
                        modifier = Modifier.fillMaxSize(), onReset = null, onRelease = { it.setImageDrawable(null) },
                        update = { if (it.drawable !== image) it.setImageDrawable(image) })
                    if (playing) LifecycleResumeEffect(image) {
                        image.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                        image.start()
                        onPauseOrDispose { image.stop() }
                    }
                }
                else -> if (picture != null) Icon(Icons.Rounded.BrokenImage, "Prévia indisponível",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun StickerSound(sticker: Sticker, active: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    var playing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(active) { if (!active) playing = false }
    if (active && playing) LaunchedEffect(sticker.revision) {
        val audio = context.getSystemService(AudioManager::class.java)
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes).setOnAudioFocusChangeListener { if (it < 0) playing = false }.build()
        val player = MediaPlayer()
        try {
            check(audio?.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            player.setAudioAttributes(attributes)
            player.setOnCompletionListener { playing = false }
            player.setOnErrorListener { _, _, _ -> failed = true; playing = false; true }
            player.setOnPreparedListener {
                if (playing) try { it.start() } catch (_: IllegalStateException) { failed = true; playing = false }
            }
            withContext(Dispatchers.IO) { player.setDataSource(File(assetsFor(context, sticker), "sound.opus").path) }
            player.prepareAsync()
            awaitCancellation()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
            playing = false
        } finally {
            player.release()
            audio?.abandonAudioFocusRequest(focus)
        }
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton({ failed = false; playing = !playing }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
            enabled = active, contentPadding = PaddingValues(8.dp),
            colors = ButtonDefaults.textButtonColors(
                containerColor = if (playing) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                contentColor = if (playing) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary
            )) {
            Icon(if (playing) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp, null)
            Spacer(Modifier.width(6.dp))
            Text(if (playing) "Parar som" else "Ouvir som", textAlign = TextAlign.Center)
        }
        if (failed) Text("Falha ao tocar o som", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
    }
}