package app.freeferry.core

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build.VERSION.SDK_INT
import android.system.ErrnoException
import android.system.OsConstants
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import app.freeferry.core.Update.Reason
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val stores = setOf(
    "com.android.vending", "org.fdroid.fdroid", "org.fdroid.basic", "com.looker.droidify",
    "com.machiav3lli.fdroid", "com.amazon.venezia",
)

@Suppress("DEPRECATION")
internal fun Context.updatePlatform(): String? {
    if (Build.releases.isBlank()) return null
    val pm = packageManager
    return runCatching {
        val source = if (SDK_INT >= 30) pm.getInstallSourceInfo(packageName).installingPackageName
            else pm.getInstallerPackageName(packageName)
        // 同一包名可以装在不同设备上，跟着实际安装的包选文件。
        if (source in stores) null
        else if (pm.getLeanbackLaunchIntentForPackage(packageName) != null) "tv" else "phone"
    }.getOrNull()
}

private const val RESULT = "app.freeferry.INSTALL_RESULT"
private const val APK = "base.apk"

internal object AndroidInstaller {
    private var activity = WeakReference<ComponentActivity>(null)
    private var pending: CompletableDeferred<Reason?>? = null

    fun track(context: Context) {
        if (context is ComponentActivity) activity = WeakReference(context)
    }

    /** 确认界面被划掉时系统不给回音。自己的界面在最前面待了好一会儿还没结果，就是没答应。 */
    private suspend fun ignored(): Boolean {
        var before = false
        while (true) {
            delay(45_000)
            val front = withContext(Dispatchers.Main) { activity.get()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true }
            if (front && before) return true
            before = front
        }
    }

    private fun record(app: Context) = app.getSharedPreferences("update-install", Context.MODE_PRIVATE)

    @Suppress("DEPRECATION")
    suspend fun install(app: Context, file: File, update: UpdateFile, connect: Boolean): Reason? {
        val pm = app.packageManager
        val installer = pm.packageInstaller
        var id = -1
        try {
            val archive = withContext(Dispatchers.IO) { pm.getPackageArchiveInfo(file.absolutePath, 0) }
            if (archive == null || archive.packageName != app.packageName || archive.versionName != update.release.version) {
                return Reason.Untrusted
            }
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(app.packageName)
                setSize(update.release.bytes)
                if (SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val result = CompletableDeferred<Reason?>()
            id = installer.createSession(params)
            installer.openSession(id).use { session ->
                val hash = withContext(Dispatchers.IO) {
                    session.openWrite(APK, 0, update.release.bytes).use { output ->
                        val bytes = Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).use { it.copyTo(output, 64 * 1024) }
                        if (bytes != update.release.bytes) return@withContext null
                        session.fsync(output)
                    }
                    session.openRead(APK).use { it.sha256() }
                }
                if (hash != update.sha256) return Reason.Untrusted
                val intent = Intent(app, InstallReceiver::class.java).setAction(RESULT)
                // 系统要回填状态和确认 Intent，接收器只允许显式投递。
                val flags = if (SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val receiver = PendingIntent.getBroadcast(app, id, intent, PendingIntent.FLAG_CANCEL_CURRENT or flags)
                check(record(app).edit().putInt("id", id).putBoolean("connect", connect)
                    .putString("version", update.release.version).commit())
                pending = result
                session.commit(receiver.intentSender)
            }
            return coroutineScope {
                val watch = launch { if (ignored()) result.complete(Reason.Declined) }
                try { result.await() } finally { watch.cancel() }
            }
        } catch (_: SecurityException) {
            return Reason.Declined
        } catch (e: IOException) {
            val full = generateSequence<Throwable>(e) { it.cause }.any { it is ErrnoException && it.errno == OsConstants.ENOSPC }
            return if (full) Reason.NoSpace else Reason.Failed
        } finally {
            pending = null
            if (id >= 0) discard(app, id)
        }
    }

    private fun discard(app: Context, id: Int) {
        val prefs = record(app)
        if (prefs.getInt("id", -1) == id) prefs.edit().clear().commit()
        runCatching { app.packageManager.packageInstaller.abandonSession(id) }
    }

    @Suppress("DEPRECATION")
    suspend fun receive(app: Context, intent: Intent) {
        val prefs = record(app)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val connect = prefs.getBoolean("connect", false) && prefs.getString("version", null) == Build.version
            if (prefs.edit().clear().commit() && connect) AndroidFerry.boot(app, updated = true)
            return
        }
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (id < 0 || id != prefs.getInt("id", -1)) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_SUCCESS) return
        val result = pending ?: return discard(app, id)
        val reason = when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                val shown = withContext(Dispatchers.Main) {
                    val host = activity.get()
                    if (host == null || !host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) null
                    else confirm != null && runCatching { host.startActivity(confirm) }.isSuccess
                }
                if (shown == true) return
                if (shown == null) null else Reason.Declined
            }
            PackageInstaller.STATUS_FAILURE_ABORTED, PackageInstaller.STATUS_FAILURE_BLOCKED -> Reason.Declined
            PackageInstaller.STATUS_FAILURE_STORAGE -> Reason.NoSpace
            PackageInstaller.STATUS_FAILURE_INVALID, PackageInstaller.STATUS_FAILURE_CONFLICT -> Reason.Untrusted
            else -> Reason.Failed
        }
        result.complete(reason)
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != RESULT && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val token = goAsync()
        backend.launch {
            try {
                AndroidInstaller.receive(context.applicationContext, intent)
            } finally {
                token.finish()
            }
        }
    }
}
