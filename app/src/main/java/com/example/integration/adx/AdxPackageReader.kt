package com.example.integration.adx

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream

/**
 * Hardened ADX 1.0 (.adx ZIP UTF-8) package reader and structural/cryptographic validator.
 *
 * Security protections enforced BEFORE any financial write:
 * - ZIP Slip / path traversal rejection (blocks "..", leading "/", "\\", null bytes, control chars)
 * - ZIP bomb & resource exhaustion limits (entry count, per-entry bytes, total bytes, compression ratio)
 * - Mandatory ADX 1.0 layout enforcement (manifest, integrity, entities/, links, tombstones, attachments)
 * - Exact FINANCIAL_CORE 12-entity whitelist (rejects measurement_entries / alert_records)
 * - SHA-256 verification of every package entry + ADX_ROOT_V1 framed root digest
 * - Independent ECDSA P-256 signature verification against trusted AUTOVEX public key
 */
object AdxPackageReader {

    const val MAX_ENTRY_COUNT = 512
    const val MAX_SINGLE_ENTRY_BYTES = 10L * 1024L * 1024L // 10 MB
    const val MAX_TOTAL_UNCOMPRESSED_BYTES = 32L * 1024L * 1024L // 32 MB
    const val MAX_COMPRESSION_RATIO = 120.0

    private val MANDATORY_PATHS = listOf(
        "manifest.json",
        "integrity.json",
        "relationships/links.json",
        "deletions/tombstones.json",
        "attachments/index.json"
    )

    private val SAFE_ENTRY_PATH_REGEX = Regex("^[a-zA-Z0-9._/-]+$")

    sealed class ReadOutcome {
        data class Parsed(val pkg: AdxParsedPackageV1) : ReadOutcome()
        data class FatalRejection(val errors: List<String>) : ReadOutcome()
    }

