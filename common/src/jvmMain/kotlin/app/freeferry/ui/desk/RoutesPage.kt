package app.freeferry.ui.desk

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.ui.Glyph
import app.freeferry.ui.Host
import app.freeferry.ui.Soft
import app.freeferry.ui.Switch
import app.freeferry.ui.Txt
import app.freeferry.ui.card
import app.freeferry.ui.onWindows
import app.freeferry.ui.touch.Entry
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

/** 电脑上不按应用分流，这一页是访问规则和接入方式。 */
@Composable
internal fun RoutesPage(host: Host, tint: Color, room: PaddingValues, tell: (String) -> Unit) {
    val ferry = host.ferry
    val settings by ferry.settings.collectAsState()
    val port by checkNotNull(ferry.desk).port.collectAsState()
    fun copy(text: String) { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null); tell("已$COPY") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(room)) {
        Txt("访问规则", 18.sp, Modifier.padding(start = 3.dp, bottom = 12.dp), weight = 630)
        Column(Modifier.card(22.dp)) {
            Entry(Glyph.Split, "中国大陆网站直连", tint, "国内网站和应用不经过代理", end = { Switch(settings.bypassChina, 39.dp) }) { ferry.setBypassChina(!settings.bypassChina) }
        }
        Txt("接入方式", 18.sp, Modifier.padding(start = 3.dp, top = 24.dp, bottom = 12.dp), weight = 630)
        Column(Modifier.card(22.dp)) {
            SystemProxy(ferry, tint)
            if (!onWindows) Tunnel(host, tint, true, tell)
            val at = port?.let { "127.0.0.1:$it" }
            Entry(Glyph.Link, "本机端口", tint, if (at == null) "连接后可用，支持 HTTP 和 SOCKS5" else "$at，支持 HTTP 和 SOCKS5", true, end = { if (at != null) Txt(COPY, 14.sp, color = tint, weight = 540) }) { at?.let(::copy) }
            Entry(Glyph.Terminal, "终端命令", tint, if (onWindows) "让当前 PowerShell 窗口走代理" else "让当前终端窗口走代理", true, end = { if (at != null) Txt(COPY, 14.sp, color = tint, weight = 540) else Txt("连接后可用", 14.sp, color = Soft) }) {
                at?.let { copy(if (onWindows) "\$env:http_proxy='http://$it'; \$env:https_proxy='http://$it'; \$env:all_proxy='socks5://$it'" else "export http_proxy=http://$it https_proxy=http://$it all_proxy=socks5://$it") }
            }
            RemoveHelper(host, tint, tell)
        }
    }
}

/** 两个系统各自的叫法。 */
private val COPY get() = if (onWindows) "复制" else "拷贝"
