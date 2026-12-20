package com.adbguard.app.data.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.adbguard.app.domain.model.AuditCategory
import com.adbguard.app.domain.model.AuditLogEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AuditLogRepository(
    context: Context,
    dbName: String = DB_NAME
) {

    private val dbHelper = AuditDbHelper(context.applicationContext, dbName)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _logs = MutableStateFlow<List<AuditLogEntry>>(emptyList())
    val logs: StateFlow<List<AuditLogEntry>> = _logs.asStateFlow()

    init {
        scope.launch {
            refresh()
        }
    }

    fun recordAsync(
        category: AuditCategory,
        action: String,
        detail: String,
        remoteIp: String? = null,
        keyFingerprint: String? = null,
        keyLabel: String? = null
    ) {
        val entry = AuditLogEntry(
            timestampMillis = System.currentTimeMillis(),
            category = category,
            action = action,
            remoteIp = remoteIp,
            keyFingerprint = keyFingerprint,
            keyLabel = keyLabel,
            detail = detail
        )
        scope.launch {
            insertEntry(entry)
            refresh()
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        synchronized(dbHelper) {
            dbHelper.writableDatabase.delete(TABLE_NAME, null, null)
        }
        _logs.value = emptyList()
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val list = queryRecent(MAX_DISPLAY_ROWS)
        _logs.value = list
    }

    suspend fun getLastUsedByFingerprint(): Map<String, Long> = withContext(Dispatchers.IO) {
        val result = HashMap<String, Long>()
        synchronized(dbHelper) {
            val db = dbHelper.readableDatabase
            db.rawQuery(
                """
                SELECT $COL_KEY_FP, MAX($COL_TS)
                FROM $TABLE_NAME
                WHERE $COL_KEY_FP IS NOT NULL AND $COL_CATEGORY IN (?, ?)
                GROUP BY $COL_KEY_FP
                """.trimIndent(),
                arrayOf(AuditCategory.CONNECTION.name, AuditCategory.COMMAND.name)
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val fp = cursor.getString(0)
                    val ts = cursor.getLong(1)
                    if (!fp.isNullOrBlank() && ts > 0L) {
                        result[fp] = ts
                    }
                }
            }
        }
        result
    }

    private fun insertEntry(entry: AuditLogEntry) {
        synchronized(dbHelper) {
            val db = dbHelper.writableDatabase
            val cv = ContentValues().apply {
                put(COL_TS, entry.timestampMillis)
                put(COL_CATEGORY, entry.category.name)
                put(COL_ACTION, entry.action)
                put(COL_REMOTE_IP, entry.remoteIp)
                put(COL_KEY_FP, entry.keyFingerprint)
                put(COL_KEY_LABEL, entry.keyLabel)
                put(COL_DETAIL, entry.detail)
            }
            db.insert(TABLE_NAME, null, cv)

            // Prune excess rows beyond MAX_STORED_ROWS
            db.execSQL(
                """
                DELETE FROM $TABLE_NAME
                WHERE $COL_ID NOT IN (
                    SELECT $COL_ID FROM $TABLE_NAME
                    ORDER BY $COL_TS DESC, $COL_ID DESC
                    LIMIT $MAX_STORED_ROWS
                )
                """.trimIndent()
            )
        }
    }

    private fun queryRecent(limit: Int): List<AuditLogEntry> {
        val result = ArrayList<AuditLogEntry>()
        synchronized(dbHelper) {
            val db = dbHelper.readableDatabase
            db.query(
                TABLE_NAME,
                null,
                null,
                null,
                null,
                null,
                "$COL_TS DESC, $COL_ID DESC",
                limit.toString()
            ).use { cursor ->
                val idxId = cursor.getColumnIndexOrThrow(COL_ID)
                val idxTs = cursor.getColumnIndexOrThrow(COL_TS)
                val idxCat = cursor.getColumnIndexOrThrow(COL_CATEGORY)
                val idxAct = cursor.getColumnIndexOrThrow(COL_ACTION)
                val idxIp = cursor.getColumnIndexOrThrow(COL_REMOTE_IP)
                val idxFp = cursor.getColumnIndexOrThrow(COL_KEY_FP)
                val idxLbl = cursor.getColumnIndexOrThrow(COL_KEY_LABEL)
                val idxDet = cursor.getColumnIndexOrThrow(COL_DETAIL)

                while (cursor.moveToNext()) {
                    val cat = runCatching { AuditCategory.valueOf(cursor.getString(idxCat)) }
                        .getOrDefault(AuditCategory.ADMIN)
                    result.add(
                        AuditLogEntry(
                            id = cursor.getLong(idxId),
                            timestampMillis = cursor.getLong(idxTs),
                            category = cat,
                            action = cursor.getString(idxAct),
                            remoteIp = if (cursor.isNull(idxIp)) null else cursor.getString(idxIp),
                            keyFingerprint = if (cursor.isNull(idxFp)) null else cursor.getString(idxFp),
                            keyLabel = if (cursor.isNull(idxLbl)) null else cursor.getString(idxLbl),
                            detail = cursor.getString(idxDet)
                        )
                    )
                }
            }
        }
        return result
    }

    private class AuditDbHelper(context: Context, dbName: String) :
        SQLiteOpenHelper(context, dbName, null, DB_VERSION) {

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE $TABLE_NAME (
                    $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                    $COL_TS INTEGER NOT NULL,
                    $COL_CATEGORY TEXT NOT NULL,
                    $COL_ACTION TEXT NOT NULL,
                    $COL_REMOTE_IP TEXT,
                    $COL_KEY_FP TEXT,
                    $COL_KEY_LABEL TEXT,
                    $COL_DETAIL TEXT NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX idx_audit_ts ON $TABLE_NAME ($COL_TS DESC)")
            db.execSQL("CREATE INDEX idx_audit_cat ON $TABLE_NAME ($COL_CATEGORY)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Version 1 initial schema
        }
    }

    companion object {
        private const val DB_NAME = "adb_guard_audit.db"
        private const val DB_VERSION = 1
        private const val TABLE_NAME = "audit_logs"

        private const val COL_ID = "id"
        private const val COL_TS = "timestamp_ms"
        private const val COL_CATEGORY = "category"
        private const val COL_ACTION = "action"
        private const val COL_REMOTE_IP = "remote_ip"
        private const val COL_KEY_FP = "key_fingerprint"
        private const val COL_KEY_LABEL = "key_label"
        private const val COL_DETAIL = "detail"

        private const val MAX_STORED_ROWS = 1500
        private const val MAX_DISPLAY_ROWS = 500
    }
}
