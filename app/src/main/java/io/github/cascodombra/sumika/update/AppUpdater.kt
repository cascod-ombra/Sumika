package io.github.cascodombra.sumika.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import io.github.cascodombra.sumika.BuildConfig
import io.github.cascodombra.sumika.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Aggiornamento dall'app, come in Hybris: controlla GitHub poco dopo l'avvio e poi ogni 6 ore,
 * scarica l'APK, ne verifica misura e SHA-256 e lo passa all'installatore di Android, che chiede
 * conferma e sostituisce l'app tenendo libreria e impostazioni. Senza rete non si vede niente.
 */
class AppUpdater(private val context: Context, http: OkHttpClient, private val scope: CoroutineScope) {

    data class State(
        val available: ReleaseCheck.Release? = null,
        /** Download in corso, 0..100. */
        val progress: Int? = null,
        /** APK passato ad Android: si aspetta la sua conferma. */
        val installing: Boolean = false,
        val error: String? = null,
        val dialog: Boolean = false,
        val checking: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val http = http.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.MINUTES)
        .build()
    private val dir = File(context.cacheDir, "updates")
    private var importantShown = false
    private var download: Job? = null
    private val userAgent = "Sumika-Android/${BuildConfig.VERSION_NAME}"

    /** Nelle build di prova il controllo automatico parte solo se esiste il file "update_test". */
    private fun autoCheckEnabled() = !BuildConfig.DEBUG || File(context.filesDir, "update_test").exists()

    fun start() {
        scope.launch(Dispatchers.IO) { dir.deleteRecursively() }
        if (!autoCheckEnabled()) return
        scope.launch {
            delay(FIRST_CHECK_MS)
            while (isActive) {
                check()
                delay(EVERY_MS)
            }
        }
    }

    /** Tasto "Verifica aggiornamenti": [onResult] riceve true (trovata), false (nessuna) o null (errore). */
    fun checkNow(onResult: (Boolean?) -> Unit) {
        if (_state.value.checking) return
        _state.update { it.copy(checking = true) }
        scope.launch {
            val ok = try { check() } finally { _state.update { it.copy(checking = false) } }
            when {
                !ok -> onResult(null)
                _state.value.available != null -> { openDialog(); onResult(true) }
                else -> onResult(false)
            }
        }
    }

    /** true se GitHub ha risposto, con o senza versione nuova. */
    suspend fun check(): Boolean {
        if (_state.value.progress != null || _state.value.installing) return true
        val current = ReleaseCheck.parseVersion(BuildConfig.VERSION_NAME) ?: return false
        val found = try {
            withContext(Dispatchers.IO) {
                val req = Request.Builder().url(ReleaseCheck.RELEASES_URL)
                    .header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", userAgent)
                    .build()
                http.newCall(req).execute().use { r ->
                    if (r.code != 200) error("GitHub HTTP ${r.code}")
                    val body = r.body.string()
                    if (body.length > MAX_LIST_CHARS) error("response too large")
                    ReleaseCheck.pick(body, current)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Update check failed: ${e.message}")
            return false
        }
        _state.update { s ->
            val show = found?.important == true && !importantShown && !s.dialog
            if (show) importantShown = true
            s.copy(available = found, dialog = s.dialog || show)
        }
        return true
    }

    fun openDialog() = _state.update { it.copy(dialog = true, error = null) }

    /** Chiusa la finestra, un download in corso si annulla. */
    fun closeDialog() {
        download?.cancel()
        download = null
        _state.update { it.copy(dialog = false, progress = null, error = null) }
    }

    /** Android permette a Sumika di installare app? Altrimenti va concesso nelle impostazioni di sistema. */
    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun install() {
        val apk = _state.value.available?.apk ?: return
        if (download?.isActive == true || _state.value.installing) return
        _state.update { it.copy(progress = 0, error = null) }
        download = scope.launch {
            val file = try {
                withContext(Dispatchers.IO) { fetch(apk) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(context.getString(R.string.update_error_download, e.message.orEmpty()))
                return@launch
            }
            try {
                withContext(Dispatchers.IO) { commit(file) }
                _state.update { it.copy(progress = null, installing = true) }
            } catch (e: Exception) {
                fail(context.getString(R.string.update_error_install, e.message.orEmpty()))
            } finally {
                withContext(Dispatchers.IO) { file.delete() }
            }
        }
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        _state.update { it.copy(progress = null, installing = false, error = message) }
    }

    /** Risultato dell'installatore, da [UpdateInstallReceiver]. */
    internal fun onInstallResult(status: Int, message: String?) {
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> _state.update { it.copy(installing = false, dialog = false) }
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                _state.update { it.copy(installing = false, error = context.getString(R.string.update_cancelled)) }
            else -> fail(message ?: context.getString(R.string.update_error_code, status))
        }
    }

    private suspend fun fetch(apk: ReleaseCheck.Apk): File {
        dir.mkdirs()
        val part = File(dir, "update.apk.part")
        val dest = File(dir, "update.apk")
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            var got = 0L
            val req = Request.Builder().url(apk.url).header("User-Agent", userAgent).build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                val input = r.body.byteStream()
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var lastPct = -1
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        got += n
                        if (got > apk.size) error("file larger than expected")
                        sha.update(buf, 0, n)
                        out.write(buf, 0, n)
                        val pct = (got * 100 / apk.size).toInt()
                        if (pct != lastPct) {
                            lastPct = pct
                            _state.update { it.copy(progress = pct) }
                        }
                    }
                }
            }
            val hex = sha.digest().joinToString("") { "%02x".format(it) }
            if (got != apk.size) error("incomplete file ($got of ${apk.size} bytes)")
            if (hex != apk.sha256) error("SHA-256 mismatch, file discarded")
            dest.delete()
            if (!part.renameTo(dest)) error("rename failed")
            return dest
        } finally {
            part.delete()
        }
    }

    private fun commit(file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            try {
                session.openWrite("sumika.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(context, UpdateInstallReceiver::class.java).setPackage(context.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
            } catch (e: Exception) {
                session.abandon()
                throw e
            }
        }
    }

    private companion object {
        const val TAG = "SumikaUpdate"
        const val FIRST_CHECK_MS = 5_000L
        const val EVERY_MS = 6 * 60 * 60 * 1000L
        const val MAX_LIST_CHARS = 4 * 1024 * 1024
    }
}
