package com.example.domain.backup

import com.example.data.local.VexFinDatabase
import com.example.integration.adx.AdxCryptoSecurity
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.UUID

/**
 * Parameter specifying which mandatory audit checks must execute.
 * Exposed for testing Cuidado #7 (an omitted mandatory check MUST yield NOT_COMPLETED).
 */
enum class MandatoryAuditStep {
    ARCHIVE_STREAM_AND_SIZE,
    CRYPTO_AND_INTEGRITY,
    MANIFEST_AND_SCHEMA,
    TABLE_COVERAGE_AND_COUNTS,
    RELATIONAL_AND_DOMAIN_CONSISTENCY,
    ATTACHMENTS_VERIFICATION,
    ISOLATED_RESTORE_SIMULATION,
    CONCURRENCY_DRIFT_CHECK
}

/**
 * Completely isolated post-backup auditor.
 * Operates exclusively on the actual persisted/reopened ".vexfin" bytes/file/stream
 * and NEVER mutates the live Room database or external user files.
 */
object VexFinBackupAuditor {

    private val EXPECTED_TABLE_NAMES = listOf(
        "accounts",
        "categories",
        "transactions",
        "vehicles",
        "vehicle_events",
        "reimbursements",
        "financial_periods",
        "audit_logs",
        "adx_import_logs",
        "adx_package_history",
        "adx_entity_mappings",
        "adx_conflicts",
        "adx_receipt_history",
        "adx_attachments"
    )

    fun auditFile(
        file: File,
        backupType: BackupCopyKind,
        copyId: String,
        expectedArchiveSha256: String?,
        expectedRootSha256: String?,
        expectedSizeBytes: Long?,
        expectedSnapshotCounts: VexFinBackupTableCounts?,
        revisionAtStart: Long,
        revisionAtFinish: Long,
        executedAtMillis: Long = System.currentTimeMillis(),
        skippedStepsForTest: Set<MandatoryAuditStep> = emptySet()
    ): BackupAuditReport {
        if (!file.exists() || !file.isFile) {
            return buildFailureBeforeDecode(
                backupType = backupType,
                copyId = copyId,
                fileName = file.name,
                archiveSizeBytes = 0L,
                archiveSha256 = expectedArchiveSha256.orEmpty(),
                rootSha256 = expectedRootSha256.orEmpty(),
                revisionAtStart = revisionAtStart,
                revisionAtFinish = revisionAtFinish,
                executedAtMillis = executedAtMillis,
                errorDetail = "Arquivo de backup não encontrado para auditoria: '${file.name}'."
            )
        }
        val actualLength = file.length()
        return FileInputStream(file).use { fis ->
            auditStream(
                inputStream = fis,
                fileName = file.name,
                actualWrittenSizeBytes = actualLength,
                backupType = backupType,
                copyId = copyId,
                expectedArchiveSha256 = expectedArchiveSha256,
                expectedRootSha256 = expectedRootSha256,
                expectedSizeBytes = expectedSizeBytes,
                expectedSnapshotCounts = expectedSnapshotCounts,
                revisionAtStart = revisionAtStart,
                revisionAtFinish = revisionAtFinish,
                executedAtMillis = executedAtMillis,
                skippedStepsForTest = skippedStepsForTest
            )
        }
    }

    fun auditBytes(
        archiveBytes: ByteArray,
        fileName: String,
        backupType: BackupCopyKind,
        copyId: String,
        expectedArchiveSha256: String?,
        expectedRootSha256: String?,
        expectedSizeBytes: Long?,
        expectedSnapshotCounts: VexFinBackupTableCounts?,
        revisionAtStart: Long,
        revisionAtFinish: Long,
        executedAtMillis: Long = System.currentTimeMillis(),
        skippedStepsForTest: Set<MandatoryAuditStep> = emptySet()
    ): BackupAuditReport = auditStream(
        inputStream = ByteArrayInputStream(archiveBytes),
        fileName = fileName,
        actualWrittenSizeBytes = archiveBytes.size.toLong(),
        backupType = backupType,
        copyId = copyId,
        expectedArchiveSha256 = expectedArchiveSha256,
        expectedRootSha256 = expectedRootSha256,
        expectedSizeBytes = expectedSizeBytes,
        expectedSnapshotCounts = expectedSnapshotCounts,
        revisionAtStart = revisionAtStart,
        revisionAtFinish = revisionAtFinish,
        executedAtMillis = executedAtMillis,
        skippedStepsForTest = skippedStepsForTest
    )

