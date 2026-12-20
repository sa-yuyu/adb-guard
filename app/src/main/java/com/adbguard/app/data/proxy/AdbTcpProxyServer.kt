package com.adbguard.app.data.proxy

import com.adbguard.app.data.db.AuditLogRepository
import com.adbguard.app.data.repo.AdbKeyRepository
import com.adbguard.app.data.store.AppSettingsStore
import com.adbguard.app.domain.crypto.AdbKeyCrypto
import com.adbguard.app.domain.model.AuditCategory
import com.adbguard.app.domain.model.ConnectedDevice
import com.adbguard.app.domain.model.SessionState
import com.adbguard.app.domain.protocol.AdbProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Local transparent TCP proxy for ADB over TCP.
 *
 * Binds 0.0.0.0:<listenPort> and forwards traffic to 127.0.0.1:<internalPort>.
 * Inspects plaintext A_AUTH handshake packets to cryptographically match each client
 * TCP connection to the exact authorized RSA public key in /data/misc/adb/adb_keys,
 * enforces disabled-key and unknown-key policies, supports per-session kick, and
 * optionally records A_OPEN / sync command audit logs.
 */
class AdbTcpProxyServer(
    private val keyRepository: AdbKeyRepository,
    private val settingsStore: AppSettingsStore,
    private val auditLogRepository: AuditLogRepository
) {
    private val running = AtomicBoolean(false)
    private val sessionIdGen = AtomicLong(1L)
    private val sessions = ConcurrentHashMap<Long, ProxySession>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var executor: ExecutorService? = null

    private val _activeDevices = MutableStateFlow<List<ConnectedDevice>>(emptyList())
    val activeDevices: StateFlow<List<ConnectedDevice>> = _activeDevices.asStateFlow()

    val isRunning: Boolean get() = running.get()

    fun start(listenPort: Int, internalPort: Int) {
        if (!running.compareAndSet(false, true)) return

        val srv = ServerSocket()
        srv.reuseAddress = true
        try {
            srv.bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), listenPort))
        } catch (e: Exception) {
            running.set(false)
            runCatching { srv.close() }
            throw e
        }

        serverSocket = srv
        val pool = Executors.newCachedThreadPool()
        executor = pool

        pool.execute {
            while (running.get() && !srv.isClosed) {
                val clientSocket = try {
                    srv.accept()
                } catch (_: IOException) {
                    break
                }
                val id = sessionIdGen.getAndIncrement()
                val session = ProxySession(
                    sessionId = id,
                    clientSocket = clientSocket,
                    internalPort = internalPort
                )
                sessions[id] = session
                publishSessions()
                pool.execute { session.run(pool) }
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null

        val snapshot = sessions.values.toList()
        snapshot.forEach { it.close(kicked = false, reason = "代理服务已停止") }
        sessions.clear()
        publishSessions()

        executor?.shutdownNow()
        executor = null
    }

    fun kickSession(sessionId: Long): Boolean {
        val session = sessions[sessionId] ?: return false
        session.close(kicked = true, reason = "管理员手动断开连接")
        return true
    }

    fun kickByFingerprint(md5Fingerprint: String): Int {
        var count = 0
        sessions.values.forEach { session ->
            if (session.matchedKey.get()?.md5Fingerprint == md5Fingerprint) {
                session.close(kicked = true, reason = "关联公钥被禁用或删除")
                count++
            }
        }
        return count
    }

    private fun publishSessions() {
        val list = sessions.values
            .map { it.toConnectedDevice() }
            .sortedByDescending { it.connectedAtMillis }
        _activeDevices.value = list
    }

    private data class MatchedKeyInfo(
        val md5Fingerprint: String,
        val comment: String,
        val label: String,
        val newlyAuthorized: Boolean = false
    )

    private inner class ProxySession(
        val sessionId: Long,
        private val clientSocket: Socket,
        private val internalPort: Int
    ) {
        val remoteIp: String = clientSocket.inetAddress?.hostAddress ?: "unknown"
        val remotePort: Int = clientSocket.port
        val connectedAtMillis: Long = System.currentTimeMillis()

        val matchedKey = AtomicReference<MatchedKeyInfo?>(null)
        private val lastToken = AtomicReference<ByteArray?>(null)
        private val authenticated = AtomicBoolean(false)
        private val closed = AtomicBoolean(false)
        private val kickedByUser = AtomicBoolean(false)
        private val blockedReason = AtomicReference<String?>(null)
        private val closeReason = AtomicReference<String?>(null)

        private val txBytes = AtomicLong(0L)
        private val rxBytes = AtomicLong(0L)
        private val lastCommand = AtomicReference<String?>(null)

        // Track active sync stream localIds (client's arg0 in A_OPEN)
        private val syncStreamIds = Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>())

        @Volatile
        private var upstreamSocket: Socket? = null

        fun toConnectedDevice(): ConnectedDevice {
            val key = matchedKey.get()
            val label = if (key != null) {
                keyRepository.resolveDisplayName(key.md5Fingerprint, key.comment)
            } else {
                "认证中..."
            }
            return ConnectedDevice(
                sessionId = sessionId,
                remoteIp = remoteIp,
                remotePort = remotePort,
                keyFingerprint = key?.md5Fingerprint,
                keyLabel = label,
                keyComment = key?.comment.orEmpty(),
                connectedAtMillis = connectedAtMillis,
                state = if (authenticated.get()) SessionState.CONNECTED else SessionState.AUTHENTICATING,
                txBytes = txBytes.get(),
                rxBytes = rxBytes.get(),
                lastCommand = lastCommand.get()
            )
        }

        fun run(pool: ExecutorService) {
            try {
                clientSocket.tcpNoDelay = true
                val upstream = Socket()
                upstream.tcpNoDelay = true
                upstream.connect(InetSocketAddress("127.0.0.1", internalPort), 3000)
                upstreamSocket = upstream

                val upstreamToClientFuture = pool.submit {
                    pumpUpstreamToClient(upstream.getInputStream(), clientSocket.getOutputStream())
                }
                pumpClientToUpstream(clientSocket.getInputStream(), upstream.getOutputStream())
                runCatching { upstreamToClientFuture.get() }
            } catch (_: Exception) {
                // Connection closed or failed
            } finally {
                finalizeSession()
            }
        }

        fun close(kicked: Boolean, reason: String) {
            if (kicked) kickedByUser.set(true)
            closeReason.compareAndSet(null, reason)
            runCatching { clientSocket.close() }
            runCatching { upstreamSocket?.close() }
        }

        private fun blockAndClose(action: String, detail: String, fp: String?, label: String?) {
            blockedReason.compareAndSet(null, detail)
            auditLogRepository.recordAsync(
                category = AuditCategory.BLOCKED,
                action = action,
                remoteIp = remoteIp,
                keyFingerprint = fp,
                keyLabel = label,
                detail = detail
            )
            close(kicked = false, reason = detail)
        }

        private fun pumpClientToUpstream(input: InputStream, output: OutputStream) {
            val headerBuf = ByteArray(AdbProtocol.HEADER_SIZE)
            try {
                while (!closed.get()) {
                    // If already authenticated and command logging is disabled, switch to raw streaming
                    if (authenticated.get() && !settingsStore.config.value.recordCommandLogs) {
                        copyRaw(input, output, txBytes)
                        return
                    }

                    if (!readFully(input, headerBuf, AdbProtocol.HEADER_SIZE)) return
                    val header = AdbProtocol.parseHeader(headerBuf)
                    if (!header.isValid) {
                        // Desync fallback: forward raw bytes without breaking session
                        output.write(headerBuf)
                        output.flush()
                        txBytes.addAndGet(AdbProtocol.HEADER_SIZE.toLong())
                        copyRaw(input, output, txBytes)
                        return
                    }

                    when {
                        !authenticated.get() && header.command == AdbProtocol.A_AUTH -> {
                            val payload = ByteArray(header.dataLength)
                            if (header.dataLength > 0 && !readFully(input, payload, header.dataLength)) {
                                return
                            }
                            if (!handleClientAuthPacket(header.arg0, payload)) {
                                return
                            }
                            output.write(headerBuf)
                            if (payload.isNotEmpty()) output.write(payload)
                            output.flush()
                            txBytes.addAndGet((AdbProtocol.HEADER_SIZE + payload.size).toLong())
                        }

                        authenticated.get() &&
                            header.command == AdbProtocol.A_OPEN &&
                            header.dataLength in 1..4096 -> {
                            val payload = ByteArray(header.dataLength)
                            if (!readFully(input, payload, header.dataLength)) return
                            output.write(headerBuf)
                            output.write(payload)
                            output.flush()
                            txBytes.addAndGet((AdbProtocol.HEADER_SIZE + payload.size).toLong())

                            handleOpenAudit(header.arg0, payload)
                        }

                        authenticated.get() &&
                            header.command == AdbProtocol.A_WRTE &&
                            syncStreamIds.contains(header.arg0) &&
                            header.dataLength in 8..8192 -> {
                            val payload = ByteArray(header.dataLength)
                            if (!readFully(input, payload, header.dataLength)) return
                            output.write(headerBuf)
                            output.write(payload)
                            output.flush()
                            txBytes.addAndGet((AdbProtocol.HEADER_SIZE + payload.size).toLong())

                            handleSyncWriteAudit(payload)
                        }

                        else -> {
                            if (header.command == AdbProtocol.A_CLSE) {
                                syncStreamIds.remove(header.arg0)
                            }
                            output.write(headerBuf)
                            txBytes.addAndGet(AdbProtocol.HEADER_SIZE.toLong())
                            if (header.dataLength > 0) {
                                if (!streamExactBytes(input, output, header.dataLength, txBytes)) {
                                    return
                                }
                            }
                            output.flush()
                        }
                    }
                }
            } catch (_: IOException) {
                // Socket closed
            } finally {
                runCatching { upstreamSocket?.shutdownOutput() }
            }
        }

        private fun pumpUpstreamToClient(input: InputStream, output: OutputStream) {
            val headerBuf = ByteArray(AdbProtocol.HEADER_SIZE)
            try {
                // Frame-inspect only during handshake; once A_CNXN is seen, switch to zero-overhead raw copy
                while (!closed.get() && !authenticated.get()) {
                    if (!readFully(input, headerBuf, AdbProtocol.HEADER_SIZE)) return
                    val header = AdbProtocol.parseHeader(headerBuf)
                    if (!header.isValid) {
                        output.write(headerBuf)
                        output.flush()
                        rxBytes.addAndGet(AdbProtocol.HEADER_SIZE.toLong())
                        copyRaw(input, output, rxBytes)
                        return
                    }

                    val payload = if (header.dataLength in 1..65536) {
                        ByteArray(header.dataLength).also {
                            if (!readFully(input, it, header.dataLength)) return
                        }
                    } else null

                    if (header.command == AdbProtocol.A_AUTH && header.arg0 == AdbProtocol.ADB_AUTH_TOKEN && payload != null) {
                        lastToken.set(payload.copyOf())
                    }

                    output.write(headerBuf)
                    rxBytes.addAndGet(AdbProtocol.HEADER_SIZE.toLong())
                    if (payload != null) {
                        output.write(payload)
                        rxBytes.addAndGet(payload.size.toLong())
                    } else if (header.dataLength > 0) {
                        if (!streamExactBytes(input, output, header.dataLength, rxBytes)) return
                    }
                    output.flush()

                    if (header.command == AdbProtocol.A_CNXN) {
                        onSessionAuthenticated()
                        break
                    }
                }

                // Authenticated: full-speed raw streaming from adbd -> client
                if (!closed.get()) {
                    copyRaw(input, output, rxBytes)
                }
            } catch (_: IOException) {
                // Socket closed
            } finally {
                runCatching { clientSocket.shutdownOutput() }
            }
        }

        /**
         * Returns true to forward packet to adbd, false to drop/terminate connection.
         */
        private fun handleClientAuthPacket(arg0: Int, payload: ByteArray): Boolean {
            when (arg0) {
                AdbProtocol.ADB_AUTH_SIGNATURE -> {
                    val token = lastToken.get() ?: return true
                    val matched = keyRepository.findMatchingKey(token, payload)
                    if (matched != null) {
                        val fp = matched.model.md5Fingerprint
                        val label = keyRepository.resolveDisplayName(fp, matched.model.comment)
                        if (keyRepository.isFingerprintDisabled(fp)) {
                            blockAndClose(
                                action = "BLOCKED_DISABLED_KEY",
                                detail = "拦截已禁用公钥的连接请求 ($label)",
                                fp = fp,
                                label = label
                            )
                            return false
                        }
                        matchedKey.set(
                            MatchedKeyInfo(
                                md5Fingerprint = fp,
                                comment = matched.model.comment,
                                label = label
                            )
                        )
                        publishSessions()
                    }
                    return true
                }

                AdbProtocol.ADB_AUTH_RSAPUBLICKEY -> {
                    val pubKeyLine = payload
                        .takeWhile { it != 0.toByte() }
                        .toByteArray()
                        .toString(Charsets.UTF_8)
                    val parsed = AdbKeyCrypto.parseKeyLine(pubKeyLine).getOrNull()
                    val fp = parsed?.model?.md5Fingerprint
                    val comment = parsed?.model?.comment.orEmpty()
                    val label = if (fp != null) {
                        keyRepository.resolveDisplayName(fp, comment)
                    } else {
                        "未知公钥"
                    }

                    if (fp != null && keyRepository.isFingerprintDisabled(fp)) {
                        blockAndClose(
                            action = "BLOCKED_DISABLED_KEY",
                            detail = "拦截已禁用公钥的连接请求 ($label)",
                            fp = fp,
                            label = label
                        )
                        return false
                    }

                    if (settingsStore.config.value.blockUnknownKeys) {
                        blockAndClose(
                            action = "BLOCKED_UNKNOWN_KEY",
                            detail = "已开启拦截未知新设备，拒绝授权弹窗 ($label)",
                            fp = fp,
                            label = label
                        )
                        return false
                    }

                    if (fp != null) {
                        matchedKey.set(
                            MatchedKeyInfo(
                                md5Fingerprint = fp,
                                comment = comment,
                                label = label,
                                newlyAuthorized = true
                            )
                        )
                        publishSessions()
                    }
                    return true
                }

                else -> return true
            }
        }

        private fun onSessionAuthenticated() {
            if (!authenticated.compareAndSet(false, true)) return
            val key = matchedKey.get()
            val label = key?.let { keyRepository.resolveDisplayName(it.md5Fingerprint, it.comment) }
                ?: "已认证设备(未匹配本地列表)"

            auditLogRepository.recordAsync(
                category = AuditCategory.CONNECTION,
                action = "CONNECTED",
                remoteIp = remoteIp,
                keyFingerprint = key?.md5Fingerprint,
                keyLabel = label,
                detail = if (key?.newlyAuthorized == true) {
                    "新公钥授权通过并连接 ($label)"
                } else {
                    "通过密钥认证并建立连接 ($label)"
                }
            )

            // If a new key was just authorized via on-screen prompt, refresh our key cache
            if (key?.newlyAuthorized == true || key == null) {
                scope.launch {
                    keyRepository.reload()
                }
            }
            publishSessions()
        }

        private fun handleOpenAudit(localId: Int, payload: ByteArray) {
            if (!settingsStore.config.value.recordCommandLogs) return
            val parsed = AdbProtocol.classifyOpenDestination(payload)
            if (parsed.isSyncStream) {
                syncStreamIds.add(localId)
            }
            lastCommand.set(parsed.summary)
            val key = matchedKey.get()
            val label = key?.let { keyRepository.resolveDisplayName(it.md5Fingerprint, it.comment) }
            auditLogRepository.recordAsync(
                category = AuditCategory.COMMAND,
                action = parsed.action,
                remoteIp = remoteIp,
                keyFingerprint = key?.md5Fingerprint,
                keyLabel = label,
                detail = parsed.summary
            )
            publishSessions()
        }

        private fun handleSyncWriteAudit(payload: ByteArray) {
            if (!settingsStore.config.value.recordCommandLogs) return
            val syncInfo = AdbProtocol.parseSyncRequest(payload) ?: return
            val (action, summary) = syncInfo
            lastCommand.set(summary)
            val key = matchedKey.get()
            val label = key?.let { keyRepository.resolveDisplayName(it.md5Fingerprint, it.comment) }
            auditLogRepository.recordAsync(
                category = AuditCategory.COMMAND,
                action = action,
                remoteIp = remoteIp,
                keyFingerprint = key?.md5Fingerprint,
                keyLabel = label,
                detail = summary
            )
            publishSessions()
        }

        private fun finalizeSession() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { clientSocket.close() }
            runCatching { upstreamSocket?.close() }
            sessions.remove(sessionId)
            publishSessions()

            if (blockedReason.get() != null) return

            val key = matchedKey.get()
            val label = key?.let { keyRepository.resolveDisplayName(it.md5Fingerprint, it.comment) }
            val durationSec = ((System.currentTimeMillis() - connectedAtMillis) / 1000L).coerceAtLeast(0L)

            if (authenticated.get()) {
                val kicked = kickedByUser.get()
                val detail = if (kicked) {
                    "已强制踢下线 (${closeReason.get() ?: "手动断开"}, 在线 ${formatDuration(durationSec)})"
                } else {
                    "连接已断开 (在线 ${formatDuration(durationSec)})"
                }
                auditLogRepository.recordAsync(
                    category = AuditCategory.CONNECTION,
                    action = if (kicked) "KICKED" else "DISCONNECTED",
                    remoteIp = remoteIp,
                    keyFingerprint = key?.md5Fingerprint,
                    keyLabel = label,
                    detail = detail
                )
            }
        }

        private fun readFully(input: InputStream, buf: ByteArray, length: Int): Boolean {
            var offset = 0
            while (offset < length) {
                val n = try {
                    input.read(buf, offset, length - offset)
                } catch (_: EOFException) {
                    return false
                }
                if (n <= 0) return false
                offset += n
            }
            return true
        }

        private fun streamExactBytes(
            input: InputStream,
            output: OutputStream,
            totalBytes: Int,
            counter: AtomicLong
        ): Boolean {
            var remaining = totalBytes
            val chunk = ByteArray(minOf(totalBytes, 32768))
            while (remaining > 0) {
                val toRead = minOf(remaining, chunk.size)
                val n = input.read(chunk, 0, toRead)
                if (n <= 0) return false
                output.write(chunk, 0, n)
                counter.addAndGet(n.toLong())
                remaining -= n
            }
            return true
        }

        private fun copyRaw(input: InputStream, output: OutputStream, counter: AtomicLong) {
            val buf = ByteArray(65536)
            while (!closed.get()) {
                val n = input.read(buf)
                if (n <= 0) break
                output.write(buf, 0, n)
                output.flush()
                counter.addAndGet(n.toLong())
            }
        }

        private fun formatDuration(seconds: Long): String {
            return when {
                seconds < 60 -> "${seconds}秒"
                seconds < 3600 -> "${seconds / 60}分${seconds % 60}秒"
                else -> "${seconds / 3600}小时${(seconds % 3600) / 60}分"
            }
        }
    }
}
