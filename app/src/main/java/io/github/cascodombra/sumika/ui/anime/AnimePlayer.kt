package io.github.cascodombra.sumika.ui.anime

import io.github.cascodombra.sumika.ui.site.RetryAfterVisit
import io.github.cascodombra.sumika.ui.site.SiteDoor
import io.github.cascodombra.sumika.ui.site.rememberSiteCheck
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import io.github.cascodombra.sumika.designsystem.components.GlassSheet
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.ContentFrame
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.AnimeEngine
import io.github.cascodombra.sumika.anime.AutoResume
import io.github.cascodombra.sumika.anime.NowPlaying
import io.github.cascodombra.sumika.anime.PlaybackFailure
import io.github.cascodombra.sumika.anime.EpisodeLog
import io.github.cascodombra.sumika.anime.EpisodeReady
import io.github.cascodombra.sumika.anime.Patience
import io.github.cascodombra.sumika.anime.Recovery
import io.github.cascodombra.sumika.anime.ServerFallback
import io.github.cascodombra.sumika.anime.await
import io.github.cascodombra.sumika.anime.findSegments
import io.github.cascodombra.sumika.anime.loadMessage
import io.github.cascodombra.sumika.anime.meteredCap
import io.github.cascodombra.sumika.anime.openEpisode
import io.github.cascodombra.sumika.anime.preferredVideo
import io.github.cascodombra.sumika.anime.recovery
import io.github.cascodombra.sumika.anime.skippableAt
import io.github.cascodombra.sumika.anime.televisionFailure
import io.github.cascodombra.sumika.anime.awaitInternet
import io.github.cascodombra.sumika.anime.failure
import io.github.cascodombra.sumika.anime.isConnectionProblem
import io.github.cascodombra.sumika.anime.VideoOption
import io.github.cascodombra.sumika.anime.upscale.UpscaleDecision
import io.github.cascodombra.sumika.anime.upscale.UpscaleLevel
import io.github.cascodombra.sumika.anime.upscale.UpscaleLimit
import io.github.cascodombra.sumika.anime.upscale.UpscaledPlayer
import io.github.cascodombra.sumika.anime.tv.TvTrack
import io.github.cascodombra.sumika.anime.tv.TsShape
import io.github.cascodombra.sumika.anime.tv.TvShape
import io.github.cascodombra.sumika.anime.tv.AwakeLifecycle
import io.github.cascodombra.sumika.anime.tv.TvEnd
import io.github.cascodombra.sumika.anime.tv.TvEvents
import io.github.cascodombra.sumika.anime.tv.TvLink
import io.github.cascodombra.sumika.anime.tv.TvKeeper
import io.github.cascodombra.sumika.anime.tv.TvSession
import io.github.cascodombra.sumika.anime.tv.TvTarget
import io.github.cascodombra.sumika.anime.tv.clientOf
import io.github.cascodombra.sumika.anime.tv.coverBytes
import io.github.cascodombra.sumika.anime.tv.message
import io.github.cascodombra.sumika.anime.tv.put
import io.github.cascodombra.sumika.anime.tv.tvSource
import io.github.cascodombra.sumika.anime.tv.TvObstacle
import io.github.cascodombra.sumika.anime.tv.TvPlayer
import io.github.cascodombra.sumika.anime.tv.TvService
import io.github.cascodombra.sumika.anime.tv.TvUnsupported
import io.github.cascodombra.sumika.anime.SubtitleChoice
import io.github.cascodombra.sumika.anime.SubtitleDelay
import io.github.cascodombra.sumika.anime.SubtitleFile
import io.github.cascodombra.sumika.anime.Subtitles
import io.github.cascodombra.sumika.data.Incognito
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.theme.DarkColors
import io.github.cascodombra.sumika.ui.format.TimeFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private sealed interface Load {
    data object Loading : Load
    /** [network] = the connection was missing: with a television waiting it is tried again by itself. */
    data class Failed(val message: String, val network: Boolean) : Load
    data class Ready(val episode: EpisodeReady) : Load
}

/** What the television of this screen is doing, for who has to decide about it from outside the page of an episode. */
private class OnTv {
    var player: TvPlayer? = null
    /** Handed over already, or at its end, or impossible to play: there is nothing left to hand over once the screen is gone. */
    var finished = false
}

/** One choosable audio or subtitle track of the current video. */
private data class TrackChoice(val label: String, val group: Tracks.Group, val index: Int, val selected: Boolean, val language: String? = null)

private const val PIP_ACTION = "io.github.cascodombra.sumika.PIP_PLAY_PAUSE"

/** While a finger is held on the video. */
internal const val HOLD_SPEED = 2f

private val Speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

