package sumika.host

import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A filter of a source, manga or anime: what the app shows, and how to put back what was chosen. */
private class Knob(
    val kind: String,
    val name: String,
    val values: List<String> = emptyList(),
    val state: JsonElement = JsonNull,
    val inside: List<Knob> = emptyList(),
    val set: (JsonElement) -> Unit = {},
)

private fun JsonElement.number() = jsonPrimitive.intOrNull ?: 0

private fun manga(f: Any?): Knob? = when (f) {
    is Filter.Header -> Knob("header", f.name)
    is Filter.Separator -> Knob("line", f.name)
    is Filter.CheckBox -> Knob("check", f.name, state = JsonPrimitive(if (f.state) 1 else 0)) { f.state = it.number() == 1 }
    is Filter.TriState -> Knob("three", f.name, state = JsonPrimitive(f.state)) { f.state = it.number().coerceIn(0, 2) }
    is Filter.Text -> Knob("text", f.name, state = JsonPrimitive(f.state)) { f.state = it.jsonPrimitive.contentOrNull.orEmpty() }
    is Filter.Select<*> -> Knob("select", f.name, f.values.map { it.toString() }, JsonPrimitive(f.state)) { v -> v.number().takeIf { it in f.values.indices }?.let { f.state = it } }
    is Filter.Sort -> Knob("sort", f.name, f.values.toList(), order(f.state?.index, f.state?.ascending)) { v ->
        place(v, f.values.size)?.let { f.state = Filter.Sort.Selection(it.first, it.second) }
    }
    is Filter.Group<*> -> Knob("group", f.name, inside = f.state.map { manga(it) ?: Knob("other", "") })
    else -> null
}

private fun anime(f: Any?): Knob? = when (f) {
    is AnimeFilter.Header -> Knob("header", f.name)
    is AnimeFilter.Separator -> Knob("line", f.name)
    is AnimeFilter.CheckBox -> Knob("check", f.name, state = JsonPrimitive(if (f.state) 1 else 0)) { f.state = it.number() == 1 }
    is AnimeFilter.TriState -> Knob("three", f.name, state = JsonPrimitive(f.state)) { f.state = it.number().coerceIn(0, 2) }
    is AnimeFilter.Text -> Knob("text", f.name, state = JsonPrimitive(f.state)) { f.state = it.jsonPrimitive.contentOrNull.orEmpty() }
    is AnimeFilter.Select<*> -> Knob("select", f.name, f.values.map { it.toString() }, JsonPrimitive(f.state)) { v -> v.number().takeIf { it in f.values.indices }?.let { f.state = it } }
    is AnimeFilter.Sort -> Knob("sort", f.name, f.values.toList(), order(f.state?.index, f.state?.ascending)) { v ->
        place(v, f.values.size)?.let { f.state = AnimeFilter.Sort.Selection(it.first, it.second) }
    }
    is AnimeFilter.Group<*> -> Knob("group", f.name, inside = f.state.map { anime(it) ?: Knob("other", "") })
    else -> null
}

/** An order is twice its place, plus one when it goes up. */
private fun order(index: Int?, up: Boolean?): JsonElement = JsonPrimitive(if (index == null) -1 else index * 2 + if (up == true) 1 else 0)
private fun place(v: JsonElement, size: Int): Pair<Int, Boolean>? = v.number().takeIf { it in 0 until size * 2 }?.let { it / 2 to (it % 2 == 1) }

private fun show(all: List<Knob>): JsonArray = buildJsonArray {
    for (k in all) add(buildJsonObject {
        put("kind", k.kind)
        put("name", k.name)
        put("state", k.state)
        if (k.values.isNotEmpty()) put("values", JsonArray(k.values.map { JsonPrimitive(it) }))
        if (k.kind == "group") put("inside", show(k.inside))
    })
}

/** Only what was changed comes back: the place of each filter, with its name in case the list is another by now. */
private fun put(all: List<Knob>, chosen: JsonArray) {
    for (c in chosen.map { it.jsonObject }) {
        var level = all
        var knob: Knob? = null
        for (i in c["at"]!!.jsonArray) {
            knob = level.getOrNull(i.number())
            level = knob?.inside.orEmpty()
        }
        val value = c["value"] ?: continue
        knob?.takeIf { it.name == c["name"]?.jsonPrimitive?.contentOrNull }?.set?.invoke(value)
    }
}

internal fun Shop.filters(): JsonElement = show((manga?.getFilterList()?.map { manga(it) } ?: anime!!.getFilterList().map { anime(it) }).map { it ?: Knob("other", "") })

internal fun chosen(list: FilterList, r: JsonObject): FilterList = list.also { l ->
    (r["filters"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let { put(l.map { f -> manga(f) ?: Knob("other", "") }, it) }
}

internal fun chosen(list: AnimeFilterList, r: JsonObject): AnimeFilterList = list.also { l ->
    (r["filters"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let { put(l.map { f -> anime(f) ?: Knob("other", "") }, it) }
}
