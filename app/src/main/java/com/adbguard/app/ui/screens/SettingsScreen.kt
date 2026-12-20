package com.adbguard.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.adbguard.app.BuildConfig
import com.adbguard.app.domain.model.InternalPortMode
import com.adbguard.app.domain.model.ProxyConfig
import com.adbguard.app.domain.model.ProxyRuntimeState
import com.adbguard.app.root.RootDaemonBridge
import com.adbguard.app.ui.components.M3GroupedSection
import com.adbguard.app.ui.components.M3SectionDivider
import com.adbguard.app.ui.components.M3SectionHeader
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    config: ProxyConfig,
    runtimeState: ProxyRuntimeState,
    daemonBridge: RootDaemonBridge,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var showListenPortDialog by remember { mutableStateOf(false) }
    var showInternalPortDialog by remember { mutableStateOf(false) }
    var showRestartPrompt by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("设置") })

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item(key = "ports") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    M3SectionHeader("端口配置")
                    M3GroupedSection {
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = { Text("外部监听端口") },
                            supportingContent = { Text("电脑端 adb connect 连接的端口（默认 5555）") },
                            trailingContent = {
                                Text(
                                    text = config.listenPort.toString(),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            },
                            modifier = Modifier.clickable { showListenPortDialog = true }
                        )
                        M3SectionDivider()
                        val internalDesc = when (config.internalPortMode) {
                            InternalPortMode.AUTO -> "自动在 20000~31999 随机选择空闲端口（推荐）"
                            InternalPortMode.CUSTOM -> "固定转发至 127.0.0.1:${config.customInternalPort}"
                        }
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = { Text("内部转发端口 (adbd)") },
                            supportingContent = { Text(internalDesc) },
                            trailingContent = {
                                Text(
                                    text = if (config.internalPortMode == InternalPortMode.AUTO) {
                                        "自动"
                                    } else {
                                        config.customInternalPort.toString()
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            },
                            modifier = Modifier.clickable { showInternalPortDialog = true }
                        )
                    }
                }
            }

            item(key = "security") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    M3SectionHeader("安全与审计")
                    M3GroupedSection {
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = { Text("拦截未知新设备") },
                            supportingContent = {
                                Text("不在 /data/misc/adb/adb_keys 中的公钥直接拒绝，不弹出授权框")
                            },
                            trailingContent = {
                                Switch(
                                    checked = config.blockUnknownKeys,
                                    onCheckedChange = { checked ->
                                        daemonBridge.updateConfig { it.copy(blockUnknownKeys = checked) }
                                    }
                                )
                            }
                        )
                        M3SectionDivider()
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = { Text("本机 UID 防火墙隔离") },
                            supportingContent = {
                                Text("禁止手机内其他 App 绕过代理直连 127.0.0.1 内部端口")
                            },
                            trailingContent = {
                                Switch(
                                    checked = config.enforceUidFirewall,
                                    onCheckedChange = { checked ->
                                        daemonBridge.updateConfig { it.copy(enforceUidFirewall = checked) }
                                        if (runtimeState.isRunning) showRestartPrompt = true
                                    }
                                )
                            }
                        )
                        M3SectionDivider()
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = { Text("记录 ADB 操作指令日志") },
                            supportingContent = {
                                Text("解析 A_OPEN 与 sync 文件上传/下载路径")
                            },
                            trailingContent = {
                                Switch(
                                    checked = config.recordCommandLogs,
                                    onCheckedChange = { checked ->
                                        daemonBridge.updateConfig { it.copy(recordCommandLogs = checked) }
                                    }
                                )
                            }
                        )
                        M3SectionDivider()
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = { Text("禁用密钥 7 天自动过期") },
                            supportingContent = {
                                val sub = when (runtimeState.keyTimeoutDisabled) {
                                    true -> "已设为永不过期 (adb_allowed_connection_time = 0)"
                                    false -> "系统默认 7 天未连接自动撤销授权"
                                    null -> "授权 Root 后可一键关闭 7 天自动撤销"
                                }
                                Text(sub)
                            },
                            trailingContent = {
                                Switch(
                                    checked = runtimeState.keyTimeoutDisabled == true,
                                    enabled = runtimeState.rootAvailable == true,
                                    onCheckedChange = { checked ->
                                        scope.launch {
                                            daemonBridge.setKeyTimeoutDisabled(checked)
                                                .onSuccess {
                                                    onShowMessage(
                                                        if (checked) "已禁用 ADB 密钥 7 天自动过期"
                                                        else "已恢复系统默认 7 天过期策略"
                                                    )
                                                }
                                                .onFailure { onShowMessage(it.message ?: "设置失败") }
                                        }
                                    }
                                )
                            }
                        )
                    }
                }
            }

            item(key = "system") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    M3SectionHeader("系统行为")
                    M3GroupedSection {
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = { Text("开机自动开启无线 ADB") },
                            supportingContent = { Text("默认关闭；系统启动完成后自动拉起代理网关") },
                            trailingContent = {
                                Switch(
                                    checked = config.startOnBoot,
                                    onCheckedChange = { checked ->
                                        daemonBridge.updateConfig { it.copy(startOnBoot = checked) }
                                    }
                                )
                            }
                        )
                        M3SectionDivider()
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = { Text("停止时还原 USB 调试开关") },
                            supportingContent = { Text("若开启前系统 USB 调试原本关闭，停止网关后自动关回") },
                            trailingContent = {
                                Switch(
                                    checked = config.restoreUsbDebugOnStop,
                                    onCheckedChange = { checked ->
                                        daemonBridge.updateConfig { it.copy(restoreUsbDebugOnStop = checked) }
                                    }
                                )
                            }
                        )
                    }
                }
            }

            item(key = "about") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    M3SectionHeader("关于")
                    M3GroupedSection {
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = { Text("ADB Guard v${BuildConfig.VERSION_NAME}") },
                            supportingContent = {
                                Text("独立 uid 0 Root 守护进程常驻运行（参考 NetPilot 架构），不申请 INTERNET / 前台服务权限，划掉或强停界面不影响代理与审计日志记录。")
                            }
                        )
                    }
                }
            }
        }
    }

    if (showListenPortDialog) {
        var portInput by remember { mutableStateOf(config.listenPort.toString()) }
        var errorText by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showListenPortDialog = false },
            title = { Text("自定义外部监听端口") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "请输入 ${ProxyConfig.MIN_VALID_PORT}~${ProxyConfig.MAX_VALID_PORT} 之间的端口号（默认 5555）。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = portInput,
                        onValueChange = {
                            portInput = it.filter { ch -> ch.isDigit() }.take(5)
                            errorText = null
                        },
                        label = { Text("监听端口") },
                        singleLine = true,
                        isError = errorText != null,
                        supportingText = errorText?.let { msg -> { Text(msg) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val parsed = portInput.toIntOrNull()
                        when {
                            parsed == null || parsed !in ProxyConfig.MIN_VALID_PORT..ProxyConfig.MAX_VALID_PORT -> {
                                errorText = "端口必须在 ${ProxyConfig.MIN_VALID_PORT}~${ProxyConfig.MAX_VALID_PORT} 之间"
                            }
                            config.internalPortMode == InternalPortMode.CUSTOM && parsed == config.customInternalPort -> {
                                errorText = "不能与内部转发端口 (${config.customInternalPort}) 相同"
                            }
                            else -> {
                                daemonBridge.updateConfig { it.copy(listenPort = parsed) }
                                showListenPortDialog = false
                                if (runtimeState.isRunning) {
                                    showRestartPrompt = true
                                } else {
                                    onShowMessage("外部监听端口已更新为 $parsed")
                                }
                            }
                        }
                    }
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showListenPortDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    if (showInternalPortDialog) {
        var selectedMode by remember { mutableStateOf(config.internalPortMode) }
        var portInput by remember { mutableStateOf(config.customInternalPort.toString()) }
        var errorText by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showInternalPortDialog = false },
            title = { Text("内部转发端口 (adbd)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedMode = InternalPortMode.AUTO
                                errorText = null
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = selectedMode == InternalPortMode.AUTO,
                            onClick = {
                                selectedMode = InternalPortMode.AUTO
                                errorText = null
                            }
                        )
                        Column {
                            Text("自动随机高位端口（推荐）", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "每次启动在 20000~31999 挑选空闲端口",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedMode = InternalPortMode.CUSTOM },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = selectedMode == InternalPortMode.CUSTOM,
                            onClick = { selectedMode = InternalPortMode.CUSTOM }
                        )
                        Text("自定义固定转发端口", style = MaterialTheme.typography.bodyMedium)
                    }

                    if (selectedMode == InternalPortMode.CUSTOM) {
                        OutlinedTextField(
                            value = portInput,
                            onValueChange = {
                                portInput = it.filter { ch -> ch.isDigit() }.take(5)
                                errorText = null
                            },
                            label = { Text("内部转发端口 (${ProxyConfig.MIN_VALID_PORT}~${ProxyConfig.MAX_VALID_PORT})") },
                            singleLine = true,
                            isError = errorText != null,
                            supportingText = errorText?.let { msg -> { Text(msg) } },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (selectedMode == InternalPortMode.AUTO) {
                            daemonBridge.updateConfig { it.copy(internalPortMode = InternalPortMode.AUTO) }
                            showInternalPortDialog = false
                            if (runtimeState.isRunning) {
                                showRestartPrompt = true
                            } else {
                                onShowMessage("内部转发端口已设为自动")
                            }
                        } else {
                            val parsed = portInput.toIntOrNull()
                            when {
                                parsed == null || parsed !in ProxyConfig.MIN_VALID_PORT..ProxyConfig.MAX_VALID_PORT -> {
                                    errorText = "端口必须在 ${ProxyConfig.MIN_VALID_PORT}~${ProxyConfig.MAX_VALID_PORT} 之间"
                                }
                                parsed == config.listenPort -> {
                                    errorText = "不能与外部监听端口 (${config.listenPort}) 相同"
                                }
                                else -> {
                                    daemonBridge.updateConfig {
                                        it.copy(
                                            internalPortMode = InternalPortMode.CUSTOM,
                                            customInternalPort = parsed
                                        )
                                    }
                                    showInternalPortDialog = false
                                    if (runtimeState.isRunning) {
                                        showRestartPrompt = true
                                    } else {
                                        onShowMessage("内部转发端口已更新为 $parsed")
                                    }
                                }
                            }
                        }
                    }
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showInternalPortDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    if (showRestartPrompt) {
        AlertDialog(
            onDismissRequest = { showRestartPrompt = false },
            title = { Text("需要重启网关生效") },
            text = { Text("端口或防火墙设置已保存，重启无线 ADB 网关后将按新配置生效。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRestartPrompt = false
                        scope.launch {
                            daemonBridge.restartGateway()
                                .onSuccess { onShowMessage("已按新配置重启守护网关") }
                                .onFailure { onShowMessage(it.message ?: "重启失败") }
                        }
                    }
                ) {
                    Text("立即重启")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestartPrompt = false }) {
                    Text("稍后")
                }
            }
        )
    }
}
