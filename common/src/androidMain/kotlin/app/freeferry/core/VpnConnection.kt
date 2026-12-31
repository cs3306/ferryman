package app.freeferry.core

import android.content.Context
import android.content.Intent
import android.net.Network
import android.os.ParcelFileDescriptor
import app.freeferry.kernel.Events
import app.freeferry.kernel.Kernel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class VpnConnection(ferry: DeviceFerry, private val app: Context) : Connection(ferry) {
    var service: FerryVpnService? = null
        private set
    private var startId = 0
    private var monitor: NetworkMonitor? = null
    private var network: Network? = null
    private var tun: ParcelFileDescriptor? = null
    override val attached get() = service != null
    override val online get() = network != null

    override fun begin(restoring: Boolean) {
        if (!restoring) checkNotNull(app.startForegroundService(Intent(app, FerryVpnService::class.java)))
    }

    override fun show(state: FerryState) {
        service?.show(state)
    }

    fun attach(owner: FerryVpnService, id: Int) {
        if (service != null && service !== owner) stop()
        startId = id
        if (service === owner) return
        service = owner
        try {
            monitor = NetworkMonitor(owner, ::upstream).also { it.start() }
            if (!waiting) restart()
        } catch (_: Exception) {
            ferry.fail(this, Problem.Failed)
        }
    }

    fun screen(on: Boolean) {
        service?.screen(on)
        if (on) wake()
    }

    private fun upstream(next: Network?) {
        val changed = next != network
        network = next
        networkChanged(changed)
    }

    override fun establish(settings: Settings, stopped: () -> Unit): Link? {
        val owner = checkNotNull(service)
        if (AndroidFerry.prepareIntent(owner) != null) throw SecurityException()
        // 退避期间旧隧道继续接管流量，等新隧道建立后再关闭。
        val next = owner.establishTunnel(settings, checkNotNull(network)) ?: return null
        val previous = tun
        tun = next
        runCatching { previous?.close() }
        val options = """{"tunFd":${next.fd},"mtu":$MTU,"bypassChina":${settings.bypassChina},"proxyPort":0}"""
        return AndroidLink(backend, options, stopped)
    }

    override fun closeTunnel() {
        runCatching { tun?.close() }
        tun = null
    }

    override fun stop() {
        monitor?.stop()
        monitor = null
        network = null
        super.stop()
        service?.stopUpdates()
        service?.stopSelfResult(startId)
        service = null
    }
}

// 回调不能反过来持有 gomobile 的 Session。
private class Callbacks(private val scope: CoroutineScope, private val notifyStopped: () -> Unit) : Events {
    @Volatile var ended = false
        private set

    override fun stopped() {
        ended = true
        scope.launch { notifyStopped() }
    }
}

internal class AndroidLink(scope: CoroutineScope, private val options: String, stopped: () -> Unit) : Link {
    private val events = Callbacks(scope, stopped)
    val session = Kernel.newSession(events)

    override suspend fun start(proxy: String) {
        session.start(proxy, options)
    }

    override suspend fun running() = !events.ended && session.running()
    override suspend fun delay(url: String) = session.delay(url, TIMEOUT)
    override suspend fun get(url: String, max: Int): String = session.get(url, max)
    override suspend fun traffic() = session.traffic()?.let { Traffic(it.down, it.up) } ?: Traffic()
    override fun retire() = session.stop()
}
