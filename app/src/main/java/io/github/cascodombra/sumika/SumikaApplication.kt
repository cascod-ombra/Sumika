package io.github.cascodombra.sumika

import android.app.Application
import io.github.cascodombra.sumika.update.AppUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Oggetti che vivono quanto il processo: client HTTP comune e aggiornamento dall'app. */
class SumikaApplication : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    val updater: AppUpdater by lazy { AppUpdater(this, http, appScope) }

    override fun onCreate() {
        super.onCreate()
        updater.start()
    }
}
