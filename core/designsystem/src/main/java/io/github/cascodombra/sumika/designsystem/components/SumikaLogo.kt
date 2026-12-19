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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import kotlinx.coroutines.delay

/**
 * Simbolo provvisorio di Sumika ("rifugio"): un tetto sopra un libro aperto. Disegnato a tratto,
 * si tinge col colore del tema.
 */
val SumikaMark: ImageVector by lazy {
    ImageVector.Builder("SumikaMark", 24.dp, 24.dp, 24f, 24f).apply {
        val stroke = SolidColor(Color.White)
        // Tetto.
        path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(3f, 10.5f)
            lineTo(12f, 3.5f)
            lineTo(21f, 10.5f)
        }
        // Libro aperto: due pagine che si incontrano al centro.
        path(stroke = stroke, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(12f, 20f)
            curveTo(10f, 18.6f, 7.6f, 18f, 5.5f, 18.2f)
            lineTo(5.5f, 11.8f)
            curveTo(7.6f, 11.6f, 10f, 12.2f, 12f, 13.6f)
            curveTo(14f, 12.2f, 16.4f, 11.6f, 18.5f, 11.8f)
            lineTo(18.5f, 18.2f)
            curveTo(16.4f, 18f, 14f, 18.6f, 12f, 20f)
            close()
            moveTo(12f, 13.6f)
            lineTo(12f, 20f)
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
