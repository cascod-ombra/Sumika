package io.github.cascodombra.sumika.backup

import android.content.Context
import androidx.room.withTransaction
import io.github.cascodombra.sumika.data.with
import io.github.cascodombra.sumika.data.info
import io.github.cascodombra.sumika.data.SeriesInfo
import io.github.cascodombra.sumika.data.EditedInfo
import io.github.cascodombra.sumika.data.ActivityEntity
import io.github.cascodombra.sumika.data.AnimeCategoryEntity
import io.github.cascodombra.sumika.data.AnimeCategoryLink
import io.github.cascodombra.sumika.data.AnimeEntity
import io.github.cascodombra.sumika.data.CategoryEntity
import io.github.cascodombra.sumika.data.ChapterEntity
import io.github.cascodombra.sumika.data.EpisodeEntity
import io.github.cascodombra.sumika.data.MangaCategory
import io.github.cascodombra.sumika.data.MangaEntity
import io.github.cascodombra.sumika.data.ScanlatorPriority
import io.github.cascodombra.sumika.data.SumikaDatabase
import io.github.cascodombra.sumika.ui.common.FilterPresets
import io.github.cascodombra.sumika.ui.common.SourceFilterPresets
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/*
 * Backups. Sumika writes its own file: gzip-compressed JSON with the library, reading and watching progress,
 * read time, the Analytics activity, categories and settings. Extensions are not included (they come back from
 * their repositories), nor any sign-in token.
 *
 * Restore merges: nothing already on the phone is deleted. A chapter counts as read if it is read on either
 * side; times keep the larger value. The same file can be restored twice without counting anything twice.
 *
 * Backups made by other manga apps of the same family (.tachibk) can be imported too: library, categories,
 * chapter progress and history.
 */

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SumikaBackup(
    @kotlinx.serialization.EncodeDefault val format: String = FORMAT,
    val version: Int = 1,
    val createdAt: Long = 0,
    val manga: List<BManga> = emptyList(),
    val anime: List<BAnime> = emptyList(),
    val categories: List<BCategory> = emptyList(),
    val animeCategories: List<BCategory> = emptyList(),
    val settings: Map<String, JsonElement> = emptyMap(),
    val filterPresets: List<SourceFilterPresets> = emptyList(),
) {
    companion object {
        const val FORMAT = "sumika-backup"
    }
}

@Serializable
data class BCategory(val name: String, val order: Int, val hidden: Boolean = false)

@Serializable
data class BScanlator(val name: String, val rank: Int)

@Serializable
data class BActivity(val item: String, val day: Int, val hour: Int, val millis: Long, val at: Long)

@Serializable
data class BManga(
    val source: Long,
    val url: String,
    val title: String,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    val genres: String? = null,
    val status: Int = 0,
    val thumbnailUrl: String? = null,
    val favorite: Boolean = false,
    val dateAdded: Long = 0,
    val readerMode: String? = null,
    val readMillis: Long = 0,
    val lastReadAt: Long = 0,
    val anilistId: Int? = null,
    val malId: Int? = null,
    val categories: List<String> = emptyList(),
    val chapters: List<BChapter> = emptyList(),
    val activity: List<BActivity> = emptyList(),
    val note: String? = null,
    val readerOrientation: String? = null,
    val readerBackground: String? = null,
    val scanlators: List<BScanlator> = emptyList(),
    val autoDownload: Boolean = false,
    /** Details changed by hand, see EditedInfo; the fields above hold what is shown. */
    val sourceInfo: String? = null,
)

@Serializable
data class BChapter(
    val url: String,
    val name: String,
    val number: Float = -1f,
    val scanlator: String? = null,
    val dateUpload: Long = 0,
    val sourceOrder: Int = 0,
    val read: Boolean = false,
    val bookmark: Boolean = false,
    val lastPage: Int = 0,
    val pageCount: Int = 0,
    val lastReadAt: Long = 0,
    val readMillis: Long = 0,
)

