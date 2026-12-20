package com.adbguard.app.data.repo

import com.adbguard.app.data.db.AuditLogRepository
import com.adbguard.app.data.root.RootShellExecutor
import com.adbguard.app.data.store.AppSettingsStore
import com.adbguard.app.domain.crypto.AdbKeyCrypto
import com.adbguard.app.domain.crypto.ParsedAdbKey
import com.adbguard.app.domain.model.AdbPublicKey
import com.adbguard.app.domain.model.AuditCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AdbKeyRepository(
    private val settingsStore: AppSettingsStore,
    private val auditLogRepository: AuditLogRepository
) {
    private val writeMutex = Mutex()

    @Volatile
    private var parsedCache: List<ParsedAdbKey> = emptyList()

    private val _keys = MutableStateFlow<List<AdbPublicKey>>(emptyList())
    val keys: StateFlow<List<AdbPublicKey>> = _keys.asStateFlow()

    suspend fun reload(): Result<List<AdbPublicKey>> = withContext(Dispatchers.IO) {
        val rawBytes = RootShellExecutor.readFileBytes(RootShellExecutor.ADB_KEYS_PATH).getOrElse {
            return@withContext Result.failure(it)
        }
        val content = rawBytes?.toString(Charsets.UTF_8) ?: ""
        val parsed = AdbKeyCrypto.parseKeyFileContent(content)

        val lastUsedAudit = auditLogRepository.getLastUsedByFingerprint()
        val disabledSet = settingsStore.disabledFingerprints.value
        val aliasMap = settingsStore.keyAliases.value

        val enriched = parsed.map { item ->
            val fp = item.model.md5Fingerprint
            val enrichedModel = item.model.copy(
                isDisabled = disabledSet.contains(fp),
                alias = aliasMap[fp].orEmpty(),
                lastUsedMillis = lastUsedAudit[fp]
            )
            item.copy(model = enrichedModel)
        }

        parsedCache = enriched
        val models = enriched.map { it.model }
        _keys.value = models
        Result.success(models)
    }

    /**
     * Imports one or more ADB public key lines, validates structure, deduplicates,
     * and atomically updates /data/misc/adb/adb_keys with proper owner/mode/SELinux context.
     */
    suspend fun importKeys(rawText: String, optionalAlias: String? = null): Result<Int> =
        writeMutex.withLock {
            val candidateLines = rawText.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toList()

            if (candidateLines.isEmpty()) {
                return@withLock Result.failure(IllegalArgumentException("未检测到有效公钥内容"))
            }

            val parsedIncoming = ArrayList<ParsedAdbKey>()
            for (line in candidateLines) {
                val parsed = AdbKeyCrypto.parseKeyLine(line).getOrElse { err ->
                    return@withLock Result.failure(
                        IllegalArgumentException("公钥格式校验失败: ${err.message}")
                    )
                }
                parsedIncoming.add(parsed)
            }

            // Reload current file before merging
            val currentBytes = RootShellExecutor.readFileBytes(RootShellExecutor.ADB_KEYS_PATH)
                .getOrElse { return@withLock Result.failure(it) }
            val currentParsed = AdbKeyCrypto.parseKeyFileContent(
                currentBytes?.toString(Charsets.UTF_8).orEmpty()
            )

            val byBlob = LinkedHashMap<String, ParsedAdbKey>()
            currentParsed.forEach { byBlob[it.model.keyBlobBase64] = it }

            var addedCount = 0
            for (incoming in parsedIncoming) {
                if (!byBlob.containsKey(incoming.model.keyBlobBase64)) {
                    byBlob[incoming.model.keyBlobBase64] = incoming
                    addedCount++
                }
                if (parsedIncoming.size == 1 && !optionalAlias.isNullOrBlank()) {
                    settingsStore.setKeyAlias(incoming.model.md5Fingerprint, optionalAlias)
                }
            }

            if (addedCount == 0) {
                reload()
                return@withLock Result.success(0)
            }

            val newContent = buildString {
                byBlob.values.forEach { item ->
                    append(item.model.rawLine)
                    append('\n')
                }
            }.toByteArray(Charsets.UTF_8)

            RootShellExecutor.writeFileAtomic(
                targetPath = RootShellExecutor.ADB_KEYS_PATH,
                content = newContent,
                owner = "system:shell",
                mode = "0640",
                restoreSeLinux = true
            ).getOrElse { return@withLock Result.failure(it) }

            auditLogRepository.recordAsync(
                category = AuditCategory.ADMIN,
                action = "KEY_IMPORTED",
                detail = "导入 $addedCount 个 ADB 公钥"
            )

            reload()
            Result.success(addedCount)
        }

    suspend fun deleteKey(md5Fingerprint: String): Result<Unit> = writeMutex.withLock {
        val currentBytes = RootShellExecutor.readFileBytes(RootShellExecutor.ADB_KEYS_PATH)
            .getOrElse { return@withLock Result.failure(it) }
        val currentParsed = AdbKeyCrypto.parseKeyFileContent(
            currentBytes?.toString(Charsets.UTF_8).orEmpty()
        )
        val removed = currentParsed.firstOrNull { it.model.md5Fingerprint == md5Fingerprint }
            ?: return@withLock Result.failure(IllegalArgumentException("未找到该公钥"))

        val remaining = currentParsed.filterNot { it.model.md5Fingerprint == md5Fingerprint }
        val newContent = buildString {
            remaining.forEach {
                append(it.model.rawLine)
                append('\n')
            }
        }.toByteArray(Charsets.UTF_8)

        RootShellExecutor.writeFileAtomic(
            targetPath = RootShellExecutor.ADB_KEYS_PATH,
            content = newContent,
            owner = "system:shell",
            mode = "0640",
            restoreSeLinux = true
        ).getOrElse { return@withLock Result.failure(it) }

        settingsStore.removeKeyMetadata(md5Fingerprint)
        auditLogRepository.recordAsync(
            category = AuditCategory.ADMIN,
            action = "KEY_DELETED",
            keyFingerprint = md5Fingerprint,
            keyLabel = removed.model.displayName,
            detail = "删除授权公钥: ${removed.model.comment.ifBlank { md5Fingerprint.take(11) }}"
        )

        reload()
        Result.success(Unit)
    }

    suspend fun clearAllKeys(): Result<Unit> = writeMutex.withLock {
        RootShellExecutor.writeFileAtomic(
            targetPath = RootShellExecutor.ADB_KEYS_PATH,
            content = ByteArray(0),
            owner = "system:shell",
            mode = "0640",
            restoreSeLinux = true
        ).getOrElse { return@withLock Result.failure(it) }

        auditLogRepository.recordAsync(
            category = AuditCategory.ADMIN,
            action = "KEY_CLEARED",
            detail = "清空所有 ADB 授权公钥"
        )

        reload()
        Result.success(Unit)
    }

    suspend fun setKeyDisabled(md5Fingerprint: String, disabled: Boolean) {
        val target = parsedCache.firstOrNull { it.model.md5Fingerprint == md5Fingerprint }
        settingsStore.setKeyDisabled(md5Fingerprint, disabled)
        auditLogRepository.recordAsync(
            category = AuditCategory.ADMIN,
            action = if (disabled) "KEY_DISABLED" else "KEY_ENABLED",
            keyFingerprint = md5Fingerprint,
            keyLabel = target?.model?.displayName,
            detail = if (disabled) "禁用无线认证公钥" else "重新启用无线认证公钥"
        )
        applyMetadataToCache()
    }

    fun setKeyAlias(md5Fingerprint: String, alias: String) {
        settingsStore.setKeyAlias(md5Fingerprint, alias)
        applyMetadataToCache()
    }

    /**
     * Fast in-memory verification used by the ADB TCP proxy on every AUTH_SIGNATURE packet.
     */
    fun findMatchingKey(token: ByteArray, signature: ByteArray): ParsedAdbKey? {
        val snapshot = parsedCache
        for (entry in snapshot) {
            if (AdbKeyCrypto.verifyTokenSignature(token, signature, entry.rsaPublicKey)) {
                return entry
            }
        }
        return null
    }

    fun isFingerprintDisabled(md5Fingerprint: String): Boolean {
        return settingsStore.disabledFingerprints.value.contains(md5Fingerprint)
    }

    fun resolveDisplayName(md5Fingerprint: String, fallbackComment: String): String {
        val alias = settingsStore.keyAliases.value[md5Fingerprint]
        if (!alias.isNullOrBlank()) return alias
        if (fallbackComment.isNotBlank()) return fallbackComment
        return "设备 (${md5Fingerprint.take(11)})"
    }

    private fun applyMetadataToCache() {
        val disabledSet = settingsStore.disabledFingerprints.value
        val aliasMap = settingsStore.keyAliases.value
        val updated = parsedCache.map { item ->
            val fp = item.model.md5Fingerprint
            item.copy(
                model = item.model.copy(
                    isDisabled = disabledSet.contains(fp),
                    alias = aliasMap[fp].orEmpty()
                )
            )
        }
        parsedCache = updated
        _keys.value = updated.map { it.model }
    }
}
