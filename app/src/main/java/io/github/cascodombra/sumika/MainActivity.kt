package io.github.cascodombra.sumika

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import io.github.cascodombra.sumika.designsystem.components.LogoState
import io.github.cascodombra.sumika.designsystem.theme.SumikaTheme
import io.github.cascodombra.sumika.designsystem.theme.ThemeState
import io.github.cascodombra.sumika.ui.SumikaApp

class MainActivity : ComponentActivity() {
    /** Set when the "new chapters" notification is tapped: the app opens the Updates page. */
    private val openUpdates = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeState.light = AppPrefs.lightTheme(this)
        applySystemBars()
        super.onCreate(savedInstanceState)
        handleLogin(intent)
        ThemeState.choice = AppPrefs.theme(this)
        ThemeState.coverColors = AppPrefs.coverColors(this)
        LogoState.color = AppPrefs.logo(this)
        io.github.cascodombra.sumika.ui.settings.applySecureScreen(window, AppPrefs.secureScreen(this))
        openUpdates.value = intent?.getBooleanExtra(EXTRA_OPEN_UPDATES, false) == true
        // Il logo all'avvio solo a un vero avvio, non dopo una rotazione o un cambio di lingua.
        val showSplash = savedInstanceState == null
        setContent {
            androidx.compose.runtime.LaunchedEffect(ThemeState.light) { applySystemBars() }
            SumikaTheme {
                SumikaApp(
                    showSplash = showSplash,
                    openUpdates = openUpdates.value,
                    onUpdatesOpened = { openUpdates.value = false },
                )
            }
        }
    }

    // Folder sync (if the user set one up): pull other devices' progress on opening, push ours on leaving.
    override fun onStart() {
        super.onStart()
        io.github.cascodombra.sumika.backup.FolderSync.schedule(this)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) io.github.cascodombra.sumika.backup.FolderSync.schedule(this)
    }

    /** Dark status bar icons on the white theme, light ones on the black theme. */
    private fun applySystemBars() {
        val clear = android.graphics.Color.TRANSPARENT
        val style = if (ThemeState.light) androidx.activity.SystemBarStyle.light(clear, clear) else androidx.activity.SystemBarStyle.dark(clear)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        // The system launch screen is drawn before the app runs: tell Android which one to use next time.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            splashScreen.setSplashScreenTheme(if (ThemeState.light) R.style.Theme_Sumika_Light else R.style.Theme_Sumika)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLogin(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_UPDATES, false)) openUpdates.value = true
    }

    private fun handleLogin(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW) return
        val callback = intent.dataString ?: return
        intent.data = null
        (application as SumikaApplication).tracking.finish(callback)
    }

    companion object {
        const val EXTRA_OPEN_UPDATES = "open_updates"
    }
}
