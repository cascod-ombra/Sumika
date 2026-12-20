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
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** User-Agent da browser mobile: molti siti rifiutano client che si dichiarano come app. */
private const val DEFAULT_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

/** Oggetti che vivono quanto il processo: client HTTP, aggiornamento dall'app ed estensioni. */
class SumikaApplication : Application(), SingletonImageLoader.Factory {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    val updater: AppUpdater by lazy { AppUpdater(this, http, appScope) }

    val extensions: ExtensionManager by lazy { ExtensionManager(this, appScope) }

    val library: Library by lazy { Library(this, extensions) }

    val scores: ScoreClient by lazy { ScoreClient(http) }

    val libraryUpdater: LibraryUpdater by lazy { LibraryUpdater(library) }

    val downloads: Downloads by lazy { Downloads(this) }

    /** Anime engine: stays null in manga mode. Stub until the anime block lands. */
    fun animeEngine(): Any = Unit
    fun releaseAnimeEngine() = Unit

    override fun newImageLoader(context: Context): ImageLoader =
        buildImageLoader(this, SourceCallFactory({ SourceRuntime.network.client }, { extensions.source(it) }))

    override fun onCreate() {
        super.onCreate()
        // Prima di caricare le estensioni: gli oggetti che chiederanno a Injekt.
        SourceRuntime.init(this, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME) { DEFAULT_USER_AGENT }
        updater.start()
        extensions.start()
        UpdateScheduler.apply(this)
        downloads.start()
    }
}
