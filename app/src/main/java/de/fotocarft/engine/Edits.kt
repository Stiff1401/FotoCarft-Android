package de.fotocarft.engine

import org.json.JSONArray
import org.json.JSONObject

/** Everything the app can change about a photo; rust/src/edits.rs reads it. */
data class Edits(
    val geometry: Geometry = Geometry(),
    val values: Map<Control, Float> = emptyMap(),
    val curves: Map<Channel, List<CurvePoint>> = emptyMap(),
) {
    operator fun get(control: Control) = values[control] ?: control.neutral

    /** A control at its neutral value is left out, so that equal edits compare equal. */
    fun with(control: Control, value: Float) =
        copy(values = if (value == control.neutral) values - control else values + (control to value))

    fun curve(channel: Channel) = curves[channel] ?: NEUTRAL_CURVE

    fun with(channel: Channel, points: List<CurvePoint>) =
        copy(curves = if (points == NEUTRAL_CURVE) curves - channel else curves + (channel to points))

    fun without(controls: Collection<Control>) = copy(values = values - controls.toSet())

    fun toJson(): String {
        val json = JSONObject().put("geometry", geometry.toJson())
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
        return json.toString()
    }

    companion object {
        val NEUTRAL_CURVE = listOf(CurvePoint(0f, 0f), CurvePoint(255f, 255f))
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
