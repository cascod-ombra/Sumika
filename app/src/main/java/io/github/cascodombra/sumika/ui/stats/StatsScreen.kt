package io.github.cascodombra.sumika.ui.stats

import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.components.SegmentedSwitch
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.mode.ModeStore
import io.github.cascodombra.sumika.ContentMode
import java.time.LocalDate
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.SeriesStat
import io.github.cascodombra.sumika.data.Stats
import io.github.cascodombra.sumika.designsystem.components.PageHeader
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.ui.format.TimeFormat
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

/**
 * Analytics: the last week first, then habits, top series and the all-time numbers. Manga and anime are two
 * sides of the same page; the anime engine starts only when its side is opened.
 */
@Composable
fun AnalyticsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    var anime by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val session by io.github.cascodombra.sumika.data.Incognito.session.collectAsState()
    var loaded by remember(session?.id) { mutableStateOf<Loaded?>(null) }
    val scope = rememberCoroutineScope()

    // Settings stay alive behind the other tabs: read the numbers again every time the page is shown, and put
    // the anime engine back to sleep whenever it is left, if it was woken in Manga mode just for this.
    LifecycleStartEffect(anime, session?.id) {
        var woke = false
        val job = scope.launch {
            // First opened on the side of the current mode.
            val side = anime ?: run { anime = ModeStore.get(context) == ContentMode.ANIME; return@launch }
            woke = side && !app.animeEngineRunning
            val stats = if (side) app.animeEngine().library.stats() else app.library.stats()
            loaded = Loaded(side, stats)
        }
        onStopOrDispose {
            job.cancel()
            if (woke) {
                loaded = null // Its covers would wake the engine again.
                app.appScope.launch { if (ModeStore.get(context) != ContentMode.ANIME) app.releaseAnimeEngine() }
            }
        }
    }

    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBarInset.current + 24.dp)) {
        item(key = "header") { PageHeader(stringResource(R.string.analytics_stats), stringResource(R.string.back), onBack, inset = 16.dp) }
        item(key = "side") {
            SegmentedSwitch(
                options = listOf(stringResource(R.string.mode_manga), stringResource(R.string.mode_anime)),
                selected = if (anime == true) 1 else 0,
                onSelect = { anime = it == 1 },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 16.dp),
            )
        }
        val now = loaded?.takeIf { it.anime == anime }
        val s = now?.stats
        when {
            now == null -> item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = SumikaColors.accent) }
            }
            s == null && io.github.cascodombra.sumika.data.Incognito.on -> item(key = "incognito") {
                EmptyState(stringResource(R.string.stats_incognito_title), stringResource(R.string.stats_incognito_body), icon = SumikaIcons.Incognito)
            }
            s == null -> item(key = "empty") {
                EmptyState(stringResource(R.string.analytics_empty_title), stringResource(R.string.analytics_empty_stats), icon = SumikaIcons.Chart)
            }
            else -> statsItems(s, now.anime) { t ->
                val cover = io.github.cascodombra.sumika.image.effectiveCover(t)
                if (now.anime) io.github.cascodombra.sumika.image.animeCoverRequest(context, app.animeEngine().library.source(t.source ?: 0), cover)
                else io.github.cascodombra.sumika.image.coverRequest(context, app.library.source(t.source ?: 0), cover)
            }
        }
    }
}

/** Numbers of one side; [stats] is null when nothing was read or watched yet. */
private class Loaded(val anime: Boolean, val stats: Stats?)