    fun auditStream(
        inputStream: InputStream,
        fileName: String,
        actualWrittenSizeBytes: Long?,
        backupType: BackupCopyKind,
        copyId: String,
        expectedArchiveSha256: String?,
        expectedRootSha256: String?,
        expectedSizeBytes: Long?,
        expectedSnapshotCounts: VexFinBackupTableCounts?,
        revisionAtStart: Long,
        revisionAtFinish: Long,
        executedAtMillis: Long = System.currentTimeMillis(),
        skippedStepsForTest: Set<MandatoryAuditStep> = emptySet()
    ): BackupAuditReport {
        val auditId = "AUD-${UUID.randomUUID().toString().take(8).uppercase()}"
        val checks = mutableListOf<BackupAuditCheckItem>()
        val warnings = mutableListOf<String>()
        val failures = mutableListOf<String>()

        // Read bounded raw stream so we check actual size + truncation + exact bytes
        val rawBytes = try {
            inputStream.readBytes()
        } catch (t: Throwable) {
            return buildFailureBeforeDecode(
                auditId = auditId,
                backupType = backupType,
                copyId = copyId,
                fileName = fileName,
                archiveSizeBytes = actualWrittenSizeBytes ?: 0L,
                archiveSha256 = expectedArchiveSha256.orEmpty(),
                rootSha256 = expectedRootSha256.orEmpty(),
                revisionAtStart = revisionAtStart,
                revisionAtFinish = revisionAtFinish,
                executedAtMillis = executedAtMillis,
                errorDetail = "Falha de leitura na reabertura do backup para auditoria: ${t.message ?: "erro de I/O"}"
            )
        }

        val resolvedSize = actualWrittenSizeBytes ?: rawBytes.size.toLong()

        // STEP 1: Archive stream & size non-truncation
        if (MandatoryAuditStep.ARCHIVE_STREAM_AND_SIZE in skippedStepsForTest) {
            checks.add(notExecutedCheck("archive_stream", "Leitura e integridade de tamanho", "Arquivo"))
        } else {
            val sizeMismatch = when {
                rawBytes.isEmpty() -> "Arquivo vazio (0 bytes) após gravação."
                expectedSizeBytes != null && rawBytes.size.toLong() != expectedSizeBytes ->
                    "Arquivo truncado ou divergente: lido=${rawBytes.size} bytes, esperado=$expectedSizeBytes bytes."
                actualWrittenSizeBytes != null && rawBytes.size.toLong() != actualWrittenSizeBytes ->
                    "Tamanho reaberto (${rawBytes.size} bytes) diverge do tamanho reportado ($actualWrittenSizeBytes bytes)."
                else -> null
            }
            if (sizeMismatch != null) {
                failures.add(sizeMismatch)
                checks.add(failCheck("archive_stream", "Leitura e integridade de tamanho", "Arquivo", sizeMismatch))
            } else {
                checks.add(
                    okCheck(
                        "archive_stream",
                        "Leitura e integridade de tamanho",
                        "Arquivo",
                        "Reabertura validada com ${rawBytes.size} bytes sem truncamento."
                    )
                )
            }
        }

        // STEP 2: Full codec decode & cryptographic SHA-256 verification
        val validationResult = VexFinBackupCodec.decodeAndValidate(rawBytes)
        val computedRawSha256 = if (rawBytes.isNotEmpty()) AdxCryptoSecurity.sha256Hex(rawBytes) else ""

        if (MandatoryAuditStep.CRYPTO_AND_INTEGRITY in skippedStepsForTest) {
            checks.add(notExecutedCheck("crypto_integrity", "Assinatura SHA-256 e Root Hash", "Criptografia"))
        } else {
            when (validationResult) {
                is VexFinBackupValidationResult.Invalid -> {
                    val detail = validationResult.errors.joinToString("; ")
                    failures.add(detail)
                    checks.add(failCheck("crypto_integrity", "Assinatura SHA-256 e Root Hash", "Criptografia", detail))
                }
                is VexFinBackupValidationResult.Valid -> {
                    val parsed = validationResult.backup
                    val cryptoErrors = mutableListOf<String>()
                    if (expectedArchiveSha256 != null &&
                        !computedRawSha256.equals(expectedArchiveSha256, ignoreCase = true)
                    ) {
                        cryptoErrors.add("SHA-256 do arquivo gravado diverge do snapshot gerado.")
                    }
                    if (expectedRootSha256 != null &&
                        !parsed.integrity.rootSha256.equals(expectedRootSha256, ignoreCase = true)
                    ) {
                        cryptoErrors.add("rootSha256 de integrity.json diverge do esperado.")
                    }
                    if (cryptoErrors.isEmpty()) {
                        checks.add(
                            okCheck(
                                "crypto_integrity",
                                "Assinatura SHA-256 e Root Hash",
                                "Criptografia",
                                "Todos os hashes por entrada, rootSha256 (${parsed.integrity.rootSha256.take(12)}...) e SHA-256 do arquivo conferem."
                            )
                        )
                    } else {
                        val msg = cryptoErrors.joinToString("; ")
                        failures.add(msg)
                        checks.add(failCheck("crypto_integrity", "Assinatura SHA-256 e Root Hash", "Criptografia", msg))
                    }
                }
            }
        }

        val parsedBackup = (validationResult as? VexFinBackupValidationResult.Valid)?.backup
        if (parsedBackup == null) {
            // Remaining checks couldn't inspect decoded payload safely -> mark explicitly NOT_EXECUTED or FAIL
            checks.add(notExecutedCheck("manifest_schema", "Manifesto e versão de esquema", "Metadados"))
            checks.add(notExecutedCheck("table_coverage", "Cobertura dinâmica das 14 tabelas Room v3", "Estrutura"))
            checks.add(notExecutedCheck("relational_consistency", "Integridade relacional, parcelas, veículos e ADX", "Consistência"))
            checks.add(notExecutedCheck("attachments_check", "Validação física e SHA-256 de anexos", "Anexos"))
            checks.add(notExecutedCheck("restore_simulation", "Simulação isolada de compatibilidade de restauração", "Restauração"))
            checks.add(notExecutedCheck("concurrency_drift", "Verificação de alterações concorrentes durante geração", "Concorrência"))

            val hasNotExecuted = checks.any { it.mandatory && !it.executed }
            val overall = if (failures.isNotEmpty() && !hasNotExecuted) {
                BackupAuditOverallStatus.REJECTED
            } else if (failures.isNotEmpty()) {
                BackupAuditOverallStatus.REJECTED
            } else {
                BackupAuditOverallStatus.NOT_COMPLETED
            }
            return BackupAuditReport(
                auditId = auditId,
                backupType = backupType,
                copyId = copyId,
                fileName = fileName,
                archiveSizeBytes = resolvedSize,
                archiveSha256 = computedRawSha256,
                rootSha256 = expectedRootSha256.orEmpty(),
                schemaVersion = VexFinBackupContract.SUPPORTED_SCHEMA_VERSION,
                formatVersion = VexFinBackupContract.FORMAT_VERSION,
                appVersion = "",
                revisionAtStart = revisionAtStart,
                revisionAtFinish = revisionAtFinish,
                concurrentMutationDetected = revisionAtFinish > revisionAtStart,
                executedAtMillis = executedAtMillis,
                overallStatus = overall,
                summaryMessage = failures.firstOrNull() ?: "Auditoria não concluída por falha estrutural no pacote.",
                checks = checks,
                tableChecks = emptyList(),
                attachmentCount = 0,
                verifiedAttachmentCount = 0,
                totalRecords = 0,
                warnings = warnings,
                failures = failures
            )
        }

        val manifest = parsedBackup.manifest
        val payload = parsedBackup.payload

        // STEP 3: Manifest & schema verification
        if (MandatoryAuditStep.MANIFEST_AND_SCHEMA in skippedStepsForTest) {
            checks.add(notExecutedCheck("manifest_schema", "Manifesto e versão de esquema", "Metadados"))
        } else {
            val schemaIssues = mutableListOf<String>()
            if (manifest.format != VexFinBackupContract.FORMAT_IDENTIFIER) {
                schemaIssues.add("Identificador de formato inválido: ${manifest.format}")
            }
            if (manifest.formatVersion != VexFinBackupContract.FORMAT_VERSION) {
                schemaIssues.add("Versão de formato não suportada: v${manifest.formatVersion}")
            }
            if (manifest.schemaVersion != VexFinBackupContract.SUPPORTED_SCHEMA_VERSION) {
                schemaIssues.add("Versão de esquema incompatível: v${manifest.schemaVersion}")
            }
            if (manifest.appVersion.isBlank()) {
                schemaIssues.add("appVersion ausente no manifesto.")
            }
            if (schemaIssues.isEmpty()) {
                checks.add(
                    okCheck(
                        "manifest_schema",
                        "Manifesto e versão de esquema",
                        "Metadados",
                        "Formato ${manifest.format} v${manifest.formatVersion}, esquema Room v${manifest.schemaVersion}, app ${manifest.appVersion}."
                    )
                )
            } else {
                val msg = schemaIssues.joinToString("; ")
                failures.add(msg)
                checks.add(failCheck("manifest_schema", "Manifesto e versão de esquema", "Metadados", msg))
            }
        }

        // STEP 4: Dynamic table coverage & counts vs live snapshot
        val tableChecks = buildDynamicTableChecks(
            backupCounts = payload.computeTableCounts(),
            expectedSnapshotCounts = expectedSnapshotCounts
        )
        if (MandatoryAuditStep.TABLE_COVERAGE_AND_COUNTS in skippedStepsForTest) {
            checks.add(notExecutedCheck("table_coverage", "Cobertura dinâmica das 14 tabelas Room v3", "Estrutura"))
        } else {
            val missingTables = tableChecks.filter { !it.matchesLiveSnapshot }
            if (missingTables.isEmpty()) {
                val expectedNote = if (expectedSnapshotCounts != null) {
                    " e idênticas ao snapshot ao vivo (${payload.computeTableCounts().totalRecords} registros)"
                } else {
                    " (${payload.computeTableCounts().totalRecords} registros)"
                }
                checks.add(
                    okCheck(
                        "table_coverage",
                        "Cobertura dinâmica das ${tableChecks.size} tabelas Room v3",
                        "Estrutura",
                        "Todas as ${tableChecks.size} tabelas presentes e conferidas$expectedNote."
                    )
                )
            } else {
                val msg = "Divergência de contagem nas tabelas: " + missingTables.joinToString(", ") {
                    "${it.tableName} (backup=${it.backupCount}, snapshot=${it.liveCount})"
                }
                failures.add(msg)
                checks.add(failCheck("table_coverage", "Cobertura dinâmica das tabelas", "Estrutura", msg))
            }
        }

        // STEP 5: Relational, installments, recurrences, vehicles, reimbursements & ADX deep checks
        if (MandatoryAuditStep.RELATIONAL_AND_DOMAIN_CONSISTENCY in skippedStepsForTest) {
            checks.add(notExecutedCheck("relational_consistency", "Integridade relacional, parcelas, veículos e ADX", "Consistência"))
        } else {
            val consistencyErrors = VexFinBackupCodec.validatePayloadConsistency(
                payload = payload,
                attachmentBinaries = parsedBackup.attachmentBinaries
            ).toMutableList()
            val domainWarnings = mutableListOf<String>()

            // Extra domain audit: verify installment group completeness & recurrence invariants
            val installmentGroups = payload.transactions
                .filter { it.installmentTotal > 1 && !it.installmentGroupId.isNullOrBlank() }
                .groupBy { it.installmentGroupId!! }
            installmentGroups.forEach { (groupId, groupItems) ->
                val expectedTotal = groupItems.first().installmentTotal
                if (groupItems.size < expectedTotal) {
                    domainWarnings.add(
                        "Grupo parcelado '$groupId' possui ${groupItems.size} de $expectedTotal parcelas (possível parcela cancelada/removida)."
                    )
                }
            }
            // Extra check: transactions linked to vehicle should point to valid vehicle & reimbursement linkage consistency
            val vehicleIds = payload.vehicles.mapTo(HashSet()) { it.id }
            val reimbIds = payload.reimbursements.mapTo(HashSet()) { it.id }
            payload.transactions.forEach { tx ->
                if (!tx.vehicleId.isNullOrBlank() && tx.vehicleId !in vehicleIds) {
                    consistencyErrors.add("Lançamento '${tx.id}' referencia veículo inexistente '${tx.vehicleId}'.")
                }
                if (!tx.reimbursementId.isNullOrBlank() && tx.reimbursementId !in reimbIds) {
                    consistencyErrors.add("Lançamento '${tx.id}' referencia reembolso inexistente '${tx.reimbursementId}'.")
                }
            }

            if (consistencyErrors.isNotEmpty()) {
                val msg = consistencyErrors.take(5).joinToString("; ")
                failures.addAll(consistencyErrors)
                checks.add(failCheck("relational_consistency", "Integridade relacional, parcelas, veículos e ADX", "Consistência", msg))
            } else if (domainWarnings.isNotEmpty()) {
                warnings.addAll(domainWarnings)
                checks.add(
                    alertCheck(
                        "relational_consistency",
                        "Integridade relacional, parcelas, veículos e ADX",
                        "Consistência",
                        domainWarnings.joinToString("; ")
                    )
                )
            } else {
                checks.add(
                    okCheck(
                        "relational_consistency",
                        "Integridade relacional, parcelas, veículos e ADX",
                        "Consistência",
                        "Chaves primárias, FKs, ${installmentGroups.size} grupo(s) parcelado(s), veículos, reembolsos e metadados ADX válidos."
                    )
                )
            }
        }

        // STEP 6: Attachments physical binaries verification
        var verifiedAttachments = 0
        if (MandatoryAuditStep.ATTACHMENTS_VERIFICATION in skippedStepsForTest) {
            checks.add(notExecutedCheck("attachments_check", "Validação física e SHA-256 de anexos", "Anexos"))
        } else {
            val attErrors = mutableListOf<String>()
            payload.adxAttachments.forEach { att ->
                val binary = parsedBackup.attachmentBinaries[att.attachmentId]
                if (binary == null) {
                    attErrors.add("Binário ausente no ZIP para anexo '${att.attachmentId}'.")
                } else {
                    val actualSha = AdxCryptoSecurity.sha256Hex(binary)
                    if (binary.size.toLong() != att.sizeBytes) {
                        attErrors.add("Tamanho divergente no anexo '${att.attachmentId}'.")
                    } else if (!actualSha.equals(att.sha256, ignoreCase = true)) {
                        attErrors.add("SHA-256 divergente no anexo '${att.attachmentId}'.")
                    } else {
                        verifiedAttachments++
                    }
                }
            }
            if (attErrors.isEmpty()) {
                checks.add(
                    okCheck(
                        "attachments_check",
                        "Validação física e SHA-256 de anexos",
                        "Anexos",
                        if (payload.adxAttachments.isEmpty()) {
                            "Nenhum anexo físico referenciado; zero órfãos no pacote."
                        } else {
                            "$verifiedAttachments/${payload.adxAttachments.size} anexo(s) verificados com tamanho e SHA-256 exatos."
                        }
                    )
                )
            } else {
                val msg = attErrors.joinToString("; ")
                failures.addAll(attErrors)
                checks.add(failCheck("attachments_check", "Validação física e SHA-256 de anexos", "Anexos", msg))
            }
        }

        // STEP 7: Isolated restore compatibility dry-run simulation (never touches live DB)
        if (MandatoryAuditStep.ISOLATED_RESTORE_SIMULATION in skippedStepsForTest) {
            checks.add(notExecutedCheck("restore_simulation", "Simulação isolada de compatibilidade de restauração", "Restauração"))
        } else {
            val simErrors = mutableListOf<String>()
            val simWarnings = mutableListOf<String>()
            val defaultCategories = VexFinDatabase.defaultStructuralCategories()
            val backupCatIds = payload.categories.mapTo(HashSet()) { it.id }
            val missingDefaults = defaultCategories.filter { it.id !in backupCatIds }
            val mergedCatIds = HashSet<String>()
            (payload.categories + missingDefaults).forEach { cat ->
                if (!mergedCatIds.add(cat.id)) {
                    simErrors.add("Conflito simulado de chave primária em categorias ao mesclar padrões: '${cat.id}'.")
                }
            }
            if (missingDefaults.isNotEmpty()) {
                simWarnings.add("${missingDefaults.size} categoria(s) estrutural(is) padrão serão completadas automaticamente na restauração.")
            }
            if (payload.computeTableCounts().totalRecords == 0) {
                simWarnings.add("Pacote válido porém sem registros financeiros ou cadastrais.")
            }
            if (simErrors.isNotEmpty()) {
                failures.addAll(simErrors)
                checks.add(failCheck("restore_simulation", "Simulação isolada de restauração", "Restauração", simErrors.joinToString("; ")))
            } else if (simWarnings.isNotEmpty()) {
                warnings.addAll(simWarnings)
                checks.add(alertCheck("restore_simulation", "Simulação isolada de restauração", "Restauração", simWarnings.joinToString(" ")))
            } else {
                checks.add(
                    okCheck(
                        "restore_simulation",
                        "Simulação isolada de restauração",
                        "Restauração",
                        "Simulação de restauração em memória aprovada sem conflitos de PK/FK ou esquema."
                    )
                )
            }
        }

        // STEP 8: Concurrency / revision drift check
        val concurrentMutationDetected = revisionAtFinish > revisionAtStart
        if (MandatoryAuditStep.CONCURRENCY_DRIFT_CHECK in skippedStepsForTest) {
            checks.add(notExecutedCheck("concurrency_drift", "Verificação de alterações concorrentes", "Concorrência"))
        } else {
            if (concurrentMutationDetected) {
                val note = if (backupType == BackupCopyKind.MANUAL_VEXFIN) {
                    "Alteração concorrente detectada durante a exportação (revisão exportada=$revisionAtStart, revisão atual=$revisionAtFinish). A pendência manual permanece ativa."
                } else {
                    "Alteração concorrente detectada durante a geração automática (revisão capturada=$revisionAtStart, atual=$revisionAtFinish). Nova execução pendente já agendada."
                }
                warnings.add(note)
                checks.add(alertCheck("concurrency_drift", "Verificação de alterações concorrentes", "Concorrência", note))
            } else {
                checks.add(
                    okCheck(
                        "concurrency_drift",
                        "Verificação de alterações concorrentes",
                        "Concorrência",
                        "Revisão consistente do início ao fim da operação (rev. $revisionAtStart)."
                    )
                )
            }
        }

        // Enforce Cuidado #7 strictly: any mandatory check with !executed -> NOT_COMPLETED
        val anyMandatoryNotExecuted = checks.any { it.mandatory && !it.executed }
        val anyFailure = checks.any { !it.passed && it.severity == BackupAuditSeverity.FAIL }
        val anyWarning = warnings.isNotEmpty() || checks.any { it.severity == BackupAuditSeverity.ALERT }

        val overallStatus = when {
            anyMandatoryNotExecuted -> BackupAuditOverallStatus.NOT_COMPLETED
            anyFailure -> BackupAuditOverallStatus.REJECTED
            anyWarning -> BackupAuditOverallStatus.APPROVED_WITH_WARNINGS
            else -> BackupAuditOverallStatus.APPROVED
        }

        val summaryMessage = when (overallStatus) {
            BackupAuditOverallStatus.APPROVED ->
                "Auditoria concluída e aprovada (${payload.computeTableCounts().totalRecords} registros, ${tableChecks.size} tabelas, SHA-256 íntegro)."
            BackupAuditOverallStatus.APPROVED_WITH_WARNINGS ->
                "Auditoria aprovada com alertas: ${warnings.firstOrNull() ?: "verifique os detalhes abaixo."}"
            BackupAuditOverallStatus.REJECTED ->
                "Auditoria reprovada: ${failures.firstOrNull() ?: "inconsistência detectada no arquivo."}"
            BackupAuditOverallStatus.NOT_COMPLETED ->
                "Auditoria não concluída: uma ou mais verificações obrigatórias não foram executadas."
        }

        return BackupAuditReport(
            auditId = auditId,
            backupType = backupType,
            copyId = copyId,
            fileName = fileName,
            archiveSizeBytes = resolvedSize,
            archiveSha256 = parsedBackup.archiveSha256,
            rootSha256 = parsedBackup.integrity.rootSha256,
            schemaVersion = manifest.schemaVersion,
            formatVersion = manifest.formatVersion,
            appVersion = manifest.appVersion,
            revisionAtStart = revisionAtStart,
            revisionAtFinish = revisionAtFinish,
            concurrentMutationDetected = concurrentMutationDetected,
            executedAtMillis = executedAtMillis,
            overallStatus = overallStatus,
            summaryMessage = summaryMessage,
            checks = checks,
            tableChecks = tableChecks,
            attachmentCount = payload.adxAttachments.size,
            verifiedAttachmentCount = verifiedAttachments,
            totalRecords = payload.computeTableCounts().totalRecords,
            warnings = warnings.distinct(),
            failures = failures.distinct()
        )
    }

