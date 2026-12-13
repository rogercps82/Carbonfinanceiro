package com.example.domain.backup

import com.example.data.local.AccountEntity
import com.example.data.local.AdxAttachmentEntity
import com.example.data.local.AdxConflictEntity
import com.example.data.local.AdxEntityMappingEntity
import com.example.data.local.AdxImportLogEntity
import com.example.data.local.AdxPackageHistoryEntity
import com.example.data.local.AdxReceiptHistoryEntity
import com.example.data.local.AuditLogEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.FinancialPeriodEntity
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.model.AccountType
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.PeriodStatus
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.SyncState
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.integration.adx.AdxCanonicalJson
import com.example.integration.adx.AdxCryptoSecurity
import com.example.integration.adx.AdxJsonValue
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Pure-Kotlin deterministic encoder, decoder, and full structural/cryptographic/referential
 * validator for proprietary ".vexfin" backup archives (VEXFIN_BACKUP format v1, Room schema v3).
 *
 * Completely independent from ADX 1.0 protocol flows and zero external Gradle dependencies.
 */
object VexFinBackupCodec {

    private val SAFE_ENTRY_PATH_REGEX = Regex("^[a-zA-Z0-9._/-]+$")
    private val SAFE_ATTACHMENT_ID_REGEX = Regex("^[a-zA-Z0-9._-]+$")
    private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val PERIOD_KEY_REGEX = Regex("^\\d{4}-(0[1-9]|1[0-2])$")
    private val PRIVATE_KEY_MARKERS = listOf(
        "PRIVATE KEY",
        "BEGIN EC PRIVATE",
        "BEGIN RSA PRIVATE",
        "BEGIN OPENSSH PRIVATE"
    )

    /**
     * Computes deterministic framed root hash ("VEXFIN_BACKUP_ROOT_V1") over sorted entry hashes.
     */
    fun computeRootSha256(entryHashes: Map<String, String>): String {
        val sorted = entryHashes.entries.sortedBy { it.key }
        val canonical = buildString {
            append(VexFinBackupContract.ROOT_HASH_FRAMING)
            sorted.forEach { (path, hash) ->
                append('\n')
                append(path)
                append(':')
                append(hash.lowercase())
            }
        }
        return AdxCryptoSecurity.sha256Hex(canonical)
    }

    /**
     * Encodes a validated [VexFinBackupPayload] + optional attachment binaries into a deterministic
     * UTF-8 ZIP ".vexfin" byte array with per-entry SHA-256 and framed root digest.
     */
    fun encode(
        payload: VexFinBackupPayload,
        appVersion: String,
        createdAtMillis: Long = System.currentTimeMillis(),
        attachmentBinaries: Map<String, ByteArray> = emptyMap(),
        schemaVersion: Int = VexFinBackupContract.SUPPORTED_SCHEMA_VERSION
    ): VexFinBackupEncodeResult {
        val validationErrors = validatePayloadConsistency(
            payload = payload,
            attachmentBinaries = attachmentBinaries
        )
        if (validationErrors.isNotEmpty()) {
            return VexFinBackupEncodeResult.Failure(validationErrors)
        }
        if (appVersion.isBlank()) {
            return VexFinBackupEncodeResult.Failure(listOf("Versão do aplicativo obrigatória no manifesto."))
        }

        val sortedPayload = canonicalizePayloadOrdering(payload)

        val attachmentManifestEntries = sortedPayload.adxAttachments.map { att ->
            val archivePath = "${VexFinBackupContract.ATTACHMENTS_DIR_PREFIX}${att.attachmentId}"
            val rawBytes = attachmentBinaries[att.attachmentId]
                ?: return VexFinBackupEncodeResult.Failure(
                    listOf("Binário ausente para o anexo '${att.attachmentId}'.")
                )
            VexFinBackupAttachmentManifestEntry(
                attachmentId = att.attachmentId,
                archivePath = archivePath,
                originalName = att.originalName,
                mimeType = att.mimeType,
                sizeBytes = rawBytes.size.toLong(),
                sha256 = att.sha256.lowercase()
            )
        }

        val manifest = VexFinBackupManifest(
            format = VexFinBackupContract.FORMAT_IDENTIFIER,
            formatVersion = VexFinBackupContract.FORMAT_VERSION,
            schemaVersion = schemaVersion,
            createdAtMillis = createdAtMillis,
            appVersion = appVersion.trim(),
            recordCounts = sortedPayload.computeTableCounts(),
            attachments = attachmentManifestEntries
        )

        val manifestBytes = AdxCanonicalJson.canonicalize(manifestToJson(manifest))
            .toByteArray(StandardCharsets.UTF_8)
        val dataBytes = AdxCanonicalJson.canonicalize(payloadToJson(sortedPayload))
            .toByteArray(StandardCharsets.UTF_8)

        val orderedArchiveEntries = linkedMapOf<String, ByteArray>()
        orderedArchiveEntries[VexFinBackupContract.ENTRY_MANIFEST] = manifestBytes
        orderedArchiveEntries[VexFinBackupContract.ENTRY_DATA] = dataBytes
        attachmentManifestEntries.forEach { entry ->
            orderedArchiveEntries[entry.archivePath] = attachmentBinaries.getValue(entry.attachmentId)
        }

        val entryHashes = linkedMapOf<String, String>()
        orderedArchiveEntries.entries.sortedBy { it.key }.forEach { (path, bytes) ->
            entryHashes[path] = AdxCryptoSecurity.sha256Hex(bytes)
        }

        val rootSha256 = computeRootSha256(entryHashes)
        val integrity = VexFinBackupIntegrity(
            algorithm = VexFinBackupContract.HASH_ALGORITHM,
            framing = VexFinBackupContract.ROOT_HASH_FRAMING,
            entryHashes = entryHashes,
            rootSha256 = rootSha256
        )
        val integrityBytes = AdxCanonicalJson.canonicalize(integrityToJson(integrity))
            .toByteArray(StandardCharsets.UTF_8)

        val finalEntries = linkedMapOf<String, ByteArray>()
        finalEntries[VexFinBackupContract.ENTRY_MANIFEST] = manifestBytes
        finalEntries[VexFinBackupContract.ENTRY_DATA] = dataBytes
        finalEntries[VexFinBackupContract.ENTRY_INTEGRITY] = integrityBytes
        attachmentManifestEntries.forEach { entry ->
            finalEntries[entry.archivePath] = attachmentBinaries.getValue(entry.attachmentId)
        }

        val zipBytes = writeDeterministicZip(finalEntries, createdAtMillis)
        val archiveSha256 = AdxCryptoSecurity.sha256Hex(zipBytes)

        return VexFinBackupEncodeResult.Success(
            bytes = zipBytes,
            manifest = manifest,
            integrity = integrity,
            archiveSha256 = archiveSha256
        )
    }

    /**
     * Convenience overload to decode and validate directly from raw ".vexfin" bytes.
     */
    fun decodeAndValidate(archiveBytes: ByteArray): VexFinBackupValidationResult {
        if (archiveBytes.isEmpty()) {
            return VexFinBackupValidationResult.Invalid(listOf("Arquivo '.vexfin' vazio."))
        }
        val archiveSha256 = AdxCryptoSecurity.sha256Hex(archiveBytes)
        return decodeAndValidateStream(
            inputStream = ByteArrayInputStream(archiveBytes),
            precomputedArchiveSha256 = archiveSha256
        )
    }

