package app.freeferry.core

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.launch

internal fun observeSystemEvents(app: Context, screen: (Boolean) -> Unit, available: () -> Unit, resumed: () -> Unit) {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            backend.launch { screen(intent.action == Intent.ACTION_SCREEN_ON) }
        }
    }
    val filter = IntentFilter(Intent.ACTION_SCREEN_ON)
    if (!AndroidFerry.television) filter.addAction(Intent.ACTION_SCREEN_OFF)
    runCatching {
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(receiver, filter)
    }
    runCatching {
        app.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    backend.launch { available() }
                }
            }
        )
    }
    (app as? Application)?.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) { backend.launch { resumed() } }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    })
}

internal class NetworkMonitor(context: Context, changed: (Network?) -> Unit) : ConnectivityManager.NetworkCallback() {
    private val manager = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
    private val upstream = Upstream(changed)
    private var watching = false

    fun start() {
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .build()
        manager.requestNetwork(request, this)
        watching = true
    }

    override fun onAvailable(network: Network) {
        backend.launch { if (watching) upstream.available(network) }
    }

    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
        backend.launch {
            if (!watching) return@launch
            val suspended = Build.VERSION.SDK_INT >= 28 && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
            upstream.capabilities(network, caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                suspended || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL))
        }
    }

    override fun onLost(network: Network) {
        backend.launch { if (watching) upstream.lost(network) }
    }

    fun stop() {
        watching = false
        runCatching { manager.unregisterNetworkCallback(this) }
    }
}
