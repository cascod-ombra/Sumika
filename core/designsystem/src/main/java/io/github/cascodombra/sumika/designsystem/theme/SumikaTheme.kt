package io.github.cascodombra.sumika.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

/**
 * Temi dell'app. [key] è il valore salvato nelle preferenze e nei backup, [base] il colore da cui
 * nasce tutta la palette, [onBase] il colore di testo e icone sopra l'accento pieno.
 */
enum class ThemeChoice(val key: String, val base: Color, val onBase: Color) {
    WHITE("white", Color.White, Color.Black),
    GREEN("green", Color(0xFF1DB954), Color.Black),
    INDIGO("indigo", Color(0xFF6366F1), Color.White),
    CYAN("cyan", Color(0xFF06B6D4), Color.Black),
    AMBER("amber", Color(0xFFF59E0B), Color.Black),
    CORAL("coral", Color(0xFFFF7A59), Color.Black),
    LAVENDER("lavender", Color(0xFFA78BFA), Color.Black),
    CRIMSON("crimson", Color(0xFFEE2A4A), Color.Black);

    companion object {
        val DEFAULT = WHITE

        /** Chiave salvata → tema; il predefinito se manca o non è valida. */
        fun fromKey(key: String?): ThemeChoice = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/** Tutti i colori che cambiano con il tema. */
data class SumikaPalette(
    val background: Color,
    val darkSurface: Color,
    val cardSurface: Color,
    val elevatedSurface: Color,
    val accent: Color,
    val onAccent: Color,
    val accentLight: Color,
    val accentDeep: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val outline: Color,
)

/** Fondo nero pieno: sugli OLED i pixel del fondo restano spenti. */
val BaseBlack = Color(0xFF000000)

/**
 * Palette da un solo colore. Le superfici prendono un filo del colore (2–5 %): restano grigie ma
 * stanno insieme all'accento. L'accento pieno va solo su elementi piccoli.
 */
fun paletteFrom(accent: Color, onAccent: Color, light: Boolean = false): SumikaPalette =
    // A white accent cannot be seen on the white theme: there it becomes ink.
    if (light && accent.red > 0.9f && accent.green > 0.9f && accent.blue > 0.9f) buildPalette(Color(0xFF111114), Color.White, true)
    else buildPalette(accent, onAccent, light)

private fun buildPalette(accent: Color, onAccent: Color, light: Boolean): SumikaPalette = if (light) SumikaPalette(
    background = Color.White,
    darkSurface = lerp(Color(0xFFF7F7F8), accent, 0.02f),
    cardSurface = lerp(Color(0xFFF0F0F2), accent, 0.03f),
    elevatedSurface = lerp(Color(0xFFE6E6EA), accent, 0.04f),
    accent = accent,
    onAccent = onAccent,
    accentLight = lerp(accent, Color.Black, 0.12f),
    accentDeep = lerp(accent, Color.Black, 0.3f),
    textPrimary = Color(0xFF111114),
    textSecondary = Color(0xFF5E5E66),
    outline = Color(0xFFD5D5DB),
) else SumikaPalette(
    background = BaseBlack,
    darkSurface = lerp(Color(0xFF0D0D0D), accent, 0.025f),
    cardSurface = lerp(Color(0xFF161616), accent, 0.035f),
    elevatedSurface = lerp(Color(0xFF242424), accent, 0.05f),
    accent = accent,
    onAccent = onAccent,
    accentLight = lerp(accent, Color.White, 0.25f),
    accentDeep = lerp(accent, Color.Black, 0.3f),
    textPrimary = Color.White,
    textSecondary = Color(0xFFB3B3B3),
    outline = Color(0xFF3E3E3E),
)

/** Testo sopra un colore qualsiasi (per esempio quello di una copertina): nero sui chiari, bianco sugli scuri. */
fun onColorFor(color: Color): Color {
    val luminance = 0.2126f * color.red + 0.7152f * color.green + 0.0722f * color.blue
    return if (luminance > 0.45f) Color.Black else Color.White
}

fun paletteOf(choice: ThemeChoice, light: Boolean = false): SumikaPalette = paletteFrom(choice.base, choice.onBase, light)

/**
 * Colore di una copertina reso usabile come accento sul nero. [rgb] è il colore scelto dalla
 * copertina (meglio uno vivace che il dominante). Restituisce null se la copertina è quasi grigia:
 * un accento grigio sembrerebbe un errore, meglio l'accento dell'app.
 */
fun tuneCoverColor(rgb: Int): Color? {
    val r = (rgb shr 16 and 0xFF) / 255f
    val g = (rgb shr 8 and 0xFF) / 255f
    val b = (rgb and 0xFF) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val l = (max + min) / 2f
    val d = max - min
    if (d < 0.08f) return null
    val s = d / (1f - kotlin.math.abs(2f * l - 1f))
    if (s < 0.18f) return null
    val h = when (max) {
        r -> 60f * (((g - b) / d) % 6f)
        g -> 60f * ((b - r) / d + 2f)
        else -> 60f * ((r - g) / d + 4f)
    }.let { if (it < 0f) it + 360f else it }
    // Abbastanza saturo da sembrare voluto, abbastanza chiaro da leggersi sul nero.
    return Color.hsl(h, s.coerceIn(0.45f, 0.85f), l.coerceIn(0.5f, 0.66f))
}

/**
 * Tema attivo come stato Compose: chi legge i colori dentro una composable viene ridisegnato quando
 * il tema cambia, senza riavviare l'activity.
 */
object ThemeState {
    var choice by mutableStateOf(ThemeChoice.DEFAULT)

    /** Pagina della serie e card "Continua a leggere" prendono il colore dalla copertina. */
    var coverColors by mutableStateOf(true)

    /** Black theme (the default) or white. */
    var light by mutableStateOf(false)

    val palette: SumikaPalette get() = paletteOf(choice, light)
}

object SumikaColors {
    val background: Color get() = ThemeState.palette.background
    val darkSurface: Color get() = ThemeState.palette.darkSurface
    val cardSurface: Color get() = ThemeState.palette.cardSurface
    val elevatedSurface: Color get() = ThemeState.palette.elevatedSurface
    val accent: Color get() = ThemeState.palette.accent
    val onAccent: Color get() = ThemeState.palette.onAccent
    val accentLight: Color get() = ThemeState.palette.accentLight
    val accentDeep: Color get() = ThemeState.palette.accentDeep
    val textPrimary: Color get() = ThemeState.palette.textPrimary
    val textSecondary: Color get() = ThemeState.palette.textSecondary
    val outline: Color get() = ThemeState.palette.outline
}

/** Colours of the black theme, whatever the app theme: the reader and the video player always use them. */
object DarkColors {
    private val p: SumikaPalette get() = paletteOf(ThemeState.choice, light = false)
    val background: Color get() = p.background
    val darkSurface: Color get() = p.darkSurface
    val cardSurface: Color get() = p.cardSurface
    val elevatedSurface: Color get() = p.elevatedSurface
    val accent: Color get() = p.accent
    val onAccent: Color get() = p.onAccent
    val accentLight: Color get() = p.accentLight
    val accentDeep: Color get() = p.accentDeep
    val textPrimary: Color get() = p.textPrimary
    val textSecondary: Color get() = p.textSecondary
    val outline: Color get() = p.outline
}

/** Angoli morbidi ovunque: menu, campi, chip, snackbar, finestre. */
val SumikaShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** Material colours of the black theme, for pages that stay dark (reader, video player). */
@Composable
fun SumikaDarkTheme(content: @Composable () -> Unit) {
    val p = paletteOf(ThemeState.choice, light = false)
    MaterialTheme(colorScheme = darkScheme(p), shapes = SumikaShapes, content = content)
}

private fun darkScheme(p: SumikaPalette) = darkColorScheme(
    primary = p.accent,
    onPrimary = p.onAccent,
    primaryContainer = p.accentDeep,
    onPrimaryContainer = Color.White,
    secondary = p.accentLight,
    onSecondary = p.onAccent,
    background = p.background,
    onBackground = p.textPrimary,
    surface = p.background,
    onSurface = p.textPrimary,
    surfaceVariant = p.cardSurface,
    onSurfaceVariant = p.textSecondary,
    surfaceContainerLowest = p.background,
    surfaceContainerLow = p.darkSurface,
    surfaceContainer = p.cardSurface,
    surfaceContainerHigh = p.elevatedSurface,
    surfaceContainerHighest = p.elevatedSurface,
    outline = p.outline,
    outlineVariant = p.outline,
)

@Composable
fun SumikaTheme(content: @Composable () -> Unit) {
    val p = ThemeState.palette
    val scheme = if (ThemeState.light) lightColorScheme(
        primary = p.accent,
        onPrimary = p.onAccent,
        primaryContainer = p.accentDeep,
        onPrimaryContainer = Color.White,
        secondary = p.accentLight,
        onSecondary = p.onAccent,
        background = p.background,
        onBackground = p.textPrimary,
        surface = p.background,
        onSurface = p.textPrimary,
        surfaceVariant = p.cardSurface,
        onSurfaceVariant = p.textSecondary,
        surfaceContainerLowest = p.background,
        surfaceContainerLow = p.darkSurface,
        surfaceContainer = p.background,
        surfaceContainerHigh = p.background,
        surfaceContainerHighest = p.cardSurface,
        outline = p.outline,
        outlineVariant = p.outline,
    ) else darkColorScheme(
        primary = p.accent,
        onPrimary = p.onAccent,
        primaryContainer = p.accentDeep,
        onPrimaryContainer = Color.White,
        secondary = p.accentLight,
        onSecondary = p.onAccent,
        background = p.background,
        onBackground = p.textPrimary,
        surface = p.background,
        onSurface = p.textPrimary,
        surfaceVariant = p.cardSurface,
        onSurfaceVariant = p.textSecondary,
        surfaceContainerLowest = p.background,
        surfaceContainerLow = p.darkSurface,
        surfaceContainer = p.cardSurface,
        surfaceContainerHigh = p.elevatedSurface,
        surfaceContainerHighest = p.elevatedSurface,
        outline = p.outline,
        outlineVariant = p.outline,
    )
    MaterialTheme(colorScheme = scheme, shapes = SumikaShapes, content = content)
}
