package io.github.cascodombra.sumika.ui.common

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/** Lines of tags shown before "Show all". */
private const val TAG_LINES = 1

/** Tags as the source gave them, without blanks and repeats ("Action" and "action" are the same). */
internal fun cleanTags(tags: List<String>): List<String> =
    tags.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

/**
 * How many of the first [widths] fit in [lines] rows of [max], leaving room for the "Show all" chip ([more] wide)
 * when some are left out. All of them when they fit.
 */
internal fun tagsThatFit(widths: List<Int>, more: Int, max: Int, spacing: Int, lines: Int): Int {
    fun fits(list: List<Int>): Boolean {
        var line = 1
        var used = 0
        for (w in list) {
            val width = w.coerceAtMost(max)
            when {
                used == 0 -> used = width
                used + spacing + width <= max -> used += spacing + width
                else -> { line++; used = width }
            }
        }
        return line <= lines
    }
    if (fits(widths)) return widths.size
    var n = 0
    while (n < widths.size && fits(widths.take(n + 1) + more)) n++
    return n.coerceAtLeast(1)
}

/** The tags of a series: one line, then "Show all" opens the rest. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagChips(tags: List<String>, onClick: (String) -> Unit) {
    val all = remember(tags) { cleanTags(tags) }
    if (all.isEmpty()) return
    var open by rememberSaveable(tags) { mutableStateOf(false) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = LocalTextStyle.current.copy(fontSize = 12.sp)
    val showAll = stringResource(R.string.tags_all)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        val max = constraints.maxWidth
        val shown = remember(all, max, density, style, showAll) {
            with(density) {
                // One pixel more than measured: rounding must never push a chip to one more line.
                fun width(text: String, s: androidx.compose.ui.text.TextStyle = style) =
                    measurer.measure(text, s, maxLines = 1).size.width + (TAG_PADDING * 2).roundToPx() + 1
                tagsThatFit(all.map { width(it) }, width(showAll, style.copy(fontWeight = FontWeight.SemiBold)), max, TAG_SPACING.roundToPx(), TAG_LINES)
            }
        }
        val hidden = all.size - shown
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(TAG_SPACING), verticalArrangement = Arrangement.spacedBy(TAG_SPACING),
            modifier = Modifier.animateContentSize(),
        ) {
            (if (open) all else all.take(shown)).forEach { tag -> TagChip(tag) { onClick(tag) } }
            if (hidden > 0) {
                val label = if (open) stringResource(R.string.tags_less) else pluralStringResource(R.plurals.tags_more, hidden, hidden)
                TagChip(if (open) label else showAll, label, strong = true) { open = !open }
            }
        }
    }
}

private val TAG_PADDING = 10.dp
private val TAG_SPACING = 6.dp

@Composable
private fun TagChip(text: String, description: String? = null, strong: Boolean = false, onClick: () -> Unit) {
    val back: Color = if (strong) SumikaColors.elevatedSurface else SumikaColors.cardSurface
    Text(
        text, color = SumikaColors.textPrimary, fontSize = 12.sp, fontWeight = if (strong) FontWeight.SemiBold else null,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(back).clickable(onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = TAG_PADDING, vertical = 5.dp),
    )
}
