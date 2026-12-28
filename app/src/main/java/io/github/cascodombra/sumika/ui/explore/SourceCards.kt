package io.github.cascodombra.sumika.ui.explore

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.GlassSheet
import io.github.cascodombra.sumika.designsystem.components.SectionTitle
import io.github.cascodombra.sumika.designsystem.components.SheetTitle
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.ui.common.SourceIcon
import io.github.cascodombra.sumika.ui.common.englishName
import io.github.cascodombra.sumika.ui.library.bleed

/** A source as Explore lists it; [extension] is the package it comes from. Not [starrable] when it has no catalogue: Home would have nothing to show. */
data class SourceEntry(val id: Long, val name: String, val lang: String, val extension: String, val starrable: Boolean = true)

/** One card: a source with all its languages. */
data class SourceGroup(val key: String, val name: String, val entries: List<SourceEntry>) {
    fun starred(stars: Set<Long>): Boolean = entries.any { it.id in stars }
}

/**
 * Puts together the languages of the same source, the ones with a star first, then by name. Two sources of an
 * extension with the same name and the same language are different ones: nothing on a shared card would tell them
 * apart, so each keeps its own.
 */
fun groupSources(sources: List<SourceEntry>, stars: Set<Long>): List<SourceGroup> =
    sources.distinctBy { it.id }.groupBy { it.extension to it.name }.values.flatMap { same ->
        val sorted = same.sortedBy { englishName(it.lang) }
        if (same.distinctBy { it.lang }.size == same.size) listOf(SourceGroup("s${sorted.minOf { it.id }}", same.first().name, sorted))
        else sorted.map { SourceGroup("s${it.id}", it.name, listOf(it)) }
    }.sortedWith(compareBy({ !it.starred(stars) }, { it.name.lowercase() }, { it.key }))

/** Two cards side by side on a phone, one where the screen is narrow or the text large. */
@Composable
fun sourceColumns(): GridCells = GridCells.Adaptive((150 * LocalConfiguration.current.fontScale.coerceIn(1f, 1.4f)).dp)

/** The title with the number of sources, then their cards. */
fun LazyGridScope.sourceCards(
    groups: List<SourceGroup>,
    stars: Set<Long>,
    icon: (Long) -> String?,
    onOpen: (Long) -> Unit,
    onStar: (Long, Boolean) -> Unit,
    onLanguages: (SourceGroup) -> Unit,
) {
    item(key = "sources", span = { GridItemSpan(maxLineSpan) }) {
        Row(Modifier.bleed(16.dp), verticalAlignment = Alignment.Bottom) {
            SectionTitle(stringResource(R.string.explore_sources), Modifier.weight(1f))
            Text(
                groups.size.toString(), color = SumikaColors.textSecondary, fontSize = 13.sp,
                modifier = Modifier.padding(end = 16.dp, bottom = 15.dp),
            )
        }
    }
    items(groups, key = { it.key }) { group ->
        val only = group.entries.singleOrNull()
        SourceCard(
            group, group.starred(stars), icon(group.entries.first().id),
            // With more languages both the card and its star need to know which one.
            onOpen = { if (only != null) onOpen(only.id) else onLanguages(group) },
            onStar = { if (only != null) onStar(only.id, only.id !in stars) else onLanguages(group) },
            modifier = Modifier.animateItem().padding(bottom = 12.dp),
        )
    }
}

@Composable
private fun SourceCard(group: SourceGroup, starred: Boolean, icon: String?, onOpen: () -> Unit, onStar: () -> Unit, modifier: Modifier) {
    // Room for a name on two lines, so the cards of a row are as tall as each other.
    val words = with(LocalDensity.current) { (20 * 2 + 17).sp.toDp() }
    Column(
        modifier.fillMaxWidth().height(words + 86.dp).clip(RoundedCornerShape(20.dp)).background(SumikaColors.cardSurface)
            .clickable(role = Role.Button, onClick = onOpen).padding(start = 14.dp, bottom = 14.dp),
    ) {
        Row {
            Box(Modifier.padding(top = 14.dp)) { SourceIcon(icon, 44.dp, SumikaColors.elevatedSurface) }
            Spacer(Modifier.weight(1f))
            if (starred || group.entries.any { it.starrable }) {
                StarButton(starred, onStar, if (group.entries.size > 1) stringResource(R.string.source_favorite_languages) else null)
            }
        }
        Spacer(Modifier.weight(1f))
        Column(Modifier.padding(end = 14.dp)) {
            Text(
                group.name, color = SumikaColors.textPrimary, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (group.entries.size <= 2) group.entries.joinToString(" · ") { englishName(it.lang) }
                else pluralStringResource(R.plurals.source_languages, group.entries.size, group.entries.size),
                color = SumikaColors.textSecondary, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StarButton(starred: Boolean, onClick: () -> Unit, label: String? = null) {
    IconButton(onClick = onClick) {
        Icon(
            if (starred) SumikaIcons.StarSolid else SumikaIcons.Star,
            label ?: stringResource(if (starred) R.string.source_unfavorite else R.string.source_favorite),
            tint = if (starred) SumikaColors.accent else SumikaColors.textSecondary,
        )
    }
}

/** The languages of one source: a tap opens it in that language, the star is of that language alone. */
@Composable
fun SourceLanguagesSheet(group: SourceGroup, stars: Set<Long>, onOpen: (Long) -> Unit, onStar: (Long, Boolean) -> Unit, onDismiss: () -> Unit) {
    GlassSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            SheetTitle(group.name, stringResource(R.string.source_pick_language))
            group.entries.forEach { e ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button) { onOpen(e.id) }.heightIn(min = 50.dp).padding(start = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(englishName(e.lang), color = SumikaColors.textPrimary, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    if (e.starrable || e.id in stars) StarButton(e.id in stars, { onStar(e.id, e.id !in stars) })
                }
            }
        }
    }
}
