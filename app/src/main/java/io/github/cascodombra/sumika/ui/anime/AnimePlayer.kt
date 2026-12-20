package io.github.cascodombra.sumika.ui.anime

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import androidx.media3.ui.compose.ContentFrame
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.SumikaApplication
import io.github.cascodombra.sumika.anime.AnimeEngine
import io.github.cascodombra.sumika.anime.VideoOption
import io.github.cascodombra.sumika.data.AnimeEntity
import io.github.cascodombra.sumika.data.EpisodeEntity
import io.github.cascodombra.sumika.designsystem.components.PillChip
import io.github.cascodombra.sumika.designsystem.theme.SumikaColors
import io.github.cascodombra.sumika.sourceapi.SourceRuntime
import io.github.cascodombra.sumika.ui.format.TimeFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private sealed interface Load {
    data object Loading : Load
    data class Failed(val message: String) : Load
    data class Ready(val anime: AnimeEntity, val episode: EpisodeEntity, val videos: List<VideoOption>, val prev: EpisodeEntity?, val next: EpisodeEntity?) : Load
}

/** One choosable audio or subtitle track of the current video. */
private data class TrackChoice(val label: String, val group: Tracks.Group, val index: Int, val selected: Boolean)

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
            val videos = library.videos(episode, anime)
            if (videos.isEmpty()) Load.Failed(noVideos) else Load.Ready(anime, episode, videos, prev, next)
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
                CircularProgressIndicator(color = SumikaColors.accent)
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.player_loading_videos), color = Color.White, fontSize = 14.sp)
            }
            is Load.Failed -> Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(state.message, color = Color.White, fontSize = 15.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                PillChip(stringResource(R.string.update_retry), selected = true) { reloadTick++ }
            }
            is Load.Ready -> PlayerContent(state, engine, activity, onBack, onEpisode = { AnimeNav.playEpisode = it })
        }
        if (load !is Load.Ready) {
            IconButton(onClick = onBack, modifier = Modifier.padding(8.dp)) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back), tint = Color.White)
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
    var videoIndex by remember { mutableIntStateOf(0) }
    var isPlaying by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var cues by remember { mutableStateOf("") }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var error by remember { mutableStateOf<String?>(null) }
    var controls by remember { mutableStateOf(true) }
    var settings by remember { mutableStateOf(false) }
    var fill by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1f) }
    var inPip by remember { mutableStateOf(false) }
    var aspect by remember { mutableStateOf(Rational(16, 9)) }
    val episode = state.episode
    val next by rememberUpdatedState(state.next)

    // Player lifecycle: listener, resume position, release with the screen.
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
            override fun onPlaybackStateChanged(s: Int) {
                buffering = s == Player.STATE_BUFFERING
                if (s == Player.STATE_READY) duration = player.duration.coerceAtLeast(0)
                if (s == Player.STATE_ENDED) {
                    scope.launch { library.saveProgress(episode.id, player.duration, player.duration) }
                    next?.let { onEpisode(it.id) }
                }
            }
            override fun onCues(cueGroup: CueGroup) { cues = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n") }
            override fun onTracksChanged(t: Tracks) { tracks = t }
            override fun onPlayerError(e: PlaybackException) { error = e.errorCodeName + (e.cause?.message?.let { ": $it" } ?: "") }
            override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) {
                if (size.width > 0 && size.height > 0) aspect = Rational(size.width, size.height).coerceForPip()
            }
        }
        player.addListener(listener)
        onDispose {
            val pos = player.currentPosition
            val dur = player.duration
            if (dur > 0) engineScopeSave(engine, episode.id, pos, dur)
            player.removeListener(listener)
            player.release()
        }
    }

    // (Re)load when the chosen video changes, keeping the position.
    LaunchedEffect(videoIndex) {
        val keep = player.currentPosition.takeIf { player.mediaItemCount > 0 && it > 0 }
        error = null
        val option = state.videos[videoIndex]
        player.setMediaSource(engine.mediaSource(option.video, client))
        player.prepare()
        val resume = keep ?: episode.positionMs.takeIf { !episode.seen && it > 0 && (episode.durationMs == 0L || it < episode.durationMs * 0.95) } ?: 0L
        if (resume > 0) player.seekTo(resume)
        player.playWhenReady = true
    }

    // Position ticker, progress saving and watch time.
    LaunchedEffect(player) {
        var watched = 0L
        var lastSave = 0L
        var lastTick = System.currentTimeMillis()
        while (isActive) {
            delay(500)
            val now = System.currentTimeMillis()
            position = player.currentPosition
            if (player.duration > 0) duration = player.duration
            if (player.isPlaying) watched += now - lastTick
            lastTick = now
            if (now - lastSave > 5_000 && duration > 0) {
                lastSave = now
                library.saveProgress(episode.id, position, duration)
                if (watched > 0) { library.addWatchTime(episode.id, episode.animeId, watched); watched = 0 }
            }
        }
    }

    // Hide controls after a few seconds of playback.
    LaunchedEffect(controls, isPlaying, settings) {
        if (controls && isPlaying && !settings) { delay(3_500); controls = false }
    }

    // Pause when the screen goes to the background (not when it shrinks into Picture in Picture).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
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
    // Android 12+: going Home while playing shrinks the player into Picture in Picture by itself.
    LaunchedEffect(isPlaying, aspect) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            activity?.setPictureInPictureParams(PictureInPictureParams.Builder().setAspectRatio(aspect).setAutoEnterEnabled(isPlaying).build())
        }
    }

    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures(
                onTap = { controls = !controls },
                onDoubleTap = { o ->
                    if (o.x < size.width / 2) player.seekBack() else player.seekForward()
                    controls = true
                },
            )
        },
    ) {
        ContentFrame(
            player = player,
            modifier = Modifier.fillMaxSize(),
            contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
        )
        if (cues.isNotBlank()) {
            Text(
                cues,
                style = TextStyle(
                    color = Color.White, fontSize = if (inPip) 10.sp else 18.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                    shadow = Shadow(Color.Black, blurRadius = 6f),
                ),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (controls) 96.dp else 28.dp, start = 32.dp, end = 32.dp)
                    .background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        if (buffering && error == null) CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
        error?.let {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.player_error, it), color = Color.White, textAlign = TextAlign.Center)
                if (state.videos.size > 1) {
                    Spacer(Modifier.height(8.dp))
                    PillChip(stringResource(R.string.player_quality), selected = true) { settings = true }
                }
            }
        }
        AnimatedVisibility(visible = controls && !inPip, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))) {
                // Top bar
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back), tint = Color.White) }
                    Column(Modifier.weight(1f)) {
                        Text(state.anime.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            episode.name + " · " + state.videos[videoIndex].label,
                            color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { fill = !fill }) { Icon(Icons.Outlined.AspectRatio, stringResource(R.string.player_resize), tint = Color.White) }
                    if (activity != null) {
                        IconButton(onClick = {
                            runCatching { activity.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(aspect).build()) }
                        }) { Icon(Icons.Outlined.PictureInPictureAlt, stringResource(R.string.player_pip), tint = Color.White) }
                    }
                    IconButton(onClick = { settings = true }) { Icon(Icons.Outlined.Settings, stringResource(R.string.player_quality), tint = Color.White) }
                }
                // Center controls
                Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    RoundControl(Icons.Rounded.SkipPrevious, stringResource(R.string.player_previous), enabled = state.prev != null, size = 44) { state.prev?.let { onEpisode(it.id) } }
                    RoundControl(Icons.Rounded.Replay10, stringResource(R.string.player_rewind), size = 48) { player.seekBack() }
                    RoundControl(
                        if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        stringResource(if (isPlaying) R.string.player_pause else R.string.player_play), size = 68, filled = true,
                    ) { if (player.isPlaying) player.pause() else { if (player.playbackState == Player.STATE_ENDED) player.seekTo(0); player.play() } }
                    RoundControl(Icons.Rounded.Forward10, stringResource(R.string.player_forward), size = 48) { player.seekForward() }
                    RoundControl(Icons.Rounded.SkipNext, stringResource(R.string.player_next), enabled = state.next != null, size = 44) { state.next?.let { onEpisode(it.id) } }
                }
                // Seek bar
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    var dragging by remember { mutableStateOf<Float?>(null) }
                    val shown = dragging?.let { (it * duration).toLong() } ?: position
                    Slider(
                        value = dragging ?: if (duration > 0) (position / duration.toFloat()).coerceIn(0f, 1f) else 0f,
                        onValueChange = { dragging = it; controls = true },
                        onValueChangeFinished = { dragging?.let { player.seekTo((it * duration).toLong()) }; dragging = null },
                        colors = SliderDefaults.colors(thumbColor = SumikaColors.accent, activeTrackColor = SumikaColors.accent, inactiveTrackColor = Color.White.copy(alpha = 0.3f)),
                    )
                    Row {
                        Text(TimeFormat.clock(shown), color = Color.White, fontSize = 12.sp)
                        Spacer(Modifier.weight(1f))
                        if (speed != 1f) Text("${speed}x  ", color = Color.White, fontSize = 12.sp)
                        Text(TimeFormat.clock(duration), color = Color.White, fontSize = 12.sp)
                    }
                }
            }
        }
    }

    if (settings) {
        ModalBottomSheet(
            onDismissRequest = { settings = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = SumikaColors.darkSurface,
            contentColor = Color.White,
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                SheetLabel(stringResource(R.string.player_quality))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.videos.forEachIndexed { i, v -> PillChip(v.label, i == videoIndex) { videoIndex = i; settings = false } }
                }
                // Resolutions inside an adaptive stream (HLS/DASH): Auto lets ExoPlayer adapt to the connection.
                val resolutions = videoChoices(tracks)
                if (resolutions.size > 1) {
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
                val subs = textChoices(tracks, C.TRACK_TYPE_TEXT)
                val textOff = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
                if (subs.isNotEmpty()) {
                    SheetLabel(stringResource(R.string.player_subtitles))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillChip(stringResource(R.string.player_off), textOff) {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                            settings = false
                        }
                        subs.forEach { t ->
                            PillChip(t.label, t.selected && !textOff) { select(player, t, C.TRACK_TYPE_TEXT); settings = false }
                        }
                    }
                }
                val audio = textChoices(tracks, C.TRACK_TYPE_AUDIO)
                if (audio.size > 1) {
                    SheetLabel(stringResource(R.string.player_audio))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        audio.forEach { t -> PillChip(t.label, t.selected) { select(player, t, C.TRACK_TYPE_AUDIO); settings = false } }
                    }
                }
                SheetLabel(stringResource(R.string.player_speed))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Speeds.forEach { s -> PillChip("${s}x", s == speed) { speed = s; player.setPlaybackSpeed(s) } }
                }
            }
        }
    }
}

/** Saves the last position after the screen is gone (the composition scope is already cancelled). */
private fun engineScopeSave(engine: AnimeEngine, episodeId: Long, position: Long, duration: Long) {
    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
        runCatching { engine.library.saveProgress(episodeId, position, duration) }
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
            TrackChoice(label, g, i, g.isTrackSelected(i))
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
            TrackChoice(label, g, i, g.isTrackSelected(i))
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
            .background(if (filled) SumikaColors.accent else Color.Black.copy(alpha = 0.35f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, label,
            tint = when {
                !enabled -> Color.White.copy(alpha = 0.3f)
                filled -> SumikaColors.onAccent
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
