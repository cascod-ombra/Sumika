package io.github.cascodombra.sumika.anime.tv

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import coil3.request.allowHardware
import coil3.toBitmap
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.AnimeEngine
import io.github.cascodombra.sumika.anime.EpisodeLog
import io.github.cascodombra.sumika.anime.EpisodeReady
import io.github.cascodombra.sumika.anime.NowPlaying
import io.github.cascodombra.sumika.anime.Patience
import io.github.cascodombra.sumika.anime.PlayerSettings
import io.github.cascodombra.sumika.anime.SubtitleChoice
import io.github.cascodombra.sumika.anime.Subtitles
import io.github.cascodombra.sumika.anime.VideoOption
import io.github.cascodombra.sumika.anime.await
import io.github.cascodombra.sumika.anime.awaitInternet
import io.github.cascodombra.sumika.anime.findSegments
import io.github.cascodombra.sumika.anime.meteredCap
import io.github.cascodombra.sumika.anime.openEpisode
import io.github.cascodombra.sumika.image.animeCoverRequestBuilder
import io.github.cascodombra.sumika.sourceapi.SourceRuntime
import io.github.cascodombra.sumika.ui.anime.AnimeNav
import java.io.IOException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * Has the television while the player's screen is away: closed with Back, swiped out of recents, behind the app lock,
 * made again by Android. One at most, and nothing of it exists otherwise. Main thread only.
 */
@OptIn(UnstableApi::class)
internal object TvKeeper {
    /** What the bar above the tabs shows. */
    data class Shown(
        val television: String, val animeId: Long?, val episodeId: Long, val title: String?, val episode: String?,
        val playing: Boolean, val privateSession: Int?,
    )

    private val state = MutableStateFlow<Shown?>(null)
    val shown: StateFlow<Shown?> get() = state
    private var keeping: Keeping? = null
    private var world: World? = null

