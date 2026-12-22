package io.github.cascodombra.sumika.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * The app themes: three dark and three light. [key] is the value saved in the preferences.
 * Every colour is chosen by hand and checked for contrast in ThemeTest.
 */
enum class ThemeChoice(val key: String, val light: Boolean, val palette: SumikaPalette) {
    DARK(
        "dark", false,
        darkPalette(Color(0xFF18181A), Color(0xFF262629), Color(0xFF3A3A3F), Color.White, Color(0xFFAEAEB5), Color.White),
    ),
    INDIGO(
        "indigo", false,
        darkPalette(Color(0xFF0B1220), Color(0xFF141F33), Color(0xFF23324E), Color(0xFFEEF3FC), Color(0xFFA0AEC8), Color(0xFF8FB8FF)),
    ),
    PLUM(
        "plum", false,
        darkPalette(Color(0xFF160F1B), Color(0xFF231829), Color(0xFF38283F), Color(0xFFF7F0FA), Color(0xFFB7A7C2), Color(0xFFE3A6F5)),
    ),
    WHITE(
        "white", true,
        lightPalette(Color.White, Color(0xFFF1F1F4), Color(0xFFDEDEE4), Color(0xFF111114), Color(0xFF5E5E66), Color(0xFF111114)),
    ),
    PINK(
        "pink", true,
        lightPalette(Color(0xFFF8DFE0), Color(0xFFFDEFEF), Color(0xFFE9BFC3), Color(0xFF37131E), Color(0xFF74404D), Color(0xFFA3183F)),
    ),
    GREEN(
        "green", true,
        lightPalette(Color(0xFFDDEBDD), Color(0xFFEFF7EE), Color(0xFFBFD6C1), Color(0xFF13271B), Color(0xFF445C4C), Color(0xFF1C613C)),
    );

    companion object {
        val DEFAULT = DARK

        fun fromKey(key: String?): ThemeChoice? = entries.firstOrNull { it.key == key }

        /**
         * Theme for people coming from the older versions, which had eight accents over black or white:
         * white stays white, the indigo accent becomes the Indigo theme, everything else becomes Dark.
         */
        fun fromOld(accentKey: String?, light: Boolean): ThemeChoice = when {
            light -> WHITE
            accentKey == "indigo" -> INDIGO
            else -> DARK
        }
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
    /** Errors and destructive actions. */
    val danger: Color,
    /** Text on a [danger] fill. */
    val onDanger: Color,
)

private fun darkPalette(bg: Color, card: Color, high: Color, text: Color, muted: Color, accent: Color) = SumikaPalette(
    background = bg,
    darkSurface = lerp(bg, card, 0.5f),
    cardSurface = card,
    elevatedSurface = high,
    accent = accent,
    onAccent = bg,
    accentLight = lerp(accent, Color.White, 0.25f),
    accentDeep = lerp(accent, Color.Black, 0.45f),
    textPrimary = text,
    textSecondary = muted,
    outline = lerp(high, text, 0.12f),
    danger = Color(0xFFFF8F94),
    onDanger = Color(0xFF3A0509),
)

private fun lightPalette(bg: Color, card: Color, high: Color, text: Color, muted: Color, accent: Color) = SumikaPalette(
    background = bg,
    darkSurface = lerp(bg, card, 0.5f),
    cardSurface = card,
    elevatedSurface = high,
    accent = accent,
    onAccent = Color.White,
    accentLight = lerp(accent, Color.Black, 0.12f),
    accentDeep = lerp(accent, Color.Black, 0.3f),
    textPrimary = text,
    textSecondary = muted,
    outline = lerp(high, text, 0.12f),
    danger = Color(0xFFA81B14),
    onDanger = Color.White,
)

/** WCAG contrast between two opaque colours, from 1 (same) to 21 (black on white). */
fun contrast(a: Color, b: Color): Float {
    val x = a.luminance()
    val y = b.luminance()
    return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
}

/**
 * [color] moved towards black or white, whichever is away from [on], just enough to read on it.
 * Cover colours are saved once and tuned for a dark page: on a light theme they need to go darker.
 */
fun readableOn(color: Color, on: Color, min: Float = 4.5f): Color {
    val end = if (on.luminance() > 0.18f) Color.Black else Color.White
    var step = 0f
    while (step <= 1f) {
        val c = lerp(color, end, step)
        if (contrast(c, on) >= min) return c
        step += 0.05f
    }
    return end
}

/** Testo sopra un colore qualsiasi (per esempio quello di una copertina): nero sui chiari, bianco sugli scuri. */
fun onColorFor(color: Color): Color =
    if (contrast(Color.Black, color) >= contrast(Color.White, color)) Color.Black else Color.White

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
    // Un colore scuro schiarito tanto diventerebbe fluorescente: più sale, meno resta saturo.
    val light = l.coerceIn(0.5f, 0.66f)
    val calm = 1f - (light - l).coerceAtLeast(0f) * 1.1f
    return Color.hsl(h, (s * calm).coerceIn(0.38f, 0.85f), light)
}

