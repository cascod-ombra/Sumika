package io.github.cascodombra.sumika

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import io.github.cascodombra.sumika.image.SourceCallFactory
import io.github.cascodombra.sumika.image.buildImageLoader
import io.github.cascodombra.sumika.data.Library
import io.github.cascodombra.sumika.data.LibraryUpdater
import io.github.cascodombra.sumika.download.Downloads
import io.github.cascodombra.sumika.work.UpdateScheduler
import io.github.cascodombra.sumika.data.ScoreClient
import io.github.cascodombra.sumika.extension.ExtensionManager
import io.github.cascodombra.sumika.sourceapi.SourceRuntime
import io.github.cascodombra.sumika.update.AppUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** How long the anime engine stays after switching to Manga: back-and-forth switches reuse it. */
private const val ANIME_GRACE_MS = 3 * 60_000L

/** User-Agent da browser mobile: molti siti rifiutano client che si dichiarano come app. */
private fun browserUserAgent(chromeMajor: Int) =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chromeMajor.0.0.0 Mobile Safari/537.36"

private const val DEFAULT_CHROME = 131

/**
 * Chrome version of the phone's own WebView. A site check done in the WebView is then answered and used
 * with the same version. Read from the package, which does not load the WebView itself.
 */
internal fun chromeMajor(webViewVersion: String?): Int =
    webViewVersion?.substringBefore('.')?.toIntOrNull()?.takeIf { it in 100..400 } ?: DEFAULT_CHROME

/** Oggetti che vivono quanto il processo: client HTTP, aggiornamento dall'app ed estensioni. */
class SumikaApplication : Application(), SingletonImageLoader.Factory {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    val tracking by lazy { io.github.cascodombra.sumika.tracking.Accounts(this) }
    val updater: AppUpdater by lazy { AppUpdater(this, http, appScope) }

    val extensions: ExtensionManager by lazy { ExtensionManager(this, appScope) }

    val library: Library by lazy { Library(this, extensions) }

    val scores: ScoreClient by lazy { ScoreClient(http) }

    val libraryUpdater: LibraryUpdater by lazy { LibraryUpdater(library, this) }

    val downloads: Downloads by lazy { Downloads(this) }