    /** Takes over from the screen. The television is not touched. */
    fun take(context: Context, session: TvSession) {
        end()
        val app = context.applicationContext as SumikaApplication
        val around = World(app, session)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e ->
            Log.w("TvKeeper", "Ended by $e")
            around.keeping.finish(io.github.cascodombra.sumika.R.string.player_tv_gave_up)
        })
        val new = Keeping(session, around, scope)
        around.keeping = new
        world = around
        keeping = new
        around.attach()
        new.start()
    }

    /** What the screen of [episodeId] can have back; the same object goes to [give]. */
    fun sessionOf(episodeId: Long): TvSession? = keeping?.session?.takeIf { it.episodeId == episodeId }

    /**
     * The screen is back. A [whole] session goes on as it is; of one still being put on the television only the
     * television is kept, and the screen starts the episode by itself.
     */
    fun give(session: TvSession, whole: Boolean): Boolean {
        val mine = keeping?.takeIf { it.session === session } ?: return false
        mine.give()
        world?.detach(whole)
        forget()
        return true
    }

    fun togglePlay() { keeping?.togglePlay() }

    fun stop() { keeping?.finish() }

    /** Something else goes to a television: this ends without a word, and leaves the service to it. */
    fun end() {
        world?.replaced = true
        keeping?.finish()
    }

    private fun forget() {
        keeping = null
        world = null
        state.value = null
    }

    /** The app around the keeper. */
    private class World(private val app: SumikaApplication, private val session: TvSession) : KeeperWorld {
        lateinit var keeping: Keeping
        var replaced = false
        private val engine: AnimeEngine
        private var log: EpisodeLog? = null
        private var logged: EpisodeReady? = null
        private var saved: Job? = null
        private var cover: Job? = null
        private var controlled: Pair<EpisodeReady, TvScreen>? = null
        /** The episode the player's page would open on. */
        private var page = session.episodeId
        private val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = keeping.playing(isPlaying)
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = changed(session)
            override fun onPlaybackStateChanged(playbackState: Int) { if (playbackState == Player.STATE_ENDED) keeping.atEnd() }
        }

        init {
            app.holdAnimeEngine()
            engine = app.animeEngine()
            TvService.untell(app)
        }

        fun attach() {
            TvService.onStop = { keeping.finish() }
            (session.screen as? TvPlayer)?.addListener(listener)
            controls()
        }

        /** In incognito there are none: they would show the title outside the app. */
        private fun controls() {
            val ready = session.ready ?: return
            val player = session.screen as? TvPlayer ?: return
            if (session.privateSession != null || controlled?.let { it.first === ready && it.second === player } == true) return
            controlled = ready to player
            val card = session.card?.also { it.episode(ready.anime.title, ready.episode.name) }
                ?: NowPlaying(app, player, ready.anime.title, ready.episode.name).also { session.card = it }
            card.moveTo(player, true)
            card.show(false)
            card.neighbours(ready.prev?.let { e -> { keeping.go(e.id) } }, ready.next?.let { e -> { keeping.go(e.id) } })
            if (!card.hasArtwork && cover?.isActive != true) cover = app.appScope.launch {
                val image = coverBytes(app, animeCoverRequestBuilder(app, engine.library.source(ready.anime.source), ready.anime.thumbnailUrl))
                if (image != null && session.card === card) card.artwork(image)
            }
        }

        override val autoplay get() = PlayerSettings.autoplayNext(app)
        override val autoSkip get() = PlayerSettings.autoSkip(app) && PlayerSettings.skipButtons(app)
        override val cap get() = meteredCap(app)
        override fun clock() = System.currentTimeMillis()
        override fun sinceBoot() = android.os.SystemClock.elapsedRealtime()
        override suspend fun pause(ms: Long) = delay(ms)
        override suspend fun await(patience: Patience) = patience.await(app)
        override suspend fun internet() = awaitInternet(app)
        override suspend fun connect(target: TvTarget): TvScreen? = TvLink.connectWhenHome(app, target.device)?.also { it.addListener(listener) }
        override suspend fun open(episodeId: Long, again: Boolean) = engine.openEpisode(app, episodeId, again)

        override suspend fun videosAgain(ready: EpisodeReady): List<VideoOption> {
            engine.invalidateVideos(ready.episode.id)
            return engine.awaitVideos(ready.episode, ready.anime)
        }

        override suspend fun put(session: TvSession, from: Long, play: Boolean) {
            val ready = session.ready ?: return
            val player = session.screen as TvPlayer
            if (!session.onTv) {
                session.trackDelay = Subtitles.delay(app, ready.anime.id, file = false)
                session.fileDelay = Subtitles.delay(app, ready.anime.id, file = true)
            }
            val late = session.delay
            val option = if (session.offline) null else session.videos.getOrNull(session.index) ?: throw IOException("No video")
            player.put(
                engine.tvSource(ready, option, session.privateSession != null, session.audio, session.subtitle),
                SubtitleChoice(session.file, session.fileDelay, session.trackDelay), PlayerSettings.tvShape(app),
                ready.anime.title + " - " + ready.episode.name, maxOf(session.duration, ready.episode.durationMs), onShow = { session.show = it },
            ) {
                // It went on with the previous stream while this one was being prepared.
                if (session.onTv) player.resumePoint to player.playWhenReady else from to play
            }
            session.sentDelay = late
        }

        override suspend fun segments(session: TvSession) = session.ready?.let {
            findSegments(app, it.anime, it.episode, session.videos.getOrNull(session.index), session.duration)
        }.orEmpty()

        override suspend fun tick(session: TvSession) {
            val ready = session.ready ?: return
            val player = session.screen as? TvPlayer ?: return
            if (logged !== ready) {
                logged = ready
                log = EpisodeLog(app, engine, ready, session.privateSession)
            }
            log?.tick(player, player.currentPosition, player.resumePoint, session.duration, session.offline, session.trouble != null, session.fallback)
        }

        override fun save(place: Place, privateSession: Int?, last: Boolean) {
            val before = saved
            saved = app.appScope.launch(Dispatchers.IO) {
                before?.join()
                try { engine.library.saveProgress(place.episodeId, place.ms, place.lengthMs, privateSession, allowAutoDelete = last) } catch (e: Exception) { Log.w("TvKeeper", "Not saved: $e") }
            }
        }

        override fun changed(session: TvSession) {
            if (TvKeeper.world !== this) return
            val ready = session.ready
            // Left open under the app lock or with the activity gone, the page follows what is really playing.
            if (page != session.episodeId && AnimeNav.playEpisode == page) AnimeNav.playEpisode = session.episodeId
            page = session.episodeId
            controls()
            state.value = Shown(
                session.target.device.name, ready?.anime?.id ?: state.value?.animeId, session.episodeId, ready?.anime?.title, ready?.episode?.name,
                !session.onTv || session.screen?.getPlayWhenReady() == true, session.privateSession,
            )
        }

        override fun over(session: TvSession, message: Int?) {
            listOf(
                { session.card?.close() },
                { (session.screen as? TvPlayer)?.removeListener(listener) },
                { session.screen?.release() },
                { TvService.onStop = null; if (!replaced) TvService.stop(app) },
                // Opened again by itself, the page would start on the phone what was stopped on the television.
                { if (AnimeNav.playEpisode == session.episodeId) AnimeNav.playEpisode = null },
                { if (message != null && !replaced) TvService.tell(app, app.getString(message)) },
            ).forEach { step -> try { step() } catch (e: Exception) { Log.w("TvKeeper", "Not ended well: $e") } }
            letGo()
        }

        fun detach(whole: Boolean) {
            (session.screen as? TvPlayer)?.removeListener(listener)
            TvService.onStop = null
            if (!whole) {
                session.card?.close()
                session.screen?.release()
            }
            letGo()
        }

        private fun letGo() {
            cover?.cancel()
            val last = saved
            app.appScope.launch {
                last?.join()
                app.letAnimeEngineGo()
            }
            if (TvKeeper.world === this) forget()
        }
    }
}

