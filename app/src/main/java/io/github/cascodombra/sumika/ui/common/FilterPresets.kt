package io.github.cascodombra.sumika.ui.common

import android.content.Context
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Generic serialised state of a single extension filter (manga or anime).
 * Headers and separators are skipped when capturing.
 */
@Serializable
data class SavedFilterEntry(
    val type: String,
    val name: String,
    val index: Int,
    val text: String? = null,
    val bool: Boolean? = null,
    val num: Int? = null,
    val asc: Boolean? = null,
    val children: List<SavedFilterEntry> = emptyList(),
)

/** One named preset saved for a source. At most one preset per source should have [isDefault] = true. */
@Serializable
data class FilterPreset(
    val name: String,
    val isDefault: Boolean = false,
    val filters: List<SavedFilterEntry> = emptyList(),
)

/** Backup container for all presets of a single manga or anime source. */
@Serializable
data class SourceFilterPresets(
    val source: Long,
    val anime: Boolean = false,
    val presets: List<FilterPreset> = emptyList(),
)

/**
 * Saved source filter presets for both manga and anime Explore screens.
 * Stored per source id as JSON in a dedicated SharedPreferences file (no database migration).
 */
object FilterPresets {
    private const val PREFS = "filter_presets"
    private const val PREFIX_MANGA = "m_"
    private const val PREFIX_ANIME = "a_"

    internal const val TYPE_TEXT = "text"
    internal const val TYPE_CHECKBOX = "checkbox"
    internal const val TYPE_TRISTATE = "tristate"
    internal const val TYPE_SELECT = "select"
    internal const val TYPE_SORT = "sort"
    internal const val TYPE_GROUP = "group"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val listSerializer = ListSerializer(FilterPreset.serializer())

    // --- Manga FilterList capture / apply ---

    fun capture(filters: FilterList): List<SavedFilterEntry> = captureMangaItems(filters.list)

    private fun captureMangaItems(items: List<Filter<*>>): List<SavedFilterEntry> {
        val out = mutableListOf<SavedFilterEntry>()
        var pos = 0
        for (f in items) {
            when (f) {
                is Filter.Header, is Filter.Separator -> Unit
                is Filter.Text -> out += SavedFilterEntry(TYPE_TEXT, f.name, pos++, text = f.state)
                is Filter.CheckBox -> out += SavedFilterEntry(TYPE_CHECKBOX, f.name, pos++, bool = f.state)
                is Filter.TriState -> out += SavedFilterEntry(TYPE_TRISTATE, f.name, pos++, num = f.state)
                is Filter.Select<*> -> out += SavedFilterEntry(TYPE_SELECT, f.name, pos++, num = f.state)
                is Filter.Sort -> out += SavedFilterEntry(
                    TYPE_SORT,
                    f.name,
                    pos++,
                    num = f.state?.index,
                    asc = f.state?.ascending,
                )
                is Filter.Group<*> -> out += SavedFilterEntry(
                    TYPE_GROUP,
                    f.name,
                    pos++,
                    children = captureMangaItems(f.state.filterIsInstance<Filter<*>>()),
                )
            }
        }
        return out
    }

    /** Applies [entries] onto [filters] in place, matching by filter name and position. Unknown or mismatched entries are skipped. */
    fun apply(filters: FilterList, entries: List<SavedFilterEntry>) {
        applyMangaItems(filters.list, entries)
    }

    private fun applyMangaItems(items: List<Filter<*>>, entries: List<SavedFilterEntry>) {
        val live = items.filter { it !is Filter.Header && it !is Filter.Separator }
        if (live.isEmpty() || entries.isEmpty()) return
        val used = BooleanArray(live.size)
        val unmatched = mutableListOf<SavedFilterEntry>()

        // Pass 1: exact match on type, name and sibling position.
        for (entry in entries) {
            val idx = entry.index
            if (idx in live.indices && !used[idx] && matchesManga(live[idx], entry)) {
                applyOneManga(live[idx], entry)
                used[idx] = true
            } else {
                unmatched += entry
            }
        }

        // Pass 2: match remaining entries by type and name (handles shifted positions after extension updates).
        for (entry in unmatched) {
            val idx = findClosestUnused(live, used, entry) { f, e -> matchesManga(f, e) }
            if (idx >= 0) {
                applyOneManga(live[idx], entry)
                used[idx] = true
            }
        }
    }

