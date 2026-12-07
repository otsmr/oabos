package de.oabos.app

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.work.Constraints
import androidx.work.NetworkType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal fun downloadConstraints(): Constraints = Constraints.Builder().apply {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val wifi = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        setRequiredNetworkRequest(wifi, NetworkType.CONNECTED)
    } else {
        setRequiredNetworkType(NetworkType.CONNECTED)
    }
}.build()

internal fun ConnectivityManager.activeWifi(): Network? = activeNetwork?.takeIf { network ->
    getNetworkCapabilities(network)?.let {
        it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } == true
}

internal fun ConnectivityManager.wifiChanges() = callbackFlow {
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            trySend(activeWifi())
        }
        override fun onLost(network: Network) {
            trySend(activeWifi())
        }
    }
    registerDefaultNetworkCallback(callback)
    trySend(activeWifi())
    awaitClose { unregisterNetworkCallback(callback) }
}.distinctUntilChanged()

internal class WifiUnavailable : CancellationException()

internal suspend fun <T> ConnectivityManager.onWifi(transfer: suspend (Network) -> T): T = coroutineScope {
    val wifi = activeWifi() ?: throw WifiUnavailable()
    val attempt = async(start = CoroutineStart.LAZY) { transfer(wifi) }
    val monitor = launch(start = CoroutineStart.UNDISPATCHED) {
        wifiChanges().first { it != wifi }
        attempt.cancel(WifiUnavailable())
    }
    try {
        attempt.await()
    } finally {
        monitor.cancel()
    }
}
