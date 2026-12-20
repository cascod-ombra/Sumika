package io.github.cascodombra.sumika.ui.stats

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.data.ActivityEntity
import io.github.cascodombra.sumika.data.SeriesStat
import io.github.cascodombra.sumika.data.Stats
import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import io.github.cascodombra.sumika.designsystem.components.GroupTitle
import io.github.cascodombra.sumika.designsystem.components.PageHeader
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.ui.format.TimeFormat
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

/**
 * Settings group "Analytics", right under Downloads: Statistics and Wrapped. Each opens in place into its
 * manga and anime entries. The anime engine is only started when an anime entry is tapped.
 */
@Composable
fun AnalyticsRows() {
    val context = LocalContext.current
    val app = context.applicationContext as SumikaApplication
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var stats by remember { mutableStateOf<Stats?>(null) }
    var empty by remember { mutableStateOf(false) }
    var wokeAnime by remember { mutableStateOf(false) }

    ExpandRow(Icons.Outlined.Insights, stringResource(R.string.analytics_stats), stringResource(R.string.analytics_stats_sub), open) { open = !open }
    SubRows(open) {
        SubRow(Icons.Outlined.MenuBook, stringResource(R.string.analytics_stats_manga)) {
            scope.launch { app.library.stats()?.let { stats = it } ?: run { empty = true } }
        }
        SubRow(Icons.Outlined.SmartDisplay, stringResource(R.string.analytics_stats_anime)) {
            // The anime engine starts only here, on tap, and goes back to sleep when the page closes.
            if (!app.animeEngineRunning) wokeAnime = true
            scope.launch { app.animeEngine().library.stats()?.let { stats = it } ?: run { empty = true } }
        }
    }

    // Woken in Manga mode just for these numbers: put it back to sleep when they are closed.
    suspend fun sleepAgain() {
        if (wokeAnime && io.github.cascodombra.sumika.mode.ModeStore.get(context) != io.github.cascodombra.sumika.ContentMode.ANIME) app.releaseAnimeEngine()
        wokeAnime = false
    }
    androidx.compose.runtime.LaunchedEffect(stats == null && !empty) { if (stats == null && !empty) sleepAgain() }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { if (wokeAnime) app.appScope.launch { sleepAgain() } }
    }

    if (empty) {
        GlassDialog(
            onDismissRequest = { empty = false },
            text = { Text(stringResource(R.string.analytics_empty_stats), color = SumikaColors.textPrimary) },
            confirmButton = { TextButton(onClick = { empty = false }) { Text(stringResource(R.string.done), color = SumikaColors.accent) } },
        )
    }
    stats?.let { s ->
        val anime = s.kind == ActivityEntity.KIND_ANIME
        StatsScreen(s, cover = { t ->
            val cover = io.github.cascodombra.sumika.image.effectiveCover(t)
            if (anime) io.github.cascodombra.sumika.image.animeCoverRequest(context, app.animeEngine().library.source(t.source ?: 0), cover)
            else io.github.cascodombra.sumika.image.coverRequest(context, app.library.source(t.source ?: 0), cover)
        }) { stats = null }
    }
}

@Composable
private fun ExpandRow(icon: ImageVector, title: String, subtitle: String, open: Boolean, onClick: () -> Unit) {
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "chevron")
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = SumikaColors.textPrimary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = SumikaColors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = SumikaColors.textSecondary, fontSize = 13.sp)
        }
        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, tint = SumikaColors.textSecondary, modifier = Modifier.rotate(turn))
    }
}

@Composable
private fun SubRows(open: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Column(
            Modifier.fillMaxWidth().padding(start = 56.dp, end = 16.dp, bottom = 6.dp)
                .clip(RoundedCornerShape(16.dp)).background(SumikaColors.cardSurface),
        ) { content() }
    }
}

@Composable
private fun SubRow(icon: ImageVector, title: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = SumikaColors.textPrimary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Text(title, color = SumikaColors.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Icon(Icons.Outlined.BarChart, contentDescription = null, tint = SumikaColors.textSecondary, modifier = Modifier.size(18.dp))
    }
}

