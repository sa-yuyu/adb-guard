package com.adbguard.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.adbguard.app.AdbGuardApp
import com.adbguard.app.ui.screens.KeysScreen
import com.adbguard.app.ui.screens.LogsScreen
import com.adbguard.app.ui.screens.SettingsScreen
import com.adbguard.app.ui.screens.StatusScreen
import kotlinx.coroutines.launch

private enum class MainTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    STATUS("概览", Icons.Rounded.Shield, Icons.Outlined.Shield),
    KEYS("密钥", Icons.Rounded.Key, Icons.Outlined.Key),
    LOGS("日志", Icons.Rounded.History, Icons.Outlined.History),
    SETTINGS("设置", Icons.Rounded.Settings, Icons.Outlined.Settings)
}

@Composable
fun AdbGuardMainScreen(app: AdbGuardApp) {
    var selectedTab by rememberSaveable { mutableStateOf(MainTab.STATUS) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val bridge = app.daemonBridge
    val runtimeState by bridge.runtimeState.collectAsStateWithLifecycle()
    val activeDevices by bridge.activeDevices.collectAsStateWithLifecycle()
    val keys by bridge.keys.collectAsStateWithLifecycle()
    val logs by bridge.logs.collectAsStateWithLifecycle()
    val config by app.settingsStore.config.collectAsStateWithLifecycle()

    val showMessage: (String) -> Unit = { msg ->
        scope.launch {
            snackbarHostState.showSnackbar(msg)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            NavigationBar {
                MainTab.entries.forEach { tab ->
                    val selected = selectedTab == tab
                    NavigationBarItem(
                        selected = selected,
                        onClick = { selectedTab = tab },
                        label = { Text(tab.label) },
                        icon = {
                            if (tab == MainTab.STATUS && activeDevices.isNotEmpty()) {
                                BadgedBox(
                                    badge = { Badge { Text("${activeDevices.size}") } }
                                ) {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = tab.label
                                )
                            }
                        }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                MainTab.STATUS -> StatusScreen(
                    runtimeState = runtimeState,
                    config = config,
                    activeDevices = activeDevices,
                    daemonBridge = bridge,
                    onShowMessage = showMessage
                )
                MainTab.KEYS -> KeysScreen(
                    keys = keys,
                    activeDevices = activeDevices,
                    daemonBridge = bridge,
                    onShowMessage = showMessage
                )
                MainTab.LOGS -> LogsScreen(
                    logs = logs,
                    daemonBridge = bridge,
                    onShowMessage = showMessage
                )
                MainTab.SETTINGS -> SettingsScreen(
                    config = config,
                    runtimeState = runtimeState,
                    daemonBridge = bridge,
                    onShowMessage = showMessage
                )
            }
        }
    }
}
