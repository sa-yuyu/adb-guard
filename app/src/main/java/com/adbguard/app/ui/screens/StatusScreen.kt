package com.adbguard.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adbguard.app.domain.model.ConnectedDevice
import com.adbguard.app.domain.model.InternalPortMode
import com.adbguard.app.domain.model.ProxyConfig
import com.adbguard.app.domain.model.ProxyRuntimeState
import com.adbguard.app.domain.model.SessionState
import com.adbguard.app.root.RootDaemonBridge
import com.adbguard.app.ui.components.M3GroupedSection
import com.adbguard.app.ui.components.M3SectionDivider
import com.adbguard.app.ui.components.M3SectionHeader
import com.adbguard.app.ui.components.M3SemanticBadge
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusScreen(
    runtimeState: ProxyRuntimeState,
    config: ProxyConfig,
    activeDevices: List<ConnectedDevice>,
    daemonBridge: RootDaemonBridge,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(activeDevices.isNotEmpty()) {
        while (activeDevices.isNotEmpty()) {
            nowMillis = System.currentTimeMillis()
            delay(1000L)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("ADB Guard")
                    val rootTag = when (runtimeState.rootAvailable) {
                        true -> runtimeState.rootLabel ?: "Root 已授权"
                        false -> "未授权 Root"
                        null -> null
                    }
                    if (rootTag != null) {
                        M3SemanticBadge(
                            text = rootTag,
                            containerColor = if (runtimeState.rootAvailable == true) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.errorContainer
                            },
                            contentColor = if (runtimeState.rootAvailable == true) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            }
                        )
                    }
                }
            },
            actions = {
                IconButton(
                    onClick = {
                        scope.launch {
                            daemonBridge.requestRefresh()
                            onShowMessage("已刷新守护进程与网络状态")
                        }
                    }
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "刷新状态")
                }
            }
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item(key = "hero") {
                ExpressiveGatewayHero(
                    runtimeState = runtimeState,
                    config = config,
                    onlineCount = activeDevices.size,
                    onToggleGateway = {
                        scope.launch {
                            if (runtimeState.isRunning) {
                                daemonBridge.stopGateway()
                                    .onSuccess { onShowMessage("已停止无线 ADB 守护网关") }
                                    .onFailure { onShowMessage(it.message ?: "停止失败") }
                            } else {
                                daemonBridge.startGateway()
                                    .onSuccess { onShowMessage("已启动独立 Root 守护网关") }
                                    .onFailure { onShowMessage(it.message ?: "启动失败") }
                            }
                        }
                    },
                    onStopUnmanaged = {
                        scope.launch {
                            daemonBridge.stopUnmanagedTcpAdb()
                                .onSuccess { onShowMessage("已关闭原生 TCP ADB") }
                                .onFailure { onShowMessage(it.message ?: "关闭失败") }
                        }
                    }
                )
            }

            if (runtimeState.rootAvailable == false) {
                item(key = "root_warn") {
                    StatusAlertBanner(
                        isError = true,
                        text = "未检测到 Root 权限，请在 Magisk / KernelSU / APatch 中授予本应用超级用户权限。"
                    )
                }
            }

            runtimeState.lastError?.let { errorMsg ->
                item(key = "error_banner") {
                    StatusAlertBanner(
                        isError = !runtimeState.isRunning,
                        text = errorMsg
                    )
                }
            }

            item(key = "addresses") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    M3SectionHeader(title = "快速连接", trailing = "点击复制")
                    if (runtimeState.networkAddresses.isEmpty()) {
                        M3GroupedSection {
                            Text(
                                text = "未检测到可用的局域网 IPv4 地址（请连接 Wi-Fi 或开启热点）",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    } else {
                        val port = when {
                            runtimeState.isRunning -> runtimeState.activeListenPort
                            runtimeState.unmanagedTcpPort != null -> runtimeState.unmanagedTcpPort
                            else -> config.listenPort
                        }
                        M3GroupedSection {
                            runtimeState.networkAddresses.forEachIndexed { index, info ->
                                if (index > 0) M3SectionDivider()
                                val cmd = "adb connect ${info.address}:$port"
                                ListItem(
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                    headlineContent = {
                                        Text(
                                            text = cmd,
                                            fontFamily = FontFamily.Monospace,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium
                                        )
                                    },
                                    supportingContent = { Text(info.label) },
                                    trailingContent = {
                                        Icon(
                                            imageVector = Icons.Outlined.ContentCopy,
                                            contentDescription = "复制连接命令",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    },
                                    modifier = Modifier.clickable {
                                        copyToClipboard(context, cmd)
                                        onShowMessage("已复制: $cmd")
                                    }
                                )
                            }
                        }
                    }
                }
            }

            item(key = "devices") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    M3SectionHeader(
                        title = "当前在线设备 (${activeDevices.size})",
                        trailing = if (runtimeState.isRunning) "RSA 实时验签绑定" else null
                    )
                    if (activeDevices.isEmpty()) {
                        M3GroupedSection {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 28.dp, horizontal = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Devices,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(30.dp)
                                )
                                Text(
                                    text = when {
                                        runtimeState.isRunning -> "等待已授权设备连接…"
                                        runtimeState.unmanagedTcpPort != null ->
                                            "当前为原生直连模式，点击上方「接管到安全代理」即可实时识别密钥与管理在线设备"
                                        else -> "开启网关后，已连接设备与对应密钥将在此实时显示"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        M3GroupedSection {
                            activeDevices.forEachIndexed { index, device ->
                                if (index > 0) M3SectionDivider()
                                ConnectedDeviceRow(
                                    device = device,
                                    nowMillis = nowMillis,
                                    onKick = {
                                        scope.launch {
                                            if (daemonBridge.kickSession(device.sessionId)) {
                                                onShowMessage("已断开: ${device.keyLabel} (${device.remoteIp})")
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpressiveGatewayHero(
    runtimeState: ProxyRuntimeState,
    config: ProxyConfig,
    onlineCount: Int,
    onToggleGateway: () -> Unit,
    onStopUnmanaged: () -> Unit
) {
    val running = runtimeState.isRunning
    val unmanagedPort = if (!running) runtimeState.unmanagedTcpPort else null

    val containerColor by animateColorAsState(
        targetValue = when {
            running -> MaterialTheme.colorScheme.primaryContainer
            unmanagedPort != null -> MaterialTheme.colorScheme.secondaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "heroContainerColor"
    )
    val contentColor = when {
        running -> MaterialTheme.colorScheme.onPrimaryContainer
        unmanagedPort != null -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val emblemRadius by animateDpAsState(
        targetValue = if (running) 24.dp else 16.dp,
        label = "heroEmblemRadius"
    )
    val buttonRadius by animateDpAsState(
        targetValue = if (running) 24.dp else 16.dp,
        label = "heroButtonRadius"
    )

    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(emblemRadius),
                    color = if (running) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    contentColor = if (running) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(48.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (running) Icons.Outlined.VerifiedUser else Icons.Outlined.Shield,
                            contentDescription = null,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            running -> "无线 ADB 网关运行中"
                            unmanagedPort != null -> "检测到原生 TCP ADB (:$unmanagedPort)"
                            else -> "无线 ADB 网关已停止"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    val subtitle = when {
                        running -> "0.0.0.0:${runtimeState.activeListenPort} → 127.0.0.1:${runtimeState.activeInternalPort}"
                        unmanagedPort != null -> "当前未受代理托管，无法识别密钥或单踢设备"
                        else -> {
                            val forwardDesc = when (config.internalPortMode) {
                                InternalPortMode.AUTO -> "自动(20000~31999)"
                                InternalPortMode.CUSTOM -> config.customInternalPort.toString()
                            }
                            "监听 :${config.listenPort} · 转发 $forwardDesc"
                        }
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = if (unmanagedPort == null) FontFamily.Monospace else FontFamily.Default,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }

            if (running) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HeroInfoPill(
                        icon = Icons.Outlined.Devices,
                        text = "在线 $onlineCount 台"
                    )
                    if (runtimeState.firewallActive) {
                        HeroInfoPill(
                            icon = Icons.Outlined.Security,
                            text = if (config.enforceUidFirewall) "双栈 + UID 防火墙" else "双栈入站隔离"
                        )
                    }
                }
            }

            if (running) {
                FilledTonalButton(
                    onClick = onToggleGateway,
                    enabled = !runtimeState.isBusy,
                    shape = RoundedCornerShape(buttonRadius),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    if (runtimeState.isBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    } else {
                        Icon(Icons.Outlined.PowerSettingsNew, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("停止无线 ADB 网关", fontWeight = FontWeight.SemiBold)
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = onToggleGateway,
                        enabled = !runtimeState.isBusy,
                        shape = RoundedCornerShape(buttonRadius),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        if (runtimeState.isBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                        } else {
                            Icon(Icons.Outlined.PowerSettingsNew, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            text = if (unmanagedPort != null) {
                                "接管到安全代理 (:${config.listenPort})"
                            } else {
                                "开启无线 ADB (:${config.listenPort})"
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (unmanagedPort != null) {
                        TextButton(
                            onClick = onStopUnmanaged,
                            enabled = !runtimeState.isBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("仅关闭原生 TCP ADB (:$unmanagedPort)", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroInfoPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String
) {
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
            Text(text = text, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun ConnectedDeviceRow(
    device: ConnectedDevice,
    nowMillis: Long,
    onKick: () -> Unit
) {
    val durationSec = ((nowMillis - device.connectedAtMillis) / 1000L).coerceAtLeast(0L)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.size(40.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Computer, contentDescription = null, modifier = Modifier.size(20.dp))
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = device.keyLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                M3SemanticBadge(
                    text = if (device.state == SessionState.CONNECTED) "已验签" else "认证中",
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            Text(
                text = "${device.remoteIp}:${device.remotePort} · 在线 ${formatDuration(durationSec)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            device.keyFingerprint?.let { fp ->
                Text(
                    text = "MD5 $fp",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            val metaLine = buildString {
                device.lastCommand?.let { append("$it · ") }
                append("↑${formatBytes(device.txBytes)} ↓${formatBytes(device.rxBytes)}")
            }
            Text(
                text = metaLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        OutlinedButton(
            onClick = onKick,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error
            )
        ) {
            Icon(Icons.Outlined.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("断开")
        }
    }
}

@Composable
private fun StatusAlertBanner(isError: Boolean, text: String) {
    Surface(
        color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Text(text = text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm?.setPrimaryClip(ClipData.newPlainText("adb_connect", text))
}

private fun formatDuration(seconds: Long): String = when {
    seconds < 60 -> "${seconds}秒"
    seconds < 3600 -> "${seconds / 60}分${seconds % 60}秒"
    else -> "${seconds / 3600}小时${(seconds % 3600) / 60}分"
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "${bytes}B"
    bytes < 1024 * 1024 -> "%.1fKB".format(bytes / 1024.0)
    else -> "%.2fMB".format(bytes / (1024.0 * 1024.0))
}