/**
 * Tema attivo come stato Compose: chi legge i colori dentro una composable viene ridisegnato quando
 * il tema cambia, senza riavviare l'activity.
 */
object ThemeState {
    /** Theme used when the app does not follow the system. */
    var picked by mutableStateOf(ThemeChoice.DEFAULT)

    /** Dark theme at night and light theme by day, as Android says; [darkPick] and [lightPick] are the two. */
    var followSystem by mutableStateOf(false)
    var darkPick by mutableStateOf(ThemeChoice.DARK)
    var lightPick by mutableStateOf(ThemeChoice.WHITE)

    /** Whether Android is in dark mode now. */
    var systemDark by mutableStateOf(true)

    /** Pagina della serie e card "Continua a leggere" prendono il colore dalla copertina. */
    var coverColors by mutableStateOf(true)

    val choice: ThemeChoice get() = if (!followSystem) picked else if (systemDark) darkPick else lightPick
    val light: Boolean get() = choice.light
    val palette: SumikaPalette get() = choice.palette

    /** Palette for pages that stay dark (reader, player): the dark theme in use, or the last one picked. */
    val darkPalette: SumikaPalette get() = if (choice.light) darkPick.palette else choice.palette

    /** Picks [theme]: always the one for its half of the day, and the current one when not following the system. */
    fun pick(theme: ThemeChoice) {
        picked = theme
        if (theme.light) lightPick = theme else darkPick = theme
    }

    /** Colour taken from a cover, made readable on the current page; the app accent when there is none. */
    fun coverAccent(saved: Int?): Color =
        if (saved == null || !coverColors) palette.accent else readableOn(Color(saved), palette.background)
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
    val danger: Color get() = ThemeState.palette.danger
    val onDanger: Color get() = ThemeState.palette.onDanger
}

/** Colours of the dark theme, whatever the app theme: the reader and the video player always use them. */
object DarkColors {
    private val p: SumikaPalette get() = ThemeState.darkPalette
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
    val danger: Color get() = p.danger
}

/** Angoli morbidi ovunque: menu, campi, chip, snackbar, finestre. */
val SumikaShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * Material's own text styles add 0.5 sp between letters and a fixed 24 sp line, which every Text without
 * its own values inherits: small text looked double spaced. Here spacing follows the text size.
 */
val SumikaTypography: Typography = Typography().run {
    fun TextStyle.tidy(line: Float = 1.34f) = copy(letterSpacing = 0.sp, lineHeight = line.em)
    copy(
        displayLarge = displayLarge.tidy(1.15f), displayMedium = displayMedium.tidy(1.15f), displaySmall = displaySmall.tidy(1.15f),
        headlineLarge = headlineLarge.tidy(1.2f), headlineMedium = headlineMedium.tidy(1.2f), headlineSmall = headlineSmall.tidy(1.2f),
        titleLarge = titleLarge.tidy(1.25f), titleMedium = titleMedium.tidy(1.3f), titleSmall = titleSmall.tidy(1.3f),
        bodyLarge = bodyLarge.tidy(), bodyMedium = bodyMedium.tidy(), bodySmall = bodySmall.tidy(),
        labelLarge = labelLarge.tidy(1.25f), labelMedium = labelMedium.tidy(1.25f), labelSmall = labelSmall.tidy(1.25f),
    )
}

/** Material colours of the dark theme, for pages that stay dark (reader, video player). */
@Composable
fun SumikaDarkTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalDarkPage provides true) {
        MaterialTheme(colorScheme = darkScheme(ThemeState.darkPalette), shapes = SumikaShapes, typography = SumikaTypography, content = content)
    }
}

/** True inside the pages that stay dark in every theme (reader, player). */
val LocalDarkPage = staticCompositionLocalOf { false }

/** Colours of the page being drawn: the app theme, or the dark one inside the reader and the player. */
val pagePalette: SumikaPalette
    @Composable get() = if (LocalDarkPage.current) ThemeState.darkPalette else ThemeState.palette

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
    error = p.danger,
    onError = p.onDanger,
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
        error = p.danger,
        onError = p.onDanger,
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
        error = p.danger,
        onError = p.onDanger,
    )
    MaterialTheme(colorScheme = scheme, shapes = SumikaShapes, typography = SumikaTypography, content = content)
}
