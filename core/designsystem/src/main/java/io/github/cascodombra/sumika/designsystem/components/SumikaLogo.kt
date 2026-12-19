package io.github.cascodombra.sumika.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import kotlinx.coroutines.delay

/**
 * Simbolo di Sumika ("rifugio"): un tetto pieno sopra un libro aperto pieno, con lo spazio della
 * rilegatura al centro. Si tinge col colore del tema.
 */
val SumikaMark: ImageVector by lazy {
    ImageVector.Builder("SumikaMark", 24.dp, 24.dp, 24f, 24f).apply {
        val fill = SolidColor(Color.White)
        // Tetto: una "V" rovesciata spessa.
        path(fill = fill) {
            moveTo(12f, 2.6f)
            lineTo(22.4f, 10.6f)
            lineTo(20.6f, 12.3f)
            lineTo(12f, 5.7f)
            lineTo(3.4f, 12.3f)
            lineTo(1.6f, 10.6f)
            close()
        }
        // Pagina sinistra.
        path(fill = fill) {
            moveTo(11.2f, 13.2f)
            curveTo(9.3f, 12f, 7.2f, 11.5f, 5f, 11.6f)
            lineTo(5f, 18.6f)
            curveTo(7.2f, 18.5f, 9.3f, 19f, 11.2f, 20.3f)
            close()
        }
        // Pagina destra.
        path(fill = fill) {
            moveTo(12.8f, 13.2f)
            curveTo(14.7f, 12f, 16.8f, 11.5f, 19f, 11.6f)
            lineTo(19f, 18.6f)
            curveTo(16.8f, 18.5f, 14.7f, 19f, 12.8f, 20.3f)
            close()
        }
    }.build()
}

/** Logo tinto col colore del tema (nel tema Adattivo segue la copertina come il resto dell'app). */
@Composable
fun SumikaLogo(size: Dp, modifier: Modifier = Modifier) {
    Image(
        SumikaMark,
        contentDescription = "Sumika",
        colorFilter = ColorFilter.tint(SumikaColors.accent),
        modifier = modifier.size(size),
    )
}

/**
 * Logo per circa un secondo all'apertura: compare con un leggero ingrandimento e poi sfuma.
 * [onDone] lo toglie dalla composizione.
 */
@Composable
fun LaunchSplash(onDone: () -> Unit) {
    val scale = remember { Animatable(0.82f) }
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        scale.animateTo(1f, tween(450, easing = FastOutSlowInEasing))
        delay(250)
        alpha.animateTo(0f, tween(300))
        onDone()
    }
    Box(
        Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }.background(SumikaColors.background),
        contentAlignment = Alignment.Center,
    ) {
        SumikaLogo(96.dp, Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value })
    }
}
