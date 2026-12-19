package io.github.cascodombra.sumika.sourceapi

import android.app.Application
import android.content.Context
import eu.kanade.tachiyomi.network.JavaScriptEngine
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.addSingletonFactory

/**
 * Prepara ciò che le estensioni si aspettano di trovare nell'app: gli oggetti che chiedono a Injekt
 * (Application, Context, NetworkHelper, Json, ProtoBuf, JavaScriptEngine) e la versione dell'app.
 */
object SourceRuntime {
    internal var versionCode = 0
    internal var versionName = ""

    @Volatile
    private var ready = false

    lateinit var network: NetworkHelper
        private set

    fun init(app: Application, versionCode: Int, versionName: String, userAgent: () -> String) {
        if (ready) return
        this.versionCode = versionCode
        this.versionName = versionName
        network = NetworkHelper(app, userAgent)
        val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }
        with(Injekt as InjektRegistrar) {
            addSingleton<Application>(app)
            addSingleton<Context>(app)
            addSingleton<NetworkHelper>(network)
            addSingleton<Json>(json)
            addSingleton<ProtoBuf>(ProtoBuf)
            addSingletonFactory { JavaScriptEngine(app) }
        }
        ready = true
    }
}