    private fun buildDynamicTableChecks(
        backupCounts: VexFinBackupTableCounts,
        expectedSnapshotCounts: VexFinBackupTableCounts?
    ): List<BackupAuditTableCheck> {
        val countMap = mapOf(
            "accounts" to backupCounts.accounts,
            "categories" to backupCounts.categories,
            "transactions" to backupCounts.transactions,
            "vehicles" to backupCounts.vehicles,
            "vehicle_events" to backupCounts.vehicleEvents,
            "reimbursements" to backupCounts.reimbursements,
            "financial_periods" to backupCounts.financialPeriods,
            "audit_logs" to backupCounts.auditLogs,
            "adx_import_logs" to backupCounts.adxImportLogs,
            "adx_package_history" to backupCounts.adxPackageHistory,
            "adx_entity_mappings" to backupCounts.adxEntityMappings,
            "adx_conflicts" to backupCounts.adxConflicts,
            "adx_receipt_history" to backupCounts.adxReceiptHistory,
            "adx_attachments" to backupCounts.adxAttachments
        )
        val liveMap = expectedSnapshotCounts?.let {
            mapOf(
                "accounts" to it.accounts,
                "categories" to it.categories,
                "transactions" to it.transactions,
                "vehicles" to it.vehicles,
                "vehicle_events" to it.vehicleEvents,
                "reimbursements" to it.reimbursements,
                "financial_periods" to it.financialPeriods,
                "audit_logs" to it.auditLogs,
                "adx_import_logs" to it.adxImportLogs,
                "adx_package_history" to it.adxPackageHistory,
                "adx_entity_mappings" to it.adxEntityMappings,
                "adx_conflicts" to it.adxConflicts,
                "adx_receipt_history" to it.adxReceiptHistory,
                "adx_attachments" to it.adxAttachments
            )
        }
        return EXPECTED_TABLE_NAMES.map { tableName ->
            val bCount = countMap[tableName] ?: 0
            val lCount = liveMap?.get(tableName)
            BackupAuditTableCheck(
                tableName = tableName,
                liveCount = lCount,
                backupCount = bCount,
                matchesLiveSnapshot = lCount == null || bCount == lCount
            )
        }
    }

