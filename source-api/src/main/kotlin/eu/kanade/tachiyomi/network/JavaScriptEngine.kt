package eu.kanade.tachiyomi.network

import android.content.Context
import app.cash.quickjs.QuickJs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Esegue piccoli script JavaScript per le estensioni che ne hanno bisogno (QuickJS, senza WebView). */
@Suppress("unused", "UNUSED_PARAMETER")
class JavaScriptEngine(context: Context) {

    @Suppress("UNCHECKED_CAST")
    suspend fun <T> evaluate(script: String): T = withContext(Dispatchers.Default) {
        QuickJs.create().use { it.evaluate(script) as T }
    }
}
