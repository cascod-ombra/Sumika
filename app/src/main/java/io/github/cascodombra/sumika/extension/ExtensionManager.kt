package io.github.cascodombra.sumika.extension

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.source.Source
import io.github.cascodombra.sumika.extension.repo.Available
import io.github.cascodombra.sumika.extension.repo.Store
import io.github.cascodombra.sumika.extension.repo.StoreClient
import io.github.cascodombra.sumika.sourceapi.SourceRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Estensioni installate, repository aggiunti e chiavi di firma approvate.
 *
 * Fiducia: aggiungere un repository significa fidarsi della sua chiave di firma, quindi le sue
 * estensioni si installano senza altre domande. Un APK installato da file con una chiave sconosciuta
 * chiede conferma mostrando l'impronta. Una chiave approvata vale per tutte le estensioni firmate con essa.
 */
class ExtensionManager(
    private val context: Context,
    private val scope: CoroutineScope,
    val kind: ExtensionKind = ExtensionKind.MANGA,
) {
    private val loader = ExtensionLoader(kind)
    val supportedLibs: List<Double> get() = kind.supportedLibs

    private val prefs = context.getSharedPreferences(kind.prefsName, Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val client = StoreClient { SourceRuntime.network.client }

    private val _extensions = MutableStateFlow<List<Extension>>(emptyList())
    val extensions: StateFlow<List<Extension>> = _extensions

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading

    private val _stores = MutableStateFlow(readStores())
    val stores: StateFlow<List<Store>> = _stores

    private val _available = MutableStateFlow<List<Available>>(emptyList())
    val available: StateFlow<List<Available>> = _available

    /**
     * Installed extensions with a newer version in a repository. Nothing is installed by itself:
     * the app only shows that an update is there (Settings and the Extensions page).
     */
    val updates: kotlinx.coroutines.flow.Flow<List<Available>> =
        kotlinx.coroutines.flow.combine(_extensions, _available) { installed, available -> pendingUpdates(installed, available) }

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing

    /** Repository che non hanno risposto all'ultimo aggiornamento, con il motivo. */
    private val _storeErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val storeErrors: StateFlow<Map<String, String>> = _storeErrors

    val sources: List<Source>
        get() = _extensions.value.filterIsInstance<Extension.Loaded>().flatMap { it.sources }

    fun source(id: Long): Source? = sources.firstOrNull { it.id == id }

    /** Logo of the extension that provides this manga or anime source, as a file URI. */
    fun iconOf(sourceId: Long): String? = _extensions.value.filterIsInstance<Extension.Loaded>()
        .firstOrNull { ext -> ext.sources.any { it.id == sourceId } || ext.animeSources.any { it.id == sourceId } }
        ?.info?.icon

    val animeSources: List<eu.kanade.tachiyomi.animesource.AnimeSource>
        get() = _extensions.value.filterIsInstance<Extension.Loaded>().flatMap { it.animeSources }

    fun animeSource(id: Long) = animeSources.firstOrNull { it.id == id }

    private fun trustedKeys(): Set<String> = prefs.getStringSet(KEY_TRUSTED, emptySet()).orEmpty()

    private fun isTrusted(signatures: List<String>): Boolean {
        if (signatures.isEmpty()) return false
        val key = signatures.last()
        return key in trustedKeys() || _stores.value.any { it.signingKey == key }
    }

    fun start() {
        scope.launch {
            reload()
            refreshAvailable()
        }
    }

    suspend fun reload() = mutex.withLock {
        _loading.value = true
        try {
            _extensions.value = withContext(Dispatchers.IO) { loader.loadAll(context, ::isTrusted) }
        } finally {
            _loading.value = false
            firstLoad.complete(Unit)
        }
    }

    private val firstLoad = kotlinx.coroutines.CompletableDeferred<Unit>()

    /**
     * Waits until installed extensions have been loaded once. A background check can start in a
     * cold process right after [start]: without this every series would look like a missing source.
     */
    suspend fun awaitLoaded() = firstLoad.await()

    // ---- Repository ----

    /** Legge un repository dal link incollato, senza ancora aggiungerlo. */
    suspend fun previewStore(link: String): Store = withContext(Dispatchers.IO) { client.fetchStore(link) }

    /**
     * Manga or anime repository? Decided by the extensions it lists; null when it lists none
     * (or cannot be read now), and then it stays with the mode the user added it from.
     */
    suspend fun storeKind(store: Store): ExtensionKind? = withContext(Dispatchers.IO) {
        val list = runCatching { client.fetchExtensions(store) }.getOrNull().orEmpty()
        if (list.isEmpty()) return@withContext null
        val anime = list.count { kindOf(it) == ExtensionKind.ANIME }
        if (anime * 2 > list.size) ExtensionKind.ANIME else ExtensionKind.MANGA
    }

    /** Aggiunge (o aggiorna) un repository già letto con [previewStore]. */
    suspend fun addStore(store: Store) {
        val list = _stores.value.filterNot { it.indexUrl == store.indexUrl || it.signingKey == store.signingKey } + store
        saveStores(list)
        reload()
        refreshAvailable()
    }

    suspend fun removeStore(store: Store) {
        saveStores(_stores.value.filterNot { it.indexUrl == store.indexUrl })
        _available.value = _available.value.filterNot { it.store.indexUrl == store.indexUrl }
        reload()
    }

    /** Riscarica l'elenco delle estensioni di tutti i repository. */
    suspend fun refreshAvailable() {
        val stores = _stores.value
        if (stores.isEmpty()) {
            _available.value = emptyList()
            return
        }
        _refreshing.value = true
        try {
            val errors = mutableMapOf<String, String>()
            val all = withContext(Dispatchers.IO) {
                stores.flatMap { store ->
                    try {
                        client.fetchExtensions(store)
                    } catch (e: Exception) {
                        errors[store.indexUrl] = e.message ?: e.javaClass.simpleName
                        _available.value.filter { it.store.indexUrl == store.indexUrl }
                    }
                }
            }
            // A repository may mix manga and anime extensions: each list shows only its own kind.
            _available.value = all.filter { kindOf(it) == kind }.sortedBy { it.name.lowercase() }
            _storeErrors.value = errors
        } finally {
            // Also when the page is left halfway: otherwise the wheel would turn for ever.
            _refreshing.value = false
        }
    }

    /** Scarica e installa un'estensione di un repository. La firma deve essere quella del repository. */
    suspend fun installAvailable(item: Available) {
        // The name comes from the repository and becomes a file name: never let it climb out of the folder.
        if (!StoreClient.isValidPackageName(item.pkg)) throw InstallException(Problem.Malformed)
        val apk = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "ext-install").apply { mkdirs() }
            File(dir, "${item.pkg}.apk").apply { writeBytes(client.download(item.apkUrl)) }
        }
        try {
            when (val prepared = prepareFile(apk)) {
                is Prepared.Rejected -> throw InstallException(prepared.problem)
                is Prepared.Ready -> {
                    if (prepared.info.pkg != item.pkg) throw InstallException(Problem.Malformed)
                    if (prepared.info.signatures.last() != item.store.signingKey) throw InstallException(Problem.KeyChanged)
                    install(prepared, trustKey = false)
                }
            }
        } finally {
            apk.delete()
        }
    }

    private fun readStores(): List<Store> =
        prefs.getString(KEY_STORES, null)?.let { runCatching { json.decodeFromString<List<Store>>(it) }.getOrNull() }.orEmpty()

    private fun saveStores(list: List<Store>) {
        prefs.edit().putString(KEY_STORES, json.encodeToString(list)).apply()
        _stores.value = list
    }

    // ---- Installazione da file ----

    /** Esito della lettura di un APK. */
    sealed interface Prepared {
        data class Ready(val apk: File, val info: Extension.Info, val needsTrust: Boolean) : Prepared
        data class Rejected(val problem: Problem) : Prepared
    }

    class InstallException(val problem: Problem) : Exception(problem.toString())

    /** Copia l'APK scelto dall'utente in cache e lo controlla; non installa ancora niente. */
    suspend fun prepare(uri: Uri): Prepared = withContext(Dispatchers.IO) {
        val tmp = File(context.cacheDir, "ext-install").apply { mkdirs() }
        val apk = File(tmp, "pending.apk")
        context.contentResolver.openInputStream(uri)?.use { input ->
            apk.outputStream().use { input.copyTo(it) }
        } ?: return@withContext Prepared.Rejected(Problem.Malformed)
        prepareFile(apk)
    }

    suspend fun prepareFile(apk: File): Prepared = withContext(Dispatchers.IO) {
        val pkg = loader.readArchive(context, apk) ?: return@withContext Prepared.Rejected(Problem.Malformed)
        loader.check(context, pkg)?.let { return@withContext Prepared.Rejected(it) }
        val info = loader.describe(pkg)
        Prepared.Ready(apk, info, needsTrust = !isTrusted(info.signatures))
    }

    /** Installa un APK già controllato; con [trustKey] approva anche la sua chiave di firma. */
    suspend fun install(ready: Prepared.Ready, trustKey: Boolean) {
        withContext(Dispatchers.IO) {
            if (trustKey) trust(ready.info.signatures.last())
            val pkg = loader.readArchive(context, ready.apk) ?: throw InstallException(Problem.Malformed)
            loader.check(context, pkg)?.let { throw InstallException(it) }
            loader.store(context, ready.apk, pkg)
            ready.apk.delete()
        }
        reload()
    }

    private fun trust(fingerprint: String) {
        prefs.edit().putStringSet(KEY_TRUSTED, trustedKeys() + fingerprint).apply()
    }

    suspend fun uninstall(pkg: String) {
        withContext(Dispatchers.IO) { loader.remove(context, pkg) }
        reload()
    }

    companion object {
        /** Anime extensions use the "animeextension" package namespace; everything else is manga. */
        fun kindOf(item: Available): ExtensionKind =
            if (".animeextension." in item.pkg) ExtensionKind.ANIME else ExtensionKind.MANGA

        private const val KEY_TRUSTED = "trusted_keys"
        private const val KEY_STORES = "stores"
    }
}

/** Newest repository version of each installed extension that is behind it. */
internal fun pendingUpdates(installed: List<Extension>, available: List<Available>): List<Available> =
    installed.mapNotNull { ext ->
        available.filter { it.pkg == ext.info.pkg && it.versionCode > ext.info.versionCode }.maxByOrNull { it.versionCode }
    }
