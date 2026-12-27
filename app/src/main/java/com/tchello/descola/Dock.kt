package com.tchello.descola

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke as Outline
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlin.math.abs
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

private enum class Tab(val title: String, val durationMs: Int) {
    CREATE("Criar", 540), COLLECTION("Pacotes", 570), SETTINGS("Ajustes", 390)
}

@Composable
fun Dock(pager: PagerState, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .5f
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val reduced = scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f
    var active by remember(pager, reduced) { mutableStateOf<Tab?>(null) }
    val progress = remember(pager, active, reduced) { Animatable(0f) }
    LaunchedEffect(progress) {
        val tab = active ?: return@LaunchedEffect
        progress.animateTo(1f, tween(tab.durationMs, easing = LinearEasing))
        active = null
    }
    var requested by remember(pager) { mutableStateOf<Int?>(null) }
    LaunchedEffect(pager, reduced) {
        if (reduced) return@LaunchedEffect
        var last = pager.settledPage
        // Toque confirma o destino de imediato; arrasto só confirma ao assentar.
        snapshotFlow { requested ?: pager.settledPage.takeUnless { pager.isScrollInProgress } }
            .filterNotNull().distinctUntilChanged().collect { target ->
                if (last != target) active = Tab.entries[target]
                last = target
            }
    }
    val disc = if (dark) colors.primary.copy(alpha = .28f).compositeOver(colors.surface) else colors.surfaceContainerLowest
    fun position() = (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, 2f)
    Surface(modifier.widthIn(max = 244.dp).fillMaxWidth().height(68.dp), CircleShape,
        color = if (dark) colors.surfaceContainerHigh else colors.surfaceContainer) {
        BoxWithConstraints(Modifier.padding(horizontal = 7.dp), contentAlignment = Alignment.CenterStart) {
            val slot = maxWidth / 3
            val size = minOf(51.dp, slot)
            Box(Modifier.offset { IntOffset((slot * (position() + .5f) - size / 2).roundToPx(), 0) }
                .size(size).background(disc, CircleShape))
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                Tab.entries.forEachIndexed { index, tab ->
                    val interactions = remember { MutableInteractionSource() }
                    val pressed by interactions.collectIsPressedAsState()
                    val focused by interactions.collectIsFocusedAsState()
                    val pressure by animateFloatAsState(if (pressed && !reduced) .935f else 1f,
                        spring(.86f, 1050f), label = "Pressão")
                    fun weight() = (1f - abs(index - position())).coerceIn(0f, 1f)
                    Box(Modifier.weight(1f).height(54.dp)
                        .drawBehind { if (focused) drawCircle(colors.primary, 25.dp.toPx(), style = Outline(2.dp.toPx())) }
                        .semantics { contentDescription = tab.title }
                        .selectable(pager.settledPage == index, interactionSource = interactions, indication = null, role = Role.Tab) {
                            focus.clearFocus()
                            scope.launch {
                                if (!pager.isScrollInProgress && pager.settledPage == index) {
                                    if (!reduced) active = tab
                                } else if (requested != index) {
                                    requested = index
                                    try {
                                        if (reduced) pager.scrollToPage(index)
                                        else pager.animateScrollToPage(index, animationSpec = spring(.88f, 455f))
                                    } finally { if (requested == index) requested = null }
                                }
                            }
                        }, contentAlignment = Alignment.Center) {
                        Canvas(Modifier.size(25.dp).graphicsLayer {
                            val factor = (1 + weight() * .04f) * pressure
                            scaleX = factor
                            scaleY = factor
                            alpha = if (pressed && reduced) .8f else 1f
                        }) {
                            val ink = lerp(colors.primary, colors.onSurface, weight())
                            val phase = if (active == tab) progress.value else 0f
                            scale(this.size.minDimension / 24f, pivot = Offset.Zero) {
                                when (tab) {
                                    Tab.CREATE -> pencil(ink, phase)
                                    Tab.COLLECTION -> pages(ink, phase)
                                    Tab.SETTINGS -> gear(ink, phase)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun DrawScope.pencil(ink: Color, phase: Float) {
    drawLine(ink, Offset(3f, 21f), Offset(21f, 21f), 2f, StrokeCap.Round)
    // A ponta desce, escreve e volta a se erguer sobre a pauta.
    val reach = (phase * 3f).coerceAtMost(1f) - ((phase - .65f) / .35f).coerceIn(0f, 1f)
    val write = FastOutSlowInEasing.transform(((phase - .28f) / .42f).coerceIn(0f, 1f))
    translate(4.5f * write * reach, 1.6f * reach) {
        rotate(-45f - 9f * reach, Offset(4f, 17f)) {
            val body = Path().apply {
                moveTo(4f, 17f)
                lineTo(7.5f, 14.5f)
                lineTo(18.5f, 14.5f)
                lineTo(18.5f, 19.5f)
                lineTo(7.5f, 19.5f)
                close()
                addRoundRect(RoundRect(20f, 14.5f, 23.5f, 19.5f, CornerRadius(1f)))
            }
            drawPath(body, ink)
        }
    }
}

private fun DrawScope.pages(ink: Color, phase: Float) {
    val back = Path().apply {
        moveTo(3f, 7f)
        lineTo(3f, 18f)
        quadraticTo(3f, 21f, 6f, 21f)
        lineTo(17f, 21f)
    }
    drawPath(back, ink, style = Outline(2f, cap = StrokeCap.Round))
    val page = Path().apply {
        fillType = PathFillType.EvenOdd
        addRoundRect(RoundRect(6f, 2f, 22f, 18f, CornerRadius(3f)))
        repeat(3) { row ->
            val t = ((phase - row * .13f) / .74f).coerceIn(0f, 1f)
            val lift = 4f * t * (1f - t)
            val y = 5f + row * 4f
            val end = if (row == 2) 16f else 19f
            addRoundRect(RoundRect(9f + 4f * lift, y, end, y + 2f, CornerRadius(1f)))
        }
    }
    drawPath(page, ink)
}

private fun DrawScope.gear(ink: Color, phase: Float) {
    val hub = Offset(12f, 12f)
    drawCircle(ink, 5.75f, hub, style = Outline(5f))
    val turn = if (phase == 1f) 0f else 45f * phase * phase * (3f - 2f * phase)
    repeat(8) { tooth ->
        rotate(tooth * 45f + turn, hub) {
            drawRoundRect(ink, Offset(9.8f, 1.5f), Size(4.4f, 4f), CornerRadius(1.1f))
        }
    }
}