@Serializable
data class BAnime(
    val source: Long,
    val url: String,
    val title: String,
    val description: String? = null,
    val genres: String? = null,
    val status: Int = 0,
    val thumbnailUrl: String? = null,
    val backgroundUrl: String? = null,
    val favorite: Boolean = false,
    val dateAdded: Long = 0,
    val watchMillis: Long = 0,
    val lastWatchedAt: Long = 0,
    val anilistId: Int? = null,
    val malId: Int? = null,
    val episodes: List<BEpisode> = emptyList(),
    val activity: List<BActivity> = emptyList(),
    val categories: List<String> = emptyList(),
    val note: String? = null,
    val autoDownload: Boolean = false,
    val author: String? = null,
    val artist: String? = null,
    val sourceInfo: String? = null,
)

@Serializable
data class BEpisode(
    val url: String,
    val name: String,
    val number: Float = -1f,
    val dateUpload: Long = 0,
    val sourceOrder: Int = 0,
    val seen: Boolean = false,
    val bookmark: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val lastWatchedAt: Long = 0,
    val watchMillis: Long = 0,
)

/** What a restore did, for the message shown afterwards. */
data class RestoreResult(val manga: Int, val anime: Int, val chapters: Int, val fromOtherApp: Boolean)

/** The file unpacks to more than [Backups.MAX_BACKUP_BYTES]: not a real backup. Retrying cannot help. */
class BackupTooLargeException : java.io.IOException("The backup file is too large")

object Backups {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private const val PREFS = "sumika_prefs"

    /** Settings never written to a backup: sign-ins and anything that looks like a secret. */
    internal fun isPrivateSetting(key: String): Boolean =
        listOf("token", "auth", "secret", "password", "session", "cookie").any { key.contains(it, ignoreCase = true) }

    /**
     * Settings excluded from both backup export and backup restore. The protection settings are among
     * them: a backup file from someone else must never turn off the app lock, the secure screen or
     * incognito, and a folder permission only works on the phone that granted it.
     */
    internal fun isExcludedSetting(key: String): Boolean =
        isPrivateSetting(key) ||
            key.startsWith("sync_") ||
            key.startsWith("auto_backup_") ||
            key.startsWith("migration_") ||
            // Tied to the account signed in on this phone.
            key.startsWith("track_pull") ||
            key.startsWith("app_lock_") ||
            key in PROTECTION_SETTINGS

    private val PROTECTION_SETTINGS = setOf("secure_screen", "incognito", "local_folder")

    /** Unpacked size limit: far above any real library, low enough that a hostile file cannot fill memory. */
    internal const val MAX_BACKUP_BYTES = 128L * 1024 * 1024

