package com.example.integration.adx

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Cryptographic provider abstraction for ADX 1.0:
 * - Receiver private key is protected in Android Keystore (never hardcoded in source/config).
 * - Trusted AUTOVEX sender public keys are explicitly bound to sender identity ("AUTOVEX_2_0").
 * - InMemory implementation enables deterministic JVM tests with real ECDSA P-256 keys.
 */
interface AdxKeyTrustStore {
    fun getTrustedSenderPublicKey(sourceApp: String, keyId: String? = null): PublicKey?
    fun getReceiverPublicKey(): PublicKey
    fun getReceiverKeyId(): String
    fun signWithReceiverKey(payload: ByteArray): ByteArray
}

object AdxCryptoSecurity {

    const val ROOT_FRAMING_V1 = "ADX_ROOT_V1"
    const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
    const val SIGNATURE_ALGORITHM_LABEL = "ECDSA_P256_SHA256"

    fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(StandardCharsets.UTF_8))

    /**
     * Computes the official ADX 1.0 framed root digest ("ADX_ROOT_V1"):
     * canonical sorted list of "<normalizedPath>:<sha256Hex>" framed by "ADX_ROOT_V1\n",
     * joined with "\n" without trailing newline after the last file.
     */
    fun computeFramedRootDigest(fileHashes: Map<String, String>): String {
        val sortedEntries = fileHashes.entries.sortedBy { it.key }
        val canonicalBody = if (sortedEntries.isEmpty()) {
            ROOT_FRAMING_V1
        } else {
            ROOT_FRAMING_V1 + "\n" + sortedEntries.joinToString("\n") { "${it.key}:${it.value.lowercase()}" }
        }
        return sha256Hex(canonicalBody)
    }

    /**
     * Computes legacy variant of ADX_ROOT_V1 where every entry (including the last)
     * had a trailing newline. Used to preserve strict backward compatibility with
     * internal test packages or earlier mock generators.
     */
    fun computeLegacyFramedRootDigest(fileHashes: Map<String, String>): String {
        val canonicalBody = buildString {
            append(ROOT_FRAMING_V1)
            append('\n')
            fileHashes.entries
                .sortedBy { it.key }
                .forEach { (path, hash) ->
                    append(path)
                    append(':')
                    append(hash.lowercase())
                    append('\n')
                }
        }
        return sha256Hex(canonicalBody)
    }

    /**
     * Computes SHA-256 content digest of a canonical JSON object/value.
     */
    fun computeCanonicalDigest(value: AdxJsonValue): String =
        sha256Hex(AdxCanonicalJson.canonicalize(value))

    fun verifyEcdsaP256(
        publicKey: PublicKey,
        payload: ByteArray,
        signatureBase64: String
    ): Boolean {
        return try {
            val sigBytes = Base64.getDecoder().decode(signatureBase64.trim())
            val sig = Signature.getInstance(SIGNATURE_ALGORITHM)
            sig.initVerify(publicKey)
            sig.update(payload)
            sig.verify(sigBytes)
        } catch (_: Exception) {
            false
        }
    }

    fun encodePublicKeyBase64(publicKey: PublicKey): String =
        Base64.getEncoder().encodeToString(publicKey.encoded)

    fun publicKeyFingerprint(publicKey: PublicKey): String =
        sha256Hex(publicKey.encoded).take(16).uppercase()

    /**
     * Computes full 64-char uppercase SHA-256 hex digest of the public key's ASN.1 DER/SPKI encoding.
     */
    fun fullPublicKeyFingerprintSha256(publicKey: PublicKey): String =
        sha256Hex(publicKey.encoded).uppercase()

    /**
     * Formats full SHA-256 fingerprint with colon separators (XX:XX:XX:...:XX) for visual verification.
     */
    fun formattedPublicKeyFingerprintSha256(publicKey: PublicKey): String =
        fullPublicKeyFingerprintSha256(publicKey).chunked(2).joinToString(":")

    /**
     * Formats public key in standard RFC 7468 PEM format.
     */
    fun encodePublicKeyPem(publicKey: PublicKey): String {
        val b64 = encodePublicKeyBase64(publicKey)
        return buildString {
            append("-----BEGIN PUBLIC KEY-----\n")
            b64.chunked(64).forEach { append(it).append('\n') }
            append("-----END PUBLIC KEY-----")
        }
    }

    /**
     * Formats complete cryptographic identity payload ready for sharing with AUTOVEX 2.0.
     */
    fun formatIdentityShareText(
        appName: String = "VexFin",
        publicKey: PublicKey
    ): String {
        val formattedFp = formattedPublicKeyFingerprintSha256(publicKey)
        val rawFp = fullPublicKeyFingerprintSha256(publicKey)
        val spkiB64 = encodePublicKeyBase64(publicKey)
        val pem = encodePublicKeyPem(publicKey)
        return buildString {
            append("=== IDENTIDADE CRIPTOGRÁFICA ").append(appName.uppercase()).append(" (ADX 1.0) ===\n")
            append("Dispositivo/Aplicativo: ").append(appName).append("\n")
            append("Algoritmo: ECDSA P-256 (secp256r1)\n")
            append("Fingerprint SHA-256 (Hex Formatado):\n").append(formattedFp).append("\n\n")
            append("Fingerprint SHA-256 (Raw Hex):\n").append(rawFp).append("\n\n")
            append("Chave Pública (SPKI Base64):\n").append(spkiB64).append("\n\n")
            append("Chave Pública (PEM):\n").append(pem).append("\n")
        }
    }

    fun decodePublicKeyFromBase64OrPem(raw: String): PublicKey {
        val cleaned = raw
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace(Regex("\\s+"), "")
        val decoded = Base64.getDecoder().decode(cleaned)
        val kf = KeyFactory.getInstance("EC")
        return kf.generatePublic(X509EncodedKeySpec(decoded))
    }

    fun generateEphemeralP256KeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        return kpg.generateKeyPair()
    }

    fun signBytes(privateKey: java.security.PrivateKey, payload: ByteArray): ByteArray {
        val sig = Signature.getInstance(SIGNATURE_ALGORITHM)
        sig.initSign(privateKey)
        sig.update(payload)
        return sig.sign()
    }
}