    private fun matchesManga(filter: Filter<*>, entry: SavedFilterEntry): Boolean {
        if (!sameName(filter.name, entry.name)) return false
        return when (filter) {
            is Filter.Text -> entry.type == TYPE_TEXT
            is Filter.CheckBox -> entry.type == TYPE_CHECKBOX
            is Filter.TriState -> entry.type == TYPE_TRISTATE
            is Filter.Select<*> -> entry.type == TYPE_SELECT
            is Filter.Sort -> entry.type == TYPE_SORT
            is Filter.Group<*> -> entry.type == TYPE_GROUP
            else -> false
        }
    }

    private fun applyOneManga(filter: Filter<*>, entry: SavedFilterEntry) {
        when (filter) {
            is Filter.Text -> entry.text?.let { filter.state = it }
            is Filter.CheckBox -> entry.bool?.let { filter.state = it }
            is Filter.TriState -> entry.num?.takeIf { it in 0..2 }?.let { filter.state = it }
            is Filter.Select<*> -> entry.num?.takeIf { it in filter.values.indices }?.let { filter.state = it }
            is Filter.Sort -> {
                val i = entry.num
                val asc = entry.asc
                if (i != null && asc != null && i in filter.values.indices) {
                    filter.state = Filter.Sort.Selection(i, asc)
                }
            }
            is Filter.Group<*> -> applyMangaItems(filter.state.filterIsInstance<Filter<*>>(), entry.children)
            else -> Unit
        }
    }

    // --- Anime FilterList capture / apply ---

    fun captureAnime(filters: AnimeFilterList): List<SavedFilterEntry> = captureAnimeItems(filters.list)

    private fun captureAnimeItems(items: List<AnimeFilter<*>>): List<SavedFilterEntry> {
        val out = mutableListOf<SavedFilterEntry>()
        var pos = 0
        for (f in items) {
            when (f) {
                is AnimeFilter.Header, is AnimeFilter.Separator -> Unit
                is AnimeFilter.Text -> out += SavedFilterEntry(TYPE_TEXT, f.name, pos++, text = f.state)
                is AnimeFilter.CheckBox -> out += SavedFilterEntry(TYPE_CHECKBOX, f.name, pos++, bool = f.state)
                is AnimeFilter.TriState -> out += SavedFilterEntry(TYPE_TRISTATE, f.name, pos++, num = f.state)
                is AnimeFilter.Select<*> -> out += SavedFilterEntry(TYPE_SELECT, f.name, pos++, num = f.state)
                is AnimeFilter.Sort -> out += SavedFilterEntry(
                    TYPE_SORT,
                    f.name,
                    pos++,
                    num = f.state?.index,
                    asc = f.state?.ascending,
                )
                is AnimeFilter.Group<*> -> out += SavedFilterEntry(
                    TYPE_GROUP,
                    f.name,
                    pos++,
                    children = captureAnimeItems(f.state.filterIsInstance<AnimeFilter<*>>()),
                )
            }
        }
        return out
    }

    /** Applies [entries] onto [filters] in place, matching by filter name and position. Unknown or mismatched entries are skipped. */
    fun applyAnime(filters: AnimeFilterList, entries: List<SavedFilterEntry>) {
        applyAnimeItems(filters.list, entries)
    }

    private fun applyAnimeItems(items: List<AnimeFilter<*>>, entries: List<SavedFilterEntry>) {
        val live = items.filter { it !is AnimeFilter.Header && it !is AnimeFilter.Separator }
        if (live.isEmpty() || entries.isEmpty()) return
        val used = BooleanArray(live.size)
        val unmatched = mutableListOf<SavedFilterEntry>()

        for (entry in entries) {
            val idx = entry.index
            if (idx in live.indices && !used[idx] && matchesAnime(live[idx], entry)) {
                applyOneAnime(live[idx], entry)
                used[idx] = true
            } else {
                unmatched += entry
            }
        }

        for (entry in unmatched) {
            val idx = findClosestUnused(live, used, entry) { f, e -> matchesAnime(f, e) }
            if (idx >= 0) {
                applyOneAnime(live[idx], entry)
                used[idx] = true
            }
        }
    }

