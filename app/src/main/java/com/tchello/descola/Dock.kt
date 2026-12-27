package com.tchello.descola

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke as Outline
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class DockTab(val title: String, val durationMs: Int) {
    CREATE("Criar", 560), COLLECTION("Pacotes", 590), SETTINGS("Ajustes", 470)
}

// A página move o disco. Este relógio pertence só ao desenho do destino.
private class Arrival(private val scope: CoroutineScope) {
    private var playing by mutableStateOf<DockTab?>(null)
    private var clock by mutableStateOf(Animatable(0f))
    private var job: Job? = null
    private var explicit: DockTab? = null

    fun phase(tab: DockTab) = if (playing == tab) clock.value else 0f

    fun interrupt() {
        explicit = null
        job?.cancel()
        playing = null
    }

    fun tap(tab: DockTab, navigating: Boolean) {
        explicit = if (navigating) tab else null
        play(tab, restart = true)
    }

    fun settled(tab: DockTab, changed: Boolean) {
        if (tab != explicit && changed) play(tab)
        else if (tab != explicit && explicit != null) interrupt()
        explicit = null
    }

    private fun play(tab: DockTab, restart: Boolean = false) {
        if (!restart && playing == tab) return
        job?.cancel()
        clock = Animatable(0f)
        playing = tab
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            clock.animateTo(1f, tween(tab.durationMs, easing = LinearEasing))
            playing = null
        }
    }
}

@Composable
fun Dock(pager: PagerState, modifier: Modifier = Modifier, updateAvailable: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .5f
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val reduced = scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f
    val arrival = remember(pager) { Arrival(scope) }
    DisposableEffect(arrival, reduced) { onDispose { arrival.interrupt() } }
    val dragging = pager.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(pager, reduced) {
        if (reduced) return@LaunchedEffect
        var last = pager.settledPage
        snapshotFlow { dragging.value to pager.settledPage.takeUnless { pager.isScrollInProgress } }
            .collect { (drag, page) ->
                if (drag) arrival.interrupt()
                else if (page != null) {
                    arrival.settled(DockTab.entries[page], page != last)
                    last = page
                }
            }
    }
    var requested by remember(pager) { mutableStateOf<Int?>(null) }
    val disc = if (dark) colors.primary.copy(alpha = .28f).compositeOver(colors.surface) else colors.surfaceContainerLowest
    fun position() = (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, 2f)
    Surface(modifier.widthIn(max = 244.dp).fillMaxWidth().height(68.dp), CircleShape,
        color = if (dark) colors.surfaceContainerHigh else colors.surfaceContainer) {
        BoxWithConstraints(Modifier.padding(horizontal = 7.dp), contentAlignment = Alignment.CenterStart) {
            val slot = maxWidth / 3
            val size = minOf(51.dp, slot)
            Box(Modifier.offset { IntOffset((slot * (position() + .5f) - size / 2).roundToPx(), 0) }
                .size(size).background(disc, CircleShape))
            Row(Modifier.fillMaxWidth().selectableGroup().semantics {
                collectionInfo = CollectionInfo(1, DockTab.entries.size)
            }) {
                DockTab.entries.forEachIndexed { index, tab ->
                    val glyph = remember(tab) { DockGlyph(tab) }
                    val showDot = updateAvailable && tab == DockTab.SETTINGS
                    val interactions = remember { MutableInteractionSource() }
                    val pressed by interactions.collectIsPressedAsState()
                    val focused by interactions.collectIsFocusedAsState()
                    val pressure by animateFloatAsState(if (pressed && !reduced) .935f else 1f,
                        spring(.86f, 1050f), label = "Pressão")
                    fun weight() = (1f - abs(index - position())).coerceIn(0f, 1f)
                    Box(Modifier.weight(1f).height(54.dp)
                        .drawBehind { if (focused) drawCircle(colors.primary, 25.dp.toPx(), style = Outline(2.dp.toPx())) }
                        .semantics {
                            contentDescription = if (showDot) "Ajustes, atualização disponível" else tab.title
                            collectionItemInfo = CollectionItemInfo(0, 1, index, 1)
                        }
                        .selectable(pager.settledPage == index, interactionSource = interactions, indication = null, role = Role.Tab) {
                            if (!focused) focus.clearFocus()
                            val navigate = pager.isScrollInProgress || pager.settledPage != index
                            if (!reduced) arrival.tap(tab, navigate)
                            if (navigate && requested != index) {
                                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    requested = index
                                    try {
                                        if (reduced) pager.scrollToPage(index)
                                        else pager.animateScrollToPage(index, animationSpec = spring(.88f, 455f))
                                    } finally { if (requested == index) requested = null }
                                }
                            }
                        }, contentAlignment = Alignment.Center) {
                        Canvas(Modifier.size(25.dp).graphicsLayer {
                            val factor = (1 + weight() * .04f) * (if (reduced) 1f else pressure)
                            scaleX = factor
                            scaleY = factor
                            alpha = if (pressed && reduced) .8f else 1f
                        }) {
                            val ink = lerp(colors.primary, colors.onSurface, weight())
                            val phase = if (reduced) 0f else arrival.phase(tab)
                            scale(this.size.minDimension / 24f, pivot = Offset.Zero) {
                                glyph.draw(this, ink, phase)
                            }
                        }
                        if (showDot) {
                            Box(Modifier.offset(x = 12.dp, y = (-12).dp).size(10.dp)
                                .background(colors.surface, CircleShape).padding(1.5.dp)
                                .background(colors.primary, CircleShape))
                        }
                    }
                }
            }
        }
    }
}