    internal fun InputStream.readAtMost(maxBytes: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = read(chunk)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw BackupTooLargeException()
            out.write(chunk, 0, n)
        }
        return out.toByteArray()
    }

    suspend fun build(context: Context, db: SumikaDatabase, now: Long = System.currentTimeMillis(), withSettings: Boolean = true): SumikaBackup {
        val cats = db.categories().allOnce()
        val catName = cats.associate { it.id to it.name }
        val links = db.categories().linksOnce().groupBy({ it.mangaId }, { catName[it.categoryId] })
        val activity = db.activity().allOnce()
        val manga = db.manga().keptOnce().map { m ->
            val chapters = db.chapters().list(m.id)
            val urlOf = chapters.associate { it.id to it.url }
            val scanlators = db.scanlatorPriorities().list(m.id).map { BScanlator(it.scanlator, it.rank) }
            BManga(
                m.source, m.url, m.title, m.author, m.artist, m.description, m.genres, m.status, m.thumbnailUrl,
                m.favorite, m.dateAdded, m.readerMode, m.readMillis, m.lastReadAt, m.anilistId, m.malId,
                links[m.id].orEmpty().filterNotNull(),
                chapters.filter { it.read || it.bookmark || it.lastPage > 0 || it.readMillis > 0 }.map {
                    BChapter(it.url, it.name, it.number, it.scanlator, it.dateUpload, it.sourceOrder, it.read, it.bookmark, it.lastPage, it.pageCount, it.lastReadAt, it.readMillis)
                },
                activity.filter { it.kind == ActivityEntity.KIND_MANGA && it.seriesId == m.id }
                    .mapNotNull { a -> urlOf[a.itemId]?.let { BActivity(it, a.day, a.hour, a.millis, a.at) } },
                note = m.note,
                readerOrientation = m.readerOrientation,
                readerBackground = m.readerBackground,
                scanlators = scanlators,
                // Which series fill the memory is each device's own choice: not in the shared folder.
                autoDownload = withSettings && m.favorite && m.autoDownload > 0,
                sourceInfo = m.sourceInfo,
            )
        }
        val animeCats = db.animeCategories().allOnce()
        val animeCatName = animeCats.associate { it.id to it.name }
        val animeLinks = db.animeCategories().linksOnce().groupBy({ it.animeId }, { animeCatName[it.categoryId] })
        val anime = db.anime().keptOnce().map { a ->
            val episodes = db.episodes().list(a.id)
            val urlOf = episodes.associate { it.id to it.url }
            BAnime(
                a.source, a.url, a.title, a.description, a.genres, a.status, a.thumbnailUrl, a.backgroundUrl,
                a.favorite, a.dateAdded, a.watchMillis, a.lastWatchedAt, a.anilistId, a.malId,
                episodes.filter { it.seen || it.bookmark || it.positionMs > 0 || it.watchMillis > 0 }.map {
                    BEpisode(it.url, it.name, it.number, it.dateUpload, it.sourceOrder, it.seen, it.bookmark, it.positionMs, it.durationMs, it.lastWatchedAt, it.watchMillis)
                },
                activity.filter { it.kind == ActivityEntity.KIND_ANIME && it.seriesId == a.id }
                    .mapNotNull { x -> urlOf[x.itemId]?.let { BActivity(it, x.day, x.hour, x.millis, x.at) } },
                categories = animeLinks[a.id].orEmpty().filterNotNull(),
                note = a.note,
                autoDownload = withSettings && a.favorite && a.autoDownload > 0,
                author = a.author, artist = a.artist, sourceInfo = a.sourceInfo,
            )
        }
        val settings = if (!withSettings) emptyMap() else context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
            .filterKeys { !isExcludedSetting(it) }
            .mapNotNull { (k, v) -> settingToJson(v)?.let { k to it } }.toMap()
        val filterPresets = FilterPresets.exportAll(context)
        return SumikaBackup(
            createdAt = now, manga = manga, anime = anime,
            categories = cats.map { BCategory(it.name, it.order, it.hidden) },
            animeCategories = animeCats.map { BCategory(it.name, it.order, it.hidden) }, settings = settings,
            filterPresets = filterPresets,
        )
    }

    suspend fun write(context: Context, db: SumikaDatabase, out: OutputStream, withSettings: Boolean = true): SumikaBackup {
        val backup = build(context, db, withSettings = withSettings)
        GZIPOutputStream(out).use { it.write(json.encodeToString(SumikaBackup.serializer(), backup).toByteArray()) }
        return backup
    }

    /**
     * Builds a manga-only .tachibk backup model from already-loaded database rows.
     * Categories are re-indexed sequentially so each has a unique order value (matching Mihon).
     */
    internal fun buildOtherApp(
        manga: List<MangaEntity>,
        chaptersByManga: Map<Long, List<ChapterEntity>>,
        categories: List<CategoryEntity>,
        categoryLinks: Map<Long, List<Long>>,
        sourceInfo: (Long) -> Pair<String, String>? = { null },
    ): OtherAppBackup {
        val favManga = manga.filter { it.favorite }
        val sortedCats = categories.sortedWith(compareBy({ it.order }, { it.name.lowercase() }))
        val oCategories = sortedCats.mapIndexed { index, c ->
            OCategory(name = c.name, order = index.toLong(), flags = 0L)
        }
        val orderByCatId = sortedCats.mapIndexed { index, c -> c.id to index.toLong() }.toMap()
        val oManga = favManga.map { m ->
            val chapters = chaptersByManga[m.id].orEmpty()
            val oChapters = chapters.map { c ->
                OChapter(
                    url = c.url,
                    name = c.name,
                    scanlator = c.scanlator?.takeIf { it.isNotBlank() },
                    read = c.read,
                    bookmark = c.bookmark,
                    lastPageRead = c.lastPage.coerceAtLeast(0).toLong(),
                    dateUpload = c.dateUpload.coerceAtLeast(0L),
                    chapterNumber = c.number,
                    sourceOrder = c.sourceOrder.toLong(),
                )
            }
            val oHistory = chapters
                .filter { it.lastReadAt > 0L || it.readMillis > 0L }
                .map { c ->
                    OHistory(
                        url = c.url,
                        lastRead = c.lastReadAt.coerceAtLeast(0L),
                        readDuration = c.readMillis.coerceAtLeast(0L),
                    )
                }
            val oTracking = buildList {
                val mal = m.malId
                if (mal != null && mal > 0) {
                    add(
                        OTracking(
                            syncId = TRACKER_MAL,
                            libraryId = 0L,
                            trackingUrl = "https://myanimelist.net/manga/$mal",
                            title = m.title,
                            mediaId = mal.toLong(),
                        ),
                    )
                }
                val al = m.anilistId
                if (al != null && al > 0) {
                    add(
                        OTracking(
                            syncId = TRACKER_ANILIST,
                            libraryId = 0L,
                            trackingUrl = "https://anilist.co/manga/$al",
                            title = m.title,
                            mediaId = al.toLong(),
                        ),
                    )
                }
            }
            val catOrders = categoryLinks[m.id].orEmpty()
                .mapNotNull { orderByCatId[it] }
                .distinct()
                .sorted()
            OManga(
                source = m.source,
                url = m.url,
                title = m.title,
                artist = m.artist?.takeIf { it.isNotBlank() },
                author = m.author?.takeIf { it.isNotBlank() },
                description = m.description?.takeIf { it.isNotBlank() },
                genre = m.genreList.map { it.trim() }.filter { it.isNotEmpty() },
                status = m.status,
                thumbnailUrl = m.thumbnailUrl?.takeIf { it.isNotBlank() },
                dateAdded = m.dateAdded.coerceAtLeast(0L),
                chapters = oChapters,
                categories = catOrders,
                tracking = oTracking,
                favorite = true,
                history = oHistory,
            )
        }
        val oSources = favManga.map { it.source }.distinct().sorted().mapNotNull { id ->
            val (name, lang) = sourceInfo(id) ?: return@mapNotNull null
            if (name.isBlank()) null else OSource(name = name, sourceId = id, language = lang)
        }
        return OtherAppBackup(manga = oManga, categories = oCategories, sources = oSources)
    }

    internal suspend fun buildOtherApp(
        db: SumikaDatabase,
        sourceInfo: (Long) -> Pair<String, String>? = { null },
    ): OtherAppBackup {
        val manga = db.manga().favoritesOnce()
        val chaptersByManga = manga.associate { it.id to db.chapters().list(it.id) }
        val categories = db.categories().allOnce()
        val links = db.categories().linksOnce().groupBy({ it.mangaId }, { it.categoryId })
        return buildOtherApp(manga, chaptersByManga, categories, links, sourceInfo)
    }

    @OptIn(ExperimentalSerializationApi::class)
    internal fun encodeOtherApp(backup: OtherAppBackup): ByteArray =
        ProtoBuf.encodeToByteArray(OtherAppBackup.serializer(), backup)

    /** Writes the manga library as a gzip-compressed .tachibk protobuf file. */
    suspend fun writeOtherApp(
        db: SumikaDatabase,
        out: OutputStream,
        sourceInfo: (Long) -> Pair<String, String>? = { null },
    ): Int {
        val backup = buildOtherApp(db, sourceInfo)
        GZIPOutputStream(out).use { it.write(encodeOtherApp(backup)) }
        return backup.manga.size
    }

    /** Reads a Sumika backup or another app's .tachibk, gzip-compressed or not. */
    @OptIn(ExperimentalSerializationApi::class)
    fun read(input: InputStream): Pair<SumikaBackup, Boolean> {
        val raw = BufferedInputStream(input).use { s ->
            s.mark(2)
            val gz = s.read() == 0x1f && s.read() == 0x8b
            s.reset()
            (if (gz) GZIPInputStream(s) else s).readAtMost(MAX_BACKUP_BYTES)
        }
        val start = raw.indexOfFirst { !it.toInt().toChar().isWhitespace() }
        if (start >= 0 && raw[start] == '{'.code.toByte()) {
            val text = raw.decodeToString()
            val b = json.decodeFromString(SumikaBackup.serializer(), text)
            // The field must really be there: any other JSON file would otherwise decode to an empty backup.
            require("\"${SumikaBackup.FORMAT}\"" in text && b.format == SumikaBackup.FORMAT) { "Not a Sumika backup" }
            return b to false
        }
        val other = ProtoBuf.decodeFromByteArray(OtherAppBackup.serializer(), raw)
        require(other.manga.isNotEmpty() || other.categories.isNotEmpty()) { "Empty or unknown backup" }
        return other.toSumika() to true
    }

    /** Merges [b] into the database; see the file comment for the rules. */
    suspend fun restore(context: Context, db: SumikaDatabase, b: SumikaBackup, fromOtherApp: Boolean): RestoreResult {
        var chapters = 0
        // Automatic downloads begin again from here: what the backup calls new may be months old.
        val now = System.currentTimeMillis()
        db.withTransaction {
            val existing = db.categories().allOnce().associateBy { it.name }.toMutableMap()
            for (c in b.categories) if (c.name !in existing) {
                val id = db.categories().insert(CategoryEntity(name = c.name, order = c.order, hidden = c.hidden))
                existing[c.name] = CategoryEntity(id, c.name, c.order, c.hidden)
            }
            for (m in b.manga) {
                val found = db.manga().find(m.source, m.url)
                val id = if (found == null) {
                    db.manga().insert(
                        MangaEntity(
                            source = m.source, url = m.url, title = m.title, author = m.author, artist = m.artist,
                            description = m.description, genres = m.genres, status = m.status, thumbnailUrl = m.thumbnailUrl,
                            favorite = m.favorite, dateAdded = m.dateAdded, readerMode = m.readerMode,
                            readMillis = m.readMillis, lastReadAt = m.lastReadAt, anilistId = m.anilistId, malId = m.malId,
                            note = m.note, readerOrientation = m.readerOrientation, readerBackground = m.readerBackground,
                            autoDownload = if (m.autoDownload && m.favorite) now else 0,
                            sourceInfo = m.sourceInfo,
                        ),
                    )
                } else {
                    db.manga().update(
                        found.with(found.info().merged(EditedInfo(SeriesInfo(m.title, m.author, m.artist, m.description, m.genres), m.sourceInfo))).copy(
                            favorite = found.favorite || m.favorite,
                            dateAdded = if (found.dateAdded == 0L) m.dateAdded else found.dateAdded,
                            readerMode = found.readerMode ?: m.readerMode,
                            readMillis = maxOf(found.readMillis, m.readMillis),
                            lastReadAt = maxOf(found.lastReadAt, m.lastReadAt),
                            anilistId = found.anilistId ?: m.anilistId,
                            malId = found.malId ?: m.malId,
                            note = found.note?.ifBlank { null } ?: m.note,
                            readerOrientation = found.readerOrientation ?: m.readerOrientation,
                            readerBackground = found.readerBackground ?: m.readerBackground,
                            autoDownload = if (found.autoDownload == 0L && m.autoDownload && (found.favorite || m.favorite)) now else found.autoDownload,
                        ),
                    )
                    found.id
                }
                val have = db.chapters().list(id).associateBy { it.url }
                val add = mutableListOf<ChapterEntity>()
                val change = mutableListOf<ChapterEntity>()
                for (c in m.chapters) {
                    val h = have[c.url]
                    if (h == null) {
                        add += ChapterEntity(
                            mangaId = id, url = c.url, name = c.name, number = c.number, scanlator = c.scanlator,
                            dateUpload = c.dateUpload, sourceOrder = c.sourceOrder, read = c.read, bookmark = c.bookmark,
                            lastPage = c.lastPage, pageCount = c.pageCount, lastReadAt = c.lastReadAt, readMillis = c.readMillis,
                        )
                    } else {
                        change += h.copy(
                            read = h.read || c.read, bookmark = h.bookmark || c.bookmark,
                            lastPage = if (c.lastReadAt > h.lastReadAt) c.lastPage else h.lastPage,
                            pageCount = maxOf(h.pageCount, c.pageCount),
                            lastReadAt = maxOf(h.lastReadAt, c.lastReadAt), readMillis = maxOf(h.readMillis, c.readMillis),
                        )
                    }
                }
                if (add.isNotEmpty()) db.chapters().insert(add)
                if (change.isNotEmpty()) db.chapters().update(change)
                chapters += m.chapters.size
                val cats = m.categories.mapNotNull { existing[it]?.id }
                if (cats.isNotEmpty()) db.categories().link(cats.map { MangaCategory(id, it) })
                if (m.scanlators.isNotEmpty() && db.scanlatorPriorities().list(id).isEmpty()) {
                    db.scanlatorPriorities().insert(m.scanlators.map { ScanlatorPriority(id, it.name, it.rank) })
                }
                if (m.activity.isNotEmpty()) {
                    val ids = db.chapters().list(id).associate { it.url to it.id }
                    for (a in m.activity) ids[a.item]?.let { db.activity().insert(ActivityEntity(ActivityEntity.KIND_MANGA, it, id, a.day, a.hour, a.millis, a.at)) }
                }
            }
            val animeExisting = db.animeCategories().allOnce().associateBy { it.name }.toMutableMap()
            for (c in b.animeCategories) if (c.name !in animeExisting) {
                val id = db.animeCategories().insert(AnimeCategoryEntity(name = c.name, order = c.order, hidden = c.hidden))
                animeExisting[c.name] = AnimeCategoryEntity(id, c.name, c.order, c.hidden)
            }
            for (a in b.anime) {
                val found = db.anime().find(a.source, a.url)
                val id = if (found == null) {
                    db.anime().insert(
                        AnimeEntity(
                            source = a.source, url = a.url, title = a.title, description = a.description, genres = a.genres,
                            status = a.status, thumbnailUrl = a.thumbnailUrl, backgroundUrl = a.backgroundUrl,
                            favorite = a.favorite, dateAdded = a.dateAdded, watchMillis = a.watchMillis,
                            lastWatchedAt = a.lastWatchedAt, anilistId = a.anilistId, malId = a.malId,
                            note = a.note,
                            autoDownload = if (a.autoDownload && a.favorite) now else 0,
                            author = a.author, artist = a.artist, sourceInfo = a.sourceInfo,
                        ),
                    )
                } else {
                    db.anime().update(
                        found.with(found.info().merged(EditedInfo(SeriesInfo(a.title, a.author, a.artist, a.description, a.genres), a.sourceInfo))).copy(
                            favorite = found.favorite || a.favorite,
                            dateAdded = if (found.dateAdded == 0L) a.dateAdded else found.dateAdded,
                            watchMillis = maxOf(found.watchMillis, a.watchMillis),
                            lastWatchedAt = maxOf(found.lastWatchedAt, a.lastWatchedAt),
                            anilistId = found.anilistId ?: a.anilistId, malId = found.malId ?: a.malId,
                            note = found.note?.ifBlank { null } ?: a.note,
                            autoDownload = if (found.autoDownload == 0L && a.autoDownload && (found.favorite || a.favorite)) now else found.autoDownload,
                        ),
                    )
                    found.id
                }
                val have = db.episodes().list(id).associateBy { it.url }
                val add = mutableListOf<EpisodeEntity>()
                val change = mutableListOf<EpisodeEntity>()
                for (e in a.episodes) {
                    val h = have[e.url]
                    if (h == null) {
                        add += EpisodeEntity(
                            animeId = id, url = e.url, name = e.name, number = e.number, dateUpload = e.dateUpload,
                            sourceOrder = e.sourceOrder, seen = e.seen, bookmark = e.bookmark, positionMs = e.positionMs,
                            durationMs = e.durationMs, lastWatchedAt = e.lastWatchedAt, watchMillis = e.watchMillis,
                        )
                    } else {
                        change += h.copy(
                            seen = h.seen || e.seen, bookmark = h.bookmark || e.bookmark,
                            positionMs = if (e.lastWatchedAt > h.lastWatchedAt) e.positionMs else h.positionMs,
                            durationMs = maxOf(h.durationMs, e.durationMs),
                            lastWatchedAt = maxOf(h.lastWatchedAt, e.lastWatchedAt), watchMillis = maxOf(h.watchMillis, e.watchMillis),
                        )
                    }
                }
                if (add.isNotEmpty()) db.episodes().insert(add)
                if (change.isNotEmpty()) db.episodes().update(change)
                val animeCatIds = a.categories.mapNotNull { animeExisting[it]?.id }
                if (animeCatIds.isNotEmpty()) db.animeCategories().link(animeCatIds.map { AnimeCategoryLink(id, it) })
                chapters += a.episodes.size
                if (a.activity.isNotEmpty()) {
                    val ids = db.episodes().list(id).associate { it.url to it.id }
                    for (x in a.activity) ids[x.item]?.let { db.activity().insert(ActivityEntity(ActivityEntity.KIND_ANIME, it, id, x.day, x.hour, x.millis, x.at)) }
                }
            }
        }
        if (b.settings.isNotEmpty()) {
            val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            for ((k, v) in b.settings) if (!isExcludedSetting(k)) putSetting(e, k, v)
            e.apply()
        }
        if (b.filterPresets.isNotEmpty()) {
            FilterPresets.importAll(context, b.filterPresets)
        }
        return RestoreResult(b.manga.size, b.anime.size, chapters, fromOtherApp)
    }

    private fun settingToJson(v: Any?): JsonElement? = when (v) {
        is Boolean -> kotlinx.serialization.json.buildJsonObject { put("b", JsonPrimitive(v)) }
        is Int -> kotlinx.serialization.json.buildJsonObject { put("i", JsonPrimitive(v)) }
        is Long -> kotlinx.serialization.json.buildJsonObject { put("l", JsonPrimitive(v)) }
        is Float -> kotlinx.serialization.json.buildJsonObject { put("f", JsonPrimitive(v)) }
        is String -> kotlinx.serialization.json.buildJsonObject { put("s", JsonPrimitive(v)) }
        is Set<*> -> kotlinx.serialization.json.buildJsonObject {
            put("set", kotlinx.serialization.json.JsonArray(v.filterIsInstance<String>().map { JsonPrimitive(it) }))
        }
        else -> null
    }

    private fun putSetting(e: android.content.SharedPreferences.Editor, k: String, v: JsonElement) {
        val o = v as? kotlinx.serialization.json.JsonObject ?: return
        val (type, value) = o.entries.firstOrNull() ?: return
        val p = value as? JsonPrimitive
        when (type) {
            "b" -> p?.booleanOrNull?.let { e.putBoolean(k, it) }
            "i" -> p?.longOrNull?.let { e.putInt(k, it.toInt()) }
            "l" -> p?.longOrNull?.let { e.putLong(k, it) }
            "f" -> p?.content?.toFloatOrNull()?.let { e.putFloat(k, it) }
            "s" -> p?.content?.let { e.putString(k, it) }
            "set" -> (value as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }?.toSet()?.let { e.putStringSet(k, it) }
        }
    }
}
