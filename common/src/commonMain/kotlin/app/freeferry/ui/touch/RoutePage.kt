package app.freeferry.ui.touch

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeferry.core.AppMode
import app.freeferry.ui.Glyph
import app.freeferry.ui.Host
import app.freeferry.ui.Ring
import app.freeferry.ui.Soft
import app.freeferry.ui.Switch
import app.freeferry.ui.Tick
import app.freeferry.ui.Txt
import app.freeferry.ui.card
import app.freeferry.ui.glass
import app.freeferry.ui.modes
import app.freeferry.ui.noteOf
import app.freeferry.ui.rememberPicks
import app.freeferry.ui.topLine

@Composable
internal fun RoutePage(host: Host, tint: Color, wide: Boolean, room: PaddingValues) {
    val settings by host.ferry.settings.collectAsState()
    val picks = rememberPicks(host, settings)
    val find = rememberTextFieldState()
    val haptic = LocalHapticFeedback.current
    val all = settings.appMode == AppMode.All
    val key = find.text.toString().trim()
    val shown = picks?.apps.orEmpty().filter { all || key.isEmpty() || it.name.contains(key, true) || it.id.contains(key, true) }
    val full: androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
    LazyVerticalGrid(
        GridCells.Fixed(if (wide) 4 else 3), Modifier.fillMaxSize(), contentPadding = PaddingValues(top = room.calculateTopPadding(), bottom = room.calculateBottomPadding()),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("bypass", full) {
            Box(Modifier.card(22.dp)) {
                Entry(Glyph.Globe, "中国大陆网站直连", tint, "国内网站和应用不经过代理", end = { Switch(settings.bypassChina, 50.dp, 30.dp) }) {
                    haptic.performHapticFeedback(HapticFeedbackType.ToggleOn); host.ferry.setBypassChina(!settings.bypassChina)
                }
            }
        }
        if (picks == null) return@LazyVerticalGrid
        item("modes", full) {
            Column {
                Txt("代理模式", if (wide) 21.sp else 18.sp, Modifier.padding(start = 3.dp, top = 11.dp, bottom = 12.dp), weight = 630)
                Column(Modifier.card(22.dp)) {
                    modes.forEachIndexed { i, (mode, title, note) ->
                        val on = mode == settings.appMode
                        val wash = tint.copy(alpha = if (on) .13f else 0f)
                        Press({ haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); host.ferry.setApps(mode, settings.apps) }, Modifier.fillMaxWidth().drawBehind { drawRect(Brush.horizontalGradient(listOf(wash, wash.copy(alpha = wash.alpha * .3f)))) }.topLine(18.dp, 18.dp, i > 0 && !on && modes[i - 1].first != settings.appMode), shrink = .99f) {
                            Row(Modifier.fillMaxWidth().height(62.dp).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Txt(title, 16.5.sp, weight = if (on) 590 else 500)
                                    Txt(note, 13.sp, Modifier.padding(top = 1.dp), Soft)
                                }
                                if (on) Tick(22.dp, tint, Color(0xFF0C372D)) else Ring(22.dp, Color(0x65E4FFFC))
                            }
                        }
                    }
                }
            }
        }
        item("title", full) {
            Row(Modifier.fillMaxWidth().padding(start = 3.dp, end = 3.dp, top = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Txt("应用", if (wide) 21.sp else 18.sp, weight = 630)
                Txt(noteOf(settings, picks), 13.sp, color = Soft)
            }
        }
        if (!all) item("find", full) { Field(find, "搜索应用", Glyph.Search, Modifier.fillMaxWidth().height(48.dp)) }
        items(shown, { it.id }, contentType = { 1 }) { app ->
            val on = app.id in settings.apps && !all
            Press({ haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); picks.flip(app, settings) }, Modifier.graphicsLayer { alpha = if (all) .36f else 1f }.height(if (wide) 140.dp else 128.dp).glass(21.dp, tint.takeIf { on }), !all) {
                Column(Modifier.fillMaxSize().padding(horizontal = 8.dp), Arrangement.spacedBy(11.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                    Box(Modifier.size(55.dp).clip(RoundedCornerShape(27))) { picks.icons[app.id]?.let { Image(it, null, Modifier.fillMaxSize(), alpha = if (on) 1f else .85f) } }
                    Txt(app.name, 14.5.sp, Modifier.fillMaxWidth(), weight = 500, align = TextAlign.Center)
                }
                if (on) Tick(20.dp, tint, Color(0xFF0C372D), Modifier.align(Alignment.TopEnd).padding(9.dp).size(20.dp))
            }
        }
        if (shown.isEmpty() && key.isNotEmpty()) item("none", full) { Txt("没有匹配的应用", 15.sp, Modifier.fillMaxWidth().padding(top = 30.dp), Soft, align = TextAlign.Center) }
    }
}
