package app.freeferry.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeoutOrNull

internal const val FAST_MS = 250
internal const val HEAD_START_MS = 1_500L
internal const val PROBE_URL = "https://www.gstatic.com/generate_204"

/** 上面那个打不开时再试它：线路可能专门回国，也可能是对方站点自己坏了。 */
internal const val BACKUP_URL = "https://www.baidu.com/robots.txt"

/** 内核的约定：服务端通，但不认这个节点。其余失败是 -1。 */
internal const val REFUSED = -2

internal class Latencies {
    private class Reading(val ms: Int, val at: Long)
    private val values = mutableMapOf<String, Reading>()

    fun retain(ids: Set<String>) {
        values.keys.retainAll(ids)
    }

    fun record(id: String, ms: Int, now: Long) {
        values[id] = Reading(ms, now)
    }

    fun result(id: String): Delay? = values[id]?.let {
        when {
            it.ms >= 0 -> Delay.Ms(it.ms)
            it.ms == REFUSED -> Delay.Refused
            else -> Delay.Timeout
        }
    }

    fun best(ids: Collection<String>, excluded: Set<String>, now: Long, limit: Int = Int.MAX_VALUE): String? {
        var best: String? = null
        var min = limit.toLong() + 1
        for (id in ids) {
            val sample = values[id] ?: continue
            if (id !in excluded && now - sample.at in 0L until 600_000 && sample.ms >= 0 && sample.ms < min) {
                min = sample.ms.toLong()
                best = id
            }
        }
        return best
    }
}

// 全量测试可以比拨号慢。先等快节点，窗口过去后接受任意成功的探测。
internal suspend fun firstUsable(progress: ReceiveChannel<Unit>, best: (Int) -> String?): String? {
    suspend fun await(limit: Int): String? {
        while (true) {
            best(limit)?.let { return it }
            if (progress.receiveCatching().isClosed) return best(limit)
        }
    }
    return withTimeoutOrNull(HEAD_START_MS) { await(FAST_MS) } ?: await(Int.MAX_VALUE)
}

internal class Retries {
    val failed = mutableSetOf<String>()
    var attempt = 0
        private set
    private var refreshed = false

    fun resetBackoff() {
        failed.clear()
        attempt = 0
    }

    fun healthy(elapsed: Long) {
        resetBackoff()
        if (elapsed >= 30 * 60_000L) refreshed = false
    }

    fun tryAnother(id: String, choice: String?, ids: Set<String>): Boolean {
        failed.add(id)
        return choice == null && ids.any { it !in failed }
    }

    fun nextWait(): Long? {
        if (attempt == 3) return null
        failed.clear()
        return 2_000L shl attempt++
    }

    fun takeRefresh(): Boolean {
        if (refreshed) return false
        refreshed = true
        return true
    }
}

internal fun connectionProblem(choice: String?, sources: List<Source>, now: Long, refused: Boolean = false): Problem {
    val relevant = if (choice == null) sources else sources.filter { choice.startsWith(it.id + ":") }
    return when {
        relevant.isNotEmpty() && relevant.all { it.quota?.exhausted(now) == true } -> Problem.Expired
        choice != null -> if (refused) Problem.NodeRefused else Problem.NodeDown
        else -> Problem.AllDown
    }
}

internal enum class ProbeState {
    Opening, Healthy, Miss, TwoMisses, Reconnect;

    fun next(running: Boolean, millis: Int) = when {
        !running -> Reconnect
        millis >= 0 -> Healthy
        this == Healthy -> Miss
        this == Miss -> TwoMisses
        else -> Reconnect
    }
}

internal class DelayProbe {
    private var first = PROBE_URL

    inline fun measure(query: (String) -> Int): Int {
        var failure = -1
        for (url in listOf(first, if (first == PROBE_URL) BACKUP_URL else PROBE_URL)) {
            val ms = try {
                query(url)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }
            if (ms >= 0) {
                first = url
                return ms
            }
            if (ms == REFUSED) failure = ms
        }
        return failure
    }
}

internal val FerryState.active: Boolean
    get() = this is FerryState.Open || this is FerryState.Opening || this is FerryState.Retrying

internal val Settings.noApps: Boolean
    get() = appMode == AppMode.Only && apps.isEmpty()

internal fun Settings.withApps(mode: AppMode, selected: Set<String>, installed: (String) -> Boolean): Settings {
    // 已卸载的应用在列表里不可见，编辑时不能把它们悄悄清掉。
    val missing = apps.filter { it !in selected && !installed(it) }
    return copy(appMode = mode, apps = selected + missing)
}

internal fun Settings.applyApps(self: String, allow: (String) -> Boolean, exclude: (String) -> Boolean): Boolean {
    if (appMode == AppMode.Only) {
        // Android 把空白名单当成全选。
        return apps.count { it != self && allow(it) } > 0
    }
    check(exclude(self))
    if (appMode == AppMode.Except) for (pkg in apps) if (pkg != self) exclude(pkg)
    return true
}

internal class Upstream<N : Any>(private val changed: (N?) -> Unit) {
    private var current: N? = null
    private var validated = false
    private var ready = false

    fun available(network: N) {
        if (network == current) return
        current = network
        validated = false
        // 部分电视从不报告验证成功。
        ready = true
        changed(network)
    }

    fun capabilities(network: N, online: Boolean, blocked: Boolean) {
        if (current != network) return
        val firstValidation = online && !validated
        if (online) validated = true
        val usable = !blocked && (!validated || online)
        if (ready == usable && !firstValidation) return
        ready = usable
        changed(if (usable) network else null)
    }

    fun lost(network: N) {
        if (current != network) return
        current = null
        if (ready) changed(null)
        ready = false
    }
}
