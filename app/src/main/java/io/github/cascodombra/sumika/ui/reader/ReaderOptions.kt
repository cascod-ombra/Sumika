package io.github.cascodombra.sumika.ui.reader

import io.github.cascodombra.sumika.designsystem.theme.pagePalette
import io.github.cascodombra.sumika.designsystem.components.SumikaSlider
import io.github.cascodombra.sumika.designsystem.components.SwitchRow
import io.github.cascodombra.sumika.designsystem.components.ChoiceValueRow
import io.github.cascodombra.sumika.designsystem.components.CardGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.data.ReaderMode
import io.github.cascodombra.sumika.reader.HoldScrollSpeed
import io.github.cascodombra.sumika.reader.PageLayout
import io.github.cascodombra.sumika.reader.PageScale
import io.github.cascodombra.sumika.reader.ReaderBackground
import io.github.cascodombra.sumika.reader.ReaderOrientation
import io.github.cascodombra.sumika.reader.ReaderSettings
import kotlin.math.roundToInt

/**
 * Tutte le opzioni del lettore. Nel lettore [seriesMode] è la modalità della serie aperta (si
 * salva per quella serie); in Impostazioni è null e si sceglie la modalità predefinita.
 */
@Composable
fun ReaderOptions(
    settings: ReaderSettings,
    onChange: ((ReaderSettings) -> ReaderSettings) -> Unit,
    seriesMode: ReaderMode? = null,
    onSeriesMode: (ReaderMode) -> Unit = {},
    seriesOrientation: String? = null,
    onSeriesOrientation: (String?) -> Unit = {},
    seriesBackground: String? = null,
    onSeriesBackground: (String?) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        if (seriesMode != null) {
            CardGroup(stringResource(R.string.ropt_group_series), note = stringResource(R.string.ropt_series_hint)) {
                ChoiceValueRow(stringResource(R.string.ropt_group_mode), stringResource(R.string.reader_mode_hint), ReaderMode.entries, seriesMode, { stringResource(modeLabel(it)) }, onSeriesMode)
                ChoiceValueRow(
                    stringResource(R.string.ropt_orientation), null,
                    listOf<ReaderOrientation?>(null) + ReaderOrientation.entries,
                    ReaderOrientation.entries.firstOrNull { it.name == seriesOrientation },
                    { o -> stringResource(if (o == null) R.string.ropt_follow_global else orientationLabel(o)) },
                ) { o -> onSeriesOrientation(o?.name) }
                ChoiceValueRow(
                    stringResource(R.string.ropt_background), null,
                    listOf<ReaderBackground?>(null) + ReaderBackground.entries,
                    ReaderBackground.entries.firstOrNull { it.name == seriesBackground },
                    { b -> stringResource(if (b == null) R.string.ropt_follow_global else backgroundLabel(b)) },
                ) { b -> onSeriesBackground(b?.name) }
            }
        }

        CardGroup(stringResource(R.string.ropt_group_display)) {
            if (seriesMode == null) {
                ChoiceValueRow(stringResource(R.string.ropt_group_mode), stringResource(R.string.ropt_default_mode_hint), ReaderMode.entries, settings.defaultMode, { stringResource(modeLabel(it)) }) { m -> onChange { it.copy(defaultMode = m) } }
            }
            ChoiceValueRow(stringResource(R.string.ropt_page_layout), stringResource(R.string.ropt_page_layout_hint), PageLayout.entries, settings.pageLayout, { stringResource(pageLayoutLabel(it)) }) { v -> onChange { it.copy(pageLayout = v) } }
            DependentRows(settings.pageLayout != PageLayout.SINGLE) {
                SwitchRow(stringResource(R.string.ropt_first_page_alone), stringResource(R.string.ropt_first_page_alone_hint), settings.firstPageAlone) { v -> onChange { it.copy(firstPageAlone = v) } }
                SwitchRow(stringResource(R.string.ropt_swap_double_pages), stringResource(R.string.ropt_swap_double_pages_hint), settings.swapDoublePages) { v -> onChange { it.copy(swapDoublePages = v) } }
            }
            ChoiceValueRow(stringResource(R.string.ropt_scale), stringResource(R.string.ropt_scale_hint), PageScale.entries, settings.scale, { stringResource(scaleLabel(it)) }) { v -> onChange { it.copy(scale = v) } }
            ChoiceValueRow(stringResource(R.string.ropt_background), stringResource(R.string.ropt_background_hint), ReaderBackground.entries, settings.background, { stringResource(backgroundLabel(it)) }) { v -> onChange { it.copy(background = v) } }
            ChoiceValueRow(stringResource(R.string.ropt_orientation), stringResource(R.string.ropt_orientation_hint), ReaderOrientation.entries, settings.orientation, { stringResource(orientationLabel(it)) }) { v -> onChange { it.copy(orientation = v) } }
            SwitchRow(stringResource(R.string.ropt_crop), stringResource(R.string.ropt_crop_hint), settings.cropBorders) { v -> onChange { it.copy(cropBorders = v) } }
            SwitchRow(stringResource(R.string.ropt_page_number), null, settings.showPageNumber) { v -> onChange { it.copy(showPageNumber = v) } }
            SwitchRow(stringResource(R.string.ropt_fullscreen), null, settings.fullscreen) { v -> onChange { it.copy(fullscreen = v) } }
            SwitchRow(stringResource(R.string.ropt_keep_on), null, settings.keepScreenOn) { v -> onChange { it.copy(keepScreenOn = v) } }
        }

        CardGroup(stringResource(R.string.ropt_group_controls)) {
            SwitchRow(stringResource(R.string.ropt_tap_zones), stringResource(R.string.ropt_tap_zones_hint), settings.tapZones) { v -> onChange { it.copy(tapZones = v) } }
            DependentRows(settings.tapZones) {
                SwitchRow(stringResource(R.string.ropt_invert_taps), null, settings.invertTapZones) { v -> onChange { it.copy(invertTapZones = v) } }
            }
            SwitchRow(stringResource(R.string.ropt_volume), stringResource(R.string.ropt_volume_hint), settings.volumeKeys) { v -> onChange { it.copy(volumeKeys = v) } }
            DependentRows(settings.volumeKeys) {
                SwitchRow(stringResource(R.string.ropt_invert_volume), null, settings.invertVolumeKeys) { v -> onChange { it.copy(invertVolumeKeys = v) } }
            }
            SwitchRow(stringResource(R.string.ropt_animate), null, settings.animatePageTurns) { v -> onChange { it.copy(animatePageTurns = v) } }
        }

        CardGroup(stringResource(R.string.ropt_group_colors)) {
            Stepper(stringResource(R.string.ropt_dim), settings.dim, 0..80, "%") { v -> onChange { it.copy(dim = v) } }
            SwitchRow(stringResource(R.string.ropt_grayscale), null, settings.grayscale) { v -> onChange { it.copy(grayscale = v) } }
            SwitchRow(stringResource(R.string.ropt_invert), null, settings.invertColors) { v -> onChange { it.copy(invertColors = v) } }
        }

        CardGroup(stringResource(R.string.ropt_group_strip)) {
            Stepper(stringResource(R.string.ropt_strip_gap), settings.stripGap, 0..32, "dp") { v -> onChange { it.copy(stripGap = v) } }
            Stepper(stringResource(R.string.ropt_strip_side), settings.stripSidePadding, 0..25, "%") { v -> onChange { it.copy(stripSidePadding = v) } }
            SwitchRow(stringResource(R.string.ropt_hold_scroll), stringResource(R.string.ropt_hold_scroll_hint), settings.holdToScroll) { v -> onChange { it.copy(holdToScroll = v) } }
            DependentRows(settings.holdToScroll) {
                ChoiceValueRow(stringResource(R.string.ropt_hold_speed), null, HoldScrollSpeed.entries, settings.holdScrollSpeed, { stringResource(holdSpeedLabel(it)) }) { v -> onChange { it.copy(holdScrollSpeed = v) } }
            }
        }

        CardGroup(stringResource(R.string.ropt_group_auto), note = stringResource(R.string.ropt_auto_hint)) {
            Stepper(stringResource(R.string.ropt_auto_speed), settings.autoScrollSpeed, 20..400, "dp/s", step = 10) { v -> onChange { it.copy(autoScrollSpeed = v) } }
            Stepper(stringResource(R.string.ropt_auto_seconds), settings.autoPageSeconds, 2..60, "s") { v -> onChange { it.copy(autoPageSeconds = v) } }
        }
    }
}

