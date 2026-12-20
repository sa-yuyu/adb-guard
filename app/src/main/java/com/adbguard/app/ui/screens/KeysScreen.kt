package com.adbguard.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adbguard.app.domain.model.AdbPublicKey
import com.adbguard.app.domain.model.ConnectedDevice
import com.adbguard.app.root.RootDaemonBridge
import com.adbguard.app.ui.components.M3GroupedSection
import com.adbguard.app.ui.components.M3SectionDivider
import com.adbguard.app.ui.components.M3SectionHeader
import com.adbguard.app.ui.components.M3SemanticBadge
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeysScreen(
    keys: List<AdbPublicKey>,
    activeDevices: List<ConnectedDevice>,
    daemonBridge: RootDaemonBridge,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showImportDialog by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var importAlias by remember { mutableStateOf("") }
    var editingAliasKey by remember { mutableStateOf<AdbPublicKey?>(null) }
    var deletingKey by remember { mutableStateOf<AdbPublicKey?>(null) }
    var showClearAllConfirm by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.onSuccess { content ->
                if (!content.isNullOrBlank()) {
                    importText = content.trim()
                    showImportDialog = true
                } else {
                    onShowMessage("所选文件为空")
                }
            }.onFailure { err ->
                onShowMessage("读取文件失败: ${err.message}")
            }
        }
    }

    val onlineFingerprints = remember(activeDevices) {
        activeDevices.mapNotNull { it.keyFingerprint }.toSet()
    }
    val enabledCount = remember(keys) { keys.count { !it.isDisabled } }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text("ADB 授权密钥") },
                actions = {
                    IconButton(
                        onClick = {
                            scope.launch {
                                daemonBridge.reloadKeys()
                                    .onSuccess { onShowMessage("已重新读取 /data/misc/adb/adb_keys") }
                                    .onFailure { onShowMessage("读取失败: ${it.message}") }
                            }
                        }
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "刷新密钥")
                    }
                    if (keys.isNotEmpty()) {
                        IconButton(onClick = { showClearAllConfirm = true }) {
                            Icon(Icons.Outlined.DeleteSweep, contentDescription = "清空全部密钥")
                        }
                    }
                }
            )

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 92.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "header") {
                    M3SectionHeader(
                        title = "/data/misc/adb/adb_keys",
                        trailing = "共 ${keys.size} 把 · 已启用 $enabledCount"
                    )
                }

                if (keys.isEmpty()) {
                    item(key = "empty") {
                        M3GroupedSection {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Key,
                                    contentDescription = null,
                                    modifier = Modifier.size(36.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "暂无已授权的 ADB 公钥",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "点击右下角「导入公钥」选择或粘贴 ~/.android/adbkey.pub",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    item(key = "keys_group") {
                        M3GroupedSection {
                            keys.forEachIndexed { index, key ->
                                if (index > 0) M3SectionDivider()
                                KeyListRow(
                                    key = key,
                                    isOnline = onlineFingerprints.contains(key.md5Fingerprint),
                                    onToggleEnabled = { enabled ->
                                        scope.launch {
                                            val kicked = daemonBridge.setKeyDisabled(key.md5Fingerprint, !enabled)
                                            if (!enabled) {
                                                if (kicked > 0) {
                                                    onShowMessage("已禁用并断开 $kicked 个在线会话")
                                                } else {
                                                    onShowMessage("已禁用该密钥的无线连接权限")
                                                }
                                            } else {
                                                onShowMessage("已重新启用该密钥")
                                            }
                                        }
                                    },
                                    onEditAlias = { editingAliasKey = key },
                                    onDelete = { deletingKey = key }
                                )
                            }
                        }
                    }
                }
            }
        }

        ExtendedFloatingActionButton(
            onClick = {
                importText = ""
                importAlias = ""
                showImportDialog = true
            },
            icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
            text = { Text("导入公钥") },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
        )
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("导入 ADB 公钥") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { filePicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.FileOpen, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("从文件选择 (.pub)")
                    }
                    OutlinedTextField(
                        value = importText,
                        onValueChange = { importText = it },
                        label = { Text("粘贴 adbkey.pub 内容（支持多行）") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = importAlias,
                        onValueChange = { importAlias = it },
                        label = { Text("设备备注（可选，导入单条时生效）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val raw = importText
                        val alias = importAlias
                        scope.launch {
                            daemonBridge.importKeys(raw, alias)
                                .onSuccess { count ->
                                    showImportDialog = false
                                    onShowMessage(
                                        if (count > 0) "成功导入 $count 个公钥并修复权限"
                                        else "公钥已存在，无需重复导入"
                                    )
                                }
                                .onFailure { err ->
                                    onShowMessage(err.message ?: "导入失败")
                                }
                        }
                    }
                ) {
                    Text("导入")
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    editingAliasKey?.let { key ->
        var aliasInput by remember(key.md5Fingerprint) { mutableStateOf(key.alias) }
        AlertDialog(
            onDismissRequest = { editingAliasKey = null },
            title = { Text("修改设备备注") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (key.comment.isNotBlank()) {
                        Text(
                            text = "原始标识: ${key.comment}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedTextField(
                        value = aliasInput,
                        onValueChange = { aliasInput = it },
                        label = { Text("自定义备注名（留空使用原始标识）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        editingAliasKey = null
                        scope.launch {
                            daemonBridge.setKeyAlias(key.md5Fingerprint, aliasInput)
                            onShowMessage("已更新备注")
                        }
                    }
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingAliasKey = null }) {
                    Text("取消")
                }
            }
        )
    }

    deletingKey?.let { key ->
        AlertDialog(
            onDismissRequest = { deletingKey = null },
            title = { Text("删除授权公钥？") },
            text = {
                Text("将从系统 /data/misc/adb/adb_keys 中永久移除「${key.displayName}」，并断开其当前无线连接。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deletingKey = null
                        scope.launch {
                            daemonBridge.deleteKey(key.md5Fingerprint)
                                .onSuccess { onShowMessage("已删除公钥: ${key.displayName}") }
                                .onFailure { onShowMessage("删除失败: ${it.message}") }
                        }
                    }
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingKey = null }) {
                    Text("取消")
                }
            }
        )
    }

    if (showClearAllConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirm = false },
            title = { Text("清空全部授权公钥？") },
            text = {
                Text("此操作会清空 /data/misc/adb/adb_keys 中的所有记录，之后所有电脑连接都需要重新授权。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearAllConfirm = false
                        scope.launch {
                            daemonBridge.clearAllKeys()
                                .onSuccess { onShowMessage("已清空全部 ADB 公钥") }
                                .onFailure { onShowMessage("清空失败: ${it.message}") }
                        }
                    }
                ) {
                    Text("确认清空", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllConfirm = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun KeyListRow(
    key: AdbPublicKey,
    isOnline: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onEditAlias: () -> Unit,
    onDelete: () -> Unit
) {
    val avatarBg = when {
        key.isDisabled -> MaterialTheme.colorScheme.errorContainer
        isOnline -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val avatarFg = when {
        key.isDisabled -> MaterialTheme.colorScheme.onErrorContainer
        isOnline -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Surface(
            color = avatarBg,
            contentColor = avatarFg,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.size(40.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(20.dp))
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
                    text = key.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isOnline) {
                    M3SemanticBadge(
                        text = "在线",
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                if (key.isDisabled) {
                    M3SemanticBadge(
                        text = "无线已禁用",
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
            if (key.alias.isNotBlank() && key.comment.isNotBlank()) {
                Text(
                    text = key.comment,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = "MD5 ${key.md5Fingerprint}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val lastUsed = key.lastUsedMillis?.let { formatTimestamp(it) } ?: "暂无无线记录"
            Text(
                text = "RSA-${key.bitLength} · 最近使用 $lastUsed",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(
                    onClick = onEditAlias,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("备注")
                }
                TextButton(
                    onClick = onDelete,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Icon(
                        Icons.Outlined.DeleteOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            }
        }

        Switch(
            checked = !key.isDisabled,
            onCheckedChange = onToggleEnabled
        )
    }
}

private fun formatTimestamp(ms: Long): String {
    val sdf = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    return sdf.format(Date(ms))
}
