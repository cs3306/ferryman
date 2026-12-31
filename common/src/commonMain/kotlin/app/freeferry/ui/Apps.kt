package app.freeferry.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import app.freeferry.core.AppMode
import app.freeferry.core.Ferry
import app.freeferry.core.Settings

internal val modes = listOf(
    Triple(AppMode.All, "全局代理", "所有应用走代理"),
    Triple(AppMode.Only, "仅代理所选应用", "其余应用直连"),
    Triple(AppMode.Except, "绕过所选应用", "其余应用走代理"),
)

/** 分流页背后的数据：应用清单和图标。 */
class Picks internal constructor(private val ferry: Ferry, private val shelf: AppShelf, val icons: MutableMap<String, ImageBitmap>) {
    var apps by mutableStateOf<List<AppEntry>>(emptyList())
        private set

    internal suspend fun load(chosen: Set<String>) {
        // 选中的、自己装的排前面。进来以后不再重排，免得按一下就跳走
        apps = shelf.list().sortedBy { if (it.id in chosen) 0 else if (it.system) 2 else 1 }
        for (app in apps) if (app.id !in icons) shelf.icon(app.id)?.let { icons[app.id] = it }
    }

    fun flip(app: AppEntry, settings: Settings) =
        ferry.setApps(settings.appMode, if (app.id in settings.apps) settings.apps - app.id else settings.apps + app.id)
}

@Composable
internal fun rememberPicks(host: Host, settings: Settings): Picks? {
    val shelf = host.apps ?: return null
    val picks = remember { Picks(host.ferry, shelf, host.icons) }
    LaunchedEffect(Unit) { picks.load(settings.apps) }
    return picks
}

internal fun noteOf(settings: Settings, picks: Picks): String {
    val count = picks.apps.count { it.id in settings.apps }
    return when {
        picks.apps.isEmpty() -> ""
        settings.appMode == AppMode.All -> "全局代理下无需选择应用"
        count > 0 -> "已选 $count 个"
        settings.appMode == AppMode.Only -> "请至少选择一个应用"
        else -> "未选择应用，全部走代理"
    }
}
