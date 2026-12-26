package io.github.cascodombra.sumika.ui.anime

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.github.cascodombra.sumika.data.info
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.AnimeEngine
import io.github.cascodombra.sumika.data.Airing
import io.github.cascodombra.sumika.data.AnimeEntity
import io.github.cascodombra.sumika.data.airingDays
import io.github.cascodombra.sumika.data.categoryLinkMap
import io.github.cascodombra.sumika.data.filterHiddenSeries
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.image.animeCoverRequest
import io.github.cascodombra.sumika.image.effectiveCover
import io.github.cascodombra.sumika.security.AppLock
import io.github.cascodombra.sumika.ui.common.CoverCard
import io.github.cascodombra.sumika.ui.common.CoverRow
import io.github.cascodombra.sumika.ui.common.MediaListRow
import io.github.cascodombra.sumika.ui.common.SectionHeader
import io.github.cascodombra.sumika.ui.format.TimeFormat
import io.github.cascodombra.sumika.ui.home.rememberHomeFeed
import io.github.cascodombra.sumika.ui.home.rememberIncognitoId
import io.github.cascodombra.sumika.ui.library.DayHeader
import io.github.cascodombra.sumika.ui.library.SubPage
import java.time.LocalDate
import java.time.ZoneId

/** An episode on its way, with the library series it belongs to. */
internal data class Upcoming(val anime: AnimeEntity, val airing: Airing)

internal class UpcomingState(val list: List<Upcoming>?, val now: Long, val failed: Boolean)

/**
 * The next episodes of [anime] (null: not read yet, or not known what must stay hidden). Nothing is read or asked
 * unless [wanted], and only while the page is on screen; in incognito what is on the phone is shown and nothing asked.
 */
@Composable
internal fun rememberUpcoming(anime: List<AnimeEntity>?, wanted: Boolean, tick: Int, track: suspend (suspend () -> Unit) -> Unit = { it() }): UpcomingState {
    val app = LocalContext.current.applicationContext as SumikaApplication
    if (!wanted) return remember { UpcomingState(null, 0, false) }
    val calendar = app.airing
    val data by calendar.data.collectAsStateWithLifecycle()
    val linked by remember { app.library.db.tracks().animeOnAniList() }.collectAsStateWithLifecycle(null)
    val private = rememberIncognitoId() != null
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var failed by remember { mutableStateOf(false) }
    var settled by remember { mutableStateOf(false) }
    val named = remember(anime, linked) {
        val byHand = linked?.associate { it.localId to it.remoteId }
        if (byHand == null) null else anime?.map { it to (byHand[it.id] ?: it.anilistId) }
    }
    val ids = remember(named) { named?.mapNotNullTo(HashSet<Int>()) { it.second } }
    val unnamed = remember(named) { named?.filter { it.second == null && it.first.status !in OVER }?.flatMap { (a, _) -> a.info().names.map { a.id to it } } }
    var done by remember { mutableIntStateOf(tick) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, ids, unnamed, tick, private) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            now = System.currentTimeMillis()
            calendar.load()
            if (ids == null || unnamed == null) return@repeatOnLifecycle
            if (private) { settled = true; return@repeatOnLifecycle }
            val force = tick != done
            done = tick
            if (force) track { failed = !calendar.update(ids, unnamed, true) } else failed = !calendar.update(ids, unnamed, false)
            now = System.currentTimeMillis()
            settled = true
        }
    }
    val list = remember(named, data) {
        val airing = data?.list?.groupBy { it.anilistId } ?: return@remember null
        // The same anime from two sources is one release.
        named?.filter { it.second != null }?.distinctBy { it.second }?.flatMap { (a, id) -> airing[id].orEmpty().map { Upcoming(a, it) } }
    }
    // Not "nothing scheduled" while the first answer is still on its way.
    val waiting = list != null && list.isEmpty() && !settled
    return remember(list, now, failed, waiting) { UpcomingState(list.takeUnless { waiting }, now, failed) }
}

/** Completed, publishing finished, cancelled. */
private val OVER = setOf(2, 4, 5)

private fun dayName(context: Context, day: LocalDate, today: LocalDate): String = when (day) {
    today -> context.getString(R.string.time_today)
    today.plusDays(1) -> context.getString(R.string.time_tomorrow)
    else -> TimeFormat.day(day, today)
}

