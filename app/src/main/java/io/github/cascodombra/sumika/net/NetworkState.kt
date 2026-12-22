package io.github.cascodombra.sumika.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** What the device's default network costs, as Android sees it. */
enum class NetworkCost { NONE, METERED, UNMETERED }

/** Cost of a network from its capabilities (null = no network). */
internal fun networkCost(caps: NetworkCapabilities?): NetworkCost = when {
    caps == null -> NetworkCost.NONE
    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> NetworkCost.UNMETERED
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED) -> NetworkCost.UNMETERED
    else -> NetworkCost.METERED
}

/** Cost of the default network right now (one read, no listener). */
fun currentNetworkCost(context: Context): NetworkCost {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return NetworkCost.NONE
    val network = cm.activeNetwork ?: return NetworkCost.NONE
    return networkCost(cm.getNetworkCapabilities(network))
}

/** Whether the phone has an internet connection that Android found to be working. */
fun hasInternet(context: Context): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
    val caps = cm.activeNetwork?.let(cm::getNetworkCapabilities) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

/** Cost of the default network, kept up to date while the caller is on screen. */
@Composable
fun rememberNetworkCost(): NetworkCost {
    val context = LocalContext.current.applicationContext
    var cost by remember { mutableStateOf(currentNetworkCost(context)) }
    DisposableEffect(context) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                cost = networkCost(caps)
            }

            override fun onLost(network: Network) {
                cost = currentNetworkCost(context)
            }
        }
        val registered = cm != null && runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
        cost = currentNetworkCost(context)
        onDispose { if (registered) runCatching { cm?.unregisterNetworkCallback(callback) } }
    }
    return cost
}