/**
 * Full-screen anime player (Media3 ExoPlayer in Compose): tap to show the controls, double tap on a
 * side to skip 10 seconds, quality, subtitle, audio and speed in the settings sheet, Picture in
 * Picture. Progress and watch time are saved as the episode plays; past 85% it counts as watched.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun AnimePlayerScreen(episodeId: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val app = context.applicationContext as SumikaApplication
    val engine: AnimeEngine = remember { app.animeEngine() }
    val library = engine.library
    // Come back to the episode that went on without the screen: it is taken as it is.
    val kept = remember(episodeId) { TvKeeper.sessionOf(episodeId) }
    val whole = remember(episodeId) { kept?.settled == true }
    var load by remember(episodeId) { mutableStateOf<Load>(kept?.ready?.takeIf { whole }?.let { Load.Ready(it) } ?: Load.Loading) }
    var reloadTick by remember { mutableIntStateOf(0) }
    // The television in use, kept from one episode to the next. The phone may go to sleep meanwhile.
    var tv by remember { mutableStateOf(kept?.target) }
    // What a television began in incognito stays out of the history, also in the next episodes and once incognito has ended.
    var privateFrom by remember { mutableStateOf<Int?>(null) }
    // The phone got by itself to the episode that is on the television: from here on there is only one.
    remember(kept) { kept?.also { tv = it.target; privateFrom = it.privateSession } }
    val onTv = remember { OnTv() }

    LaunchedEffect(episodeId, reloadTick) {
        if (load is Load.Ready) return@LaunchedEffect
        load = Load.Loading
        val patience = Patience(Patience.SOURCE_MS)
        var again = reloadTick > 0
        while (true) {
            val failed = try {
                load = Load.Ready(engine.openEpisode(context, episodeId, again))
                return@LaunchedEffect
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Load.Failed(loadMessage(context, e), isConnectionProblem(e))
            }
            load = failed
            // Nobody may be looking at the phone.
            if (tv == null || !failed.network || !patience.await(context)) return@LaunchedEffect
            again = true
        }
    }

    val view = LocalView.current
    val episodeNow by rememberUpdatedState(episodeId)
    LaunchedEffect(tv == null) { view.keepScreenOn = tv == null }
    // Disposed after the page of the episode, which comes later in here: that has already handed over what was playing.
    DisposableEffect(tv) {
        val target = tv ?: return@DisposableEffect onDispose { }
        // Taken back, or replaced by what is about to play. Before the service starts: it must not be stopped after.
        if (kept == null || target != kept.target || !TvKeeper.give(kept, whole)) TvKeeper.end()
        // The real activity comes back even when Compose was kept awake for the television.
        val lifecycle = (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) TvService.start(context, target.device.name)
        }
        if (lifecycle == null) TvService.start(context, target.device.name) else lifecycle.addObserver(observer)
        TvService.onStop = { onTv.player?.quit() ?: run { tv = null } }
        AwakeLifecycle.keep = true
        onDispose {
            lifecycle?.removeObserver(observer)
            // Between two episodes there is nothing to hand over but the television: the keeper starts the next one.
            val page = AnimeNav.playEpisode
            val failed = load as? Load.Failed
            if (tv == target && TvKeeper.shown.value == null && !onTv.finished && if (failed == null) page == null || page == episodeNow else failed.network && page == episodeNow) {
                TvKeeper.take(context, TvSession(target, episodeNow, privateFrom ?: Incognito.session.value?.id))
            }
            if (TvKeeper.shown.value == null) {
                TvService.onStop = null
                TvService.stop(context)
            }
            AwakeLifecycle.keep = false
        }
    }

    // Full screen, landscape, screen kept on while the player is open; all restored on the way out.
    DisposableEffect(activity) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val oldOrientation = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            controller?.show(WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = oldOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                activity?.setPictureInPictureParams(PictureInPictureParams.Builder().setAutoEnterEnabled(false).build())
            }
        }
    }

    BackHandler(onBack = onBack)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when (val state = load) {
            Load.Loading -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = DarkColors.accent)
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.player_loading_videos), color = Color.White, fontSize = 14.sp)
            }
            is Load.Failed -> Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(state.message, color = Color.White, fontSize = 15.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                val check = rememberSiteCheck(state.message)
                RetryAfterVisit(check?.host) { reloadTick++ }
                PillChip(stringResource(if (check != null) R.string.site_check_verify else R.string.update_retry), selected = true) {
                    if (check != null) SiteDoor.pass(check) else reloadTick++
                }
            }
            is Load.Ready -> androidx.compose.runtime.key(state.episode.episode.id) { PlayerContent(
                state.episode,
                engine,
                activity,
                onBack,
                onEpisode = { AnimeNav.play(engine, it) },
                target = tv,
                onTarget = { tv = it; if (it == null) privateFrom = null },
                kept = kept.takeIf { whole },
                onTv = onTv,
                privateFrom = privateFrom,
            ) }
        }
        if (load !is Load.Ready) {
            IconButton(onClick = onBack, modifier = Modifier.padding(8.dp)) {
                Icon(SumikaIcons.Back, stringResource(R.string.back), tint = Color.White)
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PlayerContent(
    state: EpisodeReady, engine: AnimeEngine, activity: Activity?, onBack: () -> Unit, onEpisode: (Long) -> Unit,
    target: TvTarget?, onTarget: (TvTarget?) -> Unit, kept: TvSession?, onTv: OnTv, privateFrom: Int?,
) {
    val library = engine.library
    val scope = rememberCoroutineScope()
    val source = library.source(state.anime.source)
    val client = remember { engine.clientOf(state) }
    val context = LocalContext.current
    // How late the subtitles are shown: those of the video, and those of a file added by the user.
    var trackDelay by remember { mutableIntStateOf(kept?.trackDelay ?: Subtitles.delay(context, state.anime.id, file = false)) }
    var fileDelay by remember { mutableIntStateOf(kept?.fileDelay ?: Subtitles.delay(context, state.anime.id, file = true)) }
    val playerDelay = remember { SubtitleDelay().apply { ms = trackDelay } }
    val player: ExoPlayer = remember { engine.buildPlayer(playerDelay) }
    // What the screen draws: the same player, with the GPU stage in between when a sharper picture is wanted.
    val picture = remember { UpscaledPlayer(context.applicationContext, player) }
    var upscale by remember { mutableStateOf(io.github.cascodombra.sumika.anime.PlayerSettings.upscale(context)) }
    LaunchedEffect(upscale) { picture.choice = upscale }
    // Data saving: on a metered network streams start at most at the chosen quality (read once per screen).
    val meteredCap = remember { meteredCap(context) }
    var playingOffline by remember(state.episode.id) { mutableStateOf(kept?.offline ?: (state.offlineSource != null)) }
    var streamVideos by remember(state.episode.id) { mutableStateOf(kept?.videos ?: state.videos) }
    var videoIndex by remember(state.episode.id) { mutableIntStateOf(kept?.index ?: preferredVideo(state.videos, null, meteredCap)) }
    // About the stream in use, and cleared by useStream. Not keyed on videoIndex: the player's listener
    // lives as long as the player and would go on writing to the values of the first stream.
    var playbackReady by remember(state.episode.id) { mutableStateOf(false) }
    var probedMimeOverride by remember(state.episode.id) { mutableStateOf<String?>(null) }
    // Format of each external audio track whose link does not say it (url -> mime, null = not HLS/DASH).
    var probedAudioMimes by remember(state.episode.id) { mutableStateOf<Map<String, String?>?>(null) }
    var fallbackProbeDone by remember(state.episode.id) { mutableStateOf(false) }
    var pendingProbeError by remember(state.episode.id) { mutableStateOf<String?>(null) }
    var activeProbeJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val noVideos = stringResource(R.string.player_no_videos)
    val offlineLabel = stringResource(R.string.player_offline)
    var isPlaying by remember { mutableStateOf(kept?.screen?.isPlaying() == true) }
    var buffering by remember { mutableStateOf((kept?.screen as? TvPlayer)?.playbackState?.equals(Player.STATE_BUFFERING) ?: true) }
    var position by remember { mutableLongStateOf(kept?.screen?.getCurrentPosition() ?: 0L) }
    var duration by remember { mutableLongStateOf(kept?.duration ?: 0L) }
    var cues by remember { mutableStateOf("") }
    var subtitleFile by remember(state.episode.id) { mutableStateOf(if (kept != null) kept.file else state.subtitles) }
    var fileCues by remember(state.episode.id) { mutableStateOf("") }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var error by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<PlaybackFailure?>(null) }
    // Asking again: the tick reloads the video, from where it stopped and paused if it was paused.
    var retryTick by remember { mutableIntStateOf(0) }
    var handledRetry by remember { mutableIntStateOf(0) }
    var playAfterRetry by remember { mutableStateOf(true) }
    var resuming by remember { mutableStateOf(false) }
    val autoResume = remember(state.episode.id) { kept?.resume ?: AutoResume() }
    val fallback = remember(state.episode.id) { kept?.fallback ?: ServerFallback() }
    // Whether the stream in use ever played.
    var everPlayed by remember(state.episode.id) { mutableStateOf(kept?.everPlayed == true) }
    val switchingText = stringResource(R.string.player_trying_other)
    // The server or quality in use, found again by name in a refreshed list.
    var wantedLabel by remember(state.episode.id) { mutableStateOf<String?>(null) }
    var controls by remember { mutableStateOf(true) }
    var settings by remember { mutableStateOf(false) }
    var fill by remember { mutableStateOf(false) }
    val privateSession = remember { if (kept != null) kept.privateSession else privateFrom.takeIf { target != null } ?: Incognito.session.value?.id }
    val privatePlayback = privateSession != null
    val holdToSpeed = remember { io.github.cascodombra.sumika.anime.PlayerSettings.holdSpeed(context) }
    var speed by remember { mutableFloatStateOf(io.github.cascodombra.sumika.AppPrefs.playerSpeed(context)) }
    var shape by remember { mutableStateOf(io.github.cascodombra.sumika.anime.PlayerSettings.tvShape(context)) }
    var sheetMode by remember { mutableStateOf(SheetMode.ALL) }
    var buffered by remember { mutableLongStateOf(0L) }
    var upNext by remember { mutableStateOf(false) }
    val seekMs = remember { io.github.cascodombra.sumika.anime.PlayerSettings.seekSeconds(context) * 1000L }
    val autoplay = remember { io.github.cascodombra.sumika.anime.PlayerSettings.autoplayNext(context) }
    val hideAfter = remember { io.github.cascodombra.sumika.anime.PlayerSettings.hideAfterMs(context).toLong() }
    var segments by remember { mutableStateOf(kept?.segments ?: emptyList()) }
    val skipped = remember { kept?.skipped ?: mutableSetOf() }
    var notice by remember { mutableStateOf<String?>(null) }
    var subStyle by remember { mutableStateOf(SubStyle.load(context)) }
    var sleepAt by remember { mutableStateOf(kept?.sleepAt) }
    var sleepAtEnd by remember { mutableStateOf(kept?.sleepAtEnd == true) }
    val app = context.applicationContext as io.github.cascodombra.sumika.SumikaApplication
    var inPip by remember { mutableStateOf(false) }
    LaunchedEffect(inPip) { picture.pictureInPicture = inPip }
    var aspect by remember { mutableStateOf(Rational(16, 9)) }
    val episode = state.episode
    val lifecycleOwner = LocalLifecycleOwner.current
    val next by rememberUpdatedState(state.next)

    // The television, when the episode plays there. Everything below that acts on playback goes through live().
    var tv by remember { mutableStateOf(kept?.screen as? TvPlayer) }
    // Taken back from the keeper: already connected and loaded, to be left alone.
    val adopted = remember { arrayOf(kept != null, kept != null) }
    fun live(): Player = tv ?: player
    // What the television has, and what was chosen for it in this episode.
    var onTelevision by remember { mutableStateOf(kept?.show) }
    var tvAudio by remember(state.episode.id) { mutableStateOf(kept?.audio) }
    var tvSubtitle by remember(state.episode.id) { mutableStateOf(kept?.subtitle) }
    // Whether the languages were changed there, and how to go back if the television gets nothing from a choice.
    var pickedOnTv by remember { mutableStateOf(false) }
    var undoPick by remember(state.episode.id) { mutableStateOf<(() -> Unit)?>(null) }
    fun forgetPicks() { tvAudio = null; tvSubtitle = null; undoPick = null }
    var findingServers by remember(state.episode.id) { mutableStateOf(false) }
    var noServers by remember(state.episode.id) { mutableStateOf(false) }
    // Where to go on, and whether to play, when the episode moves between phone and television.
    var carry by remember { mutableStateOf<Pair<Long, Boolean>?>(null) }
    var card by remember { mutableStateOf(kept?.card) }

    // In incognito nothing about the episode stays: the file and the delays last as long as the player.
    val notSaved = stringResource(R.string.player_sub_not_saved)
    fun useFile(file: SubtitleFile?) {
        subtitleFile = file
        if (!privatePlayback) app.appScope.launch(Subtitles.io) {
            try {
                Subtitles.save(app, episode.id, file)
            } catch (e: java.io.IOException) {
                android.util.Log.w("AnimePlayer", "Subtitles not saved: $e")
                notice = notSaved
            }
        }
    }
    fun delayNow() = if (subtitleFile?.on == true) fileDelay else trackDelay
    // The one the television really has.
    var delayOnTv by remember { mutableIntStateOf(kept?.sentDelay ?: 0) }
    fun setSubtitleDelay(file: Boolean, ms: Int) {
        if (file) fileDelay = ms else trackDelay = ms
        if (!privatePlayback) Subtitles.setDelay(context, state.anime.id, file, ms)
    }
    // A seek makes the player look for the right line again; only once the taps are over. By a hair: one to the very
    // same point is ignored.
    LaunchedEffect(trackDelay) {
        if (playerDelay.ms == trackDelay) return@LaunchedEffect
        delay(400)
        playerDelay.ms = trackDelay
        if (player.mediaItemCount > 0) player.seekTo(player.currentPosition + 1)
    }
    LaunchedEffect(subtitleFile, fileDelay, tv == null) {
        val file = subtitleFile?.takeIf { it.on && tv == null }
        fileCues = ""
        if (file != null) lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                fileCues = file.at(player.currentPosition - fileDelay)
                delay(if (player.isPlaying) 80 else 250)
            }
        }
    }

    fun forgetProbes() {
        activeProbeJob?.cancel()
        probedMimeOverride = null
        probedAudioMimes = null
        fallbackProbeDone = false
        pendingProbeError = null
    }
    fun useStream(index: Int) {
        if (index == videoIndex) return
        // What was found out about one stream says nothing about another.
        forgetProbes()
        playbackReady = false
        everPlayed = false
        autoResume.reset()
        forgetPicks()
        videoIndex = index
    }
    fun retry(play: Boolean = true) {
        playAfterRetry = play
        // Without a list, or with a link the server refuses, the source is asked again.
        if (!playingOffline && failure != PlaybackFailure.NETWORK) {
            streamVideos.getOrNull(videoIndex)?.let { wantedLabel = it.label }
            engine.invalidateVideos(episode.id)
            streamVideos = emptyList()
            forgetProbes()
        }
        retryTick++
    }
    fun togglePlay() {
        when {
            error != null -> { fallback.reset(); retry() }
            live().playWhenReady && live().playbackState != Player.STATE_ENDED -> live().pause()
            else -> live().let { if (it.playbackState == Player.STATE_ENDED) it.seekTo(0); it.play() }
        }
    }
    val togglePlayNow by rememberUpdatedState(::togglePlay)

    var tvListener by remember { mutableStateOf<Player.Listener?>(null) }

    // When the screen goes away, what is on the television goes on with the keeper. Asked by effects that live as long
    // as the page: the television may have been chosen after they began.
    val targetNow by rememberUpdatedState(target)
    var tryingServer by remember { mutableStateOf(false) }
    fun leavesForAnother() = AnimeNav.playEpisode.let { it != null && it != episode.id }
    fun failedForGood() = error != null && !tryingServer && !resuming
    fun goesOn(): Boolean {
        val screen = tv ?: return false
        return targetNow != null && !screen.over && screen.mediaItemCount > 0 && !leavesForAnother() && !failedForGood() &&
            (screen.playbackState != Player.STATE_ENDED || upNext)
    }
    fun handOver() {
        val screen = tv ?: return
        val session = TvSession(targetNow ?: return, episode.id, privateSession)
        session.has(state)
        session.screen = screen
        session.onTv = true
        session.show = onTelevision
        session.videos = streamVideos
        session.index = videoIndex
        session.offline = playingOffline
        session.audio = tvAudio
        session.subtitle = tvSubtitle
        session.file = subtitleFile
        session.trackDelay = trackDelay
        session.fileDelay = fileDelay
        session.sentDelay = delayOnTv
        session.sleepAt = sleepAt
        session.sleepAtEnd = sleepAtEnd
        session.segments = segments
        session.skipped = skipped
        session.resume = autoResume
        session.fallback = fallback
        session.everPlayed = everPlayed
        // Halfway through another attempt the television has nothing good yet: the keeper makes it instead.
        session.trouble = if (error != null) failure else PlaybackFailure.NETWORK.takeIf { handledRetry != retryTick }
        session.upNext = upNext
        session.duration = duration
        session.card = card
        TvKeeper.take(context, session)
    }

    // Player lifecycle: listener, resume position, release with the screen.
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing; if (playing) upNext = false }
            override fun onPlaybackStateChanged(s: Int) {
                buffering = s == Player.STATE_BUFFERING
                if (s == Player.STATE_READY) {
                    playbackReady = true
                    everPlayed = true
                    pendingProbeError = null
                    activeProbeJob?.cancel()
                    duration = live().duration.coerceAtLeast(0)
                }
                if (s == Player.STATE_ENDED) {
                    scope.launch { library.saveProgress(episode.id, live().duration, live().duration, privateSession) }
                    if (sleepAtEnd) { sleepAtEnd = false; controls = true }
                    else if (next != null && autoplay) upNext = true else controls = true
                }
            }
            override fun onCues(cueGroup: CueGroup) { cues = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n") }
            override fun onTracksChanged(t: Tracks) { tracks = t }
            override fun onPlayerError(e: PlaybackException) {
                if (tv != null) return
                if (picture.recovers(e)) return
                if (playingOffline) {
                    playingOffline = false
                } else {
                    val isFormatError = e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                        e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                        e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
                        e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
                    failure = e.failure()
                    val msg = e.errorCodeName + (e.cause?.message?.let { ": $it" } ?: "")
                    val currentVideo = streamVideos.getOrNull(videoIndex)?.video
                    if (isFormatError && activeProbeJob?.isActive == true) {
                        pendingProbeError = msg
                    } else if (isFormatError && currentVideo != null && probedMimeOverride == null && !fallbackProbeDone) {
                        fallbackProbeDone = true
                        buffering = true
                        activeProbeJob?.cancel()
                        activeProbeJob = scope.launch {
                            val detected = engine.probeMime(currentVideo, client)
                            val urlMime = AnimeEngine.videoMime(currentVideo.videoUrl)
                            if (detected != null && detected != urlMime) {
                                probedMimeOverride = detected
                            } else {
                                buffering = false
                                error = msg
                            }
                        }
                    } else {
                        error = msg
                    }
                }
            }
            override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) {
                if (size.width > 0 && size.height > 0) aspect = Rational(size.width, size.height).coerceForPip()
            }
        }
        player.addListener(listener)
        // Only one of the two ever plays: the same listener serves both.
        tvListener = listener
        tv?.addListener(listener)
        onTv.player = tv
        onTv.finished = false
        player.setPlaybackSpeed(speed)
        // Last audio and subtitle languages chosen are preferred again.
        preferLanguages(context, player)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
            // Adaptive streams (HLS/DASH) on a metered network: automatic quality stays within the limit.
            meteredCap?.let { setMaxVideoSize(io.github.cascodombra.sumika.anime.maxWidthForHeight(it), it) }
        }.build()
        // Play/pause buttons inside the Picture in Picture window.
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                togglePlayNow()
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(
            context, receiver, android.content.IntentFilter(PIP_ACTION), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
            val pos = tv?.resumePoint ?: player.currentPosition
            val dur = live().duration
            val goesOn = goesOn()
            // Still playing: what is deleted once watched must wait.
            if (dur > 0) engineScopeSave(engine, episode.id, pos, dur, privateSession, allowAutoDelete = !goesOn)
            player.removeListener(listener)
            activeProbeJob?.cancel()
            picture.close()
            player.release()
            onTv.player = null
            onTv.finished = !leavesForAnother() && tv != null && (goesOn || tv?.over == true || tv?.playbackState == Player.STATE_ENDED || failedForGood())
            tv?.removeListener(listener)
            if (goesOn) handOver() else tv?.release()
        }
    }

    // From the phone to the television and back.
    val tvStopped = stringResource(R.string.player_tv_stopped)
    val tvLost = stringResource(R.string.player_tv_lost)
    val tvRefused = stringResource(R.string.player_tv_refused)
    val tvNoSeek = stringResource(R.string.player_tv_no_seek)
    var reload by remember { mutableIntStateOf(0) }
    /** The television gets another stream, from about where it was. */
    fun again(change: () -> Unit) {
        val before = listOf(tvAudio, tvSubtitle, io.github.cascodombra.sumika.anime.PlayerSettings.audioLanguage(context), io.github.cascodombra.sumika.anime.PlayerSettings.subtitleLanguage(context))
        val file = subtitleFile
        change()
        // Tapping again before it is ready still goes back to what was really playing.
        if (undoPick == null) undoPick = {
            tvAudio = before[0]
            tvSubtitle = before[1]
            io.github.cascodombra.sumika.anime.PlayerSettings.setAudioLanguage(context, before[2])
            io.github.cascodombra.sumika.anime.PlayerSettings.setSubtitleLanguage(context, before[3])
            if (subtitleFile !== file) useFile(file)
        }
        pickedOnTv = true
        reload++
        settings = false
    }
    // The delay is part of what a television is sent: once the taps are over, it is sent again.
    LaunchedEffect(trackDelay, fileDelay, delayOnTv) {
        if (tv == null || delayNow() == delayOnTv) return@LaunchedEffect
        delay(1_500)
        if (tv != null) reload++
    }

    val addedText = stringResource(R.string.player_sub_added)
    val unreadable = stringResource(R.string.player_sub_unreadable)
    var playAfterPick by remember { mutableStateOf(false) }
    // The answer may come to another episode, if Android closed the app while the user was choosing.
    var pickedFor by rememberSaveable { mutableLongStateOf(-1) }
    var reading by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun playAgain() {
        if (playAfterPick && tv == null && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) player.play()
        playAfterPick = false
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (pickedFor == episode.id) reading = scope.launch {
            val file = uri?.let {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { Subtitles.open(context, it) }.onFailure { e -> android.util.Log.w("AnimePlayer", "Subtitles not opened: $e") }.getOrNull()
                }
            }
            if (file != null) {
                if (tv == null) useFile(file) else again { tvSubtitle = null; useFile(file) }
            }
            if (uri != null) notice = if (file != null) addedText else unreadable
            playAgain()
        }
    }
    fun removeFile() {
        reading?.cancel()
        playAgain()
        if (tv == null) useFile(null) else again { useFile(null) }
    }
    fun chooseFile() {
        settings = false
        reading?.cancel()
        pickedFor = episode.id
        // Paused before leaving, or the system would shrink the video into Picture in Picture.
        playAfterPick = tv == null && (player.playWhenReady || playAfterPick)
        if (tv == null) player.pause()
        // Few phones know the types of subtitle files: all are shown, and what is not one is refused.
        try {
            pickFile.launch(arrayOf("*/*"))
        } catch (e: android.content.ActivityNotFoundException) {
            android.util.Log.w("AnimePlayer", "No file picker: $e")
            playAgain()
        }
    }
    fun tvFailure(e: Throwable) {
        failure = televisionFailure(e)
        tryingServer = true
        error = e.message ?: e.javaClass.simpleName
        carry = null
        buffering = false
    }
    val onTargetNow by rememberUpdatedState(onTarget)
    val events = object : TvEvents {
        override fun noSeek() { notice = tvNoSeek; controls = true }
        override fun ended(why: TvEnd) {
            carry = (tv?.resumePoint ?: live().currentPosition) to false
            notice = when (why) { TvEnd.STOPPED_THERE -> tvStopped; TvEnd.LOST -> tvLost; TvEnd.REFUSED -> tvRefused }
            controls = true
            onTargetNow(null)
        }
        override fun trouble(e: Throwable) = tvFailure(e)
    }
    LaunchedEffect(target) {
        if (target == null && tv == null) return@LaunchedEffect
        val from = live()
        val old = tv
        if (adopted[0]) {
            adopted[0] = false
            tv?.events = events
            return@LaunchedEffect
        }
        val new = target?.let { TvLink.connectWhenHome(context, it.device) }
        new?.events = events
        if (target != null && new == null) {
            // Off the network: the phone goes on by itself.
            notice = tvLost
            if (old == null && from.mediaItemCount == 0) reload++
            onTargetNow(null)
            return@LaunchedEffect
        }
        // Between two episodes nothing has been loaded yet: the usual resume point applies.
        // Choosing a television means "play there": loaded and paused, most show nothing at all.
        if (from.mediaItemCount > 0) carry = (old?.resumePoint ?: from.currentPosition) to (from.playWhenReady || target != null)
        if (new != null) {
            player.stop()
            player.clearMediaItems()
            tracks = Tracks.EMPTY
            cues = ""
            tvListener?.let(new::addListener)
        }
        if (new == null && pickedOnTv) preferLanguages(context, player)
        pickedOnTv = false
        forgetPicks()
        tv = new
        onTelevision = null
        onTv.player = new
        card?.moveTo(new ?: player, new != null)
        old?.release()
    }

    val shapeFixed = stringResource(R.string.player_tv_shape_fixed)
    val shapeFull = stringResource(R.string.player_tv_shape_full)
    val obstacles = TvObstacle.entries.associateWith { stringResource(it.message) }
    val notThisTrack = stringResource(R.string.player_tv_track)
    /** A sound or subtitles that cannot be had: what is on the television goes on as it was. */
    fun staysOnTv(screen: TvPlayer): Boolean {
        val undo = undoPick ?: return false
        undoPick = null
        if (screen.mediaItemCount == 0) return false
        undo()
        notice = notThisTrack
        carry = null
        buffering = screen.playbackState == Player.STATE_BUFFERING
        return true
    }
    suspend fun sendToTv(screen: TvPlayer, from: Long, play: Boolean, option: VideoOption?) {
        try {
            val late = delayNow()
            screen.put(
                engine.tvSource(state, option, privatePlayback, tvAudio, tvSubtitle), SubtitleChoice(subtitleFile, fileDelay, trackDelay), shape,
                state.anime.title + " - " + episode.name, maxOf(duration, episode.durationMs), onShow = { onTelevision = it },
            ) {
                // It went on with the previous stream while this one was being prepared.
                val same = carry == null && screen.mediaItemCount > 0
                (if (same) screen.resumePoint else from) to (if (same && handledRetry == retryTick) screen.playWhenReady else play)
            }
            delayOnTv = late
            undoPick = null
            handledRetry = retryTick
            carry = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: TvUnsupported) {
            // Replaced meanwhile by another video or by the phone: no longer anybody's problem.
            currentCoroutineContext().ensureActive()
            if (staysOnTv(screen)) return
            // The phone plays more than a television does: it goes on there.
            notice = obstacles[e.why]
            carry = from to play
            onTarget(null)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (staysOnTv(screen)) return
            tvFailure(e)
            if (screen.mediaItemCount == 0) carry = from to play
        }
    }

    // (Re)load immediately when offline mode or chosen video changes without blocking on MIME probing.
    // When the URL does not identify its container/playlist, probe in parallel and switch if HLS/DASH.
    LaunchedEffect(playingOffline, videoIndex, probedMimeOverride, probedAudioMimes, retryTick, tv, reload) {
        if (adopted[1]) { adopted[1] = false; return@LaunchedEffect }
        activeProbeJob?.cancel()
        playbackReady = false
        // The television is chosen, but the previous episode's is still being let go.
        if (target != null && tv == null) return@LaunchedEffect
        val moved = carry
        val keep = (moved?.first ?: (tv?.resumePoint ?: player.currentPosition).takeIf { live().mediaItemCount > 0 })?.takeIf { it > 0 }
        val resume = keep ?: state.resumeMs
        val play = moved?.second ?: tv?.takeIf { it.mediaItemCount > 0 && handledRetry == retryTick }?.playWhenReady ?: (handledRetry == retryTick || playAfterRetry)
        val screen = tv
        error = null
        tryingServer = false
        failure = null
        if (screen != null) buffering = true
        val sourceToPlay = if (playingOffline && state.offlineSource != null) {
            if (screen != null) {
                sendToTv(screen, resume, play, null)
                return@LaunchedEffect
            }
            state.offlineSource
        } else {
            val videos = streamVideos.ifEmpty {
                try {
                    buffering = true
                    engine.awaitVideos(episode, state.anime).also { loaded ->
                        streamVideos = loaded
                        val preferred = preferredVideo(loaded, wantedLabel, meteredCap)
                        if (preferred != videoIndex) {
                            useStream(preferred)
                            return@LaunchedEffect
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    failure = if (isConnectionProblem(e)) PlaybackFailure.NETWORK else PlaybackFailure.OTHER
                    error = loadMessage(context, e)
                    buffering = false
                    return@LaunchedEffect
                }
            }
            if (videos.isEmpty()) {
                error = noVideos
                buffering = false
                return@LaunchedEffect
            }
            val option = videos[videoIndex]
            if (screen != null) {
                sendToTv(screen, resume, play, option)
                return@LaunchedEffect
            }
            val hint = AnimeEngine.inferMimeHint(option.video.videoUrl)
            val effectiveMime = probedMimeOverride ?: hint.mime
            // External audio tracks are often HLS playlists from links without ".m3u8" too: opened as a
            // plain file they fail with "none of the available extractors". They are probed with the video.
            val audioToProbe = if (probedAudioMimes != null) emptyList() else {
                option.video.audioTracks.map { it.url }.filter { it.isNotBlank() && AnimeEngine.inferMimeHint(it).needsProbe }.distinct()
            }
            val probeVideo = probedMimeOverride == null && hint.needsProbe
            if (probeVideo || audioToProbe.isNotEmpty()) {
                fallbackProbeDone = true
                activeProbeJob = scope.launch {
                    val audioJobs = audioToProbe.map { url -> async { url to engine.probeMime(option.video.copy(videoUrl = url), client) } }
                    val detected = if (probeVideo) engine.probeMime(option.video, client) else null
                    val audio = audioJobs.awaitAll().toMap()
                    val videoChanged = detected != null && detected != effectiveMime
                    val audioChanged = audio.any { (url, mime) -> mime != null && mime != AnimeEngine.videoMime(url) }
                    if ((videoChanged || audioChanged) && !playbackReady) {
                        pendingProbeError = null
                        // Both set in one go: the player reloads once, with the video and its audio tracks right.
                        if (audioToProbe.isNotEmpty()) probedAudioMimes = audio
                        if (videoChanged) probedMimeOverride = detected
                    } else if (pendingProbeError != null && !playbackReady) {
                        buffering = false
                        error = pendingProbeError
                        pendingProbeError = null
                    }
                }
            }
            engine.mediaSource(option.video, client, effectiveMime, privatePlayback, probedAudioMimes.orEmpty())
        }
        player.setMediaSource(sourceToPlay)
        player.prepare()
        if (resume > 0) player.seekTo(resume)
        // Links can take a while: by now the user may have left the app, and nothing must play there.
        player.playWhenReady = play && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        handledRetry = retryTick
        carry = null
    }

    // The connection dropped: start again by itself when it is back, with the player on screen.
    // The stream itself does not work: ask for new links, then go through the other servers.
    LaunchedEffect(error, failure) {
        resuming = false
        val why = failure
        if (error == null || why == null) return@LaunchedEffect
        // The site is waiting for the user: leave the question on screen.
        if (eu.kanade.tachiyomi.network.SiteCheck.find(error) != null) { tryingServer = false; return@LaunchedEffect }
        // A television goes on with the phone locked.
        suspend fun onScreen() { if (tv == null) lifecycleOwner.lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) } }
        when (val step = recovery(why, live().currentPosition, everPlayed, streamVideos, videoIndex, meteredCap, autoResume, fallback)) {
            is Recovery.Wait -> {
                resuming = true
                awaitInternet(context)
                delay(step.ms)
                onScreen()
                retry(play = live().playWhenReady)
            }
            Recovery.GiveUp -> tryingServer = false
            Recovery.Refresh -> {
                onScreen()
                retry(play = live().playWhenReady)
            }
            is Recovery.Switch -> {
                onScreen()
                playAfterRetry = live().playWhenReady
                notice = switchingText.format(streamVideos[step.index].label)
                useStream(step.index)
                retryTick++
            }
        }
    }

    // Position ticker, progress saving, watch time, and next-episode video-list prefetch.
    LaunchedEffect(player, episode.id) {
        val log = EpisodeLog(app, engine, state, privateSession)
        while (isActive) {
            // Controls on screen: smooth seek bar. Hidden: one tick a second is enough for skip
            // buttons, prefetch and saving, and halves the screen's recompositions while watching.
            val uiVisible = controls || settings
            delay(if (uiVisible) 500L else 1_000L)
            val playing = live()
            position = carry?.first ?: playing.currentPosition
            if (uiVisible) buffered = playing.bufferedPosition
            if (playing.duration > 0) duration = playing.duration
            log.tick(playing, position, carry?.first ?: tv?.resumePoint ?: position, duration, playingOffline, error != null, fallback)
        }
    }

    // Hide controls after a few seconds of playback.
    LaunchedEffect(controls, isPlaying, settings) {
        if (controls && isPlaying && !settings) { delay(hideAfter); controls = false }
    }

    // Media controls of the system. In incognito they would show the title outside the app: there are none.
    val goTo by rememberUpdatedState(onEpisode)
    DisposableEffect(player) {
        if (privatePlayback) return@DisposableEffect onDispose { }
        val controls = card ?: NowPlaying(context.applicationContext, player, state.anime.title, episode.name)
        card = controls
        tv?.let { controls.moveTo(it, true) }
        controls.neighbours(state.prev?.let { p -> { goTo(p.id) } }, state.next?.let { n -> { goTo(n.id) } })
        val cover = if (controls.hasArtwork) null else scope.launch {
            coverBytes(context, io.github.cascodombra.sumika.image.animeCoverRequestBuilder(context, source, state.anime.thumbnailUrl))?.let(controls::artwork)
        }
        // Added now, the observer is told at once that the screen is already there.
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) controls.show(true) else if (e == Lifecycle.Event.ON_STOP) controls.show(false)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            cover?.cancel()
            // Disposed before the player, which hands them over with the television.
            if (!goesOn()) {
                card = null
                controls.close()
            }
        }
    }

    // Pause when the screen goes to the background (not when it shrinks into Picture in Picture).
    val lifecycle = lifecycleOwner.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP && tv == null) player.pause() }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    DisposableEffect(activity) {
        val comp = activity as? ComponentActivity
        val pipListener = Consumer<PictureInPictureModeChangedInfo> { inPip = it.isInPictureInPictureMode; if (inPip) controls = false }
        comp?.addOnPictureInPictureModeChangedListener(pipListener)
        onDispose { comp?.removeOnPictureInPictureModeChangedListener(pipListener) }
    }
    // Opening/ending/recap times: from the source, otherwise from AniSkip (needs the MyAnimeList id).
    val segmentsKnown = duration > 0
    LaunchedEffect(playingOffline, videoIndex, segmentsKnown) {
        if (segmentsKnown && kept != null && segments.isNotEmpty() && segments === kept.segments && videoIndex == kept.index) return@LaunchedEffect
        findSegments(app, state.anime, episode, streamVideos.getOrNull(videoIndex), duration).let { if (it.isNotEmpty() || !segmentsKnown) segments = it }
    }
    val skipButtonsOn = remember { io.github.cascodombra.sumika.anime.PlayerSettings.skipButtons(context) }
    val currentSkip = if (skipButtonsOn) {
        segments.skippableAt(position)
    } else {
        null
    }
    val skippedText = stringResource(R.string.player_skipped)
    LaunchedEffect(currentSkip) {
        val seg = currentSkip ?: return@LaunchedEffect
        if (io.github.cascodombra.sumika.anime.PlayerSettings.autoSkip(context) && seg.startMs !in skipped) {
            skipped += seg.startMs
            delay(1_200)
            if (live().currentPosition in seg.startMs until seg.endMs) {
                live().seekTo(seg.endMs)
                notice = skippedText
            }
        }
    }
    LaunchedEffect(notice) { notice?.let { delay(if (it.length > 24) 4_500L else 2_000L); notice = null } }
    // Sleep timer.
    LaunchedEffect(sleepAt) {
        val at = sleepAt ?: return@LaunchedEffect
        delay((at - System.currentTimeMillis()).coerceAtLeast(0))
        live().pause()
        sleepAt = null
        controls = true
    }

    // Picture in Picture: play/pause action; on Android 12+ going Home while playing enters it by itself.
    val pipLabel = stringResource(if (isPlaying) R.string.player_pause else R.string.player_play)
    fun pipParams(): PictureInPictureParams = PictureInPictureParams.Builder().setAspectRatio(aspect).apply {
        val intent = android.app.PendingIntent.getBroadcast(
            context, 0, android.content.Intent(PIP_ACTION).setPackage(context.packageName),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val icon = android.graphics.drawable.Icon.createWithResource(context, if (isPlaying) R.drawable.ic_pip_pause else R.drawable.ic_pip_play)
        setActions(listOf(android.app.RemoteAction(icon, pipLabel, pipLabel, intent)))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(isPlaying && tv == null)
    }.build()
    LaunchedEffect(isPlaying, aspect, tv) { runCatching { activity?.setPictureInPictureParams(pipParams()) } }

    Box(Modifier.fillMaxSize()) {
        ContentFrame(
            player = picture,
            modifier = Modifier.fillMaxSize(),
            contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
        )
        val televisionVolume by produceState<Float?>(null, tv) {
            val screen = tv
            value = null
            if (screen == null) return@produceState
            fun read() { value = if (screen.isCommandAvailable(Player.COMMAND_GET_DEVICE_VOLUME)) screen.deviceVolume.toFloat() / screen.deviceInfo.maxVolume else null }
            val listener = object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = read()
            }
            read()
            screen.addListener(listener)
            awaitDispose { screen.removeListener(listener) }
        }
        PlayerOverlay(
            s = OverlayState(
                title = state.anime.title,
                episode = episode.name,
                quality = if (playingOffline) offlineLabel else streamVideos.getOrNull(videoIndex)?.label.orEmpty(),
                isPlaying = isPlaying,
                buffering = buffering,
                position = position,
                buffered = buffered,
                duration = duration,
                speed = speed,
                holdToSpeed = holdToSpeed && isPlaying && target == null && speed < HOLD_SPEED,
                inPip = inPip,
                hasPrev = state.prev != null,
                nextName = state.next?.name,
                upNext = upNext,
                cues = if (subtitleFile?.on == true) fileCues else cues,
                error = if (tryingServer) null else if (resuming && error != null) stringResource(R.string.player_no_connection) else error?.let { stringResource(R.string.player_error, it) },
                canChooseQuality = streamVideos.size > 1,
                segments = segments,
                skip = currentSkip,
                notice = notice,
                seekSeconds = (seekMs / 1000).toInt(),
                introSeconds = io.github.cascodombra.sumika.anime.PlayerSettings.introSeconds(context),
                sub = subStyle,
                sleeping = sleepAt != null || sleepAtEnd,
                television = target?.device?.name,
                televisionReady = target != null && everPlayed && !buffering,
                televisionVolume = televisionVolume,
                televisionShape = stringResource(if (shape == TvShape.FILL && tv?.aspect != null) R.string.player_tv_shape_fill else R.string.player_tv_shape_fit),
            ),
            a = OverlayActions(
                back = onBack,
                playPause = ::togglePlay,
                retry = { fallback.reset(); retry() },
                seekTo = { live().seekTo(it); position = it },
                seekBy = { d ->
                    val t = (live().currentPosition + d).coerceIn(0L, live().duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
                    live().seekTo(t); position = t
                },
                toggleFill = {
                    val screen = tv
                    val aspect = screen?.aspect
                    if (screen == null) fill = !fill
                    else if (aspect == null) notice = shapeFixed
                    else if (TsShape.fills(aspect)) notice = shapeFull
                    else {
                        shape = if (shape == TvShape.FIT) TvShape.FILL else TvShape.FIT
                        io.github.cascodombra.sumika.anime.PlayerSettings.setTvShape(context, shape)
                        screen.shape = shape
                    }
                },
                pip = activity?.takeIf { target == null }?.let { act -> { runCatching { act.enterPictureInPictureMode(pipParams()) } } },
                holdSpeed = { on -> player.setPlaybackSpeed(if (on) HOLD_SPEED else speed) },
                sheet = { sheetMode = it; settings = true },
                prev = { state.prev?.let { onEpisode(it.id) } },
                next = { upNext = false; state.next?.let { onEpisode(it.id) } },
                cancelUpNext = { upNext = false; controls = true },
                skipSegment = { currentSkip?.let { skipped += it.startMs; live().seekTo(it.endMs); position = it.endMs } },
                televisionVolume = { level -> tv?.let { it.setDeviceVolume(kotlin.math.round(level * it.deviceInfo.maxVolume).toInt(), 0) } },
            ),
            controls = controls,
            onControls = { controls = it },
        )
    }

    if (settings) {
        GlassSheet(onDismissRequest = { settings = false }, dark = true) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                val all = sheetMode == SheetMode.ALL
                if (sheetMode == SheetMode.TV) TvSection(target) { onTarget(it); settings = false }
                val offline = state.offlineSource != null
                if (all && (offline || streamVideos.isNotEmpty())) SheetLabel(stringResource(R.string.player_quality))
                if (all && (offline || streamVideos.isNotEmpty())) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (offline) PillChip(offlineLabel, playingOffline) { if (!playingOffline) forgetPicks(); playingOffline = true; settings = false }
                    // Asked to the source only on request: what is on the phone plays without it.
                    if (offline && streamVideos.isEmpty()) PillChip(stringResource(R.string.player_online), false) {
                        if (!findingServers) {
                            findingServers = true
                            noServers = false
                            scope.launch {
                                val found = try { engine.awaitVideos(episode, state.anime) } catch (e: CancellationException) { throw e } catch (_: Throwable) { emptyList() }
                                if (streamVideos.isEmpty()) streamVideos = found
                                noServers = found.isEmpty()
                                findingServers = false
                            }
                        }
                    }
                    streamVideos.forEachIndexed { i, v -> PillChip(v.label, !playingOffline && i == videoIndex) { if (playingOffline) forgetPicks(); playingOffline = false; fallback.reset(); useStream(i); settings = false } }
                }
                if (all && (findingServers || noServers)) Text(
                    if (findingServers) stringResource(R.string.player_loading_videos) else noVideos,
                    color = DarkColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp),
                )
                if (tv != null && (all || sheetMode == SheetMode.SUBTITLES)) {
                    onTelevision?.let { show ->
                        if (show.subtitles.isNotEmpty()) TrackSection(stringResource(R.string.player_subtitles), show.subtitles, stringResource(R.string.player_off)) { t ->
                            again {
                                tvSubtitle = t?.takeIf { !it.file }?.label
                                subtitleFile?.let { if (it.on != (t?.file == true)) useFile(it.used(!it.on)) }
                                if (t?.file != true) io.github.cascodombra.sumika.anime.PlayerSettings.setSubtitleLanguage(context, if (t == null) "off" else t.language)
                            }
                        } else if (!all) {
                            SheetLabel(stringResource(R.string.player_subtitles))
                            Text(stringResource(R.string.player_no_subtitles), color = DarkColors.textSecondary, fontSize = 14.sp)
                        }
                        if (!all) {
                            SubtitleFileRow(subtitleFile, ::chooseFile, ::removeFile)
                            if (show.subtitles.any { it.selected }) SubtitleDelaySection(delayNow(), subtitleFile?.on == true) { setSubtitleDelay(subtitleFile?.on == true, it) }
                        }
                        if (show.audio.size > 1) TrackSection(stringResource(R.string.player_audio), show.audio) { t ->
                            again {
                                tvAudio = t?.label
                                io.github.cascodombra.sumika.anime.PlayerSettings.setAudioLanguage(context, t?.language)
                            }
                        }
                    }
                }
                // Resolutions inside an adaptive stream (HLS/DASH): Auto lets ExoPlayer adapt to the connection.
                val resolutions = videoChoices(tracks)
                if (all && resolutions.size > 1) {
                    val auto = player.trackSelectionParameters.overrides.keys.none { it.type == C.TRACK_TYPE_VIDEO }
                    SheetLabel(stringResource(R.string.player_resolution))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillChip(stringResource(R.string.player_auto), auto) {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).build()
                            settings = false
                        }
                        resolutions.forEach { t -> PillChip(t.label, !auto && t.selected) { select(player, t, C.TRACK_TYPE_VIDEO); settings = false } }
                    }
                }
                if (all && tv == null) {
                    SheetLabel(stringResource(R.string.player_upscale))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        UpscaleLevel.entries.forEach { l ->
                            PillChip(stringResource(upscaleName(l)), l == upscale) {
                                upscale = l
                                io.github.cascodombra.sumika.anime.PlayerSettings.setUpscale(context, l)
                            }
                        }
                    }
                    upscaleNote(upscale, picture.decision)?.let {
                        Text(it, color = DarkColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                }
                val subs = textChoices(tracks, C.TRACK_TYPE_TEXT)
                val textOff = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
                val file = subtitleFile
                val fileOn = file?.on == true
                if (sheetMode == SheetMode.SUBTITLES && subs.isEmpty() && file == null && tv == null) {
                    SheetLabel(stringResource(R.string.player_subtitles))
                    Text(stringResource(R.string.player_no_subtitles), color = DarkColors.textSecondary, fontSize = 14.sp)
                }
                if ((all || sheetMode == SheetMode.SUBTITLES) && tv == null && (subs.isNotEmpty() || file != null)) {
                    SheetLabel(stringResource(R.string.player_subtitles))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillChip(stringResource(R.string.player_off), !fileOn && (textOff || subs.isEmpty())) {
                            if (fileOn) useFile(file?.used(false))
                            // With only the file to turn off, other episodes keep theirs.
                            if (subs.isEmpty()) { settings = false; return@PillChip }
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                            io.github.cascodombra.sumika.anime.PlayerSettings.setSubtitleLanguage(context, "off")
                            settings = false
                        }
                        subs.forEach { t ->
                            PillChip(t.label, t.selected && !textOff && !fileOn) {
                                if (fileOn) useFile(file?.used(false))
                                select(player, t, C.TRACK_TYPE_TEXT)
                                io.github.cascodombra.sumika.anime.PlayerSettings.setSubtitleLanguage(context, t.language)
                                settings = false
                            }
                        }
                        if (file != null) PillChip(shortName(file.name), fileOn) { if (!fileOn) useFile(file.used(true)); settings = false }
                    }
                }
                if (sheetMode == SheetMode.SUBTITLES && tv == null) {
                    SubtitleFileRow(file, ::chooseFile, ::removeFile)
                    if (fileOn || subs.isNotEmpty() && !textOff) {
                        SubtitleDelaySection(delayNow(), fileOn, if (fileOn) fileCues else cues) { setSubtitleDelay(fileOn, it) }
                    }
                }
                val audio = textChoices(tracks, C.TRACK_TYPE_AUDIO)
                if ((all || sheetMode == SheetMode.SUBTITLES) && audio.size > 1) {
                    SheetLabel(stringResource(R.string.player_audio))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        audio.forEach { t ->
                            PillChip(t.label, t.selected) {
                                select(player, t, C.TRACK_TYPE_AUDIO)
                                io.github.cascodombra.sumika.anime.PlayerSettings.setAudioLanguage(context, t.language)
                                settings = false
                            }
                        }
                    }
                }
                // A television draws them its own way.
                if (sheetMode == SheetMode.SUBTITLES && tv == null) {
                    SubtitleStyleSection(subStyle) { subStyle = it; it.save(context) }
                }
                if (all) {
                    SheetLabel(stringResource(R.string.player_sleep))
                    val left = sleepAt?.let { ((it - System.currentTimeMillis()) / 60_000).coerceAtLeast(0) + 1 }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillChip(stringResource(R.string.player_off), sleepAt == null && !sleepAtEnd) { sleepAt = null; sleepAtEnd = false }
                        listOf(15, 30, 45, 60).forEach { m ->
                            PillChip(stringResource(R.string.player_minutes, m), false) {
                                sleepAt = System.currentTimeMillis() + m * 60_000L; sleepAtEnd = false; settings = false
                            }
                        }
                        PillChip(stringResource(R.string.player_end_of_episode), sleepAtEnd) { sleepAtEnd = true; sleepAt = null; settings = false }
                    }
                    if (left != null) Text(stringResource(R.string.player_sleep_left, left.toInt()), color = DarkColors.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                    if (segments.isNotEmpty()) {
                        SheetLabel(stringResource(R.string.player_chapters))
                        segments.forEach { seg ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { live().seekTo(seg.startMs); settings = false }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                            ) {
                                Text(TimeFormat.clock(seg.startMs), color = DarkColors.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(64.dp))
                                Text(segmentName(seg), color = Color.White, fontSize = 14.sp)
                            }
                        }
                    }
                }
                if (sheetMode == SheetMode.EPISODES) {
                    val list by library.episodes(state.anime.id).collectAsState(initial = emptyList())
                    SheetLabel(stringResource(R.string.player_episodes))
                    list.sortedBy { it.number }.forEach { ep ->
                        val current = ep.id == episode.id
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(if (current) DarkColors.accent.copy(alpha = 0.18f) else Color.Transparent)
                                .clickable(enabled = !current) { settings = false; onEpisode(ep.id) }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                ep.name, color = if (ep.seen && !current) DarkColors.textSecondary else Color.White,
                                fontSize = 15.sp, fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                            )
                            if (current) Text(stringResource(R.string.player_now_playing), color = DarkColors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            else if (ep.seen) Text(stringResource(R.string.player_watched), color = DarkColors.textSecondary, fontSize = 12.sp)
                        }
                    }
                }
                if ((all || sheetMode == SheetMode.SPEED) && tv == null) {
                    SheetLabel(stringResource(R.string.player_speed))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Speeds.forEach { s ->
                            PillChip(formatSpeed(s), s == speed) {
                                speed = s
                                player.setPlaybackSpeed(s)
                                io.github.cascodombra.sumika.AppPrefs.setPlayerSpeed(context, s)
                                if (sheetMode == SheetMode.SPEED) settings = false
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The audio and subtitle languages last chosen, in place of any track chosen by hand. */
@androidx.annotation.OptIn(UnstableApi::class)
private fun preferLanguages(context: Context, player: Player) {
    val sub = io.github.cascodombra.sumika.anime.PlayerSettings.subtitleLanguage(context)
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setPreferredAudioLanguage(io.github.cascodombra.sumika.anime.PlayerSettings.audioLanguage(context))
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, sub == "off")
        .setPreferredTextLanguage(sub.takeIf { it != "off" })
        .build()
}

/** Sounds or subtitles of what is on the television; [off] = the way to have none, given as null. */
@Composable
private fun TrackSection(title: String, tracks: List<TvTrack>, off: String? = null, onPick: (TvTrack?) -> Unit) {
    SheetLabel(title)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (off != null) PillChip(off, tracks.none { it.selected }) { onPick(null) }
        tracks.forEach { t -> PillChip(if (t.file) shortName(t.label) else t.label, t.selected) { onPick(t) } }
    }
}

private fun shortName(file: String) = if (file.length > 40) file.take(26) + "…" + file.takeLast(12) else file

/** Adding a file of subtitles, or another one in its place. */
@Composable
private fun SubtitleFileRow(file: SubtitleFile?, onAdd: () -> Unit, onRemove: () -> Unit) {
    FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PillChip(stringResource(if (file == null) R.string.player_sub_add else R.string.player_sub_replace), selected = false, onClick = onAdd)
        if (file != null) PillChip(stringResource(R.string.player_sub_remove), selected = false, onClick = onRemove)
    }
}

