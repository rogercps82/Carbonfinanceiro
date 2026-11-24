package com.example.integration.adx

import com.example.data.local.AccountDao
import com.example.data.local.AccountEntity
import com.example.data.local.AdxAttachmentEntity
import com.example.data.local.AdxConflictEntity
import com.example.data.local.AdxEntityMappingEntity
import com.example.data.local.AdxImportDao
import com.example.data.local.AdxImportLogEntity
import com.example.data.local.AdxPackageHistoryEntity
import com.example.data.local.AdxReceiverDao
import com.example.data.local.AdxReceiptHistoryEntity
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.PeriodDao
import com.example.data.local.ReimbursementDao
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionDao
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleDao
import com.example.data.local.VehicleEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.model.AccountType
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.SyncState
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.FinancialRulesEngine
import com.example.domain.rules.PeriodGuardResult
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID

/**
 * Full ADX 1.0 Receiver Engine invoked through [AdxIntegrationGateway].
 *
 * Implements:
 * - All 12 FINANCIAL_CORE entities mapped cleanly into VexFin's local domain model
 * - Zero double-counting across fuel/maintenance/toll vs financial_entries mirrors,
 *   batch toll aggregates (tollCost), revenue_entries vs revenue_payments, and reimbursements
 * - FULL (snapshot + active_uuids) and INCREMENTAL (ordered changeSequence + tombstones)
 * - Strict closed/reconciled period protection via FinancialRulesEngine
 * - PARTIAL_ACK with continuous cursor advancement (never skips over gaps/conflicts/rejections)
 * - Authenticated ECDSA P-256 ADX Receipt generation
 */
