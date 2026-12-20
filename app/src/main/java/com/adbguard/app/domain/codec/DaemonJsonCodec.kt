package com.adbguard.app.domain.codec

import com.adbguard.app.domain.model.AdbPublicKey
import com.adbguard.app.domain.model.AuditCategory
import com.adbguard.app.domain.model.AuditLogEntry
import com.adbguard.app.domain.model.ConnectedDevice
import com.adbguard.app.domain.model.InternalPortMode
import com.adbguard.app.domain.model.NetworkAddressInfo
import com.adbguard.app.domain.model.ProxyConfig
import com.adbguard.app.domain.model.ProxyRuntimeState
import com.adbguard.app.domain.model.SessionState
import org.json.JSONArray
import org.json.JSONObject

data class DaemonSnapshot(
    val runtimeState: ProxyRuntimeState,
    val activeDevices: List<ConnectedDevice>,
    val keys: List<AdbPublicKey>
)

object DaemonJsonCodec {

    fun encodeConfig(config: ProxyConfig): String = JSONObject().apply {
        put("listenPort", config.listenPort)
        put("internalPortMode", config.internalPortMode.name)
        put("customInternalPort", config.customInternalPort)
        put("blockUnknownKeys", config.blockUnknownKeys)
        put("enforceUidFirewall", config.enforceUidFirewall)
        put("recordCommandLogs", config.recordCommandLogs)
        put("startOnBoot", config.startOnBoot)
        put("restoreUsbDebugOnStop", config.restoreUsbDebugOnStop)
    }.toString()

