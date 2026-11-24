package com.example

import com.example.integration.adx.AdxCryptoSecurity
import com.example.integration.adx.InMemoryAdxKeyTrustStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Base64

class AdxCryptoIdentityTest {

    @Test
    fun `testFullSha256FingerprintDerivationAndColonFormatting`() {
        val keyPair = AdxCryptoSecurity.generateEphemeralP256KeyPair()
        val pubKey: PublicKey = keyPair.public

        // 1. Raw DER/SPKI bytes
        val derBytes = pubKey.encoded
        assertNotNull(derBytes)
        assertTrue(derBytes.isNotEmpty())

        // 2. Base64 SPKI representation
        val b64 = AdxCryptoSecurity.encodePublicKeyBase64(pubKey)
        assertFalse(b64.contains("\n"))
        val decodedPub = AdxCryptoSecurity.decodePublicKeyFromBase64OrPem(b64)
        assertEquals(pubKey, decodedPub)

        // 3. Exact manual SHA-256 calculation over SPKI bytes
        val md = MessageDigest.getInstance("SHA-256")
        val expectedFullHex = md.digest(derBytes).joinToString("") { "%02x".format(it) }.uppercase()
        val actualFullHex = AdxCryptoSecurity.fullPublicKeyFingerprintSha256(pubKey)
        assertEquals(expectedFullHex, actualFullHex)
        assertEquals(64, actualFullHex.length)

        // 4. Formatted fingerprint with separators
        val formattedFp = AdxCryptoSecurity.formattedPublicKeyFingerprintSha256(pubKey)
        val expectedFormatted = expectedFullHex.chunked(2).joinToString(":")
        assertEquals(expectedFormatted, formattedFp)
        assertEquals(32 * 2 + 31, formattedFp.length) // 32 pairs + 31 colons = 95 chars
        assertTrue(formattedFp.contains(":"))

        // 5. Short prefix (first 16 chars) matches legacy keyId
        val shortFp = AdxCryptoSecurity.publicKeyFingerprint(pubKey)
        assertEquals(actualFullHex.take(16), shortFp)
    }

    @Test
    fun `testPemEncodingAndDecoding`() {
        val keyPair = AdxCryptoSecurity.generateEphemeralP256KeyPair()
        val pubKey = keyPair.public

        val pem = AdxCryptoSecurity.encodePublicKeyPem(pubKey)
        assertTrue(pem.startsWith("-----BEGIN PUBLIC KEY-----\n"))
        assertTrue(pem.endsWith("-----END PUBLIC KEY-----"))

        val decodedFromPem = AdxCryptoSecurity.decodePublicKeyFromBase64OrPem(pem)
        assertEquals(pubKey, decodedFromPem)
    }

    @Test
    fun `testIdentityShareTextContents`() {
        val keyPair = AdxCryptoSecurity.generateEphemeralP256KeyPair()
        val pubKey = keyPair.public

        val shareText = AdxCryptoSecurity.formatIdentityShareText("VexFin", pubKey)
        assertTrue(shareText.contains("IDENTIDADE CRIPTOGRÁFICA VEXFIN"))
        assertTrue(shareText.contains("ECDSA P-256 (secp256r1)"))
        assertTrue(shareText.contains("Fingerprint SHA-256 (Hex Formatado):"))
        assertTrue(shareText.contains("Chave Pública (SPKI Base64):"))
        assertTrue(shareText.contains("Chave Pública (PEM):"))
        assertTrue(shareText.contains(AdxCryptoSecurity.formattedPublicKeyFingerprintSha256(pubKey)))
        assertTrue(shareText.contains(AdxCryptoSecurity.encodePublicKeyBase64(pubKey)))
    }

    @Test
    fun `testTrustStorePreservesIdentityWithoutRegenerating`() {
        val trustStore = InMemoryAdxKeyTrustStore()
        val firstPubKey = trustStore.getReceiverPublicKey()
        val firstFp = AdxCryptoSecurity.formattedPublicKeyFingerprintSha256(firstPubKey)

        val secondPubKey = trustStore.getReceiverPublicKey()
        val secondFp = AdxCryptoSecurity.formattedPublicKeyFingerprintSha256(secondPubKey)

        assertEquals(firstPubKey, secondPubKey)
        assertEquals(firstFp, secondFp)
    }
}