    private val userAgent: String by lazy {
        browserUserAgent(chromeMajor(runCatching { android.webkit.WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()))
    }

    /** Dates of the next episodes: nothing is read or asked until the anime side shows them. */
    internal val airing by lazy { io.github.cascodombra.sumika.data.AiringCalendar(this, http, library.db) }

    /** Anime engine: stays null in manga mode. */
    @Volatile
    private var anime: io.github.cascodombra.sumika.anime.AnimeEngine? = null
    private val animeHold = io.github.cascodombra.sumika.anime.EngineHold()

    /** Image downloads through each source's client; anime sources only while the engine runs. */
    private val coverCalls by lazy {
        io.github.cascodombra.sumika.image.SourceCallFactory({ SourceRuntime.network.client }) { id ->
            (extensions.source(id) as? eu.kanade.tachiyomi.source.online.HttpSource)?.client
                ?: (anime?.extensions?.animeSource(id) as? eu.kanade.tachiyomi.animesource.online.AnimeHttpSource)?.client
        }
    }

    /** The anime side, created on first use (see AnimeEngine): never touched in Manga mode. */
    fun animeEngine(): io.github.cascodombra.sumika.anime.AnimeEngine =
        anime ?: synchronized(this) {
            anime ?: io.github.cascodombra.sumika.anime.AnimeEngine(this, library.db).also { anime = it; animeAlive.value = true }
        }

    /** True while the anime engine exists: screens kept for a quick way back to Anime are dropped when it goes. */
    val animeEngineAlive: kotlinx.coroutines.flow.StateFlow<Boolean> get() = animeAlive
    private val animeAlive = kotlinx.coroutines.flow.MutableStateFlow(false)
    private var animeReleaseJob: kotlinx.coroutines.Job? = null

    /** True only while the anime engine exists (for checks and tests). */
    val animeEngineRunning: Boolean get() = anime != null

    fun holdAnimeEngine() {
        animeHold.hold()
    }

    suspend fun unholdAnimeEngine() {
        val isAnime = io.github.cascodombra.sumika.mode.ModeStore.get(this) == ContentMode.ANIME
        if (animeHold.unhold(isAnime)) {
            releaseAnimeNow()
        }
    }

    suspend fun <T> withAnimeEngineHold(block: suspend (io.github.cascodombra.sumika.anime.AnimeEngine) -> T): T {
        holdAnimeEngine()
        return try {
            block(animeEngine())
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { letAnimeEngineGo() }
        }
    }

    /** Ends a hold; in Manga mode the engine goes with the last one, whoever created it. */
    suspend fun letAnimeEngineGo() {
        if (io.github.cascodombra.sumika.mode.ModeStore.get(this) != ContentMode.ANIME) animeHold.requestRelease(isAnimeMode = false)
        unholdAnimeEngine()
    }

    fun cancelAnimeEngineRelease() {
        animeReleaseJob?.cancel()
        animeReleaseJob = null
        animeHold.cancelReleaseRequest()
    }

    /**
     * Back to Manga: keeps the engine for [ANIME_GRACE_MS], so a quick return to Anime is instant, then
     * drops it (or defers until background work holding it is done). Switching to Anime cancels this.
     */
    fun releaseAnimeEngineLater() {
        animeReleaseJob?.cancel()
        animeReleaseJob = appScope.launch {
            kotlinx.coroutines.delay(ANIME_GRACE_MS)
            if (io.github.cascodombra.sumika.mode.ModeStore.get(this@SumikaApplication) != ContentMode.ANIME) releaseAnimeEngine()
        }
    }

    /** Back to Manga: drops the engine when no background hold is active, else defers until done. */
    fun releaseAnimeEngine() {
        if (animeHold.requestRelease(isAnimeMode = false)) {
            releaseAnimeNow()
        }
    }

    private fun releaseAnimeNow() {
        val engine = synchronized(this) {
            if (animeHold.activeHolds() > 0) return
            anime.also { anime = null; animeAlive.value = false }
        } ?: return
        coverCalls.forget(engine.extensions.animeSources.map { it.id })
        engine.release()
    }

    /**
     * Gives memory back when Android asks: half the image cache when the app leaves the screen,
     * all of it when Android is short of memory. Images come back from the disk cache.
     */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            anime?.trimMemory()
        }
        val cache = coil3.SingletonImageLoader.get(this).memoryCache ?: return
        when {
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> cache.clear()
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> cache.trimToSize(cache.maxSize / 2)
        }
    }

    override fun newImageLoader(context: Context): ImageLoader =
        buildImageLoader(this, coverCalls)

    override fun onCreate() {
        super.onCreate()
        cacheDir.resolve("private-reader").deleteRecursively()
        io.github.cascodombra.sumika.reader.PageExport.forgetOldCopies(this)
        io.github.cascodombra.sumika.reader.ReaderPrefs.migrateIfNeeded(this)
        io.github.cascodombra.sumika.security.AppLock.init(this)
        // Prima di caricare le estensioni: gli oggetti che chiederanno a Injekt.
        SourceRuntime.init(this, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME) { userAgent }
        updater.start()
        extensions.start()
        UpdateScheduler.apply(this)
        io.github.cascodombra.sumika.backup.AutoBackup.schedule(this, replace = false)
        if (!stoppedByUser()) resumeDownloads()
        forgetOldCoverColors()
    }

    /** Once after an update that changed how the colour of a cover is chosen. */
    private fun forgetOldCoverColors() {
        val version = io.github.cascodombra.sumika.image.COVER_COLOR_VERSION
        if (AppPrefs.coverColorVersion(this) >= version) return
        appScope.launch(Dispatchers.IO) {
            library.db.manga().forgetCoverColors()
            library.db.anime().forgetCoverColors()
            AppPrefs.setCoverColorVersion(this@SumikaApplication, version)
        }
    }

    /**
     * "Stop" in the system's list of active apps ends the process without a word. Downloads must not
     * start again by themselves the next time a background job wakes the app: only when it is opened.
     */
    private fun stoppedByUser(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 30) return false
        val prefs = getSharedPreferences("app_exit", MODE_PRIVATE)
        val last = runCatching {
            getSystemService(android.app.ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 1).firstOrNull()
        }.getOrNull()
        if (last?.reason == android.app.ApplicationExitInfo.REASON_USER_REQUESTED && last.timestamp > prefs.getLong("seen", 0L)) {
            prefs.edit().putLong("seen", last.timestamp).putBoolean("stopped", true).apply()
        }
        return prefs.getBoolean("stopped", false)
    }

    /** The app is on screen again. */
    fun onOpened() {
        if (android.os.Build.VERSION.SDK_INT >= 30) getSharedPreferences("app_exit", MODE_PRIVATE).edit().remove("stopped").apply()
        resumeDownloads()
        io.github.cascodombra.sumika.tracking.TrackPull.onOpened(this)
    }

    /** Queues left from last time go on. With the app on screen they also move to the better kind of job. */
    fun resumeDownloads() {
        downloads.start()
        io.github.cascodombra.sumika.anime.download.AnimeDownloadScheduler.resumeIfPending(this)
    }
}