/** How a television gets an episode, and gets it again when its links expire. */
internal class TvSource(val renew: ((SubtitleChoice) -> TvMedia?)?, val open: suspend (SubtitleChoice) -> TvShow)

/** [option] is the stream to play; null = what is on this device. */
internal fun AnimeEngine.tvSource(ready: EpisodeReady, option: VideoOption?, privatePlayback: Boolean, audio: String?, subtitle: String?): TvSource {
    if (option == null) return TvSource(null) { tvDownload(ready.episode.id, audio, subtitle, it) ?: throw IOException("Not on this device") }
    val client = clientOf(ready)
    return TvSource({ renewTvStream(ready.episode, ready.anime, option.label, client, privatePlayback, audio, subtitle, it) }) {
        tvStream(option.video, client, privatePlayback, audio, subtitle, it)
    }
}

internal fun AnimeEngine.clientOf(ready: EpisodeReady): OkHttpClient =
    (library.source(ready.anime.source) as? AnimeHttpSource)?.client ?: SourceRuntime.network.client

/** Opens a stream and gives it to the television. [start] is asked at the last moment: where from, and whether to play. */
internal suspend fun TvPlayer.put(
    source: TvSource, subtitles: SubtitleChoice, shape: TvShape, title: String, lengthMs: Long, onShow: (TvShow) -> Unit, start: () -> Pair<Long, Boolean>,
) {
    val show = withContext(Dispatchers.IO) { source.open(subtitles) }
    this.shape = shape
    onShow(show)
    val (from, play) = start()
    load(show.media, title, show.text, show.lateMs, from, lengthMs, play, source.renew?.let { fresh -> { fresh(subtitles) } })
    TvService.stayAwake()
}

/** The cover for the system's media controls, small: Android passes it between processes. */
internal suspend fun coverBytes(context: Context, request: coil3.request.ImageRequest.Builder): ByteArray? {
    val result = coil3.SingletonImageLoader.get(context).execute(request.size(320).allowHardware(false).build())
    val image = (result as? coil3.request.SuccessResult)?.image ?: return null
    return withContext(Dispatchers.Default) {
        java.io.ByteArrayOutputStream().also { image.toBitmap().compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }
}