    private fun matchesAnime(filter: AnimeFilter<*>, entry: SavedFilterEntry): Boolean {
        if (!sameName(filter.name, entry.name)) return false
        return when (filter) {
            is AnimeFilter.Text -> entry.type == TYPE_TEXT
            is AnimeFilter.CheckBox -> entry.type == TYPE_CHECKBOX
            is AnimeFilter.TriState -> entry.type == TYPE_TRISTATE
            is AnimeFilter.Select<*> -> entry.type == TYPE_SELECT
            is AnimeFilter.Sort -> entry.type == TYPE_SORT
            is AnimeFilter.Group<*> -> entry.type == TYPE_GROUP
            else -> false
        }
    }

    private fun applyOneAnime(filter: AnimeFilter<*>, entry: SavedFilterEntry) {
        when (filter) {
            is AnimeFilter.Text -> entry.text?.let { filter.state = it }
            is AnimeFilter.CheckBox -> entry.bool?.let { filter.state = it }
            is AnimeFilter.TriState -> entry.num?.takeIf { it in 0..2 }?.let { filter.state = it }
            is AnimeFilter.Select<*> -> entry.num?.takeIf { it in filter.values.indices }?.let { filter.state = it }
            is AnimeFilter.Sort -> {
                val i = entry.num
                val asc = entry.asc
                if (i != null && asc != null && i in filter.values.indices) {
                    filter.state = AnimeFilter.Sort.Selection(i, asc)
                }
            }
            is AnimeFilter.Group<*> -> applyAnimeItems(filter.state.filterIsInstance<AnimeFilter<*>>(), entry.children)
            else -> Unit
        }
    }

    private fun sameName(a: String, b: String): Boolean = a.trim() == b.trim()

