package com.adbguard.app.domain.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64

class AdbKeyCryptoTest {

    private val sha1DigestInfoPrefix = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    )

    @Test
    fun encodeDecodeAndVerifyRsa2048TokenSignature() {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp1 = kpg.generateKeyPair()
        val kp2 = kpg.generateKeyPair()

        val encoded1 = AdbKeyCrypto.encodeAndroidRsaPublicKey(kp1.public as RSAPublicKey)
        assertEquals(524, encoded1.size)

        val pubLine = "${Base64.getEncoder().encodeToString(encoded1)} alice@workstation"
        val parsed = AdbKeyCrypto.parseKeyLine(pubLine).getOrThrow()

        assertEquals("alice@workstation", parsed.model.comment)
        assertEquals(2048, parsed.model.bitLength)
        assertEquals(47, parsed.model.md5Fingerprint.length) // 16 hex pairs + 15 colons
        assertEquals((kp1.public as RSAPublicKey).modulus, parsed.rsaPublicKey.modulus)
        assertEquals((kp1.public as RSAPublicKey).publicExponent, parsed.rsaPublicKey.publicExponent)

        // Simulate ADB client signing 20-byte random AUTH_TOKEN with NID_sha1 DigestInfo
        val token = ByteArray(20) { (it + 7).toByte() }
        val digestInfo = sha1DigestInfoPrefix + token

        val signer1 = Signature.getInstance("NONEwithRSA")
        signer1.initSign(kp1.private)
        signer1.update(digestInfo)
        val sig1 = signer1.sign()

        val signer2 = Signature.getInstance("NONEwithRSA")
        signer2.initSign(kp2.private)
        signer2.update(digestInfo)
        val sig2 = signer2.sign()

        assertTrue("Valid signature must verify", AdbKeyCrypto.verifyTokenSignature(token, sig1, parsed.rsaPublicKey))
        assertFalse("Wrong key signature must fail", AdbKeyCrypto.verifyTokenSignature(token, sig2, parsed.rsaPublicKey))

        val tamperedToken = token.copyOf().apply { this[0] = (this[0].toInt() xor 0xFF).toByte() }
        assertFalse("Tampered token must fail", AdbKeyCrypto.verifyTokenSignature(tamperedToken, sig1, parsed.rsaPublicKey))
    }

    @Test
    fun rejectsInvalidKeyFormats() {
        assertTrue(AdbKeyCrypto.parseKeyLine("").isFailure)
        assertTrue(AdbKeyCrypto.parseKeyLine("not-valid-base64!!!").isFailure)
        assertTrue(AdbKeyCrypto.parseKeyLine("AAAA short").isFailure)
        assertTrue(AdbKeyCrypto.parseKeyLine("ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAABAQ==").isFailure)
    }

    @Test
    fun deduplicatesKeyFileLines() {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val encoded = AdbKeyCrypto.encodeAndroidRsaPublicKey(kpg.generateKeyPair().public as RSAPublicKey)
        val b64 = Base64.getEncoder().encodeToString(encoded)

        val fileContent = """
            # comment
            $b64 host-a
            
            $b64 host-a-duplicate
        """.trimIndent()

        val parsed = AdbKeyCrypto.parseKeyFileContent(fileContent)
        assertEquals(1, parsed.size)
        assertEquals("host-a", parsed[0].model.comment)
    }
}
