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
        if (!computedRoot.equals(integrity.rootDigest, ignoreCase = true)) {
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

    private fun verifyAuthenticity(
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

    private fun parseManifest(bytes: ByteArray, errors: MutableList<String>): AdxManifestV1 {
        val obj = AdxCanonicalJson.parseObject(String(bytes, StandardCharsets.UTF_8))
        val version = obj.stringOrNull("protocol_version") ?: obj.stringOrNull("adx_version").orEmpty()
        val packageId = obj.stringOrNull("package_id").orEmpty()
        val sourceApp = obj.stringOrNull("source_app").orEmpty()
        val destinationApp = obj.stringOrNull("destination_app").orEmpty()
        val profile = obj.stringOrNull("profile").orEmpty()
        val syncTypeRaw = obj.stringOrNull("sync_type").orEmpty()
        val exportedAt = obj.longOrNull("exported_at_millis") ?: 0L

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
        obj.arrOrNull("active_uuids")?.items?.forEach { elem ->
            val uuid = (elem as? AdxJsonValue.Str)?.value
            if (!AdxCanonicalJson.isValidSyncUuid(uuid)) {
                errors.add("UUID inválido em active_uuids: '$uuid' (esperado RFC 4122 minúsculo).")
            } else {
                activeUuids.add(uuid!!)
            }
        }

        val counts = linkedMapOf<String, Int>()
        obj.objOrNull("entity_counts")?.entries?.forEach { (k, v) ->
            if (v is AdxJsonValue.Num) {
                counts[k] = v.raw.toIntOrNull() ?: 0
            }
        }

        return AdxManifestV1(
            protocolVersion = version,
            packageId = packageId,
            sourceApp = sourceApp,
            destinationApp = destinationApp,
            profile = profile,
            syncType = syncType,
            exportedAtMillis = exportedAt,
            sourceCursorStart = obj.stringOrNull("source_cursor_start"),
            sourceCursorEnd = obj.stringOrNull("source_cursor_end"),
            activeUuids = activeUuids,
            entityCounts = counts,
            senderKeyId = obj.stringOrNull("sender_key_id")
        )
    }

    private fun parseIntegrity(bytes: ByteArray, errors: MutableList<String>): AdxIntegrityV1 {
        val obj = AdxCanonicalJson.parseObject(String(bytes, StandardCharsets.UTF_8))
        val framing = obj.stringOrNull("framing").orEmpty()
        val hashAlg = obj.stringOrNull("hash_algorithm") ?: "SHA-256"
        val rootDigest = obj.stringOrNull("root_digest").orEmpty()
        val sigAlg = obj.stringOrNull("signature_algorithm").orEmpty()
        val sigB64 = obj.stringOrNull("signature_base64").orEmpty()
        val signerKeyId = obj.stringOrNull("signer_key_id")

        if (rootDigest.isBlank()) errors.add("integrity.json sem root_digest.")
        if (sigAlg.isNotBlank() && sigAlg != AdxCryptoSecurity.SIGNATURE_ALGORITHM_LABEL && sigAlg != AdxCryptoSecurity.SIGNATURE_ALGORITHM) {
            errors.add("Algoritmo de assinatura não suportado: '$sigAlg' (esperado ECDSA P-256).")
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
            signerKeyId = signerKeyId
        )
    }

    private fun parseEntityFile(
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

    private fun parseLinks(bytes: ByteArray, errors: MutableList<String>): List<AdxLinkV1> {
        val root = AdxCanonicalJson.parse(String(bytes, StandardCharsets.UTF_8))
        val arr = when (root) {
            is AdxJsonValue.Arr -> root.items
            is AdxJsonValue.Obj -> root.arrOrNull("links")?.items ?: emptyList()
            else -> emptyList()
        }
        val result = mutableListOf<AdxLinkV1>()
        arr.forEachIndexed { idx, elem ->
            val obj = elem as? AdxJsonValue.Obj ?: return@forEachIndexed
            val linkUuid = obj.stringOrNull("linkUuid") ?: obj.stringOrNull("link_uuid")
            val srcType = obj.stringOrNull("sourceEntityType") ?: obj.stringOrNull("source_entity_type").orEmpty()
            val srcUuid = obj.stringOrNull("sourceSyncUuid") ?: obj.stringOrNull("source_sync_uuid")
            val tgtType = obj.stringOrNull("targetEntityType") ?: obj.stringOrNull("target_entity_type").orEmpty()
            val tgtUuid = obj.stringOrNull("targetSyncUuid") ?: obj.stringOrNull("target_sync_uuid")
            val relType = obj.stringOrNull("relationType") ?: obj.stringOrNull("relation_type").orEmpty()

            if (!AdxCanonicalJson.isValidSyncUuid(srcUuid) || !AdxCanonicalJson.isValidSyncUuid(tgtUuid)) {
                errors.add("Relacionamento #$idx em links.json contém referência UUID inválida ('$srcUuid' -> '$tgtUuid').")
                return@forEachIndexed
            }
            if (linkUuid != null && !AdxCanonicalJson.isValidSyncUuid(linkUuid)) {
                errors.add("linkUuid inválido em links.json #$idx: '$linkUuid'.")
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

    private fun parseTombstones(bytes: ByteArray, errors: MutableList<String>): List<AdxTombstoneV1> {
        val root = AdxCanonicalJson.parse(String(bytes, StandardCharsets.UTF_8))
        val arr = when (root) {
            is AdxJsonValue.Arr -> root.items
            is AdxJsonValue.Obj -> root.arrOrNull("tombstones")?.items ?: emptyList()
            else -> emptyList()
        }
        val result = mutableListOf<AdxTombstoneV1>()
        arr.forEachIndexed { idx, elem ->
            val obj = elem as? AdxJsonValue.Obj ?: return@forEachIndexed
            val syncUuid = obj.stringOrNull("syncUuid") ?: obj.stringOrNull("sync_uuid")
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
                    deletedAtMillis = obj.longOrNull("deletedAtMillis") ?: obj.longOrNull("deleted_at_millis") ?: 0L,
                    reason = obj.stringOrNull("reason").orEmpty(),
                    authorizedCascadeUuids = cascades
                )
            )
        }
        return result
    }

    private fun parseAttachments(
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
