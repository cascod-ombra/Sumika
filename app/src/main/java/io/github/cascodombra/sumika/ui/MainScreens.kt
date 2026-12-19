package io.github.cascodombra.sumika.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.components.EmptyState
import io.github.cascodombra.sumika.designsystem.components.LocalBarInset
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.components.ScreenHeader
import io.github.cascodombra.sumika.designsystem.components.SectionTitle
import io.github.cascodombra.sumika.designsystem.components.SumikaLogo
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

private enum class HomeFilter(val label: Int) {
    ALL(R.string.home_filter_all), READING(R.string.home_filter_reading), NEW(R.string.home_filter_new)
}

/** Home: logo a sinistra, filtri a pillola, poi "continua a leggere" e gli ultimi aggiornamenti. */
@Composable
fun HomeScreen() {
    var filter by rememberSaveable { mutableStateOf(HomeFilter.ALL) }
    LazyColumn(contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp)) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SumikaLogo(30.dp)
                Spacer(Modifier.width(14.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(HomeFilter.entries) { f ->
                        PillChip(stringResource(f.label), filter == f) {
                            filter = if (filter == f && f != HomeFilter.ALL) HomeFilter.ALL else f
                        }
                    }
                }
            }
        }
        item {
            EmptyState(
                title = stringResource(R.string.home_empty_title),
                body = stringResource(R.string.home_empty_body),
                icon = Icons.Outlined.AutoStories,
            )
        }
    }
}

/** Esplora: ricerca in tutte le sorgenti e l'elenco delle sorgenti installate. */
@Composable
fun ExploreScreen(onOpenExtensions: () -> Unit) {
    LazyColumn(contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp)) {
        item { ScreenHeader(stringResource(R.string.tab_explore)) }
        item { SearchPill(stringResource(R.string.explore_search_hint)) }
        item { SectionTitle(stringResource(R.string.explore_sources)) }
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                EmptyState(
                    title = stringResource(R.string.explore_empty_title),
                    body = stringResource(R.string.explore_empty_body),
                    icon = Icons.Outlined.Extension,
                )
                Button(
                    onClick = onOpenExtensions,
                    colors = ButtonDefaults.buttonColors(containerColor = SumikaColors.accent, contentColor = SumikaColors.onAccent),
                ) {
                    Text(stringResource(R.string.explore_open_extensions), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/** Campo di ricerca bianco come in Hybris (angoli 8 dp, icona piena scura, testo grigio). */
@Composable
private fun SearchPill(hint: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .height(52.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = Color(0xFF121212), modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(12.dp))
        Text(hint, color = Color(0xFF535353), fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}

private enum class LibraryFilter(val label: Int) {
    ALL(R.string.library_filter_all),
    READING(R.string.library_filter_reading),
    DOWNLOADED(R.string.library_filter_downloaded),
    COMPLETED(R.string.library_filter_completed),
}

/** Libreria: filtri a pillola, righe fisse (Cronologia, Download, Categorie), poi le serie. */
@Composable
fun LibraryScreen() {
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    LazyColumn(contentPadding = PaddingValues(bottom = LocalBarInset.current + 24.dp)) {
        item { ScreenHeader(stringResource(R.string.tab_library)) }
        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 10.dp),
            ) {
                items(LibraryFilter.entries) { f ->
                    PillChip(stringResource(f.label), filter == f) { filter = f }
                }
            }
        }
        item {
            PinnedRow(Icons.Outlined.History, listOf(Color(0xFF4F2BD9), Color(0xFF9BB8F0)), stringResource(R.string.library_history), stringResource(R.string.library_history_sub))
            PinnedRow(Icons.Outlined.Download, listOf(Color(0xFF0B6B45), Color(0xFF1DB954)), stringResource(R.string.library_downloads), stringResource(R.string.library_downloads_sub))
            PinnedRow(Icons.Outlined.Category, listOf(Color(0xFFB0452B), Color(0xFFF5A35C)), stringResource(R.string.library_categories), stringResource(R.string.library_categories_sub))
        }
        item {
            EmptyState(
                title = stringResource(R.string.library_empty_title),
                body = stringResource(R.string.library_empty_body),
                icon = Icons.AutoMirrored.Outlined.LibraryBooks,
            )
        }
    }
}

/** Riga fissa della libreria come in Hybris: quadrato con gradiente e icona bianca, titolo e sottotitolo. */
@Composable
private fun PinnedRow(icon: ImageVector, colors: List<Color>, title: String, subtitle: String) {
    Row(
        Modifier.fillMaxWidth().clickable { }.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(4.dp)).background(Brush.linearGradient(colors)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(subtitle, color = SumikaColors.textSecondary, fontSize = 13.sp, maxLines = 1)
        }
    }
}