    fun readAndValidate(
        inputStream: InputStream,
        trustStore: AdxKeyTrustStore
    ): ReadOutcome {
        val extractedEntries = linkedMapOf<String, ByteArray>()
        var totalBytes = 0L
        var entryCount = 0

        try {
            ZipInputStream(inputStream, StandardCharsets.UTF_8).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val name = entry.name ?: return ReadOutcome.FatalRejection(listOf("Entrada ZIP com nome nulo."))

                    // 1. Strict ZIP Slip & Path Traversal validation
                    val pathError = validateZipEntryPath(name)
                    if (pathError != null) {
                        return ReadOutcome.FatalRejection(listOf(pathError))
                    }

                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }

                    entryCount++
                    if (entryCount > MAX_ENTRY_COUNT) {
                        return ReadOutcome.FatalRejection(
                            listOf("Limite de arquivos no pacote ADX excedido (máx. $MAX_ENTRY_COUNT).")
                        )
                    }

                    if (extractedEntries.containsKey(name)) {
                        return ReadOutcome.FatalRejection(listOf("Entrada duplicada no pacote ZIP: '$name'."))
                    }

                    // 2. Bounded read with ZIP bomb protection
                    val baos = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var entryBytes = 0L
                    while (true) {
                        val read = zis.read(buf)
                        if (read <= 0) break
                        entryBytes += read
                        totalBytes += read
                        if (entryBytes > MAX_SINGLE_ENTRY_BYTES) {
                            return ReadOutcome.FatalRejection(
                                listOf("Arquivo '$name' excede o limite máximo de ${MAX_SINGLE_ENTRY_BYTES / (1024 * 1024)} MB (proteção ZIP bomb).")
                            )
                        }
                        if (totalBytes > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                            return ReadOutcome.FatalRejection(
                                listOf("Tamanho total descompactado do pacote excede ${MAX_TOTAL_UNCOMPRESSED_BYTES / (1024 * 1024)} MB (proteção ZIP bomb).")
                            )
                        }
                        baos.write(buf, 0, read)
                    }
                    val compressedSize = entry.compressedSize
                    if (compressedSize > 0L && entryBytes > 64 * 1024L) {
                        val ratio = entryBytes.toDouble() / compressedSize.toDouble()
                        if (ratio > MAX_COMPRESSION_RATIO) {
                            return ReadOutcome.FatalRejection(
                                listOf("Taxa de compressão anômala em '$name' (${"%.1f".format(ratio)}x — proteção ZIP bomb).")
                            )
                        }
                    }
                    extractedEntries[name] = baos.toByteArray()
                    zis.closeEntry()
                }
            }
        } catch (e: Exception) {
            return ReadOutcome.FatalRejection(
                listOf("Arquivo '.adx' inválido ou corrompido: ${e.message ?: "falha de leitura ZIP"}.")
            )
        }

        if (extractedEntries.isEmpty()) {
            return ReadOutcome.FatalRejection(listOf("Arquivo '.adx' vazio ou formato ZIP inválido."))
        }

        val errors = mutableListOf<String>()

        // 3. Mandatory ADX 1.0 files check
        MANDATORY_PATHS.forEach { req ->
            if (!extractedEntries.containsKey(req)) {
                errors.add("Arquivo obrigatório ausente no pacote ADX: '$req'.")
            }
        }
        val entityPaths = extractedEntries.keys.filter { it.startsWith("entities/") && it.endsWith(".json") }
        if (entityPaths.isEmpty()) {
            errors.add("Diretório obrigatório 'entities/' não contém arquivos de entidades.")
        }
        if (errors.isNotEmpty()) {
            return ReadOutcome.FatalRejection(errors)
        }

        // 4. Parse manifest.json
        val manifest = try {
            parseManifest(extractedEntries.getValue("manifest.json"), errors)
        } catch (e: Exception) {
            return ReadOutcome.FatalRejection(listOf("manifest.json inválido: ${e.message}"))
        }

        // 5. Parse integrity.json
        val integrity = try {
            parseIntegrity(extractedEntries.getValue("integrity.json"), errors)
        } catch (e: Exception) {
            return ReadOutcome.FatalRejection(listOf("integrity.json inválido: ${e.message}"))
        }

        // 6. Validate SHA-256 hashes of ALL files + ADX_ROOT_V1 framed root digest
        val computedFileHashes = linkedMapOf<String, String>()
        extractedEntries.forEach { (path, bytes) ->
            if (path != "integrity.json") {
                computedFileHashes[path] = AdxCryptoSecurity.sha256Hex(bytes)
            }
        }
        var sha256Valid = true
        if (integrity.framing != AdxCryptoSecurity.ROOT_FRAMING_V1) {
            sha256Valid = false
            errors.add("Framing de integridade inválido: '${integrity.framing}' (esperado '${AdxCryptoSecurity.ROOT_FRAMING_V1}').")
        }
        if (!integrity.hashAlgorithm.equals("SHA-256", ignoreCase = true)) {
            sha256Valid = false
            errors.add("Algoritmo de hash não suportado: '${integrity.hashAlgorithm}'.")
        }
        // Every non-integrity file in ZIP must match integrity.json fileDigests 1:1
        if (integrity.fileDigests.keys != computedFileHashes.keys) {
            sha256Valid = false
            val missingInIntegrity = computedFileHashes.keys - integrity.fileDigests.keys
            val missingInZip = integrity.fileDigests.keys - computedFileHashes.keys
            if (missingInIntegrity.isNotEmpty()) {
                errors.add("Arquivos presentes no pacote fora do manifesto de integridade: ${missingInIntegrity.joinToString()}.")
            }
            if (missingInZip.isNotEmpty()) {
                errors.add("Arquivos declarados em integrity.json ausentes no pacote: ${missingInZip.joinToString()}.")
            }
        }
        computedFileHashes.forEach { (path, actualHash) ->
            val declared = integrity.fileDigests[path]?.lowercase()
            if (declared == null || declared != actualHash) {
                sha256Valid = false
                errors.add("Divergência SHA-256 no arquivo '$path' (conteúdo alterado ou corrompido).")
            }
        }
        val computedRoot = AdxCryptoSecurity.computeFramedRootDigest(computedFileHashes)
        val matchesRoot = computedRoot.equals(integrity.rootDigest, ignoreCase = true) ||
            AdxCryptoSecurity.computeLegacyFramedRootDigest(computedFileHashes).equals(integrity.rootDigest, ignoreCase = true)
        if (!matchesRoot) {
            sha256Valid = false
            errors.add("Divergência na raiz de integridade ADX_ROOT_V1 (esperado $computedRoot).")
        }

        // 7. Independent ECDSA P-256 authenticity check (SHA-256 alone is NEVER sufficient!)
        val authenticityStatus = verifyAuthenticity(manifest, integrity, trustStore)
        if (authenticityStatus != AdxAuthenticityStatus.VERIFIED) {
            errors.add("Falha de autenticidade: ${authenticityStatus.labelPt}.")
        }

        // 8. Parse entities/ strictly enforcing the 12 FINANCIAL_CORE entities & lowercase RFC 4122 syncUuids
        val parsedEntities = mutableListOf<AdxEntityRecordV1>()
        for (path in entityPaths.sorted()) {
            val entityType = path.removePrefix("entities/").removeSuffix(".json")
            if (entityType in AdxProtocolConstants.EXCLUDED_NON_FINANCIAL_ENTITIES) {
                errors.add("Entidade '$entityType' não permitida no perfil ${AdxProtocolConstants.PROFILE_FINANCIAL_CORE}.")
                continue
            }
            if (entityType !in AdxProtocolConstants.FINANCIAL_CORE_ENTITIES) {
                errors.add("Entidade desconhecida ou fora do escopo FINANCIAL_CORE: '$entityType'.")
                continue
            }
            try {
                parseEntityFile(entityType, extractedEntries.getValue(path), parsedEntities, errors)
            } catch (e: Exception) {
                errors.add("Falha ao interpretar '$path': ${e.message}")
            }
        }

        // 9. Parse relationships/links.json
        val links = try {
            parseLinks(extractedEntries.getValue("relationships/links.json"), errors)
        } catch (e: Exception) {
            errors.add("relationships/links.json inválido: ${e.message}")
            emptyList()
        }

        // 10. Parse deletions/tombstones.json
        val tombstones = try {
            parseTombstones(extractedEntries.getValue("deletions/tombstones.json"), errors)
        } catch (e: Exception) {
            errors.add("deletions/tombstones.json inválido: ${e.message}")
            emptyList()
        }

        // 11. Parse attachments/index.json & validate blobs, MIME types, sizes, and SHA-256
        val attachmentBlobs = linkedMapOf<String, ByteArray>()
        val attachments = try {
            parseAttachments(
                indexBytes = extractedEntries.getValue("attachments/index.json"),
                allEntries = extractedEntries,
                blobCollector = attachmentBlobs,
                errors = errors
            )
        } catch (e: Exception) {
            errors.add("attachments/index.json inválido: ${e.message}")
            emptyList()
        }

        return ReadOutcome.Parsed(
            AdxParsedPackageV1(
                manifest = manifest,
                integrity = integrity,
                entities = parsedEntities.sortedBy { it.changeSequence },
                links = links,
                tombstones = tombstones.sortedBy { it.changeSequence },
                attachments = attachments,
                attachmentBlobs = attachmentBlobs,
                sha256Valid = sha256Valid,
                authenticityStatus = authenticityStatus,
                structuralErrors = errors
            )
        )
    }

    fun readAndValidateBytes(bytes: ByteArray, trustStore: AdxKeyTrustStore): ReadOutcome =
        readAndValidate(ByteArrayInputStream(bytes), trustStore)

    /**
     * Validates structural integrity of the 4 core metadata/structure files from AUTOVEX:
     * manifest.json, integrity.json, relationships/links.json, attachments/index.json.
     * Returns list of errors (empty if completely valid).
     */
    fun validateStructuralFiles(
        manifestBytes: ByteArray,
        integrityBytes: ByteArray,
        linksBytes: ByteArray,
        attachmentsIndexBytes: ByteArray,
        trustStore: AdxKeyTrustStore? = null
    ): List<String> {
        val errors = mutableListOf<String>()
        val manifest = try {
            parseManifest(manifestBytes, errors)
        } catch (e: Exception) {
            errors.add("manifest.json inválido: ${e.message}")
            null
        }

        val integrity = try {
            parseIntegrity(integrityBytes, errors)
        } catch (e: Exception) {
            errors.add("integrity.json inválido: ${e.message}")
            null
        }

        try {
            parseLinks(linksBytes, errors)
        } catch (e: Exception) {
            errors.add("relationships/links.json inválido: ${e.message}")
        }

        try {
            parseAttachments(
                indexBytes = attachmentsIndexBytes,
                allEntries = emptyMap(),
                blobCollector = mutableMapOf(),
                errors = errors
            )
        } catch (e: Exception) {
            errors.add("attachments/index.json inválido: ${e.message}")
        }

        if (manifest != null && integrity != null && trustStore != null) {
            val authenticity = verifyAuthenticity(manifest, integrity, trustStore)
            if (authenticity != AdxAuthenticityStatus.VERIFIED) {
                errors.add("Falha de autenticidade: ${authenticity.labelPt}.")
            }
        }

        return errors
    }

    internal fun validateZipEntryPath(path: String): String? {
        if (path.isBlank()) return "Caminho de entrada ZIP vazio."
        if (path.contains('\u0000')) return "Caminho ZIP contém caractere nulo inválido."
        if (path.startsWith("/") || path.startsWith("\\") || path.contains("\\")) {
            return "Caminho ZIP absoluto ou com barra invertida bloqueado: '$path'."
        }
        val segments = path.split("/")
        if (segments.any { it == ".." || it == "." }) {
            return "Tentativa de path traversal (ZIP Slip) bloqueada em '$path'."
        }
        if (!SAFE_ENTRY_PATH_REGEX.matches(path)) {
            return "Caminho ZIP contém caracteres não permitidos: '$path'."
        }
        return null
    }

    internal fun verifyAuthenticity(
        manifest: AdxManifestV1,
        integrity: AdxIntegrityV1,
        trustStore: AdxKeyTrustStore
    ): AdxAuthenticityStatus {
        if (integrity.signatureBase64.isBlank()) {
            return AdxAuthenticityStatus.MISSING_SIGNATURE
        }
        val trustedKey = trustStore.getTrustedSenderPublicKey(
            sourceApp = manifest.sourceApp,
            keyId = integrity.signerKeyId ?: manifest.senderKeyId
        ) ?: return AdxAuthenticityStatus.UNTRUSTED_KEY

        val declaredFp = integrity.signerFingerprintSha256
        if (!declaredFp.isNullOrBlank()) {
            val trustedFullFp = AdxCryptoSecurity.fullPublicKeyFingerprintSha256(trustedKey)
            val cleanDeclared = declaredFp.replace(":", "").uppercase()
            if (!trustedFullFp.equals(cleanDeclared, ignoreCase = true) &&
                !AdxCryptoSecurity.publicKeyFingerprint(trustedKey).equals(cleanDeclared.take(16), ignoreCase = true)
            ) {
                return AdxAuthenticityStatus.UNTRUSTED_KEY
            }
        }

        // Canonical signed payload ties ADX_ROOT_V1, protocol version, packageId, sourceApp, syncType, and rootDigest together
        val signedPayload = buildSignaturePayload(manifest, integrity.rootDigest)
        val ok = AdxCryptoSecurity.verifyEcdsaP256(
            publicKey = trustedKey,
            payload = signedPayload,
            signatureBase64 = integrity.signatureBase64
        )
        return if (ok) AdxAuthenticityStatus.VERIFIED else AdxAuthenticityStatus.INVALID_SIGNATURE
    }

    /**
     * Canonical payload signed by AUTOVEX ECDSA P-256 key and verified by VexFin.
     */
    fun buildSignaturePayload(manifest: AdxManifestV1, rootDigest: String): ByteArray {
        val canonical = "${AdxCryptoSecurity.ROOT_FRAMING_V1}|${manifest.protocolVersion}|${manifest.packageId}|${manifest.sourceApp}|${manifest.destinationApp}|${manifest.syncType.name}|${rootDigest.lowercase()}"
        return canonical.toByteArray(StandardCharsets.UTF_8)
    }

    internal fun parseManifest(bytes: ByteArray, errors: MutableList<String>): AdxManifestV1 {
        val obj = AdxCanonicalJson.parseObject(String(bytes, StandardCharsets.UTF_8))
        val vSnake = obj.stringOrNull("protocol_version")
        val vCamel = obj.stringOrNull("protocolVersion")
        if (vSnake != null && vCamel != null && vSnake != vCamel) {
            errors.add("manifest.json com definições ambíguas e conflitantes de 'protocol_version' ('$vSnake' vs '$vCamel').")
        }
        val version = vSnake ?: vCamel ?: obj.stringOrNull("adx_version").orEmpty()

        val pSnake = obj.stringOrNull("package_id")
        val pCamel = obj.stringOrNull("packageId")
        if (pSnake != null && pCamel != null && pSnake != pCamel) {
            errors.add("manifest.json com definições ambíguas e conflitantes de 'package_id' ('$pSnake' vs '$pCamel').")
        }
        val packageId = pSnake ?: pCamel.orEmpty()

        val sSnake = obj.stringOrNull("source_app")
        val sCamel = obj.stringOrNull("sourceApp")
        if (sSnake != null && sCamel != null && sSnake != sCamel) {
            errors.add("manifest.json com definições conflitantes de 'source_app'.")
        }
        val sourceApp = sSnake ?: sCamel.orEmpty()

        val dSnake = obj.stringOrNull("destination_app")
        val dCamel = obj.stringOrNull("destinationApp")
        if (dSnake != null && dCamel != null && dSnake != dCamel) {
            errors.add("manifest.json com definições conflitantes de 'destination_app'.")
        }
        val destinationApp = dSnake ?: dCamel.orEmpty()

        val profile = obj.stringOrNull("profile").orEmpty()

        val tSnake = obj.stringOrNull("sync_type")
        val tCamel = obj.stringOrNull("syncType")
        if (tSnake != null && tCamel != null && !tSnake.equals(tCamel, ignoreCase = true)) {
            errors.add("manifest.json com definições conflitantes de 'sync_type'.")
        }
        val syncTypeRaw = tSnake ?: tCamel.orEmpty()

        val exportedAt = obj.longOrNull("exported_at_millis")
            ?: obj.longOrNull("exportedAtMillis")
            ?: obj.longOrNull("created_at_millis")
            ?: obj.longOrNull("createdAtMillis")
            ?: 0L

        if (version != AdxProtocolConstants.SUPPORTED_PROTOCOL_VERSION) {
            errors.add("Versão de protocolo ADX incompatível: '$version' (suportada: '${AdxProtocolConstants.SUPPORTED_PROTOCOL_VERSION}').")
        }
        if (packageId.isBlank()) {
            errors.add("manifest.json sem package_id obrigatório.")
        }
        if (sourceApp != AdxProtocolConstants.EXPECTED_SOURCE_APP) {
            errors.add("Origem não autorizada no manifest: '$sourceApp' (esperado '${AdxProtocolConstants.EXPECTED_SOURCE_APP}').")
        }
        if (destinationApp != AdxProtocolConstants.DESTINATION_APP) {
            errors.add("Destino incompatível no manifest: '$destinationApp' (esperado '${AdxProtocolConstants.DESTINATION_APP}').")
        }
        if (profile != AdxProtocolConstants.PROFILE_FINANCIAL_CORE) {
            errors.add("Perfil incompatível no manifest: '$profile' (esperado '${AdxProtocolConstants.PROFILE_FINANCIAL_CORE}').")
        }
        val syncType = when (syncTypeRaw.uppercase()) {
            "FULL" -> AdxSyncType.FULL
            "INCREMENTAL" -> AdxSyncType.INCREMENTAL
            else -> {
                errors.add("Tipo de sincronização inválido: '$syncTypeRaw' (esperado FULL ou INCREMENTAL).")
                AdxSyncType.INCREMENTAL
            }
        }

        val activeUuids = linkedSetOf<String>()
        val activeUuidsByEntity = linkedMapOf<String, Set<String>>()

        // Support active_uuids / activeUuids as either flat Array or Map of entity -> array
        val arrActive = obj.arrOrNull("active_uuids") ?: obj.arrOrNull("activeUuids")
        val objActive = obj.objOrNull("active_uuids") ?: obj.objOrNull("activeUuids")

        if (arrActive != null) {
            arrActive.items.forEach { elem ->
                val uuid = (elem as? AdxJsonValue.Str)?.value
                if (!AdxCanonicalJson.isValidSyncUuid(uuid)) {
                    errors.add("UUID inválido em active_uuids: '$uuid' (esperado RFC 4122 minúsculo).")
                } else {
                    activeUuids.add(uuid!!)
                }
            }
        } else if (objActive != null) {
            objActive.entries.forEach { (entityType, value) ->
                val entityUuids = linkedSetOf<String>()
                if (value is AdxJsonValue.Arr) {
                    value.items.forEach { elem ->
                        val uuid = (elem as? AdxJsonValue.Str)?.value
                        if (!AdxCanonicalJson.isValidSyncUuid(uuid)) {
                            errors.add("UUID inválido em active_uuids[$entityType]: '$uuid' (esperado RFC 4122 minúsculo).")
                        } else {
                            activeUuids.add(uuid!!)
                            entityUuids.add(uuid)
                        }
                    }
                }
                activeUuidsByEntity[entityType] = entityUuids
            }
        }

        val counts = linkedMapOf<String, Int>()
        val countsObj = obj.objOrNull("entity_counts") ?: obj.objOrNull("counts")
        countsObj?.entries?.forEach { (k, v) ->
            if (v is AdxJsonValue.Num) {
                counts[k] = v.raw.toIntOrNull() ?: 0
            }
        }

        val cursorStart = obj.stringOrNull("source_cursor_start")
            ?: obj.stringOrNull("sourceCursorStart")
            ?: obj.stringOrNull("cursor_start")
            ?: obj.stringOrNull("cursorStart")

        val cursorEnd = obj.stringOrNull("source_cursor_end")
            ?: obj.stringOrNull("sourceCursorEnd")
            ?: obj.stringOrNull("cursor_end")
            ?: obj.stringOrNull("cursorEnd")

        val senderKeyId = obj.stringOrNull("sender_key_id")
            ?: obj.stringOrNull("senderKeyId")

        return AdxManifestV1(
            protocolVersion = version,
            packageId = packageId,
            sourceApp = sourceApp,
            destinationApp = destinationApp,
            profile = profile,
            syncType = syncType,
            exportedAtMillis = exportedAt,
            sourceCursorStart = cursorStart,
            sourceCursorEnd = cursorEnd,
            activeUuids = activeUuids,
            entityCounts = counts,
            senderKeyId = senderKeyId,
            activeUuidsByEntity = activeUuidsByEntity
        )
    }

    internal fun parseIntegrity(bytes: ByteArray, errors: MutableList<String>): AdxIntegrityV1 {
        val obj = AdxCanonicalJson.parseObject(String(bytes, StandardCharsets.UTF_8))
        val framing = obj.stringOrNull("framing")
            ?: obj.stringOrNull("root_algorithm")
            ?: obj.stringOrNull("rootAlgorithm").orEmpty()

        val hashAlg = obj.stringOrNull("hash_algorithm")
            ?: obj.stringOrNull("hashAlgorithm")
            ?: obj.stringOrNull("digest_algorithm")
            ?: obj.stringOrNull("digestAlgorithm")
            ?: "SHA-256"

        val rootDigest = obj.stringOrNull("root_digest")
            ?: obj.stringOrNull("rootDigest").orEmpty()

        val sigObj = obj.objOrNull("signature")
        val sigAlg = obj.stringOrNull("signature_algorithm")
            ?: obj.stringOrNull("signatureAlgorithm")
            ?: sigObj?.stringOrNull("signature_algorithm")
            ?: sigObj?.stringOrNull("signatureAlgorithm")
            ?: sigObj?.stringOrNull("algorithm")
            ?: obj.stringOrNull("algorithm").orEmpty()

        val sigB64 = obj.stringOrNull("signature_base64")
            ?: obj.stringOrNull("signatureBase64")
            ?: sigObj?.stringOrNull("signature_base64")
            ?: sigObj?.stringOrNull("signatureBase64").orEmpty()

        val signerKeyId = obj.stringOrNull("signer_key_id")
            ?: obj.stringOrNull("signerKeyId")
            ?: sigObj?.stringOrNull("signer_key_id")
            ?: sigObj?.stringOrNull("signerKeyId")

        val signerFingerprint = obj.stringOrNull("signer_fingerprint_sha256")
            ?: obj.stringOrNull("signerFingerprintSha256")
            ?: sigObj?.stringOrNull("signer_fingerprint_sha256")
            ?: sigObj?.stringOrNull("signerFingerprintSha256")

        val signerPubKey = obj.stringOrNull("signer_public_key_spki_base64")
            ?: obj.stringOrNull("signerPublicKeySpkiBase64")
            ?: sigObj?.stringOrNull("signer_public_key_spki_base64")
            ?: sigObj?.stringOrNull("signerPublicKeySpkiBase64")

        if (rootDigest.isBlank()) errors.add("integrity.json sem root_digest.")
        if (sigAlg.isNotBlank()) {
            val normSigAlg = sigAlg.replace("-", "").replace("_", "").uppercase()
            val isSupported = normSigAlg == "ECDSAP256SHA256" || normSigAlg == "SHA256WITHECDSA" || normSigAlg == "ECDSAP256"
            if (!isSupported) {
                errors.add("Algoritmo de assinatura não suportado: '$sigAlg' (esperado ECDSA P-256).")
            }
        }

        val fileDigests = linkedMapOf<String, String>()
        obj.objOrNull("files")?.entries?.forEach { (path, value) ->
            val hash = (value as? AdxJsonValue.Str)?.value
            if (hash.isNullOrBlank()) {
                errors.add("Hash ausente em integrity.json para '$path'.")
            } else {
                fileDigests[path] = hash.lowercase()
            }
        }

        return AdxIntegrityV1(
            framing = framing,
            hashAlgorithm = hashAlg,
            rootDigest = rootDigest.lowercase(),
            fileDigests = fileDigests,
            signatureAlgorithm = sigAlg.ifBlank { AdxCryptoSecurity.SIGNATURE_ALGORITHM_LABEL },
            signatureBase64 = sigB64,
            signerKeyId = signerKeyId,
            signerFingerprintSha256 = signerFingerprint,
            signerPublicKeySpkiBase64 = signerPubKey
        )
    }

    internal fun parseEntityFile(
        entityType: String,
        bytes: ByteArray,
        target: MutableList<AdxEntityRecordV1>,
        errors: MutableList<String>
    ) {
        val root = AdxCanonicalJson.parse(String(bytes, StandardCharsets.UTF_8))
        val recordsArray = when (root) {
            is AdxJsonValue.Arr -> root.items
            is AdxJsonValue.Obj -> root.arrOrNull("records")?.items
                ?: root.arrOrNull("items")?.items
                ?: emptyList()
            else -> {
                errors.add("Estrutura JSON inválida em entities/$entityType.json.")
                emptyList()
            }
        }

        recordsArray.forEachIndexed { idx, elem ->
            val recObj = elem as? AdxJsonValue.Obj
            if (recObj == null) {
                errors.add("Registro #$idx em entities/$entityType.json não é um objeto JSON.")
                return@forEachIndexed
            }
            val syncUuid = recObj.stringOrNull("syncUuid") ?: recObj.stringOrNull("sync_uuid")
            if (!AdxCanonicalJson.isValidSyncUuid(syncUuid)) {
                errors.add("Registro #$idx em '$entityType' possui syncUuid inválido: '$syncUuid' (obrigatório RFC 4122 minúsculo).")
                return@forEachIndexed
            }
            val changeId = recObj.stringOrNull("changeId") ?: recObj.stringOrNull("change_id")
            val seq = recObj.longOrNull("changeSequence")
                ?: recObj.longOrNull("change_sequence")
                ?: (target.size + 1L)
            val version = recObj.longOrNull("recordVersion")
                ?: recObj.longOrNull("record_version")
                ?: 1L
            val payloadObj = recObj.objOrNull("data") ?: recObj
            val digest = recObj.stringOrNull("contentDigest")
                ?: recObj.stringOrNull("content_digest")
                ?: AdxCryptoSecurity.computeCanonicalDigest(payloadObj)

            target.add(
                AdxEntityRecordV1(
                    entityType = entityType,
                    syncUuid = syncUuid!!,
                    changeId = changeId,
                    changeSequence = seq,
                    recordVersion = version,
                    contentDigest = digest.lowercase(),
                    payload = payloadObj
                )
            )
        }
    }

    internal fun parseLinks(bytes: ByteArray, errors: MutableList<String>): List<AdxLinkV1> {
        val root = AdxCanonicalJson.parse(String(bytes, StandardCharsets.UTF_8))
        val arr = when (root) {
            is AdxJsonValue.Arr -> root.items
            is AdxJsonValue.Obj -> root.arrOrNull("links")?.items ?: emptyList()
            else -> emptyList()
        }
        val result = mutableListOf<AdxLinkV1>()
        val seenLinkKeys = hashSetOf<String>()

        arr.forEachIndexed { idx, elem ->
            val obj = elem as? AdxJsonValue.Obj ?: return@forEachIndexed
            val linkUuid = obj.stringOrNull("linkUuid") ?: obj.stringOrNull("link_uuid")
            val srcType = obj.stringOrNull("sourceEntityType")
                ?: obj.stringOrNull("source_entity_type")
                ?: obj.stringOrNull("fromEntityType")
                ?: obj.stringOrNull("from_entity_type").orEmpty()

            val srcUuid = obj.stringOrNull("sourceSyncUuid")
                ?: obj.stringOrNull("source_sync_uuid")
                ?: obj.stringOrNull("fromSyncUuid")
                ?: obj.stringOrNull("from_sync_uuid")

            val tgtType = obj.stringOrNull("targetEntityType")
                ?: obj.stringOrNull("target_entity_type")
                ?: obj.stringOrNull("toEntityType")
                ?: obj.stringOrNull("to_entity_type").orEmpty()

            val tgtUuid = obj.stringOrNull("targetSyncUuid")
                ?: obj.stringOrNull("target_sync_uuid")
                ?: obj.stringOrNull("toSyncUuid")
                ?: obj.stringOrNull("to_sync_uuid")

            val relType = obj.stringOrNull("relationType")
                ?: obj.stringOrNull("relation_type")
                ?: obj.stringOrNull("relation").orEmpty()

            if (!AdxCanonicalJson.isValidSyncUuid(srcUuid) || !AdxCanonicalJson.isValidSyncUuid(tgtUuid)) {
                errors.add("Relacionamento #$idx em links.json contém referência UUID inválida ('$srcUuid' -> '$tgtUuid').")
                return@forEachIndexed
            }
            if (linkUuid != null && !AdxCanonicalJson.isValidSyncUuid(linkUuid)) {
                errors.add("linkUuid inválido em links.json #$idx: '$linkUuid'.")
                return@forEachIndexed
            }
            if (srcType.isBlank() || tgtType.isBlank()) {
                errors.add("Relacionamento #$idx em links.json possui tipo de entidade inválido ('$srcType' -> '$tgtType').")
                return@forEachIndexed
            }
            if (relType.isBlank()) {
                errors.add("Relacionamento #$idx em links.json sem tipo de relacionamento.")
                return@forEachIndexed
            }

            // Deduplication guard to ensure identical links are not duplicated
            val dedupeKey = "$srcType:$srcUuid:${relType.uppercase()}:$tgtType:$tgtUuid"
            if (!seenLinkKeys.add(dedupeKey)) {
                return@forEachIndexed
            }

            result.add(
                AdxLinkV1(
                    linkUuid = linkUuid ?: srcUuid!!,
                    sourceEntityType = srcType,
                    sourceSyncUuid = srcUuid!!,
                    targetEntityType = tgtType,
                    targetSyncUuid = tgtUuid!!,
                    relationType = relType.uppercase()
                )
            )
        }
        return result
    }

    internal fun parseTombstones(bytes: ByteArray, errors: MutableList<String>): List<AdxTombstoneV1> {
        val root = AdxCanonicalJson.parse(String(bytes, StandardCharsets.UTF_8))
        val arr = when (root) {
            is AdxJsonValue.Arr -> root.items
            is AdxJsonValue.Obj -> root.arrOrNull("tombstones")?.items ?: emptyList()
            else -> emptyList()
        }
        val result = mutableListOf<AdxTombstoneV1>()
        arr.forEachIndexed { idx, elem ->
            val obj = elem as? AdxJsonValue.Obj ?: return@forEachIndexed
            // AUTOVEX 2.0 exports the deleted record identifier as entitySyncUuid.
            // Accept both ADX receiver naming conventions without weakening UUID validation.
            val syncUuid = obj.stringOrNull("syncUuid")
                ?: obj.stringOrNull("sync_uuid")
                ?: obj.stringOrNull("entitySyncUuid")
                ?: obj.stringOrNull("entity_sync_uuid")
            val entityType = obj.stringOrNull("entityType") ?: obj.stringOrNull("entity_type").orEmpty()
            if (!AdxCanonicalJson.isValidSyncUuid(syncUuid)) {
                errors.add("Tombstone #$idx com syncUuid inválido: '$syncUuid'.")
                return@forEachIndexed
            }
            if (entityType !in AdxProtocolConstants.FINANCIAL_CORE_ENTITIES) {
                errors.add("Tombstone #$idx referencia entidade não suportada: '$entityType'.")
                return@forEachIndexed
            }
            val cascades = linkedSetOf<String>()
            (obj.arrOrNull("authorizedCascadeUuids") ?: obj.arrOrNull("authorized_cascade_uuids"))?.items?.forEach { c ->
                val cu = (c as? AdxJsonValue.Str)?.value
                if (AdxCanonicalJson.isValidSyncUuid(cu)) cascades.add(cu!!)
            }
            result.add(
                AdxTombstoneV1(
                    syncUuid = syncUuid!!,
                    entityType = entityType,
                    changeId = obj.stringOrNull("changeId") ?: obj.stringOrNull("change_id"),
                    changeSequence = obj.longOrNull("changeSequence") ?: obj.longOrNull("change_sequence") ?: (10_000L + idx),
                    deletedAtMillis = obj.longOrNull("deletedAtMillis")
                        ?: obj.longOrNull("deleted_at_millis")
                        ?: obj.longOrNull("deletedAt")
                        ?: obj.longOrNull("deleted_at")
                        ?: 0L,
                    reason = obj.stringOrNull("reason").orEmpty(),
                    authorizedCascadeUuids = cascades
                )
            )
        }
        return result
    }

    internal fun parseAttachments(
        indexBytes: ByteArray,
        allEntries: Map<String, ByteArray>,
        blobCollector: MutableMap<String, ByteArray>,
        errors: MutableList<String>
    ): List<AdxAttachmentMetaV1> {
        val root = AdxCanonicalJson.parse(String(indexBytes, StandardCharsets.UTF_8))
        val arr = when (root) {
            is AdxJsonValue.Arr -> root.items
            is AdxJsonValue.Obj -> root.arrOrNull("attachments")?.items ?: emptyList()
            else -> emptyList()
        }
        val result = mutableListOf<AdxAttachmentMetaV1>()
        arr.forEachIndexed { idx, elem ->
            val obj = elem as? AdxJsonValue.Obj ?: return@forEachIndexed
            val attId = obj.stringOrNull("attachmentId") ?: obj.stringOrNull("attachment_id")
            val relatedUuid = obj.stringOrNull("relatedSyncUuid") ?: obj.stringOrNull("related_sync_uuid")
            val originalName = obj.stringOrNull("originalName") ?: obj.stringOrNull("original_name").orEmpty()
            val mimeType = obj.stringOrNull("mimeType") ?: obj.stringOrNull("mime_type").orEmpty()
            val sizeBytes = obj.longOrNull("sizeBytes") ?: obj.longOrNull("size_bytes") ?: -1L
            val sha256 = (obj.stringOrNull("sha256") ?: "").lowercase()
            val blobPath = obj.stringOrNull("blobPath") ?: obj.stringOrNull("blob_path").orEmpty()

            if (!AdxCanonicalJson.isValidSyncUuid(attId) || !AdxCanonicalJson.isValidSyncUuid(relatedUuid)) {
                errors.add("Anexo #$idx possui UUID inválido (attachmentId='$attId', relatedSyncUuid='$relatedUuid').")
                return@forEachIndexed
            }
            if (mimeType.lowercase() !in AdxProtocolConstants.ALLOWED_ATTACHMENT_MIME_TYPES) {
                errors.add("Anexo '$originalName' com MIME type não autorizado: '$mimeType'.")
                return@forEachIndexed
            }
            if (!blobPath.startsWith("attachments/blobs/") || validateZipEntryPath(blobPath) != null) {
                errors.add("Anexo '$originalName' com caminho de blob inválido: '$blobPath'.")
                return@forEachIndexed
            }
            val blob = allEntries[blobPath]
            if (blob == null) {
                errors.add("Blob de anexo ausente no pacote: '$blobPath'.")
                return@forEachIndexed
            }
            if (sizeBytes >= 0L && blob.size.toLong() != sizeBytes) {
                errors.add("Tamanho real do anexo '$originalName' diverge do declarado em attachments/index.json.")
                return@forEachIndexed
            }
            val actualSha = AdxCryptoSecurity.sha256Hex(blob)
            if (sha256.isBlank() || actualSha != sha256) {
                errors.add("SHA-256 do anexo '$originalName' inválido.")
                return@forEachIndexed
            }
            blobCollector[attId!!] = blob
            result.add(
                AdxAttachmentMetaV1(
                    attachmentId = attId,
                    relatedSyncUuid = relatedUuid!!,
                    originalName = originalName.ifBlank { "$attId.bin" },
                    mimeType = mimeType.lowercase(),
                    sizeBytes = blob.size.toLong(),
                    sha256 = actualSha,
                    blobPath = blobPath
                )
            )
        }
        return result
    }
}
