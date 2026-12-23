package io.github.cascodombra.sumika

import io.github.cascodombra.sumika.designsystem.theme.ThemeChoice
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.fragment.app.FragmentActivity
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.cascodombra.sumika.anime.tv.AwakeLifecycle
import io.github.cascodombra.sumika.designsystem.theme.SumikaTheme
import io.github.cascodombra.sumika.designsystem.theme.ThemeState
import io.github.cascodombra.sumika.data.Incognito
import io.github.cascodombra.sumika.security.AppLock
import io.github.cascodombra.sumika.ui.anime.AnimeNav
import io.github.cascodombra.sumika.ui.SumikaApp
import io.github.cascodombra.sumika.ui.security.LockScreen
import io.github.cascodombra.sumika.ui.settings.applySecureScreen

class MainActivity : FragmentActivity() {
    /** Set when the "new chapters" notification is tapped: the app opens the Updates page. */
    private val openUpdates = mutableStateOf(false)

    override fun onCreate(state: Bundle?) {
        if (AppPrefs.takeOldIncognito(this)) Incognito.set(true)
        // Android closed the app during an incognito session: the pages left open belong to it and must not come back.
        val savedInstanceState = state?.takeUnless { it.getBoolean(STATE_INCOGNITO) && !Incognito.on }
        ThemeState.systemDark = nightMode(resources.configuration)
        AppPrefs.loadTheme(this)
        applySystemBars()
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) AppLock.reattachIfNeeded(this)
        AppLock.onForegroundCheck()
        handleLogin(intent)
        ThemeState.coverColors = AppPrefs.coverColors(this)
        applySecureScreen(window, AppPrefs.secureScreen(this) || AppLock.locked.value)
        openUpdates.value = intent?.getBooleanExtra(EXTRA_OPEN_UPDATES, false) == true
        // Show the launch logo only on a real start when unlocked, never after rotation or while locked.
        val showSplashOnStart = savedInstanceState == null && !AppLock.locked.value
        setContent(
            // Goes on with the phone locked while a television plays, see AwakeLifecycle.
            parent = window.decorView.createLifecycleAwareWindowRecomposer(lifecycle = AwakeLifecycle(this).lifecycle),
        ) {
            val locked by AppLock.locked.collectAsStateWithLifecycle()
            val lockError by AppLock.lockError.collectAsStateWithLifecycle()
            val stateHolder = rememberSaveableStateHolder()
            val showSplash by rememberSaveable { mutableStateOf(showSplashOnStart) }
            LaunchedEffect(ThemeState.choice) { applySystemBars() }
            LaunchedEffect(locked) {
                applySecureScreen(window, AppPrefs.secureScreen(this@MainActivity) || locked)
            }
            SumikaTheme {
                if (locked) {
                    LockScreen(errorMessage = lockError, onUnlock = { AppLock.unlock(this@MainActivity) })
                } else {
                    stateHolder.SaveableStateProvider("sumika_app") {
                        SumikaApp(
                            showSplash = showSplash,
                            openUpdates = openUpdates.value,
                            onUpdatesOpened = { openUpdates.value = false },
                        )
                    }
                }
            }
        }
    }

    // Folder sync (if the user set one up): pull other devices' progress on opening, push ours on leaving.
    override fun onStart() {
        super.onStart()
        AppLock.onForegroundCheck()
        io.github.cascodombra.sumika.backup.FolderSync.schedule(this)
    }

    override fun onResume() {
        super.onResume()
        guardRecents(leaving = false)
        (application as SumikaApplication).onOpened()
        AppLock.refreshAvailability(this)
        if (AppLock.consumeAutoPrompt()) {
            AppLock.unlock(this)
        }
    }

    override fun onPause() {
        guardRecents(leaving = true)
        super.onPause()
    }

    /**
     * With the app lock on, the recent-apps card must not show the library or a page: Android takes
     * that picture as the app goes away, before onStop. On Android 13+ the picture is simply turned
     * off; on older versions the window is marked secure while leaving and released on return.
     * Picture-in-picture is left alone, or the small video window would turn black.
     */
    private fun guardRecents(leaving: Boolean) {
        val lockOn = AppPrefs.appLockEnabled(this)
        if (Build.VERSION.SDK_INT >= 33) {
            setRecentsScreenshotEnabled(!lockOn)
        } else if (leaving) {
            if (lockOn && !isInPictureInPictureMode && !isChangingConfigurations) applySecureScreen(window, true)
        } else {
            applySecureScreen(window, AppPrefs.secureScreen(this) || AppLock.locked.value)
        }
    }

    override fun onStop() {
        if (!isChangingConfigurations && !isInPictureInPictureMode) {
            AppLock.onActivityStopping(window, AppPrefs.secureScreen(this))
            io.github.cascodombra.sumika.backup.FolderSync.schedule(this)
        }
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        AppLock.onWindowFocusChanged(hasFocus)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_INCOGNITO, Incognito.on)
    }

    override fun onDestroy() {
        // Closed for good (swiped away or left with Back) while a download or a job keeps the process alive.
        if (isFinishing && Incognito.on) {
            Incognito.set(false)
            // The pages of the anime side outlive the activity: left open, they would start again outside the session.
            AnimeNav.reset()
        }
        AppLock.onActivityDestroyed(isChangingConfigurations)
        super.onDestroy()
    }

    /** Dark status bar icons on the light themes, light ones on the dark themes. */
    private fun applySystemBars() {
        val clear = android.graphics.Color.TRANSPARENT
        val style = if (ThemeState.light) androidx.activity.SystemBarStyle.light(clear, clear) else androidx.activity.SystemBarStyle.dark(clear)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        // The system launch screen is drawn before the app runs: tell Android which one to use next time.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            splashScreen.setSplashScreenTheme(
                when (ThemeState.choice) {
                    ThemeChoice.DARK -> R.style.Theme_Sumika
                    ThemeChoice.INDIGO -> R.style.Theme_Sumika_Indigo
                    ThemeChoice.PLUM -> R.style.Theme_Sumika_Plum
                    ThemeChoice.WHITE -> R.style.Theme_Sumika_Light
                    ThemeChoice.PINK -> R.style.Theme_Sumika_Pink
                    ThemeChoice.GREEN -> R.style.Theme_Sumika_Green
                },
            )
        }
    }

    private fun nightMode(c: android.content.res.Configuration): Boolean =
        c.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** Day and night change without restarting the activity, so an open page or video is not lost. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        ThemeState.systemDark = nightMode(newConfig)
        // After a rotation (the player turns the phone) Android goes back to the bar icons of the theme the
        // activity started with: white on a light page if the theme was changed in the meantime. Setting the
        // value it already has is ignored, so it goes through the opposite one, once the rotation is applied.
        window.decorView.post {
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).run {
                isAppearanceLightStatusBars = !ThemeState.light
                isAppearanceLightNavigationBars = !ThemeState.light
                isAppearanceLightStatusBars = ThemeState.light
                isAppearanceLightNavigationBars = ThemeState.light
            }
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
        private const val STATE_INCOGNITO = "incognito"
    }
}
