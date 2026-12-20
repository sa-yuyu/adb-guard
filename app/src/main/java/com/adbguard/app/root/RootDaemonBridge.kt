package com.adbguard.app.root

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.IBinder
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.content.ContextCompat
import com.adbguard.app.data.net.NetworkUtils
import com.adbguard.app.data.store.AppSettingsStore
import com.adbguard.app.domain.codec.DaemonJsonCodec
import com.adbguard.app.domain.model.AdbPublicKey
import com.adbguard.app.domain.model.AuditLogEntry
import com.adbguard.app.domain.model.ConnectedDevice
import com.adbguard.app.domain.model.ProxyConfig
import com.adbguard.app.domain.model.ProxyRuntimeState
import com.adbguard.app.service.AdbTileService
import com.adbguard.app.service.GatewayNotificationHelper
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ipc.RootService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

class RootDaemonBridge(
    private val context: Context,
    val settingsStore: AppSettingsStore
) {
    companion object {
        private const val TAG = "RootDaemonBridge"
        private const val KNOCK_TIMEOUT_MS = 300L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private val _runtimeState = MutableStateFlow(
        ProxyRuntimeState(
            activeListenPort = settingsStore.config.value.listenPort,
            networkAddresses = NetworkUtils.getLocalIpv4Addresses()
        )
    )
    val runtimeState: StateFlow<ProxyRuntimeState> = _runtimeState.asStateFlow()

    private val _activeDevices = MutableStateFlow<List<ConnectedDevice>>(emptyList())
    val activeDevices: StateFlow<List<ConnectedDevice>> = _activeDevices.asStateFlow()

    private val _keys = MutableStateFlow<List<AdbPublicKey>>(emptyList())
    val keys: StateFlow<List<AdbPublicKey>> = _keys.asStateFlow()

    private val _logs = MutableStateFlow<List<AuditLogEntry>>(emptyList())
    val logs: StateFlow<List<AuditLogEntry>> = _logs.asStateFlow()

    private var uiBoundWanted = false
    private var bindInFlight = false
    private var libsuBound = false
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0
    private var knockDeferred: CompletableDeferred<IAdbGuardRoot?>? = null
    private var pendingKnockNonce: String? = null
    private val connectWaiters = mutableListOf<CompletableDeferred<IAdbGuardRoot?>>()
    private var activeRawBinder: IBinder? = null
    private var activeDeathRecipient: IBinder.DeathRecipient? = null

    @Volatile
    private var rootService: IAdbGuardRoot? = null

    private val directReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != DirectHandshake.ACTION_DIRECT_BINDER) return
            val gotNonce = intent.getStringExtra(DirectHandshake.EXTRA_NONCE)
            val bundle = intent.getBundleExtra(DirectHandshake.EXTRA_BUNDLE)
            val rawBinder = bundle?.getBinder(DirectHandshake.EXTRA_BINDER) ?: return
            onDirectBinderDelivered(rawBinder, gotNonce)
        }
    }

    fun onDirectBinderDelivered(rawBinder: IBinder, gotNonce: String?) {
        val expected = synchronized(lock) { pendingKnockNonce }
        if (expected != null && gotNonce != null && gotNonce != expected) {
            Log.w(TAG, "Ignored direct binder with mismatched nonce")
            return
        }
        handleBinderConnected(rawBinder, fromLibsu = false)
    }

    private val remoteCallback = object : IAdbGuardCallback.Stub() {
        override fun onSnapshotChanged(snapshotJson: String?) {
            applySnapshotJson(snapshotJson)
        }

        override fun onLogsChanged(logsJson: String?) {
            applyLogsJson(logsJson)
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service != null) {
                handleBinderConnected(service, fromLibsu = true)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            val deadBinder = synchronized(lock) {
                libsuBound = false
                activeRawBinder
            }
            if (deadBinder != null) {
                handleBinderDied(deadBinder)
            }
        }
    }

    init {
        ContextCompat.registerReceiver(
            context,
            directReceiver,
            IntentFilter(DirectHandshake.ACTION_DIRECT_BINDER),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    private fun daemonIntent(): Intent =
        Intent(context, AdbGuardRootService::class.java)
            .addCategory(RootService.CATEGORY_DAEMON_MODE)

    fun bindForUi(forceRecheckRoot: Boolean = false) {
        synchronized(lock) {
            uiBoundWanted = true
        }
        ensureBound(forceRecheckRoot = forceRecheckRoot)
    }

    fun unbindForUi() {
        val svc: IAdbGuardRoot?
        val rawBinder: IBinder?
        val recipient: IBinder.DeathRecipient?
        val wasLibsu: Boolean
        synchronized(lock) {
            uiBoundWanted = false
            reconnectJob?.cancel()
            reconnectJob = null
            reconnectAttempt = 0
            svc = rootService
            rawBinder = activeRawBinder
            recipient = activeDeathRecipient
            wasLibsu = libsuBound
            rootService = null
            activeRawBinder = null
            activeDeathRecipient = null
            bindInFlight = false
            libsuBound = false
        }
        if (rawBinder != null && recipient != null) {
            runCatching { rawBinder.unlinkToDeath(recipient, 0) }
        }

        scope.launch {
            if (svc != null) {
                runCatching { svc.unregisterCallback(remoteCallback) }
                runCatching { svc.notifyUiClosed() }
            }
            if (wasLibsu) {
                withContext(Dispatchers.Main.immediate) {
                    runCatching { RootService.unbind(serviceConnection) }
                }
            }
        }
    }

    private fun handleBinderConnected(rawBinder: IBinder, fromLibsu: Boolean) {
        val iface = IAdbGuardRoot.Stub.asInterface(rawBinder)
        val waiters: List<CompletableDeferred<IAdbGuardRoot?>>
        val knockWaiter: CompletableDeferred<IAdbGuardRoot?>?

        synchronized(lock) {
            if (rootService?.asBinder() === rawBinder) {
                if (fromLibsu) libsuBound = true
                return
            }
            val oldBinder = activeRawBinder
            val oldRecipient = activeDeathRecipient
            if (oldBinder != null && oldRecipient != null) {
                runCatching { oldBinder.unlinkToDeath(oldRecipient, 0) }
            }

            val recipient = IBinder.DeathRecipient { handleBinderDied(rawBinder) }
            runCatching { rawBinder.linkToDeath(recipient, 0) }

            activeRawBinder = rawBinder
            activeDeathRecipient = recipient
            rootService = iface
            bindInFlight = false
            reconnectAttempt = 0
            reconnectJob?.cancel()
            reconnectJob = null
            if (fromLibsu) libsuBound = true

            knockWaiter = knockDeferred
            knockDeferred = null
            pendingKnockNonce = null
            waiters = connectWaiters.toList()
            connectWaiters.clear()
        }

        Log.d(TAG, "Daemon connected via ${if (fromLibsu) "libsu" else "direct-knock"}")
        knockWaiter?.complete(iface)
        waiters.forEach { it.complete(iface) }

        scope.launch {
            runCatching {
                if (synchronized(lock) { uiBoundWanted }) {
                    iface.registerCallback(remoteCallback)
                }
                applySnapshotJson(iface.snapshotJson)
                applyLogsJson(iface.logsJson)
                iface.updateConfig(DaemonJsonCodec.encodeConfig(settingsStore.config.value))
                iface.requestRefresh()
            }.onFailure {
                Log.w(TAG, "Failed initial sync with daemon", it)
            }
        }
    }

    private fun handleBinderDied(deadBinder: IBinder) {
        val shouldReconnect: Boolean
        val waiters: List<CompletableDeferred<IAdbGuardRoot?>>
        synchronized(lock) {
            if (activeRawBinder !== deadBinder) return
            activeRawBinder = null
            activeDeathRecipient = null
            rootService = null
            bindInFlight = false
            libsuBound = false
            shouldReconnect = uiBoundWanted
            waiters = connectWaiters.toList()
            connectWaiters.clear()
        }
        waiters.forEach { it.complete(null) }
        if (shouldReconnect) {
            scheduleReconnect()
        }
    }

    private fun ensureBound(forceRecheckRoot: Boolean = false) {
        synchronized(lock) {
            if (rootService?.asBinder()?.isBinderAlive == true || bindInFlight) return
            bindInFlight = true
        }

        val wasDenied = _runtimeState.value.rootAvailable == false

        scope.launch {
            // Fast path: knock already-running uid 0 daemon via FileObserver + DirectHandshake (~20ms)
            if (!(forceRecheckRoot && wasDenied)) {
                val nonce = UUID.randomUUID().toString()
                val knockWaiter = CompletableDeferred<IAdbGuardRoot?>()
                synchronized(lock) {
                    if (rootService?.asBinder()?.isBinderAlive == true) {
                        bindInFlight = false
                        return@launch
                    }
                    pendingKnockNonce = nonce
                    knockDeferred = knockWaiter
                }
                runCatching {
                    context.filesDir.mkdirs()
                    File(context.filesDir, DirectHandshake.KNOCK_FILE_NAME).writeText(nonce)
                }
                val delivered = withTimeoutOrNull(KNOCK_TIMEOUT_MS) { knockWaiter.await() }
                synchronized(lock) {
                    if (knockDeferred === knockWaiter) {
                        knockDeferred = null
                        pendingKnockNonce = null
                    }
                }
                if (delivered != null) return@launch
            }

            // Cold path: check root and bind via libsu CATEGORY_DAEMON_MODE
            val hasRoot = runCatching {
                if (forceRecheckRoot) {
                    Shell.getCachedShell()?.let {
                        if (!it.isRoot) it.close()
                    }
                }
                Shell.getShell().isRoot
            }.getOrDefault(false)

            if (!hasRoot) {
                val waiters = synchronized(lock) {
                    bindInFlight = false
                    connectWaiters.toList().also { connectWaiters.clear() }
                }
                _runtimeState.update {
                    it.copy(
                        rootAvailable = false,
                        rootLabel = null,
                        networkAddresses = NetworkUtils.getLocalIpv4Addresses()
                    )
                }
                waiters.forEach { it.complete(null) }
                return@launch
            }

            withContext(Dispatchers.Main) {
                val stillNeed = synchronized(lock) {
                    rootService?.asBinder()?.isBinderAlive != true &&
                        (uiBoundWanted || connectWaiters.isNotEmpty())
                }
                if (!stillNeed) {
                    synchronized(lock) { bindInFlight = false }
                    return@withContext
                }
                synchronized(lock) { libsuBound = true }
                runCatching {
                    RootService.bind(daemonIntent(), serviceConnection)
                }.onFailure { err ->
                    val waiters = synchronized(lock) {
                        bindInFlight = false
                        libsuBound = false
                        connectWaiters.toList().also { connectWaiters.clear() }
                    }
                    waiters.forEach { it.complete(null) }
                    Log.e(TAG, "RootService.bind failed", err)
                    if (synchronized(lock) { uiBoundWanted }) {
                        scheduleReconnect()
                    }
                }
            }
        }
    }

    private suspend fun awaitService(timeoutMs: Long = 10_000L): IAdbGuardRoot? {
        rootService?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        val deferred = CompletableDeferred<IAdbGuardRoot?>()
        synchronized(lock) {
            rootService?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
            connectWaiters.add(deferred)
        }
        ensureBound(forceRecheckRoot = false)
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    private fun scheduleReconnect() {
        val shouldSchedule = synchronized(lock) {
            uiBoundWanted && reconnectJob?.isActive != true
        }
        if (!shouldSchedule) return
        reconnectJob = scope.launch {
            val delayMs = (1_000L shl reconnectAttempt.coerceAtMost(4)).coerceAtMost(12_000L)
            reconnectAttempt++
            delay(delayMs)
            if (synchronized(lock) { uiBoundWanted }) {
                ensureBound(forceRecheckRoot = false)
            }
        }
    }

    private suspend fun releaseHeadlessIfUnused(svc: IAdbGuardRoot) {
        if (synchronized(lock) { uiBoundWanted }) return
        runCatching { svc.notifyUiClosed() }
        val wasLibsu = synchronized(lock) {
            if (uiBoundWanted) {
                false
            } else {
                val prev = libsuBound
                libsuBound = false
                activeRawBinder?.let { raw ->
                    activeDeathRecipient?.let { rec -> runCatching { raw.unlinkToDeath(rec, 0) } }
                }
                activeRawBinder = null
                activeDeathRecipient = null
                rootService = null
                prev
            }
        }
        if (wasLibsu) {
            withContext(Dispatchers.Main.immediate) {
                runCatching { RootService.unbind(serviceConnection) }
            }
        }
    }

    // ---- Public Commands ----

    suspend fun requestRefresh() {
        val svc = rootService?.takeIf { it.asBinder().isBinderAlive }
        if (svc == null) {
            ensureBound(forceRecheckRoot = true)
            return
        }
        withContext(Dispatchers.IO) {
            runCatching { svc.requestRefresh() }
        }
    }

    fun updateConfig(transform: (ProxyConfig) -> ProxyConfig) {
        settingsStore.updateConfig(transform)
        val encoded = DaemonJsonCodec.encodeConfig(settingsStore.config.value)
        scope.launch {
            runCatching { rootService?.updateConfig(encoded) }
        }
    }

    suspend fun startGateway(): Result<Unit> = withContext(Dispatchers.IO) {
        val svc = awaitService() ?: return@withContext Result.failure(IllegalStateException("未能连接到 Root 守护进程"))
        val res = runCatching {
            val reply = svc.startGateway(DaemonJsonCodec.encodeConfig(settingsStore.config.value))
            if (reply != "OK") throw IllegalStateException(reply)
            applySnapshotJson(svc.snapshotJson)
            applyLogsJson(svc.logsJson)
        }
        releaseHeadlessIfUnused(svc)
        res
    }

    suspend fun stopGateway(): Result<Unit> = withContext(Dispatchers.IO) {
        val svc = awaitService() ?: return@withContext Result.failure(IllegalStateException("未能连接到 Root 守护进程"))
        val res = runCatching {
            val reply = svc.stopGateway(DaemonJsonCodec.encodeConfig(settingsStore.config.value))
            if (reply != "OK") throw IllegalStateException(reply)
            applySnapshotJson(svc.snapshotJson)
            applyLogsJson(svc.logsJson)
        }
        releaseHeadlessIfUnused(svc)
        res
    }

    suspend fun restartGateway(): Result<Unit> = withContext(Dispatchers.IO) {
        val svc = awaitService() ?: return@withContext Result.failure(IllegalStateException("未能连接到 Root 守护进程"))
        val res = runCatching {
            val reply = svc.restartGateway(DaemonJsonCodec.encodeConfig(settingsStore.config.value))
            if (reply != "OK") throw IllegalStateException(reply)
            applySnapshotJson(svc.snapshotJson)
            applyLogsJson(svc.logsJson)
        }
        releaseHeadlessIfUnused(svc)
        res
    }

    suspend fun stopUnmanagedTcpAdb(): Result<Unit> = withContext(Dispatchers.IO) {
        val svc = awaitService() ?: return@withContext Result.failure(IllegalStateException("未能连接到 Root 守护进程"))
        runCatching {
            val reply = svc.stopUnmanagedTcpAdb()
            if (reply != "OK") throw IllegalStateException(reply)
            applySnapshotJson(svc.snapshotJson)
        }
    }

    suspend fun toggleFromTile(): Result<Boolean> = withContext(Dispatchers.IO) {
        val svc = awaitService() ?: return@withContext Result.failure(IllegalStateException("未能连接到 Root 守护进程"))
        val res = runCatching {
            val snap = DaemonJsonCodec.decodeSnapshot(svc.snapshotJson)
            val currentlyRunning = snap?.runtimeState?.isRunning == true
            val cfgJson = DaemonJsonCodec.encodeConfig(settingsStore.config.value)
            val reply = if (currentlyRunning) svc.stopGateway(cfgJson) else svc.startGateway(cfgJson)
            if (reply != "OK") throw IllegalStateException(reply)
            applySnapshotJson(svc.snapshotJson)
            !currentlyRunning
        }
        releaseHeadlessIfUnused(svc)
        res
    }

    suspend fun queryLiveStatusForTile() = withContext(Dispatchers.IO) {
        // Fast non-blocking knock to sync QS tile with already-running daemon
        if (rootService?.asBinder()?.isBinderAlive == true) {
            runCatching { applySnapshotJson(rootService?.snapshotJson) }
            return@withContext
        }
        val nonce = UUID.randomUUID().toString()
        val waiter = CompletableDeferred<IAdbGuardRoot?>()
        synchronized(lock) {
            pendingKnockNonce = nonce
            knockDeferred = waiter
        }
        runCatching {
            context.filesDir.mkdirs()
            File(context.filesDir, DirectHandshake.KNOCK_FILE_NAME).writeText(nonce)
        }
        val svc = withTimeoutOrNull(KNOCK_TIMEOUT_MS) { waiter.await() }
        synchronized(lock) {
            if (knockDeferred === waiter) {
                knockDeferred = null
                pendingKnockNonce = null
            }
        }
        if (svc != null) {
            runCatching { applySnapshotJson(svc.snapshotJson) }
            releaseHeadlessIfUnused(svc)
        }
    }

    suspend fun kickSession(sessionId: Long): Boolean = withContext(Dispatchers.IO) {
        runCatching { rootService?.kickSession(sessionId) == true }.getOrDefault(false)
    }

    suspend fun reloadKeys(): Result<Unit> = withContext(Dispatchers.IO) {
        val svc = awaitService() ?: return@withContext Result.failure(IllegalStateException("Root 守护进程未连接"))
        runCatching {
            val reply = svc.reloadKeys()
            if (reply != "OK") throw IllegalStateException(reply)
            applySnapshotJson(svc.snapshotJson)
        }
    }

    suspend fun importKeys(rawText: String, optionalAlias: String?): Result<Int> = withContext(Dispatchers.IO) {
        val svc = awaitService() ?: return@withContext Result.failure(IllegalStateException("Root 守护进程未连接"))
        runCatching {
            val reply = svc.importKeys(rawText, optionalAlias.orEmpty())
            if (!reply.startsWith("OK:")) throw IllegalStateException(reply)
            applySnapshotJson(svc.snapshotJson)
            reply.removePrefix("OK:").toIntOrNull() ?: 0
        }
    }

    suspend fun deleteKey(md5Fingerprint: String): Result<Unit> = withContext(Dispatchers.IO) {
        val svc = awaitService() ?: return@withContext Result.failure(IllegalStateException("Root 守护进程未连接"))
        runCatching {
            val reply = svc.deleteKey(md5Fingerprint)
            if (reply != "OK") throw IllegalStateException(reply)
            applySnapshotJson(svc.snapshotJson)
        }
    }

    suspend fun clearAllKeys(): Result<Unit> = withContext(Dispatchers.IO) {
        val svc = awaitService() ?: return@withContext Result.failure(IllegalStateException("Root 守护进程未连接"))
        runCatching {
            val reply = svc.clearAllKeys()
            if (reply != "OK") throw IllegalStateException(reply)
            applySnapshotJson(svc.snapshotJson)
        }
    }

    suspend fun setKeyDisabled(md5Fingerprint: String, disabled: Boolean): Int = withContext(Dispatchers.IO) {
        val svc = awaitService() ?: return@withContext 0
        runCatching {
            val kicked = if (disabled) svc.kickByFingerprint(md5Fingerprint) else 0
            svc.setKeyDisabled(md5Fingerprint, disabled)
            kicked
        }.getOrDefault(0)
    }

    suspend fun setKeyAlias(md5Fingerprint: String, alias: String) = withContext(Dispatchers.IO) {
        runCatching { rootService?.setKeyAlias(md5Fingerprint, alias) }
    }

    suspend fun setKeyTimeoutDisabled(disabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        val svc = awaitService() ?: return@withContext Result.failure(IllegalStateException("Root 守护进程未连接"))
        runCatching {
            val reply = svc.setKeyTimeoutDisabled(disabled)
            if (reply != "OK") throw IllegalStateException(reply)
            applySnapshotJson(svc.snapshotJson)
        }
    }

    suspend fun clearLogs() = withContext(Dispatchers.IO) {
        runCatching { rootService?.clearLogs() }
    }

    fun syncNotificationFromCurrentState() {
        val rs = _runtimeState.value
        val online = _activeDevices.value.size
        if (rs.isRunning) {
            GatewayNotificationHelper.showRunning(
                context = context,
                listenPort = rs.activeListenPort,
                primaryIp = rs.networkAddresses.firstOrNull()?.address,
                onlineCount = online
            )
        } else {
            GatewayNotificationHelper.cancel(context)
        }
    }

    private fun applySnapshotJson(raw: String?) {
        val snap = DaemonJsonCodec.decodeSnapshot(raw) ?: return
        _runtimeState.value = snap.runtimeState
        _activeDevices.value = snap.activeDevices
        _keys.value = snap.keys
        syncNotificationFromCurrentState()
        requestTileSync()
    }

    private fun applyLogsJson(raw: String?) {
        _logs.value = DaemonJsonCodec.decodeLogs(raw)
    }

    private fun requestTileSync() {
        runCatching {
            TileService.requestListeningState(
                context,
                ComponentName(context, AdbTileService::class.java)
            )
        }
    }
}
