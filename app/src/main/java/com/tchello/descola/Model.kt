package com.tchello.descola

import java.io.File
import java.util.UUID
import kotlinx.coroutines.sync.Mutex

fun newId(): String = UUID.randomUUID().toString()

data class Pack(val id: String = newId(), val name: String, val author: String,
    val animated: Boolean, val stickers: List<Sticker> = emptyList(), val coverId: String? = null,
    val version: Long = 1)

data class Sticker(val id: String, val revision: String, val edit: Edit, val favorite: Boolean = false)

data class Edit(
    val transform: Transform = Transform(), val look: Look = Look(),
    val mask: Mask = Mask(), val texts: List<Caption> = emptyList(), val ink: List<Stroke> = emptyList(),
    val motion: Motion = Motion(), val sound: Sound? = null,
    val animateLayers: Boolean = false,
    val emojis: List<String> = listOf("🙂"), val description: String = "",
    val fx: List<FilterStep> = emptyList()
)

// Keep the editable data intact even when a hint is not applicable to this source.
internal fun Edit.forSource(work: Work): Edit =
    if (mask.hints.isEmpty() || (work.sourceMs == 0 && mask.auto && !mask.perFrame)) this
    else copy(mask = mask.copy(hints = emptyList()))

internal fun Edit.visual() = if (sound == null && description.isEmpty() && emojis.isEmpty()) this
    else copy(sound = null, emojis = emptyList(), description = "")

data class Transform(val scale: Float = 1f, val dx: Float = 0f, val dy: Float = 0f,
    val rotation: Float = 0f, val flipX: Boolean = false, val flipY: Boolean = false,
    val crop: String = "none")

data class Look(val brightness: Float = 0f, val contrast: Float = 1f, val saturation: Float = 1f,
    val warmth: Float = 0f, val outline: Float = 8f, val outlineColor: Int = -1,
    val shadow: Float = 0f, val background: Int = 0)

data class Mask(val auto: Boolean = false, val perFrame: Boolean = false, val inverted: Boolean = false, val softness: Float = 0f,
    val threshold: Float = 0.5f, val strokes: List<Stroke> = emptyList(), val detailed: Boolean = false,
    val continuous: Boolean = false, val hints: List<AlphaHint> = emptyList()) {
    val isContinuous get() = auto && perFrame && continuous
}

const val MAX_HINTS = 48

data class AlphaHint(val x: Float, val y: Float, val keep: Boolean)

data class Stroke(val points: List<Pt>, val size: Float, val color: Int = -1, val erase: Boolean = false,
    val hardness: Float = 1f, val lasso: Boolean = false)
data class Pt(val x: Float, val y: Float)

data class Caption(val text: String, val x: Float = 256f, val y: Float = 384f, val size: Float = 56f,
    val color: Int = -1, val edge: Int = 0xff16151a.toInt(), val edgeWidth: Float = 5f,
    val rotation: Float = 0f, val font: String = "sans-serif", val bold: Boolean = true,
    val italic: Boolean = false, val fill: Int = 0)

data class Motion(val effect: String = "none", val startMs: Int = 0, val durationMs: Int = 1800,
    val speed: Float = 1f, val reverse: Boolean = false, val bounce: Boolean = false,
    val fps: Int = 24, val intensity: Float = 1f)

data class Sound(val file: String, val startMs: Int = 0, val durationMs: Int = 2500,
    val volume: Float = 1f, val fadeIn: Boolean = false, val fadeOut: Boolean = false)

data class Work(val dir: File, val animated: Boolean, val sourceMs: Int, val initial: Edit, val recovered: Boolean = false) {
    @Transient internal val renderGate = Mutex()
    @Transient internal var origin: String? = null
    @Transient @Volatile internal var prepared: PreviewBuffer? = null
    val source get() = File(dir, "source")
    val maskFile get() = File(dir, "mask.png")
}
