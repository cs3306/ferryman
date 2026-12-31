package app.freeferry.core

internal class Endpoint(val node: Node, val proxy: String)

internal class Catalog(val sourceId: String, val skipped: Int, header: Quota?) {
    private val hints = Hints(header)
    private val entries = linkedMapOf<String, Endpoint>()
    val endpoints: Collection<Endpoint> get() = entries.values
    val quota get() = hints.quota()
    val problem: Problem? get() = when {
        entries.isNotEmpty() -> null
        skipped > 0 -> Problem.Unsupported(skipped)
        else -> Problem.Empty
    }

    fun accept(key: String, raw: String, protocol: String, proxy: String) {
        val id = "$sourceId:$key"
        if (hints.consume(raw) || key.isBlank() || id in entries) return
        val kind = protocol.takeIf { it.length in 1..24 && it.all { c -> c.isLetterOrDigit() || c in "-+" } }
            ?: "Proxy"
        val name = displayName(raw, kind, entries.size + 1)
        entries[id] = Endpoint(Node(id, sourceId, name, regionOf(raw), kind), proxy)
    }
}

private val flowHint = Regex(
    """^(剩余流量|流量剩余|Remaining|剩餘流量|已用流量|总流量|總流量|套餐流量|流量已用)\s*[:：]?\s*([0-9]+(?:\.[0-9]+)?)\s*([KMGTPE]I?B|B|[KMGTPE])(?:\s*/\s*([0-9]+(?:\.[0-9]+)?)\s*([KMGTPE]I?B|B|[KMGTPE]))?(?![A-Z])""",
    RegexOption.IGNORE_CASE,
)
private val dateHint = Regex(
    """(?i)^(?:(?:套餐|订阅|訂閱)?(?:到期|过期|有效期)(?:时间|日期|時間|至)?|Expir(?:e[sd]?|y|ation)(?: Date)?)\s*[:：]?\s*([0-9]{4})[-/.年]([0-9]{1,2})[-/.月]([0-9]{1,2})(?![0-9])"""
)
private val notice = Regex(
    """^(?:(?:距(?:离|離)?(?:下次)?|下次)?(?:流量)?重置(?:剩余|剩餘|时间|倒计时)?\s*[:：]?\s*[0-9]+\s*[天日小时]|(?:官方?网站?|官網|(?:最新|永久|备用|官网|订阅)(?:网址|地址|域名)|客服|公告|通知|频道|(?:TG|电报|QQ|交流|用户)群?组?)\s*[:：]|官[网網]\s+\S+\.[a-zA-Z]{2,}|(?:如|若)?(?:无法|不能)使用[，, ]*请更新订阅|请(?:及时)?更新订阅|(?:套餐|订阅)?到期(?:时间)?\s*[:：]?\s*(?:永久|长期|不限)|剩余流量\s*[:：]?\s*(?:无限|不限))"""
)

private class Hints(private val header: Quota?) {
    private var used: Long? = null
    private var total: Long? = null
    private var remaining: Long? = null
    private var expires: Long? = null

    fun consume(raw: String): Boolean {
        val label = cleanLabel(raw).dropWhile { !it.isLetterOrDigit() }
        val flow = flowHint.find(label)
        if (flow != null) {
            val parts = flow.groupValues
            val amount = bytes(parts[2], parts[3])
            when (parts[1]) {
                "已用流量", "流量已用" -> used = amount
                "总流量", "總流量", "套餐流量" -> total = amount
                else -> remaining = amount
            }
            if (parts[4].isNotEmpty()) total = bytes(parts[4], parts[5])
            return true
        }
        val date = dateHint.find(label)
        if (date != null) {
            val (y, m, d) = date.destructured
            expires = midnightUtc(y.toInt(), m.toInt(), d.toInt())
            return true
        }
        return notice.containsMatchIn(label)
    }

    private fun bytes(amount: String, unit: String): Long? {
        var n = amount.toDoubleOrNull() ?: return null
        repeat("BKMGTPE".indexOf(unit.first().uppercaseChar())) { n *= 1024 }
        return n.takeIf { it < Long.MAX_VALUE.toDouble() }?.toLong()
    }

    fun quota(): Quota? {
        var u = header?.usedBytes ?: used
        var t = header?.totalBytes ?: total
        val e = header?.expiresAt ?: expires
        remaining?.let { left ->
            // 只给余额时以本次快照为起点，保证 total - used 是服务商给出的余额。
            if (u == null) u = t?.let { (it - left).coerceAtLeast(0) } ?: 0L
            if (t == null && left <= Long.MAX_VALUE - u) t = u + left
        }
        return if (u == null && t == null && e == null) null else Quota(u, t, e)
    }
}

private fun midnightUtc(year: Int, month: Int, day: Int): Long? {
    if (year < 1970 || month !in 1..12) return null
    fun leapDays(y: Int) = y / 4 - y / 100 + y / 400
    val days = intArrayOf(31, 28 + leapDays(year) - leapDays(year - 1), 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
    if (day !in 1..days[month - 1]) return null
    var n = (year - 1970) * 365 + leapDays(year - 1) - leapDays(1969) + day - 1
    for (i in 0 until month - 1) n += days[i]
    return n * 86_400_000L
}

internal fun Quota.exhausted(now: Long) = (expiresAt != null && expiresAt <= now) ||
    (usedBytes != null && totalBytes != null && usedBytes >= totalBytes)

internal fun updateDue(now: Long, updated: Long?, failed: Long?): Boolean {
    if (failed != null && now - failed in 0L until 30 * 60_000L) return false
    return updated == null || now < updated || now - updated >= 12 * 60 * 60_000L
}
