package app.freeferry.core

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

private val desktop = Desktop()

object DesktopFerry : Ferry by desktop {
    override val desk: Desk get() = desktop
    val kernelVersion get() = desktop.kernelVersion
    @Volatile var windowOpen: () -> Boolean = { true }
    @Volatile var leave: () -> Unit = {}

    fun init(core: File, home: File, version: String, app: File, background: Boolean = false, connect: Boolean = false): Job =
        desktop.init({ Child(core) }, {
            if (isWindows) windowsStore(home, app)
            else DesktopStore(home, ::keychain, LaunchAgent(app))
        }, version, background, connect) {
            val platform = if (isWindows) "windows-x64" else "mac-arm64"
            val installer = DesktopInstaller(app, isWindows, { windowOpen() }, { leave() })
            desktop.enableUpdates(platform, File(home, "updates"), installer::install)
        }

    fun toggle() = desktop.toggle()
    suspend fun shutdown() = desktop.shutdown()
}

internal class Desktop(private val engine: DesktopCore = DesktopCore()) :
    DeviceFerry(engine, { System.nanoTime() / 1_000_000 }), Desk {
    override val desk: Desk get() = this
    val listening = MutableStateFlow<Int?>(null)
    val warning = MutableStateFlow<Problem?>(null)
    private val installed = MutableStateFlow(false)
    override val port = listening.asStateFlow()
    override val problem = warning.asStateFlow()
    override val helper = installed.asStateFlow()
    private var pendingHelper: HelperChange? = null
    @Volatile var kernelVersion = ""
        private set
    var tunnel: DesktopTunnel? = null
        private set
    var up = true
        private set
    private var failed = false
    private var supervisor: Job? = null
    private val loaded = CompletableDeferred<Unit>()
    private val closing = AtomicBoolean()
    private val closed = CompletableDeferred<Unit>()

    @Synchronized
    fun init(
        pipe: () -> CorePipe, storage: () -> Storage, version: String,
        background: Boolean = false, connect: Boolean = false, configure: () -> Unit = {},
    ): Job {
        if (supervisor != null || closing.get()) return loaded
        supervisor = backend.launch {
            val store = try {
                storage()
            } catch (_: Exception) {
                finish(FerryState.Broken(Problem.Failed))
                loaded.complete(Unit)
                return@launch
            }
            if (isWindows && store is DesktopStore) {
                backend.coroutineContext.job.invokeOnCompletion { store.clearKey() }
            }
            val deaths = ArrayDeque<Long>()
            var first = true
            while (!closing.get()) {
                val died = CompletableDeferred<Unit>()
                up = true
                try {
                    lateinit var client: CoreClient
                    client = CoreClient(pipe(), { message ->
                        backend.launch { if (engine.client === client && !closing.get()) event(message) }
                    }, { died.complete(Unit) })
                    engine.client = client
                    if (closing.get()) {
                        // Windows 强杀没有退出信号，先给正在还原代理的内核送 EOF。
                        if (isWindows) client.close() else client.kill()
                        return@launch
                    }
                    kernelVersion = (client.call("hello") as JSONObject).getString("version")
                    installed.value = client.hasHelper() ?: false
                    if (ready) restore() else initialize(store, version, configure)
                    if (!died.isCompleted && !closing.get()) {
                        tunnel = DesktopTunnel(this@Desktop, client)
                        refreshIfDue()
                        if (first && (connect || background && settings.value.openOnBoot)) start()
                        else connection?.networkChanged(changed = true)
                        first = false
                        loaded.complete(Unit)
                        died.await()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // 启动失败和握手失败也计入连续退出次数。
                }
                if (closing.get()) return@launch
                tunnel?.released()
                tunnel = null
                connection?.restart()
                val now = elapsed()
                while (deaths.isNotEmpty() && now - deaths.first() >= 60_000) deaths.removeFirst()
                deaths.addLast(now)
                val client = engine.client
                client?.close()
                if (deaths.size >= 3) {
                    failed = true
                    finish(FerryState.Broken(Problem.Failed))
                    loaded.complete(Unit)
                }
                if (client != null && withTimeoutOrNull(5_100) { client.awaitExit() } == null) client.kill()
                engine.client = null
                if (failed) return@launch
                delay(1_000)
            }
        }
        return loaded
    }

    private fun event(message: JSONObject) {
        when (message.optString("event")) {
            "network" -> {
                up = message.optBoolean("up")
                if (tunnel == null) return
                if (connection == null) refreshIfDue() else connection?.networkChanged(changed = true)
            }
            "wake" -> {
                val request = connection
                if (request?.waiting == true) request.networkChanged(changed = false)
                else {
                    request?.wake()
                    refreshIfDue()
                }
            }
            "stopped" -> tunnel?.stopped(message.optLong("run"))
        }
    }

    override fun online() = up && tunnel != null
    override fun permission(restoring: Boolean) = if (failed || closing.get()) Problem.Failed else null
    override fun newConnection() = DesktopConnection(this)
    override fun setApps(mode: AppMode, packages: Set<String>) {}

    override fun setSystemProxy(on: Boolean) = submit {
        if (settings.value.systemProxy == on) return@submit
        save(settings.value.copy(systemProxy = on))
        tunnel?.applyProxy()
    }

    private suspend fun CoreClient.hasHelper(): Boolean? = try {
        (call("helper") as? JSONObject)?.opt("installed") as? Boolean
    } catch (_: CoreError) {
        null
    }

    private fun switchMode(on: Boolean) {
        if (settings.value.tunnel == on) return
        save(settings.value.copy(tunnel = on))
        connection?.restart()
    }

    override suspend fun setTunnel(on: Boolean): Problem? = withContext(worker) {
        if (!ready || closing.get()) return@withContext Problem.NoTunnel
        if (on) return@withContext changeHelper(install = true)
        disableTunnel()
        null
    }

    override suspend fun removeHelper(): Problem? = withContext(worker) {
        if (!ready || closing.get()) return@withContext Problem.NoTunnel
        disableTunnel()
        changeHelper(install = false)
    }

    private fun disableTunnel() {
        pendingHelper?.enable = false
        switchMode(false)
    }

    private suspend fun changeHelper(install: Boolean): Problem? {
        val previous = pendingHelper
        if (previous != null && previous.install == install) {
            previous.enable = install
            return previous.result.await()
        }
        val change = HelperChange(install, previous)
        pendingHelper = change
        return change.result.await()
    }

    // 密码框属于后端。连点或界面离开时，仍只等这一次结果。
    private inner class HelperChange(val install: Boolean, previous: HelperChange?) {
        var enable = install
        val result: Deferred<Problem?> = backend.async {
            try {
                previous?.result?.await()
                execute()
            } catch (error: CoreError) {
                if (error.message == "canceled") Problem.NoPermission else Problem.NoTunnel
            } finally {
                if (pendingHelper === this@HelperChange) pendingHelper = null
            }
        }

        private suspend fun execute(): Problem? {
            if (closing.get()) return Problem.NoTunnel
            val client = engine.client ?: return Problem.NoTunnel
            val currentTunnel = tunnel ?: return Problem.NoTunnel
            if (install) {
                installed.value = client.hasHelper() ?: return Problem.NoTunnel
                if (!enable) return null
            } else {
                currentTunnel.awaitRelease()
            }
            if (!install || !installed.value) {
                val operation = if (install) "install" else "uninstall"
                if (client.call(operation, timeout = 5 * 60_000L) != true) return Problem.NoTunnel
                installed.value = install
            }
            if (enable) switchMode(true)
            return null
        }
    }

    suspend fun shutdown(): Unit = withContext(NonCancellable + Dispatchers.IO) {
        if (!closing.compareAndSet(false, true)) return@withContext closed.await()
        try {
            val cleanup = backend.async {
                supervisor?.cancel()
                finish(FerryState.Closed)
                tunnel?.drain()
                traffic.drain()
                engine.client?.close()
                engine.client?.awaitExit()
                Unit
            }
            if (withTimeoutOrNull(5_700) { cleanup.await() } == null) {
                engine.client?.kill()
                withTimeoutOrNull(200) { engine.client?.awaitExit() }
            }
        } finally {
            backend.cancel()
            worker.close()
            loaded.complete(Unit)
            closed.complete(Unit)
        }
    }
}
