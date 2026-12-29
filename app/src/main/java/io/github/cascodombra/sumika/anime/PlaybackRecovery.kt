package io.github.cascodombra.sumika.anime

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import eu.kanade.tachiyomi.network.SiteCheckException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first

/** Why playback stopped, as far as getting it going again is concerned. */
internal enum class PlaybackFailure {
    /** The connection dropped or timed out: the same link works again once the network is back. */
    NETWORK,
    /** The server refused the link, usually because it expired: a new video list is needed. */
    LINK,
    /** Anything else (format, decoder, DRM): only another attempt or another source can help. */
    OTHER,
}

internal fun playbackFailure(errorCode: Int, httpStatus: Int?): PlaybackFailure = when {
    httpStatus == 401 || httpStatus == 403 || httpStatus == 404 || httpStatus == 410 || httpStatus == 416 -> PlaybackFailure.LINK
    errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> PlaybackFailure.NETWORK
    else -> PlaybackFailure.OTHER
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun PlaybackException.failure(): PlaybackFailure = playbackFailure(errorCode, this)

@androidx.annotation.OptIn(UnstableApi::class)
internal fun playbackFailure(errorCode: Int, error: Throwable): PlaybackFailure {
    val causes = generateSequence(error) { it.cause }.take(10).toList()
    // Reported as a lost connection, but waiting and trying again does not help: only the user can.
    if (causes.any { it is SiteCheckException }) return PlaybackFailure.OTHER
    return playbackFailure(errorCode, causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode)
}

/** Whether [error] comes from a missing or stalled connection rather than from the server's answer. */
internal fun isConnectionProblem(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(10).any {
    it is java.net.UnknownHostException || it is java.net.SocketException || it is java.net.SocketTimeoutException
}

/**
 * How many times playback restarts by itself after the connection drops. The count starts over once
 * the video has moved on, so a server that keeps failing at the same point is not asked forever.
 */
internal class AutoResume(private val limit: Int = 4) {
    private var used = 0
    private var failedAtMs = Long.MIN_VALUE

    /** Pause before the next restart, or null when it is time to stop and ask. */
    fun nextDelayMs(positionMs: Long, limit: Int = this.limit): Long? {
        if (failedAtMs == Long.MIN_VALUE || kotlin.math.abs(positionMs - failedAtMs) > PROGRESS_MS) used = 0
        failedAtMs = positionMs
        if (used >= limit) return null
        return 1_000L shl used++
    }

    /** Another stream starts with a clean slate. */
    fun reset() {
        used = 0
        failedAtMs = Long.MIN_VALUE
    }

    private companion object { const val PROGRESS_MS = 10_000L }
}

/** Returns once the phone has a working internet connection (at once if it already has one). */
internal suspend fun awaitInternet(context: Context) {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
    callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) trySend(Unit)
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.first()
}
