package app.freeferry.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.FrameWindowScope
import app.freeferry.ui.Host
import app.freeferry.ui.desk.DeskView
import java.io.File

/** 托盘和菜单里能做的事。 */
internal class Acts(val show: () -> Unit, val close: () -> Unit, val quit: () -> Unit)

/** 标题栏那一条怎么拖动，左边给系统的按钮留多宽。 */
internal class Bar(val lights: Dp = 17.dp, val modifier: Modifier = Modifier, val drag: @Composable (Modifier) -> Unit = {})

/** Mac 和 Windows 不一样的地方。 */
internal interface Shell {
    val core: File
    val home: File
    /** 登录时自动打开的是它。 */
    val app: File

    /** 往后从网页、图标再打开，参数都交给 [arrive]。返回 false＝已经有一份开着，这一份该退了。 */
    fun claim(args: Array<String>, arrive: (Array<String>) -> Unit, quit: () -> Unit): Boolean
    @Composable fun ApplicationScope.Corner(host: Host, open: Boolean, acts: Acts)
    @Composable fun FrameWindowScope.Frame(view: DeskView, full: Boolean, acts: Acts, content: @Composable (Bar) -> Unit)
    fun key(event: KeyEvent, view: DeskView, acts: Acts): Boolean = false
    /** 窗口关了。[trim] 前后各有一轮回收，[forget] 先把系统那边还拿着的放掉。 */
    fun closed() {}
    fun forget() {}
    fun trim()
}
