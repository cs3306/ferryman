package app.freeferry.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import app.freeferry.common.R
import java.net.InetAddress
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal const val MTU = 1500
private const val DISCONNECT = "app.freeferry.DISCONNECT"
private const val CHANNEL = "ferry_vpn"
private const val ID = 1

internal fun Context.appIntent(): Intent? =
    (packageManager.getLaunchIntentForPackage(packageName) ?: packageManager.getLeanbackLaunchIntentForPackage(packageName))
        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

internal fun Context.contentIntent(): PendingIntent? = appIntent()?.let {
    PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
}

internal fun Context.title(state: FerryState): String = when (state) {
    FerryState.Closed -> getString(R.string.ferry_closed)
    FerryState.Opening -> getString(R.string.ferry_opening)
    is FerryState.Open -> getString(R.string.ferry_open)
    is FerryState.Retrying -> getString(R.string.ferry_retry, state.attempt)
    is FerryState.Broken -> getString(R.string.ferry_broken)
}

private fun installed(action: () -> Unit): Boolean = try {
    action()
    true
} catch (_: PackageManager.NameNotFoundException) {
    false
}

class FerryVpnService : VpnService() {
    private var updates: Job? = null
    private var destroyed = false
    private val content by lazy { contentIntent() }
    private val disconnect by lazy {
        val intent = Intent(this, FerryVpnService::class.java).setAction(DISCONNECT)
        val pending = PendingIntent.getService(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ferry_stat),
            getString(R.string.ferry_disconnect), pending).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == DISCONNECT) {
            backend.launch { AndroidFerry.disconnect(this@FerryVpnService, startId) }
            return START_NOT_STICKY
        }
        // 前台服务有启动时限，先发通知再读密钥和加载内核。
        val foreground = runCatching {
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.ferry_channel), NotificationManager.IMPORTANCE_LOW)
            )
            val notification = notification(AndroidFerry.state.value)
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID, notification)
        }.isSuccess
        backend.launch { AndroidFerry.attach(this@FerryVpnService, startId, foreground, intent == null) }
        return if (foreground) START_STICKY else START_NOT_STICKY
    }

    internal fun establishTunnel(settings: Settings, network: Network): ParcelFileDescriptor? {
        val builder = Builder().setSession(getString(R.string.ferry_name)).setMtu(MTU)
            .addAddress("192.0.2.2", 30).addAddress("2001:db8::2", 126).addDnsServer("1.1.1.1")
            .setUnderlyingNetworks(arrayOf(network))
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
        for (route in publicRoutes) builder.addRoute(InetAddress.getByAddress(route.address), route.length)
        val applied = settings.applyApps(packageName,
            allow = { installed { builder.addAllowedApplication(it) } },
            exclude = { installed { builder.addDisallowedApplication(it) } },
        )
        if (!applied) return null
        return builder.establish() ?: throw SecurityException()
    }

    internal fun show(state: FerryState) {
        if (state is FerryState.Open && !AndroidFerry.television) {
            screen(getSystemService(PowerManager::class.java)?.isInteractive == true)
        } else {
            stopUpdates()
            post(state)
        }
    }

    internal fun screen(on: Boolean) {
        if (AndroidFerry.television || AndroidFerry.state.value !is FerryState.Open) return
        if (!on) {
            stopUpdates()
            post(AndroidFerry.state.value)
            return
        }
        if (updates != null) return
        post(AndroidFerry.state.value, Speed(0, 0))
        updates = backend.launch {
            AndroidFerry.speeds(3_000).collect { speed ->
                val open = AndroidFerry.state.value as? FerryState.Open ?: return@collect
                post(open, speed)
            }
        }
    }

    internal fun stopUpdates() {
        updates?.cancel()
        updates = null
    }

    @Synchronized
    private fun post(state: FerryState, speed: Speed? = null) {
        // 销毁后的迟到更新会留下无法断开的普通通知。
        if (destroyed) return
        runCatching { getSystemService(NotificationManager::class.java)?.notify(ID, notification(state, speed)) }
    }

    private fun notification(state: FerryState, speed: Speed? = null): Notification {
        val id = AndroidFerry.current.value
        val node = AndroidFerry.nodes.value.firstOrNull { it.id == id }?.name.orEmpty()
        val line = if (speed == null) node else getString(R.string.ferry_speed, node, speed.down / 1e6, speed.up / 1e6)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ferry_stat)
            .setContentTitle(title(state))
            .setContentText(line)
            .setContentIntent(content)
            .addAction(disconnect)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    override fun onRevoke() {
        backend.launch { AndroidFerry.detached(this@FerryVpnService, revoked = true) }
    }

    override fun onDestroy() {
        synchronized(this) { destroyed = true }
        backend.launch {
            stopUpdates()
            AndroidFerry.detached(this@FerryVpnService, revoked = false)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        backend.launch {
            try {
                AndroidFerry.boot(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}
