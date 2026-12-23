package io.github.cascodombra.sumika.ui.anime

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
import io.github.cascodombra.sumika.anime.toSegments
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.ui.compose.ContentFrame
import coil3.request.allowHardware
import coil3.toBitmap
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.AnimeEngine
import io.github.cascodombra.sumika.anime.AutoResume
import io.github.cascodombra.sumika.anime.FallbackStep
import io.github.cascodombra.sumika.anime.NowPlaying
import io.github.cascodombra.sumika.anime.PlaybackFailure
import io.github.cascodombra.sumika.anime.ServerFallback
import io.github.cascodombra.sumika.anime.serverOptions
import io.github.cascodombra.sumika.anime.awaitInternet
import io.github.cascodombra.sumika.anime.failure
import io.github.cascodombra.sumika.anime.isConnectionProblem
import io.github.cascodombra.sumika.anime.VideoOption
import io.github.cascodombra.sumika.anime.upscale.UpscaleDecision
import io.github.cascodombra.sumika.anime.upscale.UpscaleLevel
import io.github.cascodombra.sumika.anime.upscale.UpscaleLimit
import io.github.cascodombra.sumika.anime.upscale.UpscaledPlayer
import io.github.cascodombra.sumika.anime.selectInitialVideoIndex
import io.github.cascodombra.sumika.anime.streamChoices
import io.github.cascodombra.sumika.anime.shouldPrefetchNextEpisode
import io.github.cascodombra.sumika.data.AnimeEntity
import io.github.cascodombra.sumika.data.EpisodeEntity
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.theme.DarkColors
import io.github.cascodombra.sumika.sourceapi.SourceRuntime
import io.github.cascodombra.sumika.ui.format.TimeFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private sealed interface Load {
    data object Loading : Load
    data class Failed(val message: String) : Load
    data class Ready(
        val anime: AnimeEntity,
        val episode: EpisodeEntity,
        val videos: List<VideoOption>,
        val prev: EpisodeEntity?,
        val next: EpisodeEntity?,
        val offlineSource: MediaSource? = null,
    ) : Load
}

/** One choosable audio or subtitle track of the current video. */
private data class TrackChoice(val label: String, val group: Tracks.Group, val index: Int, val selected: Boolean, val language: String? = null)

