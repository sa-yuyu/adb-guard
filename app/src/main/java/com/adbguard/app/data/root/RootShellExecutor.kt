package com.adbguard.app.data.root

import android.os.Process
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Base64
import java.util.concurrent.TimeUnit

data class RootExecResult(
    val isSuccess: Boolean,
    val out: List<String>,
    val err: List<String>,
    val code: Int
) {
    val stdout: String get() = out.joinToString("\n")
    val stderr: String get() = err.joinToString("\n")
}

object RootShellExecutor {

    const val ADB_KEYS_PATH = "/data/misc/adb/adb_keys"
    const val ADB_TEMP_KEYS_PATH = "/data/misc/adb/adb_temp_keys.xml"
    const val ADB_KEYS_DIR = "/data/misc/adb"

    private val runningAsRootUid: Boolean
        get() = runCatching { Process.myUid() == 0 }.getOrDefault(false)

    suspend fun isRootAvailable(): Boolean = withContext(Dispatchers.IO) {
        if (runningAsRootUid) return@withContext true
        try {
            Shell.getShell().isRoot
        } catch (_: Exception) {
            false
        }
    }

    suspend fun exec(vararg commands: String): RootExecResult = withContext(Dispatchers.IO) {
        if (runningAsRootUid) {
            return@withContext execDirectSh(commands.joinToString("\n"))
        }
        try {
            val result = Shell.cmd(*commands).exec()
            RootExecResult(
                isSuccess = result.isSuccess,
                out = result.out,
                err = result.err,
                code = result.code
            )
        } catch (e: Exception) {
            RootExecResult(
                isSuccess = false,
                out = emptyList(),
                err = listOf(e.message ?: "Root command execution failed"),
                code = -1
            )
        }
    }

    private fun execDirectSh(script: String, timeoutMs: Long = 12_000L): RootExecResult {
        return try {
            val proc = ProcessBuilder("/system/bin/sh", "-c", script).start()
            val outLines = ArrayList<String>()
            val errLines = ArrayList<String>()

            val outThread = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().forEachLine { outLines.add(it) }
                }
            }
            val errThread = Thread {
                runCatching {
                    proc.errorStream.bufferedReader().forEachLine { errLines.add(it) }
                }
            }
            outThread.start()
            errThread.start()

            val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                outThread.join(500)
                errThread.join(500)
                RootExecResult(false, outLines, errLines + "Command timed out after ${timeoutMs}ms", -1)
            } else {
                outThread.join(2000)
                errThread.join(2000)
                val exitCode = proc.exitValue()
                RootExecResult(exitCode == 0, outLines, errLines, exitCode)
            }
        } catch (e: Exception) {
            RootExecResult(false, emptyList(), listOf(e.message ?: "Direct sh failed"), -1)
        }
    }

    /**
     * Reads a root-owned file safely via base64 encoding to preserve exact bytes.
     * Returns null if file does not exist.
     */
    suspend fun readFileBytes(path: String): Result<ByteArray?> = withContext(Dispatchers.IO) {
        if (runningAsRootUid) {
            return@withContext try {
                val f = java.io.File(path)
                if (!f.exists()) Result.success(null) else Result.success(f.readBytes())
            } catch (e: Exception) {
                Result.failure(IllegalStateException("读取文件失败: ${e.message}", e))
            }
        }

        val check = exec("[ -f '$path' ] && echo EXISTS || echo MISSING")
        if (!check.isSuccess) {
            return@withContext Result.failure(IllegalStateException(check.stderr.ifBlank { "无法检查文件: $path" }))
        }
        if (check.stdout.trim() == "MISSING") {
            return@withContext Result.success(null)
        }
        val res = exec("base64 '$path' | tr -d '\\r\\n'")
        if (!res.isSuccess) {
            return@withContext Result.failure(IllegalStateException(res.stderr.ifBlank { "读取文件失败: $path" }))
        }
        val b64 = res.stdout.trim()
        if (b64.isEmpty()) {
            return@withContext Result.success(ByteArray(0))
        }
        try {
            Result.success(Base64.getDecoder().decode(b64))
        } catch (e: Exception) {
            Result.failure(IllegalStateException("解码文件内容失败", e))
        }
    }

    /**
     * Atomically writes bytes to a system file via base64 heredoc (immune to shell injection),
     * keeps a .bak copy, sets owner/mode, moves into place, and restores SELinux context.
     */
    suspend fun writeFileAtomic(
        targetPath: String,
        content: ByteArray,
        owner: String = "system:shell",
        mode: String = "0640",
        restoreSeLinux: Boolean = true
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val tmpPath = "$targetPath.adbguard.tmp"
        val bakPath = "$targetPath.bak"
        val parentDir = targetPath.substringBeforeLast('/')

        val b64Wrapped = Base64.getMimeEncoder(76, "\n".toByteArray()).encodeToString(content)

        val script = buildString {
            appendLine("set -e")
            appendLine("mkdir -p '$parentDir'")
            appendLine("if [ -f '$targetPath' ]; then cp -a '$targetPath' '$bakPath' 2>/dev/null || true; fi")
            if (content.isEmpty()) {
                appendLine(": > '$tmpPath'")
            } else {
                appendLine("cat <<'__ADBGUARD_B64_END__' | base64 -d > '$tmpPath'")
                appendLine(b64Wrapped)
                appendLine("__ADBGUARD_B64_END__")
            }
            appendLine("chown $owner '$tmpPath'")
            appendLine("chmod $mode '$tmpPath'")
            appendLine("mv -f '$tmpPath' '$targetPath'")
            if (restoreSeLinux) {
                appendLine("restorecon '$targetPath' 2>/dev/null || true")
            }
        }

        val res = exec(script)
        if (res.isSuccess) {
            Result.success(Unit)
        } else {
            exec("rm -f '$tmpPath'")
            Result.failure(IllegalStateException(res.stderr.ifBlank { "原子写入失败: $targetPath" }))
        }
    }
}
