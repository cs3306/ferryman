package app.freeferry.ui.tv

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.core.AppMode
import app.freeferry.ui.Host
import app.freeferry.ui.Ink
import app.freeferry.ui.InkSoft
import app.freeferry.ui.Ring
import app.freeferry.ui.Soft
import app.freeferry.ui.Switch
import app.freeferry.ui.Tick
import app.freeferry.ui.Txt
import app.freeferry.ui.White
import app.freeferry.ui.modes
import app.freeferry.ui.noteOf
import app.freeferry.ui.rememberPicks

@Composable
internal fun RoutePage(host: Host, tint: Color, first: FocusRequester) = Box(Modifier.fillMaxSize()) {
    val settings by host.ferry.settings.collectAsState()
    Column(Modifier.offset(48.dp, 98.dp).width(270.dp), Arrangement.spacedBy(10.dp)) {
        Pick("中国大陆网站直连", "国内网站和应用不经过代理", null, first, { Switch(settings.bypassChina, 38.dp, 23.dp) }) { host.ferry.setBypassChina(!settings.bypassChina) }
        Txt("代理模式", 18.sp, Modifier.padding(top = 14.dp, bottom = 2.dp), weight = 630)
        for ((mode, title, note) in modes) {
            val on = mode == settings.appMode
            Pick(title, note, tint.takeIf { on }, null, { focused ->
                if (on) Tick(18.dp, if (focused) Deep else tint, if (focused) White else Color(0xFF0C372D)) else Ring(18.dp, if (focused) Color(0x400A201C) else Color(0x55E4FFFC))
            }) { host.ferry.setApps(mode, settings.apps) }
        }
    }
    val picks = rememberPicks(host, settings) ?: return@Box
    val all = settings.appMode == AppMode.All
    Row(Modifier.offset(359.dp, 98.dp), Arrangement.spacedBy(11.dp), Alignment.CenterVertically) {
        Txt("应用", 18.sp, weight = 630)
        Txt(noteOf(settings, picks), 13.sp, color = Soft)
    }
    LazyVerticalGrid(
        GridCells.Fixed(4), Modifier.offset(345.dp, 123.dp).width(581.dp).height(417.dp).graphicsLayer { alpha = if (all) .35f else 1f },
        contentPadding = PaddingValues(14.dp, 14.dp, 14.dp, 40.dp), horizontalArrangement = Arrangement.spacedBy(13.dp), verticalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        items(picks.apps, { it.id }, contentType = { 1 }) { app ->
            val on = app.id in settings.apps && !all
            Tile({ picks.flip(app, settings) }, Modifier.height(114.dp), enabled = !all, lit = tint.takeIf { on }, grow = 1.065f) { focused ->
                Column(Modifier.fillMaxSize().padding(horizontal = 8.dp), Arrangement.spacedBy(9.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                    Box(Modifier.size(50.dp).clip(RoundedCornerShape(27))) { picks.icons[app.id]?.let { Image(it, null, Modifier.fillMaxSize(), alpha = if (on || focused) 1f else .82f) } }
                    Txt(app.name, 13.5.sp, Modifier.fillMaxWidth(), if (focused) Ink else White, if (focused) 630 else 500, TextAlign.Center)
                }
                if (on) Tick(16.dp, if (focused) Deep else tint, if (focused) White else Color(0xFF0C372D), Modifier.align(Alignment.TopEnd).padding(9.dp).size(16.dp))
            }
        }
    }
}

@Composable
private fun Pick(title: String, note: String, lit: Color?, focus: FocusRequester?, end: @Composable (Boolean) -> Unit, onClick: () -> Unit) =
    Tile(onClick, Modifier.fillMaxWidth().height(72.dp), focus, lit = lit) { focused ->
        Row(Modifier.fillMaxSize().padding(horizontal = 18.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Txt(title, 16.sp, color = if (focused) Ink else White, weight = 540)
                Txt(note, 12.5.sp, Modifier.padding(top = 2.dp), if (focused) InkSoft else Soft)
            }
            end(focused)
        }
    }
