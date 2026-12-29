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
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.cascodombra.sumika.BuildConfig
import io.github.cascodombra.sumika.MainActivity
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.anime.Patience
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible

/** Finds televisions and opens players on them. Nothing here exists until the TV button is used. */
internal object TvLink {
    /** The Wi-Fi or cable network of the house, even while a VPN is on; null when there is none. */
    fun homeNetwork(context: Context): HomeNetwork? = homeNetwork(context, emptySet(), null)

    /** Android goes on listing for a moment the networks it has just [lost]. */
    private fun homeNetwork(context: Context, lost: Set<Network>, inUse: Network?): AndroidHomeNetwork? {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION") // The replacement only tells about networks one after the other.
        val found = (manager.allNetworks.toList() - lost).mapNotNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            val real = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            // The emulator lets connections in only through its pretend mobile network.
            val home = real || testTarget(context) != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            if (!home || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return@mapNotNull null
            val address = manager.getLinkProperties(network)?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            address?.let { AndroidHomeNetwork(network, it, manager) to real }
        }
        return chooseHome(found) { it.network == inUse }
    }

    suspend fun search(context: Context, network: HomeNetwork, found: (TvDevice) -> Unit) = runInterruptible(Dispatchers.IO) {
        val finder = testTarget(context)?.let { TvFinder(network, it) } ?: TvFinder(network)
        finder.search(found = found)
    }

    /** Null when this phone is no longer on the network. */
    fun connect(context: Context, device: TvDevice): TvPlayer? {
        val app = context.applicationContext
        val network = homeNetwork(app) ?: return null
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val server = try {
            TvServer(network.address, device.address, internet = {
                manager?.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            }, log = { Log.i("TvServer", it) }, now = android.os.SystemClock::elapsedRealtime)
        } catch (e: IOException) { Log.w("TvLink", "No server: $e"); return null }
        return TvPlayer(TvRemote(device, network), server) { HomeWatch(app, network, it) }
    }

    /** Between two episodes the network may be away for a moment: that is no reason to leave the television. */
    suspend fun connectWhenHome(context: Context, device: TvDevice): TvPlayer? {
        val patience = Patience(Patience.HOME_MS)
        while (true) {
            connect(context, device)?.let { return it }
            delay(patience.nextDelayMs() ?: return null)
        }
    }

    /** Android gives the same Wi-Fi a new handle when it comes back. */
    private class HomeWatch(private val context: Context, initial: HomeNetwork, private val onChange: (HomeNetwork?) -> Unit) : AutoCloseable {
        private val manager = context.getSystemService(ConnectivityManager::class.java)
        private var closed = false
        private var last: HomeNetwork? = initial
        private var inUse = (initial as? AndroidHomeNetwork)?.network
        private val lost = HashSet<Network>()
        private val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { lost -= network; check() }
            override fun onLost(network: Network) { lost += network; check() }
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = check()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = check()
        }

        init {
            val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            if (testTarget(context) != null) request.addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            runCatching { manager?.registerNetworkCallback(request.build(), callback, Handler(Looper.getMainLooper())) }
                .onFailure { Log.w("TvLink", "Not watching: $it") }
            check()
        }

        private fun check() {
            if (closed) return
            val next = homeNetwork(context, lost, inUse)
            if (next == last) return
            last = next
            if (next != null) inUse = next.network
            onChange(next)
        }

        override fun close() {
            closed = true
            try { manager?.unregisterNetworkCallback(callback) } catch (_: IllegalArgumentException) { }
        }
    }

    /** The emulator cannot reach the real network with multicast: debug builds may be pointed at a pretend television. */
    private fun testTarget(context: Context): InetSocketAddress? {
        if (!BuildConfig.DEBUG) return null
        val text = android.provider.Settings.Global.getString(context.contentResolver, "sumika_test_tv") ?: return null
        return text.split(':').takeIf { it.size == 2 }?.let { InetSocketAddress(it[0], it[1].toInt()) }
    }

    private data class AndroidHomeNetwork(val network: Network, override val address: InetAddress, private val manager: ConnectivityManager) : HomeNetwork {
        // A VPN may refuse this: the ordinary way is tried, which works when it leaves the home network alone.
        private var told = false

        private fun orUnbound(bind: () -> Unit) = bindOr({ manager.getNetworkCapabilities(network) != null }, bind) { e ->
            // Every question to the television would say it again.
            if (!told) Log.w("TvLink", "Not bound: $e")
            told = true
        }

        override fun bind(socket: Socket) = orUnbound { network.bindSocket(socket) }
        override fun bind(socket: DatagramSocket) = orUnbound { network.bindSocket(socket) }
    }
}

/** Of the networks [found], each with whether it is Wi-Fi or cable: the one in use, if it is still good. */
internal fun <T> chooseHome(found: List<Pair<T, Boolean>>, inUse: (T) -> Boolean): T? {
    val best = found.filter { it.second }.ifEmpty { found }.map { it.first }
    return best.firstOrNull(inUse) ?: best.firstOrNull()
}

/** [refused] lets the socket go the ordinary way. With the network itself gone, that would lead out of the house. */
internal fun bindOr(there: () -> Boolean, bind: () -> Unit, refused: (IOException) -> Unit) = try { bind() } catch (e: IOException) {
    if (!there()) throw e
    refused(e)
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
        if (intent?.action == STOP) {
            onStop?.invoke()
            if (!foreground) stopSelf()
            return START_NOT_STICKY
        }
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION, card ?: plain(this, intent?.getStringExtra(NAME).orEmpty()), type)
            foreground = true
        } catch (e: RuntimeException) {
            Log.w("TvService", "Not in the foreground: $e")
            if (!foreground) stopSelf()
            return START_NOT_STICKY
        }
        if (!wanted) {
            foreground = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (wake == null) {
            running = this
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sumika:tv").apply { setReferenceCounted(false) }
            renew()
            @Suppress("DEPRECATION") // The newer kind only works with the screen on.
            wifi = applicationContext.getSystemService(WifiManager::class.java)?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "sumika:tv")?.apply { setReferenceCounted(false); acquire() }
        }
        return START_NOT_STICKY
    }

    private fun renew() { wake?.acquire(MAX_AWAKE_MS) }

    /** The app was swiped away: what is on the television goes on, TvKeeper has it. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!wanted) stopSelf()
    }

    override fun onDestroy() {
        foreground = false
        running = null
        wake?.takeIf { it.isHeld }?.release()
        wifi?.release()
    }

    companion object {
        const val NOTIFICATION = 1004
        const val CHANNEL = "playing"
        private const val NAME = "name"
        private const val STOP = "stop"
        private const val OVER = 1006
        private const val MAX_AWAKE_MS = 6 * 3600 * 1000L

        /** The media controls to show instead of the plain notification. */
        @Volatile internal var card: Notification? = null
        private var running: TvService? = null
        internal fun stayAwake() { running?.renew() }

        private var wanted = false
        private var foreground = false

        /** Stop was pressed outside the app. */
        internal var onStop: (() -> Unit)? = null

        internal fun stopIntent(context: Context): PendingIntent =
            PendingIntent.getService(context, 0, Intent(context, TvService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)

        /** Says in one line why the television stopped, when nobody asked for it. */
        internal fun tell(context: Context, text: String) {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
            channel(context)
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(text)
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java).notify(OVER, notification)
        }

        internal fun untell(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(OVER)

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
            .setContentIntent(openApp(context))
            .addAction(R.drawable.ic_stop, context.getString(R.string.player_tv_stop), stopIntent(context))
            .setSilent(true).setOngoing(true)
            .build()

        internal fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
