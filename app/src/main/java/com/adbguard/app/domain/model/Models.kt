package com.adbguard.app.domain.model

enum class InternalPortMode {
    AUTO,
    CUSTOM
}

data class ProxyConfig(
    val listenPort: Int = DEFAULT_LISTEN_PORT,
    val internalPortMode: InternalPortMode = InternalPortMode.AUTO,
    val customInternalPort: Int = DEFAULT_CUSTOM_INTERNAL_PORT,
    val blockUnknownKeys: Boolean = false,
    val enforceUidFirewall: Boolean = true,
    val recordCommandLogs: Boolean = true,
    val startOnBoot: Boolean = false,
    val restoreUsbDebugOnStop: Boolean = false
) {
    companion object {
        const val DEFAULT_LISTEN_PORT = 5555
        const val DEFAULT_CUSTOM_INTERNAL_PORT = 25555
        const val AUTO_INTERNAL_PORT_MIN = 20000
        const val AUTO_INTERNAL_PORT_MAX = 31999
        const val MIN_VALID_PORT = 1024
        const val MAX_VALID_PORT = 65535
    }
}

data class AdbPublicKey(
    val rawLine: String,
    val keyBlobBase64: String,
    val comment: String,
    val md5Fingerprint: String,
    val sha256Fingerprint: String,
    val bitLength: Int,
    val isDisabled: Boolean = false,
    val alias: String = "",
    val lastUsedMillis: Long? = null
) {
    val displayName: String
        get() = when {
            alias.isNotBlank() -> alias
            comment.isNotBlank() -> comment
            else -> "未命名设备 (${md5Fingerprint.take(11)})"
        }
}

enum class SessionState {
    AUTHENTICATING,
    CONNECTED
}

data class ConnectedDevice(
    val sessionId: Long,
    val remoteIp: String,
    val remotePort: Int,
    val keyFingerprint: String?,
    val keyLabel: String,
    val keyComment: String,
    val connectedAtMillis: Long,
    val state: SessionState,
    val txBytes: Long = 0L,
    val rxBytes: Long = 0L,
    val lastCommand: String? = null
)

enum class AuditCategory {
    CONNECTION,
    BLOCKED,
    COMMAND,
    ADMIN
}

data class AuditLogEntry(
    val id: Long = 0L,
    val timestampMillis: Long = System.currentTimeMillis(),
    val category: AuditCategory,
    val action: String,
    val remoteIp: String? = null,
    val keyFingerprint: String? = null,
    val keyLabel: String? = null,
    val detail: String
)

data class NetworkAddressInfo(
    val interfaceName: String,
    val address: String,
    val label: String
)

data class ProxyRuntimeState(
    val isRunning: Boolean = false,
    val isBusy: Boolean = false,
    val activeListenPort: Int = ProxyConfig.DEFAULT_LISTEN_PORT,
    val activeInternalPort: Int = 0,
    val unmanagedTcpPort: Int? = null,
    val firewallActive: Boolean = false,
    val rootAvailable: Boolean? = null,
    val rootLabel: String? = null,
    val keyTimeoutDisabled: Boolean? = null,
    val lastError: String? = null,
    val networkAddresses: List<NetworkAddressInfo> = emptyList()
)