private const val PIP_ACTION = "io.github.cascodombra.sumika.PIP_PLAY_PAUSE"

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
    var load by remember(episodeId) { mutableStateOf<Load>(Load.Loading) }
    var reloadTick by remember { mutableIntStateOf(0) }
    val noVideos = stringResource(R.string.player_no_videos)

    LaunchedEffect(episodeId, reloadTick) {
        load = Load.Loading
        load = try {
            val episode = library.episode(episodeId) ?: error("Episode not found")
            val anime = library.animeOnce(episode.animeId) ?: error("Anime not found")
            val (next, prev) = library.neighbours(episode)
            val offlineSource = engine.downloadedMediaSource(episodeId)
            if (offlineSource != null) {
                Load.Ready(anime, episode, emptyList(), prev, next, offlineSource)
            } else {
                val videos = engine.awaitVideos(episode, anime, forceRefresh = reloadTick > 0)
                if (videos.isEmpty()) Load.Failed(noVideos) else Load.Ready(anime, episode, videos, prev, next)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val root = generateSequence(e) { it.cause }.last()
            Load.Failed(root.message?.takeIf { it.isNotBlank() } ?: root.javaClass.simpleName)
        }
    }

    // Full screen, landscape, screen kept on while the player is open; all restored on the way out.
    val view = LocalView.current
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
                PillChip(stringResource(R.string.update_retry), selected = true) { reloadTick++ }
            }
            is Load.Ready -> PlayerContent(
                state,
                engine,
                activity,
                onBack,
                onEpisode = { AnimeNav.play(engine, it) },
            )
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
private fun PlayerContent(state: Load.Ready, engine: AnimeEngine, activity: Activity?, onBack: () -> Unit, onEpisode: (Long) -> Unit) {
    val library = engine.library
    val scope = rememberCoroutineScope()
    val source = library.source(state.anime.source)
    val client = (source as? AnimeHttpSource)?.client ?: SourceRuntime.network.client
    val player: ExoPlayer = remember { engine.buildPlayer() }
    val context = LocalContext.current
    // What the screen draws: the same player, with the GPU stage in between when a sharper picture is wanted.
    val picture = remember { UpscaledPlayer(context.applicationContext, player) }
    var upscale by remember { mutableStateOf(io.github.cascodombra.sumika.anime.PlayerSettings.upscale(context)) }
    LaunchedEffect(upscale) { picture.choice = upscale }
    // Data saving: on a metered network streams start at most at the chosen quality (read once per screen).
    val meteredCap = remember {
        if (io.github.cascodombra.sumika.net.currentNetworkCost(context) == io.github.cascodombra.sumika.net.NetworkCost.METERED) {
            io.github.cascodombra.sumika.anime.meteredHeightCap(io.github.cascodombra.sumika.anime.PlayerSettings.meteredQuality(context))
        } else {
            null
        }
    }
    var playingOffline by remember(state.episode.id) { mutableStateOf(state.offlineSource != null) }
    var streamVideos by remember(state.episode.id) { mutableStateOf(state.videos) }
    var videoIndex by remember(state.episode.id) {
        mutableIntStateOf(selectInitialVideoIndex(streamChoices(state.videos), meteredCap))
    }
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
    var isPlaying by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var cues by remember { mutableStateOf("") }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var error by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<PlaybackFailure?>(null) }
    // Asking again: the tick reloads the video, from where it stopped and paused if it was paused.
    var retryTick by remember { mutableIntStateOf(0) }
    var handledRetry by remember { mutableIntStateOf(0) }
    var playAfterRetry by remember { mutableStateOf(true) }
    var resuming by remember { mutableStateOf(false) }
    val autoResume = remember(state.episode.id) { AutoResume() }
    val fallback = remember(state.episode.id) { ServerFallback() }
    // Whether the stream in use ever played.
    var everPlayed by remember(state.episode.id) { mutableStateOf(false) }
    val switchingText = stringResource(R.string.player_trying_other)
    // The server or quality in use, found again by name in a refreshed list.
    var wantedLabel by remember(state.episode.id) { mutableStateOf<String?>(null) }
    var controls by remember { mutableStateOf(true) }
    var settings by remember { mutableStateOf(false) }
    var fill by remember { mutableStateOf(false) }
    val privateSession = remember { io.github.cascodombra.sumika.data.Incognito.session.value?.id }
    val privatePlayback = privateSession != null
    var speed by remember { mutableFloatStateOf(io.github.cascodombra.sumika.AppPrefs.playerSpeed(context)) }
    var sheetMode by remember { mutableStateOf(SheetMode.ALL) }
    var buffered by remember { mutableLongStateOf(0L) }
    var upNext by remember { mutableStateOf(false) }
    val seekMs = remember { io.github.cascodombra.sumika.anime.PlayerSettings.seekSeconds(context) * 1000L }
    val autoplay = remember { io.github.cascodombra.sumika.anime.PlayerSettings.autoplayNext(context) }
    val hideAfter = remember { io.github.cascodombra.sumika.anime.PlayerSettings.hideAfterMs(context).toLong() }
    var segments by remember { mutableStateOf<List<io.github.cascodombra.sumika.anime.Segment>>(emptyList()) }
    val skipped = remember { mutableSetOf<Long>() }
    var notice by remember { mutableStateOf<String?>(null) }
    var subStyle by remember { mutableStateOf(SubStyle.load(context)) }
    var sleepAt by remember { mutableStateOf<Long?>(null) }
    var sleepAtEnd by remember { mutableStateOf(false) }
    val app = context.applicationContext as io.github.cascodombra.sumika.SumikaApplication
    var inPip by remember { mutableStateOf(false) }
    LaunchedEffect(inPip) { picture.pictureInPicture = inPip }
    var aspect by remember { mutableStateOf(Rational(16, 9)) }
    val episode = state.episode
    val lifecycleOwner = LocalLifecycleOwner.current
    val next by rememberUpdatedState(state.next)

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
            player.isPlaying -> player.pause()
            else -> { if (player.playbackState == Player.STATE_ENDED) player.seekTo(0); player.play() }
        }
    }
    val togglePlayNow by rememberUpdatedState(::togglePlay)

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
                    duration = player.duration.coerceAtLeast(0)
                }
                if (s == Player.STATE_ENDED) {
                    scope.launch { library.saveProgress(episode.id, player.duration, player.duration, privateSession) }
                    if (sleepAtEnd) { sleepAtEnd = false; controls = true }
                    else if (next != null && autoplay) upNext = true else controls = true
                }
            }
            override fun onCues(cueGroup: CueGroup) { cues = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n") }
            override fun onTracksChanged(t: Tracks) { tracks = t }
            override fun onPlayerError(e: PlaybackException) {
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
        player.setPlaybackSpeed(speed)
        // Last audio and subtitle languages chosen are preferred again.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
            io.github.cascodombra.sumika.anime.PlayerSettings.audioLanguage(context)?.let { setPreferredAudioLanguage(it) }
            when (val sub = io.github.cascodombra.sumika.anime.PlayerSettings.subtitleLanguage(context)) {
                null -> {}
                "off" -> setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                else -> setPreferredTextLanguage(sub)
            }
            // Adaptive streams (HLS/DASH) on a metered network: automatic quality stays within the limit.
            meteredCap?.let { setMaxVideoSize(io.github.cascodombra.sumika.anime.maxWidthForHeight(it), it) }
        }.build()
        if (io.github.cascodombra.sumika.anime.PlayerSettings.rememberBrightness(context)) {
            io.github.cascodombra.sumika.anime.PlayerSettings.brightness(context).takeIf { it >= 0 }?.let { GestureKind.BRIGHTNESS.write(context, activity, it) }
        }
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
            if (io.github.cascodombra.sumika.anime.PlayerSettings.rememberBrightness(context)) {
                activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0 }?.let { io.github.cascodombra.sumika.anime.PlayerSettings.setBrightness(context, it) }
            }
            activity?.resetPlayerBrightness()
            val pos = player.currentPosition
            val dur = player.duration
            if (dur > 0) engineScopeSave(engine, episode.id, pos, dur, privateSession)
            player.removeListener(listener)
            activeProbeJob?.cancel()
            picture.close()
            player.release()
        }
    }

    // (Re)load immediately when offline mode or chosen video changes without blocking on MIME probing.
    // When the URL does not identify its container/playlist, probe in parallel and switch if HLS/DASH.
    LaunchedEffect(playingOffline, videoIndex, probedMimeOverride, probedAudioMimes, retryTick) {
        activeProbeJob?.cancel()
        playbackReady = false
        val keep = player.currentPosition.takeIf { player.mediaItemCount > 0 && it > 0 }
        error = null
        failure = null
        val sourceToPlay = if (playingOffline && state.offlineSource != null) {
            state.offlineSource
        } else {
            val videos = streamVideos.ifEmpty {
                try {
                    buffering = true
                    engine.awaitVideos(episode, state.anime).also { loaded ->
                        streamVideos = loaded
                        val preferred = loaded.indexOfFirst { it.label == wantedLabel }.takeIf { it >= 0 }
                            ?: selectInitialVideoIndex(streamChoices(loaded), meteredCap)
                        if (preferred != videoIndex) {
                            useStream(preferred)
                            return@LaunchedEffect
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val root = generateSequence(e) { it.cause }.last()
                    failure = if (isConnectionProblem(e)) PlaybackFailure.NETWORK else PlaybackFailure.OTHER
                    error = root.message?.takeIf { it.isNotBlank() } ?: root.javaClass.simpleName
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
        val resume = keep ?: episode.positionMs.takeIf { !episode.seen && it > 0 && (episode.durationMs == 0L || it < episode.durationMs * 0.95) } ?: 0L
        if (resume > 0) player.seekTo(resume)
        // Links can take a while: by now the user may have left the app, and nothing must play there.
        player.playWhenReady = (handledRetry == retryTick || playAfterRetry) && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        handledRetry = retryTick
    }

    // The connection dropped: start again by itself when it is back, with the player on screen.
    // The stream itself does not work: ask for new links, then go through the other servers.
    LaunchedEffect(error, failure) {
        resuming = false
        val why = failure
        if (error == null || why == null) return@LaunchedEffect
        if (why == PlaybackFailure.NETWORK) {
            // A server that never played, with others to choose from, is given up sooner.
            val patient = everPlayed || streamVideos.size < 2
            val wait = if (patient) autoResume.nextDelayMs(player.currentPosition) else autoResume.nextDelayMs(player.currentPosition, limit = 1)
            if (wait != null) {
                resuming = true
                awaitInternet(context)
                delay(wait)
                lifecycleOwner.lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
                retry(play = player.playWhenReady)
                return@LaunchedEffect
            }
        }
        // Without a list there is nothing to choose from: the source itself did not answer.
        if (streamVideos.isEmpty()) return@LaunchedEffect
        when (val step = fallback.next(serverOptions(streamVideos), videoIndex, why, meteredCap)) {
            FallbackStep.GiveUp -> {}
            FallbackStep.Refresh -> {
                lifecycleOwner.lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
                retry(play = player.playWhenReady)
            }
            is FallbackStep.Switch -> {
                lifecycleOwner.lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
                playAfterRetry = player.playWhenReady
                notice = switchingText.format(streamVideos[step.index].label)
                useStream(step.index)
                retryTick++
            }
        }
    }

    // Position ticker, progress saving, watch time, and next-episode video-list prefetch.
    LaunchedEffect(player, episode.id) {
        var watched = 0L
        var lastSave = 0L
        var lastTick = System.currentTimeMillis()
        var prefetchedNext = false
        var playedWell = 0L
        while (isActive) {
            // Controls on screen: smooth seek bar. Hidden: one tick a second is enough for skip
            // buttons, prefetch and saving, and halves the screen's recompositions while watching.
            val uiVisible = controls || settings
            delay(if (uiVisible) 500L else 1_000L)
            val now = System.currentTimeMillis()
            position = player.currentPosition
            if (uiVisible) buffered = player.bufferedPosition
            if (player.duration > 0) duration = player.duration
            if (player.isPlaying) {
                watched += now - lastTick
                playedWell += now - lastTick
                // It works again: a problem later on is a new one, with new links and all servers to try.
                if (playedWell > 30_000) { fallback.reset(); playedWell = 0L }
            }
            if (error != null) playedWell = 0L
            lastTick = now
            if (!prefetchedNext && shouldPrefetchNextEpisode(position, duration)) {
                next?.let { nextEp ->
                    prefetchedNext = true
                    engine.prefetchVideos(nextEp.id)
                }
            }
            if (now - lastSave > 5_000 && duration > 0) {
                lastSave = now
                library.saveProgress(episode.id, position, duration, privateSession, allowAutoDelete = false)
                if (watched > 0) { library.addWatchTime(episode.id, episode.animeId, watched, privateSession); watched = 0 }
            }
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
        val card = NowPlaying(context.applicationContext, player, state.anime.title, episode.name)
        card.neighbours(state.prev?.let { p -> { goTo(p.id) } }, state.next?.let { n -> { goTo(n.id) } })
        val cover = scope.launch {
            coverBytes(context, io.github.cascodombra.sumika.image.animeCoverRequestBuilder(context, source, state.anime.thumbnailUrl))?.let(card::artwork)
        }
        // Added now, the observer is told at once that the screen is already there.
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) card.show(true) else if (e == Lifecycle.Event.ON_STOP) card.show(false)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            cover.cancel()
            card.close()
        }
    }

    // Pause when the screen goes to the background (not when it shrinks into Picture in Picture).
    val lifecycle = lifecycleOwner.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) player.pause() }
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
        val own = streamVideos.getOrNull(videoIndex)?.video?.timestamps?.toSegments().orEmpty()
        if (own.isNotEmpty() || !segmentsKnown) { segments = own; return@LaunchedEffect }
        if (!io.github.cascodombra.sumika.anime.PlayerSettings.aniSkip(context) || episode.number <= 0f) return@LaunchedEffect
        val mal = state.anime.malId ?: runCatching { app.scores.find(state.anime.title, "ANIME")?.malId }.getOrNull() ?: return@LaunchedEffect
        segments = io.github.cascodombra.sumika.anime.AniSkipClient { app.http }.find(mal, episode.number.toInt(), duration)
    }
    val skipButtonsOn = remember { io.github.cascodombra.sumika.anime.PlayerSettings.skipButtons(context) }
    val currentSkip = if (skipButtonsOn) {
        segments.firstOrNull { it.skippable && it.contains(position) && it.endMs - position > 1_000 }
    } else {
        null
    }
    val skippedText = stringResource(R.string.player_skipped)
    LaunchedEffect(currentSkip) {
        val seg = currentSkip ?: return@LaunchedEffect
        if (io.github.cascodombra.sumika.anime.PlayerSettings.autoSkip(context) && seg.startMs !in skipped) {
            skipped += seg.startMs
            delay(1_200)
            if (player.currentPosition in seg.startMs until seg.endMs) {
                player.seekTo(seg.endMs)
                notice = skippedText
            }
        }
    }
    LaunchedEffect(notice) { if (notice != null) { delay(2_000); notice = null } }
    // Sleep timer.
    LaunchedEffect(sleepAt) {
        val at = sleepAt ?: return@LaunchedEffect
        delay((at - System.currentTimeMillis()).coerceAtLeast(0))
        player.pause()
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(isPlaying)
    }.build()
    LaunchedEffect(isPlaying, aspect) { runCatching { activity?.setPictureInPictureParams(pipParams()) } }

    Box(Modifier.fillMaxSize()) {
        ContentFrame(
            player = picture,
            modifier = Modifier.fillMaxSize(),
            contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
        )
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
                inPip = inPip,
                hasPrev = state.prev != null,
                nextName = state.next?.name,
                upNext = upNext,
                cues = cues,
                error = if (resuming && error != null) stringResource(R.string.player_no_connection) else error?.let { stringResource(R.string.player_error, it) },
                canChooseQuality = streamVideos.size > 1,
                segments = segments,
                skip = currentSkip,
                notice = notice,
                seekSeconds = (seekMs / 1000).toInt(),
                introSeconds = io.github.cascodombra.sumika.anime.PlayerSettings.introSeconds(context),
                swapGestures = io.github.cascodombra.sumika.anime.PlayerSettings.swapGestures(context),
                sub = subStyle,
                sleeping = sleepAt != null || sleepAtEnd,
            ),
            a = OverlayActions(
                back = onBack,
                playPause = ::togglePlay,
                retry = { fallback.reset(); retry() },
                seekTo = { player.seekTo(it); position = it },
                seekBy = { d ->
                    val t = (player.currentPosition + d).coerceIn(0L, player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
                    player.seekTo(t); position = t
                },
                toggleFill = { fill = !fill },
                pip = activity?.let { act -> { runCatching { act.enterPictureInPictureMode(pipParams()) } } },
                sheet = { sheetMode = it; settings = true },
                prev = { state.prev?.let { onEpisode(it.id) } },
                next = { upNext = false; state.next?.let { onEpisode(it.id) } },
                cancelUpNext = { upNext = false; controls = true },
                skipSegment = { currentSkip?.let { skipped += it.startMs; player.seekTo(it.endMs); position = it.endMs } },
            ),
            controls = controls,
            onControls = { controls = it },
            activity = activity,
        )
    }

    if (settings) {
        GlassSheet(onDismissRequest = { settings = false }, dark = true) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                val all = sheetMode == SheetMode.ALL
                if (all && streamVideos.isNotEmpty()) SheetLabel(stringResource(R.string.player_quality))
                if (all && streamVideos.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    streamVideos.forEachIndexed { i, v -> PillChip(v.label, !playingOffline && i == videoIndex) { playingOffline = false; fallback.reset(); useStream(i); settings = false } }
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
                if (all) {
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
                if (sheetMode == SheetMode.SUBTITLES && subs.isEmpty()) {
                    SheetLabel(stringResource(R.string.player_subtitles))
                    Text(stringResource(R.string.player_no_subtitles), color = DarkColors.textSecondary, fontSize = 14.sp)
                }
                if ((all || sheetMode == SheetMode.SUBTITLES) && subs.isNotEmpty()) {
                    SheetLabel(stringResource(R.string.player_subtitles))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillChip(stringResource(R.string.player_off), textOff) {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                            io.github.cascodombra.sumika.anime.PlayerSettings.setSubtitleLanguage(context, "off")
                            settings = false
                        }
                        subs.forEach { t ->
                            PillChip(t.label, t.selected && !textOff) {
                                select(player, t, C.TRACK_TYPE_TEXT)
                                io.github.cascodombra.sumika.anime.PlayerSettings.setSubtitleLanguage(context, t.language)
                                settings = false
                            }
                        }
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
                if (sheetMode == SheetMode.SUBTITLES) {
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
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { player.seekTo(seg.startMs); settings = false }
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
                if (all || sheetMode == SheetMode.SPEED) {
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

/** The cover for the system's media controls, small: Android passes it between processes. */
private suspend fun coverBytes(context: Context, request: coil3.request.ImageRequest.Builder): ByteArray? {
    val result = coil3.SingletonImageLoader.get(context).execute(request.size(320).allowHardware(false).build())
    val image = (result as? coil3.request.SuccessResult)?.image ?: return null
    return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        java.io.ByteArrayOutputStream().also { image.toBitmap().compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }
}

/** Saves the last position after the screen is gone (the composition scope is already cancelled). */
private fun engineScopeSave(engine: AnimeEngine, episodeId: Long, position: Long, duration: Long, session: Int?) {
    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
        runCatching { engine.library.saveProgress(episodeId, position, duration, session) }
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
