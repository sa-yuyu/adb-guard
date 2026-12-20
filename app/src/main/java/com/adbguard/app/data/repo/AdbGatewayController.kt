package com.adbguard.app.data.repo

import android.os.Process
import com.adbguard.app.data.db.AuditLogRepository
import com.adbguard.app.data.net.NetworkUtils
import com.adbguard.app.data.proxy.AdbTcpProxyServer
import com.adbguard.app.data.root.FirewallController
import com.adbguard.app.data.root.RootShellExecutor
import com.adbguard.app.data.store.AppSettingsStore
import com.adbguard.app.domain.model.AuditCategory
import com.adbguard.app.domain.model.ConnectedDevice
import com.adbguard.app.domain.model.InternalPortMode
import com.adbguard.app.domain.model.ProxyConfig
import com.adbguard.app.domain.model.ProxyRuntimeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

class AdbGatewayController(
    private val settingsStore: AppSettingsStore,
    private val keyRepository: AdbKeyRepository,
    private val auditLogRepository: AuditLogRepository
) {
    private val lifecycleMutex = Mutex()
    private val proxyServer = AdbTcpProxyServer(keyRepository, settingsStore, auditLogRepository)

    private val _runtimeState = MutableStateFlow(
        ProxyRuntimeState(
            activeListenPort = settingsStore.config.value.listenPort,
            networkAddresses = NetworkUtils.getLocalIpv4Addresses()
        )
    )
    val runtimeState: StateFlow<ProxyRuntimeState> = _runtimeState.asStateFlow()

    val activeDevices: StateFlow<List<ConnectedDevice>> = proxyServer.activeDevices

    suspend fun checkEnvironment() = withContext(Dispatchers.IO) {
        val hasRoot = RootShellExecutor.isRootAvailable()
        val addrs = NetworkUtils.getLocalIpv4Addresses()
        var rootLabel: String? = null
        var unmanagedPort: Int? = null
        var timeoutDisabled: Boolean? = null

        if (hasRoot) {
            val ctxRes = RootShellExecutor.exec("id -Z 2>/dev/null || id")
            val ctx = ctxRes.stdout.lowercase()
            rootLabel = when {
                "ksu" in ctx -> "KernelSU Root"
                "magisk" in ctx -> "Magisk Root"
                "apatch" in ctx -> "APatch Root"
                else -> "Root 已授权"
            }

            val tcpPort = readCurrentAdbTcpPort()
            if (!proxyServer.isRunning && tcpPort != null && tcpPort > 0) {
                unmanagedPort = tcpPort
            }

            val timeoutRes = RootShellExecutor.exec("settings get global adb_allowed_connection_time")
            val rawTimeout = timeoutRes.stdout.trim()
            timeoutDisabled = (rawTimeout == "0")

            keyRepository.reload()
        }

        _runtimeState.update {
            it.copy(
                rootAvailable = hasRoot,
                rootLabel = rootLabel,
                unmanagedTcpPort = if (proxyServer.isRunning) null else unmanagedPort,
                keyTimeoutDisabled = timeoutDisabled,
                networkAddresses = addrs
            )
        }
    }

    fun refreshNetworkAddresses() {
        _runtimeState.update {
            it.copy(networkAddresses = NetworkUtils.getLocalIpv4Addresses())
        }
    }

    suspend fun setKeyTimeoutDisabled(disabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        if (!RootShellExecutor.isRootAvailable()) {
            return@withContext Result.failure(IllegalStateException("需要 Root 权限才能修改系统 ADB 授权超时"))
        }
        val targetValue = if (disabled) "0" else DEFAULT_KEY_TIMEOUT_MS.toString()
        val res = RootShellExecutor.exec("settings put global adb_allowed_connection_time $targetValue")
        if (!res.isSuccess) {
            return@withContext Result.failure(
                IllegalStateException(res.stderr.ifBlank { "设置 adb_allowed_connection_time 失败" })
            )
        }
        _runtimeState.update { it.copy(keyTimeoutDisabled = disabled) }
        auditLogRepository.recordAsync(
            category = AuditCategory.ADMIN,
            action = "KEY_TIMEOUT_UPDATED",
            detail = if (disabled) "已禁用 ADB 密钥 7 天自动过期 (adb_allowed_connection_time=0)"
            else "已恢复 ADB 密钥默认 7 天过期 (604800000ms)"
        )
        Result.success(Unit)
    }

    suspend fun stopUnmanagedTcpAdb(): Result<Unit> = lifecycleMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!RootShellExecutor.isRootAvailable()) {
                return@withContext Result.failure(IllegalStateException("未获取 Root 权限"))
            }
            _runtimeState.update { it.copy(isBusy = true, lastError = null) }
            val res = RootShellExecutor.exec(
                "setprop service.adb.tcp.port -1",
                "stop adbd",
                "start adbd"
            )
            _runtimeState.update {
                it.copy(
                    isBusy = false,
                    unmanagedTcpPort = if (res.isSuccess) null else readCurrentAdbTcpPort()
                )
            }
            if (res.isSuccess) {
                auditLogRepository.recordAsync(
                    category = AuditCategory.ADMIN,
                    action = "NATIVE_ADB_STOPPED",
                    detail = "已关闭未托管的系统原生 TCP ADB"
                )
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException(res.stderr.ifBlank { "关闭原生 TCP ADB 失败" }))
            }
        }
    }

    suspend fun startGateway(): Result<Unit> = lifecycleMutex.withLock {
        withContext(Dispatchers.IO) {
            if (proxyServer.isRunning) {
                refreshNetworkAddresses()
                return@withContext Result.success(Unit)
            }

            _runtimeState.update { it.copy(isBusy = true, lastError = null) }

            val hasRoot = RootShellExecutor.isRootAvailable()
            if (!hasRoot) {
                val msg = "未获取到 Root 权限，请在 Magisk / KernelSU / APatch 中授权"
                _runtimeState.update { it.copy(isBusy = false, rootAvailable = false, lastError = msg) }
                return@withContext Result.failure(IllegalStateException(msg))
            }

            val config = settingsStore.config.value
            val listenPort = config.listenPort
            if (listenPort !in ProxyConfig.MIN_VALID_PORT..ProxyConfig.MAX_VALID_PORT) {
                val msg = "外部监听端口无效: $listenPort"
                _runtimeState.update { it.copy(isBusy = false, lastError = msg) }
                return@withContext Result.failure(IllegalArgumentException(msg))
            }

            val originalTcpPort = readCurrentAdbTcpPort()

            val internalPort = try {
                when (config.internalPortMode) {
                    InternalPortMode.AUTO -> NetworkUtils.pickFreeInternalPort(excludePort = listenPort)
                    InternalPortMode.CUSTOM -> {
                        val p = config.customInternalPort
                        if (p !in ProxyConfig.MIN_VALID_PORT..ProxyConfig.MAX_VALID_PORT) {
                            throw IllegalArgumentException("内部转发端口无效: $p")
                        }
                        if (p == listenPort) {
                            throw IllegalArgumentException("外部监听端口与内部转发端口不能相同 ($p)")
                        }
                        p
                    }
                }
            } catch (e: Exception) {
                val msg = e.message ?: "端口选择失败"
                _runtimeState.update { it.copy(isBusy = false, lastError = msg) }
                return@withContext Result.failure(e)
            }

            // Reload authorized keys into memory before accepting any connections
            keyRepository.reload()

            // Save original USB debugging setting and ensure adb_enabled=1
            val adbEnabledRes = RootShellExecutor.exec("settings get global adb_enabled")
            val originalAdbEnabled = adbEnabledRes.stdout.trim().toIntOrNull()
            if (originalAdbEnabled != null) {
                settingsStore.saveOriginalAdbEnabled(originalAdbEnabled)
            }
            if (originalAdbEnabled == 0) {
                RootShellExecutor.exec("settings put global adb_enabled 1")
            }

            // 1. Apply firewall BEFORE starting adbd on internalPort (zero exposure window)
            val fwResult = FirewallController.applyRules(
                internalPort = internalPort,
                appUid = Process.myUid(),
                enforceUidIsolation = config.enforceUidFirewall
            ).getOrElse { err ->
                _runtimeState.update { it.copy(isBusy = false, lastError = err.message) }
                return@withContext Result.failure(err)
            }

            // 2. Configure adbd on internalPort and restart it (releases original port like 5555)
            val startAdbdRes = RootShellExecutor.exec(
                "setprop service.adb.tcp.port $internalPort",
                "stop adbd",
                "start adbd"
            )
            if (!startAdbdRes.isSuccess) {
                rollbackStart(originalTcpPort)
                val msg = "启动系统 adbd 失败: ${startAdbdRes.stderr.ifBlank { "exit ${startAdbdRes.code}" }}"
                _runtimeState.update { it.copy(isBusy = false, lastError = msg) }
                return@withContext Result.failure(IllegalStateException(msg))
            }

            // 3. Wait for adbd to listen on 127.0.0.1:<internalPort>
            val adbdReady = waitForLocalPortReady(internalPort, timeoutMs = 3500L)
            if (!adbdReady) {
                rollbackStart(originalTcpPort)
                val msg = "系统 adbd 未能在内部端口 $internalPort 就绪，请确认系统允许调试"
                _runtimeState.update { it.copy(isBusy = false, lastError = msg) }
                return@withContext Result.failure(IllegalStateException(msg))
            }

            // 4. Bind external TCP proxy on 0.0.0.0:<listenPort> with short retry (handles socket release right after stop adbd)
            val bindErr = startProxyWithRetry(listenPort, internalPort)
            if (bindErr != null) {
                rollbackStart(originalTcpPort)
                val msg = "监听端口 $listenPort 失败（可能被其他程序占用）: ${bindErr.message}"
                _runtimeState.update {
                    it.copy(
                        isBusy = false,
                        unmanagedTcpPort = originalTcpPort?.takeIf { p -> p > 0 },
                        lastError = msg
                    )
                }
                return@withContext Result.failure(bindErr)
            }

            val addrs = NetworkUtils.getLocalIpv4Addresses()
            _runtimeState.update {
                it.copy(
                    isRunning = true,
                    isBusy = false,
                    rootAvailable = true,
                    activeListenPort = listenPort,
                    activeInternalPort = internalPort,
                    unmanagedTcpPort = null,
                    firewallActive = fwResult.ingressBlocked,
                    lastError = fwResult.warning,
                    networkAddresses = addrs
                )
            }

            val fwNote = if (fwResult.uidIsolated) "双栈+UID隔离" else "双栈入站隔离"
            val takeoverNote = if (originalTcpPort != null && originalTcpPort > 0) {
                "（已接管原 :$originalTcpPort）"
            } else {
                ""
            }
            auditLogRepository.recordAsync(
                category = AuditCategory.ADMIN,
                action = "SERVICE_STARTED",
                detail = "开启无线 ADB 网关: 0.0.0.0:$listenPort → 127.0.0.1:$internalPort ($fwNote)$takeoverNote"
            )

            Result.success(Unit)
        }
    }

    suspend fun stopGateway(): Result<Unit> = lifecycleMutex.withLock {
        withContext(Dispatchers.IO) {
            _runtimeState.update { it.copy(isBusy = true, lastError = null) }

            proxyServer.stop()

            RootShellExecutor.exec(
                "setprop service.adb.tcp.port -1",
                "stop adbd",
                "start adbd"
            )
            FirewallController.clearRules()

            val config = settingsStore.config.value
            if (config.restoreUsbDebugOnStop && settingsStore.getOriginalAdbEnabled() == 0) {
                RootShellExecutor.exec("settings put global adb_enabled 0")
                settingsStore.saveOriginalAdbEnabled(null)
            }

            _runtimeState.update {
                it.copy(
                    isRunning = false,
                    isBusy = false,
                    activeInternalPort = 0,
                    unmanagedTcpPort = null,
                    firewallActive = false,
                    networkAddresses = NetworkUtils.getLocalIpv4Addresses()
                )
            }

            auditLogRepository.recordAsync(
                category = AuditCategory.ADMIN,
                action = "SERVICE_STOPPED",
                detail = "已停止无线 ADB 网关并清理防火墙规则"
            )

            Result.success(Unit)
        }
    }

    fun kickSession(sessionId: Long): Boolean = proxyServer.kickSession(sessionId)

    fun kickByFingerprint(md5Fingerprint: String): Int = proxyServer.kickByFingerprint(md5Fingerprint)

    private suspend fun readCurrentAdbTcpPort(): Int? {
        val res = RootShellExecutor.exec("getprop service.adb.tcp.port")
        if (!res.isSuccess) return null
        return res.stdout.trim().toIntOrNull()
    }

    private suspend fun startProxyWithRetry(listenPort: Int, internalPort: Int): Exception? {
        var lastError: Exception? = null
        repeat(12) { attempt ->
            try {
                proxyServer.start(listenPort = listenPort, internalPort = internalPort)
                return null
            } catch (e: Exception) {
                lastError = e
                if (attempt < 11) delay(150L)
            }
        }
        return lastError
    }

    private suspend fun rollbackStart(originalTcpPort: Int?) {
        proxyServer.stop()
        val restorePort = if (originalTcpPort != null && originalTcpPort > 0) originalTcpPort else -1
        RootShellExecutor.exec(
            "setprop service.adb.tcp.port $restorePort",
            "stop adbd",
            "start adbd"
        )
        FirewallController.clearRules()
    }

    private suspend fun waitForLocalPortReady(port: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val ok = try {
                Socket().use { s ->
                    s.connect(InetSocketAddress("127.0.0.1", port), 250)
                    true
                }
            } catch (_: Exception) {
                false
            }
            if (ok) return true
            delay(150L)
        }
        return false
    }

    companion object {
        private const val DEFAULT_KEY_TIMEOUT_MS = 604800000L // 7 days
    }
}
