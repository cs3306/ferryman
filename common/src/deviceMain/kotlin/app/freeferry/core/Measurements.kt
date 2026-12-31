package app.freeferry.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal const val TIMEOUT = 5_000

internal class Measurements(
    private val backend: CoroutineScope,
    private val core: Core,
    private val elapsed: () -> Long,
    private val parallel: () -> Int,
    private val endpoints: () -> Map<String, Endpoint>,
    private val account: (Traffic) -> Unit,
) {
    private val readings = Latencies()
    private val results = MutableStateFlow<Map<String, Delay>>(emptyMap())
    private val bandwidth = MutableStateFlow<Band>(Band.Idle)
    val delays = results.asStateFlow()
    val band = bandwidth.asStateFlow()
    private var round: Round? = null
    private var bandJob: Job? = null

    private class Round(val targets: Map<String, Endpoint>) {
        lateinit var job: Job
        val progress = Channel<Unit>(Channel.CONFLATED)
        var readers = 0
        var background = false
    }

    fun retain(ids: Set<String>) {
        readings.retain(ids)
        results.value = results.value.filterKeys { it in ids }
        if (round?.targets?.keys?.none { it in ids } == true) round?.job?.cancel()
    }

    fun record(id: String, ms: Int) {
        if (id !in endpoints()) return
        readings.record(id, ms, elapsed())
        results.value = results.value + (id to checkNotNull(readings.result(id)))
    }

    fun best(excluded: Set<String> = emptySet()) =
        readings.best(endpoints().keys, excluded, elapsed())

    private suspend fun start(): Round {
        while (true) {
            val previous = round ?: break
            if (previous.job.isActive) return previous
            previous.job.join()
        }
        val r = Round(endpoints())
        round = r
        r.job = backend.launch(start = CoroutineStart.UNDISPATCHED) {
            val pending = r.targets.keys.associateWithTo(mutableMapOf()) { -1 }
            results.value = pending.mapValues { Delay.Testing }
            try {
                for (site in listOf(PROBE_URL, BACKUP_URL)) {
                    // 有人通过就说明站点没坏，不必再等一轮
                    if (pending.size < r.targets.size) break
                    val batch = pending.keys.map { r.targets.getValue(it) }
                    core.delays(batch, site, parallel()) { id, ms ->
                        if (id in pending) {
                            if (ms >= 0 || site == BACKUP_URL || pending.size < r.targets.size) {
                                pending.remove(id)
                                record(id, ms)
                                if (ms >= 0) r.progress.trySend(Unit)
                            } else pending[id] = ms
                        }
                    }
                }
                for ((id, ms) in pending) record(id, ms)
            } finally {
                if (round === r) {
                    results.value = endpoints().keys.mapNotNull { id -> readings.result(id)?.let { id to it } }.toMap()
                    round = null
                }
                r.progress.close()
            }
        }
        return r
    }

    private suspend fun <T> participate(block: suspend (Round) -> T): T {
        val r = start()
        r.readers++
        try {
            return block(r)
        } finally {
            if (--r.readers == 0 && !r.background) r.job.cancel()
        }
    }

    suspend fun testDelays() = participate { it.job.join() }

    suspend fun pick(excluded: Set<String>): String? {
        best(excluded)?.let { return it }
        return participate { r ->
            val id = firstUsable(r.progress) { limit ->
                readings.best(endpoints().keys, excluded, elapsed(), limit)
            }
            if (id != null) r.background = true
            id
        }
    }

    fun currentChanged() {
        bandJob?.cancel()
        bandJob = null
        bandwidth.value = Band.Idle
    }

    suspend fun testBand(target: Endpoint) = coroutineScope {
        if (bandJob != null) return@coroutineScope
        val owner = coroutineContext[Job]!!
        bandJob = owner
        bandwidth.value = Band.Running(0f, 0f)
        val meter = BandMeter()
        try {
            val url = "https://speed.cloudflare.com/__down?bytes=$BAND_BYTES"
            val ok = core.bandwidth(target.proxy, url, { delta ->
                // 界面取消后，内核还可能补报最后一笔流量。
                backend.launch { account(delta) }
            }) { bytes, ms ->
                if (bandJob === owner) bandwidth.value = meter.progress(bytes, ms)
            }
            if (bandJob === owner) bandwidth.value = if (ok) meter.result(target.node.id) else Band.Failed
        } catch (cancelled: CancellationException) {
            if (bandJob === owner) bandwidth.value = Band.Idle
            throw cancelled
        } finally {
            if (bandJob === owner) bandJob = null
        }
    }
}
