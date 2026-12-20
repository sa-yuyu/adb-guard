package com.adbguard.app.root

import android.content.AttributionSource
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.FileObserver
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteCallbackList
import android.util.Log
import com.adbguard.app.data.db.AuditLogRepository
import com.adbguard.app.data.repo.AdbGatewayController
import com.adbguard.app.data.repo.AdbKeyRepository
import com.adbguard.app.data.store.AppSettingsStore
import com.adbguard.app.domain.codec.DaemonJsonCodec
import com.adbguard.app.domain.codec.DaemonSnapshot
import com.topjohnwu.superuser.ipc.RootService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Independent uid 0 root daemon service (libsu CATEGORY_DAEMON_MODE), inspired by NetPilot.
 *
 * Keeps the ADB TCP transparent proxy, RSA key verification, iptables isolation, and SQLite
 * audit logging alive even if the UI app is swiped away, killed by LMK, or force-stopped.
 * Reconnects to UI instantly via FileObserver + DirectHandshake broadcast.
 */
class AdbGuardRootService : RootService() {

    companion object {
        private const val TAG = "AdbGuardRootService"
        private const val DAEMON_CONFIG_FILE = "daemon_config.json"
    }

    private val daemonScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callbacks = RemoteCallbackList<IAdbGuardCallback>()
    private val broadcastLock = Any()
    private val running = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)

    private lateinit var settingsStore: AppSettingsStore
    private lateinit var auditLogRepository: AuditLogRepository
    private lateinit var keyRepository: AdbKeyRepository
    private lateinit var gatewayController: AdbGatewayController

    private var knockObserver: FileObserver? = null

    @Volatile
    private var cachedSnapshotJson: String = "{}"

    @Volatile
    private var cachedLogsJson: String = "[]"

    private data class NotifKey(
        val running: Boolean,
        val listenPort: Int,
        val primaryIp: String?,
        val onlineCount: Int
    )

    @Volatile
    private var lastNotifKey: NotifKey? = null

    private val binder = object : IAdbGuardRoot.Stub() {
        override fun registerCallback(callback: IAdbGuardCallback?) {
            if (callback != null) {
                callbacks.register(callback)
                runCatching {
                    callback.onSnapshotChanged(cachedSnapshotJson)
                    callback.onLogsChanged(cachedLogsJson)
                }
            }
        }

        override fun unregisterCallback(callback: IAdbGuardCallback?) {
            if (callback != null) {
                callbacks.unregister(callback)
            }
        }

        override fun getSnapshotJson(): String = cachedSnapshotJson

        override fun getLogsJson(): String = cachedLogsJson

        override fun startGateway(configJson: String?): String {
            stopping.set(false)
            applyConfigFromJson(configJson)
            return runBlocking {
                val res = gatewayController.startGateway()
                res.fold(
                    onSuccess = { "OK" },
                    onFailure = { it.message ?: "启动失败" }
                )
            }
        }

        override fun stopGateway(configJson: String?): String {
            applyConfigFromJson(configJson)
            return runBlocking {
                val res = gatewayController.stopGateway()
                res.fold(
                    onSuccess = { "OK" },
                    onFailure = { it.message ?: "停止失败" }
                )
            }
        }

        override fun restartGateway(configJson: String?): String {
            stopping.set(false)
            applyConfigFromJson(configJson)
            return runBlocking {
                gatewayController.stopGateway()
                val res = gatewayController.startGateway()
                res.fold(
                    onSuccess = { "OK" },
                    onFailure = { it.message ?: "重启失败" }
                )
            }
        }

        override fun stopUnmanagedTcpAdb(): String {
            return runBlocking {
                gatewayController.stopUnmanagedTcpAdb().fold(
                    onSuccess = { "OK" },
                    onFailure = { it.message ?: "关闭原生 ADB 失败" }
                )
            }
        }

        override fun updateConfig(configJson: String?) {
            applyConfigFromJson(configJson)
        }

        override fun kickSession(sessionId: Long): Boolean {
            return gatewayController.kickSession(sessionId)
        }

        override fun kickByFingerprint(md5Fingerprint: String?): Int {
            if (md5Fingerprint.isNullOrBlank()) return 0
            return gatewayController.kickByFingerprint(md5Fingerprint)
        }

        override fun reloadKeys(): String {
            return runBlocking {
                keyRepository.reload().fold(
                    onSuccess = { "OK" },
                    onFailure = { it.message ?: "读取密钥失败" }
                )
            }
        }

        override fun importKeys(rawText: String?, optionalAlias: String?): String {
            if (rawText.isNullOrBlank()) return "公钥内容为空"
            return runBlocking {
                keyRepository.importKeys(rawText, optionalAlias).fold(
                    onSuccess = { count -> "OK:$count" },
                    onFailure = { it.message ?: "导入失败" }
                )
            }
        }

        override fun deleteKey(md5Fingerprint: String?): String {
            if (md5Fingerprint.isNullOrBlank()) return "无效指纹"
            return runBlocking {
                gatewayController.kickByFingerprint(md5Fingerprint)
                keyRepository.deleteKey(md5Fingerprint).fold(
                    onSuccess = { "OK" },
                    onFailure = { it.message ?: "删除失败" }
                )
            }
        }

        override fun clearAllKeys(): String {
            return runBlocking {
                keyRepository.clearAllKeys().fold(
                    onSuccess = { "OK" },
                    onFailure = { it.message ?: "清空失败" }
                )
            }
        }

        override fun setKeyDisabled(md5Fingerprint: String?, disabled: Boolean) {
            if (md5Fingerprint.isNullOrBlank()) return
            daemonScope.launch {
                keyRepository.setKeyDisabled(md5Fingerprint, disabled)
                if (disabled) {
                    gatewayController.kickByFingerprint(md5Fingerprint)
                }
            }
        }

        override fun setKeyAlias(md5Fingerprint: String?, alias: String?) {
            if (md5Fingerprint.isNullOrBlank()) return
            keyRepository.setKeyAlias(md5Fingerprint, alias.orEmpty())
        }

        override fun setKeyTimeoutDisabled(disabled: Boolean): String {
            return runBlocking {
                gatewayController.setKeyTimeoutDisabled(disabled).fold(
                    onSuccess = { "OK" },
                    onFailure = { it.message ?: "设置失败" }
                )
            }
        }

        override fun clearLogs() {
            daemonScope.launch {
                auditLogRepository.clearAll()
            }
        }

        override fun requestRefresh() {
            daemonScope.launch {
                gatewayController.checkEnvironment()
            }
        }

        override fun notifyUiClosed() {
            if (!gatewayController.runtimeState.value.isRunning) {
                requestStopSelfSafely()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        running.set(true)
        stopping.set(false)

        // Daemon runs at uid 0; use dedicated preference & database files so ownership never clashes with UI uid
        settingsStore = AppSettingsStore(this, prefsName = "adb_guard_daemon_settings")
        loadPersistedDaemonConfig()
        auditLogRepository = AuditLogRepository(this, dbName = "adb_guard_daemon_audit.db")
        keyRepository = AdbKeyRepository(settingsStore, auditLogRepository)
        gatewayController = AdbGatewayController(settingsStore, keyRepository, auditLogRepository)

        daemonScope.launch {
            combine(
                gatewayController.runtimeState,
                gatewayController.activeDevices,
                keyRepository.keys
            ) { rs, devices, keys ->
                DaemonSnapshot(rs, devices, keys)
            }.collect { snapshot ->
                val encoded = DaemonJsonCodec.encodeSnapshot(snapshot)
                cachedSnapshotJson = encoded
                broadcastSnapshot(encoded)

                val key = NotifKey(
                    running = snapshot.runtimeState.isRunning,
                    listenPort = snapshot.runtimeState.activeListenPort,
                    primaryIp = snapshot.runtimeState.networkAddresses.firstOrNull()?.address,
                    onlineCount = snapshot.activeDevices.size
                )
                if (key != lastNotifKey) {
                    lastNotifKey = key
                    syncNotificationViaContentProvider(key)
                }
            }
        }

        daemonScope.launch {
            auditLogRepository.logs.collect { logs ->
                val encoded = DaemonJsonCodec.encodeLogs(logs)
                cachedLogsJson = encoded
                broadcastLogs(encoded)
            }
        }

        daemonScope.launch {
            gatewayController.checkEnvironment()
        }

        startKnockObserver()
        daemonScope.launch {
            deliverBinderToApp()
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onUnbind(intent: Intent): Boolean {
        if (!gatewayController.runtimeState.value.isRunning) {
            requestStopSelfSafely()
        }
        return true
    }

    override fun onDestroy() {
        running.set(false)
        knockObserver?.stopWatching()
        knockObserver = null
        runBlocking {
            if (gatewayController.runtimeState.value.isRunning) {
                gatewayController.stopGateway()
            }
        }
        daemonScope.cancel()
        callbacks.kill()
        super.onDestroy()
    }

    private fun requestStopSelfSafely() {
        if (stopping.compareAndSet(false, true)) {
            mainHandler.post {
                if (!gatewayController.runtimeState.value.isRunning) {
                    stopSelf()
                } else {
                    stopping.set(false)
                }
            }
        }
    }

    private fun applyConfigFromJson(configJson: String?) {
        val parsed = DaemonJsonCodec.decodeConfig(configJson) ?: return
        settingsStore.updateConfig { parsed }
        runCatching {
            val dir = File(filesDir, "daemon").apply { mkdirs() }
            File(dir, DAEMON_CONFIG_FILE).writeText(DaemonJsonCodec.encodeConfig(parsed))
        }
    }

    private fun loadPersistedDaemonConfig() {
        runCatching {
            val f = File(File(filesDir, "daemon"), DAEMON_CONFIG_FILE)
            if (f.isFile) {
                DaemonJsonCodec.decodeConfig(f.readText())?.let { cfg ->
                    settingsStore.updateConfig { cfg }
                }
            }
        }
    }

    private fun broadcastSnapshot(payload: String) {
        synchronized(broadcastLock) {
            val count = callbacks.beginBroadcast()
            try {
                for (i in 0 until count) {
                    runCatching { callbacks.getBroadcastItem(i).onSnapshotChanged(payload) }
                }
            } finally {
                callbacks.finishBroadcast()
            }
        }
    }

    private fun broadcastLogs(payload: String) {
        synchronized(broadcastLock) {
            val count = callbacks.beginBroadcast()
            try {
                for (i in 0 until count) {
                    runCatching { callbacks.getBroadcastItem(i).onLogsChanged(payload) }
                }
            } finally {
                callbacks.finishBroadcast()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun startKnockObserver() {
        runCatching {
            filesDir.mkdirs()
            val observer = object : FileObserver(filesDir.absolutePath, CLOSE_WRITE or MOVED_TO) {
                override fun onEvent(event: Int, path: String?) {
                    if (path == DirectHandshake.KNOCK_FILE_NAME && running.get()) {
                        daemonScope.launch {
                            deliverBinderToApp()
                        }
                    }
                }
            }
            observer.startWatching()
            knockObserver = observer
        }.onFailure {
            Log.w(TAG, "Failed starting FileObserver on filesDir", it)
        }
    }

    private fun deliverBinderToApp() {
        val nonce = runCatching {
            File(filesDir, DirectHandshake.KNOCK_FILE_NAME)
                .takeIf { it.isFile }
                ?.readText()
                ?.trim()
                .orEmpty()
        }.getOrDefault("")

        // Primary fast path: synchronous ContentProvider.call() (~5ms, bypasses BroadcastQueue!)
        if (deliverBinderViaContentProvider(nonce)) {
            Log.d(TAG, "Delivered direct binder via ContentProvider (nonce=${nonce.take(8)})")
            return
        }

        // Fallback: direct foreground broadcast
        runCatching {
            val bundle = Bundle().apply {
                putBinder(DirectHandshake.EXTRA_BINDER, binder)
            }
            val intent = Intent(DirectHandshake.ACTION_DIRECT_BINDER).apply {
                setPackage(packageName)
                addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                putExtra(DirectHandshake.EXTRA_NONCE, nonce)
                putExtra(DirectHandshake.EXTRA_BUNDLE, bundle)
            }
            sendBroadcast(intent)
            Log.d(TAG, "Delivered direct binder via broadcast fallback (nonce=${nonce.take(8)})")
        }.onFailure {
            Log.w(TAG, "deliverBinderToApp failed: ${it.message}")
        }
    }

    private fun deliverBinderViaContentProvider(nonce: String): Boolean {
        val extras = Bundle().apply {
            putBinder(DirectHandshake.EXTRA_BINDER, binder)
        }
        return callDirectProvider(
            method = DirectBinderProvider.METHOD_DELIVER_BINDER,
            arg = nonce,
            extras = extras
        )
    }

    private fun syncNotificationViaContentProvider(key: NotifKey) {
        val extras = Bundle().apply {
            putBoolean(DirectBinderProvider.EXTRA_RUNNING, key.running)
            putInt(DirectBinderProvider.EXTRA_LISTEN_PORT, key.listenPort)
            if (key.primaryIp != null) {
                putString(DirectBinderProvider.EXTRA_PRIMARY_IP, key.primaryIp)
            }
            putInt(DirectBinderProvider.EXTRA_ONLINE_COUNT, key.onlineCount)
        }
        callDirectProvider(
            method = DirectBinderProvider.METHOD_SYNC_NOTIFICATION,
            arg = null,
            extras = extras
        )
    }

    private fun callDirectProvider(method: String, arg: String?, extras: Bundle): Boolean {
        return runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val rawAm = smClass.getMethod("getService", String::class.java).invoke(null, "activity") as? IBinder
                ?: return false
            val amStub = Class.forName("android.app.IActivityManager\$Stub")
            val am = amStub.getMethod("asInterface", IBinder::class.java).invoke(null, rawAm)
                ?: return false

            val token = Binder()
            val getProvider = am.javaClass.getMethod(
                "getContentProviderExternal",
                String::class.java,
                Int::class.javaPrimitiveType,
                IBinder::class.java,
                String::class.java
            )
            val holder = getProvider.invoke(am, DirectBinderProvider.AUTHORITY, 0, token, TAG)
                ?: return false

            try {
                val provider = holder.javaClass.getField("provider").get(holder) ?: return false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val attr = AttributionSource.Builder(0)
                        .setPackageName("root")
                        .build()
                    val callMethod = provider.javaClass.getMethod(
                        "call",
                        AttributionSource::class.java,
                        String::class.java,
                        String::class.java,
                        String::class.java,
                        Bundle::class.java
                    )
                    callMethod.invoke(
                        provider,
                        attr,
                        DirectBinderProvider.AUTHORITY,
                        method,
                        arg,
                        extras
                    )
                } else {
                    val callMethod = provider.javaClass.getMethod(
                        "call",
                        String::class.java,
                        String::class.java,
                        String::class.java,
                        String::class.java,
                        Bundle::class.java
                    )
                    callMethod.invoke(
                        provider,
                        "root",
                        DirectBinderProvider.AUTHORITY,
                        method,
                        arg,
                        extras
                    )
                }
                true
            } finally {
                runCatching {
                    am.javaClass.getMethod(
                        "removeContentProviderExternalAsUser",
                        String::class.java,
                        IBinder::class.java,
                        Int::class.javaPrimitiveType
                    ).invoke(am, DirectBinderProvider.AUTHORITY, token, 0)
                }
            }
        }.onFailure { t ->
            val cause = t.cause ?: t
            Log.w(TAG, "callDirectProvider($method) failed: ${cause.javaClass.simpleName}: ${cause.message}")
        }.getOrDefault(false)
    }
}
