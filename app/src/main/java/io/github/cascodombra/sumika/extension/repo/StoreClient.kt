package io.github.cascodombra.sumika.extension.repo

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import okio.gzip
import java.io.IOException

/** Un repository aggiunto dall'utente: dove sta e con che chiave firma le sue estensioni. */
@Serializable
data class Store(
    val indexUrl: String,
    val name: String,
    val badge: String,
    val signingKey: String,
    val website: String = "",
    /** true = formato vecchio (repo.json + index.min.json). */
    val legacy: Boolean = false,
    val listUrl: String? = null,
)

/** Un'estensione che un repository offre. */
data class Available(
    val store: Store,
    val name: String,
    val pkg: String,
    val apkUrl: String,
    val iconUrl: String,
    val lib: Double?,
    val versionCode: Long,
    val versionName: String,
    val languages: Set<String>,
    val nsfw: Boolean,
)

/** Legge i repository nei tre formati (index.pb, index.json, vecchio index.min.json). */
class StoreClient(private val http: () -> OkHttpClient) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    /** Scarica i metadati del repository. Accetta anche il link di index.min.json o di repo.json. */
    fun fetchStore(input: String): Store = fetchStore(normalize(input), depth = 0)

    private fun fetchStore(url: String, depth: Int): Store {
        require(depth < 3) { "too many redirects between repository formats" }
        val bytes = get(url)
        return when (firstByte(bytes)) {
            '['.code.toByte() -> {
                require(url.endsWith("/index.min.json")) { "not a repository link" }
                fetchStore(url.removeSuffix("/index.min.json") + "/repo.json", depth + 1)
            }
            '{'.code.toByte() -> {
                val text = bytes.decodeToString()
                val legacy = runCatching { json.decodeFromString<LegacyRepo>(text) }.getOrNull()
                when {
                    legacy?.indexV2 != null -> fetchStore(legacy.indexV2, depth + 1)
                    legacy != null -> Store(
                        indexUrl = url,
                        name = legacy.meta.name,
                        badge = legacy.meta.shortName ?: legacy.meta.name,
                        signingKey = legacy.meta.signingKeyFingerprint.lowercase(),
                        website = legacy.meta.website,
                        legacy = true,
                    ).also { require(it.signingKey.matches(FINGERPRINT)) { "repository without a valid signing key" } }
                    else -> json.decodeFromString<StoreIndex>(text).toStore(url)
                }
            }
            else -> StoreProto.index(bytes).toStore(url)
        }
    }

    private fun StoreIndex.toStore(url: String) = Store(
        indexUrl = url,
        name = name,
        badge = badgeLabel.ifBlank { name },
        signingKey = signingKey.lowercase(),
        website = contact?.website.orEmpty(),
        listUrl = extensionListUrl,
    ).also { require(it.signingKey.matches(FINGERPRINT)) { "repository without a valid signing key" } }

    /** Elenco delle estensioni di un repository. */
    fun fetchExtensions(store: Store): List<Available> {
        if (store.legacy) {
            val base = store.indexUrl.removeSuffix("/repo.json")
            return json.decodeFromString<List<LegacyEntry>>(get("$base/index.min.json").decodeToString()).map { e ->
                val langs = e.sources?.map { it.lang }?.toSet()?.takeIf { it.isNotEmpty() } ?: setOf(e.lang)
                Available(
                    store = store,
                    name = e.name.removePrefix("Tachiyomi: "),
                    pkg = e.pkg,
                    apkUrl = "$base/apk/${e.apk}",
                    iconUrl = "$base/icon/${e.pkg}.png",
                    lib = e.version.substringBeforeLast('.').toDoubleOrNull(),
                    versionCode = e.code,
                    versionName = e.version,
                    languages = langs,
                    nsfw = e.nsfw == 1,
                )
            }
        }
        val list = if (store.listUrl != null) {
            val bytes = get(store.listUrl)
            if (firstByte(bytes) == '{'.code.toByte()) {
                json.decodeFromString<StoreIndex.ExtensionList>(bytes.decodeToString())
            } else {
                StoreProto.list(bytes)
            }
        } else {
            val bytes = get(store.indexUrl)
            val index = if (firstByte(bytes) == '{'.code.toByte()) {
                json.decodeFromString<StoreIndex>(bytes.decodeToString())
            } else {
                StoreProto.index(bytes)
            }
            index.extensionList ?: StoreIndex.ExtensionList()
        }
        return list.extensions.map { e ->
            Available(
                store = store,
                name = e.name,
                pkg = e.packageName,
                apkUrl = e.resources.apkUrl,
                iconUrl = e.resources.iconUrl,
                lib = e.extensionLib.toDoubleOrNull(),
                versionCode = e.versionCode,
                versionName = e.versionName,
                languages = e.sources.map { it.language }.toSet(),
                nsfw = e.contentWarning == StoreIndex.Warning.NSFW,
            )
        }
    }

    /** Scarica un file (APK) e restituisce i byte. */
    fun download(url: String): ByteArray = get(url, MAX_APK_BYTES)

    private fun get(url: String, maxBytes: Long = MAX_INDEX_BYTES): ByteArray {
        require(url.startsWith("https://")) { "only https links are allowed" }
        val request = Request.Builder().url(url).header("Accept-Encoding", "gzip").build()
        http().newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val source = response.body.source()
            return source.ungzipIfNeeded().readAtMost(maxBytes)
        }
    }

    /** Reads the whole body, but stops a hostile repository from filling memory (also after unzipping). */
    private fun BufferedSource.readAtMost(maxBytes: Long): ByteArray {
        val buffer = Buffer()
        while (read(buffer, 64 * 1024L) != -1L) {
            if (buffer.size > maxBytes) throw IOException("the repository sent a file that is too large")
        }
        return buffer.readByteArray()
    }

    private fun BufferedSource.ungzipIfNeeded(): BufferedSource {
        val gz = peek().let { p -> runCatching { p.readShort().toInt() == 0x1f8b }.getOrDefault(false) }
        return if (gz) gzip().buffer() else this
    }

    private fun firstByte(bytes: ByteArray): Byte =
        bytes.firstOrNull { it != ' '.code.toByte() && it != '\n'.code.toByte() && it != '\r'.code.toByte() && it != '\t'.code.toByte() }
            ?: throw IOException("empty response")

    companion object {
        /** Real indexes are a few MB; extension APKs rarely pass 20 MB. */
        internal const val MAX_INDEX_BYTES = 32L * 1024 * 1024
        internal const val MAX_APK_BYTES = 100L * 1024 * 1024

        private val FINGERPRINT = Regex("[0-9a-f]{64}")

        /** True for a Java package name such as eu.kanade.tachiyomi.extension.en.example. */
        fun isValidPackageName(pkg: String): Boolean =
            pkg.length <= 255 && pkg.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))

        /** Ripulisce il link incollato: toglie gli spazi, vuole https, trasforma i link "blob" di GitHub in "raw". */
        fun normalize(input: String): String {
            val url = input.trim()
            require(url.startsWith("https://")) { "the link must start with https://" }
            return url.replace(Regex("^https://github\\.com/([^/]+)/([^/]+)/blob/"), "https://github.com/$1/$2/raw/")
        }
    }
}
