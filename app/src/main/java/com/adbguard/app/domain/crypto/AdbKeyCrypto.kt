package com.adbguard.app.domain.crypto

import com.adbguard.app.domain.model.AdbPublicKey
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

data class ParsedAdbKey(
    val model: AdbPublicKey,
    val rsaPublicKey: RSAPublicKey
)

/**
 * Parses and verifies Android ADB public keys (libcrypto_utils android_pubkey format)
 * and ADB RSA token signatures (equivalent to BoringSSL RSA_verify(NID_sha1, token, ...)).
 */
object AdbKeyCrypto {

    // ASN.1 DER DigestInfo prefix for SHA-1 (RFC 3447 Section 9.2)
    private val SHA1_DIGEST_INFO_PREFIX = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    )

    private const val MIN_MODULUS_WORDS = 32   // 1024-bit
    private const val MAX_MODULUS_WORDS = 256  // 8192-bit

    /**
     * Parses a single line from /data/misc/adb/adb_keys or an imported .pub file.
     * Format: <base64_android_rsa_pubkey> [optional comment]
     */
    fun parseKeyLine(line: String): Result<ParsedAdbKey> {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) {
            return Result.failure(IllegalArgumentException("空行或注释行"))
        }
        if (trimmed.any { it == '\n' || it == '\r' || it == '\u0000' }) {
            return Result.failure(IllegalArgumentException("公钥包含非法控制字符"))
        }

        val firstSpace = trimmed.indexOfFirst { it == ' ' || it == '\t' }
        val base64Part = if (firstSpace == -1) trimmed else trimmed.substring(0, firstSpace)
        val commentPart = if (firstSpace == -1) "" else trimmed.substring(firstSpace + 1).trim()

        val decoded = try {
            Base64.getDecoder().decode(base64Part)
        } catch (e: IllegalArgumentException) {
            return Result.failure(IllegalArgumentException("Base64 格式无效", e))
        }

        val rsaKey = decodeAndroidRsaPublicKey(decoded).getOrElse {
            return Result.failure(it)
        }

        val normalizedBase64 = Base64.getEncoder().encodeToString(decoded)
        val normalizedLine = if (commentPart.isNotEmpty()) {
            "$normalizedBase64 $commentPart"
        } else {
            normalizedBase64
        }

        val md5 = computeColonHexDigest(decoded, "MD5")
        val sha256 = computeColonHexDigest(decoded, "SHA-256")

        val model = AdbPublicKey(
            rawLine = normalizedLine,
            keyBlobBase64 = normalizedBase64,
            comment = commentPart,
            md5Fingerprint = md5,
            sha256Fingerprint = sha256,
            bitLength = rsaKey.modulus.bitLength()
        )
        return Result.success(ParsedAdbKey(model, rsaKey))
    }

    /**
     * Decodes AOSP android_pubkey_decode binary format:
     *   uint32_t modulus_size_words (LE)
     *   uint32_t n0inv (LE)
     *   uint8_t  modulus[modulus_size_words * 4] (LE)
     *   uint8_t  rr[modulus_size_words * 4] (LE)
     *   uint32_t exponent (LE)
     */
    fun decodeAndroidRsaPublicKey(bytes: ByteArray): Result<RSAPublicKey> {
        if (bytes.size < 12) {
            return Result.failure(IllegalArgumentException("ADB 公钥数据长度不足"))
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val modulusSizeWords = buf.int
        if (modulusSizeWords < MIN_MODULUS_WORDS || modulusSizeWords > MAX_MODULUS_WORDS) {
            return Result.failure(
                IllegalArgumentException("不支持的 RSA 模长: ${modulusSizeWords * 32} bit")
            )
        }
        val modulusBytesLen = modulusSizeWords * 4
        val expectedSize = 4 + 4 + modulusBytesLen + modulusBytesLen + 4
        if (bytes.size != expectedSize) {
            return Result.failure(
                IllegalArgumentException("ADB 公钥字节长度不匹配: 实际 ${bytes.size}, 预期 $expectedSize")
            )
        }

        // Skip n0inv
        buf.int

        // Modulus is stored little-endian; BigInteger expects big-endian unsigned
        val modulusLE = ByteArray(modulusBytesLen)
        buf.get(modulusLE)
        val modulusBE = modulusLE.reversedArray()
        val modulus = BigInteger(1, modulusBE)

        // Skip rr (Montgomery R^2 mod n)
        buf.position(buf.position() + modulusBytesLen)

        val exponentUnsigned = buf.int.toLong() and 0xFFFFFFFFL
        if (exponentUnsigned < 3L || (exponentUnsigned and 1L) == 0L) {
            return Result.failure(IllegalArgumentException("无效的 RSA 公钥指数: $exponentUnsigned"))
        }
        val exponent = BigInteger.valueOf(exponentUnsigned)

        if (modulus.bitLength() < MIN_MODULUS_WORDS * 32 - 8) {
            return Result.failure(IllegalArgumentException("RSA 模数位数异常"))
        }

        return try {
            val spec = RSAPublicKeySpec(modulus, exponent)
            val key = KeyFactory.getInstance("RSA").generatePublic(spec) as RSAPublicKey
            Result.success(key)
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("构建 RSA 公钥失败", e))
        }
    }

    /**
     * Verifies an ADB AUTH_SIGNATURE response against the 20-byte AUTH_TOKEN
     * sent by adbd.
     *
     * Standard ADB clients sign the 20-byte token as if it were a SHA-1 digest
     * (PKCS#1 v1.5 DigestInfo(SHA-1) || token), matching adbd's RSA_verify(NID_sha1, ...).
     */
    fun verifyTokenSignature(
        token: ByteArray,
        signature: ByteArray,
        publicKey: RSAPublicKey
    ): Boolean {
        if (token.isEmpty() || signature.isEmpty()) return false
        return try {
            val digestInfo = ByteArray(SHA1_DIGEST_INFO_PREFIX.size + token.size)
            System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, digestInfo, 0, SHA1_DIGEST_INFO_PREFIX.size)
            System.arraycopy(token, 0, digestInfo, SHA1_DIGEST_INFO_PREFIX.size, token.size)

            val verifier = Signature.getInstance("NONEwithRSA")
            verifier.initVerify(publicKey)
            verifier.update(digestInfo)
            if (verifier.verify(signature)) {
                return true
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Parses a multi-line adb_keys file content, skipping blank/invalid lines.
     */
    fun parseKeyFileContent(content: String): List<ParsedAdbKey> {
        val seen = LinkedHashSet<String>()
        val result = ArrayList<ParsedAdbKey>()
        content.lineSequence().forEach { line ->
            val parsed = parseKeyLine(line).getOrNull() ?: return@forEach
            if (seen.add(parsed.model.keyBlobBase64)) {
                result.add(parsed)
            }
        }
        return result
    }

    /**
     * Computes Android-style colon-separated uppercase hex digest (e.g. "AA:BB:CC:...").
     */
    fun computeColonHexDigest(data: ByteArray, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm).digest(data)
        return digest.joinToString(":") { b -> "%02X".format(b.toInt() and 0xFF) }
    }

    /**
     * Encodes a standard Java RSAPublicKey into Android's android_pubkey binary structure.
     * Useful for testing and verification.
     */
    fun encodeAndroidRsaPublicKey(publicKey: RSAPublicKey): ByteArray {
        val modBytes = (publicKey.modulus.bitLength() + 7) / 8
        val modulusSizeWords = (modBytes + 3) / 4
        val paddedLen = modulusSizeWords * 4

        val rawBE = publicKey.modulus.toByteArray()
        val fixedBE = ByteArray(paddedLen)
        val copyLen = minOf(rawBE.size, paddedLen)
        val srcOffset = rawBE.size - copyLen
        val dstOffset = paddedLen - copyLen
        System.arraycopy(rawBE, srcOffset, fixedBE, dstOffset, copyLen)
        val modulusLE = fixedBE.reversedArray()

        // n0inv = -1 / n[0] mod 2^32
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0 = publicKey.modulus.mod(r32)
        val n0inv = r32.subtract(n0.modInverse(r32)).mod(r32).toLong().toInt()

        // rr = (2^(paddedLen*8))^2 mod n
        val r = BigInteger.ONE.shiftLeft(paddedLen * 8)
        val rrBig = r.multiply(r).mod(publicKey.modulus)
        val rrRawBE = rrBig.toByteArray()
        val rrFixedBE = ByteArray(paddedLen)
        val rrCopyLen = minOf(rrRawBE.size, paddedLen)
        System.arraycopy(rrRawBE, rrRawBE.size - rrCopyLen, rrFixedBE, paddedLen - rrCopyLen, rrCopyLen)
        val rrLE = rrFixedBE.reversedArray()

        val totalSize = 4 + 4 + paddedLen + paddedLen + 4
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(modulusSizeWords)
        buf.putInt(n0inv)
        buf.put(modulusLE)
        buf.put(rrLE)
        buf.putInt(publicKey.publicExponent.toInt())
        return buf.array()
    }
}
