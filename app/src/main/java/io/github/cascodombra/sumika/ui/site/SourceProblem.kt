package io.github.cascodombra.sumika.ui.site

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.tachiyomi.network.SiteCheck
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What to show of a failure in a catalogue. A site check anywhere in the chain comes first: something can be done about it. */
fun errorText(e: Throwable): String {
    val chain = generateSequence(e) { it.cause }.take(20).toList()
    chain.firstOrNull { SiteCheck.find(it.message) != null }?.let { return it.message.orEmpty() }
    return chain.last().let { "${it.javaClass.simpleName}: ${it.message.orEmpty()}" }
}

/** Runs [retry] when the user comes back from [host] after settling its check, or signing in. */
@Composable
fun RetryAfterVisit(host: String?, retry: () -> Unit) {
    if (host == null) return
    val again by rememberUpdatedState(retry)
    val returns = SiteDoor.returnsFrom(host)
    var seen by remember(host) { mutableIntStateOf(returns) }
    LaunchedEffect(returns) { if (returns != seen) { seen = returns; again() } }
}

/** The check behind an error, if it is one that only the user can pass. */
@Composable
fun rememberSiteCheck(error: String?): SiteCheck? = remember(error) { SiteCheck.find(error) }

/**
 * A source that did not answer, on an otherwise empty page: what happened and the one thing to do about it.
 * When the site wants to see a person that is "Verify"; everything loads by itself on the way back.
 */
@Composable
fun SourceProblem(
    error: String,
    site: SiteLink?,
    onRetry: () -> Unit,
    accent: Color = SumikaColors.accent,
    onAccent: Color = SumikaColors.onAccent,
) {
    val check = rememberSiteCheck(error)
    RetryAfterVisit(check?.host ?: site?.url?.toHttpUrlOrNull()?.host, onRetry)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (check != null) {
            EmptyState(stringResource(R.string.site_check_title), stringResource(R.string.site_check_body, check.host), icon = SumikaIcons.Shield)
            MainButton(stringResource(R.string.site_check_verify), accent, onAccent) { SiteDoor.pass(check) }
            TextButton(onClick = onRetry) { Text(stringResource(R.string.update_retry), color = SumikaColors.textSecondary) }
        } else {
            EmptyState(stringResource(R.string.source_error_title), error, icon = SumikaIcons.Offline)
            MainButton(stringResource(R.string.update_retry), accent, onAccent, onRetry)
            if (site != null) TextButton(onClick = { site.open() }) { Text(stringResource(R.string.series_open_web), color = SumikaColors.textSecondary) }
        }
    }
}

@Composable
private fun MainButton(label: String, accent: Color, onAccent: Color, onClick: () -> Unit) {
    Button(onClick = onClick, colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = onAccent)) {
        Text(label, fontWeight = FontWeight.Bold)
    }
}

/** The same request in one line, where there is something else to look at. Draws nothing for any other [error]. */
@Composable
fun SiteCheckCard(error: String?, onRetry: () -> Unit, modifier: Modifier = Modifier, accent: Color = SumikaColors.accent, onAccent: Color = SumikaColors.onAccent) {
    val check = rememberSiteCheck(error) ?: return
    RetryAfterVisit(check.host, onRetry)
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(SumikaColors.cardSurface).padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(SumikaIcons.Shield, null, tint = accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.site_check_line, check.host), color = SumikaColors.textPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(10.dp))
        MainButton(stringResource(R.string.site_check_verify), accent, onAccent) { SiteDoor.pass(check) }
    }
}
