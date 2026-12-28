package io.github.cascodombra.sumika.ui.common

import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/** The logo of a source's extension, or a globe when it has none or it cannot be read. */
@Composable
fun SourceIcon(icon: String?, size: Dp = 32.dp, background: Color = SumikaColors.cardSurface) {
    var failed by remember(icon) { mutableStateOf(false) }
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size / 4)).background(if (icon == null || failed) background else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        if (icon == null || failed) {
            Icon(SumikaIcons.Puzzle, null, tint = SumikaColors.textPrimary, modifier = Modifier.size(size * 0.6f))
        } else {
            AsyncImage(model = icon, contentDescription = null, onError = { failed = true }, modifier = Modifier.size(size))
        }
    }
}