/** How late the subtitles are shown, in milliseconds; [now] = what they say, as this sheet covers them. */
@Composable
private fun SubtitleDelaySection(ms: Int, file: Boolean, now: String? = null, onChange: (Int) -> Unit) {
    SheetLabel(stringResource(R.string.player_sub_delay))
    val seconds = "%.1f".format(kotlin.math.abs(ms) / 1000f)
    Text(
        when {
            ms > 0 -> stringResource(R.string.player_sub_later, seconds)
            ms < 0 -> stringResource(R.string.player_sub_earlier, seconds)
            else -> stringResource(R.string.player_sub_on_time)
        },
        color = Color.White, fontSize = 14.sp,
    )
    Spacer(Modifier.height(8.dp))
    // Those of the video are only known a little ahead of it: they cannot come much earlier.
    val limit = if (file) 300_000 else 10_000
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val steps = if (file) listOf(-10_000, -1_000, -100, 100, 1_000, 10_000) else listOf(-1_000, -100, 100, 1_000)
        steps.forEach { step ->
            val text = (if (step < 0) "\u2212" else "+") + (if (step % 1_000 == 0) "${kotlin.math.abs(step) / 1_000}" else "%.1f".format(kotlin.math.abs(step) / 1000f)) + " s"
            PillChip(text, selected = false) { onChange((ms + step).coerceIn(-limit, limit)) }
        }
        if (ms != 0) PillChip(stringResource(R.string.player_sub_delay_reset), selected = false) { onChange(0) }
    }
    if (now != null) Text(now, color = DarkColors.textSecondary, fontSize = 14.sp, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
}

