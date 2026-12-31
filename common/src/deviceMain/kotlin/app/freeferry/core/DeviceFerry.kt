package app.freeferry.core

import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal abstract class DeviceFerry(val core: Core, val elapsed: () -> Long) : Ferry {
    // 系统回调和界面共用一条队列，原生探测和下载另走 IO。
    protected val worker = Executors.newSingleThreadExecutor { Thread(it, "Ferry") }.asCoroutineDispatcher()
    val backend = CoroutineScope(SupervisorJob() + worker)
    private lateinit var store: Storage
    private lateinit var subscriptions: Subscriptions
    protected var connection: Connection? = null
        private set
    protected var ready = false
        private set
    protected open val parallel get() = 16
    protected val traffic = TrafficMeter(backend)
    private val status = MutableStateFlow<FerryState>(FerryState.Closed)
    private val prefs = MutableStateFlow(Settings())
    private val selected = MutableStateFlow<String?>(null)
    private val listed = MutableStateFlow<List<Node>>(emptyList())
    private val feeds = MutableStateFlow<List<Source>>(emptyList())
    val exit = MutableStateFlow<String?>(null)
    var endpoints = emptyMap<String, Endpoint>()
        private set
    val tests = Measurements(backend, core, elapsed, { parallel }, { endpoints }) { traffic.add(it) }

    override val state = status.asStateFlow()
    @Volatile final override var updates: DeviceUpdates? = null
        private set
    override val settings = prefs.asStateFlow()
    override val current = selected.asStateFlow()
    override val nodes = listed.asStateFlow()
    override val sources = feeds.asStateFlow()
    override val exitIp = exit.asStateFlow()
    override val usedToday = traffic.usedToday
    override val delays = tests.delays
    override val band = tests.band
    override val speed = speeds(1_000).shareIn(backend, SharingStarted.WhileSubscribed())

    protected suspend fun initialize(storage: Storage, version: String, configure: () -> Unit) {
        store = storage
        prefs.value = store.settings()
        traffic.init(store)
        subscriptions = Subscriptions(backend, core, store, version, feeds, ::session) { rebuild() }
        configure()
        restore()
        ready = true
    }

    private fun session() = if (state.value is FerryState.Open) connection?.session else null

    internal fun enableUpdates(platform: String, directory: File, install: suspend (File, UpdateFile, Boolean) -> Update.Reason?) {
        if (Build.releases.isBlank() || updates != null) return
        updates = DeviceUpdates(backend, core, store, UpdateCache(directory), platform, ::session, { file, item ->
            // 安装可能直接结束进程，提前取走会话里还没结算的流量。
            takeTraffic()?.await()
            traffic.drain()
            install(file, item, status.value !is FerryState.Closed && status.value !is FerryState.Broken)
        })
    }

    protected suspend fun restore() {
        subscriptions.restore()
        rebuild(restoring = true)
    }

    private fun rebuild(restoring: Boolean = false) {
        endpoints = subscriptions.endpoints()
        listed.value = endpoints.values.map { it.node }
        tests.retain(endpoints.keys)
        val s = prefs.value
        if (!restoring) save(s.copy(favorites = s.favorites.intersect(endpoints.keys)))
        val removed = s.choice != null && s.choice !in endpoints
        val lost = selected.value !in endpoints
        if (removed) {
            finish(FerryState.Broken(Problem.NodeRemoved))
        } else if (connection == null || lost) {
            preview()
            if (lost) connection?.restart()
        } else {
            connection?.show(state.value)
        }
    }

    internal fun target(id: String?) {
        if (selected.value != id) tests.currentChanged()
        selected.value = id
    }

    private fun preview() {
        val id = prefs.value.choice?.takeIf { it in endpoints } ?: tests.best() ?: endpoints.keys.firstOrNull()
        target(id)
    }

    protected fun save(next: Settings) {
        if (prefs.value == next) return
        prefs.value = next
        store.save(next)
    }

    protected fun submit(action: suspend () -> Unit) {
        backend.launch { if (ready) action() }
    }

    override fun choose(nodeId: String?) = submit {
        if (nodeId != null && nodeId !in endpoints) return@submit
        val changed = prefs.value.choice != nodeId
        save(prefs.value.copy(choice = nodeId))
        if (changed || connection == null) preview()
        // 连接失败后点哪个节点，就是要用它再连一次。
        if (state.value == FerryState.Broken(Problem.NodeRemoved) || connection?.waiting == true) start()
        else if (changed) connection?.restart()
    }

    override fun setFavorite(nodeId: String, on: Boolean) = submit {
        if (nodeId !in endpoints) return@submit
        val favorites = prefs.value.favorites
        save(prefs.value.copy(favorites = if (on) favorites + nodeId else favorites - nodeId))
    }

    override fun setOpenOnBoot(on: Boolean) = submit { save(prefs.value.copy(openOnBoot = on)) }

    override fun setBypassChina(on: Boolean) = submit {
        if (on == prefs.value.bypassChina) return@submit
        save(prefs.value.copy(bypassChina = on))
        connection?.restart()
    }

    override suspend fun add(input: String, name: String?) = withContext(worker) {
        if (!ready) return@withContext AddResult.Failed(Problem.Failed)
        subscriptions.add(input, name).also {
            if (it is AddResult.Added || it == AddResult.Failed(Problem.CannotSave)) backend.launch { testDelays() }
        }
    }

    override suspend fun update(sourceId: String) = withContext(worker) {
        if (ready) subscriptions.update(sourceId) else Problem.NoSource
    }

    override fun rename(sourceId: String, name: String) = submit { subscriptions.rename(sourceId, name) }

    override fun remove(sourceId: String) = submit {
        val using = connection != null && endpoints[selected.value]?.node?.sourceId == sourceId
        if (using) finish(FerryState.Closed)
        // 自己删掉的不算「节点没了」，回到自动选择。
        if (prefs.value.choice?.startsWith("$sourceId:") == true) save(prefs.value.copy(choice = null))
        subscriptions.remove(sourceId)
        if (endpoints.isEmpty() && connection == null) publish(FerryState.Closed)
    }

    override suspend fun testDelays() = withContext(worker) {
        if (endpoints.isNotEmpty()) tests.testDelays()
        if (connection == null) preview()
    }

    override suspend fun testBand(): Unit = withContext(worker) {
        endpoints[selected.value]?.let { tests.testBand(it) }
    }

    protected open fun online() = true

    fun refreshIfDue(online: Boolean = false) {
        if (ready && (online || this.online())) subscriptions.refreshDue()
    }

    fun takeTraffic() = connection?.session?.let { traffic.sample(it) }

    suspend fun sample() = takeTraffic()?.await() ?: traffic.add(Traffic())

    internal fun speeds(interval: Long): Flow<Speed> = flow {
        var last = sample()
        var time = elapsed()
        while (true) {
            delay(interval)
            val next = sample()
            val now = elapsed()
            emit(next.speedSince(last, now - time))
            time = now
            last = next
        }
    }

    override fun open() = submit { start() }
    override fun close() = submit { finish(FerryState.Closed) }
    fun toggle() = submit { if (state.value.active) finish(FerryState.Closed) else start() }

    protected abstract fun newConnection(): Connection
    protected open fun permission(restoring: Boolean): Problem? = null
    protected open fun want(on: Boolean) {}
    protected open fun finished(result: FerryState) {}

    private var revision = 0L

    suspend fun start(restoring: Boolean = false, recovery: Boolean = false) {
        val existing = connection
        if (existing != null && !existing.waiting) return
        if (endpoints.isEmpty() || prefs.value.choice?.let { it !in endpoints } == true) {
            val request = ++revision
            subscriptions.restore()
            if (request != revision) return
            rebuild(restoring = true)
        }
        val choice = prefs.value.choice
        if (choice != null && choice !in endpoints) return finish(FerryState.Broken(Problem.NodeRemoved))
        if (endpoints.isEmpty()) return finish(FerryState.Broken(Problem.NoSource))
        permission(restoring || existing != null)?.let { return finish(FerryState.Broken(it)) }
        want(true)
        if (existing != null) {
            if (!recovery) refreshIfDue()
            existing.resume(recovery)
            return
        }
        val request = newConnection()
        connection = request
        publish(FerryState.Opening)
        try {
            request.begin(restoring)
        } catch (_: Exception) {
            finish(FerryState.Broken(Problem.Failed))
        }
    }

    internal fun fail(request: Connection, problem: Problem, waiting: Boolean = false) {
        if (request !== connection) return
        if (!waiting) return finish(FerryState.Broken(problem))
        want(false)
        traffic.flush()
        publish(FerryState.Broken(problem))
    }

    protected fun finish(result: FerryState) {
        revision++
        want(false)
        connection?.stop()
        connection = null
        traffic.flush()
        finished(result)
        publish(result)
        preview()
    }

    internal fun publish(next: FerryState) {
        if (next !is FerryState.Open) exit.value = null
        if (status.value == next) return
        status.value = next
        updates?.connected(next is FerryState.Open)
        connection?.show(next)
    }
}
