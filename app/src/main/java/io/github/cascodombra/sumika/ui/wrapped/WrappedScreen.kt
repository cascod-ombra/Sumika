package io.github.cascodombra.sumika.ui.wrapped

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.data.ActivityEntity
import io.github.cascodombra.sumika.data.Rhythm
import io.github.cascodombra.sumika.data.SeriesStat
import io.github.cascodombra.sumika.data.WrappedStats
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.ui.format.TimeFormat
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

private const val SLIDE_MS = 6_000

/**
 * The yearly Wrapped as a story: full-screen slides that advance by themselves, tap right for the
 * next one, left for the previous, hold to pause. Everything is computed on the phone.
 */
@Composable
fun WrappedScreen(stats: WrappedStats, cover: (SeriesStat) -> Any?, onDismiss: () -> Unit) {
    val anime = stats.kind == ActivityEntity.KIND_ANIME
    val slides = remember(stats) { buildList {
        add(Slide.INTRO); add(Slide.TIME); add(Slide.TOP)
        if (stats.top.size > 1) add(Slide.RANKING)
        if (stats.genres.isNotEmpty()) add(Slide.GENRES)
        add(Slide.RHYTHM); add(Slide.DAYS); add(Slide.MONTHS); add(Slide.SUMMARY)
    } }
    var index by remember { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(index, paused) {
        if (paused) { progress.stop(); return@LaunchedEffect }
        if (index == slides.lastIndex) { progress.snapTo(1f); return@LaunchedEffect }
        val left = ((1f - progress.value) * SLIDE_MS).toInt().coerceAtLeast(1)
        progress.animateTo(1f, tween(left, easing = LinearEasing))
        progress.snapTo(0f)
        index++
    }
    fun go(to: Int) {
        if (to < 0 || to > slides.lastIndex) { if (to > slides.lastIndex) onDismiss(); return }
        scope.launch {
            progress.snapTo(0f)
            index = to
        }
    }

    val accent = SumikaColors.accent
    val slide = slides[index]
    val bg = remember(slide, accent) { slide.background(accent) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(
            Modifier
                .fillMaxSize()
                .background(bg)
                .pointerInput(slides.size) {
                    detectTapGestures(
                        onPress = { paused = true; tryAwaitRelease(); paused = false },
                        onTap = { o -> go(if (o.x < size.width / 3f) index - 1 else index + 1) },
                    )
                },
        ) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    slides.indices.forEach { i ->
                        val f = when { i < index -> 1f; i == index -> progress.value; else -> 0f }
                        Canvas(Modifier.weight(1f).height(3.dp)) {
                            drawRoundRect(Color.White.copy(alpha = 0.3f), cornerRadius = CornerRadius(2f, 2f))
                            drawRoundRect(Color.White, size = Size(size.width * f, size.height), cornerRadius = CornerRadius(2f, 2f))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(if (anime) R.string.wrapped_brand_anime else R.string.wrapped_brand_manga, stats.year),
                        color = Color.White.copy(alpha = 0.85f), fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, stringResource(R.string.wrapped_close), tint = Color.White) }
                }
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 28.dp), contentAlignment = Alignment.CenterStart) {
                    SlideContent(slide, stats, anime, cover)
                }
            }
        }
    }
}

private enum class Slide {
    INTRO, TIME, TOP, RANKING, GENRES, RHYTHM, DAYS, MONTHS, SUMMARY;

    fun background(accent: Color): Brush {
        val dark = Color(0xFF0B0B10)
        val (a, b) = when (this) {
            INTRO -> lerp(accent, dark, 0.15f) to lerp(accent, Color(0xFF2A0845), 0.6f)
            TIME -> Color(0xFF1B2A6B) to Color(0xFF0D0F2E)
            TOP -> lerp(accent, dark, 0.45f) to dark
            RANKING -> Color(0xFF113B33) to Color(0xFF07160F)
            GENRES -> Color(0xFF5A1E5E) to Color(0xFF1A0A24)
            RHYTHM -> Color(0xFF0F2F57) to Color(0xFF060E1C)
            DAYS -> Color(0xFF6B3A0E) to Color(0xFF1E1006)
            MONTHS -> Color(0xFF26364A) to Color(0xFF0B1118)
            SUMMARY -> lerp(accent, dark, 0.3f) to Color(0xFF09090C)
        }
        return Brush.verticalGradient(listOf(a, b))
    }
}

