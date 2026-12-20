package io.github.cascodombra.sumika.reader

import android.content.Context
import io.github.cascodombra.sumika.data.ReaderMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Come si adatta la pagina allo schermo nelle modalità a pagine. */
enum class PageScale { FIT_SCREEN, FIT_WIDTH, FIT_HEIGHT, ORIGINAL, SMART }

enum class ReaderBackground { BLACK, GREY, WHITE, AUTO }

enum class ReaderOrientation { FREE, PORTRAIT, LANDSCAPE }

enum class HoldScrollSpeed { SLOW, NORMAL, FAST }

/**
 * Tutte le opzioni del lettore. Modalità, orientamento e sfondo si possono scegliere anche per una
 * serie sola.
 */
@Serializable
data class ReaderSettings(
    val defaultMode: ReaderMode = ReaderMode.LONG_STRIP,
    val scale: PageScale = PageScale.FIT_SCREEN,
    val background: ReaderBackground = ReaderBackground.BLACK,
    val orientation: ReaderOrientation = ReaderOrientation.FREE,
    /** Spazio tra le pagine nella striscia continua, in dp. */
    val stripGap: Int = 0,
    /** Margine ai lati della striscia, in percentuale della larghezza (0–25). */
    val stripSidePadding: Int = 0,
    val holdToScroll: Boolean = true,
    val holdScrollSpeed: HoldScrollSpeed = HoldScrollSpeed.NORMAL,
    val keepScreenOn: Boolean = true,
    val fullscreen: Boolean = true,
    val showPageNumber: Boolean = true,
    val tapZones: Boolean = true,
    val invertTapZones: Boolean = false,
    val volumeKeys: Boolean = false,
    val invertVolumeKeys: Boolean = false,
    val animatePageTurns: Boolean = true,
    val cropBorders: Boolean = false,
    val grayscale: Boolean = false,
    val invertColors: Boolean = false,
    /** Oscuramento sopra le pagine, 0–80 %. */
    val dim: Int = 0,
    /** Velocità dello scorrimento automatico nella striscia, in dp al secondo (20–400). */
    val autoScrollSpeed: Int = 80,
    /** Secondi per pagina del cambio pagina automatico (2–60). */
    val autoPageSeconds: Int = 8,
)

/** Resolves a per-title orientation string (from DB/backup), falling back to the global setting. */
fun resolveReaderOrientation(seriesValue: String?, global: ReaderOrientation): ReaderOrientation =
    seriesValue?.let { v -> ReaderOrientation.entries.firstOrNull { it.name == v } } ?: global

/** Resolves a per-title background string (from DB/backup), falling back to the global setting. */
fun resolveReaderBackground(seriesValue: String?, global: ReaderBackground): ReaderBackground =
    seriesValue?.let { v -> ReaderBackground.entries.firstOrNull { it.name == v } } ?: global

/** Speed of hold-to-scroll in dp per second. */
fun holdScrollSpeedDp(speed: HoldScrollSpeed): Int = when (speed) {
    HoldScrollSpeed.SLOW -> 180
    HoldScrollSpeed.NORMAL -> 320
    HoldScrollSpeed.FAST -> 520
}

/** Scroll direction for hold-to-scroll: -1 up (upper third), +1 down (lower third), 0 none. */
fun holdScrollDirection(y: Float, height: Int): Int {
    if (height <= 0 || y < 0f || y > height.toFloat()) return 0
    val fraction = y / height
    return when {
        fraction < 1f / 3f -> -1
        fraction > 2f / 3f -> 1
        else -> 0
    }
}

/** Archivio delle opzioni: un oggetto JSON nelle preferenze, letto una volta e poi tenuto in memoria. */
object ReaderPrefs {
    private const val FILE = "sumika_prefs"
    private const val KEY = "reader_settings"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val state = MutableStateFlow(ReaderSettings())
    private var loaded = false

    fun flow(context: Context): StateFlow<ReaderSettings> {
        load(context)
        return state.asStateFlow()
    }

    fun get(context: Context): ReaderSettings {
        load(context)
        return state.value
    }

    fun update(context: Context, change: (ReaderSettings) -> ReaderSettings) {
        load(context)
        val next = change(state.value)
        state.value = next
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, json.encodeToString(ReaderSettings.serializer(), next)).apply()
    }

    @Synchronized
    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY, null)
        var settings = raw?.let { runCatching { json.decodeFromString(ReaderSettings.serializer(), it) }.getOrNull() } ?: ReaderSettings()
        // Prima le opzioni avevano solo la modalità predefinita, salvata a parte.
        if (raw == null) {
            prefs.getString("reader_mode", null)?.let { m -> ReaderMode.entries.firstOrNull { it.name == m } }?.let {
                settings = settings.copy(defaultMode = it)
            }
        }
        state.value = settings
    }
}