    /**
     * Reads, unpacks with full ZIP hardening, verifies SHA-256 & root digest, parses JSON strictly,
     * and validates schema compatibility, uniqueness, installments, attachments, and logical FKs.
     */
    fun decodeAndValidateStream(
        inputStream: InputStream,
        precomputedArchiveSha256: String? = null
    ): VexFinBackupValidationResult {
        val rawBytes: ByteArray
        val archiveSha256: String
        if (precomputedArchiveSha256 != null) {
            rawBytes = try {
                readBoundedRawStream(inputStream)
            } catch (e: IllegalArgumentException) {
                return VexFinBackupValidationResult.Invalid(listOf(e.message ?: "Arquivo excede o limite de segurança."))
            } catch (e: Exception) {
                return VexFinBackupValidationResult.Invalid(listOf("Falha ao ler arquivo '.vexfin': ${e.message ?: "erro de I/O"}."))
            }
            archiveSha256 = precomputedArchiveSha256
        } else {
            rawBytes = try {
                readBoundedRawStream(inputStream)
            } catch (e: IllegalArgumentException) {
                return VexFinBackupValidationResult.Invalid(listOf(e.message ?: "Arquivo excede o limite de segurança."))
            } catch (e: Exception) {
                return VexFinBackupValidationResult.Invalid(listOf("Falha ao ler arquivo '.vexfin': ${e.message ?: "erro de I/O"}."))
            }
            archiveSha256 = AdxCryptoSecurity.sha256Hex(rawBytes)
        }

        if (rawBytes.isEmpty()) {
            return VexFinBackupValidationResult.Invalid(listOf("Arquivo '.vexfin' vazio."))
        }

        // 1. Hardened ZIP extraction
        val extracted = linkedMapOf<String, ByteArray>()
        var totalBytes = 0L
        var entryCount = 0

        try {
            ZipInputStream(ByteArrayInputStream(rawBytes), StandardCharsets.UTF_8).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val name = entry.name ?: return VexFinBackupValidationResult.Invalid(
                        listOf("Entrada ZIP com nome nulo.")
                    )

                    val pathError = validateZipEntryPath(name)
                    if (pathError != null) {
                        return VexFinBackupValidationResult.Invalid(listOf(pathError))
                    }

                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }

                    entryCount++
                    if (entryCount > VexFinBackupContract.MAX_ENTRY_COUNT) {
                        return VexFinBackupValidationResult.Invalid(
                            listOf("Limite máximo de entradas no backup excedido (máx. ${VexFinBackupContract.MAX_ENTRY_COUNT}).")
                        )
                    }

                    if (extracted.containsKey(name)) {
                        return VexFinBackupValidationResult.Invalid(
                            listOf("Entrada ZIP duplicada detectada no backup: '$name'.")
                        )
                    }

                    val baos = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var entryBytes = 0L
                    while (true) {
                        val n = zis.read(buf)
                        if (n <= 0) break
                        entryBytes += n
                        totalBytes += n
                        if (entryBytes > VexFinBackupContract.MAX_SINGLE_ENTRY_BYTES) {
                            return VexFinBackupValidationResult.Invalid(
                                listOf("Entrada '$name' excede o limite máximo de ${VexFinBackupContract.MAX_SINGLE_ENTRY_BYTES / (1024 * 1024)} MB (proteção ZIP bomb).")
                            )
                        }
                        if (totalBytes > VexFinBackupContract.MAX_TOTAL_UNCOMPRESSED_BYTES) {
                            return VexFinBackupValidationResult.Invalid(
                                listOf("Tamanho total descompactado excede ${VexFinBackupContract.MAX_TOTAL_UNCOMPRESSED_BYTES / (1024 * 1024)} MB (proteção ZIP bomb).")
                            )
                        }
                        baos.write(buf, 0, n)
                    }

                    val compressedSize = entry.compressedSize
                    if (compressedSize > 0L && entryBytes > VexFinBackupContract.COMPRESSION_RATIO_CHECK_THRESHOLD_BYTES) {
                        val ratio = entryBytes.toDouble() / compressedSize.toDouble()
                        if (ratio > VexFinBackupContract.MAX_COMPRESSION_RATIO) {
                            return VexFinBackupValidationResult.Invalid(
                                listOf("Taxa de compressão anômala em '$name' (${"%.1f".format(ratio)}x — proteção ZIP bomb).")
                            )
                        }
                    }

                    extracted[name] = baos.toByteArray()
                    zis.closeEntry()
                }
            }
        } catch (e: Exception) {
            return VexFinBackupValidationResult.Invalid(
                listOf("Arquivo '.vexfin' inválido ou corrompido: ${e.message ?: "falha na leitura ZIP"}.")
            )
        }

        if (extracted.isEmpty()) {
            return VexFinBackupValidationResult.Invalid(
                listOf("Arquivo '.vexfin' vazio ou não é um pacote ZIP válido.")
            )
        }

        // 2. Mandatory entries presence
        val missingMandatory = listOf(
            VexFinBackupContract.ENTRY_MANIFEST,
            VexFinBackupContract.ENTRY_DATA,
            VexFinBackupContract.ENTRY_INTEGRITY
        ).filter { it !in extracted }
        if (missingMandatory.isNotEmpty()) {
            return VexFinBackupValidationResult.Invalid(
                listOf("Entradas obrigatórias ausentes no backup: ${missingMandatory.joinToString(", ")}.")
            )
        }

        // 3. Parse and verify integrity.json BEFORE accepting payload
        val integrityObj = try {
            AdxCanonicalJson.parseObject(String(extracted.getValue(VexFinBackupContract.ENTRY_INTEGRITY), StandardCharsets.UTF_8))
        } catch (e: Exception) {
            return VexFinBackupValidationResult.Invalid(
                listOf("integrity.json corrompido: ${e.message ?: "JSON inválido"}.")
            )
        }

        val integrityErrors = mutableListOf<String>()
        val integrity = parseIntegrity(integrityObj, integrityErrors)
        if (integrityErrors.isNotEmpty() || integrity == null) {
            return VexFinBackupValidationResult.Invalid(integrityErrors)
        }

        // Verify 1:1 exact match between archive entries (except integrity.json) and integrity.entryHashes
        val hashableArchivePaths = extracted.keys.filter { it != VexFinBackupContract.ENTRY_INTEGRITY }.toSet()
        val declaredPaths = integrity.entryHashes.keys
        val undeclaredInIntegrity = hashableArchivePaths - declaredPaths
        if (undeclaredInIntegrity.isNotEmpty()) {
            return VexFinBackupValidationResult.Invalid(
                listOf("Entradas não declaradas em integrity.json: ${undeclaredInIntegrity.sorted().joinToString(", ")}.")
            )
        }
        val missingFromArchive = declaredPaths - hashableArchivePaths
        if (missingFromArchive.isNotEmpty()) {
            return VexFinBackupValidationResult.Invalid(
                listOf("Entradas declaradas em integrity.json mas ausentes no ZIP: ${missingFromArchive.sorted().joinToString(", ")}.")
            )
        }

        // Verify individual SHA-256 of every entry
        val computedHashes = linkedMapOf<String, String>()
        for (path in declaredPaths.sorted()) {
            val expectedHash = integrity.entryHashes.getValue(path).lowercase()
            val actualHash = AdxCryptoSecurity.sha256Hex(extracted.getValue(path)).lowercase()
            computedHashes[path] = actualHash
            if (actualHash != expectedHash) {
                return VexFinBackupValidationResult.Invalid(
                    listOf("Falha de integridade SHA-256 na entrada '$path' (arquivo adulterado ou corrompido).")
                )
            }
        }

        // Verify deterministic root hash
        val computedRoot = computeRootSha256(computedHashes)
        if (!computedRoot.equals(integrity.rootSha256, ignoreCase = true)) {
            return VexFinBackupValidationResult.Invalid(
                listOf("Falha de integridade no rootSha256 de integrity.json (arquivo adulterado).")
            )
        }

        // 4. Parse and validate manifest.json
        val manifestObj = try {
            AdxCanonicalJson.parseObject(String(extracted.getValue(VexFinBackupContract.ENTRY_MANIFEST), StandardCharsets.UTF_8))
        } catch (e: Exception) {
            return VexFinBackupValidationResult.Invalid(
                listOf("manifest.json corrompido: ${e.message ?: "JSON inválido"}.")
            )
        }

        val manifestErrors = mutableListOf<String>()
        val manifest = parseManifest(manifestObj, manifestErrors)
        if (manifestErrors.isNotEmpty() || manifest == null) {
            return VexFinBackupValidationResult.Invalid(manifestErrors)
        }

        // Verify allowed paths in archive match manifest attachments exactly
        val expectedAttachmentPaths = manifest.attachments.map { it.archivePath }.toSet()
        val actualNonCorePaths = hashableArchivePaths - setOf(
            VexFinBackupContract.ENTRY_MANIFEST,
            VexFinBackupContract.ENTRY_DATA
        )
        if (actualNonCorePaths != expectedAttachmentPaths) {
            val extra = actualNonCorePaths - expectedAttachmentPaths
            val missing = expectedAttachmentPaths - actualNonCorePaths
            val errs = mutableListOf<String>()
            if (extra.isNotEmpty()) {
                errs.add("Arquivos inesperados no pacote '.vexfin': ${extra.sorted().joinToString(", ")}.")
            }
            if (missing.isNotEmpty()) {
                errs.add("Anexos declarados no manifesto mas ausentes no ZIP: ${missing.sorted().joinToString(", ")}.")
            }
            return VexFinBackupValidationResult.Invalid(errs)
        }

        // 5. Parse and strictly validate data.json
        val dataObj = try {
            AdxCanonicalJson.parseObject(String(extracted.getValue(VexFinBackupContract.ENTRY_DATA), StandardCharsets.UTF_8))
        } catch (e: Exception) {
            return VexFinBackupValidationResult.Invalid(
                listOf("data.json corrompido: ${e.message ?: "JSON inválido"}.")
            )
        }

        val dataErrors = mutableListOf<String>()
        val payload = parsePayload(dataObj, dataErrors)
        if (dataErrors.isNotEmpty() || payload == null) {
            return VexFinBackupValidationResult.Invalid(dataErrors)
        }

        // 6. Verify manifest counts match actual data.json table counts
        val actualCounts = payload.computeTableCounts()
        if (actualCounts != manifest.recordCounts) {
            return VexFinBackupValidationResult.Invalid(
                listOf("Divergência entre as contagens declaradas em manifest.json e os registros reais de data.json.")
            )
        }

        // 7. Extract and validate attachment binaries against manifest entries
        val attachmentBinaries = linkedMapOf<String, ByteArray>()
        val attachmentErrors = mutableListOf<String>()
        val seenManifestAttachmentIds = hashSetOf<String>()
        manifest.attachments.forEach { attManifest ->
            if (!seenManifestAttachmentIds.add(attManifest.attachmentId)) {
                attachmentErrors.add("attachmentId duplicado no manifesto: '${attManifest.attachmentId}'.")
                return@forEach
            }
            val bytes = extracted[attManifest.archivePath]
            if (bytes == null) {
                attachmentErrors.add("Binário do anexo '${attManifest.attachmentId}' ausente em '${attManifest.archivePath}'.")
                return@forEach
            }
            if (bytes.size.toLong() != attManifest.sizeBytes) {
                attachmentErrors.add(
                    "Tamanho do anexo '${attManifest.attachmentId}' diverge do manifesto (${bytes.size} vs ${attManifest.sizeBytes})."
                )
            }
            val actualAttSha = AdxCryptoSecurity.sha256Hex(bytes)
            if (!actualAttSha.equals(attManifest.sha256, ignoreCase = true)) {
                attachmentErrors.add("SHA-256 do anexo '${attManifest.attachmentId}' diverge do manifesto.")
            }
            attachmentBinaries[attManifest.attachmentId] = bytes
        }
        if (attachmentErrors.isNotEmpty()) {
            return VexFinBackupValidationResult.Invalid(attachmentErrors)
        }

        // 8. Validate uniqueness, installments, logical foreign keys, and attachment cross-references
        val consistencyErrors = validatePayloadConsistency(
            payload = payload,
            attachmentBinaries = attachmentBinaries
        )
        if (consistencyErrors.isNotEmpty()) {
            return VexFinBackupValidationResult.Invalid(consistencyErrors)
        }

        return VexFinBackupValidationResult.Valid(
            VexFinParsedBackup(
                manifest = manifest,
                payload = payload,
                integrity = integrity,
                attachmentBinaries = attachmentBinaries,
                archiveSha256 = archiveSha256
            )
        )
    }

    /**
     * Validates internal consistency across all 14 tables and bundled attachment binaries:
     * - Duplicate primary keys in every table
     * - Unique constraint on adx_import_logs.recordExternalId
     * - Logical foreign keys between accounts, categories, transactions, vehicles, vehicle_events,
     *   reimbursements, and ADX metadata tables
     * - Installment integrity (indices, totals, groupId consistency)
     * - Attachment presence, size, and SHA-256 match
     * - Prohibition of private key material in public ADX pairing metadata
     */
    fun validatePayloadConsistency(
        payload: VexFinBackupPayload,
        attachmentBinaries: Map<String, ByteArray> = emptyMap()
    ): List<String> {
        val errors = mutableListOf<String>()

        // 1. Primary key uniqueness + required fields
        val accountIds = checkUniqueIds(payload.accounts.map { it.id }, "accounts", errors)
        payload.accounts.forEach { acc ->
            if (acc.name.isBlank()) errors.add("Conta '${acc.id}' sem nome obrigatório.")
            if (acc.closingDay != null && acc.closingDay !in 1..31) {
                errors.add("Conta '${acc.id}' com closingDay inválido (${acc.closingDay}).")
            }
            if (acc.dueDay != null && acc.dueDay !in 1..31) {
                errors.add("Conta '${acc.id}' com dueDay inválido (${acc.dueDay}).")
            }
            if (acc.creditLimitCents < 0L) {
                errors.add("Conta '${acc.id}' com limite de crédito negativo.")
            }
        }

        val categoryIds = checkUniqueIds(payload.categories.map { it.id }, "categories", errors)
        payload.categories.forEach { cat ->
            if (cat.name.isBlank()) errors.add("Categoria '${cat.id}' sem nome obrigatório.")
        }

        val vehicleIds = checkUniqueIds(payload.vehicles.map { it.id }, "vehicles", errors)
        payload.vehicles.forEach { veh ->
            if (veh.name.isBlank()) errors.add("Veículo '${veh.id}' sem nome obrigatório.")
            if (!veh.odometerKm.isFinite() || veh.odometerKm < 0.0) {
                errors.add("Veículo '${veh.id}' com odômetro inválido.")
            }
            if (veh.reimbursementRatePerKmCents < 0L) {
                errors.add("Veículo '${veh.id}' com taxa por km negativa.")
            }
        }

        val transactionIds = checkUniqueIds(payload.transactions.map { it.id }, "transactions", errors)
        val vehicleEventIds = checkUniqueIds(payload.vehicleEvents.map { it.id }, "vehicle_events", errors)
        val reimbursementIds = checkUniqueIds(payload.reimbursements.map { it.id }, "reimbursements", errors)
        val periodKeys = checkUniqueIds(payload.financialPeriods.map { it.periodKey }, "financial_periods", errors)
        periodKeys.forEach { key ->
            if (!PERIOD_KEY_REGEX.matches(key)) {
                errors.add("Período financeiro com chave inválida: '$key' (esperado YYYY-MM).")
            }
        }
        checkUniqueIds(payload.auditLogs.map { it.id }, "audit_logs", errors)
        payload.auditLogs.forEach { log ->
            if (log.entityType.isBlank() || log.entityId.isBlank() || log.action.isBlank()) {
                errors.add("AuditLog '${log.id}' com campos obrigatórios em branco.")
            }
        }

        // adx_import_logs: PK id + UNIQUE(recordExternalId)
        checkUniqueIds(payload.adxImportLogs.map { it.id }, "adx_import_logs", errors)
        val seenExternalIds = hashSetOf<String>()
        payload.adxImportLogs.forEach { log ->
            if (log.recordExternalId.isBlank()) {
                errors.add("adx_import_logs '${log.id}' com recordExternalId em branco.")
            } else if (!seenExternalIds.add(log.recordExternalId)) {
                errors.add("Valor duplicado em adx_import_logs.recordExternalId: '${log.recordExternalId}'.")
            }
            if (log.packageId.isBlank() || log.recordType.isBlank() || log.importStatus.isBlank()) {
                errors.add("adx_import_logs '${log.id}' com campos obrigatórios em branco.")
            }
        }

        val adxPackageIds = checkUniqueIds(payload.adxPackageHistory.map { it.packageId }, "adx_package_history", errors)
        val adxSyncUuids = checkUniqueIds(payload.adxEntityMappings.map { it.syncUuid }, "adx_entity_mappings", errors)
        checkUniqueIds(payload.adxConflicts.map { it.id }, "adx_conflicts", errors)
        checkUniqueIds(payload.adxReceiptHistory.map { it.receiptId }, "adx_receipt_history", errors)
        val attachmentIds = checkUniqueIds(payload.adxAttachments.map { it.attachmentId }, "adx_attachments", errors)

        // 2. Logical referential integrity + installment validation for transactions
        val installmentGroups = linkedMapOf<String, MutableList<TransactionEntity>>()
        payload.transactions.forEach { tx ->
            if (tx.title.isBlank()) errors.add("Lançamento '${tx.id}' sem título obrigatório.")
            if (tx.plannedAmountCents < 0L) errors.add("Lançamento '${tx.id}' com plannedAmountCents negativo.")
            if (tx.effectiveAmountCents < 0L) errors.add("Lançamento '${tx.id}' com effectiveAmountCents negativo.")

            if (tx.accountId !in accountIds) {
                errors.add("Referência inválida em transactions('${tx.id}').accountId = '${tx.accountId}'.")
            }
            val destId = tx.destinationAccountId
            if (!destId.isNullOrBlank() && destId !in accountIds) {
                errors.add("Referência inválida em transactions('${tx.id}').destinationAccountId = '$destId'.")
            }
            if (tx.categoryId !in categoryIds) {
                errors.add("Referência inválida em transactions('${tx.id}').categoryId = '${tx.categoryId}'.")
            }
            val vehId = tx.vehicleId
            if (!vehId.isNullOrBlank() && vehId !in vehicleIds) {
                errors.add("Referência inválida em transactions('${tx.id}').vehicleId = '$vehId'.")
            }
            val reimbId = tx.reimbursementId
            if (!reimbId.isNullOrBlank() && reimbId !in reimbursementIds) {
                errors.add("Referência inválida em transactions('${tx.id}').reimbursementId = '$reimbId'.")
            }

            // Installment rules
            if (tx.installmentTotal < 1) {
                errors.add("Parcelamento inválido em transactions('${tx.id}'): installmentTotal=${tx.installmentTotal}.")
            } else if (tx.installmentIndex !in 1..tx.installmentTotal) {
                errors.add(
                    "Parcelamento inconsistente em transactions('${tx.id}'): installmentIndex=${tx.installmentIndex} fora de 1..${tx.installmentTotal}."
                )
            }
            if (tx.installmentTotal > 1) {
                if (tx.installmentGroupId.isNullOrBlank()) {
                    errors.add("Parcelamento inconsistente em transactions('${tx.id}'): installmentGroupId ausente para ${tx.installmentTotal} parcelas.")
                } else {
                    installmentGroups.getOrPut(tx.installmentGroupId) { mutableListOf() }.add(tx)
                }
            } else if (!tx.installmentGroupId.isNullOrBlank()) {
                errors.add("Parcelamento inconsistente em transactions('${tx.id}'): installmentGroupId preenchido com installmentTotal=1.")
            }
        }

        installmentGroups.forEach { (groupId, groupItems) ->
            val distinctTotals = groupItems.map { it.installmentTotal }.distinct()
            if (distinctTotals.size > 1) {
                errors.add("Parcelamento inconsistente no grupo '$groupId': installmentTotal divergente ($distinctTotals).")
            }
            val expectedTotal = distinctTotals.firstOrNull() ?: 1
            if (groupItems.size > expectedTotal) {
                errors.add("Parcelamento inconsistente no grupo '$groupId': ${groupItems.size} parcelas excedem installmentTotal=$expectedTotal.")
            }
            val seenIndices = hashSetOf<Int>()
            groupItems.forEach { tx ->
                if (!seenIndices.add(tx.installmentIndex)) {
                    errors.add("Parcelamento inconsistente no grupo '$groupId': parcela duplicada índice ${tx.installmentIndex}.")
                }
            }
        }

        // 3. Logical referential integrity for vehicle_events
        payload.vehicleEvents.forEach { ev ->
            if (ev.vehicleId !in vehicleIds) {
                errors.add("Referência inválida em vehicle_events('${ev.id}').vehicleId = '${ev.vehicleId}'.")
            }
            val linkedTxId = ev.linkedTransactionId
            if (!linkedTxId.isNullOrBlank() && linkedTxId !in transactionIds) {
                errors.add("Referência inválida em vehicle_events('${ev.id}').linkedTransactionId = '$linkedTxId'.")
            }
            if (!ev.distanceKm.isFinite() || ev.distanceKm < 0.0) {
                errors.add("vehicle_events('${ev.id}') com distanceKm inválido.")
            }
            if (!ev.liters.isFinite() || ev.liters < 0.0) {
                errors.add("vehicle_events('${ev.id}') com liters inválido.")
            }
            if (ev.totalAmountCents < 0L) {
                errors.add("vehicle_events('${ev.id}') com totalAmountCents negativo.")
            }
        }

        // 4. Logical referential integrity for reimbursements
        payload.reimbursements.forEach { reimb ->
            if (reimb.vehicleId !in vehicleIds) {
                errors.add("Referência inválida em reimbursements('${reimb.id}').vehicleId = '${reimb.vehicleId}'.")
            }
            if (reimb.vehicleEventId !in vehicleEventIds) {
                errors.add("Referência inválida em reimbursements('${reimb.id}').vehicleEventId = '${reimb.vehicleEventId}'.")
            }
            val linkedTxId = reimb.linkedCashFlowTransactionId
            if (!linkedTxId.isNullOrBlank() && linkedTxId !in transactionIds) {
                errors.add("Referência inválida em reimbursements('${reimb.id}').linkedCashFlowTransactionId = '$linkedTxId'.")
            }
            if (!reimb.distanceKm.isFinite() || reimb.distanceKm < 0.0) {
                errors.add("reimbursements('${reimb.id}') com distanceKm inválido.")
            }
            if (reimb.ratePerKmCents < 0L || reimb.amountDueCents < 0L ||
                reimb.amountRequestedCents < 0L || reimb.amountReceivedCents < 0L
            ) {
                errors.add("reimbursements('${reimb.id}') com valores monetários negativos.")
            }
        }

        // 5. ADX receiver metadata cross-references
        // lastPackageId is provenance metadata, not a required parent for the mapped financial
        // record. Older builds could persist a mapping before package history was committed.
        // Preserve the original value verbatim in the backup instead of fabricating history or
        // dropping the mapping; package references in conflicts/receipts remain strict below.
        payload.adxConflicts.forEach { conflict ->
            if (conflict.packageId.isBlank() || conflict.packageId !in adxPackageIds) {
                errors.add("Referência inválida em adx_conflicts('${conflict.id}').packageId = '${conflict.packageId}'.")
            }
        }
        payload.adxReceiptHistory.forEach { receipt ->
            if (receipt.packageId.isBlank() || receipt.packageId !in adxPackageIds) {
                errors.add("Referência inválida em adx_receipt_history('${receipt.receiptId}').packageId = '${receipt.packageId}'.")
            }
        }

        // 6. Attachments cross-references & binary SHA-256 verification
        payload.adxAttachments.forEach { att ->
            if (!SAFE_ATTACHMENT_ID_REGEX.matches(att.attachmentId)) {
                errors.add("attachmentId inválido em adx_attachments: '${att.attachmentId}'.")
            }
            if (att.packageId.isBlank() || att.packageId !in adxPackageIds) {
                errors.add("Referência inválida em adx_attachments('${att.attachmentId}').packageId = '${att.packageId}'.")
            }
            if (att.relatedSyncUuid.isBlank() || att.relatedSyncUuid !in adxSyncUuids) {
                errors.add("Referência inválida em adx_attachments('${att.attachmentId}').relatedSyncUuid = '${att.relatedSyncUuid}'.")
            }
            if (!SHA256_HEX_REGEX.matches(att.sha256)) {
                errors.add("SHA-256 malformado em adx_attachments('${att.attachmentId}').")
            }
            if (att.sizeBytes < 0L) {
                errors.add("Tamanho negativo em adx_attachments('${att.attachmentId}').")
            }
            val bytes = attachmentBinaries[att.attachmentId]
            if (bytes == null) {
                errors.add("Anexo ausente no pacote '.vexfin' para adx_attachments('${att.attachmentId}').")
            } else {
                if (bytes.size.toLong() != att.sizeBytes) {
                    errors.add(
                        "Tamanho do binário do anexo '${att.attachmentId}' (${bytes.size}) diverge de sizeBytes (${att.sizeBytes})."
                    )
                }
                val computedSha = AdxCryptoSecurity.sha256Hex(bytes)
                if (!computedSha.equals(att.sha256, ignoreCase = true)) {
                    errors.add("Hash SHA-256 incorreto para o anexo '${att.attachmentId}'.")
                }
            }
        }
        val orphanBinaries = attachmentBinaries.keys - attachmentIds
        if (orphanBinaries.isNotEmpty()) {
            errors.add("Binários de anexo sem registro em adx_attachments: ${orphanBinaries.sorted().joinToString(", ")}.")
        }

        // 7. Public ADX pairing safety check (never allow private keys)
        payload.publicAdxPairing?.let { pairing ->
            if (pairing.trustedSenderSourceApp.isBlank() || pairing.trustedSenderPublicKeyBase64.isBlank()) {
                errors.add("Metadados públicos de pareamento ADX incompletos.")
            }
            val upper = pairing.trustedSenderPublicKeyBase64.uppercase()
            if (PRIVATE_KEY_MARKERS.any { upper.contains(it) }) {
                errors.add("Material de chave privada proibido detectado nos metadados de pareamento ADX.")
            }
        }

        return errors
    }

    internal fun validateZipEntryPath(name: String): String? {
        if (name.isBlank()) return "Entrada ZIP com caminho vazio."
        if (name.contains('\u0000')) return "Entrada ZIP contém byte nulo: '$name'."
        if (name.startsWith("/") || name.startsWith("\\")) return "Tentativa de ZIP Slip (caminho absoluto): '$name'."
        if (name.contains("\\")) return "Separador inválido '\\' em entrada ZIP: '$name'."
        val segments = name.split("/")
        if (segments.any { it == ".." || it == "." }) {
            return "Tentativa de ZIP Slip (travessia de diretório): '$name'."
        }
        if (!SAFE_ENTRY_PATH_REGEX.matches(name)) {
            return "Caracteres inválidos no caminho da entrada ZIP: '$name'."
        }
        val isAllowedRoot = name == VexFinBackupContract.ENTRY_MANIFEST ||
            name == VexFinBackupContract.ENTRY_DATA ||
            name == VexFinBackupContract.ENTRY_INTEGRITY
        val isAllowedAttachment = name.startsWith(VexFinBackupContract.ATTACHMENTS_DIR_PREFIX) &&
            segments.size == 2 &&
            SAFE_ATTACHMENT_ID_REGEX.matches(segments[1])
        val isAllowedAttachmentsDir = name == VexFinBackupContract.ATTACHMENTS_DIR_PREFIX
        if (!isAllowedRoot && !isAllowedAttachment && !isAllowedAttachmentsDir) {
            return "Caminho de entrada ZIP não permitido pelo contrato '.vexfin': '$name'."
        }
        return null
    }

    private fun readBoundedRawStream(inputStream: InputStream): ByteArray {
        val maxCompressedBytes = VexFinBackupContract.MAX_TOTAL_UNCOMPRESSED_BYTES
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = inputStream.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxCompressedBytes) {
                throw IllegalArgumentException(
                    "Arquivo '.vexfin' excede o limite máximo permitido de ${maxCompressedBytes / (1024 * 1024)} MB."
                )
            }
            baos.write(buf, 0, n)
        }
        return baos.toByteArray()
    }

    private fun writeDeterministicZip(entries: Map<String, ByteArray>, timestampMillis: Long): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos, StandardCharsets.UTF_8).use { zos ->
            zos.setLevel(Deflater.DEFAULT_COMPRESSION)
            entries.entries.sortedBy { it.key }.forEach { (path, data) ->
                val zipEntry = ZipEntry(path).apply {
                    time = timestampMillis
                }
                zos.putNextEntry(zipEntry)
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun canonicalizePayloadOrdering(payload: VexFinBackupPayload): VexFinBackupPayload =
        payload.copy(
            accounts = payload.accounts.sortedBy { it.id },
            categories = payload.categories.sortedBy { it.id },
            transactions = payload.transactions.sortedBy { it.id },
            vehicles = payload.vehicles.sortedBy { it.id },
            vehicleEvents = payload.vehicleEvents.sortedBy { it.id },
            reimbursements = payload.reimbursements.sortedBy { it.id },
            financialPeriods = payload.financialPeriods.sortedBy { it.periodKey },
            auditLogs = payload.auditLogs.sortedBy { it.id },
            adxImportLogs = payload.adxImportLogs.sortedBy { it.id },
            adxPackageHistory = payload.adxPackageHistory.sortedBy { it.packageId },
            adxEntityMappings = payload.adxEntityMappings.sortedBy { it.syncUuid },
            adxConflicts = payload.adxConflicts.sortedBy { it.id },
            adxReceiptHistory = payload.adxReceiptHistory.sortedBy { it.receiptId },
            adxAttachments = payload.adxAttachments.sortedBy { it.attachmentId }
        )

    private fun checkUniqueIds(ids: List<String>, tableName: String, errors: MutableList<String>): Set<String> {
        val seen = linkedSetOf<String>()
        ids.forEach { id ->
            if (id.isBlank()) {
                errors.add("Chave primária em branco na tabela '$tableName'.")
            } else if (!seen.add(id)) {
                errors.add("Chave primária duplicada na tabela '$tableName': '$id'.")
            }
        }
        return seen
    }

    // ---- JSON SERIALIZERS (deterministic via AdxCanonicalJson) ----

    private fun strOrNull(v: String?): AdxJsonValue = if (v == null) AdxJsonValue.Null else AdxJsonValue.Str(v)
    private fun num(v: Long): AdxJsonValue = AdxJsonValue.Num(v.toString())
    private fun num(v: Int): AdxJsonValue = AdxJsonValue.Num(v.toString())
    private fun numOrNull(v: Long?): AdxJsonValue = if (v == null) AdxJsonValue.Null else AdxJsonValue.Num(v.toString())
    private fun numOrNull(v: Int?): AdxJsonValue = if (v == null) AdxJsonValue.Null else AdxJsonValue.Num(v.toString())
    private fun doubleNum(v: Double): AdxJsonValue =
        AdxJsonValue.Num(BigDecimal.valueOf(v).stripTrailingZeros().toPlainString())
    private fun bool(v: Boolean): AdxJsonValue = AdxJsonValue.Bool(v)

    private fun manifestToJson(m: VexFinBackupManifest): AdxJsonValue.Obj = AdxJsonValue.Obj(
        mapOf(
            "format" to AdxJsonValue.Str(m.format),
            "formatVersion" to num(m.formatVersion),
            "schemaVersion" to num(m.schemaVersion),
            "createdAtMillis" to num(m.createdAtMillis),
            "appVersion" to AdxJsonValue.Str(m.appVersion),
            "recordCounts" to AdxJsonValue.Obj(
                mapOf(
                    "accounts" to num(m.recordCounts.accounts),
                    "categories" to num(m.recordCounts.categories),
                    "transactions" to num(m.recordCounts.transactions),
                    "vehicles" to num(m.recordCounts.vehicles),
                    "vehicleEvents" to num(m.recordCounts.vehicleEvents),
                    "reimbursements" to num(m.recordCounts.reimbursements),
                    "financialPeriods" to num(m.recordCounts.financialPeriods),
                    "auditLogs" to num(m.recordCounts.auditLogs),
                    "adxImportLogs" to num(m.recordCounts.adxImportLogs),
                    "adxPackageHistory" to num(m.recordCounts.adxPackageHistory),
                    "adxEntityMappings" to num(m.recordCounts.adxEntityMappings),
                    "adxConflicts" to num(m.recordCounts.adxConflicts),
                    "adxReceiptHistory" to num(m.recordCounts.adxReceiptHistory),
                    "adxAttachments" to num(m.recordCounts.adxAttachments)
                )
            ),
            "attachments" to AdxJsonValue.Arr(
                m.attachments.map { a ->
                    AdxJsonValue.Obj(
                        mapOf(
                            "attachmentId" to AdxJsonValue.Str(a.attachmentId),
                            "archivePath" to AdxJsonValue.Str(a.archivePath),
                            "originalName" to AdxJsonValue.Str(a.originalName),
                            "mimeType" to AdxJsonValue.Str(a.mimeType),
                            "sizeBytes" to num(a.sizeBytes),
                            "sha256" to AdxJsonValue.Str(a.sha256)
                        )
                    )
                }
            )
        )
    )

    private fun integrityToJson(i: VexFinBackupIntegrity): AdxJsonValue.Obj = AdxJsonValue.Obj(
        mapOf(
            "algorithm" to AdxJsonValue.Str(i.algorithm),
            "framing" to AdxJsonValue.Str(i.framing),
            "entryHashes" to AdxJsonValue.Obj(
                i.entryHashes.entries.sortedBy { it.key }.associate { (k, v) -> k to AdxJsonValue.Str(v) }
            ),
            "rootSha256" to AdxJsonValue.Str(i.rootSha256)
        )
    )

    private fun payloadToJson(p: VexFinBackupPayload): AdxJsonValue.Obj {
        val entries = linkedMapOf<String, AdxJsonValue>(
            "accounts" to AdxJsonValue.Arr(p.accounts.map { a ->
                AdxJsonValue.Obj(
                    mapOf(
                        "id" to AdxJsonValue.Str(a.id),
                        "name" to AdxJsonValue.Str(a.name),
                        "institution" to AdxJsonValue.Str(a.institution),
                        "type" to AdxJsonValue.Str(a.type.name),
                        "initialBalanceCents" to num(a.initialBalanceCents),
                        "creditLimitCents" to num(a.creditLimitCents),
                        "closingDay" to numOrNull(a.closingDay),
                        "dueDay" to numOrNull(a.dueDay),
                        "lastFourDigits" to AdxJsonValue.Str(a.lastFourDigits),
                        "isActive" to bool(a.isActive),
                        "isDemoData" to bool(a.isDemoData),
                        "syncState" to AdxJsonValue.Str(a.syncState.name),
                        "syncVersion" to num(a.syncVersion),
                        "updatedAtMillis" to num(a.updatedAtMillis)
                    )
                )
            }),
            "categories" to AdxJsonValue.Arr(p.categories.map { c ->
                AdxJsonValue.Obj(
                    mapOf(
                        "id" to AdxJsonValue.Str(c.id),
                        "name" to AdxJsonValue.Str(c.name),
                        "type" to AdxJsonValue.Str(c.type.name),
                        "iconKey" to AdxJsonValue.Str(c.iconKey),
                        "colorHex" to num(c.colorHex),
                        "isVehicleCategory" to bool(c.isVehicleCategory),
                        "isCustom" to bool(c.isCustom),
                        "isArchived" to bool(c.isArchived)
                    )
                )
            }),
            "transactions" to AdxJsonValue.Arr(p.transactions.map { t ->
                AdxJsonValue.Obj(
                    mapOf(
                        "id" to AdxJsonValue.Str(t.id),
                        "title" to AdxJsonValue.Str(t.title),
                        "notes" to AdxJsonValue.Str(t.notes),
                        "type" to AdxJsonValue.Str(t.type.name),
                        "status" to AdxJsonValue.Str(t.status.name),
                        "plannedAmountCents" to num(t.plannedAmountCents),
                        "effectiveAmountCents" to num(t.effectiveAmountCents),
                        "competencyDateMillis" to num(t.competencyDateMillis),
                        "dueDateMillis" to numOrNull(t.dueDateMillis),
                        "settlementDateMillis" to numOrNull(t.settlementDateMillis),
                        "categoryId" to AdxJsonValue.Str(t.categoryId),
                        "accountId" to AdxJsonValue.Str(t.accountId),
                        "destinationAccountId" to strOrNull(t.destinationAccountId),
                        "recurrence" to AdxJsonValue.Str(t.recurrence.name),
                        "installmentIndex" to num(t.installmentIndex),
                        "installmentTotal" to num(t.installmentTotal),
                        "installmentGroupId" to strOrNull(t.installmentGroupId),
                        "vehicleId" to strOrNull(t.vehicleId),
                        "vehicleCostType" to strOrNull(t.vehicleCostType?.name),
                        "reimbursementId" to strOrNull(t.reimbursementId),
                        "externalSource" to AdxJsonValue.Str(t.externalSource.name),
                        "externalRecordId" to strOrNull(t.externalRecordId),
                        "isDemoData" to bool(t.isDemoData),
                        "syncState" to AdxJsonValue.Str(t.syncState.name),
                        "syncVersion" to num(t.syncVersion),
                        "createdAtMillis" to num(t.createdAtMillis),
                        "updatedAtMillis" to num(t.updatedAtMillis)
                    )
                )
            }),
            "vehicles" to AdxJsonValue.Arr(p.vehicles.map { v ->
                AdxJsonValue.Obj(
                    mapOf(
                        "id" to AdxJsonValue.Str(v.id),
                        "name" to AdxJsonValue.Str(v.name),
                        "plate" to AdxJsonValue.Str(v.plate),
                        "odometerKm" to doubleNum(v.odometerKm),
                        "reimbursementRatePerKmCents" to num(v.reimbursementRatePerKmCents),
                        "externalVehicleId" to strOrNull(v.externalVehicleId),
                        "isDemoData" to bool(v.isDemoData),
                        "updatedAtMillis" to num(v.updatedAtMillis)
                    )
                )
            }),
            "vehicleEvents" to AdxJsonValue.Arr(p.vehicleEvents.map { ev ->
                AdxJsonValue.Obj(
                    mapOf(
                        "id" to AdxJsonValue.Str(ev.id),
                        "vehicleId" to AdxJsonValue.Str(ev.vehicleId),
                        "costType" to AdxJsonValue.Str(ev.costType.name),
                        "tripMode" to AdxJsonValue.Str(ev.tripMode.name),
                        "description" to AdxJsonValue.Str(ev.description),
                        "distanceKm" to doubleNum(ev.distanceKm),
                        "liters" to doubleNum(ev.liters),
                        "totalAmountCents" to num(ev.totalAmountCents),
                        "tollSource" to strOrNull(ev.tollSource),
                        "eventDateMillis" to num(ev.eventDateMillis),
                        "linkedTransactionId" to strOrNull(ev.linkedTransactionId),
                        "externalSource" to AdxJsonValue.Str(ev.externalSource.name),
                        "externalRecordId" to strOrNull(ev.externalRecordId),
                        "isLegacyAggregated" to bool(ev.isLegacyAggregated),
                        "isDemoData" to bool(ev.isDemoData),
                        "createdAtMillis" to num(ev.createdAtMillis)
                    )
                )
            }),
            "reimbursements" to AdxJsonValue.Arr(p.reimbursements.map { r ->
                AdxJsonValue.Obj(
                    mapOf(
                        "id" to AdxJsonValue.Str(r.id),
                        "vehicleId" to AdxJsonValue.Str(r.vehicleId),
                        "vehicleEventId" to AdxJsonValue.Str(r.vehicleEventId),
                        "description" to AdxJsonValue.Str(r.description),
                        "distanceKm" to doubleNum(r.distanceKm),
                        "ratePerKmCents" to num(r.ratePerKmCents),
                        "amountDueCents" to num(r.amountDueCents),
                        "amountRequestedCents" to num(r.amountRequestedCents),
                        "amountReceivedCents" to num(r.amountReceivedCents),
                        "status" to AdxJsonValue.Str(r.status.name),
                        "linkedCashFlowTransactionId" to strOrNull(r.linkedCashFlowTransactionId),
                        "isDemoData" to bool(r.isDemoData),
                        "createdAtMillis" to num(r.createdAtMillis),
                        "updatedAtMillis" to num(r.updatedAtMillis)
                    )
                )
            }),
            "financialPeriods" to AdxJsonValue.Arr(p.financialPeriods.map { fp ->
                AdxJsonValue.Obj(
                    mapOf(
                        "periodKey" to AdxJsonValue.Str(fp.periodKey),
                        "status" to AdxJsonValue.Str(fp.status.name),
                        "closedAtMillis" to numOrNull(fp.closedAtMillis),
                        "notes" to AdxJsonValue.Str(fp.notes)
                    )
                )
            }),
            "auditLogs" to AdxJsonValue.Arr(p.auditLogs.map { a ->
                AdxJsonValue.Obj(
                    mapOf(
                        "id" to AdxJsonValue.Str(a.id),
                        "entityType" to AdxJsonValue.Str(a.entityType),
                        "entityId" to AdxJsonValue.Str(a.entityId),
                        "action" to AdxJsonValue.Str(a.action),
                        "summary" to AdxJsonValue.Str(a.summary),
                        "actor" to AdxJsonValue.Str(a.actor),
                        "timestampMillis" to num(a.timestampMillis)
                    )
                )
            }),
            "adxImportLogs" to AdxJsonValue.Arr(p.adxImportLogs.map { l ->
                AdxJsonValue.Obj(
                    mapOf(
                        "id" to AdxJsonValue.Str(l.id),
                        "packageId" to AdxJsonValue.Str(l.packageId),
                        "recordExternalId" to AdxJsonValue.Str(l.recordExternalId),
                        "recordType" to AdxJsonValue.Str(l.recordType),
                        "checksum" to AdxJsonValue.Str(l.checksum),
                        "importStatus" to AdxJsonValue.Str(l.importStatus),
                        "localEntityId" to strOrNull(l.localEntityId),
                        "conflictReason" to strOrNull(l.conflictReason),
                        "importedAtMillis" to num(l.importedAtMillis)
                    )
                )
            }),
            "adxPackageHistory" to AdxJsonValue.Arr(p.adxPackageHistory.map { h ->
                AdxJsonValue.Obj(
                    mapOf(
                        "packageId" to AdxJsonValue.Str(h.packageId),
                        "sourceApp" to AdxJsonValue.Str(h.sourceApp),
                        "protocolVersion" to AdxJsonValue.Str(h.protocolVersion),
                        "syncType" to AdxJsonValue.Str(h.syncType),
                        "profile" to AdxJsonValue.Str(h.profile),
                        "packageDigest" to AdxJsonValue.Str(h.packageDigest),
                        "overallStatus" to AdxJsonValue.Str(h.overallStatus),
                        "confirmedCursor" to strOrNull(h.confirmedCursor),
                        "acceptedCount" to num(h.acceptedCount),
                        "updatedCount" to num(h.updatedCount),
                        "duplicateCount" to num(h.duplicateCount),
                        "deletedCount" to num(h.deletedCount),
                        "rejectedCount" to num(h.rejectedCount),
                        "conflictCount" to num(h.conflictCount),
                        "processedAtMillis" to num(h.processedAtMillis)
                    )
                )
            }),
            "adxEntityMappings" to AdxJsonValue.Arr(p.adxEntityMappings.map { m ->
                AdxJsonValue.Obj(
                    mapOf(
                        "syncUuid" to AdxJsonValue.Str(m.syncUuid),
                        "sourceApp" to AdxJsonValue.Str(m.sourceApp),
                        "entityType" to AdxJsonValue.Str(m.entityType),
                        "localTable" to AdxJsonValue.Str(m.localTable),
                        "localEntityId" to AdxJsonValue.Str(m.localEntityId),
                        "secondaryLocalId" to strOrNull(m.secondaryLocalId),
                        "contentDigest" to AdxJsonValue.Str(m.contentDigest),
                        "recordVersion" to num(m.recordVersion),
                        "lastChangeId" to strOrNull(m.lastChangeId),
                        "lastPackageId" to AdxJsonValue.Str(m.lastPackageId),
                        "isDeleted" to bool(m.isDeleted),
                        "metadataJson" to AdxJsonValue.Str(m.metadataJson),
                        "updatedAtMillis" to num(m.updatedAtMillis)
                    )
                )
            }),
            "adxConflicts" to AdxJsonValue.Arr(p.adxConflicts.map { c ->
                AdxJsonValue.Obj(
                    mapOf(
                        "id" to AdxJsonValue.Str(c.id),
                        "packageId" to AdxJsonValue.Str(c.packageId),
                        "changeId" to strOrNull(c.changeId),
                        "syncUuid" to AdxJsonValue.Str(c.syncUuid),
                        "entityType" to AdxJsonValue.Str(c.entityType),
                        "conflictCode" to AdxJsonValue.Str(c.conflictCode),
                        "reason" to AdxJsonValue.Str(c.reason),
                        "resolutionStatus" to AdxJsonValue.Str(c.resolutionStatus),
                        "createdAtMillis" to num(c.createdAtMillis)
                    )
                )
            }),
            "adxReceiptHistory" to AdxJsonValue.Arr(p.adxReceiptHistory.map { r ->
                AdxJsonValue.Obj(
                    mapOf(
                        "receiptId" to AdxJsonValue.Str(r.receiptId),
                        "packageId" to AdxJsonValue.Str(r.packageId),
                        "sourceApp" to AdxJsonValue.Str(r.sourceApp),
                        "destinationApp" to AdxJsonValue.Str(r.destinationApp),
                        "protocolVersion" to AdxJsonValue.Str(r.protocolVersion),
                        "syncType" to AdxJsonValue.Str(r.syncType),
                        "overallStatus" to AdxJsonValue.Str(r.overallStatus),
                        "confirmedCursor" to strOrNull(r.confirmedCursor),
                        "packageDigest" to AdxJsonValue.Str(r.packageDigest),
                        "receiptJson" to AdxJsonValue.Str(r.receiptJson),
                        "signatureBase64" to AdxJsonValue.Str(r.signatureBase64),
                        "createdAtMillis" to num(r.createdAtMillis)
                    )
                )
            }),
            "adxAttachments" to AdxJsonValue.Arr(p.adxAttachments.map { a ->
                AdxJsonValue.Obj(
                    mapOf(
                        "attachmentId" to AdxJsonValue.Str(a.attachmentId),
                        "relatedSyncUuid" to AdxJsonValue.Str(a.relatedSyncUuid),
                        "originalName" to AdxJsonValue.Str(a.originalName),
                        "mimeType" to AdxJsonValue.Str(a.mimeType),
                        "sizeBytes" to num(a.sizeBytes),
                        "sha256" to AdxJsonValue.Str(a.sha256),
                        "localPrivatePath" to AdxJsonValue.Str(a.localPrivatePath),
                        "packageId" to AdxJsonValue.Str(a.packageId),
                        "importedAtMillis" to num(a.importedAtMillis)
                    )
                )
            })
        )

        entries["publicAdxPairing"] = p.publicAdxPairing?.let { pairing ->
            AdxJsonValue.Obj(
                mapOf(
                    "trustedSenderSourceApp" to AdxJsonValue.Str(pairing.trustedSenderSourceApp),
                    "trustedSenderPublicKeyBase64" to AdxJsonValue.Str(pairing.trustedSenderPublicKeyBase64),
                    "trustedSenderFingerprint" to strOrNull(pairing.trustedSenderFingerprint)
                )
            )
        } ?: AdxJsonValue.Null

        return AdxJsonValue.Obj(entries)
    }

    // ---- STRICT JSON PARSERS ----

    private fun parseIntegrity(obj: AdxJsonValue.Obj, errors: MutableList<String>): VexFinBackupIntegrity? {
        val algorithm = obj.reqString("algorithm", "integrity", errors)
        val framing = obj.reqString("framing", "integrity", errors)
        val rootSha256 = obj.reqString("rootSha256", "integrity", errors)
        val hashesObj = obj.reqObject("entryHashes", "integrity", errors)

        if (algorithm != null && algorithm != VexFinBackupContract.HASH_ALGORITHM) {
            errors.add("Algoritmo de integridade não suportado: '$algorithm'.")
        }
        if (framing != null && framing != VexFinBackupContract.ROOT_HASH_FRAMING) {
            errors.add("Framing de root hash incompatível: '$framing'.")
        }
        if (rootSha256 != null && !SHA256_HEX_REGEX.matches(rootSha256)) {
            errors.add("rootSha256 malformado em integrity.json.")
        }

        val entryHashes = linkedMapOf<String, String>()
        hashesObj?.entries?.forEach { (path, value) ->
            val hashStr = (value as? AdxJsonValue.Str)?.value
            if (hashStr == null || !SHA256_HEX_REGEX.matches(hashStr)) {
                errors.add("Hash SHA-256 inválido em integrity.json para '$path'.")
            } else {
                entryHashes[path] = hashStr.lowercase()
            }
        }

        if (errors.isNotEmpty()) return null
        return VexFinBackupIntegrity(
            algorithm = algorithm!!,
            framing = framing!!,
            entryHashes = entryHashes,
            rootSha256 = rootSha256!!.lowercase()
        )
    }

    private fun parseManifest(obj: AdxJsonValue.Obj, errors: MutableList<String>): VexFinBackupManifest? {
        val format = obj.reqString("format", "manifest", errors)
        val formatVersion = obj.reqInt("formatVersion", "manifest", errors)
        val schemaVersion = obj.reqInt("schemaVersion", "manifest", errors)
        val createdAtMillis = obj.reqLong("createdAtMillis", "manifest", errors)
        val appVersion = obj.reqString("appVersion", "manifest", errors)
        val countsObj = obj.reqObject("recordCounts", "manifest", errors)
        val attachmentsArr = obj.reqArray("attachments", "manifest", errors)

        if (format != null && format != VexFinBackupContract.FORMAT_IDENTIFIER) {
            errors.add("Formato de arquivo incompatível: '$format' (esperado '${VexFinBackupContract.FORMAT_IDENTIFIER}').")
        }
        if (formatVersion != null && formatVersion != VexFinBackupContract.FORMAT_VERSION) {
            errors.add("Versão do formato '.vexfin' incompatível: v$formatVersion (suportada: v${VexFinBackupContract.FORMAT_VERSION}).")
        }
        if (schemaVersion != null && schemaVersion != VexFinBackupContract.SUPPORTED_SCHEMA_VERSION) {
            errors.add("Versão de schema Room incompatível: v$schemaVersion (suportada: v${VexFinBackupContract.SUPPORTED_SCHEMA_VERSION}).")
        }
        if (appVersion != null && appVersion.isBlank()) {
            errors.add("manifest.appVersion em branco.")
        }

        val counts = countsObj?.let { c ->
            VexFinBackupTableCounts(
                accounts = c.reqInt("accounts", "manifest.recordCounts", errors) ?: 0,
                categories = c.reqInt("categories", "manifest.recordCounts", errors) ?: 0,
                transactions = c.reqInt("transactions", "manifest.recordCounts", errors) ?: 0,
                vehicles = c.reqInt("vehicles", "manifest.recordCounts", errors) ?: 0,
                vehicleEvents = c.reqInt("vehicleEvents", "manifest.recordCounts", errors) ?: 0,
                reimbursements = c.reqInt("reimbursements", "manifest.recordCounts", errors) ?: 0,
                financialPeriods = c.reqInt("financialPeriods", "manifest.recordCounts", errors) ?: 0,
                auditLogs = c.reqInt("auditLogs", "manifest.recordCounts", errors) ?: 0,
                adxImportLogs = c.reqInt("adxImportLogs", "manifest.recordCounts", errors) ?: 0,
                adxPackageHistory = c.reqInt("adxPackageHistory", "manifest.recordCounts", errors) ?: 0,
                adxEntityMappings = c.reqInt("adxEntityMappings", "manifest.recordCounts", errors) ?: 0,
                adxConflicts = c.reqInt("adxConflicts", "manifest.recordCounts", errors) ?: 0,
                adxReceiptHistory = c.reqInt("adxReceiptHistory", "manifest.recordCounts", errors) ?: 0,
                adxAttachments = c.reqInt("adxAttachments", "manifest.recordCounts", errors) ?: 0
            )
        }

        val attachments = mutableListOf<VexFinBackupAttachmentManifestEntry>()
        attachmentsArr?.items?.forEachIndexed { idx, item ->
            val ctx = "manifest.attachments[$idx]"
            val aObj = item as? AdxJsonValue.Obj
            if (aObj == null) {
                errors.add("$ctx deve ser um objeto JSON.")
                return@forEachIndexed
            }
            val attId = aObj.reqString("attachmentId", ctx, errors)
            val archivePath = aObj.reqString("archivePath", ctx, errors)
            val originalName = aObj.reqString("originalName", ctx, errors)
            val mimeType = aObj.reqString("mimeType", ctx, errors)
            val sizeBytes = aObj.reqLong("sizeBytes", ctx, errors)
            val sha256 = aObj.reqString("sha256", ctx, errors)
            if (attId != null && archivePath != null && archivePath != "${VexFinBackupContract.ATTACHMENTS_DIR_PREFIX}$attId") {
                errors.add("$ctx.archivePath inválido: '$archivePath'.")
            }
            if (sha256 != null && !SHA256_HEX_REGEX.matches(sha256)) {
                errors.add("$ctx.sha256 malformado.")
            }
            if (attId != null && archivePath != null && originalName != null &&
                mimeType != null && sizeBytes != null && sha256 != null
            ) {
                attachments.add(
                    VexFinBackupAttachmentManifestEntry(
                        attachmentId = attId,
                        archivePath = archivePath,
                        originalName = originalName,
                        mimeType = mimeType,
                        sizeBytes = sizeBytes,
                        sha256 = sha256.lowercase()
                    )
                )
            }
        }

        if (errors.isNotEmpty() || counts == null) return null
        return VexFinBackupManifest(
            format = format!!,
            formatVersion = formatVersion!!,
            schemaVersion = schemaVersion!!,
            createdAtMillis = createdAtMillis!!,
            appVersion = appVersion!!,
            recordCounts = counts,
            attachments = attachments
        )
    }

    private fun parsePayload(obj: AdxJsonValue.Obj, errors: MutableList<String>): VexFinBackupPayload? {
        val accounts = obj.parseEntityList("accounts", errors) { a, ctx ->
            val id = a.reqString("id", ctx, errors)
            val name = a.reqString("name", ctx, errors)
            val institution = a.reqString("institution", ctx, errors)
            val type = a.reqEnum<AccountType>("type", ctx, errors)
            val initialBalanceCents = a.reqLong("initialBalanceCents", ctx, errors)
            val creditLimitCents = a.reqLong("creditLimitCents", ctx, errors)
            val closingDay = a.optInt("closingDay", ctx, errors)
            val dueDay = a.optInt("dueDay", ctx, errors)
            val lastFourDigits = a.reqString("lastFourDigits", ctx, errors)
            val isActive = a.reqBool("isActive", ctx, errors)
            val isDemoData = a.reqBool("isDemoData", ctx, errors)
            val syncState = a.reqEnum<SyncState>("syncState", ctx, errors)
            val syncVersion = a.reqInt("syncVersion", ctx, errors)
            val updatedAtMillis = a.reqLong("updatedAtMillis", ctx, errors)
            if (id != null && name != null && institution != null && type != null &&
                initialBalanceCents != null && creditLimitCents != null && lastFourDigits != null &&
                isActive != null && isDemoData != null && syncState != null &&
                syncVersion != null && updatedAtMillis != null
            ) {
                AccountEntity(
                    id = id,
                    name = name,
                    institution = institution,
                    type = type,
                    initialBalanceCents = initialBalanceCents,
                    creditLimitCents = creditLimitCents,
                    closingDay = closingDay,
                    dueDay = dueDay,
                    lastFourDigits = lastFourDigits,
                    isActive = isActive,
                    isDemoData = isDemoData,
                    syncState = syncState,
                    syncVersion = syncVersion,
                    updatedAtMillis = updatedAtMillis
                )
            } else null
        }

        val categories = obj.parseEntityList("categories", errors) { c, ctx ->
            val id = c.reqString("id", ctx, errors)
            val name = c.reqString("name", ctx, errors)
            val type = c.reqEnum<TransactionType>("type", ctx, errors)
            val iconKey = c.reqString("iconKey", ctx, errors)
            val colorHex = c.reqLong("colorHex", ctx, errors)
            val isVehicleCategory = c.reqBool("isVehicleCategory", ctx, errors)
            val isCustom = c.reqBool("isCustom", ctx, errors)
            val isArchived = c.reqBool("isArchived", ctx, errors)
            if (id != null && name != null && type != null && iconKey != null &&
                colorHex != null && isVehicleCategory != null && isCustom != null && isArchived != null
            ) {
                CategoryEntity(
                    id = id,
                    name = name,
                    type = type,
                    iconKey = iconKey,
                    colorHex = colorHex,
                    isVehicleCategory = isVehicleCategory,
                    isCustom = isCustom,
                    isArchived = isArchived
                )
            } else null
        }

        val transactions = obj.parseEntityList("transactions", errors) { t, ctx ->
            val id = t.reqString("id", ctx, errors)
            val title = t.reqString("title", ctx, errors)
            val notes = t.reqString("notes", ctx, errors)
            val type = t.reqEnum<TransactionType>("type", ctx, errors)
            val status = t.reqEnum<TransactionStatus>("status", ctx, errors)
            val plannedAmountCents = t.reqLong("plannedAmountCents", ctx, errors)
            val effectiveAmountCents = t.reqLong("effectiveAmountCents", ctx, errors)
            val competencyDateMillis = t.reqLong("competencyDateMillis", ctx, errors)
            val dueDateMillis = t.optLong("dueDateMillis", ctx, errors)
            val settlementDateMillis = t.optLong("settlementDateMillis", ctx, errors)
            val categoryId = t.reqString("categoryId", ctx, errors)
            val accountId = t.reqString("accountId", ctx, errors)
            val destinationAccountId = t.optString("destinationAccountId", ctx, errors)
            val recurrence = t.reqEnum<RecurrenceFrequency>("recurrence", ctx, errors)
            val installmentIndex = t.reqInt("installmentIndex", ctx, errors)
            val installmentTotal = t.reqInt("installmentTotal", ctx, errors)
            val installmentGroupId = t.optString("installmentGroupId", ctx, errors)
            val vehicleId = t.optString("vehicleId", ctx, errors)
            val vehicleCostType = t.optEnum<VehicleCostType>("vehicleCostType", ctx, errors)
            val reimbursementId = t.optString("reimbursementId", ctx, errors)
            val externalSource = t.reqEnum<ExternalSourceSystem>("externalSource", ctx, errors)
            val externalRecordId = t.optString("externalRecordId", ctx, errors)
            val isDemoData = t.reqBool("isDemoData", ctx, errors)
            val syncState = t.reqEnum<SyncState>("syncState", ctx, errors)
            val syncVersion = t.reqInt("syncVersion", ctx, errors)
            val createdAtMillis = t.reqLong("createdAtMillis", ctx, errors)
            val updatedAtMillis = t.reqLong("updatedAtMillis", ctx, errors)
            if (id != null && title != null && notes != null && type != null && status != null &&
                plannedAmountCents != null && effectiveAmountCents != null && competencyDateMillis != null &&
                categoryId != null && accountId != null && recurrence != null &&
                installmentIndex != null && installmentTotal != null && externalSource != null &&
                isDemoData != null && syncState != null && syncVersion != null &&
                createdAtMillis != null && updatedAtMillis != null
            ) {
                TransactionEntity(
                    id = id,
                    title = title,
                    notes = notes,
                    type = type,
                    status = status,
                    plannedAmountCents = plannedAmountCents,
                    effectiveAmountCents = effectiveAmountCents,
                    competencyDateMillis = competencyDateMillis,
                    dueDateMillis = dueDateMillis,
                    settlementDateMillis = settlementDateMillis,
                    categoryId = categoryId,
                    accountId = accountId,
                    destinationAccountId = destinationAccountId,
                    recurrence = recurrence,
                    installmentIndex = installmentIndex,
                    installmentTotal = installmentTotal,
                    installmentGroupId = installmentGroupId,
                    vehicleId = vehicleId,
                    vehicleCostType = vehicleCostType,
                    reimbursementId = reimbursementId,
                    externalSource = externalSource,
                    externalRecordId = externalRecordId,
                    isDemoData = isDemoData,
                    syncState = syncState,
                    syncVersion = syncVersion,
                    createdAtMillis = createdAtMillis,
                    updatedAtMillis = updatedAtMillis
                )
            } else null
        }

        val vehicles = obj.parseEntityList("vehicles", errors) { v, ctx ->
            val id = v.reqString("id", ctx, errors)
            val name = v.reqString("name", ctx, errors)
            val plate = v.reqString("plate", ctx, errors)
            val odometerKm = v.reqDouble("odometerKm", ctx, errors)
            val reimbursementRatePerKmCents = v.reqLong("reimbursementRatePerKmCents", ctx, errors)
            val externalVehicleId = v.optString("externalVehicleId", ctx, errors)
            val isDemoData = v.reqBool("isDemoData", ctx, errors)
            val updatedAtMillis = v.reqLong("updatedAtMillis", ctx, errors)
            if (id != null && name != null && plate != null && odometerKm != null &&
                reimbursementRatePerKmCents != null && isDemoData != null && updatedAtMillis != null
            ) {
                VehicleEntity(
                    id = id,
                    name = name,
                    plate = plate,
                    odometerKm = odometerKm,
                    reimbursementRatePerKmCents = reimbursementRatePerKmCents,
                    externalVehicleId = externalVehicleId,
                    isDemoData = isDemoData,
                    updatedAtMillis = updatedAtMillis
                )
            } else null
        }

        val vehicleEvents = obj.parseEntityList("vehicleEvents", errors) { ev, ctx ->
            val id = ev.reqString("id", ctx, errors)
            val vehicleId = ev.reqString("vehicleId", ctx, errors)
            val costType = ev.reqEnum<VehicleCostType>("costType", ctx, errors)
            val tripMode = ev.reqEnum<TripMode>("tripMode", ctx, errors)
            val description = ev.reqString("description", ctx, errors)
            val distanceKm = ev.reqDouble("distanceKm", ctx, errors)
            val liters = ev.reqDouble("liters", ctx, errors)
            val totalAmountCents = ev.reqLong("totalAmountCents", ctx, errors)
            val tollSource = ev.optString("tollSource", ctx, errors)
            val eventDateMillis = ev.reqLong("eventDateMillis", ctx, errors)
            val linkedTransactionId = ev.optString("linkedTransactionId", ctx, errors)
            val externalSource = ev.reqEnum<ExternalSourceSystem>("externalSource", ctx, errors)
            val externalRecordId = ev.optString("externalRecordId", ctx, errors)
            val isLegacyAggregated = ev.reqBool("isLegacyAggregated", ctx, errors)
            val isDemoData = ev.reqBool("isDemoData", ctx, errors)
            val createdAtMillis = ev.reqLong("createdAtMillis", ctx, errors)
            if (id != null && vehicleId != null && costType != null && tripMode != null &&
                description != null && distanceKm != null && liters != null &&
                totalAmountCents != null && eventDateMillis != null && externalSource != null &&
                isLegacyAggregated != null && isDemoData != null && createdAtMillis != null
            ) {
                VehicleEventEntity(
                    id = id,
                    vehicleId = vehicleId,
                    costType = costType,
                    tripMode = tripMode,
                    description = description,
                    distanceKm = distanceKm,
                    liters = liters,
                    totalAmountCents = totalAmountCents,
                    tollSource = tollSource,
                    eventDateMillis = eventDateMillis,
                    linkedTransactionId = linkedTransactionId,
                    externalSource = externalSource,
                    externalRecordId = externalRecordId,
                    isLegacyAggregated = isLegacyAggregated,
                    isDemoData = isDemoData,
                    createdAtMillis = createdAtMillis
                )
            } else null
        }

        val reimbursements = obj.parseEntityList("reimbursements", errors) { r, ctx ->
            val id = r.reqString("id", ctx, errors)
            val vehicleId = r.reqString("vehicleId", ctx, errors)
            val vehicleEventId = r.reqString("vehicleEventId", ctx, errors)
            val description = r.reqString("description", ctx, errors)
            val distanceKm = r.reqDouble("distanceKm", ctx, errors)
            val ratePerKmCents = r.reqLong("ratePerKmCents", ctx, errors)
            val amountDueCents = r.reqLong("amountDueCents", ctx, errors)
            val amountRequestedCents = r.reqLong("amountRequestedCents", ctx, errors)
            val amountReceivedCents = r.reqLong("amountReceivedCents", ctx, errors)
            val status = r.reqEnum<ReimbursementStatus>("status", ctx, errors)
            val linkedCashFlowTransactionId = r.optString("linkedCashFlowTransactionId", ctx, errors)
            val isDemoData = r.reqBool("isDemoData", ctx, errors)
            val createdAtMillis = r.reqLong("createdAtMillis", ctx, errors)
            val updatedAtMillis = r.reqLong("updatedAtMillis", ctx, errors)
            if (id != null && vehicleId != null && vehicleEventId != null && description != null &&
                distanceKm != null && ratePerKmCents != null && amountDueCents != null &&
                amountRequestedCents != null && amountReceivedCents != null && status != null &&
                isDemoData != null && createdAtMillis != null && updatedAtMillis != null
            ) {
                ReimbursementEntity(
                    id = id,
                    vehicleId = vehicleId,
                    vehicleEventId = vehicleEventId,
                    description = description,
                    distanceKm = distanceKm,
                    ratePerKmCents = ratePerKmCents,
                    amountDueCents = amountDueCents,
                    amountRequestedCents = amountRequestedCents,
                    amountReceivedCents = amountReceivedCents,
                    status = status,
                    linkedCashFlowTransactionId = linkedCashFlowTransactionId,
                    isDemoData = isDemoData,
                    createdAtMillis = createdAtMillis,
                    updatedAtMillis = updatedAtMillis
                )
            } else null
        }

        val financialPeriods = obj.parseEntityList("financialPeriods", errors) { fp, ctx ->
            val periodKey = fp.reqString("periodKey", ctx, errors)
            val status = fp.reqEnum<PeriodStatus>("status", ctx, errors)
            val closedAtMillis = fp.optLong("closedAtMillis", ctx, errors)
            val notes = fp.reqString("notes", ctx, errors)
            if (periodKey != null && status != null && notes != null) {
                FinancialPeriodEntity(
                    periodKey = periodKey,
                    status = status,
                    closedAtMillis = closedAtMillis,
                    notes = notes
                )
            } else null
        }

        val auditLogs = obj.parseEntityList("auditLogs", errors) { a, ctx ->
            val id = a.reqString("id", ctx, errors)
            val entityType = a.reqString("entityType", ctx, errors)
            val entityId = a.reqString("entityId", ctx, errors)
            val action = a.reqString("action", ctx, errors)
            val summary = a.reqString("summary", ctx, errors)
            val actor = a.reqString("actor", ctx, errors)
            val timestampMillis = a.reqLong("timestampMillis", ctx, errors)
            if (id != null && entityType != null && entityId != null && action != null &&
                summary != null && actor != null && timestampMillis != null
            ) {
                AuditLogEntity(
                    id = id,
                    entityType = entityType,
                    entityId = entityId,
                    action = action,
                    summary = summary,
                    actor = actor,
                    timestampMillis = timestampMillis
                )
            } else null
        }

        val adxImportLogs = obj.parseEntityList("adxImportLogs", errors) { l, ctx ->
            val id = l.reqString("id", ctx, errors)
            val packageId = l.reqString("packageId", ctx, errors)
            val recordExternalId = l.reqString("recordExternalId", ctx, errors)
            val recordType = l.reqString("recordType", ctx, errors)
            val checksum = l.reqString("checksum", ctx, errors)
            val importStatus = l.reqString("importStatus", ctx, errors)
            val localEntityId = l.optString("localEntityId", ctx, errors)
            val conflictReason = l.optString("conflictReason", ctx, errors)
            val importedAtMillis = l.reqLong("importedAtMillis", ctx, errors)
            if (id != null && packageId != null && recordExternalId != null && recordType != null &&
                checksum != null && importStatus != null && importedAtMillis != null
            ) {
                AdxImportLogEntity(
                    id = id,
                    packageId = packageId,
                    recordExternalId = recordExternalId,
                    recordType = recordType,
                    checksum = checksum,
                    importStatus = importStatus,
                    localEntityId = localEntityId,
                    conflictReason = conflictReason,
                    importedAtMillis = importedAtMillis
                )
            } else null
        }

        val adxPackageHistory = obj.parseEntityList("adxPackageHistory", errors) { h, ctx ->
            val packageId = h.reqString("packageId", ctx, errors)
            val sourceApp = h.reqString("sourceApp", ctx, errors)
            val protocolVersion = h.reqString("protocolVersion", ctx, errors)
            val syncType = h.reqString("syncType", ctx, errors)
            val profile = h.reqString("profile", ctx, errors)
            val packageDigest = h.reqString("packageDigest", ctx, errors)
            val overallStatus = h.reqString("overallStatus", ctx, errors)
            val confirmedCursor = h.optString("confirmedCursor", ctx, errors)
            val acceptedCount = h.reqInt("acceptedCount", ctx, errors)
            val updatedCount = h.reqInt("updatedCount", ctx, errors)
            val duplicateCount = h.reqInt("duplicateCount", ctx, errors)
            val deletedCount = h.reqInt("deletedCount", ctx, errors)
            val rejectedCount = h.reqInt("rejectedCount", ctx, errors)
            val conflictCount = h.reqInt("conflictCount", ctx, errors)
            val processedAtMillis = h.reqLong("processedAtMillis", ctx, errors)
            if (packageId != null && sourceApp != null && protocolVersion != null &&
                syncType != null && profile != null && packageDigest != null &&
                overallStatus != null && acceptedCount != null && updatedCount != null &&
                duplicateCount != null && deletedCount != null && rejectedCount != null &&
                conflictCount != null && processedAtMillis != null
            ) {
                AdxPackageHistoryEntity(
                    packageId = packageId,
                    sourceApp = sourceApp,
                    protocolVersion = protocolVersion,
                    syncType = syncType,
                    profile = profile,
                    packageDigest = packageDigest,
                    overallStatus = overallStatus,
                    confirmedCursor = confirmedCursor,
                    acceptedCount = acceptedCount,
                    updatedCount = updatedCount,
                    duplicateCount = duplicateCount,
                    deletedCount = deletedCount,
                    rejectedCount = rejectedCount,
                    conflictCount = conflictCount,
                    processedAtMillis = processedAtMillis
                )
            } else null
        }

        val adxEntityMappings = obj.parseEntityList("adxEntityMappings", errors) { m, ctx ->
            val syncUuid = m.reqString("syncUuid", ctx, errors)
            val sourceApp = m.reqString("sourceApp", ctx, errors)
            val entityType = m.reqString("entityType", ctx, errors)
            val localTable = m.reqString("localTable", ctx, errors)
            val localEntityId = m.reqString("localEntityId", ctx, errors)
            val secondaryLocalId = m.optString("secondaryLocalId", ctx, errors)
            val contentDigest = m.reqString("contentDigest", ctx, errors)
            val recordVersion = m.reqLong("recordVersion", ctx, errors)
            val lastChangeId = m.optString("lastChangeId", ctx, errors)
            val lastPackageId = m.reqString("lastPackageId", ctx, errors)
            val isDeleted = m.reqBool("isDeleted", ctx, errors)
            val metadataJson = m.reqString("metadataJson", ctx, errors)
            val updatedAtMillis = m.reqLong("updatedAtMillis", ctx, errors)
            if (syncUuid != null && sourceApp != null && entityType != null && localTable != null &&
                localEntityId != null && contentDigest != null && recordVersion != null &&
                lastPackageId != null && isDeleted != null && metadataJson != null &&
                updatedAtMillis != null
            ) {
                AdxEntityMappingEntity(
                    syncUuid = syncUuid,
                    sourceApp = sourceApp,
                    entityType = entityType,
                    localTable = localTable,
                    localEntityId = localEntityId,
                    secondaryLocalId = secondaryLocalId,
                    contentDigest = contentDigest,
                    recordVersion = recordVersion,
                    lastChangeId = lastChangeId,
                    lastPackageId = lastPackageId,
                    isDeleted = isDeleted,
                    metadataJson = metadataJson,
                    updatedAtMillis = updatedAtMillis
                )
            } else null
        }

        val adxConflicts = obj.parseEntityList("adxConflicts", errors) { c, ctx ->
            val id = c.reqString("id", ctx, errors)
            val packageId = c.reqString("packageId", ctx, errors)
            val changeId = c.optString("changeId", ctx, errors)
            val syncUuid = c.reqString("syncUuid", ctx, errors)
            val entityType = c.reqString("entityType", ctx, errors)
            val conflictCode = c.reqString("conflictCode", ctx, errors)
            val reason = c.reqString("reason", ctx, errors)
            val resolutionStatus = c.reqString("resolutionStatus", ctx, errors)
            val createdAtMillis = c.reqLong("createdAtMillis", ctx, errors)
            if (id != null && packageId != null && syncUuid != null && entityType != null &&
                conflictCode != null && reason != null && resolutionStatus != null &&
                createdAtMillis != null
            ) {
                AdxConflictEntity(
                    id = id,
                    packageId = packageId,
                    changeId = changeId,
                    syncUuid = syncUuid,
                    entityType = entityType,
                    conflictCode = conflictCode,
                    reason = reason,
                    resolutionStatus = resolutionStatus,
                    createdAtMillis = createdAtMillis
                )
            } else null
        }

        val adxReceiptHistory = obj.parseEntityList("adxReceiptHistory", errors) { r, ctx ->
            val receiptId = r.reqString("receiptId", ctx, errors)
            val packageId = r.reqString("packageId", ctx, errors)
            val sourceApp = r.reqString("sourceApp", ctx, errors)
            val destinationApp = r.reqString("destinationApp", ctx, errors)
            val protocolVersion = r.reqString("protocolVersion", ctx, errors)
            val syncType = r.reqString("syncType", ctx, errors)
            val overallStatus = r.reqString("overallStatus", ctx, errors)
            val confirmedCursor = r.optString("confirmedCursor", ctx, errors)
            val packageDigest = r.reqString("packageDigest", ctx, errors)
            val receiptJson = r.reqString("receiptJson", ctx, errors)
            val signatureBase64 = r.reqString("signatureBase64", ctx, errors)
            val createdAtMillis = r.reqLong("createdAtMillis", ctx, errors)
            if (receiptId != null && packageId != null && sourceApp != null && destinationApp != null &&
                protocolVersion != null && syncType != null && overallStatus != null &&
                packageDigest != null && receiptJson != null && signatureBase64 != null &&
                createdAtMillis != null
            ) {
                AdxReceiptHistoryEntity(
                    receiptId = receiptId,
                    packageId = packageId,
                    sourceApp = sourceApp,
                    destinationApp = destinationApp,
                    protocolVersion = protocolVersion,
                    syncType = syncType,
                    overallStatus = overallStatus,
                    confirmedCursor = confirmedCursor,
                    packageDigest = packageDigest,
                    receiptJson = receiptJson,
                    signatureBase64 = signatureBase64,
                    createdAtMillis = createdAtMillis
                )
            } else null
        }

        val adxAttachments = obj.parseEntityList("adxAttachments", errors) { a, ctx ->
            val attachmentId = a.reqString("attachmentId", ctx, errors)
            val relatedSyncUuid = a.reqString("relatedSyncUuid", ctx, errors)
            val originalName = a.reqString("originalName", ctx, errors)
            val mimeType = a.reqString("mimeType", ctx, errors)
            val sizeBytes = a.reqLong("sizeBytes", ctx, errors)
            val sha256 = a.reqString("sha256", ctx, errors)
            val localPrivatePath = a.reqString("localPrivatePath", ctx, errors)
            val packageId = a.reqString("packageId", ctx, errors)
            val importedAtMillis = a.reqLong("importedAtMillis", ctx, errors)
            if (attachmentId != null && relatedSyncUuid != null && originalName != null &&
                mimeType != null && sizeBytes != null && sha256 != null &&
                localPrivatePath != null && packageId != null && importedAtMillis != null
            ) {
                AdxAttachmentEntity(
                    attachmentId = attachmentId,
                    relatedSyncUuid = relatedSyncUuid,
                    originalName = originalName,
                    mimeType = mimeType,
                    sizeBytes = sizeBytes,
                    sha256 = sha256.lowercase(),
                    localPrivatePath = localPrivatePath,
                    packageId = packageId,
                    importedAtMillis = importedAtMillis
                )
            } else null
        }

        val publicAdxPairing = when (val pairingNode = obj.entries["publicAdxPairing"]) {
            null, AdxJsonValue.Null -> null
            is AdxJsonValue.Obj -> {
                val ctx = "data.publicAdxPairing"
                val src = pairingNode.reqString("trustedSenderSourceApp", ctx, errors)
                val pub = pairingNode.reqString("trustedSenderPublicKeyBase64", ctx, errors)
                val fp = pairingNode.optString("trustedSenderFingerprint", ctx, errors)
                if (src != null && pub != null) {
                    VexFinBackupPublicAdxPairing(
                        trustedSenderSourceApp = src,
                        trustedSenderPublicKeyBase64 = pub,
                        trustedSenderFingerprint = fp
                    )
                } else null
            }
            else -> {
                errors.add("data.publicAdxPairing deve ser objeto JSON ou null.")
                null
            }
        }

        if (errors.isNotEmpty()) return null
        return VexFinBackupPayload(
            accounts = accounts,
            categories = categories,
            transactions = transactions,
            vehicles = vehicles,
            vehicleEvents = vehicleEvents,
            reimbursements = reimbursements,
            financialPeriods = financialPeriods,
            auditLogs = auditLogs,
            adxImportLogs = adxImportLogs,
            adxPackageHistory = adxPackageHistory,
            adxEntityMappings = adxEntityMappings,
            adxConflicts = adxConflicts,
            adxReceiptHistory = adxReceiptHistory,
            adxAttachments = adxAttachments,
            publicAdxPairing = publicAdxPairing
        )
    }

    // ---- STRICT TYPED JSON FIELD EXTRACTORS ----

    private fun <T> AdxJsonValue.Obj.parseEntityList(
        key: String,
        errors: MutableList<String>,
        mapper: (AdxJsonValue.Obj, String) -> T?
    ): List<T> {
        val arr = reqArray(key, "data", errors) ?: return emptyList()
        val result = mutableListOf<T>()
        arr.items.forEachIndexed { idx, elem ->
            val ctx = "data.$key[$idx]"
            val obj = elem as? AdxJsonValue.Obj
            if (obj == null) {
                errors.add("$ctx deve ser um objeto JSON.")
            } else {
                mapper(obj, ctx)?.let { result.add(it) }
            }
        }
        return result
    }

    private fun AdxJsonValue.Obj.reqObject(key: String, ctx: String, errors: MutableList<String>): AdxJsonValue.Obj? {
        val v = entries[key]
        if (v !is AdxJsonValue.Obj) {
            errors.add("Campo obrigatório '$ctx.$key' ausente ou não é objeto JSON.")
            return null
        }
        return v
    }

    private fun AdxJsonValue.Obj.reqArray(key: String, ctx: String, errors: MutableList<String>): AdxJsonValue.Arr? {
        val v = entries[key]
        if (v !is AdxJsonValue.Arr) {
            errors.add("Campo obrigatório '$ctx.$key' ausente ou não é array JSON.")
            return null
        }
        return v
    }

    private fun AdxJsonValue.Obj.reqString(key: String, ctx: String, errors: MutableList<String>): String? {
        val v = entries[key]
        if (v !is AdxJsonValue.Str) {
            errors.add("Campo obrigatório '$ctx.$key' ausente ou não é string.")
            return null
        }
        return v.value
    }

    private fun AdxJsonValue.Obj.optString(key: String, ctx: String, errors: MutableList<String>): String? {
        return when (val v = entries[key]) {
            null, AdxJsonValue.Null -> null
            is AdxJsonValue.Str -> v.value
            else -> {
                errors.add("Campo opcional '$ctx.$key' deve ser string ou null.")
                null
            }
        }
    }

    private fun AdxJsonValue.Obj.reqBool(key: String, ctx: String, errors: MutableList<String>): Boolean? {
        val v = entries[key]
        if (v !is AdxJsonValue.Bool) {
            errors.add("Campo obrigatório '$ctx.$key' ausente ou não é booleano.")
            return null
        }
        return v.value
    }

    private fun AdxJsonValue.Obj.reqLong(key: String, ctx: String, errors: MutableList<String>): Long? {
        val v = entries[key]
        if (v !is AdxJsonValue.Num) {
            errors.add("Campo obrigatório '$ctx.$key' ausente ou não é número inteiro.")
            return null
        }
        return try {
            v.raw.toLongOrNull() ?: BigDecimal(v.raw).longValueExact()
        } catch (_: Exception) {
            errors.add("Campo '$ctx.$key' não é um inteiro Long válido: '${v.raw}'.")
            null
        }
    }

    private fun AdxJsonValue.Obj.optLong(key: String, ctx: String, errors: MutableList<String>): Long? {
        return when (val v = entries[key]) {
            null, AdxJsonValue.Null -> null
            is AdxJsonValue.Num -> try {
                v.raw.toLongOrNull() ?: BigDecimal(v.raw).longValueExact()
            } catch (_: Exception) {
                errors.add("Campo '$ctx.$key' não é um inteiro Long válido: '${v.raw}'.")
                null
            }
            else -> {
                errors.add("Campo opcional '$ctx.$key' deve ser número inteiro ou null.")
                null
            }
        }
    }

    private fun AdxJsonValue.Obj.reqInt(key: String, ctx: String, errors: MutableList<String>): Int? {
        val longVal = reqLong(key, ctx, errors) ?: return null
        if (longVal < Int.MIN_VALUE || longVal > Int.MAX_VALUE) {
            errors.add("Campo '$ctx.$key' fora do intervalo Int: $longVal.")
            return null
        }
        return longVal.toInt()
    }

    private fun AdxJsonValue.Obj.optInt(key: String, ctx: String, errors: MutableList<String>): Int? {
        val longVal = optLong(key, ctx, errors) ?: return null
        if (longVal < Int.MIN_VALUE || longVal > Int.MAX_VALUE) {
            errors.add("Campo '$ctx.$key' fora do intervalo Int: $longVal.")
            return null
        }
        return longVal.toInt()
    }

    private fun AdxJsonValue.Obj.reqDouble(key: String, ctx: String, errors: MutableList<String>): Double? {
        val v = entries[key]
        if (v !is AdxJsonValue.Num) {
            errors.add("Campo obrigatório '$ctx.$key' ausente ou não é número.")
            return null
        }
        val d = v.raw.toDoubleOrNull()
        if (d == null || !d.isFinite()) {
            errors.add("Campo '$ctx.$key' não é um número finito válido: '${v.raw}'.")
            return null
        }
        return d
    }

    private inline fun <reified E : Enum<E>> AdxJsonValue.Obj.reqEnum(
        key: String,
        ctx: String,
        errors: MutableList<String>
    ): E? {
        val raw = reqString(key, ctx, errors) ?: return null
        return enumValues<E>().firstOrNull { it.name == raw } ?: run {
            errors.add("Enum desconhecido em '$ctx.$key': '$raw'.")
            null
        }
    }

    private inline fun <reified E : Enum<E>> AdxJsonValue.Obj.optEnum(
        key: String,
        ctx: String,
        errors: MutableList<String>
    ): E? {
        val raw = optString(key, ctx, errors) ?: return null
        return enumValues<E>().firstOrNull { it.name == raw } ?: run {
            errors.add("Enum desconhecido em '$ctx.$key': '$raw'.")
            null
        }
    }
}
