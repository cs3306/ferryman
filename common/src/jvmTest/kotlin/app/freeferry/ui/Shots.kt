package app.freeferry.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.freeferry.core.AddResult
import app.freeferry.core.AppMode
import app.freeferry.core.Band
import app.freeferry.core.Delay
import app.freeferry.core.Desk
import app.freeferry.core.Ferry
import app.freeferry.core.FerryState
import app.freeferry.core.ImportRequest
import app.freeferry.core.Node
import app.freeferry.core.Problem
import app.freeferry.core.Quota
import app.freeferry.core.Release
import app.freeferry.core.Settings
import app.freeferry.core.Source
import app.freeferry.core.Speed
import app.freeferry.core.Update
import app.freeferry.core.Updates
import app.freeferry.ui.desk.CornerMenu
import app.freeferry.ui.desk.DeskApp
import app.freeferry.ui.desk.DeskView
import app.freeferry.ui.touch.ScanScreen
import app.freeferry.ui.touch.TouchApp
import app.freeferry.ui.tv.TvApp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import org.jetbrains.skia.EncodedImageFormat

/** 名字、数字、地址全是编的，界面是真的。 */
private val NODES = listOf(
    Triple("香港 01", "HK", 38), Triple("香港 02", "HK", 45), Triple("台湾 01", "TW", 42), Triple("日本 01", "JP", 56), Triple("日本 02", "JP", 61),
    Triple("新加坡 01", "SG", 68), Triple("韩国 01", "KR", 74), Triple("美国 西部", "US", 142), Triple("英国 01", "GB", 206), Triple("德国 01", "DE", 0),
).mapIndexed { i, (name, region, _) -> Node("n$i", if (i < 8) "s1" else "s2", name, region, "VLESS") } + Node("n10", "s2", "未知节点", null, "AnyTLS")
private val DELAYS = mapOf(0 to 38, 1 to 45, 2 to 42, 3 to 56, 4 to 61, 5 to 68, 6 to 74, 7 to 142, 8 to 206).entries.associate { (i, ms) -> "n$i" to Delay.Ms(ms) } + ("n9" to Delay.Refused)
private val DOWN = listOf(17, 19, 18, 24, 23, 31, 49, 61, 64, 72, 69, 57, 55, 45, 27, 19, 20, 33, 39, 37, 43, 72, 80, 93, 88, 81, 83, 74, 67, 76)
private val SPEEDS = List(60) { i -> val d = (DOWN[i / 2] + DOWN[minOf((i + 1) / 2, 29)]) / 2; Speed(d * 58_000L, (d % 23 + 6) * 9_000L) }

private class Fake(state: FerryState, full: Boolean, mode: AppMode, band: Band, computer: Boolean = false, update: Update = Update.Latest(nowMs())) : Ferry {
    override val updates = object : Updates {
        override val state = MutableStateFlow(update)
        override val auto = MutableStateFlow(true)
        override fun setAuto(on: Boolean) {}
        override fun check() {}
        override fun install() {}
        override fun cancel() {}
        override fun later() {}
    }
    override val desk = if (!computer) null else object : Desk {
        override val port = MutableStateFlow(if (state is FerryState.Open) 7899 else null)
        override val problem = MutableStateFlow<Problem?>(null)
        override fun setSystemProxy(on: Boolean) {}
        override val helper = MutableStateFlow(true)
        override suspend fun setTunnel(on: Boolean): Problem? = null
        override suspend fun removeHelper(): Problem? = null
    }
    override val state = MutableStateFlow(state)
    override val sources = MutableStateFlow(if (!full) emptyList() else listOf(
        Source("s1", "示例订阅", true, 8, 0, Quota(14L shl 30, 100L shl 30, nowMs() + 61L * 86_400_000), nowMs() - 3_600_000, false, null),
        Source("s2", "备用订阅", true, 3, 2, null, nowMs() - 30L * 3_600_000, false, Problem.Unreachable),
    ))
    override val nodes = MutableStateFlow(if (full) NODES else emptyList())
    override val delays = MutableStateFlow<Map<String, Delay>>(DELAYS)
    override val settings = MutableStateFlow(Settings(null, setOf("n0", "n3"), true, mode, setOf("a0", "a1", "a4"), true))
    override val current = MutableStateFlow(if (full) "n0" else null)
    override val exitIp = MutableStateFlow(if (state is FerryState.Open) "203.0.113.24" else null)
    override val usedToday = MutableStateFlow(if (full) 1_932_735_283L else 0L)
    override val band = MutableStateFlow(band)
    override val speed = flow { SPEEDS.forEach { emit(it) }; awaitCancellation() }
    override fun open() {}
    override fun close() {}
    override fun choose(nodeId: String?) {}
    override fun setFavorite(nodeId: String, on: Boolean) {}
    override fun setBypassChina(on: Boolean) {}
    override fun setApps(mode: AppMode, packages: Set<String>) {}
    override fun setOpenOnBoot(on: Boolean) {}
    override suspend fun add(input: String, name: String?) = AddResult.Added("s1", 8, 0)
    override suspend fun update(sourceId: String): Problem? = null
    override fun rename(sourceId: String, name: String) {}
    override fun remove(sourceId: String) {}
    override suspend fun testDelays() {}
    override suspend fun testBand() {}
}

