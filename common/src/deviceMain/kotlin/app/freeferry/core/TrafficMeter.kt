package app.freeferry.core

import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

internal class TrafficMeter(private val backend: CoroutineScope) {
    private val used = MutableStateFlow(0L)
    val usedToday = used.asStateFlow()
    private var total = Traffic()
    private var usage = Usage(0, 0)
    private var pending: Job? = null
    private val sampling = mutableSetOf<Job>()
    private lateinit var store: Storage

    fun init(store: Storage) {
        this.store = store
        usage = store.usage().add(LocalDate.now().toEpochDay(), 0)
        used.value = usage.bytes
        backend.launch {
            used.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { visible ->
                if (!visible) return@collectLatest
                while (true) {
                    val now = ZonedDateTime.now()
                    update(now.toLocalDate().toEpochDay(), Traffic())
                    val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
                    delay(Duration.between(now, midnight).toMillis().coerceIn(1, 60_000))
                }
            }
        }
    }

    // traffic 取走即清零。读者离开后，已发出的采样也要收完。
    fun sample(link: Link) = backend.async(start = CoroutineStart.UNDISPATCHED) {
        val job = coroutineContext[Job]!!
        sampling.add(job)
        try {
            add(runCatching { link.traffic() }.getOrDefault(Traffic()))
        } finally {
            sampling.remove(job)
        }
    }

    suspend fun drain() {
        sampling.toList().joinAll()
        flush()
    }

    // 网速读者各自做差，跨午夜和换内核也不能重置累计值。
    fun add(delta: Traffic): Traffic {
        total += delta
        if (::store.isInitialized) update(LocalDate.now().toEpochDay(), delta)
        return total
    }

    private fun update(day: Long, delta: Traffic) {
        val next = usage.add(day, delta.down).add(day, delta.up)
        if (usage == next) return
        usage = next
        used.value = next.bytes
        if (pending == null) pending = backend.launch {
            delay(60_000)
            pending = null
            store.save(usage)
        }
    }

    fun flush() {
        pending?.cancel() ?: return
        pending = null
        store.save(usage)
    }
}