private fun LazyListScope.statsItems(s: Stats, anime: Boolean, cover: (SeriesStat) -> Any?) {
    item(key = "week") {
        val res = LocalContext.current.resources
        val today = LocalDate.now()
        Card(null) {
            Text(
                stringResource(if (anime) R.string.analytics_week_watched else R.string.analytics_week_read),
                color = SumikaColors.textSecondary, fontSize = 14.sp,
            )
            Text(
                TimeFormat.duration(res, s.last7Millis), color = SumikaColors.textPrimary, fontSize = 36.sp, fontWeight = FontWeight.Bold,
                letterSpacing = (-0.6).sp, lineHeight = 44.sp,
            )
            Spacer(Modifier.height(16.dp))
            Bars(s.days.takeLast(7), 6, 110, thickness = 30)
            Labels((6 downTo 0).map { today.minusDays(it.toLong()).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) })
        }
    }
    item(key = "habits") {
        Heading(stringResource(R.string.analytics_habits))
        TileRow(
            stringResource(R.string.analytics_streak) to pluralStringResource(R.plurals.analytics_days, s.currentStreak, s.currentStreak),
            stringResource(R.string.analytics_best_streak) to pluralStringResource(R.plurals.analytics_days, s.longestStreak, s.longestStreak),
        )
        TileRow(
            stringResource(R.string.analytics_active_days) to s.activeDays.toString(),
            stringResource(R.string.analytics_per_day) to TimeFormat.duration(LocalContext.current.resources, s.perActiveDayMillis),
        )
        Card(stringResource(R.string.analytics_weekdays)) {
            Bars(s.weekdays, s.weekdays.indices.maxBy { s.weekdays[it] }, 76, thickness = 30)
            Labels(DayOfWeek.entries.map { it.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) })
        }
        Card(stringResource(R.string.analytics_hours)) {
            Bars(s.hours, s.hours.indices.maxBy { s.hours[it] }, 76)
            Labels(listOf("0", "", "", "", "", "", "6", "", "", "", "", "", "12", "", "", "", "", "", "18", "", "", "", "", "23"))
        }
    }
    if (s.top.isNotEmpty()) {
        item(key = "top") { Heading(stringResource(R.string.analytics_top)) }
        itemsIndexed(s.top, key = { _, t -> t.id }) { i, t -> TopRow(i + 1, t, anime, cover(t)) }
    }
    if (s.genres.isNotEmpty()) {
        item(key = "genres") {
            val res = LocalContext.current.resources
            Heading(stringResource(R.string.analytics_genres))
            val max = s.genres.first().second.coerceAtLeast(1)
            s.genres.forEach { (g, ms) -> GenreBar(g, TimeFormat.duration(res, ms), ms.toFloat() / max) }
        }
    }
    item(key = "all") {
        val res = LocalContext.current.resources
        Heading(stringResource(R.string.analytics_all_time))
        TileRow(
            stringResource(if (anime) R.string.analytics_time_watched else R.string.analytics_time_read) to TimeFormat.duration(res, s.totalMillis),
            stringResource(R.string.analytics_last30) to TimeFormat.duration(res, s.last30Millis),
        )
        TileRow(
            stringResource(if (anime) R.string.analytics_episodes else R.string.analytics_chapters) to s.items.toString(),
            stringResource(R.string.analytics_series) to s.series.toString(),
        )
        Card(stringResource(R.string.analytics_months)) {
            Bars(s.months.map { it.second }, s.months.lastIndex, 90, thickness = 18)
            Labels(s.months.map { it.first.month.getDisplayName(TextStyle.NARROW, Locale.ENGLISH) })
        }
        Text(
            stringResource(R.string.analytics_since, TimeFormat.date(s.firstDay.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())) +
                ". " + stringResource(R.string.analytics_footer),
            color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, color = SumikaColors.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp, bottom = 10.dp))
}

@Composable
private fun Tile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(20.dp)).background(SumikaColors.cardSurface).padding(16.dp)) {
        Text(label, color = SumikaColors.textSecondary, fontSize = 13.sp)
        Spacer(Modifier.height(4.dp))
        Text(value, color = SumikaColors.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TileRow(a: Pair<String, String>, b: Pair<String, String>) {
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Tile(a.first, a.second, modifier = Modifier.weight(1f))
        Tile(b.first, b.second, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Card(title: String?, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(20.dp)).background(SumikaColors.cardSurface).padding(16.dp)) {
        if (title != null) {
            Text(title, color = SumikaColors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(12.dp))
        }
        content()
    }
}

@Composable
private fun Bars(values: List<Long>, highlight: Int, height: Int, thickness: Int = 12) {
    val max = (values.maxOrNull() ?: 0L).coerceAtLeast(1L).toFloat()
    val on = SumikaColors.accent
    val off = SumikaColors.textPrimary.copy(alpha = 0.20f)
    Canvas(Modifier.fillMaxWidth().height(height.dp)) {
        val gap = 3.dp.toPx()
        val slot = (size.width - gap * (values.size - 1)) / values.size
        val w = minOf(slot, thickness.dp.toPx())
        val round = minOf(w / 2, 8.dp.toPx())
        values.forEachIndexed { i, v ->
            val h = (v / max * size.height).coerceAtLeast(2.dp.toPx())
            drawRoundRect(
                if (i == highlight) on else off,
                topLeft = Offset(i * (slot + gap) + (slot - w) / 2, size.height - h), size = Size(w, h), cornerRadius = CornerRadius(round, round),
            )
        }
    }
}

@Composable
private fun Labels(labels: List<String>) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        labels.forEach {
            Text(it, color = SumikaColors.textSecondary, fontSize = 12.sp, maxLines = 1, softWrap = false, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable
private fun TopRow(rank: Int, t: SeriesStat, anime: Boolean, cover: Any?) {
    val res = LocalContext.current.resources
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(rank.toString(), color = SumikaColors.textSecondary, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(28.dp))
        AsyncImage(
            model = cover, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier.size(44.dp, 62.dp).clip(RoundedCornerShape(8.dp)).background(SumikaColors.cardSurface),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, color = SumikaColors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                TimeFormat.duration(res, t.millis) + " · " +
                    pluralStringResource(if (anime) R.plurals.analytics_episodes else R.plurals.analytics_chapters, t.items, t.items),
                color = SumikaColors.textSecondary, fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun GenreBar(name: String, time: String, fraction: Float) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(name, color = SumikaColors.textPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(time, color = SumikaColors.textSecondary, fontSize = 13.sp)
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(SumikaColors.cardSurface)) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0.02f, 1f)).height(6.dp).clip(RoundedCornerShape(3.dp)).background(SumikaColors.accent))
        }
    }
}
