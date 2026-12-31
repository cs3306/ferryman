package app.freeferry.core

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.freeferry.common.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class FerryTile : TileService() {
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        AndroidFerry.init(this)
        listening?.cancel()
        listening = CoroutineScope(Dispatchers.Main.immediate).launch {
            combine(AndroidFerry.state, AndroidFerry.current, AndroidFerry.nodes) { state, id, nodes ->
                state to nodes.firstOrNull { it.id == id }?.name
            }.collect { (state, name) ->
                val tile = qsTile ?: return@collect
                tile.label = getString(R.string.ferry_name)
                if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (state is FerryState.Open) name else title(state)
                tile.state = if (state.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                tile.updateTile()
            }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onDestroy() {
        listening?.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        if (isLocked) unlockAndRun { toggle() } else toggle()
    }

    @Suppress("DEPRECATION")
    private fun toggle() {
        if (!AndroidFerry.state.value.active && !runCatching { AndroidFerry.prepareIntent(this) == null }.getOrDefault(false)) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 34) contentIntent()?.let { startActivityAndCollapse(it) }
                else appIntent()?.let { startActivityAndCollapse(it) }
            }
            return
        }
        AndroidFerry.init(this)
        AndroidFerry.toggle()
    }
}