class AdxReceiverEngine(
    private val accountDao: AccountDao,
    private val transactionDao: TransactionDao,
    private val vehicleDao: VehicleDao,
    private val reimbursementDao: ReimbursementDao,
    private val periodDao: PeriodDao,
    private val auditLogDao: AuditLogDao,
    private val adxImportDao: AdxImportDao,
    private val adxReceiverDao: AdxReceiverDao,
    private val trustStore: AdxKeyTrustStore,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() }
) {

    companion object {
        private const val DEFAULT_ADX_ACCOUNT_ID = "acc_adx_autovex_default"
        private const val CAT_EXP_FUEL = "cat_exp_fuel"
        private const val CAT_EXP_MAINT = "cat_exp_maint"
        private const val CAT_EXP_TOLL = "cat_exp_toll"
        private const val CAT_EXP_VEHICLE_OP = "cat_exp_vehicle_op"
        private const val CAT_INC_SERVICES = "cat_inc_services"
        private const val CAT_INC_REIMB = "cat_inc_reimb"

        /**
         * Dependency processing order so parent entities (vehicles, batches, revenues, trips,
         * fuel/maintenance/tolls) are validated and mapped before dependent children
         * (financial_entries mirrors, revenue_payments, toll_reimbursement_history).
         */
        private val ENTITY_DEPENDENCY_ORDER = mapOf(
            "vehicles" to 1,
            "km_rate_configs" to 2,
            "maintenance_plans" to 3,
            "toll_import_batches" to 4,
            "fuel_entries" to 5,
            "maintenance_entries" to 6,
            "toll_entries" to 7,
            "trip_entries" to 8,
            "revenue_entries" to 9,
            "financial_entries" to 10,
            "revenue_payments" to 11,
            "toll_reimbursement_history" to 12
        )
    }

    suspend fun inspectAndDryRun(
        sourceFileName: String,
        packageBytes: ByteArray
    ): AdxDiagnosticPreview {
        return when (val outcome = AdxPackageReader.readAndValidateBytes(packageBytes, trustStore)) {
            is AdxPackageReader.ReadOutcome.FatalRejection -> AdxDiagnosticPreview(
                sourceFileName = sourceFileName,
                parsedPackage = null,
                dryRunReceipt = null,
                fatalErrors = outcome.errors
            )
            is AdxPackageReader.ReadOutcome.Parsed -> {
                val pkg = outcome.pkg
                val priorPkg = adxReceiverDao.findPackageById(pkg.manifest.packageId)
                val isReplay = priorPkg != null
                if (!pkg.isCryptographicallyValid) {
                    val rejectedReceipt = buildRejectedPackageReceipt(
                        pkg = pkg,
                        dryRun = true,
                        reason = pkg.structuralErrors.joinToString(" | ")
                    )
                    AdxDiagnosticPreview(
                        sourceFileName = sourceFileName,
                        parsedPackage = pkg,
                        dryRunReceipt = rejectedReceipt,
                        fatalErrors = pkg.structuralErrors,
                        isPackageReplay = isReplay
                    )
                } else {
                    val dryRunReceipt = processPackage(
                        pkg = pkg,
                        dryRun = true,
                        attachmentsPrivateDir = null
                    )
                    AdxDiagnosticPreview(
                        sourceFileName = sourceFileName,
                        parsedPackage = pkg,
                        dryRunReceipt = dryRunReceipt,
                        fatalErrors = emptyList(),
                        isPackageReplay = isReplay && priorPkg.overallStatus == AdxReceiptStatusV1.ACCEPTED.name
                    )
                }
            }
        }
    }

    suspend fun processPackage(
        pkg: AdxParsedPackageV1,
        dryRun: Boolean,
        attachmentsPrivateDir: File? = null
    ): AdxReceiptV1 {
        val now = System.currentTimeMillis()
        if (!pkg.isCryptographicallyValid) {
            return buildRejectedPackageReceipt(
                pkg = pkg,
                dryRun = dryRun,
                reason = pkg.structuralErrors.joinToString(" | ")
            )
        }

        // Package-level replay check: same packageId already fully accepted with same digest -> idempotent DUPLICATE
        val priorPackage = adxReceiverDao.findPackageById(pkg.manifest.packageId)
        if (priorPackage != null && priorPackage.packageDigest == pkg.integrity.rootDigest &&
            priorPackage.overallStatus == AdxReceiptStatusV1.ACCEPTED.name
        ) {
            val dupItems = pkg.entities.map { rec ->
                AdxReceiptItemConfirmationV1(
                    syncUuid = rec.syncUuid,
                    entityType = rec.entityType,
                    changeId = rec.changeId,
                    changeSequence = rec.changeSequence,
                    contentDigest = rec.contentDigest,
                    outcome = AdxReceiptItemOutcomeV1.DUPLICATE,
                    reason = "Pacote '${pkg.manifest.packageId}' já processado integralmente (proteção contra replay)."
                )
            } + pkg.tombstones.map { t ->
                AdxReceiptItemConfirmationV1(
                    syncUuid = t.syncUuid,
                    entityType = t.entityType,
                    changeId = t.changeId,
                    changeSequence = t.changeSequence,
                    contentDigest = AdxCryptoSecurity.sha256Hex("${t.syncUuid}:${t.deletedAtMillis}"),
                    outcome = AdxReceiptItemOutcomeV1.DUPLICATE,
                    reason = "Pacote '${pkg.manifest.packageId}' já processado integralmente (replay bloqueado).",
                    isTombstone = true
                )
            }
            return finalizeAndSignReceipt(
                pkg = pkg,
                now = now,
                dryRun = dryRun,
                confirmations = dupItems,
                attachmentsImported = 0,
                overrideStatus = AdxReceiptStatusV1.ACCEPTED,
                overrideCursor = priorPackage.confirmedCursor
            )
        }

        // Load current local VexFin state (preserving existing user records untouched)
        val existingMappings = adxReceiverDao.getAllMappingsOnce().associateBy { it.syncUuid }.toMutableMap()
        val existingPeriods = periodDao.getPeriodsOnce()
        val existingAccounts = accountDao.getActiveAccountsOnce().toMutableList()
        val existingVehicles = vehicleDao.getVehiclesOnce().associateBy { it.id }.toMutableMap()
        val existingTransactions = transactionDao.getAllOnce().associateBy { it.id }.toMutableMap()
        val existingVehicleEvents = vehicleDao.getVehicleEventsOnce().associateBy { it.id }.toMutableMap()
        val existingReimbursements = mutableMapOf<String, ReimbursementEntity>()

        // Ensure an active target account exists for imported financial movements (never fake balance)
        val targetAccountId = existingAccounts.firstOrNull { it.type == AccountType.CHECKING }?.id
            ?: existingAccounts.firstOrNull()?.id
            ?: DEFAULT_ADX_ACCOUNT_ID
        val needsDefaultAccount = existingAccounts.isEmpty()

        // Index incoming entities and link graph for UUID reference & mirror resolution
        val incomingByUuid = pkg.entities.associateBy { it.syncUuid }
        val knownUuids = HashSet<String>().apply {
            addAll(existingMappings.keys)
            addAll(incomingByUuid.keys)
        }

        // Identify mirrored financial_entries linked to fuel / maintenance / toll / trip KM reimbursement so we NEVER double-count
        val mirrorLinkByFinancialUuid = mutableMapOf<String, String>()
        val mirrorTargetTypes = setOf("fuel_entries", "maintenance_entries", "toll_entries", "trip_entries")
        pkg.links.forEach { link ->
            val isMirrorRel = link.relationType in setOf(
                "MIRRORS", "MIRRORS_EXPENSE", "MIRROR_OF", "FINANCIAL_MIRROR",
                "REPRESENTS_EVENT", "LINKED_EXPENSE", "REIMBURSES_TRIP", "MIRRORS_REIMBURSEMENT"
            )
            if (isMirrorRel) {
                if (link.sourceEntityType == "financial_entries" && link.targetEntityType in mirrorTargetTypes) {
                    mirrorLinkByFinancialUuid[link.sourceSyncUuid] = link.targetSyncUuid
                } else if (link.targetEntityType == "financial_entries" && link.sourceEntityType in mirrorTargetTypes) {
                    mirrorLinkByFinancialUuid[link.targetSyncUuid] = link.sourceSyncUuid
                }
            }
        }
        // Also register financial_entries explicitly referenced by trip_entries.kmReimbursement.linkedFinancialEntryUuid
        pkg.entities.filter { it.entityType == "trip_entries" }.forEach { tripRec ->
            val reimbObj = extractNestedKmReimbursementObject(tripRec.payload)
            val linkedFinUuid = extractLinkedFinancialEntryUuid(tripRec.payload, reimbObj)
            if (linkedFinUuid != null) {
                mirrorLinkByFinancialUuid[linkedFinUuid] = tripRec.syncUuid
            }
        }

        // Track batches that have individual toll_entries to block aggregate tollCost double counting
        val batchesWithIndividualTolls = pkg.entities
            .filter { it.entityType == "toll_entries" }
            .mapNotNull { it.payload.stringOrNull("tollBatchUuid") ?: it.payload.stringOrNull("batchUuid") }
            .toSet()

        // Index link graph for KM reimbursements, toll reimbursements, toll-trip associations, and historical KM rate configs
        val revenueKmTripMap = mutableMapOf<String, String>()
        val revenueDerivedTripMap = mutableMapOf<String, String>()
        val tripAssociatedTollsMap = mutableMapOf<String, MutableList<String>>()
        val revenueDirectTollMap = mutableMapOf<String, MutableList<String>>()
        val tripKmRateConfigMap = mutableMapOf<String, String>()

        pkg.links.forEach { link ->
            val rel = link.relationType.uppercase()
            if (rel in setOf("KM_REIMBURSEMENT_REVENUE", "REIMBURSES_TRIP")) {
                if (link.sourceEntityType == "trip_entries" && link.targetEntityType == "revenue_entries") {
                    revenueKmTripMap[link.targetSyncUuid] = link.sourceSyncUuid
                } else if (link.sourceEntityType == "revenue_entries" && link.targetEntityType == "trip_entries") {
                    revenueKmTripMap[link.sourceSyncUuid] = link.targetSyncUuid
                }
            } else if (rel in setOf("DERIVED_FROM_TRIP", "REIMBURSES_TOLL", "TOLL_REIMBURSEMENT_REVENUE")) {
                if (link.sourceEntityType == "revenue_entries" && link.targetEntityType == "trip_entries") {
                    revenueDerivedTripMap[link.sourceSyncUuid] = link.targetSyncUuid
                } else if (link.sourceEntityType == "trip_entries" && link.targetEntityType == "revenue_entries") {
                    revenueDerivedTripMap[link.targetSyncUuid] = link.sourceSyncUuid
                }
            }

            if (rel in setOf("USES_KM_RATE_CONFIG", "APPLIES_KM_RATE_CONFIG", "KM_RATE_CONFIG")) {
                if (link.sourceEntityType == "trip_entries" && link.targetEntityType == "km_rate_configs") {
                    tripKmRateConfigMap[link.sourceSyncUuid] = link.targetSyncUuid
                } else if (link.sourceEntityType == "km_rate_configs" && link.targetEntityType == "trip_entries") {
                    tripKmRateConfigMap[link.targetSyncUuid] = link.sourceSyncUuid
                }
            }

            if (rel in setOf("ASSOCIATED_WITH_TRIP", "TOLL_FOR_TRIP", "TRIP_TOLL")) {
                if (link.sourceEntityType == "toll_entries" && link.targetEntityType == "trip_entries") {
                    tripAssociatedTollsMap.getOrPut(link.targetSyncUuid) { mutableListOf() }.add(link.sourceSyncUuid)
                } else if (link.sourceEntityType == "trip_entries" && link.targetEntityType == "toll_entries") {
                    tripAssociatedTollsMap.getOrPut(link.sourceSyncUuid) { mutableListOf() }.add(link.targetSyncUuid)
                }
            }

            if (rel in setOf("REIMBURSES_TOLL", "TOLL_REIMBURSEMENT_REVENUE", "AUDITS_TOLL_ENTRY")) {
                if (link.sourceEntityType == "toll_entries" && link.targetEntityType == "revenue_entries") {
                    revenueDirectTollMap.getOrPut(link.targetSyncUuid) { mutableListOf() }.add(link.sourceSyncUuid)
                } else if (link.sourceEntityType == "revenue_entries" && link.targetEntityType == "toll_entries") {
                    revenueDirectTollMap.getOrPut(link.sourceSyncUuid) { mutableListOf() }.add(link.targetSyncUuid)
                }
            }
        }

        // Process entities in dependency order (then original changeSequence)
        val orderedEntities = pkg.entities.sortedWith(
            compareBy<AdxEntityRecordV1> { ENTITY_DEPENDENCY_ORDER[it.entityType] ?: 99 }
                .thenBy { it.changeSequence }
        )

        val confirmations = mutableListOf<AdxReceiptItemConfirmationV1>()
        val conflictsToPersist = mutableListOf<AdxConflictEntity>()

        // Create default account only once on commit if user had zero accounts
        if (!dryRun && needsDefaultAccount) {
            runInTransaction {
                accountDao.upsert(
                    AccountEntity(
                        id = DEFAULT_ADX_ACCOUNT_ID,
                        name = "Conta Importação ADX",
                        institution = "AUTOVEX ADX",
                        type = AccountType.CHECKING,
                        initialBalanceCents = 0L,
                        syncState = SyncState.SYNCED
                    )
                )
            }
        }

        for (record in orderedEntities) {
            val confirmation = processEntityRecord(
                record = record,
                pkg = pkg,
                dryRun = dryRun,
                now = now,
                targetAccountId = targetAccountId,
                knownUuids = knownUuids,
                incomingByUuid = incomingByUuid,
                existingMappings = existingMappings,
                existingPeriods = existingPeriods,
                existingVehicles = existingVehicles,
                existingTransactions = existingTransactions,
                existingVehicleEvents = existingVehicleEvents,
                existingReimbursements = existingReimbursements,
                mirrorLinkByFinancialUuid = mirrorLinkByFinancialUuid,
                batchesWithIndividualTolls = batchesWithIndividualTolls,
                conflictsToPersist = conflictsToPersist,
                revenueKmTripMap = revenueKmTripMap,
                revenueDerivedTripMap = revenueDerivedTripMap,
                tripAssociatedTollsMap = tripAssociatedTollsMap,
                revenueDirectTollMap = revenueDirectTollMap,
                tripKmRateConfigMap = tripKmRateConfigMap
            )
            confirmations.add(confirmation)
        }

        // Process explicit tombstones (only from deletions/tombstones.json; FULL never assumes deletion by absence)
        for (tombstone in pkg.tombstones) {
            val confirmation = processTombstone(
                tombstone = tombstone,
                pkg = pkg,
                dryRun = dryRun,
                now = now,
                existingMappings = existingMappings,
                existingPeriods = existingPeriods,
                existingTransactions = existingTransactions,
                existingReimbursements = existingReimbursements,
                conflictsToPersist = conflictsToPersist
            )
            confirmations.add(confirmation)
        }

        // Persist validated attachments linked strictly to recognized syncUuids (never turned into expenses!)
        var attachmentsImported = 0
        for (att in pkg.attachments) {
            val relatedRecognized = existingMappings.containsKey(att.relatedSyncUuid) ||
                incomingByUuid.containsKey(att.relatedSyncUuid)
            if (!relatedRecognized) continue
            if (!dryRun && attachmentsPrivateDir != null) {
                val blob = pkg.attachmentBlobs[att.attachmentId] ?: continue
                val entityDir = File(attachmentsPrivateDir, att.relatedSyncUuid)
                if (!entityDir.exists()) entityDir.mkdirs()
                val safeFileName = "${att.attachmentId}_${att.originalName.replace(Regex("[^a-zA-Z0-9._-]"), "_")}"
                val targetFile = File(entityDir, safeFileName).canonicalFile
                val rootCanonical = attachmentsPrivateDir.canonicalFile
                if (!targetFile.path.startsWith(rootCanonical.path + File.separator)) continue
                FileOutputStream(targetFile).use { fos ->
                    fos.write(blob)
                    fos.flush()
                }
                adxReceiverDao.upsertAttachment(
                    AdxAttachmentEntity(
                        attachmentId = att.attachmentId,
                        relatedSyncUuid = att.relatedSyncUuid,
                        originalName = att.originalName,
                        mimeType = att.mimeType,
                        sizeBytes = att.sizeBytes,
                        sha256 = att.sha256,
                        localPrivatePath = targetFile.absolutePath,
                        packageId = pkg.manifest.packageId,
                        importedAtMillis = now
                    )
                )
            }
            attachmentsImported++
        }

        // Sort confirmations by original changeSequence for deterministic continuous cursor evaluation
        val orderedConfirmations = confirmations.sortedBy { it.changeSequence }
        val receipt = finalizeAndSignReceipt(
            pkg = pkg,
            now = now,
            dryRun = dryRun,
            confirmations = orderedConfirmations,
            attachmentsImported = attachmentsImported
        )

        if (!dryRun) {
            runInTransaction {
                conflictsToPersist.forEach { adxReceiverDao.upsertConflict(it) }
                adxReceiverDao.upsertPackageHistory(
                    AdxPackageHistoryEntity(
                        packageId = pkg.manifest.packageId,
                        sourceApp = pkg.manifest.sourceApp,
                        protocolVersion = pkg.manifest.protocolVersion,
                        syncType = pkg.manifest.syncType.name,
                        profile = pkg.manifest.profile,
                        packageDigest = pkg.integrity.rootDigest,
                        overallStatus = receipt.overallStatus.name,
                        confirmedCursor = receipt.confirmedCursor,
                        acceptedCount = receipt.importedCount,
                        updatedCount = receipt.updatedCount,
                        duplicateCount = receipt.duplicateCount,
                        deletedCount = receipt.deletedCount,
                        rejectedCount = receipt.rejectedCount,
                        conflictCount = receipt.conflictCount,
                        processedAtMillis = now
                    )
                )
                adxReceiverDao.upsertReceipt(
                    AdxReceiptHistoryEntity(
                        receiptId = receipt.receiptId,
                        packageId = receipt.packageId,
                        sourceApp = receipt.originApp,
                        destinationApp = receipt.destinationApp,
                        protocolVersion = receipt.protocolVersion,
                        syncType = receipt.syncType.name,
                        overallStatus = receipt.overallStatus.name,
                        confirmedCursor = receipt.confirmedCursor,
                        packageDigest = receipt.packageDigest,
                        receiptJson = receipt.toCanonicalJson(includeSignature = true),
                        signatureBase64 = receipt.signatureBase64,
                        createdAtMillis = now
                    )
                )
                auditLogDao.insert(
                    AuditLogEntity(
                        entityType = "ADX_1_0_PACKAGE",
                        entityId = pkg.manifest.packageId,
                        action = receipt.overallStatus.name,
                        summary = "ADX ${pkg.manifest.syncType.name} ${pkg.manifest.packageId}: ${receipt.importedCount} novos, ${receipt.updatedCount} atualizados, ${receipt.duplicateCount} duplicados, ${receipt.deletedCount} tombstones, ${receipt.conflictCount} conflitos, ${receipt.rejectedCount} rejeitados.",
                        actor = pkg.manifest.sourceApp,
                        timestampMillis = now
                    )
                )
            }
        }

        return receipt
    }

    private suspend fun processEntityRecord(
        record: AdxEntityRecordV1,
        pkg: AdxParsedPackageV1,
        dryRun: Boolean,
        now: Long,
        targetAccountId: String,
        knownUuids: Set<String>,
        incomingByUuid: Map<String, AdxEntityRecordV1>,
        existingMappings: MutableMap<String, AdxEntityMappingEntity>,
        existingPeriods: List<com.example.data.local.FinancialPeriodEntity>,
        existingVehicles: MutableMap<String, VehicleEntity>,
        existingTransactions: MutableMap<String, TransactionEntity>,
        existingVehicleEvents: MutableMap<String, VehicleEventEntity>,
        existingReimbursements: MutableMap<String, ReimbursementEntity>,
        mirrorLinkByFinancialUuid: Map<String, String>,
        batchesWithIndividualTolls: Set<String>,
        conflictsToPersist: MutableList<AdxConflictEntity>,
        revenueKmTripMap: Map<String, String>,
        revenueDerivedTripMap: Map<String, String>,
        tripAssociatedTollsMap: Map<String, List<String>>,
        revenueDirectTollMap: Map<String, List<String>>,
        tripKmRateConfigMap: Map<String, String>
    ): AdxReceiptItemConfirmationV1 {
        val payload = record.payload

        // 1. Idempotency & version check by syncUuid + changeId + contentDigest
        val prior = existingMappings[record.syncUuid]
        if (prior != null) {
            if (prior.contentDigest == record.contentDigest && !prior.isDeleted) {
                return AdxReceiptItemConfirmationV1(
                    syncUuid = record.syncUuid,
                    entityType = record.entityType,
                    changeId = record.changeId,
                    changeSequence = record.changeSequence,
                    contentDigest = record.contentDigest,
                    outcome = AdxReceiptItemOutcomeV1.DUPLICATE,
                    reason = "Registro idêntico já importado (syncUuid + digest inalterado).",
                    localEntityId = prior.localEntityId
                )
            }
            if (record.recordVersion < prior.recordVersion) {
                return AdxReceiptItemConfirmationV1(
                    syncUuid = record.syncUuid,
                    entityType = record.entityType,
                    changeId = record.changeId,
                    changeSequence = record.changeSequence,
                    contentDigest = record.contentDigest,
                    outcome = AdxReceiptItemOutcomeV1.SUPERSEDED,
                    reason = "Versão recebida (${record.recordVersion}) é anterior à versão local (${prior.recordVersion}).",
                    localEntityId = prior.localEntityId
                )
            }
        }

        // 2. Validate UUID foreign references (strictly RFC 4122 lowercase UUIDs, never Long IDs)
        val refError = validateForeignUuidReferences(record, knownUuids)
        if (refError != null) {
            return AdxReceiptItemConfirmationV1(
                syncUuid = record.syncUuid,
                entityType = record.entityType,
                changeId = record.changeId,
                changeSequence = record.changeSequence,
                contentDigest = record.contentDigest,
                outcome = AdxReceiptItemOutcomeV1.REJECTED,
                reason = refError
            )
        }

        // 3. Closed/reconciled period protection for dated financial events (including trip reimbursement receipt dates & existing linked transactions)
        val eventDateMillis = extractEventDateMillis(payload, now)
        if (record.entityType !in setOf("vehicles", "km_rate_configs", "maintenance_plans", "toll_import_batches")) {
            val datesToProtect = linkedSetOf(eventDateMillis)
            if (record.entityType == "trip_entries") {
                val reimbObj = extractNestedKmReimbursementObject(payload)
                extractReceivedAtMillis(payload, reimbObj)?.let { datesToProtect.add(it) }
                val priorReimbId = prior?.secondaryLocalId ?: "reimb_adx_${record.syncUuid}"
                val priorReimb = existingReimbursements[priorReimbId] ?: reimbursementDao.getById(priorReimbId)
                val existingTxId = priorReimb?.linkedCashFlowTransactionId ?: "tx_km_reimb_${record.syncUuid}"
                val existingLinkedTx = existingTransactions[existingTxId] ?: transactionDao.getById(existingTxId)
                existingLinkedTx?.let { datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(it)) }
            }
            for (targetDate in datesToProtect) {
                val guard = FinancialRulesEngine.checkPeriodProtection(
                    targetDateMillis = targetDate,
                    periods = existingPeriods,
                    manualOverrideApproved = false
                )
                if (guard is PeriodGuardResult.RequiresManualResolution) {
                    conflictsToPersist.add(
                        AdxConflictEntity(
                            packageId = pkg.manifest.packageId,
                            changeId = record.changeId,
                            syncUuid = record.syncUuid,
                            entityType = record.entityType,
                            conflictCode = "CLOSED_PERIOD_CONFLICT",
                            reason = guard.reason,
                            createdAtMillis = now
                        )
                    )
                    return AdxReceiptItemConfirmationV1(
                        syncUuid = record.syncUuid,
                        entityType = record.entityType,
                        changeId = record.changeId,
                        changeSequence = record.changeSequence,
                        contentDigest = record.contentDigest,
                        outcome = AdxReceiptItemOutcomeV1.CONFLICT,
                        reason = guard.reason,
                        localEntityId = prior?.localEntityId
                    )
                }
            }
        }

        // 4. Execute domain-specific mapping inside atomic unit (failure isolated per record!)
        return try {
            val isUpdate = prior != null
            val result = mapAndPersistEntity(
                record = record,
                prior = prior,
                pkg = pkg,
                dryRun = dryRun,
                now = now,
                eventDateMillis = eventDateMillis,
                targetAccountId = targetAccountId,
                existingMappings = existingMappings,
                existingVehicles = existingVehicles,
                existingTransactions = existingTransactions,
                existingVehicleEvents = existingVehicleEvents,
                existingReimbursements = existingReimbursements,
                mirrorLinkByFinancialUuid = mirrorLinkByFinancialUuid,
                batchesWithIndividualTolls = batchesWithIndividualTolls,
                incomingByUuid = incomingByUuid,
                revenueKmTripMap = revenueKmTripMap,
                revenueDerivedTripMap = revenueDerivedTripMap,
                tripAssociatedTollsMap = tripAssociatedTollsMap,
                revenueDirectTollMap = revenueDirectTollMap,
                tripKmRateConfigMap = tripKmRateConfigMap
            )
            result.copy(isUpdate = isUpdate && result.outcome == AdxReceiptItemOutcomeV1.ACCEPTED)
        } catch (e: Exception) {
            AdxReceiptItemConfirmationV1(
                syncUuid = record.syncUuid,
                entityType = record.entityType,
                changeId = record.changeId,
                changeSequence = record.changeSequence,
                contentDigest = record.contentDigest,
                outcome = AdxReceiptItemOutcomeV1.REJECTED,
                reason = "Falha atômica ao processar '${record.entityType}': ${e.message ?: "erro interno"}."
            )
        }
    }

    private suspend fun mapAndPersistEntity(
        record: AdxEntityRecordV1,
        prior: AdxEntityMappingEntity?,
        pkg: AdxParsedPackageV1,
        dryRun: Boolean,
        now: Long,
        eventDateMillis: Long,
        targetAccountId: String,
        existingMappings: MutableMap<String, AdxEntityMappingEntity>,
        existingVehicles: MutableMap<String, VehicleEntity>,
        existingTransactions: MutableMap<String, TransactionEntity>,
        existingVehicleEvents: MutableMap<String, VehicleEventEntity>,
        existingReimbursements: MutableMap<String, ReimbursementEntity>,
        mirrorLinkByFinancialUuid: Map<String, String>,
        batchesWithIndividualTolls: Set<String>,
        incomingByUuid: Map<String, AdxEntityRecordV1>,
        revenueKmTripMap: Map<String, String>,
        revenueDerivedTripMap: Map<String, String>,
        tripAssociatedTollsMap: Map<String, List<String>>,
        revenueDirectTollMap: Map<String, List<String>>,
        tripKmRateConfigMap: Map<String, String>
    ): AdxReceiptItemConfirmationV1 {
        val p = record.payload
        val canonicalMeta = AdxCanonicalJson.canonicalize(p)

        fun buildMapping(localTable: String, localId: String, secondaryId: String? = null) =
            AdxEntityMappingEntity(
                syncUuid = record.syncUuid,
                sourceApp = pkg.manifest.sourceApp,
                entityType = record.entityType,
                localTable = localTable,
                localEntityId = localId,
                secondaryLocalId = secondaryId,
                contentDigest = record.contentDigest,
                recordVersion = record.recordVersion,
                lastChangeId = record.changeId,
                lastPackageId = pkg.manifest.packageId,
                isDeleted = false,
                metadataJson = canonicalMeta,
                updatedAtMillis = now
            )

        when (record.entityType) {
            "vehicles" -> {
                val localId = prior?.localEntityId ?: record.syncUuid
                val rateCents = AdxCanonicalJson.parseMoneyToCents(
                    p,
                    centsKeys = listOf("reimbursementRatePerKmCents", "ratePerKmCents", "kmRateCents"),
                    decimalKeys = listOf("reimbursementRatePerKm", "ratePerKm", "kmRateBrl")
                ) ?: existingVehicles[localId]?.reimbursementRatePerKmCents ?: 145L
                val vehicle = VehicleEntity(
                    id = localId,
                    name = p.stringOrNull("name") ?: p.stringOrNull("model") ?: "Veículo AUTOVEX",
                    plate = p.stringOrNull("plate").orEmpty().uppercase(),
                    odometerKm = p.decimalOrNull("odometerKm")?.toDouble() ?: 0.0,
                    reimbursementRatePerKmCents = rateCents.coerceAtLeast(0L),
                    externalVehicleId = record.syncUuid,
                    updatedAtMillis = now
                )
                val mapping = buildMapping("vehicles", vehicle.id)
                commitAtomic(dryRun) {
                    vehicleDao.upsertVehicle(vehicle)
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, vehicle.id)
                }
                existingVehicles[vehicle.id] = vehicle
                existingMappings[record.syncUuid] = mapping
                return acceptedItem(record, vehicle.id, "Veículo '${vehicle.name}' sincronizado por UUID.")
            }

            "km_rate_configs" -> {
                val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
                val rateCents = parseKmRateCents(p)
                    ?: return rejectedItem(record, "km_rate_configs sem taxa monetária válida.")
                if (rateCents < 0L) return rejectedItem(record, "Taxa negativa inválida em km_rate_configs.")
                val mappedVehicleId = vehicleUuid?.takeIf { it.isNotBlank() }?.let { existingMappings[it]?.localEntityId ?: it }
                val updatedVeh = mappedVehicleId?.let { existingVehicles[it]?.copy(reimbursementRatePerKmCents = rateCents, updatedAtMillis = now) }
                val mapping = buildMapping("adx_metadata", record.syncUuid, updatedVeh?.id)
                commitAtomic(dryRun) {
                    updatedVeh?.let { vehicleDao.upsertVehicle(it) }
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, record.syncUuid)
                }
                updatedVeh?.let { existingVehicles[it.id] = it }
                existingMappings[record.syncUuid] = mapping
                return acceptedItem(record, record.syncUuid, "Configuração de taxa/km sincronizada ($rateCents centavos/km).")
            }

            "maintenance_plans" -> {
                val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
                val mappedVehicleId = vehicleUuid?.let { existingMappings[it]?.localEntityId ?: it }
                val mapping = buildMapping("adx_metadata", record.syncUuid, mappedVehicleId)
                commitAtomic(dryRun) {
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, record.syncUuid)
                }
                existingMappings[record.syncUuid] = mapping
                return acceptedItem(record, record.syncUuid, "Plano de manutenção sincronizado (sem gerar despesa indevida).")
            }

            "toll_import_batches" -> {
                val hasChildren = record.syncUuid in batchesWithIndividualTolls
                val mapping = buildMapping("adx_metadata", record.syncUuid)
                commitAtomic(dryRun) {
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, record.syncUuid)
                }
                existingMappings[record.syncUuid] = mapping
                val msg = if (hasChildren) {
                    "Lote de pedágios registrado (tollCost agregado ignorado para evitar dupla contagem com registros individuais)."
                } else {
                    "Lote de pedágios registrado como metadado de origem."
                }
                return acceptedItem(record, record.syncUuid, msg)
            }

            "fuel_entries" -> {
                val amountCents = AdxCanonicalJson.parseMoneyToCents(
                    p,
                    centsKeys = listOf("amountCents", "totalAmountCents", "total_amount_cents"),
                    decimalKeys = listOf("amountBrl", "totalAmount", "total_amount")
                ) ?: return rejectedItem(record, "Abastecimento sem valor monetário válido.")
                if (amountCents < 0L) return rejectedItem(record, "Valor negativo inválido em fuel_entries.")

                val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
                val vehicleId = resolveLocalVehicleId(vehicleUuid, existingMappings, existingVehicles)
                val liters = p.decimalOrNull("liters")?.toDouble() ?: 0.0
                val station = p.stringOrNull("fuelStation") ?: p.stringOrNull("stationName") ?: p.stringOrNull("description") ?: "Abastecimento AUTOVEX"

                val eventId = prior?.localEntityId ?: "ev_adx_${record.syncUuid}"
                val txId = prior?.secondaryLocalId ?: "tx_adx_${record.syncUuid}"
                val shouldCreateExpense = (p.boolOrNull("isFinancialExpense") ?: true) && amountCents > 0L

                val tx = if (shouldCreateExpense) {
                    TransactionEntity(
                        id = txId,
                        title = station,
                        notes = "Abastecimento ADX (${"%.2f".format(liters)} L) • UUID ${record.syncUuid}",
                        type = TransactionType.EXPENSE,
                        status = parseStatus(p, defaultStatus = TransactionStatus.SETTLED),
                        plannedAmountCents = amountCents,
                        effectiveAmountCents = if (parseStatus(p, TransactionStatus.SETTLED) == TransactionStatus.SETTLED) amountCents else 0L,
                        competencyDateMillis = eventDateMillis,
                        dueDateMillis = p.longOrNull("dueDateMillis") ?: eventDateMillis,
                        settlementDateMillis = if (parseStatus(p, TransactionStatus.SETTLED) == TransactionStatus.SETTLED) eventDateMillis else null,
                        categoryId = CAT_EXP_FUEL,
                        accountId = targetAccountId,
                        vehicleId = vehicleId,
                        vehicleCostType = VehicleCostType.FUEL,
                        externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                        externalRecordId = record.syncUuid,
                        syncState = SyncState.SYNCED,
                        syncVersion = record.recordVersion.toInt(),
                        updatedAtMillis = now
                    )
                } else null

                val event = VehicleEventEntity(
                    id = eventId,
                    vehicleId = vehicleId,
                    costType = VehicleCostType.FUEL,
                    tripMode = TripMode.PERSONAL,
                    description = station,
                    liters = liters,
                    totalAmountCents = amountCents,
                    eventDateMillis = eventDateMillis,
                    linkedTransactionId = tx?.id,
                    externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                    externalRecordId = record.syncUuid
                )
                val mapping = buildMapping("vehicle_events", event.id, tx?.id)
                commitAtomic(dryRun) {
                    tx?.let { transactionDao.upsert(it) }
                    vehicleDao.upsertEvent(event)
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, event.id)
                }
                tx?.let { existingTransactions[it.id] = it }
                existingVehicleEvents[event.id] = event
                existingMappings[record.syncUuid] = mapping
                return acceptedItem(record, event.id, "Abastecimento importado com vínculo financeiro único.")
            }

            "maintenance_entries" -> {
                val amountCents = AdxCanonicalJson.parseMoneyToCents(
                    p,
                    centsKeys = listOf("amountCents", "totalAmountCents", "costCents"),
                    decimalKeys = listOf("amountBrl", "totalAmount", "costBrl")
                ) ?: return rejectedItem(record, "Manutenção sem valor monetário válido.")
                if (amountCents < 0L) return rejectedItem(record, "Valor negativo inválido em maintenance_entries.")

                val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
                val vehicleId = resolveLocalVehicleId(vehicleUuid, existingMappings, existingVehicles)
                val desc = p.stringOrNull("description") ?: p.stringOrNull("serviceSummary") ?: "Manutenção AUTOVEX"

                val eventId = prior?.localEntityId ?: "ev_adx_${record.syncUuid}"
                val txId = prior?.secondaryLocalId ?: "tx_adx_${record.syncUuid}"
                val status = parseStatus(p, TransactionStatus.SETTLED)
                val tx = if (amountCents > 0L) {
                    TransactionEntity(
                        id = txId,
                        title = desc,
                        notes = "Manutenção ADX • UUID ${record.syncUuid}",
                        type = TransactionType.EXPENSE,
                        status = status,
                        plannedAmountCents = amountCents,
                        effectiveAmountCents = if (status == TransactionStatus.SETTLED) amountCents else 0L,
                        competencyDateMillis = eventDateMillis,
                        dueDateMillis = p.longOrNull("dueDateMillis") ?: eventDateMillis,
                        settlementDateMillis = if (status == TransactionStatus.SETTLED) eventDateMillis else null,
                        categoryId = CAT_EXP_MAINT,
                        accountId = targetAccountId,
                        vehicleId = vehicleId,
                        vehicleCostType = VehicleCostType.MAINTENANCE,
                        externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                        externalRecordId = record.syncUuid,
                        syncState = SyncState.SYNCED,
                        syncVersion = record.recordVersion.toInt(),
                        updatedAtMillis = now
                    )
                } else null

                val event = VehicleEventEntity(
                    id = eventId,
                    vehicleId = vehicleId,
                    costType = VehicleCostType.MAINTENANCE,
                    tripMode = TripMode.PERSONAL,
                    description = desc,
                    totalAmountCents = amountCents,
                    eventDateMillis = eventDateMillis,
                    linkedTransactionId = tx?.id,
                    externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                    externalRecordId = record.syncUuid
                )
                val mapping = buildMapping("vehicle_events", event.id, tx?.id)
                commitAtomic(dryRun) {
                    tx?.let { transactionDao.upsert(it) }
                    vehicleDao.upsertEvent(event)
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, event.id)
                }
                tx?.let { existingTransactions[it.id] = it }
                existingVehicleEvents[event.id] = event
                existingMappings[record.syncUuid] = mapping
                return acceptedItem(record, event.id, "Manutenção importada com vínculo financeiro único.")
            }

            "toll_entries" -> {
                val amountCents = parseTollAmountCents(p)
                    ?: return rejectedItem(record, "Pedágio sem valor monetário válido.")
                if (amountCents < 0L) return rejectedItem(record, "Valor negativo inválido em toll_entries.")

                val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
                val vehicleId = resolveLocalVehicleId(vehicleUuid, existingMappings, existingVehicles)
                val plaza = p.stringOrNull("plazaName") ?: p.stringOrNull("description") ?: "Pedágio AUTOVEX"
                val tollSource = p.stringOrNull("tollSource") ?: p.stringOrNull("originalTollSource") ?: "AUTOVEX"
                val batchUuid = p.stringOrNull("tollBatchUuid") ?: p.stringOrNull("batchUuid")

                val eventId = prior?.localEntityId ?: "ev_adx_${record.syncUuid}"
                val txId = prior?.secondaryLocalId ?: "tx_adx_${record.syncUuid}"
                val status = parseStatus(p, TransactionStatus.SETTLED)
                val tx = if (amountCents > 0L) {
                    TransactionEntity(
                        id = txId,
                        title = plaza,
                        notes = "Pedágio ADX ($tollSource)${batchUuid?.let { " • Lote $it" }.orEmpty()} • UUID ${record.syncUuid}",
                        type = TransactionType.EXPENSE,
                        status = status,
                        plannedAmountCents = amountCents,
                        effectiveAmountCents = if (status == TransactionStatus.SETTLED) amountCents else 0L,
                        competencyDateMillis = eventDateMillis,
                        dueDateMillis = p.longOrNull("dueDateMillis") ?: eventDateMillis,
                        settlementDateMillis = if (status == TransactionStatus.SETTLED) eventDateMillis else null,
                        categoryId = CAT_EXP_TOLL,
                        accountId = targetAccountId,
                        vehicleId = vehicleId,
                        vehicleCostType = VehicleCostType.TOLL,
                        externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                        externalRecordId = record.syncUuid,
                        syncState = SyncState.SYNCED,
                        syncVersion = record.recordVersion.toInt(),
                        updatedAtMillis = now
                    )
                } else null

                val event = VehicleEventEntity(
                    id = eventId,
                    vehicleId = vehicleId,
                    costType = VehicleCostType.TOLL,
                    tripMode = TripMode.PERSONAL,
                    description = plaza,
                    totalAmountCents = amountCents,
                    tollSource = tollSource,
                    eventDateMillis = eventDateMillis,
                    linkedTransactionId = tx?.id,
                    externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                    externalRecordId = record.syncUuid
                )
                val mapping = buildMapping("vehicle_events", event.id, tx?.id)
                commitAtomic(dryRun) {
                    tx?.let { transactionDao.upsert(it) }
                    vehicleDao.upsertEvent(event)
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, event.id)
                }
                tx?.let { existingTransactions[it.id] = it }
                existingVehicleEvents[event.id] = event
                existingMappings[record.syncUuid] = mapping
                return acceptedItem(record, event.id, "Pedágio importado sem duplicidade.")
            }

            "financial_entries" -> {
                // CRITICAL ANTI-DUPLICATION: Detect if this financial_entry mirrors an existing fuel/maintenance/toll/trip reimbursement entry
                val mirrorTargetUuid = mirrorLinkByFinancialUuid[record.syncUuid]
                    ?: p.stringOrNull("mirrorOfUuid")
                    ?: p.stringOrNull("sourceEntityUuid")
                    ?: p.stringOrNull("linkedFuelUuid")
                    ?: p.stringOrNull("linkedMaintenanceUuid")
                    ?: p.stringOrNull("linkedTollUuid")
                    ?: p.stringOrNull("linkedTripUuid")
                    ?: p.stringOrNull("tripEntryUuid")

                if (mirrorTargetUuid != null) {
                    val targetMapping = existingMappings[mirrorTargetUuid]
                    if (targetMapping != null) {
                        // Register mapping pointing to the SAME local transaction without creating a second expense/income!
                        val linkedTxId = if (targetMapping.entityType == "trip_entries") {
                            val tripReimbId = targetMapping.secondaryLocalId ?: "reimb_adx_${targetMapping.syncUuid}"
                            val tripReimb = existingReimbursements[tripReimbId] ?: reimbursementDao.getById(tripReimbId)
                            tripReimb?.linkedCashFlowTransactionId ?: tripReimbId
                        } else {
                            targetMapping.secondaryLocalId ?: targetMapping.localEntityId
                        }
                        val mapping = buildMapping("transactions", linkedTxId, mirrorTargetUuid)
                        commitAtomic(dryRun) {
                            adxReceiverDao.upsertMapping(mapping)
                            recordLegacyImportLog(pkg, record, linkedTxId)
                        }
                        existingMappings[record.syncUuid] = mapping
                        return AdxReceiptItemConfirmationV1(
                            syncUuid = record.syncUuid,
                            entityType = record.entityType,
                            changeId = record.changeId,
                            changeSequence = record.changeSequence,
                            contentDigest = record.contentDigest,
                            outcome = AdxReceiptItemOutcomeV1.DUPLICATE,
                            reason = "Espelho financeiro vinculado ao evento '$mirrorTargetUuid' (dupla contagem bloqueada).",
                            localEntityId = linkedTxId
                        )
                    }
                }

                // Also block legacy/aggregate tollCost entry when individual toll_entries are already accounted for
                val isAggregateToll = (p.boolOrNull("isAggregateTollCost") == true) ||
                    (p.stringOrNull("tollBatchUuid")?.let { it in batchesWithIndividualTolls } == true)
                if (isAggregateToll) {
                    val mapping = buildMapping("adx_metadata", record.syncUuid)
                    commitAtomic(dryRun) {
                        adxReceiverDao.upsertMapping(mapping)
                    }
                    existingMappings[record.syncUuid] = mapping
                    return AdxReceiptItemConfirmationV1(
                        syncUuid = record.syncUuid,
                        entityType = record.entityType,
                        changeId = record.changeId,
                        changeSequence = record.changeSequence,
                        contentDigest = record.contentDigest,
                        outcome = AdxReceiptItemOutcomeV1.DUPLICATE,
                        reason = "Valor agregado de pedágio (tollCost) ignorado pois os pedágios individuais já foram contabilizados."
                    )
                }

                val amountCents = AdxCanonicalJson.parseMoneyToCents(
                    p,
                    centsKeys = listOf("amountCents", "plannedAmountCents", "totalAmountCents"),
                    decimalKeys = listOf("amountBrl", "amount")
                ) ?: return rejectedItem(record, "financial_entries sem valor monetário válido.")
                if (amountCents < 0L) return rejectedItem(record, "Valor negativo inválido em financial_entries.")

                val txType = when ((p.stringOrNull("type") ?: "EXPENSE").uppercase()) {
                    "INCOME", "RECEITA" -> TransactionType.INCOME
                    "TRANSFER", "TRANSFERENCIA" -> TransactionType.TRANSFER
                    else -> TransactionType.EXPENSE
                }
                val status = parseStatus(p, TransactionStatus.SETTLED)
                val effectiveCents = AdxCanonicalJson.parseMoneyToCents(
                    p,
                    centsKeys = listOf("effectiveAmountCents"),
                    decimalKeys = listOf("effectiveAmountBrl")
                ) ?: if (status == TransactionStatus.SETTLED) amountCents else 0L

                val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
                val vehicleId = vehicleUuid?.let { resolveLocalVehicleId(it, existingMappings, existingVehicles) }
                val txId = prior?.localEntityId ?: "tx_adx_${record.syncUuid}"
                val defaultCat = if (txType == TransactionType.INCOME) CAT_INC_SERVICES else CAT_EXP_VEHICLE_OP
                val tx = TransactionEntity(
                    id = txId,
                    title = p.stringOrNull("description") ?: p.stringOrNull("title") ?: "Lançamento AUTOVEX",
                    notes = p.stringOrNull("notes").orEmpty().ifBlank { "Importado via ADX • UUID ${record.syncUuid}" },
                    type = txType,
                    status = status,
                    plannedAmountCents = amountCents,
                    effectiveAmountCents = effectiveCents.coerceIn(0L, amountCents),
                    competencyDateMillis = eventDateMillis,
                    dueDateMillis = p.longOrNull("dueDateMillis") ?: eventDateMillis,
                    settlementDateMillis = p.longOrNull("settlementDateMillis")
                        ?: if (status == TransactionStatus.SETTLED) eventDateMillis else null,
                    categoryId = p.stringOrNull("categoryId") ?: defaultCat,
                    accountId = targetAccountId,
                    vehicleId = vehicleId,
                    vehicleCostType = if (vehicleId != null) VehicleCostType.OPERATIONAL else null,
                    externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                    externalRecordId = record.syncUuid,
                    syncState = SyncState.SYNCED,
                    syncVersion = record.recordVersion.toInt(),
                    updatedAtMillis = now
                )
                val mapping = buildMapping("transactions", tx.id)
                commitAtomic(dryRun) {
                    transactionDao.upsert(tx)
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, tx.id)
                }
                existingTransactions[tx.id] = tx
                existingMappings[record.syncUuid] = mapping
                return acceptedItem(record, tx.id, "Movimentação financeira independente importada.")
            }

            "trip_entries" -> {
                val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
                val vehicleId = resolveLocalVehicleId(vehicleUuid, existingMappings, existingVehicles)
                val modeRaw = (p.stringOrNull("tripMode") ?: p.stringOrNull("trip_mode") ?: p.stringOrNull("mode") ?: "PERSONAL").uppercase()
                val tripMode = when (modeRaw) {
                    "WORK", "TRABALHO", "BUSINESS", "CORPORATE" -> TripMode.WORK
                    else -> TripMode.PERSONAL
                }
                val distanceKm = (p.decimalOrNull("distanceKm") ?: p.decimalOrNull("distance_km"))?.toDouble() ?: 0.0
                if (distanceKm < 0.0) return rejectedItem(record, "Distância negativa inválida em trip_entries.")

                val routeLabel = p.stringOrNull("routeLabel")
                    ?: p.stringOrNull("route_label")
                    ?: p.stringOrNull("description")
                    ?: "Deslocamento AUTOVEX"
                val eventId = prior?.localEntityId ?: "ev_adx_${record.syncUuid}"
                val reimbIdCandidate = prior?.secondaryLocalId ?: "reimb_adx_${record.syncUuid}"
                val existingReimb = existingReimbursements[reimbIdCandidate] ?: reimbursementDao.getById(reimbIdCandidate)

                val event = VehicleEventEntity(
                    id = eventId,
                    vehicleId = vehicleId,
                    costType = VehicleCostType.TRIP,
                    tripMode = tripMode,
                    description = routeLabel,
                    distanceKm = distanceKm,
                    totalAmountCents = 0L, // Trip reimbursement is NEVER added to trip expenses or vehicle costs
                    eventDateMillis = eventDateMillis,
                    linkedTransactionId = null,
                    externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                    externalRecordId = record.syncUuid
                )

                // Rule: PERSONAL trips NEVER generate reimbursement or income
                if (tripMode == TripMode.PERSONAL) {
                    val existingLinkedTxId = existingReimb?.linkedCashFlowTransactionId ?: "tx_km_reimb_${record.syncUuid}"
                    val existingLinkedTx = existingTransactions[existingLinkedTxId] ?: transactionDao.getById(existingLinkedTxId)
                    val cancelledTx = existingLinkedTx?.takeIf { it.status != TransactionStatus.CANCELLED }?.copy(
                        status = TransactionStatus.CANCELLED,
                        effectiveAmountCents = 0L,
                        updatedAtMillis = now
                    )
                    val mapping = buildMapping("vehicle_events", event.id, null)
                    commitAtomic(dryRun) {
                        vehicleDao.upsertEvent(event)
                        cancelledTx?.let { transactionDao.upsert(it) }
                        adxReceiverDao.upsertMapping(mapping)
                        recordLegacyImportLog(pkg, record, event.id)
                    }
                    existingVehicleEvents[event.id] = event
                    cancelledTx?.let { existingTransactions[it.id] = it }
                    existingMappings[record.syncUuid] = mapping
                    return acceptedItem(record, event.id, "Viagem MODO PESSOAL importada (sem geração de reembolso).")
                }

                // WORK trip: parse full nested/associated KM reimbursement lifecycle while preserving historical rate
                val reimbObj = extractNestedKmReimbursementObject(p)
                val kmRateConfigUuid = reimbObj?.stringOrNull("kmRateConfigUuid")?.takeIf { it.isNotBlank() }
                    ?: reimbObj?.stringOrNull("km_rate_config_uuid")?.takeIf { it.isNotBlank() }
                    ?: p.stringOrNull("kmRateConfigUuid")?.takeIf { it.isNotBlank() }
                    ?: p.stringOrNull("km_rate_config_uuid")?.takeIf { it.isNotBlank() }
                    ?: tripKmRateConfigMap[record.syncUuid]

                val calcDistanceKm = (
                    reimbObj?.decimalOrNull("reimbursableDistanceKm")
                        ?: reimbObj?.decimalOrNull("reimbursable_distance_km")
                        ?: reimbObj?.decimalOrNull("billableDistanceKm")
                        ?: reimbObj?.decimalOrNull("consideredDistanceKm")
                        ?: reimbObj?.decimalOrNull("distanceKm")
                        ?: reimbObj?.decimalOrNull("distance_km")
                        ?: p.decimalOrNull("reimbursableDistanceKm")
                        ?: p.decimalOrNull("reimbursable_distance_km")
                        ?: p.decimalOrNull("billableDistanceKm")
                    )?.toDouble() ?: distanceKm
                if (calcDistanceKm < 0.0) {
                    return rejectedItem(record, "Distância reembolsável negativa inválida em trip_entries.")
                }

                // Historical rate preservation priority:
                // 1) Explicit rate on this trip / nested kmReimbursement
                // 2) Previously persisted historical rate on this trip's ReimbursementEntity (never overwritten by later km_rate_configs!)
                // 3) Specific km_rate_configs referenced by kmRateConfigUuid or USES_KM_RATE_CONFIG link
                // 4) Current vehicle rate fallback
                val explicitTripRateCents = parseMoneyFromNestedOrRoot(
                    nested = reimbObj,
                    root = p,
                    centsKeys = listOf(
                        "appliedRatePerKmCents", "applied_rate_per_km_cents",
                        "ratePerKmCents", "rate_per_km_cents", "kmRateCents", "km_rate_cents"
                    ),
                    decimalKeys = listOf(
                        "appliedRatePerKmBrl", "applied_rate_per_km_brl", "appliedRatePerKm",
                        "ratePerKmBrl", "rate_per_km_brl", "ratePerKm", "rate_per_km"
                    )
                )
                if (explicitTripRateCents != null && explicitTripRateCents < 0L) {
                    return rejectedItem(record, "Taxa por km negativa inválida em trip_entries.")
                }
                val configRateCents = kmRateConfigUuid?.let { cfgUuid ->
                    resolveRateFromKmConfigMapping(existingMappings[cfgUuid])
                        ?: incomingByUuid[cfgUuid]?.let { parseKmRateCents(it.payload) }
                }
                val appliedRatePerKmCents = explicitTripRateCents
                    ?: existingReimb?.ratePerKmCents?.takeIf { it > 0L }
                    ?: configRateCents
                    ?: existingVehicles[vehicleId]?.reimbursementRatePerKmCents?.takeIf { it > 0L }
                    ?: 145L

                val explicitEstimatedCents = parseMoneyFromNestedOrRoot(
                    nested = reimbObj,
                    root = p,
                    centsKeys = listOf(
                        "estimatedAmountCents", "estimated_amount_cents",
                        "calculatedAmountCents", "calculated_amount_cents",
                        "estimatedReimbursementCents", "estimated_reimbursement_cents"
                    ),
                    decimalKeys = listOf(
                        "estimatedAmountBrl", "estimated_amount_brl",
                        "calculatedAmountBrl", "calculated_amount_brl",
                        "estimatedReimbursementBrl", "estimated_reimbursement_brl"
                    )
                )
                val explicitDueCents = parseMoneyFromNestedOrRoot(
                    nested = reimbObj,
                    root = p,
                    centsKeys = listOf(
                        "amountDueCents", "amount_due_cents",
                        "dueAmountCents", "due_amount_cents",
                        "reimbursementDueCents", "reimbursement_due_cents"
                    ),
                    decimalKeys = listOf(
                        "amountDueBrl", "amount_due_brl",
                        "dueAmountBrl", "due_amount_brl",
                        "reimbursementDueBrl", "reimbursement_due_brl"
                    )
                )
                val explicitRequestedCents = parseMoneyFromNestedOrRoot(
                    nested = reimbObj,
                    root = p,
                    centsKeys = listOf(
                        "amountRequestedCents", "amount_requested_cents",
                        "requestedAmountCents", "requested_amount_cents"
                    ),
                    decimalKeys = listOf(
                        "amountRequestedBrl", "amount_requested_brl",
                        "requestedAmountBrl", "requested_amount_brl"
                    )
                )
                val explicitReceivedCents = parseMoneyFromNestedOrRoot(
                    nested = reimbObj,
                    root = p,
                    centsKeys = listOf(
                        "amountReceivedCents", "amount_received_cents",
                        "receivedAmountCents", "received_amount_cents"
                    ),
                    decimalKeys = listOf(
                        "amountReceivedBrl", "amount_received_brl",
                        "receivedAmountBrl", "received_amount_brl"
                    )
                )

                if ((explicitEstimatedCents ?: 0L) < 0L ||
                    (explicitDueCents ?: 0L) < 0L ||
                    (explicitRequestedCents ?: 0L) < 0L ||
                    (explicitReceivedCents ?: 0L) < 0L
                ) {
                    return rejectedItem(record, "Valores monetários negativos inválidos no reembolso por KM.")
                }

                val calculatedFallbackCents = FinancialRulesEngine.calculateReimbursementDueCents(
                    tripMode = TripMode.WORK,
                    distanceKm = calcDistanceKm,
                    ratePerKmCents = appliedRatePerKmCents
                )
                val estimatedAmountCents = explicitEstimatedCents ?: explicitDueCents ?: calculatedFallbackCents
                val amountDueCents = explicitDueCents ?: explicitEstimatedCents ?: calculatedFallbackCents

                val rawStatus = (
                    reimbObj?.stringOrNull("status")
                        ?: reimbObj?.stringOrNull("reimbursementStatus")
                        ?: reimbObj?.stringOrNull("reimbursement_status")
                        ?: p.stringOrNull("reimbursementStatus")
                        ?: p.stringOrNull("reimbursement_status")
                    )?.uppercase()

                val requestedAtMillis = reimbObj?.longOrNull("requestedAtMillis")
                    ?: reimbObj?.longOrNull("requested_at_millis")
                    ?: reimbObj?.longOrNull("requestedDateMillis")
                    ?: reimbObj?.longOrNull("requested_date_millis")
                    ?: p.longOrNull("requestedAtMillis")
                    ?: p.longOrNull("requested_at_millis")
                    ?: p.longOrNull("requestedDateMillis")
                    ?: p.longOrNull("requested_date_millis")

                val receivedAtMillis = extractReceivedAtMillis(p, reimbObj)
                val linkedFinancialEntryUuid = extractLinkedFinancialEntryUuid(p, reimbObj)

                val hasExplicitReimbursementLifecycle = reimbObj != null ||
                    rawStatus != null ||
                    explicitRequestedCents != null ||
                    explicitReceivedCents != null ||
                    requestedAtMillis != null ||
                    receivedAtMillis != null

                // Resolve exact received amount: ONLY explicitly received value (or full due on RECEIVED status) becomes cash inflow
                val finalReceivedCents = when {
                    explicitReceivedCents != null -> explicitReceivedCents
                    rawStatus in setOf("RECEIVED", "RECEBIDO", "PAID", "SETTLED") -> amountDueCents
                    rawStatus in setOf("PARTIALLY_RECEIVED", "PARTIAL", "PARCIAL", "PARCIALMENTE_RECEBIDO") -> {
                        return rejectedItem(record, "Reembolso KM em status PARTIALLY_RECEIVED exige valor recebido explícito.")
                    }
                    rawStatus in setOf("ESTIMATED", "ESTIMADO", "PENDING_DUE", "DUE", "DEVIDO", "REQUESTED", "SOLICITADO") -> 0L
                    hasExplicitReimbursementLifecycle -> 0L
                    else -> existingReimb?.amountReceivedCents ?: 0L
                }
                if (rawStatus in setOf("PARTIALLY_RECEIVED", "PARTIAL", "PARCIAL", "PARCIALMENTE_RECEBIDO") && finalReceivedCents <= 0L) {
                    return rejectedItem(record, "Reembolso KM parcial exige valor recebido maior que zero.")
                }

                // Resolve requested amount
                val finalRequestedCents = when {
                    explicitRequestedCents != null -> maxOf(explicitRequestedCents, finalReceivedCents)
                    rawStatus in setOf("REQUESTED", "SOLICITADO") -> maxOf(amountDueCents, finalReceivedCents)
                    rawStatus in setOf("RECEIVED", "RECEBIDO", "PAID", "SETTLED") -> maxOf(existingReimb?.amountRequestedCents ?: 0L, amountDueCents, finalReceivedCents)
                    rawStatus in setOf("PARTIALLY_RECEIVED", "PARTIAL", "PARCIAL", "PARCIALMENTE_RECEBIDO") -> maxOf(existingReimb?.amountRequestedCents ?: 0L, finalReceivedCents)
                    rawStatus in setOf("ESTIMATED", "ESTIMADO", "PENDING_DUE", "DUE", "DEVIDO") -> 0L
                    else -> existingReimb?.amountRequestedCents ?: 0L
                }

                val hasReimbursement = amountDueCents > 0L || finalRequestedCents > 0L || finalReceivedCents > 0L
                val reimbId = if (hasReimbursement) reimbIdCandidate else null
                val mappedStatus = FinancialRulesEngine.resolveReimbursementStatus(
                    amountDueCents = amountDueCents,
                    amountRequestedCents = finalRequestedCents,
                    amountReceivedCents = finalReceivedCents
                )

                // CRITICAL FINANCIAL RULE:
                // ONLY actually received amount (> 0) creates/updates a SINGLE TransactionType.INCOME tied to trip_entries.syncUuid!
                val deterministicTxId = existingReimb?.linkedCashFlowTransactionId ?: "tx_km_reimb_${record.syncUuid}"
                val existingLinkedTx = existingTransactions[deterministicTxId] ?: transactionDao.getById(deterministicTxId)
                val linkedIncomeTx: TransactionEntity? = when {
                    reimbId != null && finalReceivedCents > 0L -> {
                        val effectiveReceiveDate = receivedAtMillis ?: eventDateMillis
                        val txStatus = if (finalReceivedCents >= amountDueCents && amountDueCents > 0L) {
                            TransactionStatus.SETTLED
                        } else {
                            TransactionStatus.PARTIALLY_SETTLED
                        }
                        val txPlannedCents = maxOf(amountDueCents, finalReceivedCents)
                        val noteParts = mutableListOf("Reembolso KM ADX • Viagem ${record.syncUuid}")
                        if (kmRateConfigUuid != null) noteParts.add("TaxaCfg $kmRateConfigUuid")
                        if (linkedFinancialEntryUuid != null) noteParts.add("RefFin $linkedFinancialEntryUuid")
                        TransactionEntity(
                            id = deterministicTxId,
                            title = "Reembolso KM: $routeLabel",
                            notes = noteParts.joinToString(" • "),
                            type = TransactionType.INCOME,
                            status = txStatus,
                            plannedAmountCents = txPlannedCents,
                            effectiveAmountCents = finalReceivedCents,
                            competencyDateMillis = effectiveReceiveDate,
                            dueDateMillis = effectiveReceiveDate,
                            settlementDateMillis = effectiveReceiveDate,
                            categoryId = CAT_INC_REIMB,
                            accountId = targetAccountId,
                            vehicleId = vehicleId,
                            reimbursementId = reimbId,
                            externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                            externalRecordId = "${record.syncUuid}:km_reimbursement",
                            syncState = SyncState.SYNCED,
                            syncVersion = record.recordVersion.toInt(),
                            updatedAtMillis = now
                        )
                    }
                    // If a previously received amount was corrected back to 0, cancel the linked income without duplicating
                    existingLinkedTx != null && existingLinkedTx.status != TransactionStatus.CANCELLED -> {
                        existingLinkedTx.copy(
                            status = TransactionStatus.CANCELLED,
                            effectiveAmountCents = 0L,
                            syncVersion = record.recordVersion.toInt(),
                            updatedAtMillis = now
                        )
                    }
                    else -> null
                }

                val activeLinkedTxId = if (finalReceivedCents > 0L && linkedIncomeTx != null) linkedIncomeTx.id else null
                val reimbursement = if (reimbId != null) {
                    ReimbursementEntity(
                        id = reimbId,
                        vehicleId = vehicleId,
                        vehicleEventId = event.id,
                        description = "Reembolso KM (${tripMode.name}): $routeLabel",
                        distanceKm = calcDistanceKm,
                        ratePerKmCents = appliedRatePerKmCents,
                        amountDueCents = amountDueCents,
                        amountRequestedCents = finalRequestedCents,
                        amountReceivedCents = finalReceivedCents,
                        status = mappedStatus,
                        linkedCashFlowTransactionId = activeLinkedTxId,
                        createdAtMillis = existingReimb?.createdAtMillis ?: now,
                        updatedAtMillis = now
                    )
                } else null

                val kmSnapshot = AdxKmReimbursementPayloadV1(
                    tripSyncUuid = record.syncUuid,
                    reimbursableDistanceKm = calcDistanceKm,
                    appliedRatePerKmCents = appliedRatePerKmCents,
                    kmRateConfigUuid = kmRateConfigUuid,
                    estimatedAmountCents = estimatedAmountCents,
                    amountDueCents = amountDueCents,
                    rawStatus = rawStatus ?: mappedStatus.name,
                    amountRequestedCents = finalRequestedCents,
                    requestedAtMillis = requestedAtMillis,
                    amountReceivedCents = finalReceivedCents,
                    receivedAtMillis = receivedAtMillis,
                    linkedFinancialEntryUuid = linkedFinancialEntryUuid
                )
                val enrichedMetaJson = buildTripReimbursementMetadataJson(
                    originalPayload = p,
                    snapshot = kmSnapshot,
                    localReimbursementId = reimbursement?.id,
                    localCashFlowTransactionId = activeLinkedTxId
                )
                val mapping = buildMapping("vehicle_events", event.id, reimbursement?.id).copy(
                    metadataJson = enrichedMetaJson
                )

                commitAtomic(dryRun) {
                    vehicleDao.upsertEvent(event)
                    linkedIncomeTx?.let { transactionDao.upsert(it) }
                    reimbursement?.let { reimbursementDao.upsert(it) }
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, event.id)
                }
                existingVehicleEvents[event.id] = event
                linkedIncomeTx?.let { existingTransactions[it.id] = it }
                reimbursement?.let { existingReimbursements[it.id] = it }
                existingMappings[record.syncUuid] = mapping

                val detail = when {
                    reimbursement == null -> "Viagem MODO TRABALHO importada (sem valor de reembolso aplicável)."
                    mappedStatus == ReimbursementStatus.RECEIVED ->
                        "Viagem WORK importada com reembolso KM RECEBIDO (${finalReceivedCents}c) vinculado a entrada única de fluxo de caixa."
                    mappedStatus == ReimbursementStatus.PARTIALLY_RECEIVED ->
                        "Viagem WORK importada com reembolso KM PARCIAL (${finalReceivedCents}c de ${amountDueCents}c) vinculado a entrada única."
                    mappedStatus == ReimbursementStatus.REQUESTED ->
                        "Viagem WORK importada com reembolso KM SOLICITADO (${finalRequestedCents}c, sem entrada financeira efetiva)."
                    else ->
                        "Viagem WORK importada com reembolso KM ESTIMADO/DEVIDO (${amountDueCents}c, sem entrada financeira efetiva)."
                }
                return acceptedItem(record, event.id, detail)
            }

            "revenue_entries" -> {
                val explicitPlannedCents = parseRevenueAmountCents(p)
                    ?: extractNestedKmReimbursementObject(p)?.let { parseRevenueAmountCents(it) }
                if (explicitPlannedCents != null && explicitPlannedCents < 0L) {
                    return rejectedItem(record, "Valor negativo inválido em revenue_entries.")
                }

                val priorLinkedKmTripUuid = if (prior?.localTable == "reimbursements" && !prior.localEntityId.startsWith("reimb_toll_adx_")) {
                    val priorReimb = existingReimbursements[prior.localEntityId] ?: reimbursementDao.getById(prior.localEntityId)
                    priorReimb?.vehicleEventId?.removePrefix("ev_adx_")
                        ?: prior.localEntityId.removePrefix("reimb_adx_")
                } else null

                val linkedKmTripUuid = revenueKmTripMap[record.syncUuid]
                    ?: (if (isKmReimbursementPayload(p)) {
                        revenueDerivedTripMap[record.syncUuid]
                            ?: p.stringOrNull("tripEntryUuid")?.takeIf { it.isNotBlank() }
                            ?: p.stringOrNull("trip_entry_uuid")?.takeIf { it.isNotBlank() }
                    } else null)
                    ?: priorLinkedKmTripUuid

                val linkedTollTripUuid = if (linkedKmTripUuid == null) {
                    revenueDerivedTripMap[record.syncUuid]
                        ?: p.stringOrNull("tripEntryUuid")?.takeIf { it.isNotBlank() }
                        ?: p.stringOrNull("trip_entry_uuid")?.takeIf { it.isNotBlank() }
                } else null

                val directTolls = revenueDirectTollMap[record.syncUuid].orEmpty()
                val isPriorTollReimb = prior?.localTable == "reimbursements" && prior.localEntityId.startsWith("reimb_toll_adx_")
                val isTollReimbursement = linkedKmTripUuid == null && (
                    isPriorTollReimb ||
                    (linkedTollTripUuid != null && (
                        linkedTollTripUuid in tripAssociatedTollsMap ||
                        isTollReimbursementPayload(p) ||
                        incomingByUuid[linkedTollTripUuid]?.let { isWorkTrip(it.payload) } == true ||
                        existingVehicleEvents["ev_adx_$linkedTollTripUuid"]?.tripMode == TripMode.WORK
                    )) ||
                    directTolls.isNotEmpty() ||
                    isTollReimbursementPayload(p)
                )

                if (linkedKmTripUuid != null) {
                    // ---- RAMIFICAÇÃO: REEMBOLSO DE KM ----
                    val tripMapping = existingMappings[linkedKmTripUuid]
                    val reimbIdCandidate = prior?.localEntityId
                        ?: tripMapping?.secondaryLocalId
                        ?: "reimb_adx_$linkedKmTripUuid"
                    val existingReimb = existingReimbursements[reimbIdCandidate]
                        ?: reimbursementDao.getById(reimbIdCandidate)

                    val vehicleUuid = (p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid"))?.takeIf { it.isNotBlank() }
                    val vehicleId = if (vehicleUuid != null) {
                        resolveLocalVehicleId(vehicleUuid, existingMappings, existingVehicles)
                    } else {
                        existingReimb?.vehicleId
                            ?: tripMapping?.localEntityId?.let { existingVehicleEvents[it]?.vehicleId }
                            ?: resolveLocalVehicleId(null, existingMappings, existingVehicles)
                    }
                    val vehicleEventId = existingReimb?.vehicleEventId
                        ?: tripMapping?.localEntityId
                        ?: "ev_adx_$linkedKmTripUuid"

                    val tripPayload = incomingByUuid[linkedKmTripUuid]?.payload
                    val tripEvent = existingVehicleEvents[vehicleEventId]
                    val isExplicitPersonalTrip = (tripPayload != null && !isWorkTrip(tripPayload)) ||
                        (tripPayload == null && tripEvent?.tripMode == TripMode.PERSONAL)
                    if (isExplicitPersonalTrip) {
                        return rejectedItem(record, "Viagem em modo PESSOAL não gera reembolso de KM.")
                    }

                    val routeLabel = tripEvent?.description ?: "Viagem AUTOVEX"
                    val description = p.stringOrNull("description")
                        ?: p.stringOrNull("title")
                        ?: existingReimb?.description
                        ?: "Reembolso KM: $routeLabel"

                    val tripNestedReimb = tripPayload?.let { extractNestedKmReimbursementObject(it) }
                    val resolvedDistanceKm = (
                        p.decimalOrNull("distanceKm")
                            ?: p.decimalOrNull("distance_km")
                            ?: p.decimalOrNull("reimbursableDistanceKm")
                            ?: p.decimalOrNull("reimbursable_distance_km")
                            ?: tripNestedReimb?.decimalOrNull("reimbursableDistanceKm")
                            ?: tripNestedReimb?.decimalOrNull("reimbursable_distance_km")
                            ?: tripNestedReimb?.decimalOrNull("distanceKm")
                            ?: tripNestedReimb?.decimalOrNull("distance_km")
                            ?: tripPayload?.decimalOrNull("reimbursableDistanceKm")
                            ?: tripPayload?.decimalOrNull("reimbursable_distance_km")
                            ?: tripPayload?.decimalOrNull("distanceKm")
                            ?: tripPayload?.decimalOrNull("distance_km")
                        )?.toDouble()
                        ?: existingReimb?.distanceKm?.takeIf { it > 0.0 }
                        ?: tripEvent?.distanceKm?.takeIf { it > 0.0 }
                        ?: 0.0
                    if (resolvedDistanceKm < 0.0) {
                        return rejectedItem(record, "Distância negativa inválida em revenue_entries.")
                    }

                    val kmRateConfigUuid = p.stringOrNull("kmRateConfigUuid")?.takeIf { it.isNotBlank() }
                        ?: p.stringOrNull("km_rate_config_uuid")?.takeIf { it.isNotBlank() }
                        ?: tripNestedReimb?.stringOrNull("kmRateConfigUuid")?.takeIf { it.isNotBlank() }
                        ?: tripNestedReimb?.stringOrNull("km_rate_config_uuid")?.takeIf { it.isNotBlank() }
                        ?: tripPayload?.stringOrNull("kmRateConfigUuid")?.takeIf { it.isNotBlank() }
                        ?: tripPayload?.stringOrNull("km_rate_config_uuid")?.takeIf { it.isNotBlank() }
                        ?: tripKmRateConfigMap[linkedKmTripUuid]

                    val explicitRevRateCents = parseKmRateCents(p)
                    if (explicitRevRateCents != null && explicitRevRateCents < 0L) {
                        return rejectedItem(record, "Taxa por km negativa inválida em revenue_entries.")
                    }
                    val configRateCents = kmRateConfigUuid?.let { cfgUuid ->
                        resolveRateFromKmConfigMapping(existingMappings[cfgUuid])
                            ?: incomingByUuid[cfgUuid]?.let { parseKmRateCents(it.payload) }
                    }
                    val resolvedRatePerKmCents = explicitRevRateCents
                        ?: existingReimb?.ratePerKmCents?.takeIf { it > 0L }
                        ?: configRateCents
                        ?: existingVehicles[vehicleId]?.reimbursementRatePerKmCents?.takeIf { it > 0L }
                        ?: 0L

                    val derivedKmDueCents = when {
                        existingReimb != null && existingReimb.amountDueCents > 0L -> existingReimb.amountDueCents
                        resolvedDistanceKm > 0.0 && resolvedRatePerKmCents > 0L ->
                            FinancialRulesEngine.calculateReimbursementDueCents(
                                tripMode = TripMode.WORK,
                                distanceKm = resolvedDistanceKm,
                                ratePerKmCents = resolvedRatePerKmCents
                            )
                        else -> 0L
                    }

                    val amountDueCents = when {
                        explicitPlannedCents != null && explicitPlannedCents > 0L -> explicitPlannedCents
                        derivedKmDueCents > 0L -> derivedKmDueCents
                        else -> return rejectedItem(record, "revenue_entries sem valor monetário válido.")
                    }

                    val rawStatus = (
                        p.stringOrNull("status")
                            ?: p.stringOrNull("state")
                            ?: p.stringOrNull("reimbursementStatus")
                            ?: p.stringOrNull("reimbursement_status")
                            ?: "PENDING"
                        ).uppercase()
                    val explicitReceivedCents = parseReimbursementReceivedCents(p)
                    val explicitRequestedCents = parseReimbursementRequestedCents(p)
                    if ((explicitReceivedCents ?: 0L) < 0L || (explicitRequestedCents ?: 0L) < 0L) {
                        return rejectedItem(record, "Valores monetários negativos inválidos em revenue_entries.")
                    }
                    if (rawStatus in setOf("PARTIALLY_RECEIVED", "PARTIAL", "PARCIAL", "PARCIALMENTE_RECEBIDO") &&
                        (explicitReceivedCents ?: existingReimb?.amountReceivedCents ?: 0L) <= 0L
                    ) {
                        return rejectedItem(record, "Reembolso KM parcial exige valor recebido maior que zero.")
                    }

                    val amountReceivedCents = when {
                        explicitReceivedCents != null -> explicitReceivedCents
                        rawStatus in setOf("RECEIVED", "RECEBIDO", "PAID", "SETTLED") -> amountDueCents
                        rawStatus in setOf("ESTIMATED", "ESTIMADO", "PENDING_DUE", "PENDING", "DUE", "DEVIDO", "REQUESTED", "SOLICITADO") ->
                            existingReimb?.amountReceivedCents ?: 0L
                        else -> existingReimb?.amountReceivedCents ?: 0L
                    }
                    val amountRequestedCents = when {
                        explicitRequestedCents != null -> maxOf(explicitRequestedCents, amountReceivedCents)
                        rawStatus in setOf("REQUESTED", "SOLICITADO", "RECEIVED", "RECEBIDO", "PAID", "SETTLED") ->
                            maxOf(amountDueCents, amountReceivedCents)
                        else -> existingReimb?.amountRequestedCents ?: 0L
                    }
                    val effectiveStatus = FinancialRulesEngine.resolveReimbursementStatus(
                        amountDueCents = amountDueCents,
                        amountRequestedCents = amountRequestedCents,
                        amountReceivedCents = amountReceivedCents
                    )

                    val deterministicTxId = existingReimb?.linkedCashFlowTransactionId
                        ?: prior?.secondaryLocalId
                        ?: "tx_km_reimb_$linkedKmTripUuid"
                    val existingLinkedTx = existingTransactions[deterministicTxId] ?: transactionDao.getById(deterministicTxId)

                    val linkedIncomeTx: TransactionEntity? = when {
                        amountReceivedCents > 0L -> {
                            val effectiveReceiveDate = extractReceivedAtMillis(p, null)
                                ?: p.longOrNull("settlementDateMillis")
                                ?: p.longOrNull("settlement_date_millis")
                                ?: eventDateMillis
                            val txStatus = if (amountReceivedCents >= amountDueCents && amountDueCents > 0L) {
                                TransactionStatus.SETTLED
                            } else {
                                TransactionStatus.PARTIALLY_SETTLED
                            }
                            TransactionEntity(
                                id = deterministicTxId,
                                title = description,
                                notes = "Reembolso KM ADX • Receita ${record.syncUuid} • Viagem $linkedKmTripUuid",
                                type = TransactionType.INCOME,
                                status = txStatus,
                                plannedAmountCents = maxOf(amountDueCents, amountReceivedCents),
                                effectiveAmountCents = amountReceivedCents,
                                competencyDateMillis = effectiveReceiveDate,
                                dueDateMillis = effectiveReceiveDate,
                                settlementDateMillis = effectiveReceiveDate,
                                categoryId = CAT_INC_REIMB,
                                accountId = targetAccountId,
                                vehicleId = vehicleId,
                                reimbursementId = reimbIdCandidate,
                                externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                                externalRecordId = "${record.syncUuid}:km_reimbursement",
                                syncState = SyncState.SYNCED,
                                syncVersion = record.recordVersion.toInt(),
                                updatedAtMillis = now
                            )
                        }
                        existingLinkedTx != null && existingLinkedTx.status != TransactionStatus.CANCELLED -> {
                            existingLinkedTx.copy(
                                status = TransactionStatus.CANCELLED,
                                effectiveAmountCents = 0L,
                                syncVersion = record.recordVersion.toInt(),
                                updatedAtMillis = now
                            )
                        }
                        else -> null
                    }

                    val reimbursement = (existingReimb ?: ReimbursementEntity(
                        id = reimbIdCandidate,
                        vehicleId = vehicleId,
                        vehicleEventId = vehicleEventId,
                        description = description,
                        distanceKm = resolvedDistanceKm,
                        ratePerKmCents = resolvedRatePerKmCents,
                        amountDueCents = amountDueCents,
                        amountRequestedCents = amountRequestedCents,
                        amountReceivedCents = amountReceivedCents,
                        status = effectiveStatus,
                        linkedCashFlowTransactionId = if (amountReceivedCents > 0L) linkedIncomeTx?.id else null,
                        createdAtMillis = now,
                        updatedAtMillis = now
                    )).copy(
                        distanceKm = if ((existingReimb?.distanceKm ?: 0.0) > 0.0) existingReimb!!.distanceKm else resolvedDistanceKm,
                        ratePerKmCents = if ((existingReimb?.ratePerKmCents ?: 0L) > 0L) existingReimb!!.ratePerKmCents else resolvedRatePerKmCents,
                        amountDueCents = amountDueCents,
                        amountRequestedCents = amountRequestedCents,
                        amountReceivedCents = amountReceivedCents,
                        status = effectiveStatus,
                        linkedCashFlowTransactionId = if (amountReceivedCents > 0L) linkedIncomeTx?.id else null,
                        updatedAtMillis = now
                    )

                    val mapping = buildMapping("reimbursements", reimbursement.id, linkedIncomeTx?.id)
                    commitAtomic(dryRun) {
                        linkedIncomeTx?.let { transactionDao.upsert(it) }
                        reimbursementDao.upsert(reimbursement)
                        adxReceiverDao.upsertMapping(mapping)
                        recordLegacyImportLog(pkg, record, reimbursement.id)
                    }
                    linkedIncomeTx?.let { existingTransactions[it.id] = it }
                    existingReimbursements[reimbursement.id] = reimbursement
                    existingMappings[record.syncUuid] = mapping
                    return acceptedItem(
                        record,
                        reimbursement.id,
                        "Reembolso KM sincronizado como direito a receber (${effectiveStatus.name}, ${amountDueCents}c)."
                    )
                } else if (isTollReimbursement) {
                    // ---- RAMIFICAÇÃO: REEMBOLSO DE PEDÁGIOS CONSOLIDADO POR VIAGEM ----
                    val associatedTolls = (
                        linkedTollTripUuid?.let { tripAssociatedTollsMap[it] }.orEmpty() + directTolls
                    ).distinct()
                    val sumTollsCents = associatedTolls.sumOf { tollUuid ->
                        val fromIncoming = incomingByUuid[tollUuid]?.payload?.let { tp -> parseTollAmountCents(tp) }
                        val mappedEventId = existingMappings[tollUuid]?.localEntityId ?: "ev_adx_$tollUuid"
                        fromIncoming ?: existingVehicleEvents[mappedEventId]?.totalAmountCents ?: 0L
                    }

                    val reimbId = prior?.localEntityId ?: "reimb_toll_adx_${record.syncUuid}"
                    val existingReimb = existingReimbursements[reimbId] ?: reimbursementDao.getById(reimbId)

                    val amountDueCents = when {
                        explicitPlannedCents != null && explicitPlannedCents > 0L -> explicitPlannedCents
                        sumTollsCents > 0L -> sumTollsCents
                        existingReimb != null && existingReimb.amountDueCents > 0L -> existingReimb.amountDueCents
                        else -> return rejectedItem(record, "revenue_entries sem valor monetário válido.")
                    }

                    val vehicleUuid = (p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid"))?.takeIf { it.isNotBlank() }
                    val vehicleId = if (vehicleUuid != null) {
                        resolveLocalVehicleId(vehicleUuid, existingMappings, existingVehicles)
                    } else if (linkedTollTripUuid != null) {
                        val tripMapping = existingMappings[linkedTollTripUuid]
                        val tripEvent = tripMapping?.localEntityId?.let { existingVehicleEvents[it] }
                        tripEvent?.vehicleId ?: existingReimb?.vehicleId ?: resolveLocalVehicleId(null, existingMappings, existingVehicles)
                    } else {
                        existingReimb?.vehicleId ?: resolveLocalVehicleId(null, existingMappings, existingVehicles)
                    }

                    val tripEventId = existingReimb?.vehicleEventId
                        ?: linkedTollTripUuid?.let { tripUuid ->
                            existingMappings[tripUuid]?.localEntityId ?: "ev_adx_$tripUuid"
                        }
                        ?: (associatedTolls.firstOrNull()?.let { existingMappings[it]?.localEntityId ?: "ev_adx_$it" } ?: record.syncUuid)

                    val routeLabel = linkedTollTripUuid?.let { tripUuid ->
                        val tripEvent = existingVehicleEvents["ev_adx_$tripUuid"]
                            ?: existingMappings[tripUuid]?.localEntityId?.let { existingVehicleEvents[it] }
                        tripEvent?.description
                    } ?: p.stringOrNull("description") ?: p.stringOrNull("title") ?: "Viagem AUTOVEX"
                    val description = p.stringOrNull("description")
                        ?: p.stringOrNull("title")
                        ?: existingReimb?.description
                        ?: "Reembolso Pedágios: $routeLabel"

                    val rawStatus = (
                        p.stringOrNull("status")
                            ?: p.stringOrNull("state")
                            ?: p.stringOrNull("reimbursementStatus")
                            ?: p.stringOrNull("reimbursement_status")
                            ?: "PENDING"
                        ).uppercase()
                    val explicitReceivedCents = parseReimbursementReceivedCents(p)
                    val explicitRequestedCents = parseReimbursementRequestedCents(p)
                    if ((explicitReceivedCents ?: 0L) < 0L || (explicitRequestedCents ?: 0L) < 0L) {
                        return rejectedItem(record, "Valores monetários negativos inválidos em revenue_entries.")
                    }
                    if (rawStatus in setOf("PARTIALLY_RECEIVED", "PARTIAL", "PARCIAL", "PARCIALMENTE_RECEBIDO") &&
                        (explicitReceivedCents ?: existingReimb?.amountReceivedCents ?: 0L) <= 0L
                    ) {
                        return rejectedItem(record, "Reembolso de pedágio parcial exige valor recebido maior que zero.")
                    }

                    val amountReceivedCents = when {
                        explicitReceivedCents != null -> explicitReceivedCents
                        rawStatus in setOf("RECEIVED", "RECEBIDO", "PAID", "SETTLED") -> amountDueCents
                        else -> existingReimb?.amountReceivedCents ?: 0L
                    }
                    val amountRequestedCents = when {
                        explicitRequestedCents != null -> maxOf(explicitRequestedCents, amountReceivedCents)
                        rawStatus in setOf("REQUESTED", "SOLICITADO", "RECEIVED", "RECEBIDO", "PAID", "SETTLED") ->
                            maxOf(amountDueCents, amountReceivedCents)
                        else -> existingReimb?.amountRequestedCents ?: 0L
                    }
                    val effectiveStatus = FinancialRulesEngine.resolveReimbursementStatus(
                        amountDueCents = amountDueCents,
                        amountRequestedCents = amountRequestedCents,
                        amountReceivedCents = amountReceivedCents
                    )

                    val deterministicTxId = existingReimb?.linkedCashFlowTransactionId
                        ?: prior?.secondaryLocalId
                        ?: "tx_reimb_toll_${record.syncUuid}"
                    val existingLinkedTx = existingTransactions[deterministicTxId] ?: transactionDao.getById(deterministicTxId)

                    val linkedIncomeTx: TransactionEntity? = when {
                        amountReceivedCents > 0L -> {
                            val effectiveReceiveDate = extractReceivedAtMillis(p, null)
                                ?: p.longOrNull("settlementDateMillis")
                                ?: p.longOrNull("settlement_date_millis")
                                ?: eventDateMillis
                            val txStatus = if (amountReceivedCents >= amountDueCents && amountDueCents > 0L) {
                                TransactionStatus.SETTLED
                            } else {
                                TransactionStatus.PARTIALLY_SETTLED
                            }
                            TransactionEntity(
                                id = deterministicTxId,
                                title = description,
                                notes = "Reembolso Pedágios ADX • Receita ${record.syncUuid} • Viagem ${linkedTollTripUuid.orEmpty()}",
                                type = TransactionType.INCOME,
                                status = txStatus,
                                plannedAmountCents = maxOf(amountDueCents, amountReceivedCents),
                                effectiveAmountCents = amountReceivedCents,
                                competencyDateMillis = effectiveReceiveDate,
                                dueDateMillis = effectiveReceiveDate,
                                settlementDateMillis = effectiveReceiveDate,
                                categoryId = CAT_INC_REIMB,
                                accountId = targetAccountId,
                                vehicleId = vehicleId,
                                reimbursementId = reimbId,
                                externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                                externalRecordId = "${record.syncUuid}:toll_reimbursement",
                                syncState = SyncState.SYNCED,
                                syncVersion = record.recordVersion.toInt(),
                                updatedAtMillis = now
                            )
                        }
                        existingLinkedTx != null && existingLinkedTx.status != TransactionStatus.CANCELLED -> {
                            existingLinkedTx.copy(
                                status = TransactionStatus.CANCELLED,
                                effectiveAmountCents = 0L,
                                syncVersion = record.recordVersion.toInt(),
                                updatedAtMillis = now
                            )
                        }
                        else -> null
                    }

                    val reimbursement = ReimbursementEntity(
                        id = reimbId,
                        vehicleId = vehicleId,
                        vehicleEventId = tripEventId,
                        description = description,
                        distanceKm = 0.0,
                        ratePerKmCents = 0L,
                        amountDueCents = amountDueCents,
                        amountRequestedCents = amountRequestedCents,
                        amountReceivedCents = amountReceivedCents,
                        status = effectiveStatus,
                        linkedCashFlowTransactionId = if (amountReceivedCents > 0L) linkedIncomeTx?.id else null,
                        createdAtMillis = existingReimb?.createdAtMillis ?: now,
                        updatedAtMillis = now
                    )

                    val mapping = buildMapping("reimbursements", reimbursement.id, linkedIncomeTx?.id)
                    commitAtomic(dryRun) {
                        linkedIncomeTx?.let { transactionDao.upsert(it) }
                        reimbursementDao.upsert(reimbursement)
                        adxReceiverDao.upsertMapping(mapping)
                        recordLegacyImportLog(pkg, record, reimbursement.id)
                    }
                    linkedIncomeTx?.let { existingTransactions[it.id] = it }
                    existingReimbursements[reimbursement.id] = reimbursement
                    existingMappings[record.syncUuid] = mapping
                    return acceptedItem(
                        record,
                        reimbursement.id,
                        "Reembolso Pedágios consolidado por viagem (${effectiveStatus.name}, ${amountDueCents}c)."
                    )
                } else {
                    // ---- RAMIFICAÇÃO: RECEITA DE SERVIÇOS GENÉRICA / INDEPENDENTE ----
                    val plannedCents = explicitPlannedCents
                        ?: return rejectedItem(record, "revenue_entries sem valor monetário válido.")
                    if (plannedCents < 0L) {
                        return rejectedItem(record, "Valor negativo inválido em revenue_entries.")
                    }

                    val txId = prior?.localEntityId ?: "tx_adx_${record.syncUuid}"
                    val existingTx = existingTransactions[txId]
                    val preservedEffective = existingTx?.effectiveAmountCents ?: 0L
                    val status = when {
                        preservedEffective >= plannedCents && plannedCents > 0L -> TransactionStatus.SETTLED
                        preservedEffective > 0L -> TransactionStatus.PARTIALLY_SETTLED
                        else -> parseStatus(p, TransactionStatus.PLANNED)
                    }
                    val tx = TransactionEntity(
                        id = txId,
                        title = p.stringOrNull("description") ?: p.stringOrNull("title") ?: "Receita AUTOVEX",
                        notes = "Compromisso de receita ADX • UUID ${record.syncUuid}",
                        type = TransactionType.INCOME,
                        status = status,
                        plannedAmountCents = plannedCents,
                        effectiveAmountCents = preservedEffective.coerceAtMost(plannedCents),
                        competencyDateMillis = eventDateMillis,
                        dueDateMillis = p.longOrNull("dueDateMillis") ?: p.longOrNull("due_date_millis") ?: eventDateMillis,
                        settlementDateMillis = existingTx?.settlementDateMillis,
                        categoryId = p.stringOrNull("categoryId") ?: p.stringOrNull("category_id") ?: CAT_INC_SERVICES,
                        accountId = targetAccountId,
                        externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                        externalRecordId = record.syncUuid,
                        syncState = SyncState.SYNCED,
                        syncVersion = record.recordVersion.toInt(),
                        updatedAtMillis = now
                    )
                    val mapping = buildMapping("transactions", tx.id)
                    commitAtomic(dryRun) {
                        transactionDao.upsert(tx)
                        adxReceiverDao.upsertMapping(mapping)
                        recordLegacyImportLog(pkg, record, tx.id)
                    }
                    existingTransactions[tx.id] = tx
                    existingMappings[record.syncUuid] = mapping
                    return acceptedItem(record, tx.id, "Receita prevista/devida registrada (aguardando pagamentos parciais/integrais).")
                }
            }

            "revenue_payments" -> {
                val parentUuid = p.stringOrNull("revenueEntryUuid")
                    ?: p.stringOrNull("revenue_entry_uuid")
                    ?: return rejectedItem(record, "revenue_payments sem referência revenueEntryUuid.")
                val parentMapping = existingMappings[parentUuid]
                    ?: return rejectedItem(record, "Receita pai '$parentUuid' não encontrada para pagamento.")

                val paidCents = AdxCanonicalJson.parseMoneyToCents(
                    p,
                    centsKeys = listOf("amountCents", "amount_cents", "paidAmountCents", "paid_amount_cents"),
                    decimalKeys = listOf("amountBrl", "amount_brl", "paidAmountBrl", "paid_amount_brl", "paidAmount", "paid_amount", "amount")
                ) ?: return rejectedItem(record, "revenue_payments sem valor de pagamento válido.")
                if (paidCents <= 0L) return rejectedItem(record, "Pagamento de receita deve ser positivo.")

                val priorPaidDelta = prior?.metadataJson?.takeIf { it.isNotBlank() }?.let { raw ->
                    try {
                        val oldObj = AdxCanonicalJson.parseObject(raw)
                        AdxCanonicalJson.parseMoneyToCents(
                            oldObj,
                            centsKeys = listOf("amountCents", "paidAmountCents"),
                            decimalKeys = listOf("amountBrl", "paidAmountBrl", "amount")
                        ) ?: 0L
                    } catch (_: Exception) { 0L }
                } ?: 0L

                if (parentMapping.localTable == "reimbursements") {
                    val parentReimb = existingReimbursements[parentMapping.localEntityId]
                        ?: reimbursementDao.getById(parentMapping.localEntityId)
                        ?: return rejectedItem(record, "Reembolso pai '${parentMapping.localEntityId}' indisponível para pagamento.")

                    val newReceived = (parentReimb.amountReceivedCents - priorPaidDelta + paidCents).coerceAtLeast(0L)
                    val newRequested = maxOf(parentReimb.amountRequestedCents, newReceived)
                    val newStatus = FinancialRulesEngine.resolveReimbursementStatus(
                        amountDueCents = parentReimb.amountDueCents,
                        amountRequestedCents = newRequested,
                        amountReceivedCents = newReceived
                    )

                    val txId = parentReimb.linkedCashFlowTransactionId
                        ?: prior?.secondaryLocalId
                        ?: "tx_reimb_pay_${record.syncUuid}"
                    val existingTx = existingTransactions[txId] ?: transactionDao.getById(txId)

                    val txStatus = if (newReceived >= parentReimb.amountDueCents && parentReimb.amountDueCents > 0L) {
                        TransactionStatus.SETTLED
                    } else {
                        TransactionStatus.PARTIALLY_SETTLED
                    }
                    val linkedIncomeTx = TransactionEntity(
                        id = txId,
                        title = "Recebimento: ${parentReimb.description}",
                        notes = "Pagamento de reembolso ADX • UUID ${record.syncUuid} • Pai $parentUuid",
                        type = TransactionType.INCOME,
                        status = txStatus,
                        plannedAmountCents = maxOf(parentReimb.amountDueCents, newReceived),
                        effectiveAmountCents = newReceived,
                        competencyDateMillis = eventDateMillis,
                        dueDateMillis = eventDateMillis,
                        settlementDateMillis = eventDateMillis,
                        categoryId = CAT_INC_REIMB,
                        accountId = targetAccountId,
                        vehicleId = parentReimb.vehicleId,
                        reimbursementId = parentReimb.id,
                        externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                        externalRecordId = "${record.syncUuid}:reimbursement_payment",
                        syncState = SyncState.SYNCED,
                        syncVersion = record.recordVersion.toInt(),
                        updatedAtMillis = now
                    )

                    val updatedReimb = parentReimb.copy(
                        amountReceivedCents = newReceived,
                        amountRequestedCents = newRequested,
                        status = newStatus,
                        linkedCashFlowTransactionId = linkedIncomeTx.id,
                        updatedAtMillis = now
                    )
                    val mapping = buildMapping("reimbursements", updatedReimb.id, linkedIncomeTx.id)
                    commitAtomic(dryRun) {
                        transactionDao.upsert(linkedIncomeTx)
                        reimbursementDao.upsert(updatedReimb)
                        adxReceiverDao.upsertMapping(mapping)
                        recordLegacyImportLog(pkg, record, updatedReimb.id)
                    }
                    existingTransactions[linkedIncomeTx.id] = linkedIncomeTx
                    existingReimbursements[updatedReimb.id] = updatedReimb
                    existingMappings[record.syncUuid] = mapping
                    return acceptedItem(
                        record,
                        updatedReimb.id,
                        "Pagamento aplicado ao reembolso pai (${newStatus.name}, recebido ${newReceived}c) com entrada financeira única."
                    )
                } else {
                    val parentTx = existingTransactions[parentMapping.localEntityId]
                        ?: transactionDao.getById(parentMapping.localEntityId)
                        ?: return rejectedItem(record, "Lançamento local da receita pai '$parentUuid' indisponível.")

                    val newEffective = (parentTx.effectiveAmountCents - priorPaidDelta + paidCents).coerceAtLeast(0L)
                    val newPlanned = maxOf(parentTx.plannedAmountCents, newEffective)
                    val newStatus = when {
                        newEffective >= newPlanned && newPlanned > 0L -> TransactionStatus.SETTLED
                        newEffective > 0L -> TransactionStatus.PARTIALLY_SETTLED
                        else -> parentTx.status
                    }
                    val updatedParent = parentTx.copy(
                        plannedAmountCents = newPlanned,
                        effectiveAmountCents = newEffective,
                        status = newStatus,
                        settlementDateMillis = eventDateMillis,
                        updatedAtMillis = now
                    )
                    val mapping = buildMapping("transactions", updatedParent.id, parentUuid)
                    commitAtomic(dryRun) {
                        transactionDao.upsert(updatedParent)
                        adxReceiverDao.upsertMapping(mapping)
                        recordLegacyImportLog(pkg, record, updatedParent.id)
                    }
                    existingTransactions[updatedParent.id] = updatedParent
                    existingMappings[record.syncUuid] = mapping
                    return acceptedItem(
                        record,
                        updatedParent.id,
                        "Pagamento aplicado à receita pai (${newStatus.name}) sem duplicar receita."
                    )
                }
            }

            "toll_reimbursement_history" -> {
                val amountCents = AdxCanonicalJson.parseMoneyToCents(
                    p,
                    centsKeys = listOf("amountCents", "reimbursedAmountCents", "amountDueCents"),
                    decimalKeys = listOf("amountBrl", "amount")
                ) ?: return rejectedItem(record, "Reembolso sem valor monetário válido.")
                if (amountCents < 0L) return rejectedItem(record, "Valor negativo inválido em toll_reimbursement_history.")

                val stateRaw = (p.stringOrNull("status") ?: p.stringOrNull("state") ?: "ESTIMATED").uppercase()
                val mappedStatus = when (stateRaw) {
                    "RECEIVED", "RECEBIDO", "PAID", "SETTLED" -> ReimbursementStatus.RECEIVED
                    "REQUESTED", "SOLICITADO" -> ReimbursementStatus.REQUESTED
                    else -> ReimbursementStatus.PENDING_DUE // ESTIMATED / DUE
                }

                val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
                val vehicleId = resolveLocalVehicleId(vehicleUuid, existingMappings, existingVehicles)
                val relatedEventUuid = p.stringOrNull("tollEntryUuid") ?: p.stringOrNull("tripEntryUuid")
                val localEventId = relatedEventUuid?.let { existingMappings[it]?.localEntityId ?: it } ?: record.syncUuid

                val reimbId = prior?.localEntityId ?: "reimb_adx_${record.syncUuid}"
                val existingReimb = existingReimbursements[reimbId] ?: reimbursementDao.getById(reimbId)

                // Rule 4.7: ONLY confirmed RECEIVED generates a single linked cash-flow income TransactionEntity!
                val linkedIncomeTx: TransactionEntity? = if (mappedStatus == ReimbursementStatus.RECEIVED && amountCents > 0L) {
                    val txId = existingReimb?.linkedCashFlowTransactionId
                        ?: prior?.secondaryLocalId
                        ?: "tx_reimb_${record.syncUuid}"
                    TransactionEntity(
                        id = txId,
                        title = p.stringOrNull("description") ?: "Reembolso Recebido AUTOVEX",
                        notes = "Reembolso confirmado ADX • UUID ${record.syncUuid}",
                        type = TransactionType.INCOME,
                        status = TransactionStatus.SETTLED,
                        plannedAmountCents = amountCents,
                        effectiveAmountCents = amountCents,
                        competencyDateMillis = eventDateMillis,
                        dueDateMillis = eventDateMillis,
                        settlementDateMillis = p.longOrNull("receivedAtMillis") ?: eventDateMillis,
                        categoryId = CAT_INC_REIMB,
                        accountId = targetAccountId,
                        vehicleId = vehicleId,
                        reimbursementId = reimbId,
                        externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                        externalRecordId = "${record.syncUuid}:cashflow",
                        syncState = SyncState.SYNCED,
                        syncVersion = record.recordVersion.toInt(),
                        updatedAtMillis = now
                    )
                } else null

                val reimbursement = ReimbursementEntity(
                    id = reimbId,
                    vehicleId = vehicleId,
                    vehicleEventId = localEventId,
                    description = p.stringOrNull("description") ?: "Reembolso Pedágio/Viagem ADX",
                    distanceKm = p.decimalOrNull("distanceKm")?.toDouble() ?: 0.0,
                    ratePerKmCents = AdxCanonicalJson.parseMoneyToCents(p, listOf("ratePerKmCents"), listOf("ratePerKm")) ?: 0L,
                    amountDueCents = amountCents,
                    amountRequestedCents = if (mappedStatus == ReimbursementStatus.REQUESTED || mappedStatus == ReimbursementStatus.RECEIVED) amountCents else 0L,
                    amountReceivedCents = if (mappedStatus == ReimbursementStatus.RECEIVED) amountCents else 0L,
                    status = mappedStatus,
                    linkedCashFlowTransactionId = linkedIncomeTx?.id ?: existingReimb?.linkedCashFlowTransactionId,
                    updatedAtMillis = now
                )
                val mapping = buildMapping("reimbursements", reimbursement.id, linkedIncomeTx?.id)
                commitAtomic(dryRun) {
                    linkedIncomeTx?.let { transactionDao.upsert(it) }
                    reimbursementDao.upsert(reimbursement)
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, reimbursement.id)
                }
                linkedIncomeTx?.let { existingTransactions[it.id] = it }
                existingReimbursements[reimbursement.id] = reimbursement
                existingMappings[record.syncUuid] = mapping
                val detail = when (mappedStatus) {
                    ReimbursementStatus.RECEIVED -> "Reembolso RECEBIDO confirmado com entrada financeira única vinculada."
                    ReimbursementStatus.REQUESTED -> "Reembolso SOLICITADO registrado (sem entrada efetiva até recebimento)."
                    else -> "Reembolso ESTIMADO/DEVIDO registrado (sem entrada efetiva)."
                }
                return acceptedItem(record, reimbursement.id, detail)
            }

            else -> return rejectedItem(record, "Entidade '${record.entityType}' não mapeada no perfil FINANCIAL_CORE.")
        }
    }

    private suspend fun processTombstone(
        tombstone: AdxTombstoneV1,
        pkg: AdxParsedPackageV1,
        dryRun: Boolean,
        now: Long,
        existingMappings: MutableMap<String, AdxEntityMappingEntity>,
        existingPeriods: List<com.example.data.local.FinancialPeriodEntity>,
        existingTransactions: MutableMap<String, TransactionEntity>,
        existingReimbursements: MutableMap<String, ReimbursementEntity>,
        conflictsToPersist: MutableList<AdxConflictEntity>
    ): AdxReceiptItemConfirmationV1 {
        val digest = AdxCryptoSecurity.sha256Hex("${tombstone.syncUuid}:${tombstone.deletedAtMillis}")
        val mapping = existingMappings[tombstone.syncUuid]
            ?: return AdxReceiptItemConfirmationV1(
                syncUuid = tombstone.syncUuid,
                entityType = tombstone.entityType,
                changeId = tombstone.changeId,
                changeSequence = tombstone.changeSequence,
                contentDigest = digest,
                outcome = AdxReceiptItemOutcomeV1.DUPLICATE,
                reason = "Tombstone idempotente: registro não existente localmente.",
                isTombstone = true
            )

        if (mapping.isDeleted) {
            return AdxReceiptItemConfirmationV1(
                syncUuid = tombstone.syncUuid,
                entityType = tombstone.entityType,
                changeId = tombstone.changeId,
                changeSequence = tombstone.changeSequence,
                contentDigest = digest,
                outcome = AdxReceiptItemOutcomeV1.DUPLICATE,
                reason = "Tombstone já aplicado anteriormente.",
                localEntityId = mapping.localEntityId,
                isTombstone = true
            )
        }

        // Check linked transaction date against closed/reconciled periods!
        val linkedTxId = when {
            mapping.localTable == "transactions" -> mapping.localEntityId
            mapping.localTable == "reimbursements" -> {
                val reimb = existingReimbursements[mapping.localEntityId] ?: reimbursementDao.getById(mapping.localEntityId)
                reimb?.linkedCashFlowTransactionId ?: mapping.secondaryLocalId
            }
            mapping.entityType == "trip_entries" -> {
                val reimbId = mapping.secondaryLocalId ?: "reimb_adx_${tombstone.syncUuid}"
                reimbursementDao.getById(reimbId)?.linkedCashFlowTransactionId ?: "tx_km_reimb_${tombstone.syncUuid}"
            }
            else -> mapping.secondaryLocalId
        }
        val linkedTx = linkedTxId?.let { existingTransactions[it] ?: transactionDao.getById(it) }
        val targetDate = linkedTx?.let { FinancialRulesEngine.effectiveDateMillis(it) }
            ?: tombstone.deletedAtMillis.takeIf { it > 0L }
            ?: now

        val guard = FinancialRulesEngine.checkPeriodProtection(
            targetDateMillis = targetDate,
            periods = existingPeriods,
            manualOverrideApproved = false
        )
        if (guard is PeriodGuardResult.RequiresManualResolution) {
            conflictsToPersist.add(
                AdxConflictEntity(
                    packageId = pkg.manifest.packageId,
                    changeId = tombstone.changeId,
                    syncUuid = tombstone.syncUuid,
                    entityType = tombstone.entityType,
                    conflictCode = "CLOSED_PERIOD_TOMBSTONE_CONFLICT",
                    reason = "Exclusão bloqueada em período fechado: ${guard.reason}",
                    createdAtMillis = now
                )
            )
            return AdxReceiptItemConfirmationV1(
                syncUuid = tombstone.syncUuid,
                entityType = tombstone.entityType,
                changeId = tombstone.changeId,
                changeSequence = tombstone.changeSequence,
                contentDigest = digest,
                outcome = AdxReceiptItemOutcomeV1.CONFLICT,
                reason = "Exclusão bloqueada em período fechado: ${guard.reason}",
                localEntityId = mapping.localEntityId,
                isTombstone = true
            )
        }

        // Open period: cancel financial transaction (preserving historical audit row!) and mark mapping deleted
        val updatedMapping = mapping.copy(
            isDeleted = true,
            lastChangeId = tombstone.changeId,
            lastPackageId = pkg.manifest.packageId,
            updatedAtMillis = now
        )
        val cancelledTx = linkedTx?.copy(
            status = TransactionStatus.CANCELLED,
            updatedAtMillis = now
        )
        val updatedReimb = if (mapping.localTable == "reimbursements") {
            val reimb = existingReimbursements[mapping.localEntityId] ?: reimbursementDao.getById(mapping.localEntityId)
            reimb?.copy(
                amountReceivedCents = 0L,
                status = ReimbursementStatus.PENDING_DUE,
                linkedCashFlowTransactionId = null,
                updatedAtMillis = now
            )
        } else null
        commitAtomic(dryRun) {
            cancelledTx?.let { transactionDao.upsert(it) }
            updatedReimb?.let { reimbursementDao.upsert(it) }
            adxReceiverDao.upsertMapping(updatedMapping)
        }
        cancelledTx?.let { existingTransactions[it.id] = it }
        updatedReimb?.let { existingReimbursements[it.id] = it }
        existingMappings[tombstone.syncUuid] = updatedMapping

        return AdxReceiptItemConfirmationV1(
            syncUuid = tombstone.syncUuid,
            entityType = tombstone.entityType,
            changeId = tombstone.changeId,
            changeSequence = tombstone.changeSequence,
            contentDigest = digest,
            outcome = AdxReceiptItemOutcomeV1.ACCEPTED,
            reason = "Tombstone aplicado: registro financeiro cancelado preservando histórico auditável.",
            localEntityId = mapping.localEntityId,
            isTombstone = true
        )
    }

    private fun isKmReimbursementPayload(p: AdxJsonValue.Obj): Boolean {
        val cat = (p.stringOrNull("category") ?: p.stringOrNull("revenueType") ?: p.stringOrNull("type") ?: "").uppercase()
        val desc = (p.stringOrNull("description") ?: p.stringOrNull("title") ?: "").uppercase()
        return cat in setOf("KM_REIMBURSEMENT", "KM", "REIMBURSEMENT_KM", "QUILOMETRAGEM") ||
            desc.contains("REEMBOLSO KM") || desc.contains("QUILOMETRAGEM") ||
            p.objOrNull("kmReimbursement") != null || p.objOrNull("km_reimbursement") != null
    }

    private fun isTollReimbursementPayload(p: AdxJsonValue.Obj): Boolean {
        val cat = (p.stringOrNull("category") ?: p.stringOrNull("revenueType") ?: p.stringOrNull("type") ?: "").uppercase()
        val desc = (p.stringOrNull("description") ?: p.stringOrNull("title") ?: "").uppercase()
        return cat in setOf("TOLL_REIMBURSEMENT", "TOLL", "REIMBURSEMENT_TOLL", "PEDAGIO", "PEDÁGIO") ||
            desc.contains("PEDÁGIO") || desc.contains("PEDAGIO")
    }

    private fun isWorkTrip(p: AdxJsonValue.Obj): Boolean {
        val modeRaw = (p.stringOrNull("tripMode") ?: p.stringOrNull("trip_mode") ?: p.stringOrNull("mode") ?: "").uppercase()
        return modeRaw in setOf("WORK", "TRABALHO", "BUSINESS", "CORPORATE")
    }

    private fun validateForeignUuidReferences(
        record: AdxEntityRecordV1,
        knownUuids: Set<String>
    ): String? {
        val p = record.payload
        val refKeys = listOf(
            "vehicleUuid", "vehicle_uuid",
            "tollBatchUuid", "toll_batch_uuid", "batchUuid", "batch_uuid",
            "revenueEntryUuid", "revenue_entry_uuid",
            "tripEntryUuid", "trip_entry_uuid", "tollEntryUuid", "toll_entry_uuid",
            "kmRateConfigUuid", "km_rate_config_uuid",
            "linkedFinancialEntryUuid", "linked_financial_entry_uuid",
            "financialEntryUuid", "financial_entry_uuid",
            "linkedTransactionUuid", "linked_transaction_uuid",
            "mirrorOfUuid", "sourceEntityUuid",
            "linkedFuelUuid", "linkedMaintenanceUuid", "linkedTollUuid", "linkedTripUuid"
        )
        for (key in refKeys) {
            val raw = p.stringOrNull(key) ?: continue
            val isRequiredParent = key in setOf("revenueEntryUuid", "revenue_entry_uuid") ||
                (record.entityType in setOf("fuel_entries", "maintenance_entries", "toll_entries", "trip_entries", "km_rate_configs", "maintenance_plans") &&
                    key in setOf("vehicleUuid", "vehicle_uuid"))
            if (raw.isBlank() && !isRequiredParent) {
                continue
            }
            if (!AdxCanonicalJson.isValidSyncUuid(raw)) {
                return "Referência '$key' contém UUID inválido: '$raw' (RFC 4122 minúsculo obrigatório)."
            }
            if (isRequiredParent && raw !in knownUuids) {
                return "Referência pai ausente: '$key'='$raw' não existe no pacote nem no mapeamento local."
            }
        }
        if (record.entityType == "trip_entries") {
            val nested = extractNestedKmReimbursementObject(p)
            if (nested != null) {
                val nestedRefKeys = listOf(
                    "kmRateConfigUuid", "km_rate_config_uuid",
                    "linkedFinancialEntryUuid", "linked_financial_entry_uuid",
                    "financialEntryUuid", "financial_entry_uuid",
                    "linkedTransactionUuid", "linked_transaction_uuid"
                )
                for (key in nestedRefKeys) {
                    val raw = nested.stringOrNull(key) ?: continue
                    if (raw.isBlank()) continue
                    if (!AdxCanonicalJson.isValidSyncUuid(raw)) {
                        return "Referência aninhada 'kmReimbursement.$key' contém UUID inválido: '$raw' (RFC 4122 minúsculo obrigatório)."
                    }
                }
            }
        }
        return null
    }

    private fun extractNestedKmReimbursementObject(p: AdxJsonValue.Obj): AdxJsonValue.Obj? =
        p.objOrNull("kmReimbursement")
            ?: p.objOrNull("km_reimbursement")
            ?: p.objOrNull("reimbursement")

    private fun extractReceivedAtMillis(root: AdxJsonValue.Obj, nested: AdxJsonValue.Obj?): Long? =
        nested?.longOrNull("receivedAtMillis")
            ?: nested?.longOrNull("received_at_millis")
            ?: nested?.longOrNull("receivedDateMillis")
            ?: nested?.longOrNull("received_date_millis")
            ?: root.longOrNull("receivedAtMillis")
            ?: root.longOrNull("received_at_millis")
            ?: root.longOrNull("receivedDateMillis")
            ?: root.longOrNull("received_date_millis")

    private fun extractLinkedFinancialEntryUuid(root: AdxJsonValue.Obj, nested: AdxJsonValue.Obj?): String? =
        nested?.stringOrNull("linkedFinancialEntryUuid")
            ?: nested?.stringOrNull("linked_financial_entry_uuid")
            ?: nested?.stringOrNull("financialEntryUuid")
            ?: nested?.stringOrNull("financial_entry_uuid")
            ?: nested?.stringOrNull("linkedTransactionUuid")
            ?: nested?.stringOrNull("linked_transaction_uuid")
            ?: root.stringOrNull("linkedFinancialEntryUuid")
            ?: root.stringOrNull("linked_financial_entry_uuid")
            ?: root.stringOrNull("financialEntryUuid")
            ?: root.stringOrNull("financial_entry_uuid")
            ?: root.stringOrNull("linkedTransactionUuid")
            ?: root.stringOrNull("linked_transaction_uuid")

    private fun parseMoneyFromNestedOrRoot(
        nested: AdxJsonValue.Obj?,
        root: AdxJsonValue.Obj,
        centsKeys: List<String>,
        decimalKeys: List<String>
    ): Long? {
        if (nested != null) {
            AdxCanonicalJson.parseMoneyToCents(nested, centsKeys, decimalKeys)?.let { return it }
        }
        return AdxCanonicalJson.parseMoneyToCents(root, centsKeys, decimalKeys)
    }

    private fun parseKmRateCents(p: AdxJsonValue.Obj): Long? =
        AdxCanonicalJson.parseMoneyToCents(
            p,
            centsKeys = listOf(
                "appliedRatePerKmCents", "applied_rate_per_km_cents",
                "ratePerKmCents", "rate_per_km_cents",
                "valuePerKmCents", "value_per_km_cents",
                "kmRateCents", "km_rate_cents",
                "rateCents", "rate_cents",
                "amountCents", "amount_cents"
            ),
            decimalKeys = listOf(
                "appliedRatePerKmBrl", "applied_rate_per_km_brl", "appliedRatePerKm",
                "ratePerKmBrl", "rate_per_km_brl", "ratePerKm", "rate_per_km",
                "valuePerKmBrl", "value_per_km_brl", "valuePerKm", "value_per_km",
                "kmRateBrl", "km_rate_brl", "kmRate", "km_rate",
                "rateBrl", "rate_brl", "rate",
                "amountBrl", "amount_brl", "amount"
            )
        )

    private fun parseTollAmountCents(p: AdxJsonValue.Obj): Long? =
        AdxCanonicalJson.parseMoneyToCents(
            p,
            centsKeys = listOf(
                "amountCents", "amount_cents",
                "tollCostCents", "toll_cost_cents",
                "totalAmountCents", "total_amount_cents",
                "valueCents", "value_cents"
            ),
            decimalKeys = listOf(
                "amountBrl", "amount_brl",
                "tollCost", "toll_cost",
                "totalAmount", "total_amount",
                "amount", "value", "valor"
            )
        )

    private fun parseRevenueAmountCents(p: AdxJsonValue.Obj): Long? =
        AdxCanonicalJson.parseMoneyToCents(
            p,
            centsKeys = listOf(
                "amountCents", "amount_cents",
                "plannedAmountCents", "planned_amount_cents",
                "expectedAmountCents", "expected_amount_cents",
                "totalAmountCents", "total_amount_cents",
                "amountDueCents", "amount_due_cents",
                "dueAmountCents", "due_amount_cents",
                "estimatedAmountCents", "estimated_amount_cents",
                "calculatedAmountCents", "calculated_amount_cents",
                "reimbursementAmountCents", "reimbursement_amount_cents",
                "receivableAmountCents", "receivable_amount_cents",
                "grossAmountCents", "gross_amount_cents",
                "netAmountCents", "net_amount_cents",
                "valueCents", "value_cents"
            ),
            decimalKeys = listOf(
                "amountBrl", "amount_brl",
                "plannedAmountBrl", "planned_amount_brl",
                "expectedAmountBrl", "expected_amount_brl",
                "totalAmountBrl", "total_amount_brl",
                "amountDueBrl", "amount_due_brl",
                "dueAmountBrl", "due_amount_brl",
                "estimatedAmountBrl", "estimated_amount_brl",
                "reimbursementAmountBrl", "reimbursement_amount_brl",
                "receivableAmountBrl", "receivable_amount_brl",
                "grossAmountBrl", "gross_amount_brl",
                "netAmountBrl", "net_amount_brl",
                "valueBrl", "value_brl",
                "amount",
                "plannedAmount", "planned_amount",
                "expectedAmount", "expected_amount",
                "totalAmount", "total_amount",
                "amountDue", "amount_due",
                "dueAmount", "due_amount",
                "estimatedAmount", "estimated_amount",
                "reimbursementAmount", "reimbursement_amount",
                "receivableAmount", "receivable_amount",
                "grossAmount", "gross_amount",
                "netAmount", "net_amount",
                "value", "valor"
            )
        )

    private fun parseReimbursementReceivedCents(p: AdxJsonValue.Obj): Long? =
        AdxCanonicalJson.parseMoneyToCents(
            p,
            centsKeys = listOf(
                "amountReceivedCents", "amount_received_cents",
                "receivedAmountCents", "received_amount_cents",
                "paidAmountCents", "paid_amount_cents"
            ),
            decimalKeys = listOf(
                "amountReceivedBrl", "amount_received_brl",
                "receivedAmountBrl", "received_amount_brl",
                "paidAmountBrl", "paid_amount_brl",
                "amountReceived", "amount_received",
                "receivedAmount", "received_amount",
                "paidAmount", "paid_amount"
            )
        )

    private fun parseReimbursementRequestedCents(p: AdxJsonValue.Obj): Long? =
        AdxCanonicalJson.parseMoneyToCents(
            p,
            centsKeys = listOf(
                "amountRequestedCents", "amount_requested_cents",
                "requestedAmountCents", "requested_amount_cents"
            ),
            decimalKeys = listOf(
                "amountRequestedBrl", "amount_requested_brl",
                "requestedAmountBrl", "requested_amount_brl",
                "amountRequested", "amount_requested",
                "requestedAmount", "requested_amount"
            )
        )

    private fun resolveRateFromKmConfigMapping(mapping: AdxEntityMappingEntity?): Long? {
        val raw = mapping?.metadataJson?.takeIf { it.isNotBlank() } ?: return null
        return try {
            val obj = AdxCanonicalJson.parseObject(raw)
            parseKmRateCents(obj)
        } catch (_: Exception) {
            null
        }
    }

    private fun buildTripReimbursementMetadataJson(
        originalPayload: AdxJsonValue.Obj,
        snapshot: AdxKmReimbursementPayloadV1,
        localReimbursementId: String?,
        localCashFlowTransactionId: String?
    ): String {
        val snapMap = linkedMapOf<String, AdxJsonValue>(
            "trip_sync_uuid" to AdxJsonValue.Str(snapshot.tripSyncUuid),
            "reimbursable_distance_km" to AdxJsonValue.Num(snapshot.reimbursableDistanceKm.toString()),
            "applied_rate_per_km_cents" to AdxJsonValue.Num(snapshot.appliedRatePerKmCents.toString()),
            "estimated_amount_cents" to AdxJsonValue.Num(snapshot.estimatedAmountCents.toString()),
            "amount_due_cents" to AdxJsonValue.Num(snapshot.amountDueCents.toString()),
            "reimbursement_status" to AdxJsonValue.Str(snapshot.rawStatus ?: "PENDING_DUE"),
            "amount_requested_cents" to AdxJsonValue.Num(snapshot.amountRequestedCents.toString()),
            "amount_received_cents" to AdxJsonValue.Num(snapshot.amountReceivedCents.toString())
        )
        snapshot.kmRateConfigUuid?.let { snapMap["km_rate_config_uuid"] = AdxJsonValue.Str(it) }
        snapshot.requestedAtMillis?.let { snapMap["requested_at_millis"] = AdxJsonValue.Num(it.toString()) }
        snapshot.receivedAtMillis?.let { snapMap["received_at_millis"] = AdxJsonValue.Num(it.toString()) }
        snapshot.linkedFinancialEntryUuid?.let { snapMap["linked_financial_entry_uuid"] = AdxJsonValue.Str(it) }
        localReimbursementId?.let { snapMap["local_reimbursement_id"] = AdxJsonValue.Str(it) }
        localCashFlowTransactionId?.let { snapMap["local_cash_flow_transaction_id"] = AdxJsonValue.Str(it) }

        val merged = LinkedHashMap<String, AdxJsonValue>(originalPayload.entries)
        merged["_vexfin_km_reimbursement_snapshot"] = AdxJsonValue.Obj(snapMap)
        return AdxCanonicalJson.canonicalize(AdxJsonValue.Obj(merged))
    }

    private fun resolveLocalVehicleId(
        vehicleUuid: String?,
        mappings: Map<String, AdxEntityMappingEntity>,
        vehicles: Map<String, VehicleEntity>
    ): String {
        if (vehicleUuid != null) {
            mappings[vehicleUuid]?.localEntityId?.let { return it }
            vehicles.values.firstOrNull { it.externalVehicleId == vehicleUuid || it.id == vehicleUuid }?.id?.let { return it }
            return vehicleUuid
        }
        return vehicles.keys.firstOrNull() ?: "veh_adx_unassigned"
    }

    private fun extractEventDateMillis(p: AdxJsonValue.Obj, fallback: Long): Long =
        p.longOrNull("eventDateMillis")
            ?: p.longOrNull("event_date_millis")
            ?: p.longOrNull("competencyDateMillis")
            ?: p.longOrNull("competency_date_millis")
            ?: p.longOrNull("dateMillis")
            ?: p.longOrNull("date_millis")
            ?: p.longOrNull("paidAtMillis")
            ?: p.longOrNull("paid_at_millis")
            ?: p.longOrNull("receivedAtMillis")
            ?: p.longOrNull("received_at_millis")
            ?: p.longOrNull("dueDateMillis")
            ?: p.longOrNull("due_date_millis")
            ?: fallback

    private fun parseStatus(p: AdxJsonValue.Obj, defaultStatus: TransactionStatus): TransactionStatus {
        val raw = (p.stringOrNull("status") ?: return defaultStatus).uppercase()
        return when (raw) {
            "SETTLED", "PAID", "RECEIVED", "PAGO", "RECEBIDO", "LIQUIDADO" -> TransactionStatus.SETTLED
            "PARTIALLY_SETTLED", "PARTIAL", "PARCIAL" -> TransactionStatus.PARTIALLY_SETTLED
            "DUE", "OVERDUE", "VENCIDO", "A_VENCER" -> TransactionStatus.DUE
            "PLANNED", "PENDING", "PREVISTO" -> TransactionStatus.PLANNED
            "CANCELLED", "CANCELED", "CANCELADO" -> TransactionStatus.CANCELLED
            else -> defaultStatus
        }
    }

    private suspend fun commitAtomic(dryRun: Boolean, block: suspend () -> Unit) {
        if (!dryRun) {
            runInTransaction(block)
        }
    }

    private suspend fun recordLegacyImportLog(
        pkg: AdxParsedPackageV1,
        record: AdxEntityRecordV1,
        localId: String
    ) {
        adxImportDao.insert(
            AdxImportLogEntity(
                packageId = pkg.manifest.packageId,
                recordExternalId = record.syncUuid,
                recordType = record.entityType.uppercase(),
                checksum = record.contentDigest,
                importStatus = "ACCEPTED",
                localEntityId = localId
            )
        )
    }

    private fun acceptedItem(record: AdxEntityRecordV1, localId: String, detail: String) =
        AdxReceiptItemConfirmationV1(
            syncUuid = record.syncUuid,
            entityType = record.entityType,
            changeId = record.changeId,
            changeSequence = record.changeSequence,
            contentDigest = record.contentDigest,
            outcome = AdxReceiptItemOutcomeV1.ACCEPTED,
            reason = detail,
            localEntityId = localId
        )

    private fun rejectedItem(record: AdxEntityRecordV1, detail: String) =
        AdxReceiptItemConfirmationV1(
            syncUuid = record.syncUuid,
            entityType = record.entityType,
            changeId = record.changeId,
            changeSequence = record.changeSequence,
            contentDigest = record.contentDigest,
            outcome = AdxReceiptItemOutcomeV1.REJECTED,
            reason = detail
        )

    /**
     * Computes contiguous confirmed cursor:
     * Advances ONLY through items with confirmed outcomes (ACCEPTED / DUPLICATE / SUPERSEDED).
     * Stops IMMEDIATELY before the first REJECTED or CONFLICT item so gaps are never confirmed.
     */
    internal fun computeContinuousConfirmedCursor(
        pkg: AdxParsedPackageV1,
        orderedConfirmations: List<AdxReceiptItemConfirmationV1>
    ): String? {
        if (orderedConfirmations.isEmpty()) return pkg.manifest.sourceCursorEnd
        var lastConfirmedCursor: String? = null
        var encounteredGap = false
        for (item in orderedConfirmations) {
            val isConfirmed = item.outcome == AdxReceiptItemOutcomeV1.ACCEPTED ||
                item.outcome == AdxReceiptItemOutcomeV1.DUPLICATE ||
                item.outcome == AdxReceiptItemOutcomeV1.SUPERSEDED
            if (!isConfirmed) {
                encounteredGap = true
                break
            }
            lastConfirmedCursor = item.changeId ?: "seq:${item.changeSequence}"
        }
        return if (!encounteredGap && pkg.manifest.sourceCursorEnd != null) {
            pkg.manifest.sourceCursorEnd
        } else {
            lastConfirmedCursor
        }
    }

    private fun finalizeAndSignReceipt(
        pkg: AdxParsedPackageV1,
        now: Long,
        dryRun: Boolean,
        confirmations: List<AdxReceiptItemConfirmationV1>,
        attachmentsImported: Int,
        overrideStatus: AdxReceiptStatusV1? = null,
        overrideCursor: String? = null
    ): AdxReceiptV1 {
        val imported = confirmations.count { it.outcome == AdxReceiptItemOutcomeV1.ACCEPTED && !it.isUpdate && !it.isTombstone }
        val updated = confirmations.count { it.outcome == AdxReceiptItemOutcomeV1.ACCEPTED && it.isUpdate && !it.isTombstone }
        val deleted = confirmations.count { it.outcome == AdxReceiptItemOutcomeV1.ACCEPTED && it.isTombstone }
        val duplicated = confirmations.count { it.outcome == AdxReceiptItemOutcomeV1.DUPLICATE || it.outcome == AdxReceiptItemOutcomeV1.SUPERSEDED }
        val rejected = confirmations.count { it.outcome == AdxReceiptItemOutcomeV1.REJECTED }
        val conflicts = confirmations.count { it.outcome == AdxReceiptItemOutcomeV1.CONFLICT }

        val confirmedTotal = imported + updated + deleted + duplicated
        val overallStatus = overrideStatus ?: when {
            (rejected > 0 || conflicts > 0) && confirmedTotal > 0 -> AdxReceiptStatusV1.PARTIAL_ACK
            conflicts > 0 && confirmedTotal == 0 -> AdxReceiptStatusV1.CONFLICT_PENDING
            rejected > 0 && confirmedTotal == 0 -> AdxReceiptStatusV1.REJECTED
            else -> AdxReceiptStatusV1.ACCEPTED
        }

        val confirmedCursor = overrideCursor ?: computeContinuousConfirmedCursor(pkg, confirmations)
        val receiptId = "ADXR1-${UUID.randomUUID().toString().take(12).uppercase()}"
        val traceId = UUID.randomUUID().toString().lowercase()
        val pubB64 = AdxCryptoSecurity.encodePublicKeyBase64(trustStore.getReceiverPublicKey())

        val unsigned = AdxReceiptV1(
            receiptId = receiptId,
            traceId = traceId,
            originApp = pkg.manifest.sourceApp,
            destinationApp = AdxProtocolConstants.DESTINATION_APP,
            packageId = pkg.manifest.packageId,
            protocolVersion = pkg.manifest.protocolVersion,
            syncType = pkg.manifest.syncType,
            processedAtMillis = now,
            packageDigest = pkg.integrity.rootDigest,
            overallStatus = overallStatus,
            confirmedCursor = confirmedCursor,
            dryRun = dryRun,
            importedCount = imported,
            updatedCount = updated,
            duplicateCount = duplicated,
            deletedCount = deleted,
            rejectedCount = rejected,
            conflictCount = conflicts,
            attachmentsImportedCount = attachmentsImported,
            itemConfirmations = confirmations,
            signatureAlgorithm = AdxCryptoSecurity.SIGNATURE_ALGORITHM_LABEL,
            signerKeyId = trustStore.getReceiverKeyId(),
            signerPublicKeyBase64 = pubB64,
            signatureBase64 = ""
        )

        val payloadToSign = unsigned.toCanonicalJson(includeSignature = false).toByteArray(StandardCharsets.UTF_8)
        val sigBytes = trustStore.signWithReceiverKey(payloadToSign)
        val sigB64 = Base64.getEncoder().encodeToString(sigBytes)
        return unsigned.copy(signatureBase64 = sigB64)
    }

    private fun buildRejectedPackageReceipt(
        pkg: AdxParsedPackageV1,
        dryRun: Boolean,
        reason: String
    ): AdxReceiptV1 {
        val now = System.currentTimeMillis()
        val item = AdxReceiptItemConfirmationV1(
            syncUuid = "00000000-0000-4000-8000-000000000000",
            entityType = "package",
            changeId = null,
            changeSequence = 0L,
            contentDigest = pkg.integrity.rootDigest,
            outcome = AdxReceiptItemOutcomeV1.REJECTED,
            reason = reason
        )
        return finalizeAndSignReceipt(
            pkg = pkg,
            now = now,
            dryRun = dryRun,
            confirmations = listOf(item),
            attachmentsImported = 0,
            overrideStatus = AdxReceiptStatusV1.REJECTED,
            overrideCursor = null
        )
    }
}
