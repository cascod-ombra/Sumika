package io.github.cascodombra.sumika.ui.common

import io.github.cascodombra.sumika.designsystem.components.GlassDialog
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import java.util.Locale

/**
 * Which source languages Explore shows, saved separately for manga and anime.
 * Until the user picks, the default is the phone language, "Multi" and every extension that has
 * only one language (so an Italian-only extension still shows on an English phone).
 */
object SourceLanguages {
    private fun p(c: Context) = c.getSharedPreferences("sumika_prefs", Context.MODE_PRIVATE)
    private fun key(anime: Boolean) = if (anime) "explore_langs_anime" else "explore_langs_manga"

    fun saved(c: Context, anime: Boolean): Set<String>? = p(c).getStringSet(key(anime), null)?.toSet()
    fun save(c: Context, anime: Boolean, langs: Set<String>) = p(c).edit().putStringSet(key(anime), langs).apply()

    /** Languages shown: the saved choice, or the default built from [extensionLangs] (one set per extension). */
    fun enabled(saved: Set<String>?, device: String, extensionLangs: List<Set<String>>): Set<String> =
        saved ?: (setOf(device, "all", "mul") + extensionLangs.filter { it.size == 1 }.flatten())

    /** "Multi" first, then languages by English name. */
    fun sorted(langs: Collection<String>): List<String> =
        langs.distinct().sortedWith(compareBy({ it != "all" && it != "mul" }, { englishName(it) }))
}

/** Name of a language in itself: "Italiano", "Deutsch"; "Multi" for multi-language sources. */
fun languageName(code: String): String = when (code) {
    "all", "mul" -> "Multi"
    "", "und", "other" -> "—"
    // With a region ("es-419", "pt-BR") the region is part of the name: "Español (Latinoamérica)".
    else -> Locale.forLanguageTag(code).let { (if (it.country.isEmpty()) it.getDisplayLanguage(it) else it.getDisplayName(it)).replaceFirstChar(Char::uppercase) }
}

/** English name of a language, as the app is in English: "Italian", "Spanish"; "Multiple" for multi-language sources. */
internal fun englishName(code: String): String = when (code) {
    "all", "mul" -> "Multi"
    "", "und", "other" -> "Other"
    else -> Locale.forLanguageTag(code).let { if (it.country.isEmpty()) it.getDisplayLanguage(Locale.ENGLISH) else it.getDisplayName(Locale.ENGLISH) }
}

/** Dialog with a switch per language; every change is applied at once. */
@Composable
fun LanguagesDialog(available: List<String>, enabled: Set<String>, onChange: (Set<String>) -> Unit, onDismiss: () -> Unit) {
    GlassDialog(
        onDismissRequest = onDismiss,
        containerColor = SumikaColors.elevatedSurface,
        title = { Text(stringResource(R.string.explore_languages), color = SumikaColors.textPrimary) },
        text = {
            // Languages already on come first; the order is fixed when the dialog opens so rows do not jump.
            val order = androidx.compose.runtime.remember(available) { available.sortedBy { it !in enabled } }
            var query by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
            val shown = order.filter { code ->
                query.isBlank() || englishName(code).contains(query.trim(), true) || languageName(code).contains(query.trim(), true) || code.equals(query.trim(), true)
            }
            Column {
            androidx.compose.material3.OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.explore_languages_search)) },
                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = SumikaColors.accent,
                    unfocusedBorderColor = SumikaColors.outline,
                    focusedTextColor = SumikaColors.textPrimary,
                    unfocusedTextColor = SumikaColors.textPrimary,
                    cursorColor = SumikaColors.accent,
                ),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(shown, key = { it }) { code ->
                    val on = code in enabled
                    Row(
                        Modifier.fillMaxWidth().clickable { onChange(if (on) enabled - code else enabled + code) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(englishName(code), color = SumikaColors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                            val native = languageName(code)
                            if (!native.equals(englishName(code), ignoreCase = true) && native != "Multi") {
                                Text(native, color = SumikaColors.textSecondary, fontSize = 13.sp)
                            }
                        }
                        Switch(
                            checked = on,
                            onCheckedChange = { onChange(if (on) enabled - code else enabled + code) },
                            colors = SwitchDefaults.colors(checkedTrackColor = SumikaColors.accent, checkedThumbColor = Color.White),
                        )
                    }
                }
            }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done), color = SumikaColors.accent) } },
    )
}
