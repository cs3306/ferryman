package app.freeferry.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal abstract class Connection(protected val ferry: DeviceFerry) {
    protected val backend get() = ferry.backend
    protected abstract val attached: Boolean
    protected abstract val online: Boolean
    abstract fun begin(restoring: Boolean)
    protected abstract fun establish(settings: Settings, stopped: () -> Unit): Link?
    protected abstract fun closeTunnel()
    protected open fun offline() {}
    open fun show(state: FerryState) {}

    var session: Link? = null
        private set
    var waiting = false
        private set
    private var work: Job? = null
    private var retries = Retries()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var probe = DelayProbe()
    private var lastId: String? = null

    fun wake() {
        if (session != null) wake.trySend(Unit)
    }

    fun networkChanged(changed: Boolean) {
        if (online) ferry.refreshIfDue(online = true)
        if (waiting) {
            if (online) backend.launch(start = CoroutineStart.UNDISPATCHED) { ferry.start(recovery = true) }
        } else if (changed) restart()
    }

    fun resume(recovery: Boolean) {
        if (!recovery) retries = Retries()
        waiting = false
        restart()
    }

    fun restart() {
        if (waiting) return
        retries.resetBackoff()
        cancelAttempt()
        ferry.publish(FerryState.Opening)
        if (online) schedule(500)
        else if (attached) work = backend.launch {
            // 给系统一次回报现有网络的机会，离线时不轮询。
            delay(1_500)
            waiting = true
            offline()
            ferry.publish(FerryState.Broken(Problem.NoNetwork))
        }
    }

    private fun schedule(wait: Long) {
        val attempt = retries.attempt
        ferry.publish(if (attempt == 0) FerryState.Opening else FerryState.Retrying(attempt))
        work = backend.launch {
            delay(wait)
            if (!attached || !online) return@launch
            val settings = ferry.settings.value
            val id = settings.choice ?: ferry.tests.pick(retries.failed)
            ensureActive()
            if (id == null) {
                nextRound()
                return@launch
            }
            val target = ferry.endpoints[id] ?: return@launch ferry.fail(this@Connection, Problem.NodeRemoved)
            ferry.target(id)
            if (id != lastId) probe = DelayProbe()
            lastId = id
            var dialing = false
            try {
                val attemptJob = coroutineContext[Job]
                val core = establish(settings) {
                    if (work === attemptJob) failed(id)
                } ?: return@launch ferry.fail(this@Connection, Problem.NoApps)
                session = core
                dialing = true
                core.start(target.proxy)
                watch(id, core)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                ferry.fail(this@Connection, Problem.Revoked)
            } catch (_: LinkageError) {
                ferry.fail(this@Connection, Problem.Failed)
            } catch (_: Exception) {
                if (dialing) failed(id) else retryTunnel()
            }
        }
    }

    private suspend fun watch(id: String, core: Link) = coroutineScope {
        var health = ProbeState.Opening
        var opened: FerryState.Open? = null
        var start = 0L
        val tester = probe
        while (true) {
            val ms = withContext(Dispatchers.IO) {
                tester.measure { url ->
                    ensureActive()
                    core.delay(url)
                }
            }
            if (session !== core) return@coroutineScope
            health = health.next(core.running(), ms)
            if (health == ProbeState.Reconnect) {
                failed(id, ms)
                return@coroutineScope
            }
            if (health != ProbeState.Healthy) {
                delay(3_000)
                continue
            }
            if (opened == null) {
                core.verified()
                ensureActive()
                start = ferry.elapsed()
                opened = FerryState.Open(System.currentTimeMillis())
                launch { findExit(core) }
            }
            retries.healthy(ferry.elapsed() - start)
            ferry.tests.record(id, ms)
            ferry.publish(opened)
            withTimeoutOrNull(30_000) { wake.receive() }
            ferry.sample()
            ferry.refreshIfDue(online = true)
        }
    }

    private suspend fun findExit(core: Link) {
        repeat(3) { attempt ->
            if (attempt > 0) delay(5_000)
            val ip = withContext(Dispatchers.IO) {
                listOf("https://1.1.1.1/cdn-cgi/trace", "https://www.cloudflare.com/cdn-cgi/trace")
                    .firstNotNullOfOrNull {
                        ensureActive()
                        runCatching { traceIp(core.get(it, 4096)) }.getOrNull()
                    }
            }
            if (session !== core || ferry.state.value !is FerryState.Open) return
            if (ip != null) {
                ferry.exit.value = ip
                return
            }
        }
    }

    private fun failed(id: String, ms: Int = -1) {
        ferry.tests.record(id, ms)
        cancelAttempt()
        if (retries.tryAnother(id, ferry.settings.value.choice, ferry.endpoints.keys)) {
            schedule(0)
        } else nextRound()
    }

    private fun retryTunnel() {
        val wait = retries.nextWait()
        cancelAttempt()
        if (wait == null) ferry.fail(this, Problem.Failed) else schedule(wait)
    }

    private fun nextRound() {
        val wait = retries.nextWait()
        if (wait != null) return schedule(wait)
        work = backend.launch {
            val choice = ferry.settings.value.choice
            if (retries.takeRefresh()) {
                val old = ferry.endpoints.keys
                val sources = ferry.sources.value.filter { it.updatable && (choice == null || it.id == ferry.endpoints[choice]?.node?.sourceId) }
                sources.map { async { ferry.update(it.id) } }.awaitAll()
                ensureActive()
                if (choice == null && ferry.endpoints.keys.any { it !in old }) {
                    retries.resetBackoff()
                    schedule(500)
                    return@launch
                }
            }
            closeTunnel()
            waiting = true
            ferry.fail(this@Connection, connectionProblem(choice, ferry.sources.value, System.currentTimeMillis(), choice?.let(ferry.delays.value::get) == Delay.Refused), waiting = true)
        }
    }

    private fun cancelAttempt() {
        work?.cancel()
        work = null
        val core = session ?: return
        ferry.takeTraffic()
        session = null
        ferry.exit.value = null
        runCatching { core.retire() }
    }

    open fun stop() {
        cancelAttempt()
        closeTunnel()
    }
}
