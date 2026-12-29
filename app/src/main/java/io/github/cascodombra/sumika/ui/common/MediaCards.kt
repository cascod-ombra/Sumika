package io.github.cascodombra.sumika.ui.common

import io.github.cascodombra.sumika.designsystem.components.tintedGlass
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import kotlin.math.roundToInt

/**
 * Cover card shared by manga and anime: 2:3 cover, optional badge in the corner, optional line at the foot
 * for how much of the series is done ([progress], 0 to 1), title and an optional second line. Used by the library grid, the Home rows and search results.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CoverCard(
    title: String,
    cover: Any?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    badge: String? = null,
    badgeAccent: Boolean = false,
    progress: Float? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val done = progress?.let { stringResource(R.string.cover_progress, if (it >= 1f) 100 else (it * 100).roundToInt().coerceIn(1, 99)) }
    Column(modifier.then(if (done != null) Modifier.semantics { stateDescription = done } else Modifier).combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        Box(Modifier.clip(RoundedCornerShape(12.dp))) {
            AsyncImage(
                model = cover,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .background(SumikaColors.cardSurface),
            )
            if (progress != null) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp).background(SumikaColors.background.copy(alpha = 0.72f))) {
                    // One chapter of a thousand still shows past the round corner, and one left does not look like none.
                    Box(Modifier.widthIn(min = 14.dp).fillMaxWidth(if (progress < 1f) progress.coerceAtMost(0.9f) else 1f).fillMaxHeight().background(SumikaColors.accent))
                }
            }
            if (badge != null) {
                Text(
                    badge,
                    color = if (badgeAccent) SumikaColors.onAccent else SumikaColors.textPrimary,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .padding(6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (badgeAccent) SumikaColors.accent else SumikaColors.elevatedSurface)
                        // Without an edge a white badge is lost on a white cover.
                        .border(1.dp, (if (badgeAccent) SumikaColors.onAccent else SumikaColors.textPrimary).copy(alpha = 0.16f), RoundedCornerShape(50))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(title, color = SumikaColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 16.sp)
        if (subtitle != null) {
            Text(subtitle, color = SumikaColors.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Section title with an optional "See all" arrow, as in the Hybris Home. */
@Composable
fun SectionHeader(title: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onAction != null) Modifier.clickable(onClick = onAction) else Modifier)
            .padding(start = 16.dp, end = 8.dp, top = 22.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = SumikaColors.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (action != null) Text(action, color = SumikaColors.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        if (onAction != null) Icon(SumikaIcons.Chevron, null, tint = SumikaColors.textSecondary)
    }
}

/** Horizontal row of cover cards. */
@Composable
fun <T> CoverRow(items: List<T>, key: (T) -> Any, width: Dp = 116.dp, card: @Composable (T) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
        items(items.size, key = { key(items[it]) }) { i -> Box(Modifier.width(width)) { card(items[i]) } }
    }
}

/**
 * List row with a small cover: used by History, Updates and Downloads. [trailing] is an optional
 * action at the end (remove, download...).
 */
@Composable
fun MediaListRow(
    cover: Any?,
    title: String,
    line1: String?,
    line2: String?,
    onClick: () -> Unit,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = cover,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(width = 54.dp, height = 78.dp).clip(RoundedCornerShape(6.dp)).background(SumikaColors.cardSurface),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = SumikaColors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line1 != null) Text(line1, color = SumikaColors.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line2 != null) Text(line2, color = SumikaColors.textSecondary.copy(alpha = 0.8f), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) trailing()
    }
}

/**
 * The large "Continue" card, first thing in Home: the whole cover on a pane of glass in the cover's main
 * colour (if "Cover colours" is on), title, where you are, how far along it is and a button that says what a tap does.
 * The card is one single target: the button only names it.
 */
@Composable
fun ContinueCard(
    cover: Any?,
    color: Color,
    title: String,
    line1: String,
    line2: String?,
    progress: Float?,
    icon: ImageVector,
    action: String,
    onClick: () -> Unit,
) {
    // On a small screen, or with large text, the cover leaves more room to the words.
    val screen = LocalConfiguration.current
    val room = screen.screenWidthDp / screen.fontScale
    val coverWidth = if (room < 260) 88.dp else if (room < 350) 108.dp else 128.dp
    val coverHeight = coverWidth * 1.5f
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(SumikaColors.cardSurface)
            .tintedGlass(RoundedCornerShape(20.dp), color.copy(alpha = 0.42f))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = cover,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(coverWidth, coverHeight).clip(RoundedCornerShape(12.dp)).background(SumikaColors.darkSurface),
        )
        Spacer(Modifier.width(16.dp))
        // As tall as the cover, taller when the text is large: the button stays at the bottom.
        Column(Modifier.weight(1f).heightIn(min = coverHeight), verticalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text(title, color = SumikaColors.textPrimary, fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Text(line1, color = SumikaColors.textPrimary.copy(alpha = 0.85f), fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (line2 != null) Text(line2, color = SumikaColors.textPrimary.copy(alpha = 0.7f), fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Column(Modifier.padding(top = 10.dp)) {
                if (progress != null) {
                    Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)).background(SumikaColors.textPrimary.copy(alpha = 0.2f))) {
                        Box(Modifier.fillMaxWidth(progress).fillMaxHeight().clip(RoundedCornerShape(50)).background(color))
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp).tintedGlass(RoundedCornerShape(18.dp), color.copy(alpha = 0.45f)).padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (room >= 260) {
                        Icon(icon, contentDescription = null, tint = SumikaColors.textPrimary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(action, color = SumikaColors.textPrimary, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/**
 * Series title at the bottom of the cover header. When the background does not show the whole cover
 * (wide screens crop it, anime often use a still instead) the cover is drawn whole next to the title.
 */
@Composable
fun HeaderTitle(title: String, cover: Any?, showCover: Boolean, fontSize: androidx.compose.ui.unit.TextUnit, modifier: Modifier = Modifier) {
    val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600
    androidx.compose.foundation.layout.Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        if (showCover && cover != null) {
            coil3.compose.AsyncImage(
                model = cover,
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier
                    .size(if (wide) 150.dp else 104.dp, if (wide) 220.dp else 152.dp)
                    .then(androidx.compose.ui.Modifier.shadow(12.dp, RoundedCornerShape(12.dp)))
                    .clip(RoundedCornerShape(12.dp))
                    .background(SumikaColors.cardSurface),
            )
            androidx.compose.foundation.layout.Spacer(Modifier.width(16.dp))
        }
        Text(
            title,
            color = SumikaColors.textPrimary,
            fontSize = fontSize,
            fontWeight = FontWeight.Black,
            lineHeight = fontSize * 1.12f,
            maxLines = 3,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
