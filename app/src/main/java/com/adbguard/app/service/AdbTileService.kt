package com.adbguard.app.service

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.adbguard.app.AdbGuardApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AdbTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
        scope.launch {
            AdbGuardApp.instance.daemonBridge.queryLiveStatusForTile()
            syncTileState()
        }
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            AdbGuardApp.instance.daemonBridge.toggleFromTile()
            syncTileState()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun syncTileState() {
        val tile = qsTile ?: return
        val bridge = AdbGuardApp.instance.daemonBridge
        val state = bridge.runtimeState.value
        val onlineCount = bridge.activeDevices.value.size

        tile.state = if (state.isRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (state.isRunning) "ADB :${state.activeListenPort}" else "无线 ADB"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (state.isRunning) {
                "在线 $onlineCount 台"
            } else {
                "已关闭"
            }
        }
        tile.updateTile()
    }
}