    private fun buildFailureBeforeDecode(
        auditId: String = "AUD-${UUID.randomUUID().toString().take(8).uppercase()}",
        backupType: BackupCopyKind,
        copyId: String,
        fileName: String,
        archiveSizeBytes: Long,
        archiveSha256: String,
        rootSha256: String,
        revisionAtStart: Long,
        revisionAtFinish: Long,
        executedAtMillis: Long,
        errorDetail: String
    ): BackupAuditReport = BackupAuditReport(
        auditId = auditId,
        backupType = backupType,
        copyId = copyId,
        fileName = fileName,
        archiveSizeBytes = archiveSizeBytes,
        archiveSha256 = archiveSha256,
        rootSha256 = rootSha256,
        schemaVersion = VexFinBackupContract.SUPPORTED_SCHEMA_VERSION,
        formatVersion = VexFinBackupContract.FORMAT_VERSION,
        appVersion = "",
        revisionAtStart = revisionAtStart,
        revisionAtFinish = revisionAtFinish,
        concurrentMutationDetected = revisionAtFinish > revisionAtStart,
        executedAtMillis = executedAtMillis,
        overallStatus = BackupAuditOverallStatus.REJECTED,
        summaryMessage = errorDetail,
        checks = listOf(
            failCheck("archive_stream", "Abertura e leitura do arquivo", "Arquivo", errorDetail),
            notExecutedCheck("crypto_integrity", "Assinatura SHA-256 e Root Hash", "Criptografia"),
            notExecutedCheck("manifest_schema", "Manifesto e versão de esquema", "Metadados"),
            notExecutedCheck("table_coverage", "Cobertura dinâmica das tabelas", "Estrutura"),
            notExecutedCheck("relational_consistency", "Integridade relacional e ADX", "Consistência"),
            notExecutedCheck("attachments_check", "Validação de anexos", "Anexos"),
            notExecutedCheck("restore_simulation", "Simulação isolada de restauração", "Restauração"),
            notExecutedCheck("concurrency_drift", "Verificação de alterações concorrentes", "Concorrência")
        ),
        tableChecks = emptyList(),
        attachmentCount = 0,
        verifiedAttachmentCount = 0,
        totalRecords = 0,
        failures = listOf(errorDetail)
    )

    private fun okCheck(id: String, title: String, category: String, detail: String) =
        BackupAuditCheckItem(
            id = id,
            title = title,
            category = category,
            mandatory = true,
            executed = true,
            passed = true,
            severity = BackupAuditSeverity.OK,
            detail = detail
        )

    private fun alertCheck(id: String, title: String, category: String, detail: String) =
        BackupAuditCheckItem(
            id = id,
            title = title,
            category = category,
            mandatory = true,
            executed = true,
            passed = true,
            severity = BackupAuditSeverity.ALERT,
            detail = detail
        )

    private fun failCheck(id: String, title: String, category: String, detail: String) =
        BackupAuditCheckItem(
            id = id,
            title = title,
            category = category,
            mandatory = true,
            executed = true,
            passed = false,
            severity = BackupAuditSeverity.FAIL,
            detail = detail
        )

    private fun notExecutedCheck(id: String, title: String, category: String) =
        BackupAuditCheckItem(
            id = id,
            title = title,
            category = category,
            mandatory = true,
            executed = false,
            passed = false,
            severity = BackupAuditSeverity.NOT_EXECUTED,
            detail = "Verificação obrigatória não executada."
        )
}