@Composable
private fun SlideContent(slide: Slide, s: WrappedStats, anime: Boolean, cover: (SeriesStat) -> Any?) {
    val res = LocalContext.current.resources
    val unit = if (anime) R.plurals.wrapped_episodes else R.plurals.wrapped_chapters
    when (slide) {
        Slide.INTRO -> Column {
            Icon(Icons.Outlined.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(40.dp))
            Spacer(Modifier.height(18.dp))
            Big(s.year.toString(), 88)
            Small(stringResource(if (anime) R.string.wrapped_intro_anime else R.string.wrapped_intro_manga))
        }
        Slide.TIME -> Column {
            Small(stringResource(if (anime) R.string.wrapped_time_anime else R.string.wrapped_time_manga))
            Spacer(Modifier.height(8.dp))
            Big(TimeFormat.duration(res, s.totalMillis), 54)
            Spacer(Modifier.height(24.dp))
            Stat(pluralStringResource(unit, s.items, s.items))
            Stat(pluralStringResource(R.plurals.wrapped_series, s.series, s.series))
            if (s.sources > 1) Stat(pluralStringResource(R.plurals.wrapped_sources, s.sources, s.sources))
        }
        Slide.TOP -> {
            val top = s.top.first()
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Small(stringResource(R.string.wrapped_top_title), center = true)
                Spacer(Modifier.height(18.dp))
                AsyncImage(
                    cover(top), null, contentScale = ContentScale.Crop,
                    modifier = Modifier.widthIn(max = 230.dp).fillMaxWidth(0.62f).aspectRatio(0.7f).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.1f)),
                )
                Spacer(Modifier.height(20.dp))
                Text(top.title, color = Color.White, fontWeight = FontWeight.Black, fontSize = 26.sp, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Small(TimeFormat.duration(res, top.millis) + " · " + pluralStringResource(unit, top.items, top.items), center = true)
            }
        }
        Slide.RANKING -> Column {
            Small(stringResource(R.string.wrapped_ranking_title))
            Spacer(Modifier.height(18.dp))
            s.top.forEachIndexed { i, t ->
                Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", color = Color.White, fontWeight = FontWeight.Black, fontSize = 26.sp, modifier = Modifier.width(34.dp))
                    AsyncImage(cover(t), null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp, 68.dp).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.1f)))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(TimeFormat.duration(res, t.millis), color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
                    }
                }
            }
        }
        Slide.GENRES -> Column {
            Small(stringResource(R.string.wrapped_genres_title))
            Spacer(Modifier.height(12.dp))
            Big(s.genres.first().first, 44)
            Spacer(Modifier.height(22.dp))
            val max = s.genres.first().second.toFloat()
            s.genres.forEach { (g, ms) ->
                Text(g, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Box(Modifier.padding(top = 4.dp, bottom = 10.dp).fillMaxWidth(ms / max).height(8.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.85f)))
            }
        }
        Slide.RHYTHM -> Column {
            Small(stringResource(R.string.wrapped_rhythm_title))
            Spacer(Modifier.height(8.dp))
            Big(stringResource(rhythmLabel(s.rhythm)), 44)
            Small(stringResource(R.string.wrapped_peak_hour, String.format(Locale.ROOT, "%02d:00", s.peakHour)))
            Spacer(Modifier.height(26.dp))
            Bars(s.hours, highlight = s.peakHour, height = 140)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("0", "6", "12", "18", "23").forEach { Text(it, color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp) }
            }
        }
        Slide.DAYS -> Column {
            Small(stringResource(R.string.wrapped_streak_title))
            Big(pluralStringResource(R.plurals.wrapped_days, s.longestStreak, s.longestStreak), 54)
            Spacer(Modifier.height(26.dp))
            Stat(pluralStringResource(R.plurals.wrapped_active_days, s.activeDays, s.activeDays))
            Spacer(Modifier.height(18.dp))
            Small(stringResource(R.string.wrapped_busiest_day))
            Text(
                s.busiestDay.format(DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH)) + " · " + TimeFormat.duration(res, s.busiestDayMillis),
                color = Color.White, fontWeight = FontWeight.Bold, fontSize = 22.sp,
            )
        }
        Slide.MONTHS -> Column {
            Small(stringResource(R.string.wrapped_months_title))
            val peak = s.months.indices.maxBy { s.months[it] }
            Big(java.time.Month.of(peak + 1).getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH), 48)
            Spacer(Modifier.height(26.dp))
            Bars(s.months, highlight = peak, height = 160)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                "JFMAMJJASOND".forEach { Text(it.toString(), color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp) }
            }
        }
        Slide.SUMMARY -> Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Color.White.copy(alpha = 0.1f)).padding(22.dp),
        ) {
            Text(stringResource(if (anime) R.string.wrapped_brand_anime else R.string.wrapped_brand_manga, s.year), color = Color.White, fontWeight = FontWeight.Black, fontSize = 22.sp)
            Spacer(Modifier.height(16.dp))
            Row {
                Column(Modifier.weight(1f)) {
                    Label(stringResource(R.string.wrapped_sum_time)); Value(TimeFormat.duration(res, s.totalMillis))
                    Label(stringResource(R.string.wrapped_sum_items)); Value(s.items.toString())
                    Label(stringResource(R.string.wrapped_sum_streak)); Value(pluralStringResource(R.plurals.wrapped_days, s.longestStreak, s.longestStreak))
                }
                Column(Modifier.weight(1f)) {
                    Label(stringResource(R.string.wrapped_sum_top))
                    s.top.take(3).forEachIndexed { i, t -> Text("${i + 1}. ${t.title}", color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    if (s.genres.isNotEmpty()) { Label(stringResource(R.string.wrapped_sum_genre)); Value(s.genres.first().first) }
                    Label(stringResource(R.string.wrapped_sum_rhythm)); Value(stringResource(rhythmLabel(s.rhythm)))
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.wrapped_footer), color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
        }
    }
}

private fun rhythmLabel(r: Rhythm) = when (r) {
    Rhythm.EARLY_BIRD -> R.string.wrapped_rhythm_early
    Rhythm.DAYTIME -> R.string.wrapped_rhythm_day
    Rhythm.EVENING -> R.string.wrapped_rhythm_evening
    Rhythm.NIGHT_OWL -> R.string.wrapped_rhythm_night
}

@Composable
private fun Bars(values: List<Long>, highlight: Int, height: Int) {
    val max = (values.maxOrNull() ?: 0L).coerceAtLeast(1L).toFloat()
    Canvas(Modifier.fillMaxWidth().height(height.dp)) {
        val gap = 3.dp.toPx()
        val w = (size.width - gap * (values.size - 1)) / values.size
        values.forEachIndexed { i, v ->
            val h = (v / max * size.height).coerceAtLeast(2.dp.toPx())
            drawRoundRect(
                if (i == highlight) Color.White else Color.White.copy(alpha = 0.35f),
                topLeft = Offset(i * (w + gap), size.height - h), size = Size(w, h), cornerRadius = CornerRadius(w / 3, w / 3),
            )
        }
    }
}

@Composable private fun Big(text: String, size: Int) =
    Text(text, color = Color.White, fontWeight = FontWeight.Black, fontSize = size.sp, lineHeight = (size * 1.05).sp)

@Composable private fun Small(text: String, center: Boolean = false) =
    Text(text, color = Color.White.copy(alpha = 0.8f), fontSize = 17.sp, fontWeight = FontWeight.Medium, textAlign = if (center) TextAlign.Center else TextAlign.Start)

@Composable private fun Stat(text: String) =
    Text(text, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 3.dp))