    private fun <T> findClosestUnused(
        live: List<T>,
        used: BooleanArray,
        entry: SavedFilterEntry,
        predicate: (T, SavedFilterEntry) -> Boolean,
    ): Int {
        var bestIdx = -1
        var bestDist = Int.MAX_VALUE
        for (i in live.indices) {
            if (used[i] || !predicate(live[i], entry)) continue
            val dist = kotlin.math.abs(i - entry.index)
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = i
            }
        }
        return bestIdx
    }

    // --- Pure list and JSON helpers ---

    fun encodeList(presets: List<FilterPreset>): String = json.encodeToString(listSerializer, presets)

    fun decodeList(raw: String?): List<FilterPreset> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(listSerializer, raw) }.getOrDefault(emptyList())
    }

    /** Adds [preset] or replaces an existing preset with the same name (case-insensitive), keeping default status cleanly. */
    fun upsert(list: List<FilterPreset>, preset: FilterPreset): List<FilterPreset> {
        val name = preset.name.trim()
        if (name.isEmpty()) return list
        val existingIdx = list.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        val updated = if (existingIdx >= 0) {
            val keepDefault = list[existingIdx].isDefault || preset.isDefault
            list.mapIndexed { i, p ->
                if (i == existingIdx) preset.copy(name = name, isDefault = keepDefault)
                else if (preset.isDefault) p.copy(isDefault = false)
                else p
            }
        } else {
            val base = if (preset.isDefault) list.map { it.copy(isDefault = false) } else list
            base + preset.copy(name = name)
        }
        return updated
    }

    /** Renames [oldName] to [newName]; if [newName] already exists, replaces it and preserves default status. */
    fun rename(list: List<FilterPreset>, oldName: String, newName: String): List<FilterPreset> {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return list
        val oldIdx = list.indexOfFirst { it.name.equals(oldName, ignoreCase = true) }
        if (oldIdx < 0) return list
        val moving = list[oldIdx]
        val conflict = list.withIndex().firstOrNull { (i, p) -> i != oldIdx && p.name.equals(trimmed, ignoreCase = true) }
        val isDef = moving.isDefault || (conflict?.value?.isDefault == true)
        return buildList {
            list.forEachIndexed { i, p ->
                when {
                    i == oldIdx -> add(moving.copy(name = trimmed, isDefault = isDef))
                    conflict != null && i == conflict.index -> Unit
                    else -> add(p)
                }
            }
        }
    }

    fun delete(list: List<FilterPreset>, name: String): List<FilterPreset> =
        list.filterNot { it.name.equals(name, ignoreCase = true) }

    fun setDefault(list: List<FilterPreset>, name: String, isDefault: Boolean): List<FilterPreset> = list.map {
        when {
            it.name.equals(name, ignoreCase = true) -> it.copy(isDefault = isDefault)
            isDefault -> it.copy(isDefault = false)
            else -> it
        }
    }

    /**
     * Merges [incoming] presets into [existing] by name. Existing entries are kept unchanged;
     * incoming default only applies if [existing] does not already have a default preset.
     */
    fun merge(existing: List<FilterPreset>, incoming: List<FilterPreset>): List<FilterPreset> {
        val result = existing.toMutableList()
        var hasDefault = result.any { it.isDefault }
        for (p in incoming) {
            val name = p.name.trim()
            if (name.isEmpty()) continue
            if (result.any { it.name.equals(name, ignoreCase = true) }) continue
            val makeDefault = p.isDefault && !hasDefault
            if (makeDefault) hasDefault = true
            result += p.copy(name = name, isDefault = makeDefault)
        }
        return result
    }

    // --- SharedPreferences storage ---

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(sourceId: Long, anime: Boolean) = (if (anime) PREFIX_ANIME else PREFIX_MANGA) + sourceId

    private fun writeList(context: Context, sourceId: Long, anime: Boolean, presets: List<FilterPreset>) {
        val e = prefs(context).edit()
        val k = key(sourceId, anime)
        if (presets.isEmpty()) e.remove(k) else e.putString(k, encodeList(presets))
        e.apply()
    }

    fun load(context: Context, sourceId: Long, anime: Boolean): List<FilterPreset> =
        decodeList(prefs(context).getString(key(sourceId, anime), null))

    fun defaultPreset(context: Context, sourceId: Long, anime: Boolean): FilterPreset? =
        load(context, sourceId, anime).firstOrNull { it.isDefault }

    fun save(context: Context, sourceId: Long, anime: Boolean, name: String, entries: List<SavedFilterEntry>): List<FilterPreset> {
        val updated = upsert(load(context, sourceId, anime), FilterPreset(name = name, filters = entries))
        writeList(context, sourceId, anime, updated)
        return updated
    }

    fun rename(context: Context, sourceId: Long, anime: Boolean, oldName: String, newName: String): List<FilterPreset> {
        val updated = rename(load(context, sourceId, anime), oldName, newName)
        writeList(context, sourceId, anime, updated)
        return updated
    }

    fun delete(context: Context, sourceId: Long, anime: Boolean, name: String): List<FilterPreset> {
        val updated = delete(load(context, sourceId, anime), name)
        writeList(context, sourceId, anime, updated)
        return updated
    }

    fun setDefault(context: Context, sourceId: Long, anime: Boolean, name: String, isDefault: Boolean): List<FilterPreset> {
        val updated = setDefault(load(context, sourceId, anime), name, isDefault)
        writeList(context, sourceId, anime, updated)
        return updated
    }

    /** Exports every saved preset across all manga and anime sources for backups. */
    fun exportAll(context: Context): List<SourceFilterPresets> {
        val all = prefs(context).all
        return all.mapNotNull { (k, v) ->
            val raw = v as? String ?: return@mapNotNull null
            val (anime, idStr) = when {
                k.startsWith(PREFIX_MANGA) -> false to k.removePrefix(PREFIX_MANGA)
                k.startsWith(PREFIX_ANIME) -> true to k.removePrefix(PREFIX_ANIME)
                else -> return@mapNotNull null
            }
            val sourceId = idStr.toLongOrNull() ?: return@mapNotNull null
            val presets = decodeList(raw)
            if (presets.isEmpty()) null else SourceFilterPresets(sourceId, anime, presets)
        }.sortedWith(compareBy({ it.anime }, { it.source }))
    }

    /** Merges backup presets into local storage by (source, anime, name). */
    fun importAll(context: Context, incoming: List<SourceFilterPresets>) {
        if (incoming.isEmpty()) return
        val p = prefs(context)
        val e = p.edit()
        for (group in incoming) {
            if (group.presets.isEmpty()) continue
            val k = key(group.source, group.anime)
            val existing = decodeList(p.getString(k, null))
            val merged = merge(existing, group.presets)
            if (merged.isNotEmpty()) e.putString(k, encodeList(merged))
        }
        e.apply()
    }
}
