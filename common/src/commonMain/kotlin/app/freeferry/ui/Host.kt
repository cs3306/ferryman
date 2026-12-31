package app.freeferry.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.freeferry.core.Ferry
import app.freeferry.core.ImportRequest

@Composable
internal fun OnBack(enabled: Boolean, go: () -> Unit) =
    NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = enabled, onBackCompleted = go)

/** 界面要平台帮忙做的事。平台没有的能力是 null，对应的入口就不出现。 */
class Host(
    val ferry: Ferry,
    val version: String,
    val kernel: () -> String,
    /** 连接或断开。要系统授权时由平台先去问。 */
    val toggle: () -> Unit,
    val paste: suspend () -> String?,
    val scan: (suspend () -> String?)? = null,
    val pickFile: (suspend () -> String?)? = null,
    val apps: AppShelf? = null,
    val phone: PhoneDesk? = null,
) {
    /** 从网页点「一键导入」进来的，等用户点头。 */
    var request by mutableStateOf<ImportRequest?>(null)

    /** 应用图标。解一遍就留着，分流页来回进出不用重解。 */
    internal val icons = mutableStateMapOf<String, ImageBitmap>()
}

interface AppShelf {
    suspend fun list(): List<AppEntry>
    suspend fun icon(id: String): ImageBitmap?
}

data class AppEntry(val id: String, val name: String, val system: Boolean)

/** 电视上：出一个二维码，手机扫开网页，把链接发过来。 */
interface PhoneDesk {
    /** [receive] 收到一段文字，加好了返回 null，没加成返回原因。[ended]＝二维码作废了，要换一张。没连局域网返回 null。 */
    suspend fun open(ended: () -> Unit, receive: suspend (String) -> String?): Code?
    fun close()

    class Code(val size: Int, private val dark: (Int, Int) -> Boolean) {
        operator fun get(x: Int, y: Int) = dark(x, y)
    }
}
