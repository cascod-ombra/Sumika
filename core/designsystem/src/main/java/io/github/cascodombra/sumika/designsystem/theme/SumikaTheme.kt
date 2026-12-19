package io.github.cascodombra.sumika.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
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
    /** Segue la copertina della serie in lettura; senza copertina è Cremisi. */
    ADAPTIVE("adaptive", Color(0xFFEE2A4A), Color.Black),
    GREEN("green", Color(0xFF1DB954), Color.Black),
    EMERALD("emerald", Color(0xFF10B981), Color.Black),
    INDIGO("indigo", Color(0xFF6366F1), Color.White),
    CYAN("cyan", Color(0xFF06B6D4), Color.Black),
    AMBER("amber", Color(0xFFF59E0B), Color.Black),
    CORAL("coral", Color(0xFFFF7A59), Color.Black),
    LAVENDER("lavender", Color(0xFFA78BFA), Color.Black),
    CRIMSON("crimson", Color(0xFFEE2A4A), Color.Black);

    companion object {
        val DEFAULT = ADAPTIVE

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
fun paletteFrom(accent: Color, onAccent: Color): SumikaPalette = SumikaPalette(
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

/** Testo sopra un accento qualsiasi (Adattivo): nero sui colori chiari, bianco sugli scuri. */
fun onColorFor(color: Color): Color {
    val luminance = 0.2126f * color.red + 0.7152f * color.green + 0.0722f * color.blue
    return if (luminance > 0.45f) Color.Black else Color.White
}

fun paletteOf(choice: ThemeChoice, coverAccent: Color?): SumikaPalette =
    if (choice == ThemeChoice.ADAPTIVE && coverAccent != null) {
        paletteFrom(coverAccent, onColorFor(coverAccent))
    } else {
        paletteFrom(choice.base, choice.onBase)
    }

/**
 * Tema attivo come stato Compose: chi legge i colori dentro una composable viene ridisegnato quando
 * il tema cambia, senza riavviare l'activity.
 */
object ThemeState {
    var choice by mutableStateOf(ThemeChoice.DEFAULT)

    /** Colore ricavato dalla copertina in lettura (già animato); null senza copertina. */
    var coverAccent by mutableStateOf<Color?>(null)

    val palette: SumikaPalette get() = paletteOf(choice, coverAccent)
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

/** Angoli morbidi ovunque: menu, campi, chip, snackbar, finestre. */
val SumikaShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun SumikaTheme(content: @Composable () -> Unit) {
    val p = ThemeState.palette
    val scheme = darkColorScheme(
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