    fun decodeConfig(raw: String?): ProxyConfig? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val o = JSONObject(raw)
            val mode = runCatching {
                InternalPortMode.valueOf(o.optString("internalPortMode", InternalPortMode.AUTO.name))
            }.getOrDefault(InternalPortMode.AUTO)
            ProxyConfig(
                listenPort = o.optInt("listenPort", ProxyConfig.DEFAULT_LISTEN_PORT)
                    .coerceIn(ProxyConfig.MIN_VALID_PORT, ProxyConfig.MAX_VALID_PORT),
                internalPortMode = mode,
                customInternalPort = o.optInt("customInternalPort", ProxyConfig.DEFAULT_CUSTOM_INTERNAL_PORT)
                    .coerceIn(ProxyConfig.MIN_VALID_PORT, ProxyConfig.MAX_VALID_PORT),
                blockUnknownKeys = o.optBoolean("blockUnknownKeys", false),
                enforceUidFirewall = o.optBoolean("enforceUidFirewall", true),
                recordCommandLogs = o.optBoolean("recordCommandLogs", true),
                startOnBoot = o.optBoolean("startOnBoot", false),
                restoreUsbDebugOnStop = o.optBoolean("restoreUsbDebugOnStop", false)
            )
        }.getOrNull()
    }

    fun encodeSnapshot(snapshot: DaemonSnapshot): String {
        val rs = snapshot.runtimeState
        return JSONObject().apply {
            put("runtime", JSONObject().apply {
                put("isRunning", rs.isRunning)
                put("isBusy", rs.isBusy)
                put("activeListenPort", rs.activeListenPort)
                put("activeInternalPort", rs.activeInternalPort)
                if (rs.unmanagedTcpPort != null) put("unmanagedTcpPort", rs.unmanagedTcpPort)
                put("firewallActive", rs.firewallActive)
                if (rs.rootAvailable != null) put("rootAvailable", rs.rootAvailable)
                if (rs.rootLabel != null) put("rootLabel", rs.rootLabel)
                if (rs.keyTimeoutDisabled != null) put("keyTimeoutDisabled", rs.keyTimeoutDisabled)
                if (rs.lastError != null) put("lastError", rs.lastError)
                put("networkAddresses", JSONArray().apply {
                    rs.networkAddresses.forEach { n ->
                        put(JSONObject().apply {
                            put("interfaceName", n.interfaceName)
                            put("address", n.address)
                            put("label", n.label)
                        })
                    }
                })
            })
            put("devices", JSONArray().apply {
                snapshot.activeDevices.forEach { d ->
                    put(JSONObject().apply {
                        put("sessionId", d.sessionId)
                        put("remoteIp", d.remoteIp)
                        put("remotePort", d.remotePort)
                        if (d.keyFingerprint != null) put("keyFingerprint", d.keyFingerprint)
                        put("keyLabel", d.keyLabel)
                        put("keyComment", d.keyComment)
                        put("connectedAtMillis", d.connectedAtMillis)
                        put("state", d.state.name)
                        put("txBytes", d.txBytes)
                        put("rxBytes", d.rxBytes)
                        if (d.lastCommand != null) put("lastCommand", d.lastCommand)
                    })
                }
            })
            put("keys", JSONArray().apply {
                snapshot.keys.forEach { k ->
                    put(JSONObject().apply {
                        put("rawLine", k.rawLine)
                        put("keyBlobBase64", k.keyBlobBase64)
                        put("comment", k.comment)
                        put("md5Fingerprint", k.md5Fingerprint)
                        put("sha256Fingerprint", k.sha256Fingerprint)
                        put("bitLength", k.bitLength)
                        put("isDisabled", k.isDisabled)
                        put("alias", k.alias)
                        if (k.lastUsedMillis != null) put("lastUsedMillis", k.lastUsedMillis)
                    })
                }
            })
        }.toString()
    }

    fun decodeSnapshot(raw: String?): DaemonSnapshot? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val root = JSONObject(raw)
            val r = root.getJSONObject("runtime")
            val addrs = ArrayList<NetworkAddressInfo>()
            val addrArr = r.optJSONArray("networkAddresses") ?: JSONArray()
            for (i in 0 until addrArr.length()) {
                val n = addrArr.getJSONObject(i)
                addrs.add(
                    NetworkAddressInfo(
                        interfaceName = n.optString("interfaceName"),
                        address = n.optString("address"),
                        label = n.optString("label")
                    )
                )
            }
            val runtimeState = ProxyRuntimeState(
                isRunning = r.optBoolean("isRunning", false),
                isBusy = r.optBoolean("isBusy", false),
                activeListenPort = r.optInt("activeListenPort", ProxyConfig.DEFAULT_LISTEN_PORT),
                activeInternalPort = r.optInt("activeInternalPort", 0),
                unmanagedTcpPort = if (r.has("unmanagedTcpPort")) r.optInt("unmanagedTcpPort") else null,
                firewallActive = r.optBoolean("firewallActive", false),
                rootAvailable = if (r.has("rootAvailable")) r.optBoolean("rootAvailable") else null,
                rootLabel = if (r.has("rootLabel")) r.optString("rootLabel") else null,
                keyTimeoutDisabled = if (r.has("keyTimeoutDisabled")) r.optBoolean("keyTimeoutDisabled") else null,
                lastError = if (r.has("lastError")) r.optString("lastError") else null,
                networkAddresses = addrs
            )

            val devices = ArrayList<ConnectedDevice>()
            val devArr = root.optJSONArray("devices") ?: JSONArray()
            for (i in 0 until devArr.length()) {
                val d = devArr.getJSONObject(i)
                devices.add(
                    ConnectedDevice(
                        sessionId = d.optLong("sessionId"),
                        remoteIp = d.optString("remoteIp"),
                        remotePort = d.optInt("remotePort"),
                        keyFingerprint = if (d.has("keyFingerprint")) d.optString("keyFingerprint") else null,
                        keyLabel = d.optString("keyLabel"),
                        keyComment = d.optString("keyComment"),
                        connectedAtMillis = d.optLong("connectedAtMillis"),
                        state = runCatching { SessionState.valueOf(d.optString("state")) }
                            .getOrDefault(SessionState.AUTHENTICATING),
                        txBytes = d.optLong("txBytes"),
                        rxBytes = d.optLong("rxBytes"),
                        lastCommand = if (d.has("lastCommand")) d.optString("lastCommand") else null
                    )
                )
            }

            val keys = ArrayList<AdbPublicKey>()
            val keyArr = root.optJSONArray("keys") ?: JSONArray()
            for (i in 0 until keyArr.length()) {
                val k = keyArr.getJSONObject(i)
                keys.add(
                    AdbPublicKey(
                        rawLine = k.optString("rawLine"),
                        keyBlobBase64 = k.optString("keyBlobBase64"),
                        comment = k.optString("comment"),
                        md5Fingerprint = k.optString("md5Fingerprint"),
                        sha256Fingerprint = k.optString("sha256Fingerprint"),
                        bitLength = k.optInt("bitLength", 2048),
                        isDisabled = k.optBoolean("isDisabled", false),
                        alias = k.optString("alias", ""),
                        lastUsedMillis = if (k.has("lastUsedMillis")) k.optLong("lastUsedMillis") else null
                    )
                )
            }

            DaemonSnapshot(runtimeState, devices, keys)
        }.getOrNull()
    }

    fun encodeLogs(logs: List<AuditLogEntry>): String = JSONArray().apply {
        logs.forEach { e ->
            put(JSONObject().apply {
                put("id", e.id)
                put("timestampMillis", e.timestampMillis)
                put("category", e.category.name)
                put("action", e.action)
                if (e.remoteIp != null) put("remoteIp", e.remoteIp)
                if (e.keyFingerprint != null) put("keyFingerprint", e.keyFingerprint)
                if (e.keyLabel != null) put("keyLabel", e.keyLabel)
                put("detail", e.detail)
            })
        }
    }.toString()

    fun decodeLogs(raw: String?): List<AuditLogEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = ArrayList<AuditLogEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    AuditLogEntry(
                        id = o.optLong("id"),
                        timestampMillis = o.optLong("timestampMillis"),
                        category = runCatching { AuditCategory.valueOf(o.optString("category")) }
                            .getOrDefault(AuditCategory.ADMIN),
                        action = o.optString("action"),
                        remoteIp = if (o.has("remoteIp")) o.optString("remoteIp") else null,
                        keyFingerprint = if (o.has("keyFingerprint")) o.optString("keyFingerprint") else null,
                        keyLabel = if (o.has("keyLabel")) o.optString("keyLabel") else null,
                        detail = o.optString("detail")
                    )
                )
            }
            list
        }.getOrDefault(emptyList())
    }
}
