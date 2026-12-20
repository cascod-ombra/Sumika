package io.github.cascodombra.sumika

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.cascodombra.sumika.designsystem.theme.SumikaTheme
import io.github.cascodombra.sumika.designsystem.components.LogoState
import io.github.cascodombra.sumika.designsystem.theme.ThemeState
import io.github.cascodombra.sumika.ui.SumikaApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        ThemeState.choice = AppPrefs.theme(this)
        ThemeState.coverColors = AppPrefs.coverColors(this)
        LogoState.color = AppPrefs.logo(this)
        // Il logo all'avvio solo a un vero avvio, non dopo una rotazione o un cambio di lingua.
        val showSplash = savedInstanceState == null
        setContent {
            SumikaTheme {
                SumikaApp(showSplash = showSplash)
            }
        }
    }
}
