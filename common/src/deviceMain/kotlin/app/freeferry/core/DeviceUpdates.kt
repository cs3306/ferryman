package app.freeferry.core

import app.freeferry.core.Update.Reason
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

// 安装交给系统后等它结束本进程。返回 null 表示这次不能弹确认框。
internal typealias UpdateInstaller = suspend (File, UpdateFile) -> Reason?

private const val HOUR = 3_600_000L

/** 一天查成一次就够，没查成的一小时后再试。时钟往回拨过也照查。 */
internal fun updateCheckDue(now: Long, checked: Long?, attempted: Long?): Boolean =
    (checked == null || now < checked || now - checked > 24 * HOUR) &&
        (attempted == null || now < attempted || now - attempted >= HOUR)

internal class DeviceUpdates(
    private val backend: CoroutineScope,
    private val network: UpdateNetwork,
    private val store: UpdateStore,
    private val cache: UpdateCache,
    private val platform: String,
    session: () -> Link?,
    private val installer: UpdateInstaller,
    private val releases: String = Build.releases,
    private val current: String = Build.version,
    private val key: String = Build.releaseKey,
    private val now: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : Updates {
    private var prefs = store.updateSettings()
    private val automatic = MutableStateFlow(prefs.auto)
    private val status = MutableStateFlow<Update>(Update.Latest(prefs.checked))
    // 自己测试用的本机发布页，节点那头连不到
    private val session = if (releases.startsWith("http:")) ({ null }) else session
    override val auto = automatic.asStateFlow()
    override val state = status.asStateFlow()
    private var file: UpdateFile? = null
    private var checking: Job? = null
    private var loading: Job? = null
    private var afterConnect: Job? = null

    init {
        prefs.manifest?.let {
            file = runCatching { verifyManifest(it, key, current, platform) }.getOrNull()
            if (file == null) save(prefs.copy(manifest = null))
        }
        cache.retain(file)
        file?.let { status.value = found(it) }
        backend.launch {
            pause(30_000)
            check(manual = false)
        }
        backend.launch {
            while (true) {
                pause(HOUR)
                check(manual = false)
            }
        }
    }

    fun connected(open: Boolean) {
        afterConnect?.cancel()
        afterConnect = if (!open) null else backend.launch {
            pause(10_000)
            check(manual = false)
        }
    }

    private fun save(next: UpdateSettings) {
        prefs = next
        store.save(next)
    }

    private fun found(file: UpdateFile) = Update.Found(file.release, file.release.version != prefs.later)

    override fun later() {
        backend.launch {
            val shown = status.value as? Update.Found ?: return@launch
            save(prefs.copy(later = shown.release.version))
            status.value = shown.copy(remind = false)
        }
    }

    override fun setAuto(on: Boolean) {
        backend.launch {
            save(prefs.copy(auto = on))
            automatic.value = on
            if (!on && status.value != Update.Checking) checking?.cancel()
        }
    }

    override fun check() = check(manual = true)

    private fun check(manual: Boolean) {
        backend.launch {
            // 不让新的清单清理正在使用的安装包。
            while (loading != null) {
                if (!manual) return@launch
                loading?.join()
            }
            // 自动查询途中手动点了检查，直接显示这一次的结果。
            if (manual) status.value = Update.Checking
            if (checking?.isActive == true) return@launch
            if (!manual && (!prefs.auto || !updateCheckDue(now(), prefs.checked, prefs.attempted))) return@launch
            val owner = coroutineContext.job
            checking = owner
            try {
                if (!manual) save(prefs.copy(attempted = now()))
                val url = releaseBase(releases) + "/latest/download/update.json"
                val raw = network.fetch(url, "FreeFerry", session()).body
                ensureActive()
                val next = try {
                    verifyManifest(raw, key, current, platform)
                } catch (_: Exception) {
                    throw UpdateFailure(Reason.Untrusted)
                }
                if (file?.release?.version != next?.release?.version || file?.sha256 != next?.sha256) {
                    cache.retain(null)
                } else cache.retain(next)
                file = next
                save(prefs.copy(checked = now(), manifest = if (next != null) raw else null))
                status.value = next?.let(::found) ?: Update.Latest(prefs.checked)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (error !is Exception && error !is LinkageError) throw error
                ensureActive()
                if (status.value == Update.Checking) {
                    val reason = when {
                        error is UpdateFailure -> error.reason
                        error.message == "too-large" -> Reason.Untrusted
                        else -> Reason.Unreachable
                    }
                    status.value = Update.Failed(null, reason)
                }
            } finally {
                if (checking === owner) checking = null
            }
        }
    }

    override fun install() {
        backend.launch {
            val item = file ?: return@launch
            val shown = status.value
            if (shown !is Update.Found && (shown !is Update.Failed || shown.release == null)) return@launch
            checking?.cancel()
            val owner = coroutineContext.job
            loading = owner
            val release = item.release
            // 已经在装了，取消之后就不用再提醒一遍
            if (prefs.later != release.version) save(prefs.copy(later = release.version))
            status.value = Update.Loading(release, 0f)
            try {
                val url = releaseBase(releases) + "/download/v${release.version}/${item.name}"
                val packageFile = cache.download(item, url, network, session, pause) { bytes ->
                    if (loading === owner && status.value is Update.Loading) {
                        status.value = Update.Loading(release, bytes.coerceIn(0, release.bytes).toFloat() / release.bytes)
                    }
                }
                ensureActive()
                status.value = Update.Installing(release)
                val reason = installer(packageFile, item)
                if (reason == Reason.Untrusted) packageFile.delete()
                status.value = reason?.let { Update.Failed(release, it) } ?: found(item)
            } catch (cancelled: CancellationException) {
                status.value = found(item)
                throw cancelled
            } catch (error: Throwable) {
                if (error !is Exception && error !is LinkageError) throw error
                status.value = Update.Failed(release, (error as? UpdateFailure)?.reason ?: Reason.Failed)
            } finally {
                loading = null
            }
        }
    }

    override fun cancel() {
        backend.launch { if (status.value is Update.Loading) loading?.cancel() }
    }
}