/** The televisions of the house. They are looked for only while this is open. */
@Composable
private fun TvSection(current: TvTarget?, onPick: (TvTarget?) -> Unit) {
    val context = LocalContext.current
    var found by remember { mutableStateOf<List<TvTarget>>(emptyList()) }
    var searching by remember { mutableStateOf(true) }
    var noWifi by remember { mutableStateOf(false) }
    var round by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(round) {
        searching = true
        val network = TvLink.homeNetwork(context)
        noWifi = network == null
        if (network != null) {
            try {
                TvLink.search(context, network) { d -> scope.launch { if (found.none { it.device.id == d.id }) found = found + TvTarget(d) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                android.util.Log.w("AnimePlayer", "TV search failed: $e")
            }
        }
        searching = false
    }
    SheetLabel(stringResource(R.string.player_tv))
    @Composable
    fun row(text: String, chosen: Boolean, onClick: () -> Unit) = Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(if (chosen) DarkColors.accent.copy(alpha = 0.18f) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(SumikaIcons.Tv, null, tint = if (chosen) DarkColors.accent else Color.White, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (chosen) Text(stringResource(R.string.player_now_playing), color = DarkColors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
    if (current != null) {
        row(current.device.name, true) {}
        Spacer(Modifier.height(8.dp))
        PillChip(stringResource(R.string.player_tv_here), selected = false) { onPick(null) }
    }
    found.filter { it.device.id != current?.device?.id }.forEach { t -> row(t.device.name, false) { onPick(t) } }
    when {
        noWifi -> Text(stringResource(R.string.player_tv_no_wifi), color = DarkColors.textSecondary, fontSize = 14.sp)
        searching -> Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(color = DarkColors.accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.player_tv_searching), color = DarkColors.textSecondary, fontSize = 14.sp)
        }
        found.isEmpty() && current == null -> Text(stringResource(R.string.player_tv_none), color = DarkColors.textSecondary, fontSize = 14.sp)
    }
    if (!searching) {
        Spacer(Modifier.height(10.dp))
        PillChip(stringResource(R.string.player_tv_again), selected = false) { round++ }
    }
}

internal fun upscaleName(level: UpscaleLevel): Int = when (level) {
    UpscaleLevel.OFF -> R.string.player_off
    UpscaleLevel.LIGHT -> R.string.player_upscale_light
    UpscaleLevel.HIGH -> R.string.player_upscale_high
}

/** Says why the picture is not being sharpened as asked, or what the choice costs. */
@Composable
private fun upscaleNote(choice: UpscaleLevel, now: UpscaleDecision): String? = when (now.limit) {
    UpscaleLimit.NONE, UpscaleLimit.SMALL_WINDOW -> if (choice == UpscaleLevel.OFF) null else stringResource(R.string.player_upscale_cost)
    UpscaleLimit.NOT_NEEDED -> stringResource(R.string.player_upscale_not_needed)
    UpscaleLimit.HDR -> stringResource(R.string.player_upscale_hdr)
    UpscaleLimit.UNSUPPORTED -> stringResource(R.string.player_upscale_unsupported)
    UpscaleLimit.BATTERY_SAVER -> stringResource(R.string.player_upscale_saver)
    UpscaleLimit.HEAT -> stringResource(R.string.player_upscale_heat)
    UpscaleLimit.TOO_SLOW -> stringResource(if (now.level == UpscaleLevel.OFF) R.string.player_upscale_slow_off else R.string.player_upscale_slow_light)
}

/** Saves the last position after the screen is gone (the composition scope is already cancelled). */
private fun engineScopeSave(engine: AnimeEngine, episodeId: Long, position: Long, duration: Long, session: Int?, allowAutoDelete: Boolean) {
    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
        runCatching { engine.library.saveProgress(episodeId, position, duration, session, allowAutoDelete) }
    }
}

private fun textChoices(tracks: Tracks, type: Int): List<TrackChoice> {
    val raw = tracks.groups.filter { it.type == type }.flatMap { g ->
        (0 until g.length).filter { g.isTrackSupported(it) }.map { i ->
            val f = g.getTrackFormat(i)
            var label = f.label ?: f.language?.let { java.util.Locale.forLanguageTag(it).displayLanguage.ifBlank { it } } ?: "Track ${i + 1}"
            // Tell apart tracks with the same language: closed captions, forced, channel count.
            if (f.sampleMimeType == MimeTypes.APPLICATION_CEA608 || f.sampleMimeType == MimeTypes.APPLICATION_CEA708) label += " (CC)"
            if (f.selectionFlags and C.SELECTION_FLAG_FORCED != 0) label += " (forced)"
            if (type == C.TRACK_TYPE_AUDIO && f.channelCount > 2) label += " ${f.channelCount}ch"
            TrackChoice(label, g, i, g.isTrackSelected(i), f.language)
        }
    }
    // Still identical labels get a number, so every chip is distinguishable.
    val seen = HashMap<String, Int>()
    return raw.map { t ->
        val n = (seen[t.label] ?: 0) + 1
        seen[t.label] = n
        if (raw.count { it.label == t.label } > 1) t.copy(label = "${t.label} $n") else t
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun videoChoices(tracks: Tracks): List<TrackChoice> =
    tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { g ->
        // Trick-play (I-frame only) renditions are for seeking previews, not for watching.
        (0 until g.length).filter { g.isTrackSupported(it) && g.getTrackFormat(it).roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0 }.map { i ->
            val f = g.getTrackFormat(i)
            val label = when {
                f.height > 0 && f.bitrate > 0 -> "${f.height}p · ${f.bitrate / 1000} kbps"
                f.height > 0 -> "${f.height}p"
                else -> f.label ?: "Track ${i + 1}"
            }
            TrackChoice(label, g, i, g.isTrackSelected(i), f.language)
        }
    }.distinctBy { it.label }.sortedWith(compareByDescending<TrackChoice> { it.group.getTrackFormat(it.index).height }.thenByDescending { it.group.getTrackFormat(it.index).bitrate })

private fun select(player: Player, t: TrackChoice, type: Int) {
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(type, false)
        .setOverrideForType(TrackSelectionOverride(t.group.mediaTrackGroup, t.index))
        .build()
}

@Composable
private fun SheetLabel(text: String) =
    Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp, bottom = 8.dp))

@Composable
private fun RoundControl(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    size: Int,
    enabled: Boolean = true,
    filled: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        Modifier.size(size.dp).clip(CircleShape)
            .background(if (filled) DarkColors.accent else Color.Black.copy(alpha = 0.35f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, label,
            tint = when {
                !enabled -> Color.White.copy(alpha = 0.3f)
                filled -> DarkColors.onAccent
                else -> Color.White
            },
            modifier = Modifier.size((size * 0.55f).dp),
        )
    }
}

/** Android only accepts Picture in Picture ratios between 1:2.39 and 2.39:1. */
private fun Rational.coerceForPip(): Rational {
    val r = toFloat()
    return when {
        r > 2.39f -> Rational(239, 100)
        r < 1 / 2.39f -> Rational(100, 239)
        else -> this
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Subtitle look chosen by the user. */
internal data class SubStyle(val size: Int, val background: Int, val bold: Boolean, val yellow: Boolean) {
    fun save(c: Context) {
        io.github.cascodombra.sumika.anime.PlayerSettings.setSubSize(c, size)
        io.github.cascodombra.sumika.anime.PlayerSettings.setSubBackground(c, background)
        io.github.cascodombra.sumika.anime.PlayerSettings.setSubBold(c, bold)
        io.github.cascodombra.sumika.anime.PlayerSettings.setSubYellow(c, yellow)
    }

    companion object {
        fun load(c: Context) = SubStyle(
            io.github.cascodombra.sumika.anime.PlayerSettings.subSize(c),
            io.github.cascodombra.sumika.anime.PlayerSettings.subBackground(c),
            io.github.cascodombra.sumika.anime.PlayerSettings.subBold(c),
            io.github.cascodombra.sumika.anime.PlayerSettings.subYellow(c),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubtitleStyleSection(style: SubStyle, onChange: (SubStyle) -> Unit) {
    SheetLabel(stringResource(R.string.player_sub_style))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(15 to R.string.player_size_small, 19 to R.string.player_size_normal, 24 to R.string.player_size_large, 30 to R.string.player_size_huge)
            .forEach { (v, l) -> PillChip(stringResource(l), style.size == v) { onChange(style.copy(size = v)) } }
    }
    Spacer(Modifier.height(8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(0 to R.string.player_bg_none, 40 to R.string.player_bg_light, 75 to R.string.player_bg_dark)
            .forEach { (v, l) -> PillChip(stringResource(l), style.background == v) { onChange(style.copy(background = v)) } }
        PillChip(stringResource(R.string.player_sub_bold), style.bold) { onChange(style.copy(bold = !style.bold)) }
        PillChip(stringResource(R.string.player_sub_yellow), style.yellow) { onChange(style.copy(yellow = !style.yellow)) }
    }
}

@Composable
internal fun segmentName(s: io.github.cascodombra.sumika.anime.Segment): String = when (s.type) {
    eu.kanade.tachiyomi.animesource.model.ChapterType.Opening, eu.kanade.tachiyomi.animesource.model.ChapterType.MixedOp -> stringResource(R.string.player_part_opening)
    eu.kanade.tachiyomi.animesource.model.ChapterType.Ending -> stringResource(R.string.player_part_ending)
    eu.kanade.tachiyomi.animesource.model.ChapterType.Recap -> stringResource(R.string.player_part_recap)
    eu.kanade.tachiyomi.animesource.model.ChapterType.Other -> s.name.ifBlank { stringResource(R.string.player_part_other) }
}
