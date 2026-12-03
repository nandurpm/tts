package studio.tamil.voice.data

import android.content.Context
import android.net.*
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*

class Network @Inject constructor(@ApplicationContext ctx: Context) {
    private val cm = requireNotNull(ctx.getSystemService(ConnectivityManager::class.java))

    fun connected() =
        cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

    val state =
        callbackFlow {
                val cb =
                    object : ConnectivityManager.NetworkCallback() {
                        override fun onLost(network: android.net.Network) {
                            trySend(connected())
                        }

                        override fun onCapabilitiesChanged(
                            network: android.net.Network,
                            caps: NetworkCapabilities,
                        ) {
                            trySend(connected())
                        }
                    }
                cm.registerDefaultNetworkCallback(cb)
                trySend(connected())
                awaitClose { cm.unregisterNetworkCallback(cb) }
            }
            .distinctUntilChanged()
}
