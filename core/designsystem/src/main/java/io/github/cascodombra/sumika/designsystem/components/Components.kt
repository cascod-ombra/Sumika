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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/** Spazio occupato in basso dalla barra delle schede: le liste lo aggiungono in fondo. */
val LocalBarInset = compositionLocalOf { 0.dp }

/**
 * Intestazione delle schede principali: titolo grande a sinistra, azioni e logo in alto a destra.
 * Uguale in tutte le schede.
 */
@Composable
fun ScreenHeader(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            color = SumikaColors.textPrimary,
            fontSize = 26.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp,
            modifier = Modifier.weight(1f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            actions()
            SumikaLogo(28.dp, Modifier.padding(start = 6.dp, end = 4.dp))
        }
    }
}

/** Intestazione di una pagina interna: freccia indietro e titolo. */
@Composable
fun PageHeader(title: String, backLabel: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = backLabel, tint = SumikaColors.textPrimary)
        }
        Spacer(Modifier.width(4.dp))
        Text(title, color = SumikaColors.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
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

/** Pillola di filtro: piena col colore del tema quando attiva, grigia altrimenti. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PillChip(label: String, selected: Boolean, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (selected) c.primary else c.onSurface.copy(alpha = 0.12f), label = "pill")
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
            .then(if (selected) Modifier else Modifier.border(1.dp, c.onSurface.copy(alpha = 0.22f), RoundedCornerShape(50)))
            .then(clickMod)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) c.onPrimary else c.onSurface,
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
            if (subtitle != null) Text(subtitle, color = SumikaColors.textSecondary, fontSize = 13.sp)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = SumikaColors.textSecondary)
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

/** Card a pieno colore tenue (scheda dell'app nelle impostazioni, avvisi). */
@Composable
fun SoftCard(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SumikaColors.textPrimary.copy(alpha = 0.07f))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * Search box in the Hybris style: white pill, dark icon and text. [onSearch] runs on the keyboard's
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
) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    Row(
        modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (io.github.cascodombra.sumika.designsystem.theme.ThemeState.light) SumikaColors.cardSurface else SumikaColors.textPrimary)
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = Color(0xFF121212), modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(hint, color = Color(0xFF535353), fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            androidx.compose.foundation.text.BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = Color(0xFF121212), fontSize = 16.sp, fontWeight = FontWeight.Medium),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Color(0xFF121212)),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { focus.clearFocus(); onSearch() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            androidx.compose.material3.IconButton(onClick = { onValueChange(""); onClear() }) {
                Icon(Icons.Filled.Close, contentDescription = "Clear", tint = Color(0xFF121212))
            }
        }
    }
}
