package app.freeferry.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * 界面和后端之间只有这一份接口。安卓的实现是 AndroidFerry，电脑的是 DesktopFerry。
 * 后端只给事实和原因，不给成句的话，文案由界面写。
 */
interface Ferry {
    val state: StateFlow<FerryState>
    val sources: StateFlow<List<Source>>

    /** 按订阅的先后、订阅里原来的顺序排。 */
    val nodes: StateFlow<List<Node>>

    /** 没测过的节点不在里面。单独放，测速时整张列表不用重排。 */
    val delays: StateFlow<Map<String, Delay>>
    val settings: StateFlow<Settings>

    /** 正在用的节点。没连时是下一次会用的那个，一个节点都没有才是 null。 */
    val current: StateFlow<String?>
    val exitIp: StateFlow<String?>
    val usedToday: StateFlow<Long>
    val band: StateFlow<Band>

    /** 每秒一次，只在有人看的时候才算。 */
    val speed: Flow<Speed>

    fun open()
    fun close()

    /** null＝自动选择。已连接时立刻换过去。 */
    fun choose(nodeId: String?)
    fun setFavorite(nodeId: String, on: Boolean)

    fun setBypassChina(on: Boolean)
    fun setApps(mode: AppMode, packages: Set<String>)
    fun setOpenOnBoot(on: Boolean)

    /** 只有电脑版有，手机和电视上是 null。 */
    val desk: Desk? get() = null

    /** 不归应用自己升级的（应用商店装的、没填发布地址的）是 null。 */
    val updates: Updates? get() = null

    /** [input] 是网址、订阅正文、单个或多个节点链接、一键导入链接都行。第一份加好后自动测一遍延迟。 */
    suspend fun add(input: String, name: String? = null): AddResult

    /** 返回 null＝更新成功。失败时原来的节点照旧能用。 */
    suspend fun update(sourceId: String): Problem?
    fun rename(sourceId: String, name: String)
    fun remove(sourceId: String)

    /** 挂起到测完，取消就停。同时只跑一轮。 */
    suspend fun testDelays()

    /** 只测当前节点。 */
    suspend fun testBand()
}

/** 电脑上怎么接管网络。 */
interface Desk {
    /** 本机代理端口，HTTP 和 SOCKS5 同一个。没连上是 null。 */
    val port: StateFlow<Int?>

    /** 连着但系统代理没设成时说明原因，平时是 null。 */
    val problem: StateFlow<Problem?>

    /** 让系统和浏览器走代理。关掉后只剩本机端口，给会自己填代理的软件用。 */
    fun setSystemProxy(on: Boolean)

    /** 增强模式要用的系统组件装好了没有。 */
    val helper: StateFlow<Boolean>

    /**
     * 增强模式：接管这台电脑上所有应用的流量，这时不再设系统代理。
     * 第一次开要装系统组件，系统会问开机密码。返回 null＝已生效或已关掉，点了取消返回 [Problem.NoPermission]，设置都不变。
     */
    suspend fun setTunnel(on: Boolean): Problem?

    /** 卸掉系统组件，增强模式跟着关掉。也要问一次密码，返回值同上。 */
    suspend fun removeHelper(): Problem?
}

/** [name] 已去掉开头的国旗符号。[region] 是两位大写地区代码，从名字里认，认不出就是 null。 */
data class Node(
    val id: String,
    val sourceId: String,
    val name: String,
    val region: String?,
    val protocol: String,
)

sealed interface Delay {
    data object Testing : Delay
    data class Ms(val value: Int) : Delay
    data object Timeout : Delay

    /** 服务端有回应，但不认这个节点。 */
    data object Refused : Delay
}

/** 一份订阅，或者一次贴进来的几个节点（那种没有网址，不能更新）。 */
data class Source(
    val id: String,
    /** 用户起的、服务商给的、网址的域名，依次取。直接贴进来的节点可能是空的。 */
    val name: String,
    val updatable: Boolean,
    val nodeCount: Int,
    /** 认得出是节点，但现在用不了的个数。 */
    val skipped: Int,
    val quota: Quota?,
    val updatedAt: Long?,
    val updating: Boolean,
    /** 上一次更新失败的原因，成功后清空。 */
    val problem: Problem?,
)

/** 服务商没给的就是 null。 */
data class Quota(val usedBytes: Long?, val totalBytes: Long?, val expiresAt: Long?)

sealed interface AddResult {
    data class Added(val sourceId: String, val nodes: Int, val skipped: Int) : AddResult

    /** 这份网址早就加过，已经顺手更新了一遍。 */
    data class Existing(val sourceId: String) : AddResult
    data class Failed(val problem: Problem) : AddResult
}

/** 出问题的原因。界面照着它写一句人话和下一步。 */
sealed interface Problem {
    // 添加、更新订阅
    data object Unrecognized : Problem
    data object Unreachable : Problem
    data class Refused(val status: Int) : Problem
    data object Empty : Problem
    data class Unsupported(val count: Int) : Problem
    data object TooLarge : Problem
    data object CannotSave : Problem

    // 连接
    data object NoSource : Problem
    data object NoPermission : Problem
    data object Revoked : Problem
    data object NoApps : Problem
    data object NoNetwork : Problem

    /** 电脑版：连上了，但系统代理没设成（被管理策略锁住、没有权限）。 */
    data object NoSystemProxy : Problem

    /** 电脑版：增强模式没能接管网络，系统组件不见了或者坏了。 */
    data object NoTunnel : Problem
    data object NodeDown : Problem
    data object NodeRefused : Problem
    data object AllDown : Problem
    data object NodeRemoved : Problem
    data object Expired : Problem
    data object Failed : Problem
}

sealed interface FerryState {
    data object Closed : FerryState
    data object Opening : FerryState
    data class Open(val since: Long) : FerryState
    data class Retrying(val attempt: Int) : FerryState
    data class Broken(val problem: Problem) : FerryState
}

enum class AppMode { All, Only, Except }

data class Settings(
    /** null＝自动选择。 */
    val choice: String? = null,
    val favorites: Set<String> = emptySet(),
    val bypassChina: Boolean = true,
    val appMode: AppMode = AppMode.All,
    val apps: Set<String> = emptySet(),
    val openOnBoot: Boolean = false,
    /** 只有电脑版看它。 */
    val systemProxy: Boolean = true,
    /** 增强模式，只有电脑版看它。 */
    val tunnel: Boolean = false,
)

/** 每秒字节数。 */
data class Speed(val down: Long, val up: Long)

sealed interface Band {
    data object Idle : Band
    data class Running(val mbps: Float, val progress: Float) : Band
    data class Done(val nodeId: String, val mbps: Float) : Band
    data object Failed : Band
}

/** 从网页一键导入来的请求。先问过用户，再拿 [input] 去 [Ferry.add]。 */
data class ImportRequest(val input: String, val name: String?) {
    /** 网址就是凭据，不能跟着日志或异常漏出去。 */
    override fun toString() = "ImportRequest"
}
