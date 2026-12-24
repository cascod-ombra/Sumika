package sumika.host

import android.content.Context
import android.content.SharedPreferences
import android.widget.EditText
import android.widget.Toast
import androidx.preference.DialogPreference
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.TwoStatePreference
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.sourcePreferences
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.sourcePreferences
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.ConcurrentHashMap

/**
 * The settings of a source, described by the extension with Android's classes and sent to the app as a
 * list. The app answers with the place in the list and the new value; the extension can refuse it.
 */
class Settings {
    /** One for each source: an extension that hangs holds only its own. */
    private class Sheet { var list: List<Preference>? = null }

    private val open = ConcurrentHashMap<Long, Sheet>()

    private fun sheet(source: Shop) = open.computeIfAbsent(source.id) { Sheet() }

    fun forget(source: Long) { open.remove(source) }

    fun show(source: Shop): JsonElement {
        if (!source.hasSettings) return JsonObject(mapOf("items" to JsonArray(emptyList())))
        val sheet = sheet(source)
        return synchronized(sheet) { show(source, sheet) }
    }

    private fun show(source: Shop, sheet: Sheet): JsonElement {
        val messages = ArrayList<String>()
        listening(messages) {
            fun screen(values: SharedPreferences) = PreferenceScreen(Injekt.get<Context>(), values)
            val (manga, anime) = source.manga to source.anime
            sheet.list = flat(
                if (manga is ConfigurableSource) screen(manga.sourcePreferences()).also { manga.setupPreferenceScreen(it) }
                else screen((anime as ConfigurableAnimeSource).sourcePreferences()).also { anime.setupPreferenceScreen(it) },
            )
        }
        return describe(sheet, messages, null)
    }

    /** [id] is what the app was shown at [index]: a list made again by a new process may have another order. */
    fun change(source: Shop, index: Int, id: String, value: JsonElement): JsonElement {
        check(source.hasSettings) { "this source has no settings" }
        val sheet = sheet(source)
        return synchronized(sheet) { change(source, sheet, index, id, value) }
    }

    private fun change(source: Shop, sheet: Sheet, index: Int, id: String, value: JsonElement): JsonElement {
        if (sheet.list == null) show(source, sheet)
        val messages = ArrayList<String>()
        val p = sheet.list?.getOrNull(index)?.takeIf { id(it) == id }
            ?: return describe(sheet, messages, "The settings of this source changed. Look at them again, then retry.")
        FilePreferences.written()
        val refused = listening(messages) { apply(p, value) }
        // The app may end this process as soon as it has the answer: first the file.
        FilePreferences.written()?.let { return describe(sheet, messages, "It could not be written on the disk.") }
        return describe(sheet, messages, refused)
    }

    private fun <T> listening(messages: MutableList<String>, work: () -> T): T {
        Toast.listen { messages += it }
        try {
            return work()
        } finally {
            Toast.listen(null)
        }
    }

    /** Why the value was refused, or null when it was taken. */
    private fun apply(p: Preference, value: JsonElement): String? {
        if (!p.isEnabled) return "This setting is off."
        val no = "The extension refused this value."
        when (p) {
            is TwoStatePreference -> {
                val v = value.jsonPrimitive.booleanOrNull ?: error("bad value")
                if (!p.callChangeListener(v)) return no
                p.isChecked = v
            }
            is MultiSelectListPreference -> {
                val known = p.entryValues.map { it.toString() }.toSet()
                val v = (value as JsonArray).map { it.jsonPrimitive.content }.filter { it in known }.toSet()
                if (!p.callChangeListener(v)) return no
                p.values = v
            }
            is ListPreference -> {
                val v = value.jsonPrimitive.content
                check(p.findIndexOfValue(v) >= 0) { "bad value" }
                if (!p.callChangeListener(v)) return no
                p.value = v
            }
            is EditTextPreference -> {
                val v = value.jsonPrimitive.content
                val field = field(p)
                field?.setText(v)
                if (field != null && !field.isAccepted) return field.error?.toString()?.ifBlank { null } ?: no
                if (!p.callChangeListener(v)) return no
                p.text = v
            }
            else -> p.onPreferenceClickListener?.onPreferenceClick(p)
        }
        return null
    }

    /** The field as the extension wants it: with its checks and its kind of keyboard. */
    private fun field(p: EditTextPreference): EditText? {
        val set = p.onBindEditTextListener ?: return null
        return EditText(p.context).also {
            it.setText(p.text)
            set.onBindEditText(it)
        }
    }

    private fun flat(group: PreferenceGroup): List<Preference> = (0 until group.preferenceCount).flatMap { i ->
        val p = group.getPreference(i)
        if (p is PreferenceGroup) listOf(p) + flat(p) else listOf(p)
    }

    private fun id(p: Preference) = "${p.javaClass.simpleName} ${p.key ?: p.title}"

    private fun describe(sheet: Sheet, messages: List<String>, refused: String?): JsonElement = buildJsonObject {
        put("items", JsonArray(sheet.list.orEmpty().mapIndexedNotNull { i, p -> if (p.isVisible) describe(i, p) else null }))
        put("message", messages.lastOrNull()?.take(MAX_TEXT))
        put("refused", refused?.take(MAX_TEXT))
    }

    private fun describe(index: Int, p: Preference): JsonObject = buildJsonObject {
        fun strings(l: Iterable<CharSequence?>) = JsonArray(l.map { JsonPrimitive(it?.toString().orEmpty()) })
        put("index", index)
        put("what", id(p))
        put("title", p.title?.toString().orEmpty().take(MAX_TEXT))
        put("summary", p.summary?.toString().orEmpty().take(MAX_TEXT))
        put("enabled", p.isEnabled)
        if (p is DialogPreference) put("message", p.dialogMessage?.toString().orEmpty().take(MAX_TEXT))
        when (p) {
            is PreferenceGroup -> put("kind", "heading")
            is TwoStatePreference -> { put("kind", "switch"); put("value", p.isChecked) }
            is MultiSelectListPreference -> {
                put("kind", "many")
                put("entries", strings(p.entries.asIterable()))
                put("values", strings(p.entryValues.asIterable()))
                put("value", strings(p.values))
            }
            is ListPreference -> {
                put("kind", "one")
                put("entries", strings(p.entries.asIterable()))
                put("values", strings(p.entryValues.asIterable()))
                put("value", p.value)
            }
            is EditTextPreference -> {
                // An extension that fails while preparing the field must not hide the whole list; what it
                // had to say about the field is unknown, so it may be a password.
                val field = runCatching { field(p) }
                val f = field.getOrNull()
                put("kind", "text")
                put("value", p.text.orEmpty())
                put("secret", field.isFailure || f?.isSecret == true)
                put("hint", f?.hint?.toString().orEmpty())
            }
            else -> put("kind", if (p.onPreferenceClickListener != null) "button" else "note")
        }
    }

    private companion object {
        const val MAX_TEXT = 2000
    }
}
