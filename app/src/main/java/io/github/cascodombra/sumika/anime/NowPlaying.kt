package io.github.cascodombra.sumika.anime

import android.app.Notification
import android.content.Context
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.anime.tv.TvService
import io.github.cascodombra.sumika.work.UpdateWorker.Companion.hideTitlesWhenLocked

/**
 * Tells Android what is playing, for the media controls of the system, headset buttons and watches. It exists only
 * while the player is on screen or in its small window, or a television plays. Main thread only; [close] before the
 * player is released. There may be two: one of the television, and one of a player opened meanwhile on the phone.
 */
@OptIn(UnstableApi::class)
class NowPlaying(private val context: Context, player: Player, private var title: String, private var episode: String) {
    private var player = player
    private var shown = SessionPlayer(player, title, episode)
    private val session = MediaSession.Builder(context, shown).setId("player-${++count}").setSessionActivity(TvService.openApp(context)).setCallback(Stops()).build()

    // Media3 shows our own buttons in the system's controls only once this kind of controller has asked for them.
    private val buttons = MediaController.Builder(context, session.token)
        .setConnectionHints(Bundle().apply { putBoolean("androidx.media3.session.MediaNotificationManager", true) }).buildAsync()
    private val notifications = NotificationManagerCompat.from(context)
    private val events = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = post()
    }
    private var visible = false
    private var onTv = false
    private var previous: (() -> Unit)? = null
    private var next: (() -> Unit)? = null
    private var image: ByteArray? = null
    private var card: Notification? = null
    val hasArtwork get() = image != null

    /** The television has another episode of the same series. */
    fun episode(title: String, episode: String) {
        this.title = title
        this.episode = episode
        shown.about(title, episode)
        post()
    }

    /** The controls move to another player: the television, or back. There they stay with the app closed or the phone locked. */
    fun moveTo(other: Player, television: Boolean) {
        // Made for a television, it has had that player from the start.
        if (other === player && television == onTv) return
        if (onTv && !television) forgetCard()
        else if (television && visible) notifications.cancel(LOCAL)
        player.removeListener(events)
        player = other
        onTv = television
        shown = SessionPlayer(other, title, episode).also { p ->
            p.neighbours(previous, next)
            image?.let(p::artwork)
            p.onScreen = visible || onTv
        }
        session.player = shown
        other.addListener(events)
        session.setMediaButtonPreferences(if (onTv) listOf(stopButton) else emptyList())
        post()
    }

    private val stopButton by lazy {
        CommandButton.Builder(CommandButton.ICON_STOP).setDisplayName(context.getString(R.string.player_tv_stop)).setSessionCommand(STOP)
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW).build()
    }

    /** Stop in the system's controls does what it does in the notification: with the app closed too. */
    private class Stops : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
            MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(STOP).build()).build()

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            if (command == STOP) TvService.onStop?.invoke()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    init { player.addListener(events) }

    private fun forgetCard() {
        if (TvService.card === card) TvService.card = null
        card = null
    }

    /** Previous and next episode; null when there is none. */
    fun neighbours(previous: (() -> Unit)?, next: (() -> Unit)?) {
        this.previous = previous
        this.next = next
        shown.neighbours(previous, next)
    }

    /** The cover, as PNG or JPEG bytes. */
    fun artwork(image: ByteArray) {
        this.image = image
        shown.artwork(image)
    }

    /** With the player off screen nothing can play, so there is nothing to control. */
    fun show(show: Boolean) {
        visible = show
        shown.onScreen = show || onTv
        if (show || onTv) post() else notifications.cancel(LOCAL)
    }

    fun close() {
        visible = false
        player.removeListener(events)
        MediaController.releaseFuture(buttons)
        session.release()
        // That of the television is the service's, and goes with it.
        if (onTv) forgetCard() else notifications.cancel(LOCAL)
    }

    // Media notifications need no permission; without it, only the ordinary notification is missing.
    @android.annotation.SuppressLint("MissingPermission")
    private fun post() {
        if (!visible && !onTv) return
        TvService.channel(context)
        val notification = NotificationCompat.Builder(context, TvService.CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(episode)
            .setContentIntent(TvService.openApp(context))
            .apply { if (onTv) addAction(R.drawable.ic_stop, context.getString(R.string.player_tv_stop), TvService.stopIntent(context)) }
            .setStyle(MediaStyleNotificationHelper.MediaStyle(session))
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .hideTitlesWhenLocked(context, context.getString(R.string.notify_channel_playing))
            .build()
        if (onTv) {
            card = notification
            TvService.card = notification
        }
        notifications.notify(if (onTv) TvService.NOTIFICATION else LOCAL, notification)
    }

    private companion object {
        /** Not that of the television, which may be playing something else. */
        const val LOCAL = 1005
        val STOP = SessionCommand("io.github.cascodombra.sumika.TV_STOP", Bundle.EMPTY)
        var count = 0
    }
}

/** The player with what it does not know: title, cover, and the episodes before and after. */
@OptIn(UnstableApi::class)
internal class SessionPlayer(player: Player, private var title: String, private var episode: String) : ForwardingSimpleBasePlayer(player) {
    private var previous: (() -> Unit)? = null
    private var next: (() -> Unit)? = null
    private var image: ByteArray? = null

    /** Off screen a headset button must not start a video nobody can see. */
    var onScreen = false

    fun neighbours(previous: (() -> Unit)?, next: (() -> Unit)?) {
        this.previous = previous
        this.next = next
        invalidateState()
    }

    fun artwork(image: ByteArray) {
        this.image = image
        invalidateState()
    }

    fun about(title: String, episode: String) {
        this.title = title
        this.episode = episode
        invalidateState()
    }

    override fun getState(): State {
        val state = super.getState()
        val about = MediaMetadata.Builder().setTitle(title).setArtist(episode)
            .apply { image?.let { setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) } }
            .build()
        val commands = state.availableCommands.buildUpon()
            .removeAll(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS)
            .addIf(Player.COMMAND_SEEK_TO_NEXT, next != null)
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, previous != null)
            .build()
        return state.buildUpon()
            .setAvailableCommands(commands)
            .setPlaylist(state.timeline, state.currentTracks, about)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> =
        if (playWhenReady && !onScreen) com.google.common.util.concurrent.Futures.immediateVoidFuture() else super.handleSetPlayWhenReady(playWhenReady)

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT -> next?.invoke()
            Player.COMMAND_SEEK_TO_PREVIOUS -> previous?.invoke()
            else -> return super.handleSeek(if (mediaItemIndex == C.INDEX_UNSET) 0 else mediaItemIndex, positionMs, seekCommand)
        }
        return com.google.common.util.concurrent.Futures.immediateVoidFuture()
    }
}
