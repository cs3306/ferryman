package app.freeferry.core

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val backend get() = Phone.backend

data class InstalledApp(val packageName: String, val name: String, val system: Boolean)

object AndroidFerry : Ferry by Phone {
    internal val television get() = Phone.television
    internal fun speeds(interval: Long) = Phone.speeds(interval)
    fun init(context: Context): Job {
        AndroidInstaller.track(context)
        return Phone.init(context)
    }
    fun prepareIntent(context: Context): Intent? = VpnService.prepare(context)
    fun toggle() = Phone.toggle()
    suspend fun apps() = Phone.apps()
    internal suspend fun boot(context: Context, updated: Boolean = false) = Phone.boot(context, updated)
    internal suspend fun attach(service: FerryVpnService, id: Int, foreground: Boolean, restore: Boolean) =
        Phone.attach(service, id, foreground, restore)
    internal fun disconnect(service: FerryVpnService, id: Int) = Phone.disconnect(service, id)
    internal fun detached(service: FerryVpnService, revoked: Boolean) = Phone.detached(service, revoked)
}

private object Phone : DeviceFerry(AndroidCore, SystemClock::elapsedRealtime) {
    private lateinit var app: Context
    private lateinit var store: Store
    var television = false
        private set
    override val parallel get() = if (television) 6 else 16
    private val vpn get() = connection as? VpnConnection
    /** 想连，但「仅代理所选应用」下还一个都没选。选好就自动连上。 */
    private var picking = false

    /** 存着的订阅读完才算好，界面等它完了再画，免得先闪一下「还没有订阅」。 */
    fun init(context: Context): Job {
        val application = context.applicationContext
        return backend.launch {
            initialize(application)
            refreshIfDue()
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun initialize(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        store = Store(app)
        television = app.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
        initialize(store, version ?: "1") {
            app.updatePlatform()?.let { platform ->
                enableUpdates(platform, app.cacheDir.resolve("updates")) { file, update, connect ->
                    AndroidInstaller.install(app, file, update, connect)
                }
            }
        }
        observeSystemEvents(app, screen = { on ->
            vpn?.screen(on)
            if (on) refreshIfDue()
        }, available = {
            if (connection == null) refreshIfDue(online = true)
        }, resumed = { refreshIfDue() })
    }

    override fun setApps(mode: AppMode, packages: Set<String>) {
        val copy = packages.toSet()
        submit {
            val next = settings.value.withApps(mode, copy - app.packageName) {
                runCatching { app.packageManager.getPackageUid(it, 0) }.isSuccess
            }
            if (next == settings.value) return@submit
            save(next)
            if (next.noApps) {
                if (connection != null) {
                    finish(FerryState.Closed)
                    picking = true
                }
            } else if (picking) start() else connection?.restart()
        }
    }

    @Suppress("DEPRECATION")
    suspend fun apps(): List<InstalledApp> = withContext(worker) {
        if (!::app.isInitialized) return@withContext emptyList()
        val pm = app.packageManager
        withContext(Dispatchers.IO) {
            listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER).flatMap {
                runCatching { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(it), 0) }.getOrDefault(emptyList())
            }.mapNotNull { it.activityInfo }.filter { it.exported && it.enabled && it.packageName != app.packageName }
                .distinctBy { it.packageName }.map {
                    val info = it.applicationInfo
                    val name = runCatching { info.loadLabel(pm).toString() }.getOrDefault(it.packageName)
                    val system = info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                    InstalledApp(it.packageName, name, system)
                }.sortedBy { it.name.lowercase() }
        }
    }

    override fun online() = runCatching {
        app.getSystemService(ConnectivityManager::class.java)?.activeNetwork
    }.getOrNull() != null

    suspend fun boot(context: Context, updated: Boolean) {
        if (!updated && !Store(context).settings().openOnBoot) return
        if (!runCatching { AndroidFerry.prepareIntent(context) == null }.getOrDefault(false)) return
        initialize(context)
        if (updated || settings.value.openOnBoot) start()
    }

    override fun newConnection() = VpnConnection(this, app)

    override fun permission(restoring: Boolean): Problem? {
        if (settings.value.noApps) return Problem.NoApps
        if (runCatching { AndroidFerry.prepareIntent(app) == null }.getOrDefault(false)) return null
        return if (restoring) Problem.Revoked else Problem.NoPermission
    }

    override fun want(on: Boolean) {
        store.want(on)
        if (on) picking = false
    }

    override fun finished(result: FerryState) {
        picking = result == FerryState.Broken(Problem.NoApps)
    }

    suspend fun attach(service: FerryVpnService, id: Int, foreground: Boolean, restore: Boolean) {
        initialize(service)
        if (restore && connection == null) {
            if (foreground && store.wanted()) start(restoring = true) else store.want(false)
        }
        val request = vpn
        if (request == null || !foreground) {
            if (request != null) finish(FerryState.Broken(Problem.Failed))
            service.stopSelfResult(id)
        } else request.attach(service, id)
    }

    internal fun disconnect(service: FerryVpnService, id: Int) {
        if (::app.isInitialized) finish(FerryState.Closed) else Store(service).want(false)
        service.stopSelfResult(id)
    }

    internal fun detached(service: FerryVpnService, revoked: Boolean) {
        if (vpn?.service === service) finish(FerryState.Broken(if (revoked) Problem.Revoked else Problem.Failed))
    }
}
