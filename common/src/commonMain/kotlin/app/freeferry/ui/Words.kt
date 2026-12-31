package app.freeferry.ui

import app.freeferry.core.AddResult
import app.freeferry.core.FerryState
import app.freeferry.core.Problem
import app.freeferry.core.Quota
import app.freeferry.core.Source
import app.freeferry.core.Update
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime

/** 界面上会变的话都在这里。 */
internal fun titleOf(state: FerryState) = when (state) {
    is FerryState.Open -> "已连接"
    FerryState.Opening -> "正在连接"
    is FerryState.Retrying -> "正在重连"
    is FerryState.Broken -> "连接失败"
    FerryState.Closed -> "未连接"
}

internal fun wordsOf(problem: Problem) = when (problem) {
    Problem.Unrecognized -> "无法识别，请检查链接是否复制完整"
    Problem.Unreachable -> "链接打不开，请检查网络和链接"
    is Problem.Refused -> "服务商拒绝了请求（${problem.status}），请重新复制链接"
    Problem.Empty -> "订阅里没有节点，请联系服务商"
    is Problem.Unsupported -> "订阅里的 ${problem.count} 个节点暂不支持"
    Problem.TooLarge -> "内容过大，无法添加"
    Problem.CannotSave -> "本机无法保存，下次打开需要重新添加"
    Problem.NoSource -> "还没有订阅"
    Problem.NoPermission -> "未获得系统授权"
    Problem.Revoked -> "已被其他代理应用取代"
    Problem.NoApps -> "还没有选择应用"
    Problem.NoNetwork -> "没有网络连接"
    Problem.NodeDown -> "节点无响应"
    Problem.NodeRefused -> "服务端拒绝了此节点"
    Problem.AllDown -> "所有节点都无响应"
    Problem.NodeRemoved -> "原节点已不在订阅中"
    Problem.NoSystemProxy -> "系统不允许更改代理设置"
    Problem.NoTunnel -> "增强模式未能启动，请重新开启"
    Problem.Expired -> "订阅已到期或流量已用完"
    Problem.Failed -> "无法建立连接"
}

/** 这几种重试也没用，得去别的页改。[page] 是菜单里的第几项。 */
internal class Cure(val page: Int, val action: String)

internal fun cureOf(state: FerryState) = when ((state as? FerryState.Broken)?.problem) {
    Problem.NodeRemoved, Problem.NodeRefused -> Cure(1, "选择节点")
    Problem.NoApps -> Cure(2, "选择应用")
    Problem.NoTunnel -> Cure(2, "重新开启")
    else -> null
}

internal fun nameOf(source: Source) = source.name.ifEmpty { "手动添加的节点" }

internal fun wordsOf(result: AddResult) = when (result) {
    is AddResult.Added -> "已添加 ${result.nodes} 个节点" + if (result.skipped > 0) "，${result.skipped} 个暂不支持" else ""
    is AddResult.Existing -> "这份订阅已添加过，已为你更新"
    is AddResult.Failed -> wordsOf(result.problem)
}

internal fun titleOf(update: Update?) = when (update) {
    is Update.Loading -> "正在下载"
    is Update.Installing -> "正在安装"
    is Update.Failed -> "更新未完成"
    else -> "发现新版本"
}

internal fun wordsOf(update: Update?) = when (update) {
    is Update.Latest -> if (update.checkedAt == null) "" else "已是最新版本"
    Update.Checking -> "正在检查"
    is Update.Found -> "${update.release.version} 可更新"
    is Update.Loading -> "正在下载 ${(update.progress * 100).toInt()}%"
    is Update.Installing -> "正在安装"
    is Update.Failed -> if (update.release == null) "暂时无法检查" else "更新未完成"
    null -> ""
}

internal fun wordsOf(reason: Update.Reason) = when (reason) {
    Update.Reason.Unreachable -> "下载中断，请连接后重试"
    Update.Reason.Untrusted -> "安装包未通过安全校验，已删除"
    Update.Reason.NoSpace -> "存储空间不足"
    Update.Reason.Manual -> "安装包已打开，请将 FreeFerry 拖入「应用程序」"
    Update.Reason.Declined -> "安装已取消"
    Update.Reason.Failed -> "安装未完成，请重试"
}

/** 数字和单位分开给，好用不同的大小。 */
internal class Amount(val number: String, val unit: String)

internal fun rate(bytes: Float) = if (bytes >= MB) Amount(short(bytes / MB), "MB/s") else Amount("${(bytes / KB).roundToInt()}", "KB/s")
internal fun volume(bytes: Float) = if (bytes >= GB) Amount(short(bytes / GB), "GB") else Amount("${(bytes / MB).roundToInt()}", "MB")
internal fun short(value: Float): String {
    val tenths = (value * 10).roundToLong()
    return if (tenths < 1000) "${tenths / 10}.${tenths % 10}" else "${value.roundToLong()}"
}

private const val KB = 1024f
private const val MB = KB * 1024
private const val GB = MB * 1024

internal fun lasted(minutes: Long): String = when {
    minutes < 1 -> "不到 1 分钟"
    minutes < 60 -> "$minutes 分钟"
    minutes < 1440 -> "${minutes / 60} 小时 ${minutes % 60} 分"
    else -> "${minutes / 1440} 天 ${minutes % 1440 / 60} 小时"
}

internal fun nowMs() = Clock.System.now().toEpochMilliseconds()
private fun local(ms: Long): LocalDateTime = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZoneContext.System.currentTimeZone())
internal fun clock(ms: Long) = local(ms).run { "${hour.pad()}:${minute.pad()}" }
private fun Int.pad() = toString().padStart(2, '0')

internal fun dayAndTime(ms: Long): String {
    val at = local(ms)
    return when (local(nowMs()).date.toEpochDays() - at.date.toEpochDays()) {
        0L -> "今天 ${clock(ms)}"
        1L -> "昨天 ${clock(ms)}"
        else -> "${at.month.number} 月 ${at.day} 日"
    }
}

/** 还剩几成流量，0 到 1。不限量或服务商没给就是 null。 */
internal fun Quota.rest(): Float? = totalBytes?.takeIf { it > 0 }?.let { (1f - (usedBytes ?: 0) / it.toFloat()).coerceIn(0f, 1f) }

internal fun leftOf(quota: Quota): String? {
    val bytes = (quota.totalBytes ?: return null) * (quota.rest() ?: return null)
    return if (bytes == 0f) "流量已用完" else "剩余 " + if (bytes >= GB) "${(bytes / GB).roundToLong()} GB" else "${(bytes / MB).roundToLong()} MB"
}

internal fun endOf(quota: Quota): String? = quota.expiresAt?.let { ms ->
    val day = local(ms); val now = local(nowMs())
    when {
        ms <= nowMs() -> "已到期"
        day.year == now.year || day.date.toEpochDays() - now.date.toEpochDays() < 180 -> "${day.month.number} 月 ${day.day} 日到期"
        else -> "${day.year} 年 ${day.month.number} 月到期"
    }
}

/** 「剩余 86 GB，3 月 1 日到期」。服务商没给的就不写。 */
internal fun wordsOf(quota: Quota?): String? = quota?.let { listOfNotNull(leftOf(it), endOf(it)).joinToString("，").ifEmpty { null } }

internal fun wordsOf(source: Source): String = when {
    source.updating -> "正在更新"
    source.problem != null -> wordsOf(source.problem)
    else -> listOfNotNull("${source.nodeCount} 个节点", source.updatedAt?.let { "${dayAndTime(it)} 更新" }).joinToString("，")
}
