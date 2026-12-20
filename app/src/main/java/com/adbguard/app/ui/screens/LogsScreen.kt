package com.adbguard.app.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.adbguard.app.domain.model.AuditCategory
import com.adbguard.app.domain.model.AuditLogEntry
import com.adbguard.app.root.RootDaemonBridge
import com.adbguard.app.ui.components.M3GroupedSection
import com.adbguard.app.ui.components.M3SectionDivider
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(
    logs: List<AuditLogEntry>,
    daemonBridge: RootDaemonBridge,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var selectedCategory by rememberSaveable { mutableStateOf<AuditCategory?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }

    val filtered = remember(logs, selectedCategory) {
        if (selectedCategory == null) logs else logs.filter { it.category == selectedCategory }
    }

    val filterOptions = listOf(
        null to "全部",
        AuditCategory.CONNECTION to "连接",
        AuditCategory.COMMAND to "指令",
        AuditCategory.BLOCKED to "拦截",
        AuditCategory.ADMIN to "管理"
    )

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("操作日志 (${filtered.size})") },
            actions = {
                if (logs.isNotEmpty()) {
                    IconButton(onClick = { showClearConfirm = true }) {
                        Icon(Icons.Outlined.DeleteSweep, contentDescription = "清空日志")
                    }
                }
            }
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            filterOptions.forEach { (cat, label) ->
                val selected = selectedCategory == cat
                FilterChip(
                    selected = selected,
                    onClick = { selectedCategory = cat },
                    label = { Text(label) },
                    leadingIcon = if (selected) {
                        { Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
        ) {
            if (filtered.isEmpty()) {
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
                                imageVector = Icons.Outlined.History,
                                contentDescription = null,
                                modifier = Modifier.size(34.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "暂无日志记录",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                item(key = "logs_group") {
                    M3GroupedSection {
                        filtered.forEachIndexed { index, entry ->
                            if (index > 0) M3SectionDivider()
                            AuditLogRow(entry)
                        }
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("清空全部操作日志？") },
            text = { Text("将清除本地数据库中的所有连接、拦截与指令审计记录。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        scope.launch {
                            daemonBridge.clearLogs()
                            onShowMessage("已清空操作日志")
                        }
                    }
                ) {
                    Text("清空", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun AuditLogRow(entry: AuditLogEntry) {
    val icon = when (entry.category) {
        AuditCategory.CONNECTION -> Icons.Outlined.Link
        AuditCategory.BLOCKED -> Icons.Outlined.Block
        AuditCategory.COMMAND -> Icons.Outlined.Terminal
        AuditCategory.ADMIN -> Icons.Outlined.AdminPanelSettings
    }
    val badgeBg = when (entry.category) {
        AuditCategory.BLOCKED -> MaterialTheme.colorScheme.errorContainer
        AuditCategory.CONNECTION -> MaterialTheme.colorScheme.primaryContainer
        AuditCategory.COMMAND -> MaterialTheme.colorScheme.secondaryContainer
        AuditCategory.ADMIN -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val badgeFg = when (entry.category) {
        AuditCategory.BLOCKED -> MaterialTheme.colorScheme.onErrorContainer
        AuditCategory.CONNECTION -> MaterialTheme.colorScheme.onPrimaryContainer
        AuditCategory.COMMAND -> MaterialTheme.colorScheme.onSecondaryContainer
        AuditCategory.ADMIN -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    ListItem(
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = {
            Surface(
                color = badgeBg,
                contentColor = badgeFg,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = entry.category.name,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        },
        headlineContent = {
            Text(
                text = entry.detail,
                style = MaterialTheme.typography.bodyMedium
            )
        },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val metaParts = buildList {
                    add(formatLogTime(entry.timestampMillis))
                    entry.remoteIp?.let { add(it) }
                    entry.keyLabel?.let { add(it) }
                }
                Text(
                    text = metaParts.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                entry.keyFingerprint?.let { fp ->
                    Text(
                        text = fp,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    )
}

private fun formatLogTime(ms: Long): String {
    val sdf = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
    return sdf.format(Date(ms))
}
