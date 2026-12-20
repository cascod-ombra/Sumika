package io.github.cascodombra.sumika.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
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
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors

/** The logo of a source's extension, or a globe when it has none or it cannot be read. */
@Composable
fun SourceIcon(icon: String?) {
    var failed by remember(icon) { mutableStateOf(false) }
    Box(
        Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(SumikaColors.cardSurface),
        contentAlignment = Alignment.Center,
    ) {
        if (icon == null || failed) {
            Icon(Icons.Outlined.Public, null, tint = SumikaColors.textPrimary, modifier = Modifier.size(22.dp))
        } else {
            AsyncImage(model = icon, contentDescription = null, onError = { failed = true }, modifier = Modifier.size(32.dp))
        }
    }
}