/** Full page with the all-time numbers of one kind. */
@Composable
fun StatsScreen(s: Stats, cover: (SeriesStat) -> Any?, onDismiss: () -> Unit) {
    val res = LocalContext.current.resources
    val anime = s.kind == ActivityEntity.KIND_ANIME
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BackHandler(onBack = onDismiss)
        Box(Modifier.fillMaxSize().background(SumikaColors.background)) {
            LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 48.dp)) {
                item {
                    PageHeader(stringResource(if (anime) R.string.analytics_title_anime else R.string.analytics_title_manga), stringResource(R.string.back), onDismiss)
                    Text(
                        stringResource(R.string.analytics_since, TimeFormat.date(s.firstDay.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())),
                        color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(start = 12.dp, bottom = 12.dp),
                    )
                }
                item {
                    Tile(stringResource(if (anime) R.string.analytics_time_watched else R.string.analytics_time_read), TimeFormat.duration(res, s.totalMillis), big = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    TileRow(
                        stringResource(if (anime) R.string.analytics_episodes else R.string.analytics_chapters) to s.items.toString(),
                        stringResource(R.string.analytics_series) to s.series.toString(),
                    )
                    TileRow(
                        stringResource(R.string.analytics_last7) to TimeFormat.duration(res, s.last7Millis),
                        stringResource(R.string.analytics_last30) to TimeFormat.duration(res, s.last30Millis),
                    )
                    TileRow(
                        stringResource(R.string.analytics_streak) to pluralStringResource(R.plurals.analytics_days, s.currentStreak, s.currentStreak),
                        stringResource(R.string.analytics_best_streak) to pluralStringResource(R.plurals.analytics_days, s.longestStreak, s.longestStreak),
                    )
                    TileRow(
                        stringResource(R.string.analytics_active_days) to s.activeDays.toString(),
                        stringResource(R.string.analytics_per_day) to TimeFormat.duration(res, s.perActiveDayMillis),
                    )
                }
                item {
                    Card(stringResource(R.string.analytics_last30_chart)) { Bars(s.days, s.days.lastIndex, 90) }
                    Card(stringResource(R.string.analytics_months)) {
                        Bars(s.months.map { it.second }, s.months.lastIndex, 90)
                        Labels(s.months.map { it.first.month.getDisplayName(TextStyle.NARROW, Locale.ENGLISH) })
                    }
                    Card(stringResource(R.string.analytics_weekdays)) {
                        Bars(s.weekdays, s.weekdays.indices.maxBy { s.weekdays[it] }, 70)
                        Labels(DayOfWeek.entries.map { it.getDisplayName(TextStyle.NARROW, Locale.ENGLISH) })
                    }
                    Card(stringResource(R.string.analytics_hours)) {
                        Bars(s.hours, s.hours.indices.maxBy { s.hours[it] }, 70)
                        Labels(listOf("0", "", "", "", "", "", "6", "", "", "", "", "", "12", "", "", "", "", "", "18", "", "", "", "", "23"))
                    }
                }
                if (s.top.isNotEmpty()) {
                    item { GroupTitle(stringResource(R.string.analytics_top)) }
                    itemsIndexed(s.top, key = { _, t -> t.id }) { i, t -> TopRow(i + 1, t, anime, cover(t)) }
                }
                if (s.genres.isNotEmpty()) {
                    item {
                        GroupTitle(stringResource(R.string.analytics_genres))
                        val max = s.genres.first().second.coerceAtLeast(1)
                        s.genres.forEach { (g, ms) -> GenreBar(g, TimeFormat.duration(res, ms), ms.toFloat() / max) }
                    }
                }
                item {
                    Text(stringResource(R.string.analytics_footer), color = SumikaColors.textSecondary, fontSize = 12.sp, modifier = Modifier.fillMaxWidth().padding(top = 24.dp))
                }
            }
        }
    }
}

@Composable
private fun Tile(label: String, value: String, big: Boolean = false, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(20.dp)).background(SumikaColors.cardSurface).padding(16.dp)) {
        Text(label, color = SumikaColors.textSecondary, fontSize = 13.sp)
        Spacer(Modifier.height(4.dp))
        Text(value, color = SumikaColors.textPrimary, fontSize = if (big) 30.sp else 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
private fun Card(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(20.dp)).background(SumikaColors.cardSurface).padding(16.dp)) {
        Text(title, color = SumikaColors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))
        content()
    }
}

@Composable
private fun Bars(values: List<Long>, highlight: Int, height: Int) {
    val max = (values.maxOrNull() ?: 0L).coerceAtLeast(1L).toFloat()
    val on = SumikaColors.textPrimary
    Canvas(Modifier.fillMaxWidth().height(height.dp)) {
        val gap = 3.dp.toPx()
        val slot = (size.width - gap * (values.size - 1)) / values.size
        // Thin bars centred in their slot, so 7 bars look like 30.
        val w = minOf(slot, 12.dp.toPx())
        values.forEachIndexed { i, v ->
            val h = (v / max * size.height).coerceAtLeast(2.dp.toPx())
            drawRoundRect(
                if (i == highlight) on else on.copy(alpha = 0.3f),
                topLeft = Offset(i * (slot + gap) + (slot - w) / 2, size.height - h), size = Size(w, h), cornerRadius = CornerRadius(w / 2, w / 2),
            )
        }
    }
}

@Composable
private fun Labels(labels: List<String>) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        labels.forEach {
            Text(it, color = SumikaColors.textSecondary, fontSize = 11.sp, maxLines = 1, softWrap = false, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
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
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0.02f, 1f)).height(6.dp).clip(RoundedCornerShape(3.dp)).background(SumikaColors.textPrimary))
        }
    }
}
