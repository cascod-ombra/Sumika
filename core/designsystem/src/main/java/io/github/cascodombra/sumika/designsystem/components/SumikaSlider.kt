package io.github.cascodombra.sumika.designsystem.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/**
 * Sumika's slider, same shape as the Hybris one: 4 dp rounded track, accent fill and a plain round
 * thumb (12 dp, 16 dp while held). Follows the layout direction, so in a right-to-left reader it
 * fills from the right.
 */
@Composable
fun SumikaSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: () -> Unit = {},
    /** Track colour; overlays on dark pages pass a light one. */
    track: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f),
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var held by remember { mutableStateOf(false) }
    val thumb by animateDpAsState(if (held) 16.dp else 12.dp, label = "thumb")
    val accent = MaterialTheme.colorScheme.primary
    val change by rememberUpdatedState(onValueChange)
    val finished by rememberUpdatedState(onValueChangeFinished)
    val range by rememberUpdatedState(valueRange)
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    fun valueAt(x: Float, width: Int): Float {
        var f = (x / width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
        if (rtl) f = 1f - f
        return range.start + f * (range.endInclusive - range.start)
    }

    Canvas(
        modifier.fillMaxWidth().height(40.dp)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange)
                setProgress { v -> change(v.coerceIn(range.start, range.endInclusive)); finished(); true }
            }
            .pointerInput(rtl) {
                detectTapGestures(
                    onPress = { held = true; tryAwaitRelease(); held = false },
                    onTap = { o -> change(valueAt(o.x, size.width)); finished() },
                )
            }
            .pointerInput(rtl) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> held = true; change(valueAt(o.x, size.width)) },
                    onHorizontalDrag = { c, _ -> c.consume(); change(valueAt(c.position.x, size.width)) },
                    onDragEnd = { held = false; finished() },
                    onDragCancel = { held = false; finished() },
                )
            },
    ) {
        val r = thumb.toPx() / 2
        val left = r
        val width = size.width - 2 * r
        val h = 4.dp.toPx()
        val y = size.height / 2
        val x = left + width * (if (rtl) 1f - fraction else fraction)
        drawRoundRect(track, Offset(left, y - h / 2), Size(width, h), CornerRadius(h / 2))
        val activeStart = if (rtl) x else left
        drawRoundRect(accent, Offset(activeStart, y - h / 2), Size(if (rtl) left + width - x else x - left, h), CornerRadius(h / 2))
        drawCircle(accent, r, Offset(x, y))
    }
}