@Composable private fun Label(text: String) =
    Text(text, color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))

@Composable private fun Value(text: String) =
    Text(text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)

/** Home card that opens the Wrapped. */
@Composable
fun WrappedCard(stats: WrappedStats, onClick: () -> Unit) {
    val anime = stats.kind == ActivityEntity.KIND_ANIME
    val res = LocalContext.current.resources
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Slide.INTRO.background(SumikaColors.accent))
            .clickable(onClick = onClick)
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(30.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(if (anime) R.string.wrapped_brand_anime else R.string.wrapped_brand_manga, stats.year), color = Color.White, fontWeight = FontWeight.Black, fontSize = 18.sp)
            Text(stringResource(R.string.wrapped_card_body, TimeFormat.duration(res, stats.totalMillis)), color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
        }
    }
}

/**
 * Settings entries for the Wrapped, one for manga and one for anime. Stats are counted only when a row
 * is tapped, so the anime engine stays asleep until then.
 */
@Composable
fun WrappedRows() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = context.applicationContext as io.github.cascodombra.sumika.SumikaApplication
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val year = androidx.compose.runtime.remember { io.github.cascodombra.sumika.ui.home.wrappedYear() }
    var shown by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Pair<WrappedStats, Boolean>?>(null) }
    var empty by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    io.github.cascodombra.sumika.designsystem.components.GroupTitle(
        stringResource(R.string.wrapped_group, year),
        modifier = androidx.compose.ui.Modifier.padding(horizontal = 16.dp),
    )
    io.github.cascodombra.sumika.designsystem.components.NavigationRow(
        androidx.compose.material.icons.Icons.Outlined.AutoAwesome,
        stringResource(R.string.wrapped_brand_manga, year),
        stringResource(R.string.wrapped_row_sub_manga),
    ) {
        scope.launch { app.library.wrapped(year)?.let { shown = it to false } ?: run { empty = true } }
    }
    io.github.cascodombra.sumika.designsystem.components.NavigationRow(
        androidx.compose.material.icons.Icons.Outlined.AutoAwesome,
        stringResource(R.string.wrapped_brand_anime, year),
        stringResource(R.string.wrapped_row_sub_anime),
    ) {
        scope.launch { app.animeEngine().library.wrapped(year)?.let { shown = it to true } ?: run { empty = true } }
    }
    if (empty) {
        io.github.cascodombra.sumika.designsystem.components.GlassDialog(
            onDismissRequest = { empty = false },
            containerColor = io.github.cascodombra.sumika.designsystem.theme.SumikaColors.elevatedSurface,
            text = { Text(stringResource(R.string.wrapped_empty), color = io.github.cascodombra.sumika.designsystem.theme.SumikaColors.textPrimary) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { empty = false }) {
                    Text(stringResource(R.string.done), color = io.github.cascodombra.sumika.designsystem.theme.SumikaColors.accent)
                }
            },
        )
    }
    shown?.let { (stats, anime) ->
        WrappedScreen(stats, cover = {
            if (anime) io.github.cascodombra.sumika.image.animeCoverRequest(context, app.animeEngine().library.source(it.source ?: 0), it.thumbnailUrl)
            else io.github.cascodombra.sumika.image.coverRequest(context, app.library.source(it.source ?: 0), it.thumbnailUrl)
        }) { shown = null }
    }
}
