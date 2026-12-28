package sumika.host

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** The host's data folder plays the role of Android's app storage. */
class DesktopContext(private val dataDir: File) : Context() {
    private val prefs = ConcurrentHashMap<String, FilePreferences>()

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        prefs.getOrPut(name) { FilePreferences(File(dataDir, "prefs/${safe(name)}.json")) }

    // Each extension has its own, the only places where it may write (Sandbox).
    override fun getCacheDir(): File = own("cache")
    override fun getFilesDir(): File = own("files")

    private fun own(kind: String): File {
        val dir = Caller.extension()?.let { ownFolder(dataDir, kind, it) } ?: File(dataDir, kind)
        return dir.apply { mkdirs() }
    }

    override fun getPackageName(): String = "io.github.cascodombra.sumika"

    private fun safe(name: String) = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
}

/**
 * Where an extension may write. The name cannot lead elsewhere: it is one folder, never "..". The number at the
 * end keeps apart names that Windows takes for the same.
 */
fun ownFolder(dataDir: File, kind: String, pkg: String): File {
    val number = java.security.MessageDigest.getInstance("SHA-256").digest(pkg.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    return File(dataDir, "$kind/e-" + pkg.take(80).replace(Regex("[^A-Za-z0-9._-]"), "_") + "-" + number)
}

/** Which extension is asking, seen from the classes that are at work. */
object Caller {
    private val walker = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)

    fun extension(): String? = walker.walk { frames ->
        frames.map { (it.declaringClass.classLoader as? ExtensionClassLoader)?.pkg }.filter { it != null }.findFirst().orElse(null)
    }
}

class DesktopApplication(base: Context) : Application() {
    init {
        attach(base)
    }
}

/**
 * SharedPreferences kept in a JSON file. Writes happen on the host's own thread, so an extension
 * never writes a file itself (the sandbox forbids that).
 */
class FilePreferences(private val file: File) : SharedPreferences {
    private val values = ConcurrentHashMap<String, Any>()
    private val listeners = CopyOnWriteArrayList<SharedPreferences.OnSharedPreferenceChangeListener>()

    init {
        if (file.isFile) {
            runCatching {
                (Json.parseToJsonElement(file.readText()) as JsonObject).forEach { (k, v) -> fromJson(v)?.let { values[k] = it } }
            }
        }
    }

    override fun getAll(): Map<String, *> = HashMap(values)
    override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = (values[key] as? Set<String>) ?: defValues
    override fun getInt(key: String, defValue: Int): Int = (values[key] as? Number)?.toInt() ?: defValue
    override fun getLong(key: String, defValue: Long): Long = (values[key] as? Number)?.toLong() ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = (values[key] as? Number)?.toFloat() ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
    override fun contains(key: String): Boolean = values.containsKey(key)
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) { listeners += l }
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) { listeners -= l }

    private inner class Editor : SharedPreferences.Editor {
        private val changes = LinkedHashMap<String, Any?>()
        private var clear = false
        override fun putString(key: String, value: String?) = apply { changes[key] = value }
        override fun putStringSet(key: String, values: Set<String>?) = apply { changes[key] = values?.toSet() }
        override fun putInt(key: String, value: Int) = apply { changes[key] = value }
        override fun putLong(key: String, value: Long) = apply { changes[key] = value }
        override fun putFloat(key: String, value: Float) = apply { changes[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
        override fun remove(key: String) = apply { changes[key] = null }
        override fun clear() = apply { clear = true }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() {
            if (clear) values.clear()
            changes.forEach { (k, v) -> if (v == null) values.remove(k) else values[k] = v }
            // Copied by the writer: a copy made here could be written after a newer one.
            writer.execute {
                try {
                    save(HashMap(values))
                } catch (e: Exception) {
                    failure = e
                    System.err.println("preferences not saved: $e")
                }
            }
            changes.keys.forEach { k -> listeners.forEach { it.onSharedPreferenceChanged(this@FilePreferences, k) } }
        }
    }

    private fun save(snapshot: Map<String, Any>) {
        file.parentFile.mkdirs()
        val obj = JsonObject(snapshot.mapValues { (_, v) -> toJson(v) })
        // Beside and then renamed: the app may end this process at any moment.
        val part = File(file.path + ".part")
        part.writeText(obj.toString())
        java.nio.file.Files.move(part.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    private fun toJson(v: Any): JsonElement = when (v) {
        is String -> JsonPrimitive(v)
        is Boolean -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        is Set<*> -> JsonArray(v.map { JsonPrimitive(it.toString()) })
        else -> JsonPrimitive(v.toString())
    }

    private fun fromJson(e: JsonElement): Any? = when (e) {
        is JsonArray -> e.map { it.jsonPrimitive.content }.toSet()
        is JsonPrimitive -> when {
            e.isString -> e.content
            e.booleanOrNull != null -> e.booleanOrNull
            e.longOrNull != null -> e.longOrNull!!.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it }
            else -> e.doubleOrNull?.toFloat()
        }
        else -> null
    }

    companion object {
        /** The last write that failed. Only the writer touches it. */
        private var failure: Exception? = null

        /** Waits for the writes asked until now. What failed since the last time, if anything. */
        fun written(): Exception? = writer.submit<Exception?> { failure.also { failure = null } }.get()

        /** One host thread for every preference file write. */
        private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "prefs-writer").apply { isDaemon = true } }
    }
}
