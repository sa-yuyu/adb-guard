package com.adbguard.app.data.store

import android.content.Context
import android.content.SharedPreferences
import com.adbguard.app.domain.model.InternalPortMode
import com.adbguard.app.domain.model.ProxyConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

class AppSettingsStore(
    context: Context,
    prefsName: String = PREFS_NAME
) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<ProxyConfig> = _config.asStateFlow()

    private val _disabledFingerprints = MutableStateFlow(loadDisabledFingerprints())
    val disabledFingerprints: StateFlow<Set<String>> = _disabledFingerprints.asStateFlow()

    private val _keyAliases = MutableStateFlow(loadKeyAliases())
    val keyAliases: StateFlow<Map<String, String>> = _keyAliases.asStateFlow()

    private fun loadConfig(): ProxyConfig {
        val listenPort = prefs.getInt(KEY_LISTEN_PORT, ProxyConfig.DEFAULT_LISTEN_PORT)
            .coerceIn(ProxyConfig.MIN_VALID_PORT, ProxyConfig.MAX_VALID_PORT)
        val modeName = prefs.getString(KEY_INTERNAL_PORT_MODE, InternalPortMode.AUTO.name)
        val mode = runCatching { InternalPortMode.valueOf(modeName ?: "") }
            .getOrDefault(InternalPortMode.AUTO)
        val customInternal = prefs.getInt(KEY_CUSTOM_INTERNAL_PORT, ProxyConfig.DEFAULT_CUSTOM_INTERNAL_PORT)
            .coerceIn(ProxyConfig.MIN_VALID_PORT, ProxyConfig.MAX_VALID_PORT)

        return ProxyConfig(
            listenPort = listenPort,
            internalPortMode = mode,
            customInternalPort = customInternal,
            blockUnknownKeys = prefs.getBoolean(KEY_BLOCK_UNKNOWN_KEYS, false),
            enforceUidFirewall = prefs.getBoolean(KEY_ENFORCE_UID_FIREWALL, true),
            recordCommandLogs = prefs.getBoolean(KEY_RECORD_COMMAND_LOGS, true),
            startOnBoot = prefs.getBoolean(KEY_START_ON_BOOT, false),
            restoreUsbDebugOnStop = prefs.getBoolean(KEY_RESTORE_USB_DEBUG, false)
        )
    }

    fun updateConfig(transform: (ProxyConfig) -> ProxyConfig) {
        val updated = transform(_config.value)
        prefs.edit()
            .putInt(KEY_LISTEN_PORT, updated.listenPort)
            .putString(KEY_INTERNAL_PORT_MODE, updated.internalPortMode.name)
            .putInt(KEY_CUSTOM_INTERNAL_PORT, updated.customInternalPort)
            .putBoolean(KEY_BLOCK_UNKNOWN_KEYS, updated.blockUnknownKeys)
            .putBoolean(KEY_ENFORCE_UID_FIREWALL, updated.enforceUidFirewall)
            .putBoolean(KEY_RECORD_COMMAND_LOGS, updated.recordCommandLogs)
            .putBoolean(KEY_START_ON_BOOT, updated.startOnBoot)
            .putBoolean(KEY_RESTORE_USB_DEBUG, updated.restoreUsbDebugOnStop)
            .apply()
        _config.value = updated
    }

    private fun loadDisabledFingerprints(): Set<String> {
        return prefs.getStringSet(KEY_DISABLED_FINGERPRINTS, emptySet())?.toSet() ?: emptySet()
    }

    fun setKeyDisabled(fingerprint: String, disabled: Boolean) {
        val next = _disabledFingerprints.value.toMutableSet()
        if (disabled) next.add(fingerprint) else next.remove(fingerprint)
        prefs.edit().putStringSet(KEY_DISABLED_FINGERPRINTS, next).apply()
        _disabledFingerprints.value = next.toSet()
    }

    fun removeKeyMetadata(fingerprint: String) {
        setKeyDisabled(fingerprint, false)
        setKeyAlias(fingerprint, "")
    }

    private fun loadKeyAliases(): Map<String, String> {
        val raw = prefs.getString(KEY_ALIASES_JSON, null) ?: return emptyMap()
        return try {
            val json = JSONObject(raw)
            buildMap {
                val iter = json.keys()
                while (iter.hasNext()) {
                    val k = iter.next()
                    val v = json.optString(k, "")
                    if (v.isNotBlank()) put(k, v)
                }
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun setKeyAlias(fingerprint: String, alias: String) {
        val next = _keyAliases.value.toMutableMap()
        val cleaned = alias.trim()
        if (cleaned.isEmpty()) next.remove(fingerprint) else next[fingerprint] = cleaned
        val json = JSONObject()
        next.forEach { (k, v) -> json.put(k, v) }
        prefs.edit().putString(KEY_ALIASES_JSON, json.toString()).apply()
        _keyAliases.value = next.toMap()
    }

    fun saveOriginalAdbEnabled(value: Int?) {
        if (value == null) {
            prefs.edit().remove(KEY_ORIG_ADB_ENABLED).apply()
        } else {
            prefs.edit().putInt(KEY_ORIG_ADB_ENABLED, value).apply()
        }
    }

    fun getOriginalAdbEnabled(): Int? {
        return if (prefs.contains(KEY_ORIG_ADB_ENABLED)) {
            prefs.getInt(KEY_ORIG_ADB_ENABLED, 1)
        } else {
            null
        }
    }

    companion object {
        private const val PREFS_NAME = "adb_guard_settings"
        private const val KEY_LISTEN_PORT = "listen_port"
        private const val KEY_INTERNAL_PORT_MODE = "internal_port_mode"
        private const val KEY_CUSTOM_INTERNAL_PORT = "custom_internal_port"
        private const val KEY_BLOCK_UNKNOWN_KEYS = "block_unknown_keys"
        private const val KEY_ENFORCE_UID_FIREWALL = "enforce_uid_firewall"
        private const val KEY_RECORD_COMMAND_LOGS = "record_command_logs"
        private const val KEY_START_ON_BOOT = "start_on_boot"
        private const val KEY_RESTORE_USB_DEBUG = "restore_usb_debug_on_stop"
        private const val KEY_DISABLED_FINGERPRINTS = "disabled_fingerprints"
        private const val KEY_ALIASES_JSON = "key_aliases_json"
        private const val KEY_ORIG_ADB_ENABLED = "orig_adb_enabled"
    }
}