private val APPS = object : AppShelf {
    private val made = listOf("浏览器" to 0x4C8BF5, "视频" to 0xE5484D, "音乐" to 0x30A46C, "地图" to 0xF5A524, "相册" to 0x8E4EC6, "邮件" to 0x0091FF, "阅读" to 0xAD7F58, "天气" to 0x05A2C2, "日历" to 0xE54666)
    override suspend fun list() = made.mapIndexed { i, (name, _) -> AppEntry("a$i", name, false) }
    override suspend fun icon(id: String): ImageBitmap {
        val at = made[id.drop(1).toInt()].second
        return ImageBitmap(96, 96).also { androidx.compose.ui.graphics.Canvas(it).drawRect(0f, 0f, 96f, 96f, androidx.compose.ui.graphics.Paint().apply { color = Color(0xFF000000.toInt() or at) }) }
    }
}

private fun host(state: FerryState, full: Boolean = true, mode: AppMode = AppMode.Only, band: Band = Band.Idle, update: Update = Update.Latest(nowMs())) =
    Host(Fake(state, full, mode, band, update = update), "1.0.0", { "Xray 26.12.22, mihomo 1.19.36" }, {}, { "" }, { null }, { null }, APPS, DESK)

private val DESK = object : PhoneDesk {
    override suspend fun open(ended: () -> Unit, receive: suspend (String) -> String?): PhoneDesk.Code {
        val code = QRCodeWriter().encode("http://192.0.2.10:8787/example", BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
        return PhoneDesk.Code(code.width) { x, y -> code[x, y] }
    }
    override fun close() {}
}

private val NEW = Release("1.1.0", listOf("新增 WireGuard 节点", "切换节点更快，断线后恢复更及时", "修复部分订阅无法识别的问题"), "27.1.5", "1.19.40", 68L shl 20)

/** 画布大小、密度、要按哪儿。 */
private class Shot(val name: String, val w: Int, val h: Int, val density: Float, val host: Host, val taps: List<Pair<Float, Float>> = emptyList(), val keys: String = "", val content: @Composable (Host) -> Unit)

private fun shots(): List<Shot> {
    val open = FerryState.Open(nowMs() - 134 * 60_000L)
    val touch: @Composable (Host) -> Unit = { TouchApp(it) }
    val tabY = 852 - 14 - 31f; fun tab(i: Int) = (18 + 357 * (i + .5f) / 4) to tabY
    fun phone(name: String, host: Host, vararg taps: Pair<Float, Float>) = Shot(name, 393, 852, 2f, host, taps.toList(), content = touch)
    fun wideTab(i: Int) = (42 + 462 * (i + .5f) / 4) to 74f
    fun pad(name: String, host: Host, vararg taps: Pair<Float, Float>) = Shot(name, 1280, 800, 1.5f, host, taps.toList(), content = touch)
    fun mac(name: String, state: FerryState = open, full: Boolean = true, page: Int = 0, side: Boolean = true, w: Int = 1092, h: Int = 688, lights: Dp = 84.dp, update: Update = Update.Latest(nowMs()), vararg taps: Pair<Float, Float>) =
        Shot(name, w, h, 2f, Host(Fake(state, full, AppMode.All, Band.Idle, true, update), "1.0.0", { "Xray 26.12.22, mihomo 1.19.36" }, {}, { "" }, null, { null }), taps.toList()) { DeskApp(it, DeskView().apply { this.page = page; this.side = side }, lights) }
    /** 遥控器：u 上 d 下 l 左 r 右 o 确认。 */
    fun tv(name: String, host: Host, keys: String = "") = Shot(name, 960, 540, 2f, host, keys = keys) { TvApp(it) }
    return listOf(
        tv("v1-on", host(open)), tv("v1-card", host(open), "r"), tv("v1-start", host(FerryState.Closed, false)), tv("v1-fail", host(FerryState.Broken(Problem.NodeRefused))),
        tv("v2-nodes", host(open), "urdddd"), tv("v2-menu", host(open), "ur"), tv("v3-route", host(open), "urrdrr"),
        tv("v4-settings", host(open), "urrrd"), tv("v4-band", host(open, band = Band.Done("n0", 312.4f)), "urrrdr"), tv("v4-manage", host(open), "urrrdo"),
        tv("v4-about", host(open), "urrrdddddo"), tv("v5-add", host(FerryState.Closed, false), "o"), tv("v5-type", host(FerryState.Closed, false), "oo"),
        phone("p1-start", host(FerryState.Closed, false)),
        phone("p2-add", host(FerryState.Closed, false), 196f to 590f),
        phone("p3-on", host(open)), phone("p3-off", host(FerryState.Closed)), phone("p3-wait", host(FerryState.Opening)),
        phone("p3-retry", host(FerryState.Retrying(2))), phone("p3-fail", host(FerryState.Broken(Problem.NodeRefused))),
        phone("p4-nodes", host(open), tab(1)), phone("p5-route", host(open), tab(2)), phone("p5-route-all", host(open, mode = AppMode.All), tab(2)),
        phone("p6-settings", host(open), tab(3)), phone("p6-manage", host(open), tab(3), 150f to 100f),
        phone("p7-import", host(open).apply { request = ImportRequest("https://example.com/sub?token=x", null) }),
        phone("p8-band", host(open, band = Band.Done("n0", 312.4f)), tab(3), 150f to 427f),
        Shot("p8-scan", 393, 852, 2f, host(open)) { ScanScreen("将二维码放入框内", {}, {}) { Box(it.background(Color(0xFF6B7F7B))) } },
        Shot("p9-small", 360, 640, 2f, host(open), content = touch),
        pad("t1-on", host(open)), pad("t1-start", host(FerryState.Closed, false)), pad("t2-nodes", host(open), wideTab(1)), pad("t3-route", host(open), wideTab(2)),
        pad("t4-settings", host(open), wideTab(3)), pad("t5-add", host(FerryState.Closed, false), 920f to 460f),
        mac("m1-on"), mac("m1-off", FerryState.Closed), mac("m1-wait", FerryState.Opening), mac("m1-fail", FerryState.Broken(Problem.NodeRefused)), mac("m1-start", FerryState.Closed, false),
        mac("m1-small", w = 900, h = 600), mac("m1-big", w = 1680, h = 1000), mac("m1-fold", side = false),
        mac("m2-nodes", page = 1), mac("m3-route", page = 2), mac("m4-settings", page = 3), mac("m5-add", FerryState.Closed, false, taps = arrayOf(850f to 400f)), mac("m6-manage", taps = arrayOf(80f to 610f)),
        mac("w1-on", lights = 17.dp), mac("w1-fold", side = false, lights = 17.dp), mac("w3-route", page = 2, lights = 17.dp),
        Shot("w2-menu", 252, 200, 2f, host(open)) { CornerMenu(it, true, {}, {}) {} }, Shot("w2-menu-off", 252, 200, 2f, host(FerryState.Closed)) { CornerMenu(it, false, {}, {}) {} },
        phone("u1-new", host(open, update = Update.Found(NEW, true))), phone("u2-load", host(open, update = Update.Loading(NEW, .42f)), tab(3), 150f to 508f, 196f to 418f),
        phone("u3-fail", host(open, update = Update.Failed(NEW, Update.Reason.Unreachable)), tab(3), 150f to 508f, 196f to 418f), phone("u4-about", host(open), tab(3), 150f to 508f), phone("u5-badge", host(open, update = Update.Found(NEW, false)), tab(3)),
        pad("u6-new", host(open, update = Update.Found(NEW, true))), mac("u7-new", update = Update.Found(NEW, true)), mac("u7-badge", page = 3, update = Update.Found(NEW, false)), mac("u7-about", page = 3, taps = arrayOf(640f to 505f)),
        tv("u8-new", host(open, update = Update.Found(NEW, true))), tv("u8-load", host(open, update = Update.Loading(NEW, .42f)), "urrrdddddoo"), tv("u8-about", host(open), "urrrdddddo"), tv("u8-badge", host(open, update = Update.Found(NEW, false)), "urrrddddd"),
        Shot("u9-small", 320, 568, 2f, host(open, update = Update.Found(NEW, true)), content = touch), Shot("u9-tall", 800, 1280, 1f, host(open, update = Update.Found(NEW, true)), content = touch), Shot("u9-land", 852, 393, 2f, host(open, update = Update.Found(NEW, true)), content = touch),
        Shot("t6-tall", 800, 1280, 1.5f, host(open), content = touch),
    )
}

@OptIn(InternalComposeUiApi::class)
fun main(args: Array<String>) {
    val out = File(args[0]).apply { mkdirs() }
    val only = args.drop(1)
    for (shot in shots().filter { shot -> only.isEmpty() || only.any(shot.name::startsWith) }) {
        onWindows = shot.name.startsWith("w")
        lateinit var focus: FocusManager
        val scene = ImageComposeScene((shot.w * shot.density).toInt(), (shot.h * shot.density).toInt(), Density(shot.density)) { focus = LocalFocusManager.current; WithFonts { shot.content(shot.host) } }
        var now = 0L
        // 图和字是后台读的，留一点真时间
        fun run(ms: Int) { repeat(ms / 40) { scene.render(now); now += 40_000_000; Thread.sleep(4) } }
        run(2400)
        // 新版提醒过一秒多才弹，按真时间算
        if (shot.name[0] == 'u' && shot.taps.isEmpty()) { Thread.sleep(1_300); run(800) }
        for ((x, y) in shot.taps) {
            val at = Offset(x, y) * shot.density
            scene.sendPointerEvent(PointerEventType.Press, at); run(80); scene.sendPointerEvent(PointerEventType.Release, at); run(1600)
        }
        for (key in shot.keys) {
            val (code, way) = when (key) {
                'u' -> Key.DirectionUp to FocusDirection.Up; 'd' -> Key.DirectionDown to FocusDirection.Down
                'l' -> Key.DirectionLeft to FocusDirection.Left; 'r' -> Key.DirectionRight to FocusDirection.Right; else -> Key.DirectionCenter to null
            }
            // 桌面上方向键不管焦点，照安卓的做法补上：没人要这个键，就把焦点挪过去
            if (!scene.sendKeyEvent(KeyEvent(code, KeyEventType.KeyDown)) && way != null) focus.moveFocus(way)
            run(40); scene.sendKeyEvent(KeyEvent(code, KeyEventType.KeyUp)); run(360)
        }
        if (shot.keys.isNotEmpty()) run(1000)
        File(out, "${shot.name}.png").writeBytes(checkNotNull(scene.render(now).encodeToData(EncodedImageFormat.PNG)).bytes)
        scene.close()
        println(shot.name)
    }
}
