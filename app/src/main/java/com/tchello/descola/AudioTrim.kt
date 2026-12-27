package com.tchello.descola

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal fun clipTime(ms: Int): String {
    val seconds = (ms / 1000 % 60).toString().padStart(2, '0')
    val cents = (ms / 10 % 100).toString().padStart(2, '0')
    return "${ms / 60000}:$seconds,$cents"
}

private enum class Adjustment { Trim, Window, Volume }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AudioTrim(
    window: AudioWindow, sound: Sound, playhead: Int?, movingTo: Int?, begin: () -> Boolean,
    move: (Int) -> Unit, update: (Sound) -> Unit
) {
    // Keep gesture feedback local so one drag corresponds to one editor undo step.
    var draft by remember(window, sound) { mutableStateOf(sound) }
    var dragging by remember(window, sound) { mutableStateOf<Adjustment?>(null) }
    fun enabled(control: Adjustment? = null) = movingTo == null && (dragging == null || dragging == control)
    fun editing(control: Adjustment): Boolean {
        if (dragging == null && begin()) dragging = control
        return dragging == control
    }
    fun finish(control: Adjustment, commit: () -> Unit) {
        if (dragging == control) {
            dragging = null
            commit()
        }
    }
    val lo = (draft.startMs - window.offsetMs).coerceIn(0, window.lengthMs - AUDIO_MIN_MS)
    val hi = (lo + draft.durationMs).coerceIn(lo + AUDIO_MIN_MS, window.lengthMs)
    val colors = MaterialTheme.colorScheme
    val from = clipTime(window.offsetMs + lo)
    val to = clipTime(window.offsetMs + hi)
    val timeStyle = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(from, style = timeStyle, color = colors.onSurfaceVariant)
        Text(to, style = timeStyle, color = colors.onSurfaceVariant)
    }
    Box(Modifier.fillMaxWidth().height(72.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(horizontal = 2.dp, vertical = 6.dp)) {
            val corner = CornerRadius(12.dp.toPx())
            drawRoundRect(colors.surfaceContainerHigh, cornerRadius = corner)
            val scale = size.width / window.lengthMs
            val left = lo * scale
            val right = hi * scale
            drawRoundRect(colors.primaryContainer, Offset(left, 0f), Size(right - left, size.height), corner)
            val bars = (size.width / 4.dp.toPx()).toInt().coerceIn(1, window.peaks.size)
            for (i in 0 until bars) {
                var peak = 0f
                for (j in i * window.peaks.size / bars until (i + 1) * window.peaks.size / bars) {
                    peak = maxOf(peak, window.peaks[j])
                }
                val x = (i + .5f) * size.width / bars
                val active = x in left..right
                val index = ((x / scale - lo) * PER_MS).toInt()
                val gain = if (active) draft.gainAt(index, (hi - lo) * PER_MS) else 1f
                val h = center.y * .86f * sqrt((peak * gain).coerceIn(0f, 1f))
                drawLine(if (active) colors.onPrimaryContainer else colors.outline,
                    Offset(x, center.y - h), Offset(x, center.y + h), 2.5.dp.toPx(), StrokeCap.Round)
            }
            if (playhead != null) {
                val x = ((lo + playhead) * scale).coerceIn(left, right)
                drawLine(colors.primaryContainer, Offset(x, 0f), Offset(x, size.height), 6.dp.toPx())
                drawLine(colors.onPrimaryContainer, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
                drawCircle(colors.onPrimaryContainer, 4.dp.toPx(), Offset(x, 0f))
            }
        }
        RangeSlider(
            value = lo.toFloat()..hi.toFloat(), valueRange = 0f..window.lengthMs.toFloat(),
            enabled = enabled(Adjustment.Trim),
            onValueChange = { range ->
                if (editing(Adjustment.Trim)) {
                    val start = range.start.roundToInt().coerceIn(0, hi - AUDIO_MIN_MS)
                    val end = range.endInclusive.roundToInt().coerceIn(start + AUDIO_MIN_MS, window.lengthMs)
                    draft = draft.copy(startMs = window.offsetMs + start, durationMs = end - start)
                }
            },
            onValueChangeFinished = { finish(Adjustment.Trim) { update(draft) } },
            colors = SliderDefaults.colors(activeTrackColor = Color.Transparent, inactiveTrackColor = Color.Transparent,
                disabledActiveTrackColor = Color.Transparent, disabledInactiveTrackColor = Color.Transparent,
                activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent),
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = "Cortar som"
                stateDescription = "De $from até $to"
            }
        )
    }
    if (window.totalMs > AUDIO_LIMIT_MS) {
        val max = window.totalMs - AUDIO_LIMIT_MS
        var shift by remember(window) { mutableIntStateOf(window.offsetMs) }
        val offset = movingTo ?: shift
        val position = "${clipTime(offset)} – ${clipTime(offset + AUDIO_LIMIT_MS)}"
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Trecho", style = MaterialTheme.typography.labelLarge)
            Text(position, style = timeStyle, color = colors.onSurfaceVariant)
        }
        Slider(offset.toFloat(), {
            if (editing(Adjustment.Window)) shift = it.roundToInt().coerceIn(0, max)
        }, enabled = enabled(Adjustment.Window), valueRange = 0f..max.toFloat(),
            onValueChangeFinished = { finish(Adjustment.Window) { move(shift); shift = window.offsetMs } },
            modifier = Modifier.semantics { contentDescription = "Mover trecho"; stateDescription = position })
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val percent = "${(draft.volume * 100).roundToInt()}%"
        Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = colors.onSurfaceVariant)
        Slider(draft.volume, { if (editing(Adjustment.Volume)) draft = draft.copy(volume = it) },
            enabled = enabled(Adjustment.Volume), valueRange = 0f..2f,
            onValueChangeFinished = { finish(Adjustment.Volume) { update(draft) } },
            modifier = Modifier.weight(1f).semantics { contentDescription = "Volume"; stateDescription = percent })
        Text(percent, Modifier.width(52.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)), textAlign = TextAlign.End,
            style = timeStyle, color = colors.primary, fontWeight = FontWeight.Bold)
    }
    // Unlike the editor's Option, these must be disabled during a seek or an adjustment.
    val chipColors = FilterChipDefaults.filterChipColors(containerColor = colors.surfaceContainerHigh,
        labelColor = colors.onSurfaceVariant, selectedContainerColor = colors.primary, selectedLabelColor = colors.onPrimary)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(draft.fadeIn, { if (begin()) update(draft.copy(fadeIn = !draft.fadeIn)) },
            { Text("Entrada suave") }, enabled = enabled(), colors = chipColors, border = null,
            shape = if (draft.fadeIn) CircleShape else RoundedCornerShape(12.dp))
        FilterChip(draft.fadeOut, { if (begin()) update(draft.copy(fadeOut = !draft.fadeOut)) },
            { Text("Saída suave") }, enabled = enabled(), colors = chipColors, border = null,
            shape = if (draft.fadeOut) CircleShape else RoundedCornerShape(12.dp))
    }
}
