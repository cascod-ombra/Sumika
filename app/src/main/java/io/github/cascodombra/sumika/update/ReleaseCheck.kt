package io.github.cascodombra.sumika.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Sceglie, fra le GitHub Releases del repository pubblico, la versione più nuova di quella in uso.
 * Nessun server nostro: si legge l'API pubblica di GitHub senza token.
 *
 * Contratto delle release:
 * - tag `v<maggiore>.<minore>[.<patch>][-<canale>]`, per esempio `v0.02-alpha`;
 * - fra i file un APK, con il `digest` SHA-256 che GitHub calcola da sé;
 * - nel testo, facoltativa, la riga nascosta `<!-- sumika-update: important -->`: la versione si
 *   propone appena si apre l'app; senza, compare solo la riga in cima alle Impostazioni.
 */
object ReleaseCheck {
    const val RELEASES_URL = "https://api.github.com/repos/cascod-ombra/Sumika/releases?per_page=30"
    private const val TAG_PREFIX = "v"

    /** Oltre questa misura un APK di Sumika non ha senso. */
    const val MAX_APK = 200L * 1024 * 1024

    data class Version(val major: Int, val minor: Int, val patch: Int) : Comparable<Version> {
        override fun compareTo(other: Version) =
            compareValuesBy(this, other, Version::major, Version::minor, Version::patch)
    }

    data class Apk(val name: String, val url: String, val size: Long, val sha256: String)

    data class Release(
        /** Come la mostra l'app: "0.02(alpha)". */
        val label: String,
        val version: Version,
        val important: Boolean,
        /** Note della release, senza righe nascoste né segni del Markdown. */
        val notes: String,
        val page: String,
        /** null se la release non ha un APK valido: allora si apre la sua pagina. */
        val apk: Apk?,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** "0.01(alpha)", "0.01", "v0.01-alpha" → 0.1.0; "1.2.3" → 1.2.3. null se illeggibile. */
    fun parseVersion(text: String): Version? {
        val t = text.removePrefix(TAG_PREFIX)
        val end = t.indexOfFirst { !(it.isDigit() || it == '.') }.let { if (it < 0) t.length else it }
        val parts = t.substring(0, end).split('.')
        if (parts.size !in 2..3) return null
        val nums = parts.map { it.toIntOrNull() ?: return null }
        return Version(nums[0], nums[1], nums.getOrElse(2) { 0 })
    }

    fun isImportant(body: String): Boolean = body.lines().any {
        val l = it.trim().lowercase()
        l.startsWith("<!--") && "sumika-update" in l && "important" in l
    }

    fun plainNotes(body: String): String {
        val lines = body.lines()
            .filterNot { it.trimStart().startsWith("<!--") }
            .map { it.trimEnd().trimStart('#').trimStart().replace("**", "").replace("`", "") }
        return lines.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }.joinToString("\n")
    }

    /** "v0.02-alpha" → "0.02(alpha)". */
    private fun label(tag: String): String {
        val t = tag.removePrefix(TAG_PREFIX)
        val i = t.indexOf('-')
        return if (i < 0) t else "${t.substring(0, i)}(${t.substring(i + 1)})"
    }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.longOrNull

    private fun apkOf(asset: JsonObject): Apk? {
        val name = asset.text("name") ?: return null
        val size = asset.number("size") ?: return null
        val digest = asset.text("digest") ?: return null
        val url = asset.text("browser_download_url") ?: return null
        if (!digest.startsWith("sha256:")) return null
        val sha = digest.removePrefix("sha256:").lowercase()
        val valid = name.lowercase().endsWith(".apk") && size in 1..MAX_APK && url.startsWith("https://") &&
            sha.length == 64 && sha.all { it in '0'..'9' || it in 'a'..'f' }
        return if (valid) Apk(name, url, size, sha) else null
    }

    /**
     * La release più nuova di [current], o null se non ce n'è. Salta bozze, tag illeggibili e APK
     * senza SHA-256, troppo grandi o non https.
     * @throws IllegalArgumentException se la risposta non è un elenco JSON.
     */
    fun pick(body: String, current: Version): Release? {
        val list = runCatching { json.parseToJsonElement(body) }.getOrNull() as? JsonArray
            ?: throw IllegalArgumentException("invalid response")
        var best: Release? = null
        for (r in list) {
            if (r !is JsonObject) continue
            if ((r["draft"] as? JsonPrimitive)?.booleanOrNull == true) continue
            val tag = r.text("tag_name") ?: continue
            if (!tag.startsWith(TAG_PREFIX)) continue
            val version = parseVersion(tag) ?: continue
            if (version <= current || (best != null && version <= best.version)) continue
            val apk = (r["assets"] as? JsonArray).orEmpty().firstNotNullOfOrNull { (it as? JsonObject)?.let(::apkOf) }
            val body = r.text("body").orEmpty()
            best = Release(label(tag), version, isImportant(body), plainNotes(body), r.text("html_url").orEmpty(), apk)
        }
        return best
    }
}
