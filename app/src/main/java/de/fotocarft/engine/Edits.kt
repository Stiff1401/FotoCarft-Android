package de.fotocarft.engine

import org.json.JSONArray
import org.json.JSONObject

/**
 * What the app shows of a photo; rust/src/edits.rs reads it. [revision] names a state of the layers
 * that the engine keeps; the crop and the looks are applied to it each time it is drawn.
 */
data class Edits(
    val geometry: Geometry = Geometry(),
    val revision: Int = 0,
    /** The chosen layer; the light and colour controls change its look. */
    val layer: Long = 0,
    /** By layer; a layer without a look is left out. */
    val looks: Map<Long, Look> = emptyMap(),
) {
    val look get() = looks[layer] ?: Look()

    fun with(look: Look, layer: Long = this.layer) = copy(looks = if (look == Look()) looks - layer else looks + (layer to look))

    operator fun get(control: Control) = look[control]
    fun with(control: Control, value: Float) = with(look.with(control, value))
    fun curve(channel: Channel) = look.curve(channel)
    fun with(channel: Channel, points: List<CurvePoint>) = with(look.with(channel, points))

    /** After a step that made the crop part of the layers. */
    fun after(done: Applied): Edits {
        var next = copy(geometry = Geometry(), revision = done.revision, layer = done.layer, looks = looks - done.baked.toSet())
        for ((from, to) in done.copied) looks[from]?.let { next = next.with(it, to) }
        return next
    }

    /** With [pending], a step shown without taking it. */
    fun toJson(pending: Action? = null): String = JSONObject()
        .put("geometry", geometry.toJson())
        .put("revision", revision)
        .put("looks", JSONObject().apply { looks.forEach { (id, look) -> put(id.toString(), look.toJson()) } })
        .apply { pending?.let { put("pending", it.toJson(layer)) } }
        .toString()

    companion object {
        val NEUTRAL_CURVE = listOf(CurvePoint(0f, 0f), CurvePoint(255f, 255f))
    }
}

/** Light, colour and detail of one layer. */
data class Look(
    val values: Map<Control, Float> = emptyMap(),
    val curves: Map<Channel, List<CurvePoint>> = emptyMap(),
) {
    operator fun get(control: Control) = values[control] ?: control.neutral

    /** A control at its neutral value is left out, so that equal looks compare equal. */
    fun with(control: Control, value: Float) =
        copy(values = if (value == control.neutral) values - control else values + (control to value))

    fun curve(channel: Channel) = curves[channel] ?: Edits.NEUTRAL_CURVE

    fun with(channel: Channel, points: List<CurvePoint>) =
        copy(curves = if (points == Edits.NEUTRAL_CURVE) curves - channel else curves + (channel to points))

    fun without(controls: Collection<Control>) = copy(values = values - controls.toSet())

    fun toJson(): JSONObject {
        val json = JSONObject()
        for ((control, value) in values) {
            val target = control.group?.let { json.optJSONObject(it) ?: JSONObject().also { o -> json.put(it, o) } } ?: json
            target.put(control.key, value.toDouble())
        }
        if (curves.isNotEmpty()) {
            json.put("curves", JSONObject().apply {
                for ((channel, points) in curves) {
                    put(channel.key, JSONArray(points.map { JSONArray(listOf(it.input.toDouble(), it.output.toDouble())) }))
                }
            })
        }
        return json
    }
}

data class CurvePoint(val input: Float, val output: Float)

enum class Channel(val key: String) { ALL("all"), RED("red"), GREEN("green"), BLUE("blue") }

/** One slider: where rust/src/edits.rs keeps its value, and its range in the engine. */
enum class Control(val group: String?, val key: String, val min: Float, val max: Float, val neutral: Float = 0f, val step: Float = 1f) {
    EXPOSURE("develop", "exposure", -5f, 5f, step = 0.05f),
    BRIGHTNESS(null, "brightness", -150f, 150f),
    CONTRAST(null, "contrast", -50f, 100f),
    HIGHLIGHTS("develop", "highlights", -100f, 100f),
    SHADOWS("develop", "shadows", -100f, 100f),
    WHITES("develop", "whites", -100f, 100f),
    BLACKS("develop", "blacks", -100f, 100f),

    TEMPERATURE("develop", "temperature", -100f, 100f),
    TINT("develop", "tint", -100f, 100f),
    VIBRANCE("develop", "vibrance", -100f, 100f),
    SATURATION("develop", "saturation", -100f, 100f),

    // The two points stay clear of each other: the engine needs black below white.
    LEVELS_BLACK("levels", "inBlack", 0f, 120f),
    LEVELS_GAMMA("levels", "gamma", 0.2f, 3f, neutral = 1f, step = 0.01f),
    LEVELS_WHITE("levels", "inWhite", 135f, 255f, neutral = 255f),

    TEXTURE("develop", "texture", -100f, 100f),
    CLARITY("develop", "clarity", -100f, 100f),
    DEHAZE("develop", "dehaze", -100f, 100f),
    SHARPEN("develop", "sharpenAmount", 0f, 150f),
    SHARPEN_RADIUS("develop", "sharpenRadius", 0.5f, 3f, neutral = 1f, step = 0.1f),
    NOISE("develop", "noiseLuminance", 0f, 100f),
    COLOR_NOISE("develop", "noiseColor", 0f, 100f),
}
