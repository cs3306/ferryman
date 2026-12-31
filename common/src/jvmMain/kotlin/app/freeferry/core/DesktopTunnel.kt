package app.freeferry.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal class DesktopConnection(private val desktop: Desktop) : Connection(desktop) {
    override val attached get() = desktop.tunnel != null
    override val online get() = attached && desktop.up

    override fun begin(restoring: Boolean) = restart()

    override fun establish(settings: Settings, stopped: () -> Unit) =
        checkNotNull(desktop.tunnel).Attempt(this, settings, stopped)

    override fun offline() = closeTunnel()

    override fun closeTunnel() {
        desktop.tunnel?.close()
    }
}

// 换节点和重试时保留系统代理或网卡，只有最终断开才发 stop。
internal class DesktopTunnel(private val desktop: Desktop, private val client: CoreClient) {
    private val commands = Mutex()
    private var started = false
    private var release: CompletableDeferred<Unit>? = null
    private var managed: Int? = null
    private var verifiedPort: Int? = null
    private var cleanup: Job? = null
    private var lastStopped = 0L
    private var active: Attempt? = null

    fun stopped(run: Long) {
        lastStopped = run
        active?.stopped(run)
    }

    private suspend fun system(on: Boolean, port: Int): Boolean {
        // 请求已发出时即使取消等待，内核仍可能完成设置。
        if (on) managed = port
        val ok = try {
            client.call("system", JSONObject().put("on", on).put("port", port), 5_000) == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: CoreError) {
            false
        }
        if (ok && !on) managed = null
        return ok
    }

    suspend fun applyProxy() = commands.withLock {
        val settings = desktop.settings.value
        if (settings.tunnel) return@withLock
        val on = settings.systemProxy
        val port = if (on) verifiedPort else managed
        val ok = port == null || system(on, port)
        if (desktop.tunnel === this && verifiedPort != null) {
            desktop.warning.value = if (ok) null else Problem.NoSystemProxy
        }
    }

    // restart 只排队，卸载要等普通 start 或 stop 交还网卡。
    suspend fun awaitRelease() {
        release?.await()
    }

    fun released() {
        release?.complete(Unit)
        release = null
    }

    fun close() {
        cleanup = desktop.backend.launch(start = CoroutineStart.UNDISPATCHED) {
            commands.withLock {
                managed?.let { system(false, it) }
                if (started) {
                    runCatching { client.call("stop", timeout = 2_000) }
                    started = false
                    released()
                }
            }
        }
    }

    suspend fun drain() {
        cleanup?.join()
    }

    inner class Attempt(
        private val connection: DesktopConnection,
        private val settings: Settings,
        private val notifyStopped: () -> Unit,
    ) : Link {
        private var run = 0L
        private var port = 0

        override suspend fun start(proxy: String) = commands.withLock {
            val args = JSONObject().put("proxy", proxy).put("port", 7899)
                .put("bypassChina", settings.bypassChina).put("tun", settings.tunnel)
            if (settings.tunnel) {
                managed?.let { system(false, it) }
                if (release == null) release = CompletableDeferred()
            }
            started = true
            val result = try {
                client.call("start", args, 15_000) as JSONObject
            } catch (error: CoreError) {
                if (error.message != "tun") throw error
                desktop.fail(connection, Problem.NoTunnel)
                // 不让连接层把网卡错误算到节点上。
                throw CancellationException()
            }
            if (!settings.tunnel) released()
            port = result.getInt("port")
            run = result.getLong("run")
            check(port in 1..65535 && run > 0 && run != lastStopped)
            active = this
        }

        fun stopped(number: Long) {
            if (number == run) notifyStopped()
        }

        override suspend fun delay(url: String) =
            (client.call("delay", JSONObject().put("url", url).put("timeout", TIMEOUT), TIMEOUT + 2_000L) as Number).toInt()

        override suspend fun running() = client.call("running", timeout = 3_000) == true

        override suspend fun get(url: String, max: Int) =
            client.call("get", JSONObject().put("url", url).put("max", max)) as String

        override suspend fun traffic() = (client.call("traffic", timeout = 2_000) as JSONObject).traffic()

        override suspend fun verified() {
            verifiedPort = port
            applyProxy()
            currentCoroutineContext().ensureActive()
            desktop.listening.value = port
        }

        override fun retire() {
            active = null
            verifiedPort = null
            desktop.listening.value = null
            desktop.warning.value = null
        }
    }
}
