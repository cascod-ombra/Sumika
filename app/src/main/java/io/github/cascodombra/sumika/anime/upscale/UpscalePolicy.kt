package io.github.cascodombra.sumika.anime.upscale

/** How much work goes into redrawing a video sharper. The order matters: each level is heavier than the one before. */
enum class UpscaleLevel(val key: String, val asset: String?) {
    OFF("off", null),
    LIGHT("light", "upscaler/light.glsl"),
    HIGH("high", "upscaler/high.glsl"),
    ;

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: OFF
    }
}

/** Why the level in use is lower than the one chosen. */
enum class UpscaleLimit { NONE, NOT_NEEDED, HDR, UNSUPPORTED, BATTERY_SAVER, HEAT, TOO_SLOW, SMALL_WINDOW }

data class UpscaleConditions(
    val choice: UpscaleLevel,
    val videoWidth: Int,
    val videoHeight: Int,
    /** Size of the picture on screen, black bars left out. */
    val screenWidth: Int,
    val screenHeight: Int,
    val hdr: Boolean = false,
    val supported: Boolean = true,
    val pictureInPicture: Boolean = false,
    val batterySaver: Boolean = false,
    /** PowerManager.THERMAL_STATUS_*: 2 = moderate, 3 = severe. */
    val thermal: Int = 0,
    /** Highest level this phone was seen to keep up with. */
    val ceiling: UpscaleLevel = UpscaleLevel.HIGH,
)

/**
 * [attached]: frames pass through the GPU stage at all. It only changes with what lasts (the choice, the video,
 * the window), as it moves the decoder to another surface. What comes and goes only changes [level]: with
 * [UpscaleLevel.OFF] the stage copies the frame and nothing else.
 */
data class UpscaleDecision(val attached: Boolean, val level: UpscaleLevel, val limit: UpscaleLimit)

/** A picture enlarged less than this has nothing to gain. */
const val MIN_ENLARGEMENT = 1.2f

fun decideUpscale(c: UpscaleConditions): UpscaleDecision {
    fun out(limit: UpscaleLimit) = UpscaleDecision(false, UpscaleLevel.OFF, limit)
    if (c.choice == UpscaleLevel.OFF) return out(UpscaleLimit.NONE)
    if (!c.supported) return out(UpscaleLimit.UNSUPPORTED)
    // Size not known yet: wait, so a video that needs nothing never touches the GPU stage.
    if (c.videoWidth <= 0 || c.videoHeight <= 0) return out(UpscaleLimit.NONE)
    if (c.hdr) return out(UpscaleLimit.HDR)
    // It may last for hours: nothing extra running. Said here as the window's size arrives a little later.
    if (c.pictureInPicture) return out(UpscaleLimit.SMALL_WINDOW)
    if (c.screenWidth <= 0 || c.screenHeight <= 0) return out(UpscaleLimit.NONE)
    val enlargement = minOf(c.screenWidth.toFloat() / c.videoWidth, c.screenHeight.toFloat() / c.videoHeight)
    if (enlargement < MIN_ENLARGEMENT) return out(UpscaleLimit.NOT_NEEDED)
    if (c.batterySaver) return UpscaleDecision(true, UpscaleLevel.OFF, UpscaleLimit.BATTERY_SAVER)
    val cool = when {
        c.thermal >= 3 -> UpscaleLevel.OFF
        c.thermal == 2 -> UpscaleLevel.LIGHT
        else -> UpscaleLevel.HIGH
    }
    val level = minOf(c.choice, cool, c.ceiling)
    val limit = when {
        level == c.choice -> UpscaleLimit.NONE
        level == c.ceiling -> UpscaleLimit.TOO_SLOW
        else -> UpscaleLimit.HEAT
    }
    return UpscaleDecision(true, level, limit)
}

/**
 * Remembers what was too much for this phone, so it is not tried again when the video goes back to the same size or
 * speed. [load] is the work asked: pixels per frame times the speed.
 */
class Endurance {
    private val failedAt = FloatArray(UpscaleLevel.entries.size) { Float.POSITIVE_INFINITY }
    var load = 0f

    /** The highest level not known to be too much for the current load. */
    val ceiling: UpscaleLevel
        get() = UpscaleLevel.entries.takeWhile { it == UpscaleLevel.OFF || load < failedAt[it.ordinal] }.last()

    fun failed(level: UpscaleLevel) {
        failedAt[level.ordinal] = minOf(failedAt[level.ordinal], load)
    }

    /** Does not work here at all, whatever the load. */
    fun never(level: UpscaleLevel) { failedAt[level.ordinal] = 0f }

    fun forget() = failedAt.fill(Float.POSITIVE_INFINITY)
}

/**
 * Tells when too many frames are missing from the screen or late: two windows in a row, so one hiccup changes nothing.
 * It compares what the player asked for with what was drawn, as Android drops the frames in between silently.
 */
class LoadMeter(private val window: Int = 48, private val tolerance: Float = 0.1f, private val warmUp: Int = 24) {
    private var skip = warmUp
    private var asked = 0
    private var drawn = 0
    private var late = 0
    private var badWindows = 0

    /** Starts over: after a change of level, a seek or a pause the first frames say nothing. */
    fun reset() {
        skip = warmUp
        badWindows = 0
        clear()
    }

    private fun clear() {
        asked = 0
        drawn = 0
        late = 0
    }

    /** One frame drawn; the player asked for [asked] since the last one (0 when it is ahead). True: too much. */
    fun frame(asked: Int, late: Boolean): Boolean {
        if (skip > 0) { skip--; return false }
        this.asked += asked
        drawn++
        if (late) this.late++
        val all = maxOf(this.asked, drawn)
        if (all < window) return false
        badWindows = if (all - drawn + this.late > all * tolerance) badWindows + 1 else 0
        clear()
        if (badWindows < 2) return false
        reset()
        return true
    }
}
