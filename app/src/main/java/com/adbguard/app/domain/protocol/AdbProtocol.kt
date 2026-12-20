package com.adbguard.app.domain.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * ADB wire protocol constants and packet header/service parsers.
 */
object AdbProtocol {
    const val HEADER_SIZE = 24
    const val MAX_REASONABLE_PAYLOAD = 4 * 1024 * 1024 // 4 MB safety guard

    // ADB commands (little-endian ASCII)
    const val A_SYNC = 0x434e5953 // "SYNC"
    const val A_CNXN = 0x4e584e43 // "CNXN"
    const val A_AUTH = 0x48545541 // "AUTH"
    const val A_OPEN = 0x4e45504f // "OPEN"
    const val A_OKAY = 0x59414b4f // "OKAY"
    const val A_CLSE = 0x45534c43 // "CLSE"
    const val A_WRTE = 0x45545257 // "WRTE"
    const val A_STLS = 0x534c5453 // "STLS"

    // A_AUTH arg0 values
    const val ADB_AUTH_TOKEN = 1
    const val ADB_AUTH_SIGNATURE = 2
    const val ADB_AUTH_RSAPUBLICKEY = 3

    data class PacketHeader(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val dataLength: Int,
        val dataCheck: Int,
        val magic: Int
    ) {
        val isValid: Boolean
            get() = (command xor -1) == magic &&
                dataLength >= 0 &&
                dataLength <= MAX_REASONABLE_PAYLOAD
    }

    fun parseHeader(bytes: ByteArray, offset: Int = 0): PacketHeader {
        val buf = ByteBuffer.wrap(bytes, offset, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        return PacketHeader(
            command = buf.int,
            arg0 = buf.int,
            arg1 = buf.int,
            dataLength = buf.int,
            dataCheck = buf.int,
            magic = buf.int
        )
    }

    fun encodeHeader(
        command: Int,
        arg0: Int,
        arg1: Int,
        dataLength: Int,
        dataCheck: Int = 0
    ): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(command)
        buf.putInt(arg0)
        buf.putInt(arg1)
        buf.putInt(dataLength)
        buf.putInt(dataCheck)
        buf.putInt(command xor -1)
        return buf.array()
    }

    data class ParsedOpenCommand(
        val action: String,
        val summary: String,
        val isSyncStream: Boolean
    )

    /**
     * Classifies an ADB A_OPEN destination string (e.g., "shell,v2:id", "sync:", "tcp:8080").
     */
    fun classifyOpenDestination(rawPayload: ByteArray): ParsedOpenCommand {
        val dest = rawPayload
            .takeWhile { it != 0.toByte() }
            .toByteArray()
            .toString(Charsets.UTF_8)
            .trim()

        return when {
            dest.startsWith("sync:") -> ParsedOpenCommand(
                action = "SYNC",
                summary = "打开文件传输通道 (sync)",
                isSyncStream = true
            )
            dest.startsWith("shell") -> {
                val colonIdx = dest.indexOf(':')
                val cmd = if (colonIdx != -1) dest.substring(colonIdx + 1).trim() else ""
                if (cmd.isEmpty()) {
                    ParsedOpenCommand("SHELL_INTERACTIVE", "打开交互式 Shell", false)
                } else {
                    ParsedOpenCommand("SHELL", "执行命令: $cmd", false)
                }
            }
            dest.startsWith("exec:") -> {
                val cmd = dest.removePrefix("exec:").trim()
                ParsedOpenCommand("EXEC", "执行 exec: $cmd", false)
            }
            dest.startsWith("abb_exec:") || dest.startsWith("abb:") -> {
                val cmd = dest.substringAfter(':').replace('\u0000', ' ').trim()
                ParsedOpenCommand("ABB", "系统服务调用: $cmd", false)
            }
            dest.startsWith("reboot:") -> {
                val target = dest.removePrefix("reboot:").ifBlank { "system" }
                ParsedOpenCommand("REBOOT", "触发设备重启 ($target)", false)
            }
            dest.startsWith("tcp:") || dest.startsWith("local") -> {
                ParsedOpenCommand("FORWARD", "端口/套接字转发: $dest", false)
            }
            dest.startsWith("reverse:") -> {
                ParsedOpenCommand("REVERSE", "反向代理: $dest", false)
            }
            dest.startsWith("root:") || dest.startsWith("unroot:") -> {
                ParsedOpenCommand("ROOT_MODE", "切换 adbd 权限: $dest", false)
            }
            else -> ParsedOpenCommand("OPEN", "打开通道: ${dest.ifBlank { "(empty)" }}", false)
        }
    }

    /**
     * Attempts to extract a file path from an ADB sync protocol request packet:
     *   4-byte ASCII ID ("SEND", "RECV", "STAT", "STA2", "LIST", "LIS2") +
     *   4-byte LE path length + UTF-8 path (SEND has ",mode" suffix).
     */
    fun parseSyncRequest(payload: ByteArray): Pair<String, String>? {
        if (payload.size < 8) return null
        val id = String(payload, 0, 4, Charsets.US_ASCII)
        val action = when (id) {
            "SEND", "SND2" -> "SYNC_PUSH"
            "RECV", "RCV2" -> "SYNC_PULL"
            "STAT", "STA2", "LST2" -> return null // noisy metadata stat
            "LIST", "LIS2" -> "SYNC_LIST"
            else -> return null
        }
        val pathLen = ByteBuffer.wrap(payload, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (pathLen <= 0 || pathLen > 4096 || 8 + pathLen > payload.size) return null
        var path = String(payload, 8, pathLen, Charsets.UTF_8)
        if (action == "SYNC_PUSH") {
            // SEND path format is "<remote_path>,<decimal_mode>"
            val comma = path.lastIndexOf(',')
            if (comma > 0) path = path.substring(0, comma)
        }
        val label = when (action) {
            "SYNC_PUSH" -> "上传文件: $path"
            "SYNC_PULL" -> "下载文件: $path"
            "SYNC_LIST" -> "列举目录: $path"
            else -> path
        }
        return action to label
    }
}