/** Rows that make sense only with the option above them on: they open and close with it instead of jumping in. */
@Composable
private fun DependentRows(visible: Boolean, rows: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    androidx.compose.animation.AnimatedVisibility(
        visible,
        enter = androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut(),
    ) { Column(content = rows) }
}

/** Cursore con il valore scritto accanto; il valore si salva quando si lascia il cursore. */
@Composable
private fun Stepper(title: String, value: Int, range: IntRange, unit: String, step: Int = 1, onChange: (Int) -> Unit) {
    var dragging by remember { mutableFloatStateOf(Float.NaN) }
    val shown = if (dragging.isNaN()) value else (dragging / step).roundToInt() * step
    val p = pagePalette
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp)) {
        Row {
            Text(title, color = p.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Text("$shown $unit", color = p.textSecondary, fontSize = 15.sp)
        }
        SumikaSlider(
            track = p.textPrimary.copy(alpha = 0.18f),
            value = if (dragging.isNaN()) value.toFloat() else dragging,
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                if (!dragging.isNaN()) onChange(((dragging / step).roundToInt() * step).coerceIn(range))
                dragging = Float.NaN
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
        )
    }
}

internal fun modeLabel(mode: ReaderMode): Int = when (mode) {
    ReaderMode.RIGHT_TO_LEFT -> R.string.reader_mode_rtl
    ReaderMode.LEFT_TO_RIGHT -> R.string.reader_mode_ltr
    ReaderMode.VERTICAL -> R.string.reader_mode_vertical
    ReaderMode.LONG_STRIP -> R.string.reader_mode_strip
}

