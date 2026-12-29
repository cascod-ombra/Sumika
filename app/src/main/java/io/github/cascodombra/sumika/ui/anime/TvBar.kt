package io.github.cascodombra.sumika.ui.anime

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.tv.TvKeeper
import io.github.cascodombra.sumika.data.Incognito
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.security.AppLock

internal val TvBarHeight = 56.dp

/** What a television plays while its page is closed, just above the tabs. [onOpen] null = its page cannot be opened. */
@Composable
internal fun TvBar(now: TvKeeper.Shown, onOpen: (() -> Unit)?, modifier: Modifier) {
    val app = LocalContext.current.applicationContext as SumikaApplication
    val revealed by AppLock.hiddenRevealed.collectAsState()
    // Null until known: a hidden series must not show even for a moment. The keeper holds the engine asked for here.
    val hidden by remember { app.animeEngine().library.hiddenSeries() }.collectAsState(null)
    val incognito by Incognito.session.collectAsState()
    // Watched in an incognito that has ended since: the app no longer knows of it.
    val forgotten = now.privateSession != null && now.privateSession != incognito?.id
    val title = now.title?.takeIf { !forgotten && (revealed || hidden?.contains(now.animeId) == false) }
    Row(
        modifier.fillMaxWidth().height(TvBarHeight).clickable(enabled = onOpen != null, role = Role.Button) { onOpen?.invoke() }.padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(SumikaIcons.Tv, null, tint = SumikaColors.accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
            Text(
                stringResource(R.string.player_tv_on, now.television), color = SumikaColors.textPrimary, fontSize = 14.sp, lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (title != null) Text(
                title + " · " + now.episode.orEmpty(), color = SumikaColors.textSecondary, fontSize = 13.sp, lineHeight = 16.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = TvKeeper::togglePlay, modifier = Modifier.size(48.dp)) {
            Icon(
                if (now.playing) SumikaIcons.Pause else SumikaIcons.Play, stringResource(if (now.playing) R.string.player_pause else R.string.player_play),
                tint = SumikaColors.textPrimary, modifier = Modifier.size(22.dp),
            )
        }
        IconButton(onClick = TvKeeper::stop, modifier = Modifier.size(48.dp)) {
            Icon(SumikaIcons.Stop, stringResource(R.string.player_tv_stop), tint = SumikaColors.textPrimary, modifier = Modifier.size(22.dp))
        }
    }
}
