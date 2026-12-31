package app.freeferry.core

internal data class Usage(val day: Long, val bytes: Long) {
    fun add(today: Long, count: Long): Usage {
        val base = if (today == day) bytes.coerceAtLeast(0) else 0
        return Usage(today, base + count.coerceIn(0, Long.MAX_VALUE - base))
    }
}

internal data class Traffic(val down: Long = 0, val up: Long = 0) {
    operator fun plus(delta: Traffic) = Traffic(
        down + delta.down.coerceIn(0, Long.MAX_VALUE - down),
        up + delta.up.coerceIn(0, Long.MAX_VALUE - up),
    )

    fun speedSince(last: Traffic, ms: Long): Speed {
        fun rate(bytes: Long) = (bytes * 1000.0 / ms.coerceAtLeast(1)).toLong().coerceAtLeast(0)
        return Speed(rate(down - last.down), rate(up - last.up))
    }
}

internal const val BAND_BYTES = 99_999_999L
internal const val BAND_MS = 6_000

internal class BandMeter {
    private class Sample(val bytes: Long, val ms: Long)
    private val window = ArrayDeque(listOf(Sample(0, 0)))
    private var warmup = 0.0

    fun progress(bytes: Long, ms: Long): Band.Running {
        val prev = window.last()
        if (ms > prev.ms && bytes >= prev.bytes) {
            // 回调不一定落在预热结束的那一刻。
            if (prev.ms < 1_000 && ms >= 1_000) {
                warmup = prev.bytes + (bytes - prev.bytes) * (1_000.0 - prev.ms) / (ms - prev.ms)
            }
            window.addLast(Sample(bytes, ms))
            while (window[1].ms <= ms - 1_000) window.removeFirst()
        }
        val first = window.first()
        val last = window.last()
        val rate = (last.bytes - first.bytes) * 0.008 / (last.ms - first.ms).coerceAtLeast(1)
        val fraction = maxOf(last.ms.toFloat() / BAND_MS, last.bytes.toFloat() / BAND_BYTES)
        return Band.Running(rate.toFloat(), fraction.coerceIn(0f, 1f))
    }

    fun result(id: String): Band {
        val last = window.last()
        val rate = when {
            last.ms in 1 until 2_000 && last.bytes >= BAND_BYTES -> last.bytes * 0.008 / last.ms
            last.ms < 2_000 || last.bytes <= warmup -> return Band.Failed
            else -> (last.bytes - warmup) * 0.008 / (last.ms - 1_000)
        }
        return Band.Done(id, rate.toFloat())
    }
}

internal fun traceIp(body: String): String? = body.lineSequence().singleOrNull { it.startsWith("ip=") }
    ?.drop(3)?.takeIf(::isIpLiteral)

// 对外部输入只检查字面量，不能触发系统解析。
internal fun isIpLiteral(ip: String): Boolean {
    if (ip.length !in 2..45) return false
    var v6 = ip
    if ('.' in ip) {
        val parts = ip.substringAfterLast(':').split('.')
        if (parts.size != 4) return false
        for (part in parts) {
            if (part.length !in 1..3 || part.any { it !in '0'..'9' }) return false
            if ((part.length > 1 && part[0] == '0') || part.toInt() > 255) return false
        }
        if (':' !in ip) return true
        v6 = ip.substringBeforeLast(':') + ":0:0"
    }
    val sides = v6.split("::", limit = 2)
    val groups = sides.filter { it.isNotEmpty() }.flatMap { it.split(':') }
    val valid = if (sides.size == 2) groups.size < 8 else groups.size == 8
    return valid && groups.all { it.length in 1..4 && it.all { c -> c in "0123456789abcdefABCDEF" } }
}