/** Coming soon in Home: the next seven days, nearest first. */
@Composable
internal fun ComingSoonRow(upcoming: UpcomingState, engine: AnimeEngine) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    val today = java.time.Instant.ofEpochMilli(upcoming.now).atZone(zone).toLocalDate()
    Column {
        SectionHeader(stringResource(R.string.soon_title), stringResource(R.string.home_see_all)) { AnimeNav.libraryPage = AnimeLibraryPage.SOON }
        CoverRow(soonForHome(upcoming), key = { "${it.airing.anilistId}-${it.airing.episode}" }) { u ->
            val day = java.time.Instant.ofEpochMilli(u.airing.at).atZone(zone).toLocalDate()
            CoverCard(
                title = u.anime.title,
                cover = animeCoverRequest(context, engine.library.source(u.anime.source), effectiveCover(u.anime)),
                subtitle = stringResource(R.string.soon_episode, u.airing.episode),
                badge = if (day == today) TimeFormat.hour(context, u.airing.at) else if (day == today.plusDays(1)) stringResource(R.string.time_tomorrow) else TimeFormat.weekday(day),
                badgeAccent = day == today,
            ) { AnimeNav.openAnime = u.anime.id }
        }
    }
}

internal fun soonForHome(upcoming: UpcomingState): List<Upcoming> =
    upcoming.list.orEmpty().filter { it.airing.at - upcoming.now in 1..7L * 24 * 3_600_000 }.sortedBy { it.airing.at }.take(20)

/** Library › Coming soon: every episode with a date, day by day, in the time of the phone. */
@Composable
internal fun ComingSoonPage(engine: AnimeEngine) {
    val context = LocalContext.current
    val library = engine.library
    val rows by rememberHomeFeed("anime.library", library) { library.library() }
    val categories by rememberHomeFeed("anime.categories", library) { library.categories() }
    val linkList by rememberHomeFeed("anime.links", library) { library.categoryLinks() }
    val revealed by AppLock.hiddenRevealed.collectAsStateWithLifecycle()
    val anime = remember(rows, categories, linkList, revealed) {
        val links = linkList
        val all = categories
        when {
            revealed -> rows
            links == null || all == null -> null
            else -> rows?.let { filterHiddenSeries(it, categoryLinkMap(links, { l -> l.animeId }, { l -> l.categoryId }), all.filter { c -> c.hidden }.mapTo(HashSet()) { c -> c.id }, false) { r -> r.anime.id } }
        }?.map { it.anime }
    }
    var tick by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    val upcoming = rememberUpcoming(anime, wanted = true, tick) { block -> refreshing = true; try { block() } finally { refreshing = false } }
    val zone = ZoneId.systemDefault()
    val today = java.time.Instant.ofEpochMilli(upcoming.now).atZone(zone).toLocalDate()
    val days = remember(upcoming, zone) { upcoming.list?.let { list -> airingDays(list, upcoming.now, zone) { it.airing.at } } }
    BackHandler { AnimeNav.libraryPage = null }
    SubPage(stringResource(R.string.soon_title), onBack = { AnimeNav.libraryPage = null }, onRefresh = { tick++ }, refreshing = refreshing) {
        val nothing = upcoming.list.isNullOrEmpty()
        if (upcoming.failed && nothing) {
            // Not "nothing scheduled": that is not known.
            item(key = "failed") { EmptyState(stringResource(R.string.soon_failed_title), stringResource(R.string.soon_failed_body), icon = SumikaIcons.Calendar) }
            return@SubPage
        }
        if (upcoming.failed) item(key = "failed") {
            Text(stringResource(R.string.soon_failed), color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        if (days == null) {
            item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = SumikaColors.accent) }
            }
            return@SubPage
        }
        if (days.isEmpty()) item(key = "empty") {
            EmptyState(stringResource(R.string.soon_empty_title), stringResource(R.string.soon_empty_body), icon = SumikaIcons.Calendar)
        } else item(key = "note") {
            Text(stringResource(R.string.soon_note), color = SumikaColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        days.forEach { (day, list) ->
            item(key = "day-$day") { DayHeader(dayName(context, day, today)) }
            items(list, key = { "${it.airing.anilistId}-${it.airing.episode}" }) { u ->
                val hour = TimeFormat.hour(context, u.airing.at)
                MediaListRow(
                    cover = animeCoverRequest(context, library.source(u.anime.source), effectiveCover(u.anime)),
                    title = u.anime.title,
                    line1 = stringResource(R.string.soon_episode, u.airing.episode),
                    line2 = if (u.airing.at > upcoming.now) hour else stringResource(R.string.soon_aired, hour),
                    onClick = { AnimeNav.openAnime = u.anime.id },
                )
            }
        }
    }
}