private fun scaleLabel(s: PageScale): Int = when (s) {
    PageScale.FIT_SCREEN -> R.string.ropt_scale_screen
    PageScale.FIT_WIDTH -> R.string.ropt_scale_width
    PageScale.FIT_HEIGHT -> R.string.ropt_scale_height
    PageScale.ORIGINAL -> R.string.ropt_scale_original
    PageScale.SMART -> R.string.ropt_scale_smart
}

private fun pageLayoutLabel(l: PageLayout): Int = when (l) {
    PageLayout.SINGLE -> R.string.ropt_layout_single
    PageLayout.DOUBLE -> R.string.ropt_layout_double
    PageLayout.AUTO -> R.string.ropt_layout_auto
}

private fun backgroundLabel(b: ReaderBackground): Int = when (b) {
    ReaderBackground.BLACK -> R.string.ropt_bg_black
    ReaderBackground.GREY -> R.string.ropt_bg_grey
    ReaderBackground.WHITE -> R.string.ropt_bg_white
    ReaderBackground.AUTO -> R.string.ropt_bg_auto
}

private fun orientationLabel(o: ReaderOrientation): Int = when (o) {
    ReaderOrientation.FREE -> R.string.ropt_orient_free
    ReaderOrientation.PORTRAIT -> R.string.ropt_orient_portrait
    ReaderOrientation.LANDSCAPE -> R.string.ropt_orient_landscape
}

private fun holdSpeedLabel(s: HoldScrollSpeed): Int = when (s) {
    HoldScrollSpeed.SLOW -> R.string.ropt_speed_slow
    HoldScrollSpeed.NORMAL -> R.string.ropt_speed_normal
    HoldScrollSpeed.FAST -> R.string.ropt_speed_fast
}
