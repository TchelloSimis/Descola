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
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke as Outline
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Tchello Icons 0.2.2 · common.descola: descola_create, descola_library_books (Dobra), descola_settings.
internal enum class DockTab(val title: String) {
    CREATE("Criar"), COLLECTION("Pacotes"), SETTINGS("Ajustes");

    val durationMs get() = FamilyGlyph.durationMs(ordinal)
}

// A página move o disco. Este relógio pertence só ao desenho do destino.
internal class DockArrival(private val scope: CoroutineScope) {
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
        play(tab)
    }

    fun settled(tab: DockTab, swipe: Boolean = false) {
        if (explicit != null && explicit != tab) interrupt()
        if (swipe) play(tab)
        explicit = null
    }

    private fun play(tab: DockTab) {
        if (playing == tab) return
        job?.cancel()
        clock = Animatable(0f)
        playing = tab
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            clock.animateTo(1f, tween(tab.durationMs, easing = LinearEasing))
            playing = null
        }
    }
}

// A seleção e a visita a Ajustes só mudam depois de confirmar a página.
internal class DockNavigation(scope: CoroutineScope, initial: DockTab) {
    val arrival = DockArrival(scope)
    var confirmed by mutableStateOf(initial)
        private set
    var gesture by mutableStateOf<DragInteraction?>(null)
        private set

    fun programmatic() {
        gesture = null
        arrival.interrupt()
    }

    fun drag(event: DragInteraction) {
        when (event) {
            is DragInteraction.Start -> arrival.interrupt()
            is DragInteraction.Stop -> if (gesture !== event.start) return
            is DragInteraction.Cancel -> if (gesture !== event.start) return
            else -> return
        }
        gesture = event
    }

    fun settle(tab: DockTab, reduced: Boolean) {
        val event = gesture
        if (event is DragInteraction.Start || (event is DragInteraction.Cancel && tab != confirmed)) return
        arrival.settled(tab, swipe = !reduced && event is DragInteraction.Stop && tab != confirmed)
        confirmed = tab
        gesture = null
    }
}

@Composable
internal fun rememberDockNavigation(pager: PagerState, onSettings: () -> Unit): DockNavigation {
    val scope = rememberCoroutineScope()
    val nav = remember(pager) { DockNavigation(scope, DockTab.entries[pager.settledPage]) }
    val visit by rememberUpdatedState(onSettings)
    val reduced = scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f
    val silent by rememberUpdatedState(reduced)
    DisposableEffect(nav, reduced) { onDispose { nav.arrival.interrupt() } }
    LaunchedEffect(pager, nav) {
        launch(start = CoroutineStart.UNDISPATCHED) {
            pager.interactionSource.interactions.collect { if (it is DragInteraction) nav.drag(it) }
        }
        snapshotFlow {
            val idle = if (pager.isScrollInProgress) null else pager.settledPage to pager.currentPageOffsetFraction
            nav.gesture to idle
        }.collect { (event, idle) ->
            if (idle == null || event is DragInteraction.Start || nav.gesture !== event) return@collect
            if (event is DragInteraction.Cancel) {
                // Foundation pode iniciar um snap depois do Cancel. Não disputar com outro gesto.
                withFrameNanos { }
                if (nav.gesture !== event || pager.isScrollInProgress) return@collect
                // Uma nova mutação pode cancelar o scroll, não o observador do pager.
                launch(start = CoroutineStart.UNDISPATCHED) {
                    pager.scrollToPage(nav.confirmed.ordinal)
                }.join()
                if (nav.gesture !== event) return@collect
            }
            if (pager.isScrollInProgress || pager.currentPageOffsetFraction != 0f) return@collect
            val previous = nav.confirmed
            nav.settle(DockTab.entries[pager.settledPage], silent)
            if (previous != nav.confirmed && nav.confirmed == DockTab.SETTINGS) visit()
        }
    }
    return nav
}

@Composable
internal fun Dock(pager: PagerState, nav: DockNavigation, modifier: Modifier = Modifier, updateAvailable: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .5f
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val reduced = scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f
    val arrival = nav.arrival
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
                    val glyph = remember(tab) { FamilyGlyph(tab.ordinal) }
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
                        .selectable(nav.confirmed == tab, interactionSource = interactions, indication = null, role = Role.Tab) {
                            if (!focused) focus.clearFocus()
                            val navigate = pager.isScrollInProgress || pager.settledPage != index || pager.currentPageOffsetFraction != 0f
                            if (nav.gesture != null) nav.programmatic()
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
                            drawIntoCanvas { canvas ->
                                glyph.draw(canvas.nativeCanvas, this.size.minDimension, ink.toArgb(), phase,
                                    rtl = layoutDirection == LayoutDirection.Rtl)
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