package io.github.cascodombra.sumika.anime

import androidx.room.withTransaction
import io.github.cascodombra.sumika.tracking.recordCompletion
import android.content.Context
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.Hoster.Companion.toHosterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import io.github.cascodombra.sumika.AppPrefs
import io.github.cascodombra.sumika.data.AnimeEntity
import io.github.cascodombra.sumika.data.Incognito
import io.github.cascodombra.sumika.data.Shelf
import io.github.cascodombra.sumika.data.blank
import io.github.cascodombra.sumika.data.seenIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import io.github.cascodombra.sumika.data.AnimeHistoryRow
import io.github.cascodombra.sumika.data.AnimeLibraryRow
import io.github.cascodombra.sumika.data.EpisodeEntity
import io.github.cascodombra.sumika.data.EpisodeUpdateRow
import io.github.cascodombra.sumika.data.MissingSourceException
import io.github.cascodombra.sumika.data.Scores
import io.github.cascodombra.sumika.data.SumikaDatabase
import io.github.cascodombra.sumika.data.guessNumber
import io.github.cascodombra.sumika.data.InfoField
import io.github.cascodombra.sumika.data.SeriesInfo
import io.github.cascodombra.sumika.data.info
import io.github.cascodombra.sumika.data.with
import io.github.cascodombra.sumika.extension.ExtensionManager
import io.github.cascodombra.sumika.image.deleteCustomCoverFile
import io.github.cascodombra.sumika.image.evictCoverCache
import io.github.cascodombra.sumika.image.localCoverFile
import io.github.cascodombra.sumika.image.normalizeNote
import io.github.cascodombra.sumika.image.saveCustomCover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** One playable stream: the video and the hoster (server) it came from. */
data class VideoOption(val hoster: String, val video: Video) {
    val label: String get() = listOf(hoster, video.videoTitle).filter { it.isNotBlank() && it != Hoster.NO_HOSTER_LIST }.distinct().joinToString(" · ").ifBlank { "Video" }
}

