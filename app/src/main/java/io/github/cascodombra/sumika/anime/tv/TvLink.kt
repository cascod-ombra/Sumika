package io.github.cascodombra.sumika.anime.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.cascodombra.sumika.BuildConfig
import io.github.cascodombra.sumika.MainActivity
import io.github.cascodombra.sumika.R
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** Finds televisions and opens players on them. Nothing here exists until the TV button is used. */
internal object TvLink {
    /** The Wi-Fi or cable network of the house, even while a VPN is on; null when there is none. */
    fun homeNetwork(context: Context): HomeNetwork? {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION") // The replacement only tells about networks one after the other.
        return manager.allNetworks.firstNotNullOfOrNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@firstNotNullOfOrNull null
            val home = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                // The emulator lets connections in only through its pretend mobile network.
                testTarget(context) != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            if (!home || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return@firstNotNullOfOrNull null
            val address = manager.getLinkProperties(network)?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            address?.let { AndroidHomeNetwork(network, it) }
        }
    }

    suspend fun search(context: Context, network: HomeNetwork, found: (TvDevice) -> Unit) = runInterruptible(Dispatchers.IO) {
        val finder = testTarget(context)?.let { TvFinder(network, it) } ?: TvFinder(network)
        finder.search(found = found)
    }

    /** Null when this phone is no longer on the network. */
    fun connect(context: Context, device: TvDevice, onNoSeek: () -> Unit, onEnd: (TvEnd) -> Unit): TvPlayer? {
        val network = homeNetwork(context) ?: return null
        val server = try { TvServer(network.address, device.address) } catch (e: IOException) { Log.w("TvLink", "No server: $e"); return null }
        return TvPlayer(TvRemote(device, network), server, onNoSeek, onEnd)
    }

    /** The emulator cannot reach the real network with multicast: debug builds may be pointed at a pretend television. */
    private fun testTarget(context: Context): InetSocketAddress? {
        if (!BuildConfig.DEBUG) return null
        val text = android.provider.Settings.Global.getString(context.contentResolver, "sumika_test_tv") ?: return null
        return text.split(':').takeIf { it.size == 2 }?.let { InetSocketAddress(it[0], it[1].toInt()) }
    }

    private class AndroidHomeNetwork(private val network: Network, override val address: InetAddress) : HomeNetwork {
        // A VPN may refuse this: the ordinary way is tried, which works when it leaves the home network alone.
        private var told = false

        private fun unbound(why: Throwable) {
            // Every question to the television would say it again.
            if (!told) Log.w("TvLink", "Not bound: $why")
            told = true
        }

        override fun bind(socket: Socket) { runCatching { network.bindSocket(socket) }.onFailure(::unbound) }
        override fun bind(socket: DatagramSocket) { runCatching { network.bindSocket(socket) }.onFailure(::unbound) }
    }
}

/**
 * Keeps the phone awake and connected while a television takes the video from it, with the screen off or the app in the
 * background. The notification is the player's media controls when there are any (see NowPlaying).
 */
class TvService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIFICATION, card ?: plain(this, intent?.getStringExtra(NAME).orEmpty()), type)
        foreground = true
        if (!wanted) {
            foreground = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (wake == null) {
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sumika:tv").apply { setReferenceCounted(false); acquire(MAX_AWAKE_MS) }
            @Suppress("DEPRECATION") // The newer kind only works with the screen on.
            wifi = applicationContext.getSystemService(WifiManager::class.java)?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "sumika:tv")?.apply { setReferenceCounted(false); acquire() }
        }
        return START_NOT_STICKY
    }

    /** The app was swiped away: the video cannot go on without it. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        onRemoved?.invoke()
        foreground = false
        stopSelf()
    }

    override fun onDestroy() {
        foreground = false
        wake?.release()
        wifi?.release()
    }

    companion object {
        const val NOTIFICATION = 1004
        const val CHANNEL = "playing"
        private const val NAME = "name"
        private const val MAX_AWAKE_MS = 6 * 3600 * 1000L

        /** The media controls to show instead of the plain notification. */
        @Volatile internal var card: Notification? = null
        private var wanted = false
        private var foreground = false
        internal var onRemoved: (() -> Unit)? = null

        /** Call with the app on screen: Android allows it only then. */
        internal fun start(context: Context, television: String) {
            channel(context)
            wanted = true
            runCatching { ContextCompat.startForegroundService(context, Intent(context, TvService::class.java).putExtra(NAME, television)) }
                .onFailure { Log.w("TvService", "Not started: $it") }
        }

        internal fun stop(context: Context) {
            wanted = false
            // Stopped before it had the time to show its notification, Android would close the app: then it stops itself.
            if (foreground) {
                foreground = false
                context.stopService(Intent(context, TvService::class.java))
            }
        }

        internal fun channel(context: Context) = context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.notify_channel_playing), NotificationManager.IMPORTANCE_LOW),
        )

        private fun plain(context: Context, television: String): Notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(context.getString(R.string.player_tv_on, television))
            .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE))
            .setSilent(true).setOngoing(true)
            .build()
    }
}
