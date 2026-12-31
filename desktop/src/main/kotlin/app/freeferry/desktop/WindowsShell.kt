package app.freeferry.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.FrameWindowScope
import app.freeferry.core.Instance
import app.freeferry.ui.Host
import app.freeferry.ui.desk.DeskView
import com.jetbrains.JBR
import com.jetbrains.WindowDecorations.CustomTitleBar
import java.awt.Image
import java.awt.MouseInfo
import java.awt.Point
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BaseMultiResolutionImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.system.exitProcess
import kotlinx.coroutines.delay

internal class WindowsShell : Shell {
    private val launcher = System.getProperty("jpackage.app-path")?.let(::File)
    override val core = launcher?.resolveSibling("freeferry-core.exe") ?: File(System.getProperty("freeferry.core"))
    override val app = launcher ?: core
    override val home = File(System.getenv("LOCALAPPDATA") ?: "${System.getProperty("user.home")}\\AppData\\Local", "FreeFerry")
    private var icon: TrayIcon? = null

    init { WinKit.introduce() }

    override fun claim(args: Array<String>, arrive: (Array<String>) -> Unit, quit: () -> Unit): Boolean {
        // 刚被点开的这一份才有资格把窗口叫到最前，先把资格让出去
        WinKit.letOthersComeForward()
        // 安装和卸载时用 --quit 请开着的那一份退出
        return Instance.claim(home, args) { words -> if ("--quit" in words) { quit(); exitProcess(0) } else arrive(words) } && "--quit" !in args
    }

    @Composable
    override fun ApplicationScope.Corner(host: Host, open: Boolean, acts: Acts) {
        var menu by remember { mutableStateOf<Point?>(null) }
        val tray = remember {
            TrayIcon(boat(open)).apply {
                isImageAutoSize = true
                addMouseListener(object : MouseAdapter() {
                    override fun mouseReleased(e: MouseEvent) { if (e.button == MouseEvent.BUTTON1) acts.show() else menu = MouseInfo.getPointerInfo().location }
                })
            }
        }
        LaunchedEffect(Unit) {
            // 刚登录时任务栏可能还没好
            while (runCatching { SystemTray.getSystemTray().add(tray) }.isFailure) delay(2_000)
            icon = tray
        }
        DisposableEffect(Unit) { onDispose { SystemTray.getSystemTray().remove(tray) } }
        LaunchedEffect(open) { tray.image = boat(open); tray.toolTip = if (open) "FreeFerry，已连接" else "FreeFerry，未连接" }
        menu?.let { TrayMenu(it, host, open, acts) { menu = null } }
    }

    @Composable
    override fun FrameWindowScope.Frame(view: DeskView, full: Boolean, acts: Acts, content: @Composable (Bar) -> Unit) {
        // 界面铺到标题栏里，最小化、最大化、关闭还是系统自己的
        val title = remember {
            window.iconImages = ICONS
            WinKit.dress(window.windowHandle)
            JBR.getWindowDecorations()?.run {
                createCustomTitleBar().also { it.height = 56f; it.putProperty("controls.dark", true); setCustomTitleBar(window, it) }
            }
        }
        content(if (title == null) Bar() else Bar(modifier = Modifier.drags(title)))
    }

    override fun key(event: KeyEvent, view: DeskView, acts: Acts): Boolean {
        if (!event.isCtrlPressed || event.type != KeyEventType.KeyDown) return false
        when (event.key) {
            Key.One -> view.page = 0
            Key.Two -> view.page = 1
            Key.Three -> view.page = 2
            Key.Comma -> view.page = 3
            Key.B -> view.side = !view.side
            Key.W -> acts.close()
            else -> return false
        }
        return true
    }

    override fun closed() {
        if (runCatching { File(home, "hinted").createNewFile() }.getOrDefault(false))
            icon?.displayMessage("FreeFerry 仍在后台运行", "任务栏右侧的小船图标，左键打开，右键可以断开和退出。", TrayIcon.MessageType.NONE)
    }

    override fun trim() = WinKit.trim()
}

/** 标题栏上没人要的地方拖动窗口，按钮照样能点。 */
private fun Modifier.drags(title: CustomTitleBar) = pointerInput(title) {
    awaitPointerEventScope {
        var held = false
        while (true) {
            val event = awaitPointerEvent()
            val taken = event.changes.any { it.isConsumed }
            if (event.type == PointerEventType.Press) held = taken
            title.forceHitTest(held || taken)
            if (event.type == PointerEventType.Release) held = false
        }
    }
}

private val ICONS by lazy { listOf(16, 20, 24, 32, 48, 64, 256).map { ImageIO.read(WindowsShell::class.java.getResource("/icon/$it.png")) } }

/** 托盘上的纸船，深浅两种任务栏上都看得清。没连接时是灰的。 */
private fun boat(open: Boolean): Image {
    val colors = if (open) listOf(0xFFFFE9BD, 0xFFE8B768, 0xFF5FE0B0, 0xFF1FA67C) else listOf(0xFFB9C4C3, 0xFF97A4A3, 0xFFA9B6B4, 0xFF82908E)
    val paths = listOf(Paper.sailLeft, Paper.sailRight, Paper.hullLeft, Paper.hullRight)
    return BaseMultiResolutionImage(*IntArray(5) { listOf(16, 20, 24, 32, 48)[it] }.map { side ->
        val image = ImageBitmap(side, side)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(side.toFloat(), side.toFloat())) {
            scale(side / 24f, Offset.Zero) { paths.forEachIndexed { i, path -> drawPath(path, Color(colors[i])) } }
        }
        image.toAwtImage()
    }.toTypedArray())
}
