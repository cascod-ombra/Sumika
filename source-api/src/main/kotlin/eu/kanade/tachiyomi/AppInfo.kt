package eu.kanade.tachiyomi

import io.github.cascodombra.sumika.sourceapi.SourceRuntime

/**
 * Versione dell'app ospite, che le estensioni possono mettere nello User-Agent (extension-lib 1.3).
 * Sumika la imposta all'avvio con [SourceRuntime.init].
 */
@Suppress("unused")
object AppInfo {
    fun getVersionCode(): Int = SourceRuntime.versionCode

    fun getVersionName(): String = SourceRuntime.versionName
}
