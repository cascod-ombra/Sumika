package io.github.cascodombra.sumika.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import java.util.Locale

@Composable
fun PublicScores(kind: String, anilist: Int?, percent: Int?, mal: Int?, mean: Double?) {
    if (anilist == null && mal == null) return
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Score("MAL", mean?.let { String.format(Locale.ENGLISH, "%.2f", it) }, Color(0xFF6C8CD5),
            mal?.let { "https://myanimelist.net/$kind/$it" })
        Score("AniList", percent?.let { "$it%" }, Color(0xFF3DB4F2),
            anilist?.let { "https://anilist.co/$kind/$it" })
    }
}

@Composable
private fun Score(name: String, value: String?, color: Color, url: String?) {
    val handler = LocalUriHandler.current
    Row(
        Modifier.clip(RoundedCornerShape(6.dp)).background(SumikaColors.cardSurface)
            .clickable(enabled = url != null) { url?.let { runCatching { handler.openUri(it) } } }
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, color = color, fontSize = 12.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.width(6.dp))
        Text(value ?: "N/A", color = SumikaColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}
