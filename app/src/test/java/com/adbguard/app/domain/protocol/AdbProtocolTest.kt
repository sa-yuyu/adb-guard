package com.adbguard.app.domain.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AdbProtocolTest {

    @Test
    fun encodeAndParseValidHeader() {
        val raw = AdbProtocol.encodeHeader(
            command = AdbProtocol.A_AUTH,
            arg0 = AdbProtocol.ADB_AUTH_TOKEN,
            arg1 = 0,
            dataLength = 20,
            dataCheck = 1234
        )
        assertEquals(24, raw.size)

        val parsed = AdbProtocol.parseHeader(raw)
        assertTrue(parsed.isValid)
        assertEquals(AdbProtocol.A_AUTH, parsed.command)
        assertEquals(AdbProtocol.ADB_AUTH_TOKEN, parsed.arg0)
        assertEquals(20, parsed.dataLength)
        assertEquals(1234, parsed.dataCheck)
    }

    @Test
    fun detectsCorruptedMagicHeader() {
        val raw = AdbProtocol.encodeHeader(AdbProtocol.A_OPEN, 1, 0, 10)
        raw[23] = (raw[23].toInt() xor 0x01).toByte()
        val parsed = AdbProtocol.parseHeader(raw)
        assertFalse(parsed.isValid)
    }

    @Test
    fun classifiesOpenDestinations() {
        val shellCmd = AdbProtocol.classifyOpenDestination("shell,v2,TERM=xterm:pm list packages\u0000".toByteArray())
        assertEquals("SHELL", shellCmd.action)
        assertTrue(shellCmd.summary.contains("pm list packages"))
        assertFalse(shellCmd.isSyncStream)

        val interactive = AdbProtocol.classifyOpenDestination("shell,v2:\u0000".toByteArray())
        assertEquals("SHELL_INTERACTIVE", interactive.action)

        val sync = AdbProtocol.classifyOpenDestination("sync:\u0000".toByteArray())
        assertEquals("SYNC", sync.action)
        assertTrue(sync.isSyncStream)

        val forward = AdbProtocol.classifyOpenDestination("tcp:8080\u0000".toByteArray())
        assertEquals("FORWARD", forward.action)
    }

    @Test
    fun parsesSyncPushAndPullPaths() {
        val pushSpec = "/sdcard/Download/test.apk,33188".toByteArray(Charsets.UTF_8)
        val pushBuf = ByteBuffer.allocate(8 + pushSpec.size).order(ByteOrder.LITTLE_ENDIAN)
        pushBuf.put("SEND".toByteArray(Charsets.US_ASCII))
        pushBuf.putInt(pushSpec.size)
        pushBuf.put(pushSpec)

        val pushParsed = AdbProtocol.parseSyncRequest(pushBuf.array())
        assertNotNull(pushParsed)
        assertEquals("SYNC_PUSH", pushParsed!!.first)
        assertEquals("上传文件: /sdcard/Download/test.apk", pushParsed.second)

        val pullPath = "/data/local/tmp/out.log".toByteArray(Charsets.UTF_8)
        val pullBuf = ByteBuffer.allocate(8 + pullPath.size).order(ByteOrder.LITTLE_ENDIAN)
        pullBuf.put("RECV".toByteArray(Charsets.US_ASCII))
        pullBuf.putInt(pullPath.size)
        pullBuf.put(pullPath)

        val pullParsed = AdbProtocol.parseSyncRequest(pullBuf.array())
        assertNotNull(pullParsed)
        assertEquals("SYNC_PULL", pullParsed!!.first)
        assertEquals("下载文件: /data/local/tmp/out.log", pullParsed.second)

        val statBuf = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        statBuf.put("STAT".toByteArray(Charsets.US_ASCII))
        statBuf.putInt(4)
        statBuf.put("/tmp".toByteArray())
        assertNull(AdbProtocol.parseSyncRequest(statBuf.array()))
    }
}
