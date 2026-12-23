package io.github.cascodombra.sumika.anime

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import com.google.common.util.concurrent.ListenableFuture
import io.github.cascodombra.sumika.MainActivity
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.anime.tv.TvService
import io.github.cascodombra.sumika.work.UpdateWorker.Companion.hideTitlesWhenLocked

/**
 * Tells Android what is playing, for the media controls of the system, headset buttons and watches. It exists only
 * while the player is on screen or in its small window. Main thread only; [close] before the player is released.
 */
@OptIn(UnstableApi::class)
class NowPlaying(private val context: Context, player: Player, private val title: String, private val episode: String) {
    private var player = player
    private var shown = SessionPlayer(player, title, episode)
    private val session = MediaSession.Builder(context, shown).setId("player").setSessionActivity(openApp()).build()
    private val notifications = NotificationManagerCompat.from(context)
    private val events = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = post()
    }
    private var visible = false
    private var onTv = false
    private var previous: (() -> Unit)? = null
    private var next: (() -> Unit)? = null
    private var image: ByteArray? = null

    /** The controls move to another player: the television, or back. There they stay with the app closed or the phone locked. */
    fun moveTo(other: Player, television: Boolean) {
        if (other === player) return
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
        TvService.card = null
        if (visible || onTv) post() else notifications.cancel(ID)
    }

    init { player.addListener(events) }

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
        if (show || onTv) post() else notifications.cancel(ID)
    }

    fun close() {
        visible = false
        player.removeListener(events)
        session.release()
        TvService.card = null
        if (!onTv) notifications.cancel(ID)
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
            .setContentIntent(openApp())
            .setStyle(MediaStyleNotificationHelper.MediaStyle(session))
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .hideTitlesWhenLocked(context, context.getString(R.string.notify_channel_playing))
            .build()
        if (onTv) TvService.card = notification
        notifications.notify(ID, notification)
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
    )

    private companion object {
        const val ID = TvService.NOTIFICATION
    }
}

/** The player with what it does not know: title, cover, and the episodes before and after. */
@OptIn(UnstableApi::class)
internal class SessionPlayer(player: Player, private val title: String, private val episode: String) : ForwardingSimpleBasePlayer(player) {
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