/**
 * Production Android Keystore-backed trust store for VexFin ADX 1.0 Receiver:
 * - Generates and holds VexFin's ECDSA P-256 private key hardware/keystore-backed under [RECEIVER_KEY_ALIAS].
 * - Persists user-paired AUTOVEX 2.0 public key (X.509 SPKI Base64) in private SharedPreferences.
 * - Never stores private keys in source code, SharedPreferences, or config files.
 */
class AndroidKeystoreAdxTrustStore(
    context: Context
) : AdxKeyTrustStore {

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val RECEIVER_KEY_ALIAS = "vexfin_adx_receiver_ecdsa_p256_v1"
        private const val PREFS_NAME = "vexfin_adx_trust_store_v1"
        private const val KEY_TRUSTED_PREFIX = "trusted_pub_"
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun ensureReceiverKeyEntry(): KeyStore.PrivateKeyEntry {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (!ks.containsAlias(RECEIVER_KEY_ALIAS)) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                RECEIVER_KEY_ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            )
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
            kpg.initialize(spec)
            kpg.generateKeyPair()
        }
        return ks.getEntry(RECEIVER_KEY_ALIAS, null) as KeyStore.PrivateKeyEntry
    }

    fun registerTrustedSenderPublicKey(sourceApp: String, publicKeyBase64OrPem: String): String {
        val pub = AdxCryptoSecurity.decodePublicKeyFromBase64OrPem(publicKeyBase64OrPem)
        val encoded = AdxCryptoSecurity.encodePublicKeyBase64(pub)
        prefs.edit().putString("$KEY_TRUSTED_PREFIX$sourceApp", encoded).apply()
        return AdxCryptoSecurity.publicKeyFingerprint(pub)
    }

    fun getTrustedSenderPublicKeyBase64(sourceApp: String): String? =
        prefs.getString("$KEY_TRUSTED_PREFIX$sourceApp", null)

    fun clearTrustedSenderPublicKey(sourceApp: String) {
        prefs.edit().remove("$KEY_TRUSTED_PREFIX$sourceApp").apply()
    }

    override fun getTrustedSenderPublicKey(sourceApp: String, keyId: String?): PublicKey? {
        val encoded = prefs.getString("$KEY_TRUSTED_PREFIX$sourceApp", null) ?: return null
        return try {
            AdxCryptoSecurity.decodePublicKeyFromBase64OrPem(encoded)
        } catch (_: Exception) {
            null
        }
    }

    override fun getReceiverPublicKey(): PublicKey = ensureReceiverKeyEntry().certificate.publicKey

    override fun getReceiverKeyId(): String =
        "VEXFIN-P256-${AdxCryptoSecurity.publicKeyFingerprint(getReceiverPublicKey())}"

    override fun signWithReceiverKey(payload: ByteArray): ByteArray {
        val entry = ensureReceiverKeyEntry()
        val sig = Signature.getInstance(AdxCryptoSecurity.SIGNATURE_ALGORITHM)
        sig.initSign(entry.privateKey)
        sig.update(payload)
        return sig.sign()
    }
}

/**
 * Pure-JVM ECDSA P-256 key/trust store for deterministic local unit testing.
 */
class InMemoryAdxKeyTrustStore(
    val receiverKeyPair: KeyPair = AdxCryptoSecurity.generateEphemeralP256KeyPair(),
    private val trustedSenders: MutableMap<String, PublicKey> = mutableMapOf()
) : AdxKeyTrustStore {

    fun trustSender(sourceApp: String, publicKey: PublicKey) {
        trustedSenders[sourceApp] = publicKey
    }

    override fun getTrustedSenderPublicKey(sourceApp: String, keyId: String?): PublicKey? =
        trustedSenders[sourceApp]

    override fun getReceiverPublicKey(): PublicKey = receiverKeyPair.public

    override fun getReceiverKeyId(): String =
        "VEXFIN-P256-${AdxCryptoSecurity.publicKeyFingerprint(receiverKeyPair.public)}"

    override fun signWithReceiverKey(payload: ByteArray): ByteArray =
        AdxCryptoSecurity.signBytes(receiverKeyPair.private, payload)
}