/** Anime, episodes and watch progress: the bridge between the database and anime extensions. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AnimeLibrary internal constructor(
    private val context: Context,
    private val db: SumikaDatabase,
    private val extensions: ExtensionManager,
    internal val servers: LocalVideoServers,
    private val onEpisodesWatched: ((List<Long>) -> Unit)? = null,
) {
    private val animeDao = db.anime()
    private val episodeDao = db.episodes()
    private val activityDao = db.activity()

    fun source(id: Long): AnimeSource? = extensions.animeSource(id)

    // During an incognito session everything the pages read shows the session's progress instead of the real one (see Incognito).
    private val shelf get() = Incognito.session.value?.anime

    fun anime(id: Long): Flow<AnimeEntity?> = combine(animeDao.observe(id), Incognito.anime) { a, s -> a?.seenIn(s) }
    fun episodes(animeId: Long): Flow<List<EpisodeEntity>> =
        combine(episodeDao.observe(animeId), Incognito.anime) { list, s -> if (s == null) list else list.map { it.seenIn(s) } }
    fun library(): Flow<List<AnimeLibraryRow>> = Incognito.anime.map { it != null }.distinctUntilChanged().flatMapLatest { private ->
        if (!private) animeDao.library()
        else combine(animeDao.libraryUnseen(), Incognito.anime) { rows, s -> rows.map { it.seenIn(s ?: Shelf()) } }
    }
    private val categoryDao = db.animeCategories()
    fun categories() = categoryDao.all()
    fun categoryLinks() = categoryDao.links()

    /** Series to keep unnamed until the hidden categories are shown. */
    fun hiddenSeries(): Flow<Set<Long>> = combine(categories(), categoryLinks()) { categories, links ->
        io.github.cascodombra.sumika.data.hiddenOnlySeries(links, categories.filter { it.hidden }.mapTo(HashSet()) { it.id }, { it.animeId }, { it.categoryId })
    }

    suspend fun addCategory(name: String) = categoryDao.insert(io.github.cascodombra.sumika.data.AnimeCategoryEntity(name = name.trim()))
    suspend fun renameCategory(id: Long, name: String) = categoryDao.rename(id, name.trim())
    suspend fun setCategoryHidden(id: Long, hidden: Boolean) = categoryDao.setHidden(id, hidden)
    suspend fun deleteCategory(id: Long) = categoryDao.delete(id)
    suspend fun categoriesOf(animeId: Long): List<Long> = categoryDao.categoriesOf(animeId)
    suspend fun setCategories(animeId: Long, ids: List<Long>) = categoryDao.setCategories(animeId, ids)
    fun history(limit: Int = 200): Flow<List<AnimeHistoryRow>> = Incognito.anime.flatMapLatest { s ->
        if (s == null) return@flatMapLatest animeDao.history(limit)
        val order = s.recent(limit)
        animeDao.byIds(order).map { found ->
            val byId = found.associateBy { it.id }
            order.mapNotNull { id ->
                val last = s.lastItem(id)?.let { episodeDao.get(it.key) }?.seenIn(s)
                byId[id]?.let { AnimeHistoryRow(it.seenIn(s), last?.id, last?.name, last?.positionMs, last?.durationMs, last?.seen) }
            }
        }
    }
    fun updates(limit: Int = 300): Flow<List<EpisodeUpdateRow>> =
        combine(episodeDao.updates(limit), Incognito.anime) { rows, s -> if (s == null) rows else rows.map { it.copy(episode = it.episode.seenIn(s)) } }
    fun customCovers(): Flow<Map<Pair<Long, String>, String>> =
        animeDao.customCovers().map { list -> list.associate { (it.source to it.url) to it.customCover } }
    suspend fun favoritesOnce(): List<AnimeEntity> = animeDao.favoritesOnce()
    suspend fun foundSince(since: Long): List<EpisodeUpdateRow> = episodeDao.foundSince(since)
    suspend fun newestReleases(now: Long): Map<Long, io.github.cascodombra.sumika.data.NewestRelease> = episodeDao.newestReleases(now).associateBy { it.id }
    suspend fun animeOnce(id: Long): AnimeEntity? = animeDao.get(id)?.seenIn(shelf)
    suspend fun episode(id: Long): EpisodeEntity? = episodeDao.get(id)?.seenIn(shelf)
    suspend fun episodesOnce(animeId: Long): List<EpisodeEntity> = episodeDao.list(animeId).map { it.seenIn(shelf) }

    suspend fun clearHistory(animeId: Long, markUnwatched: Boolean = false) {
        if (Incognito.on) Incognito.updateAnime { it.clear(animeId, markUnwatched) } else clearRealHistory(animeId, markUnwatched)
    }

    private suspend fun clearRealHistory(animeId: Long, markUnwatched: Boolean = false) = db.withTransaction {
        animeDao.clearHistory(animeId)
        if (markUnwatched) episodeDao.clearHistoryAndUnseen(animeId) else episodeDao.clearHistory(animeId)
    }

    /** The anime tapped in a catalogue: creates it in the database if new and returns its id. */
    suspend fun open(source: AnimeSource, anime: SAnime): Long = withContext(Dispatchers.IO) {
        animeDao.find(source.id, anime.url)?.let { return@withContext it.id }
        val id = animeDao.insert(
            AnimeEntity(
                source = source.id,
                url = anime.url,
                title = anime.title,
                thumbnailUrl = anime.thumbnail_url,
                backgroundUrl = runCatching { anime.background_url }.getOrNull(),
                author = anime.author,
                artist = anime.artist,
                description = anime.description,
                genres = anime.genreNames().joinToString("\n").ifEmpty { null },
                status = anime.status,
            ),
        )
        if (id > 0) id else animeDao.find(source.id, anime.url)!!.id
    }

    /**
     * Downloads details and episodes from the source and saves them. Errors reach the caller.
     * Without [withDetails] only the episode list is asked for (one request instead of two for most sources).
     */
    suspend fun refresh(animeId: Long, withDetails: Boolean = true) = withContext(Dispatchers.IO) {
        val entity = animeDao.get(animeId) ?: error("Anime not found")
        val source = source(entity.source) ?: throw MissingSourceException()
        val existing = episodeDao.list(animeId).map { it.toSEpisode() }
        val askDetails = withDetails || !entity.initialized
        val sAnime = entity.toSAnime()
        val update = source.getAnimeEpisodeUpdate(sAnime, existing, fetchDetails = askDetails, fetchEpisodes = true)
        if (update.episodes.isEmpty() && existing.isNotEmpty()) throw io.github.cascodombra.sumika.data.EmptySourceList()
        val details = if (askDetails) update.anime else sAnime
        val now = System.currentTimeMillis()
        // Read again: a heart, a note or a switch changed while the site was answering must stay.
        if (askDetails) db.withTransaction {
            val entity = animeDao.get(animeId) ?: return@withTransaction
            val info = entity.info()
            val old = info.source
            val fresh = SeriesInfo(
                title = details.title.ifBlank { old.title },
                author = details.author ?: old.author,
                artist = details.artist ?: old.artist,
                description = details.description ?: old.description,
                genres = details.genreNames().joinToString("\n").ifEmpty { old.genres },
            )
            animeDao.update(
                entity.with(info.refreshed(fresh)).copy(
                    status = details.status,
                    thumbnailUrl = details.thumbnail_url ?: entity.thumbnailUrl,
                    backgroundUrl = runCatching { details.background_url }.getOrNull() ?: entity.backgroundUrl,
                    initialized = true,
                    coverColorDone = entity.coverColorDone && (details.thumbnail_url == null || details.thumbnail_url == entity.thumbnailUrl),
                ),
            )
        }
        val http = source as? AnimeHttpSource
        val fresh = update.episodes.mapIndexed { i, e ->
            runCatching { http?.prepareNewEpisode(e, details) }
            EpisodeEntity(
                animeId = animeId,
                url = e.url,
                name = e.name.ifBlank { "Episode" },
                number = e.episode_number.takeIf { it >= 0 } ?: guessNumber(e.name),
                scanlator = e.scanlator?.takeIf { it.isNotBlank() },
                summary = runCatching { e.summary }.getOrNull()?.takeIf { it.isNotBlank() },
                filler = runCatching { e.fillermark }.getOrDefault(false),
                dateUpload = e.date_upload,
                sourceOrder = i,
                dateFetch = now,
            )
        }.distinctBy { it.url }
        episodeDao.sync(animeId, fresh, io.github.cascodombra.sumika.tracking.TrackPull.reached(context, db, animeId, "anime"))
        // Last: a check cut short before this point has not been done.
        animeDao.setLastRefresh(animeId, now)
    }

    /** Moves an anime to another source, carrying watched episodes, positions and watch time. Returns the new id. */
    suspend fun migrate(fromId: Long, source: AnimeSource, target: SAnime, options: io.github.cascodombra.sumika.data.MigrationOptions): Long = withContext(Dispatchers.IO) {
        val old = animeDao.get(fromId) ?: error("Anime not found")
        val toId = open(source, target)
        if (toId == fromId) return@withContext toId
        refresh(toId)
        // All or nothing, and seen by the pages at once: a series of a hidden category must never show up there on the way.
        db.withTransaction {
            val oldEpisodes = episodeDao.list(fromId)
            val newEpisodes = episodeDao.list(toId)
            if (newEpisodes.isEmpty() && oldEpisodes.isNotEmpty()) throw io.github.cascodombra.sumika.data.EmptySourceList()
            if (options.categories) categoryDao.carry(fromId, toId)
            if (options.chapters) {
                val moved = io.github.cascodombra.sumika.data.transferProgress(
                    oldEpisodes.map { io.github.cascodombra.sumika.data.Progress(it.number, it.seen, it.positionMs, it.watchMillis, it.lastWatchedAt) },
                    newEpisodes.map { it.number },
                )
                val changed = newEpisodes.zip(moved).mapNotNull { (e, p) ->
                    p?.let { e.copy(seen = e.seen || it.done, positionMs = if (it.done) e.positionMs else it.position, watchMillis = e.watchMillis + it.millis, lastWatchedAt = maxOf(e.lastWatchedAt, it.lastAt)) }
                }
                if (changed.isNotEmpty()) episodeDao.update(changed)
            }
            // Both read again: they may have changed while the new source was answering.
            val old = animeDao.get(fromId) ?: old
            val fresh = animeDao.get(toId)!!
            animeDao.update(
                fresh.with(old.info().carriedTo(fresh.info(), System.currentTimeMillis())).copy(
                    favorite = true,
                    dateAdded = if (old.favorite && old.dateAdded > 0) old.dateAdded else System.currentTimeMillis(),
                    watchMillis = fresh.watchMillis + if (options.chapters) old.watchMillis else 0,
                    lastWatchedAt = maxOf(fresh.lastWatchedAt, if (options.chapters) old.lastWatchedAt else 0),
                    autoDownload = if (fresh.autoDownload == 0L && old.autoDownload > 0) System.currentTimeMillis() else fresh.autoDownload,
                ),
            )
            if (options.chapters) {
                clearRealHistory(fromId)
                activityDao.moveSeries(io.github.cascodombra.sumika.data.ActivityEntity.KIND_ANIME, fromId, toId)
            }
            if (!options.keepOriginal) animeDao.setFavorite(fromId, false, old.dateAdded)
        }
        toId
    }

    /** New episodes found from now on download by themselves, or no longer do. */
    suspend fun setAutoDownload(animeId: Long, on: Boolean) = animeDao.setAutoDownload(animeId, if (on) System.currentTimeMillis() else 0)

    suspend fun setFavorite(animeId: Long, favorite: Boolean) = animeDao.setFavorite(animeId, favorite, System.currentTimeMillis())
    suspend fun setCoverColor(animeId: Long, color: Int?) = animeDao.setCoverColor(animeId, color)
    suspend fun setNote(animeId: Long, note: String?) = animeDao.setNote(animeId, normalizeNote(note))

    /** Changes the details by hand: they stay as written when the source is asked again. */
    suspend fun editInfo(animeId: Long, values: Map<InfoField, String?>, restored: Set<InfoField>) = db.withTransaction {
        val entity = animeDao.get(animeId) ?: return@withTransaction
        val edited = entity.with(entity.info().edit(values, System.currentTimeMillis(), restored))
        // The list page was found by title: the new one may lead to a better match.
        animeDao.update(if (edited.title != entity.title) edited.copy(scoresAt = 0) else edited)
    }

    suspend fun setCustomCover(animeId: Long, path: String?) = animeDao.setCustomCover(animeId, path)

    /** Copies the picked image into app storage, updates the DB, and triggers accent color recomputation. */
    suspend fun updateCustomCover(animeId: Long, uri: android.net.Uri): Result<String> = runCatching {
        val path = saveCustomCover(context, uri, isAnime = true, id = animeId)
        db.withTransaction {
            animeDao.setCustomCover(animeId, path)
            animeDao.clearCoverColorDone(animeId)
        }
        path
    }.onFailure { android.util.Log.w("Sumika", "Failed to update custom cover for anime $animeId", it) }

    /** Deletes any custom cover file for [animeId], clears the DB path, and triggers accent color recomputation. */
    suspend fun resetCustomCover(animeId: Long) = withContext(Dispatchers.IO) {
        val stored = animeDao.get(animeId)?.customCover
        if (!stored.isNullOrBlank()) {
            val file = localCoverFile(stored)
            evictCoverCache(context, file.absolutePath, file.lastModified())
        }
        deleteCustomCoverFile(context.filesDir, isAnime = true, id = animeId, storedPath = stored)
        db.withTransaction {
            animeDao.setCustomCover(animeId, null)
            animeDao.clearCoverColorDone(animeId)
        }
    }
    // In chunks: Android 8-11 allow at most 999 values in one query.
    suspend fun setSeen(ids: List<Long>, seen: Boolean) {
        if (Incognito.on) {
            val blanks = ids.chunked(500).flatMap { episodeDao.byIds(it) }.associate { it.id to it.blank() }
            return Incognito.updateAnime { it.setDone(blanks, seen) }
        }
        ids.chunked(500).forEach { batch ->
            recordCompletion(context, db, "anime", batch, seen) {
                episodeDao.setSeen(batch, seen)
            }
        }
        if (seen && PlayerSettings.deleteAfterWatched(context)) {
            onEpisodesWatched?.invoke(ids)
        }
    }

    /** Saves where playback is. Past the "watched" share of the length (85% by default) it counts as watched. */
    suspend fun saveProgress(episodeId: Long, positionMs: Long, durationMs: Long, session: Int?, allowAutoDelete: Boolean = true) {
        if (durationMs <= 0) return
        val seen = positionMs >= durationMs * (PlayerSettings.seenPercent(context) / 100.0)
        // Played in incognito: it never reaches the database, even if the session has just ended.
        if (session != null) {
            val blank = episodeDao.get(episodeId)?.blank() ?: return
            return Incognito.updateAnime(session) { it.progress(episodeId, blank, positionMs.coerceAtLeast(0), durationMs, seen, System.currentTimeMillis()) }
        }
        recordCompletion(context, db, "anime", listOf(episodeId), seen) {
            episodeDao.saveProgress(episodeId, positionMs.coerceAtLeast(0), durationMs, seen, System.currentTimeMillis())
        }
        if (allowAutoDelete && seen && PlayerSettings.deleteAfterWatched(context)) {
            onEpisodesWatched?.invoke(listOf(episodeId))
        }
    }

    /** All-time statistics; null when nothing was watched yet. */
    suspend fun stats(): io.github.cascodombra.sumika.data.Stats? = if (Incognito.on) null else withContext(Dispatchers.IO) {
        io.github.cascodombra.sumika.data.computeStats(activityDao.anime(Int.MIN_VALUE, Int.MAX_VALUE), io.github.cascodombra.sumika.data.ActivityEntity.KIND_ANIME)
    }

    suspend fun addWatchTime(episodeId: Long, animeId: Long, ms: Long, session: Int?) {
        if (ms <= 0) return
        val now = System.currentTimeMillis()
        if (session != null) {
            val blank = episodeDao.get(episodeId)?.blank() ?: return
            return Incognito.updateAnime(session) { it.addTime(episodeId, blank, ms, now) }
        }
        episodeDao.addWatchTime(episodeId, ms, now)
        animeDao.addWatchTime(animeId, ms, now)
        val local = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault())
        activityDao.record(io.github.cascodombra.sumika.data.ActivityEntity.KIND_ANIME, episodeId, animeId, local.toLocalDate().toEpochDay().toInt(), local.hour, ms, now)
    }

    suspend fun saveScores(animeId: Long, scores: Scores?, weekMs: Long, retryAfterMs: Long) {
        val now = System.currentTimeMillis()
        val at = if (scores?.malFailed == true) now - weekMs + retryAfterMs else now
        animeDao.setScores(animeId, scores?.anilistId, scores?.malId, scores?.anilistScore, scores?.malScore, at)
    }

    /** Next and previous episode in watching order (the reverse of the source's list). */
    suspend fun neighbours(episode: EpisodeEntity): Pair<EpisodeEntity?, EpisodeEntity?> {
        val list = episodesOnce(episode.animeId)
        val i = list.indexOfFirst { it.id == episode.id }
        if (i < 0) return null to null
        return list.getOrNull(i - 1) to list.getOrNull(i + 1)
    }

    /**
     * All playable videos of an episode, like Aniyomi does it: sources written for lib 16+ list
     * hosters (servers) first, older ones return videos directly. Lazy hosters and videos without a
     * final URL are resolved here, so the player only gets streams it can open.
     */
    suspend fun videos(episode: EpisodeEntity, anime: AnimeEntity): List<VideoOption> = withContext(Dispatchers.IO) {
        val source = source(anime.source) ?: throw MissingSourceException()
        val sEpisode = episode.toSEpisode()
        val hosters: List<Hoster> = if (source is AnimeHttpSource && hasHosters(source)) {
            source.getHosterList(sEpisode).let { with(source) { it.sortHosters() } }
        } else if (source is AnimeHttpSource) {
            @Suppress("DEPRECATION")
            source.getVideoList(sEpisode).let { with(source) { it.sortVideos() } }.toHosterList()
        } else {
            @Suppress("DEPRECATION")
            source.getVideoList(sEpisode).toHosterList()
        }
        // runCatching also catches a cancellation: a paused download must not go on to the next server.
        hosters.flatMap { hoster ->
            ensureActive()
            val list = runCatching { hoster.videoList ?: source.getVideoList(hoster) }.getOrDefault(emptyList())
            list.mapNotNull { v -> ensureActive(); runCatching { resolve(source, v) }.getOrNull()?.let { VideoOption(hoster.hosterName, it) } }
        }.sortedByDescending { it.video.preferred }
    }

    private suspend fun resolve(source: AnimeSource, video: Video): Video? {
        var v = video
        val http = source as? AnimeHttpSource ?: return v.takeIf { it.videoUrl.isNotBlank() && it.videoUrl != "null" }
        if (v.videoUrl.isBlank() || v.videoUrl == "null") {
            v = v.copy(videoUrl = http.getVideoUrl(v))
        }
        if (!v.initialized) v = http.resolveVideo(v) ?: return null
        return v.takeIf { it.videoUrl.isNotBlank() && it.videoUrl != "null" }?.let { servers.address(it, http.id) }
    }

    private fun hasHosters(source: AnimeHttpSource): Boolean {
        var current: Class<*> = source.javaClass
        while (current != ParsedAnimeHttpSource::class.java && current != AnimeHttpSource::class.java && current != Any::class.java) {
            if (current.declaredMethods.any { it.name in HOSTER_METHODS }) return true
            current = current.superclass ?: return false
        }
        return false
    }

    companion object {
        private val HOSTER_METHODS = setOf("getHosterList", "hosterListRequest", "hosterListParse")
    }
}

private fun SAnime.genreNames(): List<String> =
    genre?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

private fun AnimeEntity.toSAnime(): SAnime = SAnime.create().also {
    it.url = url
    // The source gets back its own words, never the ones changed by hand.
    val own = info().source
    it.title = own.title
    it.thumbnail_url = thumbnailUrl
    it.author = own.author
    it.artist = own.artist
    it.description = own.description
    it.genre = own.genres?.split('\n')?.filter { g -> g.isNotBlank() }?.joinToString(", ")?.ifEmpty { null }
    it.status = status
    it.initialized = initialized
}

internal fun EpisodeEntity.toSEpisode(): SEpisode = SEpisode.create().also {
    it.url = url
    it.name = name
    it.episode_number = number
    it.scanlator = scanlator
    it.date_upload = dateUpload
}
