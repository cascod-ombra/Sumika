package io.github.cascodombra.sumika.designsystem.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/** Spazio occupato in basso dalla barra delle schede: le liste lo aggiungono in fondo. */
val LocalBarInset = compositionLocalOf { 0.dp }

/** How visible the title of a pinned header is: it leaves as the page scrolls under it, only the glass stays. */
val LocalHeaderFade = compositionLocalOf<() -> Float> { { 1f } }

/** Height of every page header, so the title never jumps from one page to the next. */
private val HeaderHeight = 56.dp

/** Room a [ScreenHeader] takes, its margin included: what a list under a pinned one leaves free. */
val ScreenHeaderSpace = HeaderHeight + 8.dp

/** Intestazione delle schede principali: titolo grande a sinistra, azioni a destra. Uguale in tutte le schede. */
@Composable
fun ScreenHeader(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    val fade = LocalHeaderFade.current
    Row(
        modifier.fillMaxWidth().padding(top = ScreenHeaderSpace - HeaderHeight).height(HeaderHeight).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            color = SumikaColors.textPrimary,
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).graphicsLayer { alpha = fade() },
        )
        actions()
    }
}

/**
 * Header of an inner page: back arrow, title and actions, at the same place on every page.
 * [inset] is the side padding of the list it sits in: the header ignores it.
 */
@Composable
fun PageHeader(
    title: String,
    backLabel: String,
    onBack: () -> Unit,
    inset: Dp = 0.dp,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier
            .layout { measurable, constraints ->
                val px = inset.roundToPx()
                val p = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + 2 * px, maxWidth = constraints.maxWidth + 2 * px))
                layout(constraints.maxWidth, p.height) { p.place(-px, 0) }
            }
            .padding(top = 8.dp)
            .height(HeaderHeight)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(SumikaIcons.Back, contentDescription = backLabel, tint = SumikaColors.textPrimary)
        }
        Spacer(Modifier.width(4.dp))
        Text(
            title, color = SumikaColors.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        actions()
    }
}

/** Titolo di sezione grande, come quelli della Home. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        color = SumikaColors.textPrimary,
        fontSize = 22.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.4).sp,
        modifier = modifier.padding(start = 16.dp, top = 26.dp, bottom = 12.dp),
    )
}

/** Titolo di un gruppo nelle impostazioni (o di una sezione in una pagina) con spiegazione breve. */
@Composable
fun GroupTitle(text: String, hint: String? = null, modifier: Modifier = Modifier) {
    Column(modifier.padding(top = 22.dp, bottom = 4.dp)) {
        Text(text, color = SumikaColors.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        if (hint != null) {
            Spacer(Modifier.height(2.dp))
            Text(hint, color = SumikaColors.textSecondary, fontSize = 13.sp)
        }
    }
}

/** Pillola di filtro: piena col colore del tema quando attiva, grigia altrimenti. [count] segue il nome, più tenue. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PillChip(label: String, selected: Boolean, onLongClick: (() -> Unit)? = null, count: Int? = null, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (selected) c.primary else c.onSurface.copy(alpha = 0.08f), label = "pill")
    val clickMod = if (onLongClick != null) {
        Modifier.combinedClickable(role = Role.Tab, onClick = onClick, onLongClick = onLongClick)
    } else {
        Modifier.clickable(role = Role.Tab, onClick = onClick)
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            // Unselected choices keep a thin edge so they read as buttons on any background.
            .then(if (selected) Modifier else Modifier.border(1.dp, c.onSurface.copy(alpha = 0.14f), RoundedCornerShape(50)))
            .then(clickMod)
            .padding(horizontal = 14.dp, vertical = 9.dp),
    ) {
        val color = if (selected) c.onPrimary else c.onSurface
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                append(label)
                if (count != null) withStyle(androidx.compose.ui.text.SpanStyle(color = color.copy(alpha = 0.8f), fontWeight = FontWeight.Medium)) { append("  $count") }
            },
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
        )
    }
}

/** Riga di categoria delle impostazioni: icona a contorno bianca, titolo, descrizione e freccia. */
@Composable
fun NavigationRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 16.dp,
    onClick: () -> Unit,
) = NavigationRow(
    leading = { Icon(icon, contentDescription = null, tint = SumikaColors.textPrimary, modifier = Modifier.size(24.dp)) },
    title = title,
    subtitle = subtitle,
    modifier = modifier,
    horizontalPadding = horizontalPadding,
    onClick = onClick,
)

/** Like [NavigationRow], with any leading content (for example a site logo). */
@Composable
fun NavigationRow(
    leading: @Composable () -> Unit,
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 16.dp,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = SumikaColors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrEmpty()) Text(subtitle, color = SumikaColors.textSecondary, fontSize = 13.sp)
        }
        Icon(SumikaIcons.Chevron, contentDescription = null, tint = SumikaColors.textSecondary)
    }
}

/** Stato vuoto al centro: titolo e spiegazione. */
@Composable
fun EmptyState(title: String, body: String, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (icon != null) {
            Box(
                Modifier.size(64.dp).clip(RoundedCornerShape(50)).background(SumikaColors.textPrimary.copy(alpha = 0.07f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = SumikaColors.accent, modifier = Modifier.size(30.dp))
            }
            Spacer(Modifier.height(16.dp))
        }
        Text(title, color = SumikaColors.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(body, color = SumikaColors.textSecondary, fontSize = 14.sp, textAlign = TextAlign.Center)
    }
}

/** One card on its own (the app in the settings, notices), same look as a [CardGroup]. */
@Composable
fun SoftCard(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(SumikaColors.cardSurface)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * Search box: a soft field in the card colour. [onSearch] runs on the keyboard's
 * search key; the clear button empties the text and calls [onClear].
 */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    onClear: () -> Unit = {},
    focus: androidx.compose.ui.focus.FocusRequester? = null,
) {
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    Row(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(SumikaColors.cardSurface)
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(SumikaIcons.Search, contentDescription = null, tint = SumikaColors.textSecondary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(hint, color = SumikaColors.textSecondary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            androidx.compose.foundation.text.BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = SumikaColors.textPrimary, fontSize = 16.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(SumikaColors.textPrimary),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { focusManager.clearFocus(); onSearch() }),
                modifier = Modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
            )
        }
        if (value.isNotEmpty()) {
            androidx.compose.material3.IconButton(onClick = { onValueChange(""); onClear() }) {
                Icon(SumikaIcons.Close, contentDescription = "Clear", tint = SumikaColors.textPrimary)
            }
        }
    }
}
