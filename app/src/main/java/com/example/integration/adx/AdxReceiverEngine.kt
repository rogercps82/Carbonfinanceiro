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

        private const val RATE_SOURCE_EXPLICIT = "EXPLICIT"
        private const val RATE_SOURCE_KM_CONFIG = "KM_RATE_CONFIG"
        private const val RATE_SOURCE_VEHICLE_DEFAULT = "VEHICLE_DEFAULT"
        private const val RATE_SOURCE_FALLBACK = "FALLBACK"

        private val MIRROR_RELATIONS = setOf(
            "MIRRORS", "MIRRORS_EXPENSE", "MIRROR_OF", "FINANCIAL_MIRROR",
            "REPRESENTS_EVENT", "LINKED_EXPENSE", "REIMBURSES_TRIP", "MIRRORS_REIMBURSEMENT",
            "MIRRORS_MAINTENANCE", "MIRRORS_FUEL", "MIRRORS_TOLL", "MIRRORS_TRIP"
        )
        private val MIRROR_TARGET_TYPES = setOf(
            "fuel_entries", "maintenance_entries", "toll_entries", "trip_entries"
        )
        private val PAYMENT_REVENUE_RELATIONS = setOf(
            "SETTLES_REVENUE", "PAYS_REVENUE", "PAYMENT_FOR_REVENUE", "ALLOCATED_TO_REVENUE",
            "CONSOLIDATES_REVENUE", "COVERS_REVENUE", "COVERS_REIMBURSEMENT",
            "PAID_BY", "HAS_PAYMENT", "SETTLED_BY", "REVENUE_PAYMENT"
        )
        private val KM_RATE_RELATIONS = setOf(
            "USES_KM_RATE_CONFIG", "APPLIES_KM_RATE_CONFIG", "KM_RATE_CONFIG"
        )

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

        // Persist a recoverable package marker BEFORE any entity mapping can reference packageId.
        // If Android terminates the process mid-import, mappings will never point to a missing
        // package-history row. PARTIAL_ACK is intentionally used as the valid in-progress state;
        // the final signed receipt replaces it with the actual terminal status.
        if (!dryRun) {
            runInTransaction {
                adxReceiverDao.upsertPackageHistory(
                    AdxPackageHistoryEntity(
                        packageId = pkg.manifest.packageId,
                        sourceApp = pkg.manifest.sourceApp,
                        protocolVersion = pkg.manifest.protocolVersion,
                        syncType = pkg.manifest.syncType.name,
                        profile = pkg.manifest.profile,
                        packageDigest = pkg.integrity.rootDigest,
                        overallStatus = AdxReceiptStatusV1.PARTIAL_ACK.name,
                        confirmedCursor = null,
                        acceptedCount = 0,
                        updatedCount = 0,
                        duplicateCount = 0,
                        deletedCount = 0,
                        rejectedCount = 0,
                        conflictCount = 0,
                        processedAtMillis = now
                    )
                )
            }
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
        val mirrorTargetsByFinancialUuid = mutableMapOf<String, MutableSet<String>>()
        pkg.links.forEach { link ->
            val rel = link.relationType.trim().uppercase()
            if (rel in MIRROR_RELATIONS) {
                if (link.sourceEntityType == "financial_entries" && link.targetEntityType in MIRROR_TARGET_TYPES) {
                    mirrorTargetsByFinancialUuid.getOrPut(link.sourceSyncUuid) { linkedSetOf() }.add(link.targetSyncUuid)
                } else if (link.targetEntityType == "financial_entries" && link.sourceEntityType in MIRROR_TARGET_TYPES) {
                    mirrorTargetsByFinancialUuid.getOrPut(link.targetSyncUuid) { linkedSetOf() }.add(link.sourceSyncUuid)
                }
            }
        }
        // Also register financial_entries explicitly referenced by trip_entries.kmReimbursement.linkedFinancialEntryUuid
        pkg.entities.filter { it.entityType == "trip_entries" }.forEach { tripRec ->
            val reimbObj = extractNestedKmReimbursementObject(tripRec.payload)
            val linkedFinUuid = extractLinkedFinancialEntryUuid(tripRec.payload, reimbObj)
            if (linkedFinUuid != null) {
                mirrorTargetsByFinancialUuid.getOrPut(linkedFinUuid) { linkedSetOf() }.add(tripRec.syncUuid)
            }
        }

        // Track batches that have individual toll_entries to block aggregate tollCost double counting
        val batchesWithIndividualTolls = pkg.entities
            .filter { it.entityType == "toll_entries" }
            .mapNotNull {
                it.payload.stringOrNull("tollBatchUuid")
                    ?: it.payload.stringOrNull("toll_batch_uuid")
                    ?: it.payload.stringOrNull("batchUuid")
                    ?: it.payload.stringOrNull("batch_uuid")
            }
            .filter { it.isNotBlank() }
            .toSet()

        // Index link graph for KM reimbursements, toll reimbursements, trip cost associations, audit logs, and payments
        val revenueKmTripMap = mutableMapOf<String, String>()
        val revenueDerivedTripMap = mutableMapOf<String, String>()
        val tripAssociatedTollsMap = mutableMapOf<String, MutableList<String>>()
        val costLinkedTripsMap = mutableMapOf<String, MutableList<String>>()
        val revenueDirectTollMap = mutableMapOf<String, MutableList<String>>()
        val tripKmRateConfigMap = mutableMapOf<String, String>()
        val revenueKmRateConfigMap = mutableMapOf<String, String>()
        val auditToTollMap = mutableMapOf<String, String>()
        val auditToBatchMap = mutableMapOf<String, String>()
        val auditToTripMap = mutableMapOf<String, String>()
        val paymentToRevenuesMap = mutableMapOf<String, MutableList<String>>()

        pkg.links.forEach { link ->
            val rel = link.relationType.trim().uppercase()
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

            if (rel in KM_RATE_RELATIONS) {
                if (link.sourceEntityType == "trip_entries" && link.targetEntityType == "km_rate_configs") {
                    tripKmRateConfigMap[link.sourceSyncUuid] = link.targetSyncUuid
                } else if (link.sourceEntityType == "km_rate_configs" && link.targetEntityType == "trip_entries") {
                    tripKmRateConfigMap[link.targetSyncUuid] = link.sourceSyncUuid
                } else if (link.sourceEntityType == "revenue_entries" && link.targetEntityType == "km_rate_configs") {
                    revenueKmRateConfigMap[link.sourceSyncUuid] = link.targetSyncUuid
                } else if (link.sourceEntityType == "km_rate_configs" && link.targetEntityType == "revenue_entries") {
                    revenueKmRateConfigMap[link.targetSyncUuid] = link.sourceSyncUuid
                }
            }

            if (rel in setOf("ASSOCIATED_WITH_TRIP", "TOLL_FOR_TRIP", "TRIP_TOLL")) {
                if (link.sourceEntityType == "toll_entries" && link.targetEntityType == "trip_entries") {
                    tripAssociatedTollsMap.getOrPut(link.targetSyncUuid) { mutableListOf() }.add(link.sourceSyncUuid)
                    costLinkedTripsMap.getOrPut(link.sourceSyncUuid) { mutableListOf() }.add(link.targetSyncUuid)
                } else if (link.sourceEntityType == "trip_entries" && link.targetEntityType == "toll_entries") {
                    tripAssociatedTollsMap.getOrPut(link.sourceSyncUuid) { mutableListOf() }.add(link.targetSyncUuid)
                    costLinkedTripsMap.getOrPut(link.targetSyncUuid) { mutableListOf() }.add(link.sourceSyncUuid)
                }
            }

            if (rel in setOf("ASSOCIATED_WITH_TRIP", "FUEL_FOR_TRIP", "TRIP_FUEL", "MAINTENANCE_FOR_TRIP", "TRIP_MAINTENANCE", "DERIVED_FROM_TRIP")) {
                if (link.sourceEntityType in setOf("fuel_entries", "maintenance_entries", "toll_entries") && link.targetEntityType == "trip_entries") {
                    costLinkedTripsMap.getOrPut(link.sourceSyncUuid) { mutableListOf() }.add(link.targetSyncUuid)
                } else if (link.sourceEntityType == "trip_entries" && link.targetEntityType in setOf("fuel_entries", "maintenance_entries", "toll_entries")) {
                    costLinkedTripsMap.getOrPut(link.targetSyncUuid) { mutableListOf() }.add(link.sourceSyncUuid)
                }
            }

            if (rel in setOf("REIMBURSES_TOLL", "TOLL_REIMBURSEMENT_REVENUE", "AUDITS_TOLL_ENTRY")) {
                if (link.sourceEntityType == "toll_entries" && link.targetEntityType == "revenue_entries") {
                    revenueDirectTollMap.getOrPut(link.targetSyncUuid) { mutableListOf() }.add(link.sourceSyncUuid)
                } else if (link.sourceEntityType == "revenue_entries" && link.targetEntityType == "toll_entries") {
                    revenueDirectTollMap.getOrPut(link.sourceSyncUuid) { mutableListOf() }.add(link.targetSyncUuid)
                }
            }

            if (rel == "AUDITS_TOLL_ENTRY") {
                if (link.sourceEntityType == "toll_reimbursement_history" && link.targetEntityType == "toll_entries") {
                    auditToTollMap[link.sourceSyncUuid] = link.targetSyncUuid
                } else if (link.sourceEntityType == "toll_entries" && link.targetEntityType == "toll_reimbursement_history") {
                    auditToTollMap[link.targetSyncUuid] = link.sourceSyncUuid
                }
            }
            if (rel == "BELONGS_TO_BATCH") {
                if (link.sourceEntityType == "toll_reimbursement_history" && link.targetEntityType == "toll_import_batches") {
                    auditToBatchMap[link.sourceSyncUuid] = link.targetSyncUuid
                } else if (link.sourceEntityType == "toll_import_batches" && link.targetEntityType == "toll_reimbursement_history") {
                    auditToBatchMap[link.targetSyncUuid] = link.sourceSyncUuid
                }
            }
            if (rel in setOf("DERIVED_FROM_TRIP", "ASSOCIATED_WITH_TRIP")) {
                if (link.sourceEntityType == "toll_reimbursement_history" && link.targetEntityType == "trip_entries") {
                    auditToTripMap[link.sourceSyncUuid] = link.targetSyncUuid
                } else if (link.sourceEntityType == "trip_entries" && link.targetEntityType == "toll_reimbursement_history") {
                    auditToTripMap[link.targetSyncUuid] = link.sourceSyncUuid
                }
            }

            if (rel in PAYMENT_REVENUE_RELATIONS) {
                if (link.sourceEntityType == "revenue_payments" && link.targetEntityType == "revenue_entries") {
                    paymentToRevenuesMap.getOrPut(link.sourceSyncUuid) { mutableListOf() }.add(link.targetSyncUuid)
                } else if (link.sourceEntityType == "revenue_entries" && link.targetEntityType == "revenue_payments") {
                    paymentToRevenuesMap.getOrPut(link.targetSyncUuid) { mutableListOf() }.add(link.sourceSyncUuid)
                }
            }
        }

        // Index tolls already covered by incoming or existing revenue_entries reimbursements so toll_reimbursement_history never duplicates them
        val tollCoveredByRevenueMap = mutableMapOf<String, String>()
        existingMappings.values
            .filter { it.entityType == "revenue_entries" && !it.isDeleted }
            .forEach { m ->
                extractStringArrayFromMeta(m.metadataJson, "_vexfin_covered_tolls").forEach { tollUuid ->
                    tollCoveredByRevenueMap[tollUuid] = m.syncUuid
                }
            }
        revenueDirectTollMap.forEach { (revUuid, tollUuids) ->
            tollUuids.forEach { tollUuid -> tollCoveredByRevenueMap[tollUuid] = revUuid }
        }
        pkg.entities.filter { it.entityType == "revenue_entries" }.forEach { revRec ->
            val isKm = revRec.syncUuid in revenueKmTripMap || isKmReimbursementPayload(revRec.payload)
            if (!isKm) {
                val tripUuid = revenueDerivedTripMap[revRec.syncUuid]
                    ?: revRec.payload.stringOrNull("tripEntryUuid")?.takeIf { it.isNotBlank() }
                    ?: revRec.payload.stringOrNull("trip_entry_uuid")?.takeIf { it.isNotBlank() }
                if (tripUuid != null && (tripUuid in tripAssociatedTollsMap || isTollReimbursementPayload(revRec.payload))) {
                    tripAssociatedTollsMap[tripUuid].orEmpty().forEach { tollUuid ->
                        tollCoveredByRevenueMap[tollUuid] = revRec.syncUuid
                    }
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
                mirrorTargetsByFinancialUuid = mirrorTargetsByFinancialUuid,
                batchesWithIndividualTolls = batchesWithIndividualTolls,
                conflictsToPersist = conflictsToPersist,
                revenueKmTripMap = revenueKmTripMap,
                revenueDerivedTripMap = revenueDerivedTripMap,
                tripAssociatedTollsMap = tripAssociatedTollsMap,
                costLinkedTripsMap = costLinkedTripsMap,
                revenueDirectTollMap = revenueDirectTollMap,
                tripKmRateConfigMap = tripKmRateConfigMap,
                revenueKmRateConfigMap = revenueKmRateConfigMap,
                auditToTollMap = auditToTollMap,
                auditToBatchMap = auditToBatchMap,
                auditToTripMap = auditToTripMap,
                paymentToRevenuesMap = paymentToRevenuesMap,
                tollCoveredByRevenueMap = tollCoveredByRevenueMap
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
                existingVehicleEvents = existingVehicleEvents,
                existingReimbursements = existingReimbursements,
                conflictsToPersist = conflictsToPersist
            )
            confirmations.add(confirmation)
        }

        // Persist validated attachments linked strictly to recognized & accepted syncUuids (never rejected entities or dangling orphans!)
        var attachmentsImported = 0
        val attachmentsToPersist = mutableListOf<AdxAttachmentEntity>()
        for (att in pkg.attachments) {
            val relatedAccepted = existingMappings.containsKey(att.relatedSyncUuid)
            if (!relatedAccepted) continue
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
                attachmentsToPersist.add(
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
                val newlyPersistedConflictIds = hashSetOf<String>()
                for (conflict in conflictsToPersist) {
                    val alreadyOpen = adxReceiverDao.getUnresolvedConflictsForSyncUuid(conflict.syncUuid)
                        .any { it.packageId == conflict.packageId && it.conflictCode == conflict.conflictCode }
                    if (!alreadyOpen) {
                        adxReceiverDao.upsertConflict(conflict)
                        newlyPersistedConflictIds.add(conflict.id)
                    }
                }

                // Resolve prior OPEN / PENDING_MANUAL conflicts ONLY after verified item acceptance, update,
                // or confirmed idempotency proving the record/tombstone is already applied locally.
                // Never delete conflicts and never overwrite the original conflict reason.
                for (conf in orderedConfirmations) {
                    val isProvenResolved = when (conf.outcome) {
                        AdxReceiptItemOutcomeV1.ACCEPTED -> true
                        AdxReceiptItemOutcomeV1.DUPLICATE -> {
                            val currentMap = existingMappings[conf.syncUuid]
                            if (conf.isTombstone) {
                                currentMap != null && currentMap.isDeleted
                            } else {
                                currentMap != null && !currentMap.isDeleted &&
                                    currentMap.contentDigest == conf.contentDigest
                            }
                        }
                        else -> false
                    }
                    if (!isProvenResolved) continue

                    val unresolved = adxReceiverDao.getUnresolvedConflictsForSyncUuid(conf.syncUuid)
                    for (openConflict in unresolved) {
                        if (openConflict.id in newlyPersistedConflictIds) continue
                        val isTombstoneConflict = openConflict.conflictCode == "CLOSED_PERIOD_TOMBSTONE_CONFLICT"
                        if (isTombstoneConflict != conf.isTombstone) continue

                        adxReceiverDao.upsertConflict(
                            openConflict.copy(resolutionStatus = "RESOLVED")
                        )
                        auditLogDao.insert(
                            AuditLogEntity(
                                entityType = "ADX_CONFLICT",
                                entityId = openConflict.id,
                                action = "RESOLVED",
                                summary = "Conflito ADX ${openConflict.conflictCode} (syncUuid=${openConflict.syncUuid}) resolvido após confirmação ${conf.outcome.name} no pacote ${pkg.manifest.packageId}. Motivo original: ${openConflict.reason}",
                                actor = pkg.manifest.sourceApp,
                                timestampMillis = now
                            )
                        )
                    }
                }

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
                attachmentsToPersist.forEach { attachmentEntity ->
                    adxReceiverDao.upsertAttachment(attachmentEntity)
                }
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
        mirrorTargetsByFinancialUuid: Map<String, Set<String>>,
        batchesWithIndividualTolls: Set<String>,
        conflictsToPersist: MutableList<AdxConflictEntity>,
        revenueKmTripMap: Map<String, String>,
        revenueDerivedTripMap: Map<String, String>,
        tripAssociatedTollsMap: Map<String, List<String>>,
        costLinkedTripsMap: Map<String, List<String>>,
        revenueDirectTollMap: Map<String, List<String>>,
        tripKmRateConfigMap: Map<String, String>,
        revenueKmRateConfigMap: Map<String, String>,
        auditToTollMap: Map<String, String>,
        auditToBatchMap: Map<String, String>,
        auditToTripMap: Map<String, String>,
        paymentToRevenuesMap: Map<String, List<String>>,
        tollCoveredByRevenueMap: MutableMap<String, String>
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

        // 3. Closed/reconciled period protection for dated financial events, payments, audits, and existing linked transactions
        val eventDateMillis = extractEventDateMillis(payload, now)
        if (record.entityType !in setOf("vehicles", "km_rate_configs", "maintenance_plans", "toll_import_batches")) {
            val revenueGuardDecision = if (record.entityType == "revenue_entries") {
                evaluateRevenueEntryPeriodGuard(
                    record = record,
                    prior = prior,
                    eventDateMillis = eventDateMillis,
                    incomingByUuid = incomingByUuid,
                    existingMappings = existingMappings,
                    existingPeriods = existingPeriods,
                    existingVehicles = existingVehicles,
                    existingTransactions = existingTransactions,
                    existingVehicleEvents = existingVehicleEvents,
                    existingReimbursements = existingReimbursements,
                    revenueKmTripMap = revenueKmTripMap,
                    revenueDerivedTripMap = revenueDerivedTripMap,
                    tripAssociatedTollsMap = tripAssociatedTollsMap,
                    revenueDirectTollMap = revenueDirectTollMap,
                    tripKmRateConfigMap = tripKmRateConfigMap,
                    revenueKmRateConfigMap = revenueKmRateConfigMap
                )
            } else {
                null
            }

            if (revenueGuardDecision is RevenuePeriodGuardDecision.Conflict) {
                conflictsToPersist.add(
                    AdxConflictEntity(
                        packageId = pkg.manifest.packageId,
                        changeId = record.changeId,
                        syncUuid = record.syncUuid,
                        entityType = record.entityType,
                        conflictCode = "CLOSED_PERIOD_CONFLICT",
                        reason = revenueGuardDecision.reason,
                        resolutionStatus = "OPEN",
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
                    reason = revenueGuardDecision.reason,
                    localEntityId = prior?.localEntityId
                )
            }

            if (revenueGuardDecision !is RevenuePeriodGuardDecision.Allowed) {
                val datesToProtect = linkedSetOf(eventDateMillis)
                extractReceivedAtMillis(payload, null)?.let { datesToProtect.add(it) }
                (payload.longOrNull("changedAt") ?: payload.longOrNull("changed_at"))?.let { datesToProtect.add(it) }
                extractDueDateMillisOrNull(payload)?.let { dueMs ->
                    val inferredStatus = parseStatus(payload, TransactionStatus.PLANNED)
                    if (inferredStatus != TransactionStatus.SETTLED) {
                        datesToProtect.add(dueMs)
                    }
                }
                if (prior != null) {
                    val priorTx = existingTransactions[prior.localEntityId]
                        ?: prior.secondaryLocalId?.let { existingTransactions[it] ?: transactionDao.getById(it) }
                    priorTx?.takeIf { it.status != TransactionStatus.CANCELLED }
                        ?.let { datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(it)) }
                    if (prior.localTable == "vehicle_events") {
                        val priorEv = existingVehicleEvents[prior.localEntityId] ?: vehicleDao.getEventById(prior.localEntityId)
                        priorEv?.let { datesToProtect.add(it.eventDateMillis) }
                    }
                    if (prior.localTable == "reimbursements") {
                        val priorReimb = existingReimbursements[prior.localEntityId] ?: reimbursementDao.getById(prior.localEntityId)
                        getActiveReimbursementTransactions(
                            reimbId = prior.localEntityId,
                            existingTransactions = existingTransactions,
                            fallbackLinkedTxId = priorReimb?.linkedCashFlowTransactionId
                        ).forEach { tx ->
                            datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(tx))
                        }
                    }
                }
                if (record.entityType == "trip_entries") {
                    val reimbObj = extractNestedKmReimbursementObject(payload)
                    extractReceivedAtMillis(payload, reimbObj)?.let { datesToProtect.add(it) }
                    val priorEventId = prior?.localEntityId ?: "ev_adx_${record.syncUuid}"
                    val priorEvent = existingVehicleEvents[priorEventId] ?: vehicleDao.getEventById(priorEventId)
                    priorEvent?.let { datesToProtect.add(it.eventDateMillis) }
                    val priorReimbId = prior?.secondaryLocalId ?: "reimb_adx_${record.syncUuid}"
                    val priorReimb = existingReimbursements[priorReimbId] ?: reimbursementDao.getById(priorReimbId)
                    getActiveReimbursementTransactions(
                        reimbId = priorReimbId,
                        existingTransactions = existingTransactions,
                        fallbackLinkedTxId = priorReimb?.linkedCashFlowTransactionId
                    ).forEach { tx ->
                        datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(tx))
                    }
                    val headerTx = existingTransactions["tx_km_reimb_${record.syncUuid}"]
                        ?: transactionDao.getById("tx_km_reimb_${record.syncUuid}")
                    headerTx?.takeIf { it.status != TransactionStatus.CANCELLED }
                        ?.let { datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(it)) }
                }
                if (record.entityType == "toll_reimbursement_history") {
                    val reimbId = prior?.localEntityId ?: "reimb_adx_${record.syncUuid}"
                    val priorReimb = existingReimbursements[reimbId] ?: reimbursementDao.getById(reimbId)
                    getActiveReimbursementTransactions(
                        reimbId = reimbId,
                        existingTransactions = existingTransactions,
                        fallbackLinkedTxId = priorReimb?.linkedCashFlowTransactionId
                    ).forEach { tx ->
                        datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(tx))
                    }
                    val headerTx = existingTransactions["tx_reimb_${record.syncUuid}"]
                        ?: transactionDao.getById("tx_reimb_${record.syncUuid}")
                    headerTx?.takeIf { it.status != TransactionStatus.CANCELLED }
                        ?.let { datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(it)) }
                }
                if (record.entityType == "revenue_payments") {
                    val targetRevUuids = collectPaymentTargetRevenueUuids(payload, paymentToRevenuesMap[record.syncUuid])
                    for (revUuid in targetRevUuids) {
                        val parentMap = existingMappings[revUuid]
                        if (parentMap != null) {
                            if (parentMap.localTable == "reimbursements") {
                                // Protect THIS payment's own existing cash-flow transaction if it is being updated,
                                // without blocking a legitimate new receipt in an OPEN month solely because the
                                // original vehicle event or an earlier partial payment occurred in a prior CLOSED month.
                                val ownPaymentTxId = "tx_reimb_pay_${record.syncUuid}_${revUuid}"
                                val ownPaymentTx = existingTransactions[ownPaymentTxId] ?: transactionDao.getById(ownPaymentTxId)
                                ownPaymentTx?.let { datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(it)) }
                            } else if (parentMap.localTable == "transactions") {
                                val t = existingTransactions[parentMap.localEntityId] ?: transactionDao.getById(parentMap.localEntityId)
                                t?.let { datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(it)) }
                            }
                        }
                    }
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
                                resolutionStatus = "OPEN",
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
                mirrorTargetsByFinancialUuid = mirrorTargetsByFinancialUuid,
                batchesWithIndividualTolls = batchesWithIndividualTolls,
                conflictsToPersist = conflictsToPersist,
                incomingByUuid = incomingByUuid,
                revenueKmTripMap = revenueKmTripMap,
                revenueDerivedTripMap = revenueDerivedTripMap,
                tripAssociatedTollsMap = tripAssociatedTollsMap,
                costLinkedTripsMap = costLinkedTripsMap,
                revenueDirectTollMap = revenueDirectTollMap,
                tripKmRateConfigMap = tripKmRateConfigMap,
                revenueKmRateConfigMap = revenueKmRateConfigMap,
                auditToTollMap = auditToTollMap,
                auditToBatchMap = auditToBatchMap,
                auditToTripMap = auditToTripMap,
                paymentToRevenuesMap = paymentToRevenuesMap,
                tollCoveredByRevenueMap = tollCoveredByRevenueMap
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
        mirrorTargetsByFinancialUuid: Map<String, Set<String>>,
        batchesWithIndividualTolls: Set<String>,
        conflictsToPersist: MutableList<AdxConflictEntity>,
        incomingByUuid: Map<String, AdxEntityRecordV1>,
        revenueKmTripMap: Map<String, String>,
        revenueDerivedTripMap: Map<String, String>,
        tripAssociatedTollsMap: Map<String, List<String>>,
        costLinkedTripsMap: Map<String, List<String>>,
        revenueDirectTollMap: Map<String, List<String>>,
        tripKmRateConfigMap: Map<String, String>,
        revenueKmRateConfigMap: Map<String, String>,
        auditToTollMap: Map<String, String>,
        auditToBatchMap: Map<String, String>,
        auditToTripMap: Map<String, String>,
        paymentToRevenuesMap: Map<String, List<String>>,
        tollCoveredByRevenueMap: MutableMap<String, String>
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
                    centsKeys = listOf("amountCents", "amount_cents", "totalAmountCents", "total_amount_cents", "totalPriceCents", "total_price_cents", "costCents", "cost_cents"),
                    decimalKeys = listOf("amountBrl", "amount_brl", "totalAmount", "total_amount", "totalPrice", "total_price", "costBrl", "cost_brl", "cost", "price", "amount")
                ) ?: return rejectedItem(record, "Abastecimento sem valor monetário válido.")
                if (amountCents < 0L) return rejectedItem(record, "Valor negativo inválido em fuel_entries.")

                val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
                val vehicleId = resolveLocalVehicleId(vehicleUuid, existingMappings, existingVehicles)
                val liters = (p.decimalOrNull("liters") ?: p.decimalOrNull("liters_count"))?.toDouble() ?: 0.0
                val station = p.stringOrNull("fuelStation")
                    ?: p.stringOrNull("gasStation")
                    ?: p.stringOrNull("gas_station")
                    ?: p.stringOrNull("stationName")
                    ?: p.stringOrNull("description")
                    ?: p.stringOrNull("title")
                    ?: "Abastecimento AUTOVEX"

                val (resolvedTripMode, tripModeDiag) = resolveCostTripMode(
                    record = record,
                    costLinkedTripsMap = costLinkedTripsMap,
                    auditToTollMap = auditToTollMap,
                    incomingByUuid = incomingByUuid,
                    existingMappings = existingMappings,
                    existingVehicleEvents = existingVehicleEvents
                )

                val eventId = prior?.localEntityId ?: "ev_adx_${record.syncUuid}"
                val txId = prior?.secondaryLocalId ?: "tx_adx_${record.syncUuid}"
                val shouldCreateExpense = (p.boolOrNull("isFinancialExpense") ?: p.boolOrNull("is_financial_expense") ?: true) && amountCents > 0L
                val status = parseStatus(p, defaultStatus = TransactionStatus.SETTLED)
                val dueDateMillis = extractDueDateMillisOrNull(p) ?: eventDateMillis

                val tx = if (shouldCreateExpense) {
                    TransactionEntity(
                        id = txId,
                        title = station,
                        notes = "Abastecimento ADX (${resolvedTripMode.name} • ${"%.2f".format(liters)} L) • UUID ${record.syncUuid}",
                        type = TransactionType.EXPENSE,
                        status = status,
                        plannedAmountCents = amountCents,
                        effectiveAmountCents = if (status == TransactionStatus.SETTLED) amountCents else 0L,
                        competencyDateMillis = eventDateMillis,
                        dueDateMillis = dueDateMillis,
                        settlementDateMillis = if (status == TransactionStatus.SETTLED) eventDateMillis else null,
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
                    tripMode = resolvedTripMode,
                    description = station,
                    liters = liters,
                    totalAmountCents = amountCents,
                    eventDateMillis = eventDateMillis,
                    linkedTransactionId = tx?.id,
                    externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                    externalRecordId = record.syncUuid
                )
                val mapping = buildMapping("vehicle_events", event.id, tx?.id).copy(
                    metadataJson = mergeMetadataFields(
                        canonicalMeta,
                        mapOf("_vexfin_classification_diagnostic" to AdxJsonValue.Str(tripModeDiag))
                    )
                )
                commitAtomic(dryRun) {
                    tx?.let { transactionDao.upsert(it) }
                    vehicleDao.upsertEvent(event)
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, event.id)
                }
                tx?.let { existingTransactions[it.id] = it }
                existingVehicleEvents[event.id] = event
                existingMappings[record.syncUuid] = mapping
                return acceptedItem(record, event.id, "Abastecimento (${resolvedTripMode.name}) importado com vínculo financeiro único.")
            }

            "maintenance_entries" -> {
                val amountCents = AdxCanonicalJson.parseMoneyToCents(
                    p,
                    centsKeys = listOf("amountCents", "totalAmountCents", "costCents", "amount_cents", "total_amount_cents", "cost_cents"),
                    decimalKeys = listOf("amountBrl", "amount_brl", "totalAmount", "costBrl", "total_amount", "cost_brl", "cost", "totalCost", "total_cost", "amount")
                ) ?: return rejectedItem(record, "Manutenção sem valor monetário válido.")
                if (amountCents < 0L) return rejectedItem(record, "Valor negativo inválido em maintenance_entries.")

                val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
                val vehicleId = resolveLocalVehicleId(vehicleUuid, existingMappings, existingVehicles)
                val desc = p.stringOrNull("description")
                    ?: p.stringOrNull("serviceSummary")
                    ?: p.stringOrNull("title")
                    ?: p.stringOrNull("serviceType")
                    ?: "Manutenção AUTOVEX"

                // MANDATORY RULE: Maintenance may carry WORK/PERSONAL classification for cost analytics,
                // but NEVER generates reimbursements, receivables, revenue, or payout forecasts.
                val (resolvedTripMode, tripModeDiag) = resolveCostTripMode(
                    record = record,
                    costLinkedTripsMap = costLinkedTripsMap,
                    auditToTollMap = auditToTollMap,
                    incomingByUuid = incomingByUuid,
                    existingMappings = existingMappings,
                    existingVehicleEvents = existingVehicleEvents
                )

                val eventId = prior?.localEntityId ?: "ev_adx_${record.syncUuid}"
                val txId = prior?.secondaryLocalId ?: "tx_adx_${record.syncUuid}"
                val status = parseStatus(p, TransactionStatus.SETTLED)
                val dueDateMillis = extractDueDateMillisOrNull(p) ?: eventDateMillis
                val tx = if (amountCents > 0L) {
                    TransactionEntity(
                        id = txId,
                        title = desc,
                        notes = "Manutenção ADX (${resolvedTripMode.name}) • UUID ${record.syncUuid}",
                        type = TransactionType.EXPENSE,
                        status = status,
                        plannedAmountCents = amountCents,
                        effectiveAmountCents = if (status == TransactionStatus.SETTLED) amountCents else 0L,
                        competencyDateMillis = eventDateMillis,
                        dueDateMillis = dueDateMillis,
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
                    tripMode = resolvedTripMode,
                    description = desc,
                    totalAmountCents = amountCents,
                    eventDateMillis = eventDateMillis,
                    linkedTransactionId = tx?.id,
                    externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                    externalRecordId = record.syncUuid
                )
                val mapping = buildMapping("vehicle_events", event.id, tx?.id).copy(
                    metadataJson = mergeMetadataFields(
                        canonicalMeta,
                        mapOf("_vexfin_classification_diagnostic" to AdxJsonValue.Str(tripModeDiag))
                    )
                )
                commitAtomic(dryRun) {
                    tx?.let { transactionDao.upsert(it) }
                    vehicleDao.upsertEvent(event)
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, event.id)
                }
                tx?.let { existingTransactions[it.id] = it }
                existingVehicleEvents[event.id] = event
                existingMappings[record.syncUuid] = mapping
                return acceptedItem(record, event.id, "Manutenção (${resolvedTripMode.name}) importada apenas como custo operacional (sem reembolso).")
            }

            "toll_entries" -> {
                val amountCents = parseTollAmountCents(p)
                    ?: return rejectedItem(record, "Pedágio sem valor monetário válido.")
                if (amountCents < 0L) return rejectedItem(record, "Valor negativo inválido em toll_entries.")

                val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
                val vehicleId = resolveLocalVehicleId(vehicleUuid, existingMappings, existingVehicles)
                val plaza = p.stringOrNull("plazaName")
                    ?: p.stringOrNull("concessionaire")
                    ?: p.stringOrNull("highway")
                    ?: p.stringOrNull("plaza")
                    ?: p.stringOrNull("description")
                    ?: "Pedágio AUTOVEX"
                val tollSource = p.stringOrNull("tollSource") ?: p.stringOrNull("originalTollSource") ?: "AUTOVEX"
                val batchUuid = p.stringOrNull("tollBatchUuid")
                    ?: p.stringOrNull("toll_batch_uuid")
                    ?: p.stringOrNull("batchUuid")
                    ?: p.stringOrNull("batch_uuid")

                val (resolvedTripMode, tripModeDiag) = resolveCostTripMode(
                    record = record,
                    costLinkedTripsMap = costLinkedTripsMap,
                    auditToTollMap = auditToTollMap,
                    incomingByUuid = incomingByUuid,
                    existingMappings = existingMappings,
                    existingVehicleEvents = existingVehicleEvents
                )

                val eventId = prior?.localEntityId ?: "ev_adx_${record.syncUuid}"
                val txId = prior?.secondaryLocalId ?: "tx_adx_${record.syncUuid}"
                val status = parseStatus(p, TransactionStatus.SETTLED)
                val dueDateMillis = extractDueDateMillisOrNull(p) ?: eventDateMillis
                val tx = if (amountCents > 0L) {
                    TransactionEntity(
                        id = txId,
                        title = plaza,
                        notes = "Pedágio ADX (${resolvedTripMode.name} • $tollSource)${batchUuid?.let { " • Lote $it" }.orEmpty()} • UUID ${record.syncUuid}",
                        type = TransactionType.EXPENSE,
                        status = status,
                        plannedAmountCents = amountCents,
                        effectiveAmountCents = if (status == TransactionStatus.SETTLED) amountCents else 0L,
                        competencyDateMillis = eventDateMillis,
                        dueDateMillis = dueDateMillis,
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
                    tripMode = resolvedTripMode,
                    description = plaza,
                    totalAmountCents = amountCents,
                    tollSource = tollSource,
                    eventDateMillis = eventDateMillis,
                    linkedTransactionId = tx?.id,
                    externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                    externalRecordId = record.syncUuid
                )
                val mapping = buildMapping("vehicle_events", event.id, tx?.id).copy(
                    metadataJson = mergeMetadataFields(
                        canonicalMeta,
                        mapOf("_vexfin_classification_diagnostic" to AdxJsonValue.Str(tripModeDiag))
                    )
                )
                commitAtomic(dryRun) {
                    tx?.let { transactionDao.upsert(it) }
                    vehicleDao.upsertEvent(event)
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, event.id)
                }
                tx?.let { existingTransactions[it.id] = it }
                existingVehicleEvents[event.id] = event
                existingMappings[record.syncUuid] = mapping
                return acceptedItem(record, event.id, "Pedágio (${resolvedTripMode.name}) importado sem duplicidade.")
            }

            "financial_entries" -> {
                // CRITICAL ANTI-DUPLICATION: Detect if this financial_entry mirrors an existing fuel/maintenance/toll/trip reimbursement entry
                val payloadMirrorCandidates = listOfNotNull(
                    p.stringOrNull("mirrorOfUuid"),
                    p.stringOrNull("mirror_of_uuid"),
                    p.stringOrNull("sourceEntityUuid"),
                    p.stringOrNull("source_entity_uuid"),
                    p.stringOrNull("linkedEntityUuid"),
                    p.stringOrNull("linked_entity_uuid"),
                    p.stringOrNull("linkedRecordUuid"),
                    p.stringOrNull("linked_record_uuid"),
                    p.stringOrNull("mirrorsEntityUuid"),
                    p.stringOrNull("mirrors_entity_uuid"),
                    p.stringOrNull("linkedFuelUuid"),
                    p.stringOrNull("linked_fuel_uuid"),
                    p.stringOrNull("fuelEntryUuid"),
                    p.stringOrNull("fuel_entry_uuid"),
                    p.stringOrNull("mirrorsFuelUuid"),
                    p.stringOrNull("mirrors_fuel_uuid"),
                    p.stringOrNull("linkedMaintenanceUuid"),
                    p.stringOrNull("linked_maintenance_uuid"),
                    p.stringOrNull("maintenanceEntryUuid"),
                    p.stringOrNull("maintenance_entry_uuid"),
                    p.stringOrNull("mirrorsMaintenanceUuid"),
                    p.stringOrNull("mirrors_maintenance_uuid"),
                    p.stringOrNull("linkedTollUuid"),
                    p.stringOrNull("linked_toll_uuid"),
                    p.stringOrNull("tollEntryUuid"),
                    p.stringOrNull("toll_entry_uuid"),
                    p.stringOrNull("mirrorsTollUuid"),
                    p.stringOrNull("mirrors_toll_uuid"),
                    p.stringOrNull("linkedTripUuid"),
                    p.stringOrNull("linked_trip_uuid"),
                    p.stringOrNull("tripEntryUuid"),
                    p.stringOrNull("trip_entry_uuid"),
                    p.stringOrNull("mirrorsTripUuid"),
                    p.stringOrNull("mirrors_trip_uuid")
                ).filter { it.isNotBlank() }

                val candidateMirrorTargets = (mirrorTargetsByFinancialUuid[record.syncUuid].orEmpty() + payloadMirrorCandidates).distinct()

                if (candidateMirrorTargets.size > 1) {
                    val reason = "Espelho financeiro ambíguo/conflitante para '${record.syncUuid}': múltiplos alvos detectados (${candidateMirrorTargets.joinToString()})."
                    conflictsToPersist.add(
                        AdxConflictEntity(
                            packageId = pkg.manifest.packageId,
                            changeId = record.changeId,
                            syncUuid = record.syncUuid,
                            entityType = record.entityType,
                            conflictCode = "AMBIGUOUS_MIRROR_CONFLICT",
                            reason = reason,
                            resolutionStatus = "OPEN",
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
                        reason = reason,
                        localEntityId = prior?.localEntityId
                    )
                }

                if (candidateMirrorTargets.size == 1) {
                    val mirrorTargetUuid = candidateMirrorTargets.first()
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
                    } else {
                        val reason = "Espelho financeiro '${record.syncUuid}' referencia evento alvo '$mirrorTargetUuid' ainda não consolidado."
                        conflictsToPersist.add(
                            AdxConflictEntity(
                                packageId = pkg.manifest.packageId,
                                changeId = record.changeId,
                                syncUuid = record.syncUuid,
                                entityType = record.entityType,
                                conflictCode = "MIRROR_TARGET_UNRESOLVED",
                                reason = reason,
                                resolutionStatus = "OPEN",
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
                            reason = reason,
                            localEntityId = prior?.localEntityId
                        )
                    }
                }

                // Also block legacy/aggregate tollCost entry when individual toll_entries are already accounted for
                val batchRef = p.stringOrNull("tollBatchUuid")
                    ?: p.stringOrNull("toll_batch_uuid")
                    ?: p.stringOrNull("batchUuid")
                    ?: p.stringOrNull("batch_uuid")
                val isAggregateToll = (p.boolOrNull("isAggregateTollCost") == true) ||
                    (p.boolOrNull("is_aggregate_toll_cost") == true) ||
                    (batchRef?.let { it in batchesWithIndividualTolls } == true)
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
                    centsKeys = listOf("amountCents", "plannedAmountCents", "totalAmountCents", "amount_cents", "planned_amount_cents", "total_amount_cents"),
                    decimalKeys = listOf("amountBrl", "amount", "amount_brl", "totalAmount", "total_amount")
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
                    centsKeys = listOf("effectiveAmountCents", "effective_amount_cents"),
                    decimalKeys = listOf("effectiveAmountBrl", "effective_amount_brl")
                ) ?: if (status == TransactionStatus.SETTLED) amountCents else 0L

                val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
                val vehicleId = vehicleUuid?.takeIf { it.isNotBlank() }?.let { resolveLocalVehicleId(it, existingMappings, existingVehicles) }
                val txId = prior?.localEntityId ?: "tx_adx_${record.syncUuid}"
                val defaultCat = if (txType == TransactionType.INCOME) CAT_INC_SERVICES else CAT_EXP_VEHICLE_OP
                val dueDateMillis = extractDueDateMillisOrNull(p) ?: eventDateMillis
                val settlementDateMillis = extractReceivedAtMillis(p, null)
                    ?: if (status == TransactionStatus.SETTLED) eventDateMillis else null
                val tx = TransactionEntity(
                    id = txId,
                    title = p.stringOrNull("description") ?: p.stringOrNull("title") ?: p.stringOrNull("category") ?: "Lançamento AUTOVEX",
                    notes = p.stringOrNull("notes").orEmpty().ifBlank { "Importado via ADX • UUID ${record.syncUuid}" },
                    type = txType,
                    status = status,
                    plannedAmountCents = amountCents,
                    effectiveAmountCents = effectiveCents.coerceIn(0L, amountCents),
                    competencyDateMillis = eventDateMillis,
                    dueDateMillis = dueDateMillis,
                    settlementDateMillis = settlementDateMillis,
                    categoryId = p.stringOrNull("categoryId") ?: p.stringOrNull("category_id") ?: defaultCat,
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
                return acceptedItem(record, tx.id, "Movimentação financeira independente importada (${status.name}).")
            }

            "trip_entries" -> {
                val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
                val vehicleId = resolveLocalVehicleId(vehicleUuid, existingMappings, existingVehicles)
                val modeRaw = (
                    p.stringOrNull("tripMode")
                        ?: p.stringOrNull("trip_mode")
                        ?: p.stringOrNull("purpose")
                        ?: p.stringOrNull("mode")
                        ?: "PERSONAL"
                    ).uppercase()
                val tripMode = when (modeRaw) {
                    "WORK", "TRABALHO", "BUSINESS", "CORPORATE" -> TripMode.WORK
                    else -> TripMode.PERSONAL
                }
                val distanceKm = extractTripDistanceKm(p) ?: 0.0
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
                    val txsToCancelMap = linkedMapOf<String, TransactionEntity>()
                    if (existingReimb != null) {
                        getAllReimbursementTransactions(existingReimb.id, existingTransactions)
                            .filter { it.reimbursementId == existingReimb.id && it.status != TransactionStatus.CANCELLED }
                            .forEach { txsToCancelMap[it.id] = it }
                        existingReimb.linkedCashFlowTransactionId?.let { legacyId ->
                            val legacyTx = existingTransactions[legacyId] ?: transactionDao.getById(legacyId)
                            if (legacyTx != null &&
                                legacyTx.status != TransactionStatus.CANCELLED &&
                                (legacyTx.reimbursementId == null || legacyTx.reimbursementId == existingReimb.id)
                            ) {
                                txsToCancelMap[legacyTx.id] = legacyTx
                            }
                        }
                    }
                    val headerTxId = "tx_km_reimb_${record.syncUuid}"
                    val headerTx = existingTransactions[headerTxId] ?: transactionDao.getById(headerTxId)
                    if (headerTx != null &&
                        headerTx.status != TransactionStatus.CANCELLED &&
                        (headerTx.reimbursementId == null || headerTx.reimbursementId == reimbIdCandidate)
                    ) {
                        txsToCancelMap[headerTx.id] = headerTx
                    }
                    val cancelledTxs = txsToCancelMap.values.map { tx ->
                        tx.copy(
                            status = TransactionStatus.CANCELLED,
                            effectiveAmountCents = 0L,
                            syncVersion = maxOf(tx.syncVersion, record.recordVersion.toInt()),
                            updatedAtMillis = now
                        )
                    }
                    val clearedReimb = existingReimb?.copy(
                        description = "Reembolso KM (PERSONAL - cancelado): $routeLabel",
                        distanceKm = 0.0,
                        amountDueCents = 0L,
                        amountRequestedCents = 0L,
                        amountReceivedCents = 0L,
                        status = FinancialRulesEngine.resolveReimbursementStatus(
                            amountDueCents = 0L,
                            amountRequestedCents = 0L,
                            amountReceivedCents = 0L
                        ),
                        linkedCashFlowTransactionId = null,
                        updatedAtMillis = now
                    )
                    val clearedReimbMappings = if (existingReimb != null) {
                        existingMappings.values
                            .filter {
                                it.localTable == "reimbursements" &&
                                    it.localEntityId == existingReimb.id &&
                                    it.entityType != "revenue_payments"
                            }
                            .map { parentMap ->
                                parentMap.copy(
                                    secondaryLocalId = null,
                                    metadataJson = mergeMetadataFields(
                                        parentMap.metadataJson,
                                        mapOf(
                                            "_vexfin_header_received_cents" to AdxJsonValue.Num("0"),
                                            "_vexfin_payment_contributions" to encodePaymentContributions(emptyMap())
                                        )
                                    ),
                                    updatedAtMillis = now
                                )
                            }
                    } else emptyList()
                    val mapping = buildMapping("vehicle_events", event.id, null)
                    commitAtomic(dryRun) {
                        vehicleDao.upsertEvent(event)
                        cancelledTxs.forEach { transactionDao.upsert(it) }
                        clearedReimb?.let { reimbursementDao.upsert(it) }
                        clearedReimbMappings.forEach { adxReceiverDao.upsertMapping(it) }
                        adxReceiverDao.upsertMapping(mapping)
                        recordLegacyImportLog(pkg, record, event.id)
                    }
                    existingVehicleEvents[event.id] = event
                    cancelledTxs.forEach { existingTransactions[it.id] = it }
                    clearedReimb?.let { existingReimbursements[it.id] = it }
                    clearedReimbMappings.forEach { existingMappings[it.syncUuid] = it }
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
                val priorRateSource = extractRateSourceFromMeta(prior?.metadataJson)
                val isExistingRateLocked = existingReimb != null &&
                    (existingReimb.amountReceivedCents > 0L || priorRateSource in setOf(RATE_SOURCE_EXPLICIT, RATE_SOURCE_KM_CONFIG))

                val (appliedRatePerKmCents, resolvedRateSource) = when {
                    explicitTripRateCents != null -> explicitTripRateCents to RATE_SOURCE_EXPLICIT
                    isExistingRateLocked && existingReimb!!.ratePerKmCents > 0L ->
                        existingReimb.ratePerKmCents to (priorRateSource ?: RATE_SOURCE_KM_CONFIG)
                    configRateCents != null -> configRateCents to RATE_SOURCE_KM_CONFIG
                    existingReimb?.ratePerKmCents?.takeIf { it > 0L } != null ->
                        existingReimb!!.ratePerKmCents to (priorRateSource ?: RATE_SOURCE_FALLBACK)
                    existingVehicles[vehicleId]?.reimbursementRatePerKmCents?.takeIf { it > 0L } != null ->
                        existingVehicles[vehicleId]!!.reimbursementRatePerKmCents to RATE_SOURCE_VEHICLE_DEFAULT
                    else -> 145L to RATE_SOURCE_FALLBACK
                }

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
                val headerDeclaredReceivedCents = when {
                    explicitReceivedCents != null -> explicitReceivedCents
                    rawStatus in setOf("RECEIVED", "RECEBIDO", "PAID", "SETTLED") -> amountDueCents
                    rawStatus in setOf("PARTIALLY_RECEIVED", "PARTIAL", "PARCIAL", "PARCIALMENTE_RECEBIDO") -> {
                        return rejectedItem(record, "Reembolso KM em status PARTIALLY_RECEIVED exige valor recebido explícito.")
                    }
                    rawStatus in setOf("ESTIMATED", "ESTIMADO", "PENDING_DUE", "PENDING", "PENDENTE", "DUE", "DEVIDO", "REQUESTED", "SOLICITADO") -> 0L
                    hasExplicitReimbursementLifecycle -> 0L
                    else -> existingReimb?.amountReceivedCents ?: 0L
                }
                if (rawStatus in setOf("PARTIALLY_RECEIVED", "PARTIAL", "PARCIAL", "PARCIALMENTE_RECEBIDO") && headerDeclaredReceivedCents <= 0L) {
                    return rejectedItem(record, "Reembolso KM parcial exige valor recebido maior que zero.")
                }

                // 1:N integrity: ALWAYS use deterministic header tx ID, NEVER overwrite individual
                // revenue_payments (tx_reimb_pay_*) or manual local receipts.
                val headerTxId = "tx_km_reimb_${record.syncUuid}"
                val existingHeaderTx = existingTransactions[headerTxId] ?: transactionDao.getById(headerTxId)
                val activeNonHeaderTxs = getActiveNonHeaderReimbursementTransactions(
                    reimbId = reimbIdCandidate,
                    headerTxId = headerTxId,
                    existingTransactions = existingTransactions
                )
                val activeNonHeaderSum = activeNonHeaderTxs.sumOf { it.effectiveAmountCents }
                val headerResidualCents = (headerDeclaredReceivedCents - activeNonHeaderSum).coerceAtLeast(0L)
                val finalReceivedCents = activeNonHeaderSum + headerResidualCents

                // Resolve requested amount
                val finalRequestedCents = maxOf(
                    when {
                        explicitRequestedCents != null -> maxOf(explicitRequestedCents, finalReceivedCents)
                        rawStatus in setOf("REQUESTED", "SOLICITADO") -> maxOf(amountDueCents, finalReceivedCents)
                        rawStatus in setOf("RECEIVED", "RECEBIDO", "PAID", "SETTLED") -> maxOf(existingReimb?.amountRequestedCents ?: 0L, amountDueCents, finalReceivedCents)
                        rawStatus in setOf("PARTIALLY_RECEIVED", "PARTIAL", "PARCIAL", "PARCIALMENTE_RECEBIDO") -> maxOf(existingReimb?.amountRequestedCents ?: 0L, finalReceivedCents)
                        rawStatus in setOf("ESTIMATED", "ESTIMADO", "PENDING_DUE", "PENDING", "PENDENTE", "DUE", "DEVIDO") -> 0L
                        else -> existingReimb?.amountRequestedCents ?: 0L
                    },
                    finalReceivedCents
                )

                val hasReimbursement = amountDueCents > 0L || finalRequestedCents > 0L || finalReceivedCents > 0L
                val reimbId = if (hasReimbursement) reimbIdCandidate else null
                val mappedStatus = FinancialRulesEngine.resolveReimbursementStatus(
                    amountDueCents = amountDueCents,
                    amountRequestedCents = finalRequestedCents,
                    amountReceivedCents = finalReceivedCents
                )

                val linkedIncomeTx: TransactionEntity? = when {
                    reimbId != null && headerResidualCents > 0L -> {
                        val effectiveReceiveDate = receivedAtMillis
                            ?: existingHeaderTx?.settlementDateMillis
                            ?: eventDateMillis
                        val txStatus = if (activeNonHeaderSum > 0L || (finalReceivedCents >= amountDueCents && amountDueCents > 0L)) {
                            TransactionStatus.SETTLED
                        } else {
                            TransactionStatus.PARTIALLY_SETTLED
                        }
                        val txPlannedCents = if (activeNonHeaderSum == 0L) maxOf(amountDueCents, headerResidualCents) else headerResidualCents
                        val noteParts = mutableListOf("Reembolso KM ADX • Viagem ${record.syncUuid}")
                        if (kmRateConfigUuid != null) noteParts.add("TaxaCfg $kmRateConfigUuid")
                        if (linkedFinancialEntryUuid != null) noteParts.add("RefFin $linkedFinancialEntryUuid")
                        TransactionEntity(
                            id = headerTxId,
                            title = "Reembolso KM: $routeLabel",
                            notes = noteParts.joinToString(" • "),
                            type = TransactionType.INCOME,
                            status = txStatus,
                            plannedAmountCents = txPlannedCents,
                            effectiveAmountCents = headerResidualCents,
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
                    // Cancel ONLY the deterministic header tx when header residual drops to 0; preserve valid individual installments!
                    existingHeaderTx != null && existingHeaderTx.status != TransactionStatus.CANCELLED -> {
                        existingHeaderTx.copy(
                            status = TransactionStatus.CANCELLED,
                            effectiveAmountCents = 0L,
                            syncVersion = record.recordVersion.toInt(),
                            updatedAtMillis = now
                        )
                    }
                    else -> null
                }

                val postActiveTxs = activeNonHeaderTxs + listOfNotNull(
                    linkedIncomeTx?.takeIf { it.status != TransactionStatus.CANCELLED }
                )
                val activeLinkedTxId = selectLatestActiveReimbursementTxId(postActiveTxs)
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
                    localCashFlowTransactionId = activeLinkedTxId,
                    rateSource = resolvedRateSource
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
                            ?: tripPayload?.let { extractTripDistanceKm(it)?.let { d -> java.math.BigDecimal.valueOf(d) } }
                        )?.toDouble()
                        ?: existingReimb?.distanceKm?.takeIf { it > 0.0 }
                        ?: tripEvent?.distanceKm?.takeIf { it > 0.0 }
                        ?: 0.0
                    if (resolvedDistanceKm < 0.0) {
                        return rejectedItem(record, "Distância negativa inválida em revenue_entries.")
                    }

                    val kmRateConfigUuid = p.stringOrNull("kmRateConfigUuid")?.takeIf { it.isNotBlank() }
                        ?: p.stringOrNull("km_rate_config_uuid")?.takeIf { it.isNotBlank() }
                        ?: revenueKmRateConfigMap[record.syncUuid]
                        ?: tripNestedReimb?.stringOrNull("kmRateConfigUuid")?.takeIf { it.isNotBlank() }
                        ?: tripNestedReimb?.stringOrNull("km_rate_config_uuid")?.takeIf { it.isNotBlank() }
                        ?: tripPayload?.stringOrNull("kmRateConfigUuid")?.takeIf { it.isNotBlank() }
                        ?: tripPayload?.stringOrNull("km_rate_config_uuid")?.takeIf { it.isNotBlank() }
                        ?: tripKmRateConfigMap[linkedKmTripUuid]

                    val explicitRevRateCents = parseExplicitKmRateOnlyCents(p)
                    if (explicitRevRateCents != null && explicitRevRateCents < 0L) {
                        return rejectedItem(record, "Taxa por km negativa inválida em revenue_entries.")
                    }
                    val configRateCents = kmRateConfigUuid?.let { cfgUuid ->
                        resolveRateFromKmConfigMapping(existingMappings[cfgUuid])
                            ?: incomingByUuid[cfgUuid]?.let { parseKmRateCents(it.payload) }
                    }
                    val priorRateSource = extractRateSourceFromMeta(prior?.metadataJson)
                        ?: extractRateSourceFromMeta(tripMapping?.metadataJson)
                    val isExistingLocked = existingReimb != null &&
                        (existingReimb.amountReceivedCents > 0L || priorRateSource in setOf(RATE_SOURCE_EXPLICIT, RATE_SOURCE_KM_CONFIG))

                    val (resolvedRatePerKmCents, resolvedRateSource) = when {
                        explicitRevRateCents != null -> explicitRevRateCents to RATE_SOURCE_EXPLICIT
                        isExistingLocked && existingReimb!!.ratePerKmCents > 0L ->
                            existingReimb.ratePerKmCents to (priorRateSource ?: RATE_SOURCE_KM_CONFIG)
                        configRateCents != null -> configRateCents to RATE_SOURCE_KM_CONFIG
                        existingReimb?.ratePerKmCents?.takeIf { it > 0L } != null ->
                            existingReimb!!.ratePerKmCents to (priorRateSource ?: RATE_SOURCE_FALLBACK)
                        existingVehicles[vehicleId]?.reimbursementRatePerKmCents?.takeIf { it > 0L } != null ->
                            existingVehicles[vehicleId]!!.reimbursementRatePerKmCents to RATE_SOURCE_VEHICLE_DEFAULT
                        else -> 0L to RATE_SOURCE_FALLBACK
                    }

                    val canUpgradeUnreceivedFallback = existingReimb != null &&
                        existingReimb.amountReceivedCents == 0L &&
                        priorRateSource in setOf(RATE_SOURCE_FALLBACK, RATE_SOURCE_VEHICLE_DEFAULT) &&
                        resolvedRateSource in setOf(RATE_SOURCE_EXPLICIT, RATE_SOURCE_KM_CONFIG)

                    val derivedKmDueCents = when {
                        !canUpgradeUnreceivedFallback && existingReimb != null && existingReimb.amountDueCents > 0L ->
                            existingReimb.amountDueCents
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

                    val existingPaymentContribs = extractPaymentContributionsFromMeta(prior?.metadataJson)
                    val paymentContribsSum = existingPaymentContribs.values.sum()
                    val priorHeaderReceived = extractLongFromMeta(prior?.metadataJson, "_vexfin_header_received_cents")
                    val hasStructuredPayTracking = existingPaymentContribs.isNotEmpty() || priorHeaderReceived != null

                    val headerTxId = "tx_km_reimb_$linkedKmTripUuid"
                    val activeNonHeaderTxs = getActiveNonHeaderReimbursementTransactions(
                        reimbId = reimbIdCandidate,
                        headerTxId = headerTxId,
                        existingTransactions = existingTransactions
                    )
                    val activeNonHeaderTransactionsSum = activeNonHeaderTxs.sumOf { it.effectiveAmountCents }
                    val effectiveExistingContributions = maxOf(paymentContribsSum, activeNonHeaderTransactionsSum)

                    if (rawStatus in setOf("PARTIALLY_RECEIVED", "PARTIAL", "PARCIAL", "PARCIALMENTE_RECEBIDO") &&
                        (explicitReceivedCents ?: effectiveExistingContributions.takeIf { it > 0L } ?: existingReimb?.amountReceivedCents ?: 0L) <= 0L
                    ) {
                        return rejectedItem(record, "Reembolso KM parcial exige valor recebido maior que zero.")
                    }

                    val headerReceivedCents = when {
                        explicitReceivedCents != null -> explicitReceivedCents
                        rawStatus in setOf("RECEIVED", "RECEBIDO", "PAID", "SETTLED", "COMPENSATED", "CONSOLIDATED") -> amountDueCents
                        rawStatus in setOf("ESTIMATED", "ESTIMADO", "PENDING_DUE", "PENDING", "PENDENTE", "DUE", "DEVIDO", "REQUESTED", "SOLICITADO") -> 0L
                        else -> priorHeaderReceived ?: 0L
                    }
                    // Anti-double-counting: headerReceived + recorded revenue_payments / manual local receipts NEVER sum twice!
                    val amountReceivedCents = when {
                        hasStructuredPayTracking || explicitReceivedCents != null || rawStatus in setOf("RECEIVED", "RECEBIDO", "PAID", "SETTLED", "COMPENSATED", "CONSOLIDATED") ->
                            maxOf(headerReceivedCents, effectiveExistingContributions)
                        else -> maxOf(headerReceivedCents, effectiveExistingContributions, existingReimb?.amountReceivedCents ?: 0L)
                    }

                    val amountRequestedCents = when {
                        explicitRequestedCents != null -> maxOf(explicitRequestedCents, amountReceivedCents)
                        rawStatus in setOf("REQUESTED", "SOLICITADO", "RECEIVED", "RECEBIDO", "PAID", "SETTLED", "COMPENSATED", "CONSOLIDATED") ->
                            maxOf(amountDueCents, amountReceivedCents)
                        else -> maxOf(existingReimb?.amountRequestedCents ?: 0L, amountReceivedCents)
                    }
                    val effectiveStatus = FinancialRulesEngine.resolveReimbursementStatus(
                        amountDueCents = amountDueCents,
                        amountRequestedCents = amountRequestedCents,
                        amountReceivedCents = amountReceivedCents
                    )

                    val headerResidualCents = (amountReceivedCents - effectiveExistingContributions).coerceAtLeast(0L)
                    val existingHeaderTx = existingTransactions[headerTxId] ?: transactionDao.getById(headerTxId)

                    val linkedIncomeTx: TransactionEntity? = when {
                        headerResidualCents > 0L -> {
                            val effectiveReceiveDate = extractReceivedAtMillis(p, null)
                                ?: existingHeaderTx?.settlementDateMillis
                                ?: eventDateMillis
                            val txStatus = if (effectiveExistingContributions > 0L || (amountReceivedCents >= amountDueCents && amountDueCents > 0L)) {
                                TransactionStatus.SETTLED
                            } else {
                                TransactionStatus.PARTIALLY_SETTLED
                            }
                            TransactionEntity(
                                id = headerTxId,
                                title = description,
                                notes = "Reembolso KM ADX • Receita ${record.syncUuid} • Viagem $linkedKmTripUuid",
                                type = TransactionType.INCOME,
                                status = txStatus,
                                plannedAmountCents = if (effectiveExistingContributions == 0L) maxOf(amountDueCents, headerResidualCents) else headerResidualCents,
                                effectiveAmountCents = headerResidualCents,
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
                        existingHeaderTx != null && existingHeaderTx.status != TransactionStatus.CANCELLED -> {
                            existingHeaderTx.copy(
                                status = TransactionStatus.CANCELLED,
                                effectiveAmountCents = 0L,
                                syncVersion = record.recordVersion.toInt(),
                                updatedAtMillis = now
                            )
                        }
                        else -> null
                    }

                    val postActiveTxs = activeNonHeaderTxs + listOfNotNull(
                        linkedIncomeTx?.takeIf { it.status != TransactionStatus.CANCELLED }
                    )
                    val resolvedLinkedTxId = selectLatestActiveReimbursementTxId(postActiveTxs)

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
                        linkedCashFlowTransactionId = resolvedLinkedTxId,
                        createdAtMillis = now,
                        updatedAtMillis = now
                    )).copy(
                        distanceKm = if ((existingReimb?.distanceKm ?: 0.0) > 0.0) existingReimb!!.distanceKm else resolvedDistanceKm,
                        ratePerKmCents = if (canUpgradeUnreceivedFallback || (existingReimb?.ratePerKmCents ?: 0L) == 0L) {
                            resolvedRatePerKmCents
                        } else existingReimb!!.ratePerKmCents,
                        amountDueCents = amountDueCents,
                        amountRequestedCents = amountRequestedCents,
                        amountReceivedCents = amountReceivedCents,
                        status = effectiveStatus,
                        linkedCashFlowTransactionId = resolvedLinkedTxId,
                        updatedAtMillis = now
                    )

                    val trackingFields = linkedMapOf<String, AdxJsonValue>(
                        "_vexfin_rate_source" to AdxJsonValue.Str(resolvedRateSource),
                        "_vexfin_header_received_cents" to AdxJsonValue.Num(headerReceivedCents.toString()),
                        "_vexfin_payment_contributions" to encodePaymentContributions(existingPaymentContribs)
                    )
                    val mapping = buildMapping("reimbursements", reimbursement.id, resolvedLinkedTxId).copy(
                        metadataJson = mergeMetadataFields(canonicalMeta, trackingFields)
                    )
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
                    associatedTolls.forEach { tollUuid -> tollCoveredByRevenueMap[tollUuid] = record.syncUuid }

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

                    val existingPaymentContribs = extractPaymentContributionsFromMeta(prior?.metadataJson)
                    val paymentContribsSum = existingPaymentContribs.values.sum()
                    val priorHeaderReceived = extractLongFromMeta(prior?.metadataJson, "_vexfin_header_received_cents")
                    val hasStructuredPayTracking = existingPaymentContribs.isNotEmpty() || priorHeaderReceived != null

                    val headerTxId = "tx_reimb_toll_${record.syncUuid}"
                    val activeNonHeaderTxs = getActiveNonHeaderReimbursementTransactions(
                        reimbId = reimbId,
                        headerTxId = headerTxId,
                        existingTransactions = existingTransactions
                    )
                    val activeNonHeaderTransactionsSum = activeNonHeaderTxs.sumOf { it.effectiveAmountCents }
                    val effectiveExistingContributions = maxOf(paymentContribsSum, activeNonHeaderTransactionsSum)

                    if (rawStatus in setOf("PARTIALLY_RECEIVED", "PARTIAL", "PARCIAL", "PARCIALMENTE_RECEBIDO") &&
                        (explicitReceivedCents ?: effectiveExistingContributions.takeIf { it > 0L } ?: existingReimb?.amountReceivedCents ?: 0L) <= 0L
                    ) {
                        return rejectedItem(record, "Reembolso de pedágio parcial exige valor recebido maior que zero.")
                    }

                    val headerReceivedCents = when {
                        explicitReceivedCents != null -> explicitReceivedCents
                        rawStatus in setOf("RECEIVED", "RECEBIDO", "PAID", "SETTLED", "COMPENSATED", "CONSOLIDATED") -> amountDueCents
                        rawStatus in setOf("ESTIMATED", "ESTIMADO", "PENDING_DUE", "PENDING", "PENDENTE", "DUE", "DEVIDO", "REQUESTED", "SOLICITADO") -> 0L
                        else -> priorHeaderReceived ?: 0L
                    }
                    val amountReceivedCents = when {
                        hasStructuredPayTracking || explicitReceivedCents != null || rawStatus in setOf("RECEIVED", "RECEBIDO", "PAID", "SETTLED", "COMPENSATED", "CONSOLIDATED") ->
                            maxOf(headerReceivedCents, effectiveExistingContributions)
                        else -> maxOf(headerReceivedCents, effectiveExistingContributions, existingReimb?.amountReceivedCents ?: 0L)
                    }

                    val amountRequestedCents = when {
                        explicitRequestedCents != null -> maxOf(explicitRequestedCents, amountReceivedCents)
                        rawStatus in setOf("REQUESTED", "SOLICITADO", "RECEIVED", "RECEBIDO", "PAID", "SETTLED", "COMPENSATED", "CONSOLIDATED") ->
                            maxOf(amountDueCents, amountReceivedCents)
                        else -> maxOf(existingReimb?.amountRequestedCents ?: 0L, amountReceivedCents)
                    }
                    val effectiveStatus = FinancialRulesEngine.resolveReimbursementStatus(
                        amountDueCents = amountDueCents,
                        amountRequestedCents = amountRequestedCents,
                        amountReceivedCents = amountReceivedCents
                    )

                    val headerResidualCents = (amountReceivedCents - effectiveExistingContributions).coerceAtLeast(0L)
                    val existingHeaderTx = existingTransactions[headerTxId] ?: transactionDao.getById(headerTxId)

                    val linkedIncomeTx: TransactionEntity? = when {
                        headerResidualCents > 0L -> {
                            val effectiveReceiveDate = extractReceivedAtMillis(p, null)
                                ?: existingHeaderTx?.settlementDateMillis
                                ?: eventDateMillis
                            val txStatus = if (effectiveExistingContributions > 0L || (amountReceivedCents >= amountDueCents && amountDueCents > 0L)) {
                                TransactionStatus.SETTLED
                            } else {
                                TransactionStatus.PARTIALLY_SETTLED
                            }
                            TransactionEntity(
                                id = headerTxId,
                                title = description,
                                notes = "Reembolso Pedágios ADX • Receita ${record.syncUuid} • Viagem ${linkedTollTripUuid.orEmpty()}",
                                type = TransactionType.INCOME,
                                status = txStatus,
                                plannedAmountCents = if (effectiveExistingContributions == 0L) maxOf(amountDueCents, headerResidualCents) else headerResidualCents,
                                effectiveAmountCents = headerResidualCents,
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
                        existingHeaderTx != null && existingHeaderTx.status != TransactionStatus.CANCELLED -> {
                            existingHeaderTx.copy(
                                status = TransactionStatus.CANCELLED,
                                effectiveAmountCents = 0L,
                                syncVersion = record.recordVersion.toInt(),
                                updatedAtMillis = now
                            )
                        }
                        else -> null
                    }

                    val postActiveTxs = activeNonHeaderTxs + listOfNotNull(
                        linkedIncomeTx?.takeIf { it.status != TransactionStatus.CANCELLED }
                    )
                    val resolvedLinkedTxId = selectLatestActiveReimbursementTxId(postActiveTxs)

                    val reimbursement = (existingReimb ?: ReimbursementEntity(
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
                        linkedCashFlowTransactionId = resolvedLinkedTxId,
                        createdAtMillis = now,
                        updatedAtMillis = now
                    )).copy(
                        amountDueCents = amountDueCents,
                        amountRequestedCents = amountRequestedCents,
                        amountReceivedCents = amountReceivedCents,
                        status = effectiveStatus,
                        linkedCashFlowTransactionId = resolvedLinkedTxId,
                        updatedAtMillis = now
                    )

                    val trackingFields = linkedMapOf<String, AdxJsonValue>(
                        "_vexfin_header_received_cents" to AdxJsonValue.Num(headerReceivedCents.toString()),
                        "_vexfin_payment_contributions" to encodePaymentContributions(existingPaymentContribs),
                        "_vexfin_covered_tolls" to AdxJsonValue.Arr(associatedTolls.map { AdxJsonValue.Str(it) })
                    )
                    val mapping = buildMapping("reimbursements", reimbursement.id, resolvedLinkedTxId).copy(
                        metadataJson = mergeMetadataFields(canonicalMeta, trackingFields)
                    )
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
                    val existingPaymentContribs = extractPaymentContributionsFromMeta(prior?.metadataJson)
                    val paymentContribsSum = existingPaymentContribs.values.sum()
                    val priorHeaderReceived = extractLongFromMeta(prior?.metadataJson, "_vexfin_header_received_cents")
                    val hasStructuredPayTracking = existingPaymentContribs.isNotEmpty() || priorHeaderReceived != null

                    val parsedStatus = parseStatus(p, TransactionStatus.PLANNED)
                    val explicitEffective = parseReimbursementReceivedCents(p)
                        ?: AdxCanonicalJson.parseMoneyToCents(
                            p,
                            centsKeys = listOf("effectiveAmountCents", "effective_amount_cents"),
                            decimalKeys = listOf("effectiveAmountBrl", "effective_amount_brl")
                        )
                    val headerReceivedCents = when {
                        explicitEffective != null -> explicitEffective
                        parsedStatus == TransactionStatus.SETTLED -> plannedCents
                        else -> priorHeaderReceived ?: 0L
                    }
                    val preservedEffective = when {
                        hasStructuredPayTracking || explicitEffective != null || parsedStatus == TransactionStatus.SETTLED ->
                            maxOf(headerReceivedCents, paymentContribsSum)
                        else -> maxOf(headerReceivedCents, existingTx?.effectiveAmountCents ?: 0L)
                    }
                    val status = when {
                        preservedEffective >= plannedCents && plannedCents > 0L -> TransactionStatus.SETTLED
                        preservedEffective > 0L -> TransactionStatus.PARTIALLY_SETTLED
                        else -> parsedStatus
                    }
                    val dueDateMillis = extractDueDateMillisOrNull(p) ?: eventDateMillis
                    val tx = TransactionEntity(
                        id = txId,
                        title = p.stringOrNull("description") ?: p.stringOrNull("title") ?: "Receita AUTOVEX",
                        notes = "Compromisso de receita ADX • UUID ${record.syncUuid}",
                        type = TransactionType.INCOME,
                        status = status,
                        plannedAmountCents = plannedCents,
                        effectiveAmountCents = preservedEffective.coerceAtMost(plannedCents),
                        competencyDateMillis = eventDateMillis,
                        dueDateMillis = dueDateMillis,
                        settlementDateMillis = existingTx?.settlementDateMillis
                            ?: if (status == TransactionStatus.SETTLED) (extractReceivedAtMillis(p, null) ?: eventDateMillis) else null,
                        categoryId = p.stringOrNull("categoryId") ?: p.stringOrNull("category_id") ?: CAT_INC_SERVICES,
                        accountId = targetAccountId,
                        externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                        externalRecordId = record.syncUuid,
                        syncState = SyncState.SYNCED,
                        syncVersion = record.recordVersion.toInt(),
                        updatedAtMillis = now
                    )
                    val trackingFields = linkedMapOf<String, AdxJsonValue>(
                        "_vexfin_header_received_cents" to AdxJsonValue.Num(headerReceivedCents.toString()),
                        "_vexfin_payment_contributions" to encodePaymentContributions(existingPaymentContribs)
                    )
                    val mapping = buildMapping("transactions", tx.id).copy(
                        metadataJson = mergeMetadataFields(canonicalMeta, trackingFields)
                    )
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
                val paidCents = AdxCanonicalJson.parseMoneyToCents(
                    p,
                    centsKeys = listOf("amountCents", "amount_cents", "paidAmountCents", "paid_amount_cents"),
                    decimalKeys = listOf("amountBrl", "amount_brl", "paidAmountBrl", "paid_amount_brl", "paidAmount", "paid_amount", "amount")
                ) ?: return rejectedItem(record, "revenue_payments sem valor de pagamento válido.")
                if (paidCents <= 0L) return rejectedItem(record, "Pagamento de receita deve ser positivo.")

                val explicitAllocResult = extractExplicitPaymentAllocations(p)
                if (explicitAllocResult.errorMessage != null) {
                    return rejectedItem(record, explicitAllocResult.errorMessage)
                }
                val explicitAllocations = explicitAllocResult.allocations

                val targetUuids = (
                    explicitAllocations?.keys.orEmpty() +
                        collectPaymentTargetRevenueUuids(p, paymentToRevenuesMap[record.syncUuid])
                    ).distinct()

                if (targetUuids.isEmpty()) {
                    return rejectedItem(record, "revenue_payments sem referência revenueEntryUuid.")
                }

                val missingParent = targetUuids.firstOrNull { existingMappings[it] == null }
                if (missingParent != null) {
                    return rejectedItem(record, "Receita pai '$missingParent' não encontrada para pagamento.")
                }

                if (explicitAllocations != null) {
                    val allocSum = explicitAllocations.values.sum()
                    if (allocSum != paidCents) {
                        val reason = "Soma das alocações (${allocSum}c) difere do valor pago (${paidCents}c) em pagamento consolidado."
                        conflictsToPersist.add(
                            AdxConflictEntity(
                                packageId = pkg.manifest.packageId,
                                changeId = record.changeId,
                                syncUuid = record.syncUuid,
                                entityType = record.entityType,
                                conflictCode = "CONSOLIDATED_PAYMENT_CONFLICT",
                                reason = reason,
                                resolutionStatus = "OPEN",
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
                            reason = reason,
                            localEntityId = prior?.localEntityId
                        )
                    }
                }

                // Recover previous allocations of THIS payment record (fixes snake_case priorPaidDelta bug)
                val priorAllocations = extractPriorPaymentAllocations(prior?.metadataJson, targetUuids)

                // Compute remaining balance on each target BEFORE this payment's new allocation
                val remainingByTarget = linkedMapOf<String, Long>()
                for (revUuid in targetUuids) {
                    val parentMap = existingMappings[revUuid]!!
                    val prevContribs = extractPaymentContributionsFromMeta(parentMap.metadataJson)
                    val priorHeader = extractLongFromMeta(parentMap.metadataJson, "_vexfin_header_received_cents")
                    val hasTracking = prevContribs.isNotEmpty() || priorHeader != null
                    val otherPaymentsSum = (prevContribs - record.syncUuid).values.sum()
                    val selfPriorContrib = priorAllocations[revUuid] ?: prevContribs[record.syncUuid] ?: 0L

                    if (parentMap.localTable == "reimbursements") {
                        val parentReimb = existingReimbursements[parentMap.localEntityId]
                            ?: reimbursementDao.getById(parentMap.localEntityId)
                            ?: return rejectedItem(record, "Reembolso pai '${parentMap.localEntityId}' indisponível para pagamento.")
                        val settledWithoutSelf = if (hasTracking) {
                            maxOf(priorHeader ?: 0L, otherPaymentsSum)
                        } else {
                            (parentReimb.amountReceivedCents - selfPriorContrib).coerceAtLeast(0L)
                        }
                        remainingByTarget[revUuid] = (parentReimb.amountDueCents - settledWithoutSelf).coerceAtLeast(0L)
                    } else {
                        val parentTx = existingTransactions[parentMap.localEntityId]
                            ?: transactionDao.getById(parentMap.localEntityId)
                            ?: return rejectedItem(record, "Lançamento local da receita pai '$revUuid' indisponível.")
                        val settledWithoutSelf = if (hasTracking) {
                            maxOf(priorHeader ?: 0L, otherPaymentsSum)
                        } else {
                            (parentTx.effectiveAmountCents - selfPriorContrib).coerceAtLeast(0L)
                        }
                        remainingByTarget[revUuid] = (parentTx.plannedAmountCents - settledWithoutSelf).coerceAtLeast(0L)
                    }
                }

                val finalAllocations: Map<String, Long> = when {
                    explicitAllocations != null -> explicitAllocations
                    targetUuids.size == 1 -> mapOf(targetUuids.first() to paidCents)
                    else -> {
                        val totalRemaining = remainingByTarget.values.sum()
                        if (totalRemaining > 0L && paidCents == totalRemaining) {
                            remainingByTarget.filterValues { it > 0L }
                        } else {
                            val reason = "Pagamento consolidado '${record.syncUuid}' (${paidCents}c) para ${targetUuids.size} receitas (saldo em aberto ${totalRemaining}c) sem detalhamento explícito de rateio."
                            conflictsToPersist.add(
                                AdxConflictEntity(
                                    packageId = pkg.manifest.packageId,
                                    changeId = record.changeId,
                                    syncUuid = record.syncUuid,
                                    entityType = record.entityType,
                                    conflictCode = "CONSOLIDATED_PAYMENT_CONFLICT",
                                    reason = reason,
                                    resolutionStatus = "OPEN",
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
                                reason = reason,
                                localEntityId = prior?.localEntityId
                            )
                        }
                    }
                }

                val allTouchedTargets = (priorAllocations.keys + finalAllocations.keys).distinct()
                val payDateMillis = extractReceivedAtMillis(p, null) ?: eventDateMillis
                val updatedParentMappings = mutableListOf<AdxEntityMappingEntity>()
                val txsToUpsert = mutableListOf<TransactionEntity>()
                val reimbsToUpsert = mutableListOf<ReimbursementEntity>()
                var primaryLocalId: String? = null
                var primarySecondaryId: String? = null
                var primaryLocalTable = "reimbursements"

                for (revUuid in allTouchedTargets) {
                    val parentMap = existingMappings[revUuid] ?: continue
                    val allocCents = finalAllocations[revUuid] ?: 0L
                    val prevContribs = extractPaymentContributionsFromMeta(parentMap.metadataJson).toMutableMap()
                    val priorHeader = extractLongFromMeta(parentMap.metadataJson, "_vexfin_header_received_cents")
                    val hasTracking = prevContribs.isNotEmpty() || priorHeader != null
                    val selfPriorContrib = priorAllocations[revUuid] ?: prevContribs[record.syncUuid] ?: 0L

                    if (allocCents > 0L) {
                        prevContribs[record.syncUuid] = allocCents
                    } else {
                        prevContribs.remove(record.syncUuid)
                    }
                    val contribsSum = prevContribs.values.sum()

                    if (parentMap.localTable == "reimbursements") {
                        val parentReimb = existingReimbursements[parentMap.localEntityId]
                            ?: reimbursementDao.getById(parentMap.localEntityId)
                            ?: continue
                        val newReceived = if (hasTracking) {
                            maxOf(priorHeader ?: 0L, contribsSum)
                        } else {
                            // Legacy parent without structured tracking: apply delta safely without double-counting already-acknowledged header receipt
                            val deltaAdjusted = (parentReimb.amountReceivedCents - selfPriorContrib + allocCents).coerceAtLeast(0L)
                            maxOf(deltaAdjusted, contribsSum)
                        }
                        val newRequested = maxOf(parentReimb.amountRequestedCents, newReceived)
                        val newStatus = FinancialRulesEngine.resolveReimbursementStatus(
                            amountDueCents = parentReimb.amountDueCents,
                            amountRequestedCents = newRequested,
                            amountReceivedCents = newReceived
                        )

                        // Deterministic per-payment-per-reimbursement TransactionEntity so partial
                        // payments across different months NEVER overwrite each other's date or amount.
                        val paymentTxId = "tx_reimb_pay_${record.syncUuid}_${revUuid}"
                        val existingPaymentTx = existingTransactions[paymentTxId] ?: transactionDao.getById(paymentTxId)
                        val paymentTx: TransactionEntity? = when {
                            allocCents > 0L -> {
                                TransactionEntity(
                                    id = paymentTxId,
                                    title = "Recebimento: ${parentReimb.description}",
                                    notes = "Pagamento de reembolso ADX • UUID ${record.syncUuid} • Pai $revUuid",
                                    type = TransactionType.INCOME,
                                    status = TransactionStatus.SETTLED,
                                    plannedAmountCents = allocCents,
                                    effectiveAmountCents = allocCents,
                                    competencyDateMillis = payDateMillis,
                                    dueDateMillis = payDateMillis,
                                    settlementDateMillis = payDateMillis,
                                    categoryId = CAT_INC_REIMB,
                                    accountId = targetAccountId,
                                    vehicleId = parentReimb.vehicleId,
                                    reimbursementId = parentReimb.id,
                                    externalSource = ExternalSourceSystem.AUTOVEX_ADX,
                                    externalRecordId = "${record.syncUuid}:${revUuid}:reimbursement_payment",
                                    syncState = SyncState.SYNCED,
                                    syncVersion = record.recordVersion.toInt(),
                                    updatedAtMillis = now
                                )
                            }
                            existingPaymentTx != null && existingPaymentTx.status != TransactionStatus.CANCELLED -> {
                                existingPaymentTx.copy(
                                    status = TransactionStatus.CANCELLED,
                                    effectiveAmountCents = 0L,
                                    syncVersion = record.recordVersion.toInt(),
                                    updatedAtMillis = now
                                )
                            }
                            else -> null
                        }
                        paymentTx?.let { txsToUpsert.add(it) }

                        // Reconcile any legacy single-tx or header-only residual tx so total active cash-flow
                        // inflows for this reimbursement ALWAYS equal newReceived with ZERO double-counting.
                        val legacySingleTxId = "tx_reimb_pay_${revUuid}"
                        val legacySingleTx = existingTransactions[legacySingleTxId] ?: transactionDao.getById(legacySingleTxId)
                        if (legacySingleTx != null && legacySingleTx.status != TransactionStatus.CANCELLED) {
                            txsToUpsert.add(
                                legacySingleTx.copy(
                                    status = TransactionStatus.CANCELLED,
                                    effectiveAmountCents = 0L,
                                    updatedAtMillis = now
                                )
                            )
                        }
                        val headerTxId = when {
                            parentMap.entityType == "toll_reimbursement_history" -> "tx_reimb_${revUuid}"
                            parentReimb.id.startsWith("reimb_toll_adx_") -> "tx_reimb_toll_${revUuid}"
                            else -> parentReimb.vehicleEventId.removePrefix("ev_adx_")
                                .takeIf { it.isNotBlank() }
                                ?.let { "tx_km_reimb_$it" }
                        }
                        var adjustedHeaderTx: TransactionEntity? = null
                        if (headerTxId != null) {
                            val existingHeaderTx = existingTransactions[headerTxId] ?: transactionDao.getById(headerTxId)
                            if (existingHeaderTx != null && existingHeaderTx.status != TransactionStatus.CANCELLED) {
                                val headerResidual = ((priorHeader ?: 0L) - contribsSum).coerceAtLeast(0L)
                                if (headerResidual == 0L) {
                                    adjustedHeaderTx = existingHeaderTx.copy(
                                        status = TransactionStatus.CANCELLED,
                                        effectiveAmountCents = 0L,
                                        updatedAtMillis = now
                                    )
                                    txsToUpsert.add(adjustedHeaderTx)
                                } else if (headerResidual != existingHeaderTx.effectiveAmountCents) {
                                    adjustedHeaderTx = existingHeaderTx.copy(
                                        plannedAmountCents = headerResidual,
                                        effectiveAmountCents = headerResidual,
                                        updatedAtMillis = now
                                    )
                                    txsToUpsert.add(adjustedHeaderTx)
                                }
                            }
                        }

                        val postReimbTxMap = linkedMapOf<String, TransactionEntity>()
                        getAllReimbursementTransactions(parentReimb.id, existingTransactions)
                            .forEach { postReimbTxMap[it.id] = it }
                        paymentTx?.let { postReimbTxMap[it.id] = it }
                        if (legacySingleTx != null && legacySingleTx.status != TransactionStatus.CANCELLED) {
                            postReimbTxMap[legacySingleTx.id] = legacySingleTx.copy(status = TransactionStatus.CANCELLED, effectiveAmountCents = 0L)
                        }
                        adjustedHeaderTx?.let { postReimbTxMap[it.id] = it }
                        val activePostReimbTxs = postReimbTxMap.values.filter {
                            it.type == TransactionType.INCOME && it.status != TransactionStatus.CANCELLED
                        }
                        val reconciledReceived = activePostReimbTxs.sumOf { it.effectiveAmountCents }
                        val reconciledRequested = maxOf(newRequested, reconciledReceived)
                        val reconciledStatus = FinancialRulesEngine.resolveReimbursementStatus(
                            amountDueCents = parentReimb.amountDueCents,
                            amountRequestedCents = reconciledRequested,
                            amountReceivedCents = reconciledReceived
                        )
                        val activeLinkedTxId = selectLatestActiveReimbursementTxId(activePostReimbTxs)

                        val updatedReimb = parentReimb.copy(
                            amountReceivedCents = reconciledReceived,
                            amountRequestedCents = reconciledRequested,
                            status = reconciledStatus,
                            linkedCashFlowTransactionId = activeLinkedTxId,
                            updatedAtMillis = now
                        )
                        reimbsToUpsert.add(updatedReimb)

                        val updatedParentMeta = mergeMetadataFields(
                            parentMap.metadataJson,
                            mapOf(
                                "_vexfin_header_received_cents" to AdxJsonValue.Num((priorHeader ?: 0L).toString()),
                                "_vexfin_payment_contributions" to encodePaymentContributions(prevContribs)
                            )
                        )
                        updatedParentMappings.add(
                            parentMap.copy(
                                secondaryLocalId = activeLinkedTxId,
                                metadataJson = updatedParentMeta,
                                updatedAtMillis = now
                            )
                        )
                        if (primaryLocalId == null) {
                            primaryLocalTable = "reimbursements"
                            primaryLocalId = updatedReimb.id
                            primarySecondaryId = activeLinkedTxId
                        }
                    } else {
                        val parentTx = existingTransactions[parentMap.localEntityId]
                            ?: transactionDao.getById(parentMap.localEntityId)
                            ?: continue
                        val newEffective = if (hasTracking) {
                            maxOf(priorHeader ?: 0L, contribsSum)
                        } else {
                            val deltaAdjusted = (parentTx.effectiveAmountCents - selfPriorContrib + allocCents).coerceAtLeast(0L)
                            maxOf(deltaAdjusted, contribsSum)
                        }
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
                            settlementDateMillis = if (newEffective > 0L) payDateMillis else parentTx.settlementDateMillis,
                            updatedAtMillis = now
                        )
                        txsToUpsert.add(updatedParent)
                        val updatedParentMeta = mergeMetadataFields(
                            parentMap.metadataJson,
                            mapOf(
                                "_vexfin_header_received_cents" to AdxJsonValue.Num((priorHeader ?: 0L).toString()),
                                "_vexfin_payment_contributions" to encodePaymentContributions(prevContribs)
                            )
                        )
                        updatedParentMappings.add(
                            parentMap.copy(
                                metadataJson = updatedParentMeta,
                                updatedAtMillis = now
                            )
                        )
                        if (primaryLocalId == null) {
                            primaryLocalTable = "transactions"
                            primaryLocalId = updatedParent.id
                            primarySecondaryId = revUuid
                        }
                    }
                }

                val paymentMeta = mergeMetadataFields(
                    canonicalMeta,
                    mapOf("_vexfin_payment_allocations" to encodePaymentContributions(finalAllocations))
                )
                val mapping = buildMapping(
                    primaryLocalTable,
                    primaryLocalId ?: record.syncUuid,
                    if (finalAllocations.size > 1) record.syncUuid else primarySecondaryId
                ).copy(metadataJson = paymentMeta)

                commitAtomic(dryRun) {
                    txsToUpsert.forEach { transactionDao.upsert(it) }
                    reimbsToUpsert.forEach { reimbursementDao.upsert(it) }
                    updatedParentMappings.forEach { adxReceiverDao.upsertMapping(it) }
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, primaryLocalId ?: record.syncUuid)
                }
                txsToUpsert.forEach { existingTransactions[it.id] = it }
                reimbsToUpsert.forEach { existingReimbursements[it.id] = it }
                updatedParentMappings.forEach { existingMappings[it.syncUuid] = it }
                existingMappings[record.syncUuid] = mapping

                val summaryMsg = if (finalAllocations.size > 1) {
                    "Pagamento consolidado (${paidCents}c) conciliado em ${finalAllocations.size} receitas sem dupla contagem."
                } else {
                    "Pagamento aplicado à receita pai (${paidCents}c) com entrada financeira única."
                }
                return acceptedItem(record, primaryLocalId ?: record.syncUuid, summaryMsg)
            }

            "toll_reimbursement_history" -> return mapAndPersistTollReimbursementHistory(
                record = record,
                prior = prior,
                pkg = pkg,
                dryRun = dryRun,
                now = now,
                eventDateMillis = eventDateMillis,
                targetAccountId = targetAccountId,
                canonicalMeta = canonicalMeta,
                existingMappings = existingMappings,
                existingVehicles = existingVehicles,
                existingTransactions = existingTransactions,
                existingReimbursements = existingReimbursements,
                auditToTollMap = auditToTollMap,
                auditToBatchMap = auditToBatchMap,
                auditToTripMap = auditToTripMap,
                tollCoveredByRevenueMap = tollCoveredByRevenueMap
            )

            else -> return rejectedItem(record, "Entidade '${record.entityType}' não mapeada no perfil FINANCIAL_CORE.")
        }
    }

    private suspend fun mapAndPersistTollReimbursementHistory(
        record: AdxEntityRecordV1,
        prior: AdxEntityMappingEntity?,
        pkg: AdxParsedPackageV1,
        dryRun: Boolean,
        now: Long,
        eventDateMillis: Long,
        targetAccountId: String,
        canonicalMeta: String,
        existingMappings: MutableMap<String, AdxEntityMappingEntity>,
        existingVehicles: MutableMap<String, VehicleEntity>,
        existingTransactions: MutableMap<String, TransactionEntity>,
        existingReimbursements: MutableMap<String, ReimbursementEntity>,
        auditToTollMap: Map<String, String>,
        auditToBatchMap: Map<String, String>,
        auditToTripMap: Map<String, String>,
        tollCoveredByRevenueMap: Map<String, String>
    ): AdxReceiptItemConfirmationV1 {
        val p = record.payload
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

        val relatedTollUuid = auditToTollMap[record.syncUuid]
            ?: p.stringOrNull("tollEntryUuid")?.takeIf { it.isNotBlank() }
            ?: p.stringOrNull("toll_entry_uuid")?.takeIf { it.isNotBlank() }
        val relatedTripUuid = auditToTripMap[record.syncUuid]
            ?: p.stringOrNull("tripEntryUuid")?.takeIf { it.isNotBlank() }
            ?: p.stringOrNull("trip_entry_uuid")?.takeIf { it.isNotBlank() }
        val relatedBatchUuid = auditToBatchMap[record.syncUuid]
            ?: p.stringOrNull("tollBatchUuid")?.takeIf { it.isNotBlank() }
            ?: p.stringOrNull("toll_batch_uuid")?.takeIf { it.isNotBlank() }
            ?: p.stringOrNull("batchUuid")?.takeIf { it.isNotBlank() }
            ?: p.stringOrNull("batch_uuid")?.takeIf { it.isNotBlank() }

        val rawStatus = (
            p.stringOrNull("status")
                ?: p.stringOrNull("state")
                ?: p.stringOrNull("reimbursementStatus")
                ?: p.stringOrNull("reimbursement_status")
            )?.uppercase()
        val explicitReceivedCents = parseReimbursementReceivedCents(p)
        val explicitReceivedDate = extractReceivedAtMillis(p, null)
        val hasCashReceiptProof = (explicitReceivedCents != null && explicitReceivedCents > 0L) ||
            explicitReceivedDate != null ||
            rawStatus in setOf("RECEIVED", "RECEBIDO", "PAID", "SETTLED", "COMPENSATED", "CONSOLIDATED")
        val hasAuditTransitionMarkers = p.stringOrNull("operationType") != null ||
            p.stringOrNull("operation_type") != null ||
            p.entries.containsKey("previousReimbursed") ||
            p.entries.containsKey("previous_reimbursed") ||
            p.entries.containsKey("newReimbursed") ||
            p.entries.containsKey("new_reimbursed")

        // 1. AUTOVEX Audit Transition Log (e.g., 155 batch history events without cash proof or explicit open lifecycle):
        // Must NEVER generate 155 fake receivables or fake cash inflows!
        val isUnverifiedAuditEvent = (hasAuditTransitionMarkers && rawStatus == null && !hasCashReceiptProof) ||
            (rawStatus == "REIMBURSED" && !hasCashReceiptProof)
        if (isUnverifiedAuditEvent) {
            val linkedTollLocalId = relatedTollUuid?.let { existingMappings[it]?.localEntityId ?: "ev_adx_$it" }
            val mapping = buildMapping(
                localTable = "adx_audit_history",
                localId = linkedTollLocalId ?: record.syncUuid,
                secondaryId = relatedBatchUuid ?: relatedTollUuid
            )
            commitAtomic(dryRun) {
                adxReceiverDao.upsertMapping(mapping)
                recordLegacyImportLog(pkg, record, mapping.localEntityId)
            }
            existingMappings[record.syncUuid] = mapping
            return acceptedItem(
                record,
                mapping.localEntityId,
                "Histórico de transição de pedágio auditado sem gerar recebível ou entrada de caixa fictícia."
            )
        }

        // 2. Anti-duplication against revenue_entries covering the same toll
        val coveringRevUuid = relatedTollUuid?.let { tollCoveredByRevenueMap[it] }
        if (coveringRevUuid != null) {
            val coveringRevMap = existingMappings[coveringRevUuid]
            if (coveringRevMap != null) {
                val mapping = buildMapping(
                    localTable = coveringRevMap.localTable,
                    localId = coveringRevMap.localEntityId,
                    secondaryId = coveringRevMap.secondaryLocalId
                )
                commitAtomic(dryRun) {
                    adxReceiverDao.upsertMapping(mapping)
                    recordLegacyImportLog(pkg, record, coveringRevMap.localEntityId)
                }
                existingMappings[record.syncUuid] = mapping
                return AdxReceiptItemConfirmationV1(
                    syncUuid = record.syncUuid,
                    entityType = record.entityType,
                    changeId = record.changeId,
                    changeSequence = record.changeSequence,
                    contentDigest = record.contentDigest,
                    outcome = AdxReceiptItemOutcomeV1.DUPLICATE,
                    reason = "Pedágio '$relatedTollUuid' já conciliado pela receita '$coveringRevUuid' (duplicidade bloqueada).",
                    localEntityId = coveringRevMap.localEntityId
                )
            }
        }

        val amountCents = AdxCanonicalJson.parseMoneyToCents(
            p,
            centsKeys = listOf("amountCents", "reimbursedAmountCents", "amountDueCents", "amount_cents", "reimbursed_amount_cents", "amount_due_cents"),
            decimalKeys = listOf("amountBrl", "amount", "amount_brl")
        ) ?: return rejectedItem(record, "Reembolso sem valor monetário válido.")
        if (amountCents < 0L) return rejectedItem(record, "Valor negativo inválido em toll_reimbursement_history.")

        val stateRaw = rawStatus ?: "ESTIMATED"
        if ((explicitReceivedCents ?: 0L) < 0L) {
            return rejectedItem(record, "Valor recebido negativo inválido em toll_reimbursement_history.")
        }
        if (stateRaw in setOf("PARTIALLY_RECEIVED", "PARTIAL", "PARCIAL", "PARCIALMENTE_RECEBIDO") &&
            (explicitReceivedCents ?: 0L) <= 0L
        ) {
            return rejectedItem(record, "Reembolso parcial de pedágio exige valor recebido maior que zero.")
        }

        val declaredReceivedCents = when {
            explicitReceivedCents != null -> explicitReceivedCents
            stateRaw in setOf("RECEIVED", "RECEBIDO", "PAID", "SETTLED", "COMPENSATED", "CONSOLIDATED", "REIMBURSED") -> amountCents
            else -> 0L
        }

        val vehicleUuid = p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid")
        val vehicleId = resolveLocalVehicleId(vehicleUuid, existingMappings, existingVehicles)
        val relatedEventUuid = relatedTollUuid ?: relatedTripUuid
        val localEventId = relatedEventUuid?.let { existingMappings[it]?.localEntityId ?: "ev_adx_$it" } ?: record.syncUuid

        val reimbId = prior?.localEntityId ?: "reimb_adx_${record.syncUuid}"
        val existingReimb = existingReimbursements[reimbId] ?: reimbursementDao.getById(reimbId)

        // 1:N integrity: ALWAYS use deterministic header tx ID for toll_reimbursement_history;
        // NEVER overwrite individual revenue_payments (tx_reimb_pay_*) or manual local receipts.
        val headerTxId = "tx_reimb_${record.syncUuid}"
        val existingHeaderTx = existingTransactions[headerTxId] ?: transactionDao.getById(headerTxId)
        val existingPaymentContribs = extractPaymentContributionsFromMeta(prior?.metadataJson)
        val activeNonHeaderTxs = getActiveNonHeaderReimbursementTransactions(
            reimbId = reimbId,
            headerTxId = headerTxId,
            existingTransactions = existingTransactions
        )
        val activeNonHeaderSum = activeNonHeaderTxs.sumOf { it.effectiveAmountCents }
        val headerResidualCents = (declaredReceivedCents - activeNonHeaderSum).coerceAtLeast(0L)
        val finalReceivedCents = activeNonHeaderSum + headerResidualCents

        val requestedCents = maxOf(
            when {
                stateRaw in setOf("REQUESTED", "SOLICITADO") -> maxOf(amountCents, finalReceivedCents)
                finalReceivedCents > 0L -> maxOf(existingReimb?.amountRequestedCents ?: 0L, amountCents, finalReceivedCents)
                else -> existingReimb?.amountRequestedCents ?: 0L
            },
            finalReceivedCents
        )
        val mappedStatus = FinancialRulesEngine.resolveReimbursementStatus(
            amountDueCents = amountCents,
            amountRequestedCents = requestedCents,
            amountReceivedCents = finalReceivedCents
        )

        val linkedIncomeTx: TransactionEntity? = when {
            headerResidualCents > 0L -> {
                val effectiveReceiveDate = explicitReceivedDate
                    ?: existingHeaderTx?.settlementDateMillis
                    ?: eventDateMillis
                val txStatus = if (activeNonHeaderSum > 0L || (finalReceivedCents >= amountCents && amountCents > 0L)) {
                    TransactionStatus.SETTLED
                } else {
                    TransactionStatus.PARTIALLY_SETTLED
                }
                TransactionEntity(
                    id = headerTxId,
                    title = p.stringOrNull("description") ?: "Reembolso Recebido AUTOVEX",
                    notes = "Reembolso confirmado ADX • UUID ${record.syncUuid}",
                    type = TransactionType.INCOME,
                    status = txStatus,
                    plannedAmountCents = if (activeNonHeaderSum == 0L) maxOf(amountCents, headerResidualCents) else headerResidualCents,
                    effectiveAmountCents = headerResidualCents,
                    competencyDateMillis = effectiveReceiveDate,
                    dueDateMillis = effectiveReceiveDate,
                    settlementDateMillis = effectiveReceiveDate,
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
            }
            existingHeaderTx != null && existingHeaderTx.status != TransactionStatus.CANCELLED -> {
                existingHeaderTx.copy(
                    status = TransactionStatus.CANCELLED,
                    effectiveAmountCents = 0L,
                    syncVersion = record.recordVersion.toInt(),
                    updatedAtMillis = now
                )
            }
            else -> null
        }

        val postActiveTxs = activeNonHeaderTxs + listOfNotNull(
            linkedIncomeTx?.takeIf { it.status != TransactionStatus.CANCELLED }
        )
        val activeLinkedTxId = selectLatestActiveReimbursementTxId(postActiveTxs)
        val reimbursement = ReimbursementEntity(
            id = reimbId,
            vehicleId = vehicleId,
            vehicleEventId = localEventId,
            description = p.stringOrNull("description") ?: "Reembolso Pedágio/Viagem ADX",
            distanceKm = p.decimalOrNull("distanceKm")?.toDouble() ?: existingReimb?.distanceKm ?: 0.0,
            ratePerKmCents = AdxCanonicalJson.parseMoneyToCents(p, listOf("ratePerKmCents", "rate_per_km_cents"), listOf("ratePerKm", "rate_per_km"))
                ?: existingReimb?.ratePerKmCents ?: 0L,
            amountDueCents = amountCents,
            amountRequestedCents = requestedCents,
            amountReceivedCents = finalReceivedCents,
            status = mappedStatus,
            linkedCashFlowTransactionId = activeLinkedTxId,
            createdAtMillis = existingReimb?.createdAtMillis ?: now,
            updatedAtMillis = now
        )
        val trackingFields = linkedMapOf<String, AdxJsonValue>(
            "_vexfin_header_received_cents" to AdxJsonValue.Num(declaredReceivedCents.toString()),
            "_vexfin_payment_contributions" to encodePaymentContributions(existingPaymentContribs)
        )
        val mapping = buildMapping("reimbursements", reimbursement.id, activeLinkedTxId).copy(
            metadataJson = mergeMetadataFields(canonicalMeta, trackingFields)
        )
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
            ReimbursementStatus.RECEIVED -> "Reembolso RECEBIDO confirmado com integridade 1:N."
            ReimbursementStatus.PARTIALLY_RECEIVED -> "Reembolso PARCIAL confirmado (${finalReceivedCents}c de ${amountCents}c)."
            ReimbursementStatus.REQUESTED -> "Reembolso SOLICITADO registrado (sem entrada efetiva até recebimento)."
            else -> "Reembolso ESTIMADO/DEVIDO registrado (sem entrada efetiva)."
        }
        return acceptedItem(record, reimbursement.id, detail)
    }

    private suspend fun processTombstone(
        tombstone: AdxTombstoneV1,
        pkg: AdxParsedPackageV1,
        dryRun: Boolean,
        now: Long,
        existingMappings: MutableMap<String, AdxEntityMappingEntity>,
        existingPeriods: List<com.example.data.local.FinancialPeriodEntity>,
        existingTransactions: MutableMap<String, TransactionEntity>,
        existingVehicleEvents: MutableMap<String, VehicleEventEntity>,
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

        // Collect ALL affected financial & vehicle-event dates (never rely solely on deletedAtMillis
        // when a VehicleEventEntity or linked financial transactions belong to a closed/reconciled period).
        val datesToProtect = linkedSetOf<Long>()
        val linkedTxsToCancel = linkedMapOf<String, TransactionEntity>()

        suspend fun registerLinkedTx(txId: String?) {
            if (txId.isNullOrBlank()) return
            val tx = existingTransactions[txId] ?: transactionDao.getById(txId) ?: return
            linkedTxsToCancel[tx.id] = tx
            datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(tx))
        }

        suspend fun registerReimbursementLinks(reimb: ReimbursementEntity?) {
            if (reimb == null) return
            val ev = existingVehicleEvents[reimb.vehicleEventId] ?: vehicleDao.getEventById(reimb.vehicleEventId)
            ev?.let { datesToProtect.add(it.eventDateMillis) }
            registerLinkedTx(reimb.linkedCashFlowTransactionId)
            val allReimbTxs = (
                transactionDao.getByReimbursementId(reimb.id) +
                    existingTransactions.values.filter { it.reimbursementId == reimb.id }
                ).distinctBy { it.id }
            allReimbTxs.forEach { tx ->
                linkedTxsToCancel[tx.id] = tx
                datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(tx))
            }
        }

        val paymentPrefix = "tx_reimb_pay_${tombstone.syncUuid}_"
        val affectedPaymentRevUuids = linkedSetOf<String>()

        when {
            mapping.entityType == "revenue_payments" -> {
                val storedAllocations = extractPriorPaymentAllocations(mapping.metadataJson, emptyList())
                affectedPaymentRevUuids.addAll(storedAllocations.keys)

                // Locate all deterministic per-payment-per-reimbursement transactions (both DB and cache)
                for (revUuid in storedAllocations.keys) {
                    val payTxId = "${paymentPrefix}${revUuid}"
                    registerLinkedTx(payTxId)
                    val parentMap = existingMappings[revUuid]
                    if (parentMap?.localTable == "reimbursements") {
                        getAllReimbursementTransactions(parentMap.localEntityId, existingTransactions)
                            .filter {
                                it.id.startsWith(paymentPrefix) ||
                                    it.externalRecordId?.startsWith("${tombstone.syncUuid}:") == true
                            }
                            .forEach { tx ->
                                linkedTxsToCancel[tx.id] = tx
                                if (tx.status != TransactionStatus.CANCELLED) {
                                    datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(tx))
                                }
                            }
                    } else if (parentMap?.localTable == "transactions") {
                        val parentTx = existingTransactions[parentMap.localEntityId]
                            ?: transactionDao.getById(parentMap.localEntityId)
                        if (parentTx != null && parentTx.status != TransactionStatus.CANCELLED) {
                            datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(parentTx))
                        }
                    }
                }
                existingTransactions.values
                    .filter {
                        it.id.startsWith(paymentPrefix) ||
                            it.externalRecordId?.startsWith("${tombstone.syncUuid}:") == true
                    }
                    .forEach { tx ->
                        linkedTxsToCancel[tx.id] = tx
                        if (tx.status != TransactionStatus.CANCELLED) {
                            datesToProtect.add(FinancialRulesEngine.effectiveDateMillis(tx))
                        }
                        if (tx.id.startsWith(paymentPrefix)) {
                            tx.id.removePrefix(paymentPrefix).takeIf { it.isNotBlank() }?.let {
                                affectedPaymentRevUuids.add(it)
                            }
                        }
                    }
                mapping.secondaryLocalId
                    ?.takeIf { it.startsWith(paymentPrefix) }
                    ?.let { secTxId ->
                        registerLinkedTx(secTxId)
                        secTxId.removePrefix(paymentPrefix).takeIf { it.isNotBlank() }?.let {
                            affectedPaymentRevUuids.add(it)
                        }
                    }
                // Fallback for legacy single-target revenue_payments mapping without _vexfin_payment_allocations
                if (affectedPaymentRevUuids.isEmpty() && mapping.localTable == "reimbursements") {
                    existingMappings.values
                        .firstOrNull {
                            it.localTable == "reimbursements" &&
                                it.localEntityId == mapping.localEntityId &&
                                it.entityType != "revenue_payments"
                        }
                        ?.syncUuid
                        ?.let { affectedPaymentRevUuids.add(it) }
                }
            }
            mapping.localTable == "transactions" -> {
                registerLinkedTx(mapping.localEntityId)
            }
            mapping.localTable == "reimbursements" -> {
                val reimb = existingReimbursements[mapping.localEntityId] ?: reimbursementDao.getById(mapping.localEntityId)
                registerReimbursementLinks(reimb)
                registerLinkedTx(mapping.secondaryLocalId)
            }
            mapping.localTable == "vehicle_events" -> {
                val ev = existingVehicleEvents[mapping.localEntityId] ?: vehicleDao.getEventById(mapping.localEntityId)
                ev?.let {
                    datesToProtect.add(it.eventDateMillis)
                    registerLinkedTx(it.linkedTransactionId)
                }
                if (mapping.entityType == "trip_entries") {
                    val reimbId = mapping.secondaryLocalId ?: "reimb_adx_${tombstone.syncUuid}"
                    val reimb = existingReimbursements[reimbId] ?: reimbursementDao.getById(reimbId)
                    registerReimbursementLinks(reimb)
                    registerLinkedTx("tx_km_reimb_${tombstone.syncUuid}")
                } else {
                    registerLinkedTx(mapping.secondaryLocalId)
                }
            }
            else -> {
                registerLinkedTx(mapping.secondaryLocalId)
            }
        }

        if (datesToProtect.isEmpty()) {
            datesToProtect.add(tombstone.deletedAtMillis.takeIf { it > 0L } ?: now)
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
                        changeId = tombstone.changeId,
                        syncUuid = tombstone.syncUuid,
                        entityType = tombstone.entityType,
                        conflictCode = "CLOSED_PERIOD_TOMBSTONE_CONFLICT",
                        reason = "Exclusão bloqueada em período fechado: ${guard.reason}",
                        resolutionStatus = "OPEN",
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
        }

        // Open period: cancel financial transactions (preserving historical audit rows!) and mark mapping deleted
        val updatedMapping = mapping.copy(
            isDeleted = true,
            lastChangeId = tombstone.changeId,
            lastPackageId = pkg.manifest.packageId,
            updatedAtMillis = now
        )
        val txsToUpsert = mutableListOf<TransactionEntity>()
        val cancelledTxs = linkedTxsToCancel.values
            .filter { it.status != TransactionStatus.CANCELLED }
            .map {
                it.copy(
                    status = TransactionStatus.CANCELLED,
                    effectiveAmountCents = 0L,
                    updatedAtMillis = now
                )
            }
        txsToUpsert.addAll(cancelledTxs)
        val cancelledTxIds = linkedTxsToCancel.keys

        val updatedReimbs = mutableListOf<ReimbursementEntity>()
        val updatedParentMappings = mutableListOf<AdxEntityMappingEntity>()

        when {
            mapping.entityType == "revenue_payments" -> {
                val processedReimbIds = mutableSetOf<String>()
                for (revUuid in affectedPaymentRevUuids) {
                    val parentMap = existingMappings[revUuid] ?: continue
                    val prevContribs = extractPaymentContributionsFromMeta(parentMap.metadataJson).toMutableMap()
                    prevContribs.remove(tombstone.syncUuid)

                    if (parentMap.localTable == "reimbursements") {
                        val reimb = existingReimbursements[parentMap.localEntityId]
                            ?: reimbursementDao.getById(parentMap.localEntityId)
                            ?: continue
                        processedReimbIds.add(reimb.id)

                        val remainingActiveTxs = getAllReimbursementTransactions(reimb.id, existingTransactions)
                            .filter {
                                it.id !in cancelledTxIds &&
                                    it.type == TransactionType.INCOME &&
                                    it.status != TransactionStatus.CANCELLED
                            }
                        val recalculatedReceivedCents = remainingActiveTxs.sumOf { it.effectiveAmountCents }
                        val recalculatedRequestedCents = maxOf(reimb.amountRequestedCents, recalculatedReceivedCents)
                        val recalculatedStatus = FinancialRulesEngine.resolveReimbursementStatus(
                            amountDueCents = reimb.amountDueCents,
                            amountRequestedCents = recalculatedRequestedCents,
                            amountReceivedCents = recalculatedReceivedCents
                        )
                        val latestActiveTxId = selectLatestActiveReimbursementTxId(remainingActiveTxs)
                        updatedReimbs.add(
                            reimb.copy(
                                amountReceivedCents = recalculatedReceivedCents,
                                amountRequestedCents = recalculatedRequestedCents,
                                status = recalculatedStatus,
                                linkedCashFlowTransactionId = latestActiveTxId,
                                updatedAtMillis = now
                            )
                        )

                        val headerTxId = when {
                            parentMap.entityType == "toll_reimbursement_history" -> "tx_reimb_${revUuid}"
                            reimb.id.startsWith("reimb_toll_adx_") -> "tx_reimb_toll_${revUuid}"
                            else -> reimb.vehicleEventId.removePrefix("ev_adx_")
                                .takeIf { it.isNotBlank() }
                                ?.let { "tx_km_reimb_$it" }
                        }
                        val activeHeaderAmount = headerTxId?.let { hId ->
                            remainingActiveTxs.firstOrNull { it.id == hId }?.effectiveAmountCents
                        } ?: 0L
                        val updatedParentMeta = mergeMetadataFields(
                            parentMap.metadataJson,
                            mapOf(
                                "_vexfin_header_received_cents" to AdxJsonValue.Num(activeHeaderAmount.toString()),
                                "_vexfin_payment_contributions" to encodePaymentContributions(prevContribs)
                            )
                        )
                        updatedParentMappings.add(
                            parentMap.copy(
                                secondaryLocalId = latestActiveTxId,
                                metadataJson = updatedParentMeta,
                                updatedAtMillis = now
                            )
                        )
                    } else if (parentMap.localTable == "transactions") {
                        val parentTx = existingTransactions[parentMap.localEntityId]
                            ?: transactionDao.getById(parentMap.localEntityId)
                            ?: continue
                        val priorHeader = extractLongFromMeta(parentMap.metadataJson, "_vexfin_header_received_cents") ?: 0L
                        val recalculatedEffective = maxOf(priorHeader, prevContribs.values.sum())
                        val newStatus = when {
                            recalculatedEffective >= parentTx.plannedAmountCents && parentTx.plannedAmountCents > 0L -> TransactionStatus.SETTLED
                            recalculatedEffective > 0L -> TransactionStatus.PARTIALLY_SETTLED
                            else -> TransactionStatus.DUE
                        }
                        txsToUpsert.add(
                            parentTx.copy(
                                effectiveAmountCents = recalculatedEffective,
                                status = newStatus,
                                settlementDateMillis = if (recalculatedEffective > 0L) parentTx.settlementDateMillis else null,
                                updatedAtMillis = now
                            )
                        )
                        val updatedParentMeta = mergeMetadataFields(
                            parentMap.metadataJson,
                            mapOf(
                                "_vexfin_header_received_cents" to AdxJsonValue.Num(priorHeader.toString()),
                                "_vexfin_payment_contributions" to encodePaymentContributions(prevContribs)
                            )
                        )
                        updatedParentMappings.add(
                            parentMap.copy(
                                metadataJson = updatedParentMeta,
                                updatedAtMillis = now
                            )
                        )
                    }
                }
                // Safety fallback: if a legacy payment had no revUuid mapping, recalculate its primary reimbursement from remaining active txs
                if (mapping.localTable == "reimbursements" && mapping.localEntityId !in processedReimbIds) {
                    val reimb = existingReimbursements[mapping.localEntityId]
                        ?: reimbursementDao.getById(mapping.localEntityId)
                    if (reimb != null) {
                        val remainingActiveTxs = getAllReimbursementTransactions(reimb.id, existingTransactions)
                            .filter {
                                it.id !in cancelledTxIds &&
                                    it.type == TransactionType.INCOME &&
                                    it.status != TransactionStatus.CANCELLED
                            }
                        val recalculatedReceivedCents = remainingActiveTxs.sumOf { it.effectiveAmountCents }
                        val recalculatedRequestedCents = maxOf(reimb.amountRequestedCents, recalculatedReceivedCents)
                        val recalculatedStatus = FinancialRulesEngine.resolveReimbursementStatus(
                            amountDueCents = reimb.amountDueCents,
                            amountRequestedCents = recalculatedRequestedCents,
                            amountReceivedCents = recalculatedReceivedCents
                        )
                        val latestActiveTxId = selectLatestActiveReimbursementTxId(remainingActiveTxs)
                        updatedReimbs.add(
                            reimb.copy(
                                amountReceivedCents = recalculatedReceivedCents,
                                amountRequestedCents = recalculatedRequestedCents,
                                status = recalculatedStatus,
                                linkedCashFlowTransactionId = latestActiveTxId,
                                updatedAtMillis = now
                            )
                        )
                    }
                }
            }
            mapping.localTable == "reimbursements" -> {
                val reimb = existingReimbursements[mapping.localEntityId] ?: reimbursementDao.getById(mapping.localEntityId)
                reimb?.let {
                    val remainingActiveTxs = getAllReimbursementTransactions(it.id, existingTransactions)
                        .filter { tx ->
                            tx.id !in cancelledTxIds &&
                                tx.type == TransactionType.INCOME &&
                                tx.status != TransactionStatus.CANCELLED
                        }
                    val recalculatedReceivedCents = remainingActiveTxs.sumOf { tx -> tx.effectiveAmountCents }
                    val latestActiveTxId = selectLatestActiveReimbursementTxId(remainingActiveTxs)
                    val recalculatedStatus = if (recalculatedReceivedCents == 0L) {
                        ReimbursementStatus.PENDING_DUE
                    } else {
                        FinancialRulesEngine.resolveReimbursementStatus(
                            amountDueCents = it.amountDueCents,
                            amountRequestedCents = maxOf(it.amountRequestedCents, recalculatedReceivedCents),
                            amountReceivedCents = recalculatedReceivedCents
                        )
                    }
                    updatedReimbs.add(
                        it.copy(
                            amountReceivedCents = recalculatedReceivedCents,
                            status = recalculatedStatus,
                            linkedCashFlowTransactionId = latestActiveTxId,
                            updatedAtMillis = now
                        )
                    )
                }
            }
            mapping.entityType == "trip_entries" -> {
                val reimbId = mapping.secondaryLocalId ?: "reimb_adx_${tombstone.syncUuid}"
                val reimb = existingReimbursements[reimbId] ?: reimbursementDao.getById(reimbId)
                reimb?.let {
                    updatedReimbs.add(
                        it.copy(
                            amountReceivedCents = 0L,
                            status = ReimbursementStatus.PENDING_DUE,
                            linkedCashFlowTransactionId = null,
                            updatedAtMillis = now
                        )
                    )
                }
            }
        }
        commitAtomic(dryRun) {
            txsToUpsert.forEach { transactionDao.upsert(it) }
            updatedReimbs.forEach { reimbursementDao.upsert(it) }
            updatedParentMappings.forEach { adxReceiverDao.upsertMapping(it) }
            adxReceiverDao.upsertMapping(updatedMapping)
        }
        txsToUpsert.forEach { existingTransactions[it.id] = it }
        updatedReimbs.forEach { existingReimbursements[it.id] = it }
        updatedParentMappings.forEach { existingMappings[it.syncUuid] = it }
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
        val modeRaw = (
            p.stringOrNull("tripMode")
                ?: p.stringOrNull("trip_mode")
                ?: p.stringOrNull("purpose")
                ?: p.stringOrNull("mode")
                ?: ""
            ).uppercase()
        return modeRaw in setOf("WORK", "TRABALHO", "BUSINESS", "CORPORATE")
    }

    private fun extractTripDistanceKm(p: AdxJsonValue.Obj): Double? {
        p.decimalOrNull("distanceKm")?.let { return it.toDouble() }
        p.decimalOrNull("distance_km")?.let { return it.toDouble() }
        val startOdo = p.decimalOrNull("startOdometer") ?: p.decimalOrNull("start_odometer")
        val endOdo = p.decimalOrNull("endOdometer") ?: p.decimalOrNull("end_odometer")
        if (startOdo != null && endOdo != null) {
            return (endOdo.subtract(startOdo)).toDouble()
        }
        return null
    }

    private fun resolveCostTripMode(
        record: AdxEntityRecordV1,
        costLinkedTripsMap: Map<String, List<String>>,
        auditToTollMap: Map<String, String>,
        incomingByUuid: Map<String, AdxEntityRecordV1>,
        existingMappings: Map<String, AdxEntityMappingEntity>,
        existingVehicleEvents: Map<String, VehicleEventEntity>
    ): Pair<TripMode, String> {
        val p = record.payload
        val rawPurpose = p.stringOrNull("tripMode")
            ?: p.stringOrNull("trip_mode")
            ?: p.stringOrNull("purpose")
            ?: p.stringOrNull("mode")
            ?: p.stringOrNull("classification")

        if (rawPurpose != null && rawPurpose.isNotBlank()) {
            when (rawPurpose.trim().uppercase()) {
                "WORK", "TRABALHO", "BUSINESS", "CORPORATE" -> return TripMode.WORK to "EXPLICIT_WORK_FLAG"
                "PERSONAL", "PESSOAL", "PRIVATE", "PARTICULAR" -> return TripMode.PERSONAL to "EXPLICIT_PERSONAL_FLAG"
                else -> return TripMode.PERSONAL to "AMBIGUOUS_PURPOSE_CONSERVATIVE_PERSONAL:$rawPurpose"
            }
        }

        val explicitBoolWork = p.boolOrNull("isReimbursable")
            ?: p.boolOrNull("is_reimbursable")
            ?: p.boolOrNull("workRelated")
            ?: p.boolOrNull("work_related")

        val payloadTripUuids = listOfNotNull(
            p.stringOrNull("tripEntryUuid")?.takeIf { it.isNotBlank() },
            p.stringOrNull("trip_entry_uuid")?.takeIf { it.isNotBlank() },
            p.stringOrNull("linkedTripUuid")?.takeIf { it.isNotBlank() },
            p.stringOrNull("linked_trip_uuid")?.takeIf { it.isNotBlank() }
        )
        val allTripUuids = (payloadTripUuids + costLinkedTripsMap[record.syncUuid].orEmpty()).distinct()
        if (allTripUuids.isNotEmpty()) {
            val resolvedModes = allTripUuids.mapNotNull { tripUuid ->
                incomingByUuid[tripUuid]?.payload?.let { tp ->
                    if (isWorkTrip(tp)) TripMode.WORK else TripMode.PERSONAL
                } ?: existingVehicleEvents[existingMappings[tripUuid]?.localEntityId ?: "ev_adx_$tripUuid"]?.tripMode
            }.distinct()
            if (resolvedModes.size > 1) {
                return TripMode.PERSONAL to "AMBIGUOUS_MULTI_TRIP_CONSERVATIVE_PERSONAL"
            }
            if (resolvedModes.size == 1) {
                return if (resolvedModes.first() == TripMode.WORK) {
                    if (explicitBoolWork == false) {
                        TripMode.PERSONAL to "EXPLICIT_IS_REIMBURSABLE_FALSE_OVERRIDE"
                    } else {
                        TripMode.WORK to "LINKED_WORK_TRIP"
                    }
                } else {
                    TripMode.PERSONAL to "LINKED_PERSONAL_TRIP"
                }
            }
        }

        if (explicitBoolWork == true) return TripMode.WORK to "EXPLICIT_IS_REIMBURSABLE_TRUE"
        if (explicitBoolWork == false) return TripMode.PERSONAL to "EXPLICIT_IS_REIMBURSABLE_FALSE"

        if (record.entityType == "toll_entries") {
            val isReimbursed = p.boolOrNull("isReimbursed") ?: p.boolOrNull("is_reimbursed")
            if (isReimbursed == true || record.syncUuid in auditToTollMap.values) {
                return TripMode.WORK to "AUDITED_OR_REIMBURSED_TOLL"
            }
        }

        return TripMode.PERSONAL to "NO_WORK_EVIDENCE_CONSERVATIVE_PERSONAL"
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
            "mirrorOfUuid", "mirror_of_uuid",
            "sourceEntityUuid", "source_entity_uuid",
            "linkedEntityUuid", "linked_entity_uuid",
            "linkedRecordUuid", "linked_record_uuid",
            "mirrorsEntityUuid", "mirrors_entity_uuid",
            "linkedFuelUuid", "linked_fuel_uuid", "fuelEntryUuid", "fuel_entry_uuid", "mirrorsFuelUuid", "mirrors_fuel_uuid",
            "linkedMaintenanceUuid", "linked_maintenance_uuid", "maintenanceEntryUuid", "maintenance_entry_uuid", "mirrorsMaintenanceUuid", "mirrors_maintenance_uuid",
            "linkedTollUuid", "linked_toll_uuid", "mirrorsTollUuid", "mirrors_toll_uuid",
            "linkedTripUuid", "linked_trip_uuid", "mirrorsTripUuid", "mirrors_trip_uuid"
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
        if (record.entityType == "revenue_payments") {
            val arrayKeys = listOf(
                "revenueEntryUuids", "revenue_entry_uuids",
                "settledRevenueUuids", "settled_revenue_uuids",
                "targetRevenueUuids", "target_revenue_uuids"
            )
            for (arrKey in arrayKeys) {
                val arr = p.arrOrNull(arrKey) ?: continue
                for (item in arr.items) {
                    val raw = (item as? AdxJsonValue.Str)?.value
                        ?: return "Referência em '$arrKey' deve ser UUID string."
                    if (!AdxCanonicalJson.isValidSyncUuid(raw)) {
                        return "Referência '$arrKey' contém UUID inválido: '$raw' (RFC 4122 minúsculo obrigatório)."
                    }
                    if (raw !in knownUuids) {
                        return "Referência pai ausente em '$arrKey': '$raw' não existe no pacote nem no mapeamento local."
                    }
                }
            }
            val allocArr = p.arrOrNull("allocations")
                ?: p.arrOrNull("paymentAllocations")
                ?: p.arrOrNull("payment_allocations")
            if (allocArr != null) {
                for (item in allocArr.items) {
                    val obj = item as? AdxJsonValue.Obj
                        ?: return "Item em 'allocations' deve ser objeto JSON."
                    val raw = obj.stringOrNull("revenueEntryUuid")
                        ?: obj.stringOrNull("revenue_entry_uuid")
                        ?: return "Item em 'allocations' sem 'revenueEntryUuid'."
                    if (!AdxCanonicalJson.isValidSyncUuid(raw)) {
                        return "Alocação contém UUID inválido: '$raw' (RFC 4122 minúsculo obrigatório)."
                    }
                    if (raw !in knownUuids) {
                        return "Referência pai ausente em 'allocations': '$raw' não existe no pacote nem no mapeamento local."
                    }
                }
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
        nested?.let {
            it.longOrNull("receivedAtMillis")
                ?: it.longOrNull("received_at_millis")
                ?: it.longOrNull("receivedDateMillis")
                ?: it.longOrNull("received_date_millis")
                ?: it.longOrNull("paidAtMillis")
                ?: it.longOrNull("paid_at_millis")
                ?: it.longOrNull("settlementDateMillis")
                ?: it.longOrNull("settlement_date_millis")
        } ?: root.longOrNull("receivedAtMillis")
            ?: root.longOrNull("received_at_millis")
            ?: root.longOrNull("receivedDateMillis")
            ?: root.longOrNull("received_date_millis")
            ?: root.longOrNull("paidAtMillis")
            ?: root.longOrNull("paid_at_millis")
            ?: root.longOrNull("settlementDateMillis")
            ?: root.longOrNull("settlement_date_millis")

    private fun extractDueDateMillisOrNull(p: AdxJsonValue.Obj): Long? =
        p.longOrNull("dueDateMillis")
            ?: p.longOrNull("due_date_millis")
            ?: p.longOrNull("dueDate")
            ?: p.longOrNull("due_date")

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

    private fun parseExplicitKmRateOnlyCents(p: AdxJsonValue.Obj): Long? =
        AdxCanonicalJson.parseMoneyToCents(
            p,
            centsKeys = listOf(
                "appliedRatePerKmCents", "applied_rate_per_km_cents",
                "ratePerKmCents", "rate_per_km_cents",
                "valuePerKmCents", "value_per_km_cents",
                "kmRateCents", "km_rate_cents",
                "rateCents", "rate_cents"
            ),
            decimalKeys = listOf(
                "appliedRatePerKmBrl", "applied_rate_per_km_brl", "appliedRatePerKm",
                "ratePerKmBrl", "rate_per_km_brl", "ratePerKm", "rate_per_km",
                "valuePerKmBrl", "value_per_km_brl", "valuePerKm", "value_per_km",
                "kmRateBrl", "km_rate_brl", "kmRate", "km_rate",
                "rateBrl", "rate_brl", "rate"
            )
        )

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
        localCashFlowTransactionId: String?,
        rateSource: String
    ): String {
        val snapMap = linkedMapOf<String, AdxJsonValue>(
            "trip_sync_uuid" to AdxJsonValue.Str(snapshot.tripSyncUuid),
            "reimbursable_distance_km" to AdxJsonValue.Num(snapshot.reimbursableDistanceKm.toString()),
            "applied_rate_per_km_cents" to AdxJsonValue.Num(snapshot.appliedRatePerKmCents.toString()),
            "rate_source" to AdxJsonValue.Str(rateSource),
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
        merged["_vexfin_rate_source"] = AdxJsonValue.Str(rateSource)
        return AdxCanonicalJson.canonicalize(AdxJsonValue.Obj(merged))
    }

    private fun mergeMetadataFields(baseJson: String, extras: Map<String, AdxJsonValue>): String {
        val baseObj = try {
            if (baseJson.isBlank()) AdxJsonValue.Obj(emptyMap()) else AdxCanonicalJson.parseObject(baseJson)
        } catch (_: Exception) {
            AdxJsonValue.Obj(emptyMap())
        }
        val merged = LinkedHashMap<String, AdxJsonValue>(baseObj.entries)
        merged.putAll(extras)
        return AdxCanonicalJson.canonicalize(AdxJsonValue.Obj(merged))
    }

    private fun extractRateSourceFromMeta(metaJson: String?): String? {
        if (metaJson.isNullOrBlank()) return null
        return try {
            val obj = AdxCanonicalJson.parseObject(metaJson)
            obj.stringOrNull("_vexfin_rate_source")
                ?: obj.objOrNull("_vexfin_km_reimbursement_snapshot")?.stringOrNull("rate_source")
                ?: if (obj.objOrNull("_vexfin_km_reimbursement_snapshot")?.stringOrNull("km_rate_config_uuid") != null) {
                    RATE_SOURCE_KM_CONFIG
                } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun extractLongFromMeta(metaJson: String?, key: String): Long? {
        if (metaJson.isNullOrBlank()) return null
        return try {
            AdxCanonicalJson.parseObject(metaJson).longOrNull(key)
        } catch (_: Exception) {
            null
        }
    }

    private fun extractStringArrayFromMeta(metaJson: String?, key: String): List<String> {
        if (metaJson.isNullOrBlank()) return emptyList()
        return try {
            AdxCanonicalJson.parseObject(metaJson).arrOrNull(key)?.items
                ?.mapNotNull { (it as? AdxJsonValue.Str)?.value }
                .orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun extractPaymentContributionsFromMeta(metaJson: String?): Map<String, Long> {
        if (metaJson.isNullOrBlank()) return emptyMap()
        return try {
            val obj = AdxCanonicalJson.parseObject(metaJson).objOrNull("_vexfin_payment_contributions")
                ?: return emptyMap()
            obj.entries.mapNotNull { (k, v) ->
                val cents = when (v) {
                    is AdxJsonValue.Num -> v.raw.toLongOrNull()
                    is AdxJsonValue.Str -> v.value.toLongOrNull()
                    else -> null
                }
                if (cents != null && cents > 0L) k to cents else null
            }.toMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun encodePaymentContributions(contribs: Map<String, Long>): AdxJsonValue.Obj =
        AdxJsonValue.Obj(contribs.mapValues { (_, v) -> AdxJsonValue.Num(v.toString()) })

    private data class ExplicitAllocParseResult(
        val allocations: Map<String, Long>?,
        val errorMessage: String?
    )

    private fun extractExplicitPaymentAllocations(p: AdxJsonValue.Obj): ExplicitAllocParseResult {
        val arr = p.arrOrNull("allocations")
            ?: p.arrOrNull("paymentAllocations")
            ?: p.arrOrNull("payment_allocations")
            ?: return ExplicitAllocParseResult(null, null)
        val out = linkedMapOf<String, Long>()
        for (item in arr.items) {
            val obj = item as? AdxJsonValue.Obj
                ?: return ExplicitAllocParseResult(null, "Alocação inválida em revenue_payments.")
            val revUuid = obj.stringOrNull("revenueEntryUuid")
                ?: obj.stringOrNull("revenue_entry_uuid")
                ?: return ExplicitAllocParseResult(null, "Alocação sem revenueEntryUuid em revenue_payments.")
            val allocCents = AdxCanonicalJson.parseMoneyToCents(
                obj,
                centsKeys = listOf("amountCents", "amount_cents", "allocatedAmountCents", "allocated_amount_cents"),
                decimalKeys = listOf("amountBrl", "amount_brl", "amount", "allocatedAmount", "allocated_amount")
            ) ?: return ExplicitAllocParseResult(null, "Alocação sem valor monetário válido para '$revUuid'.")
            if (allocCents <= 0L) {
                return ExplicitAllocParseResult(null, "Alocação para '$revUuid' deve ser maior que zero.")
            }
            out[revUuid] = (out[revUuid] ?: 0L) + allocCents
        }
        return if (out.isEmpty()) ExplicitAllocParseResult(null, "Lista 'allocations' vazia em revenue_payments.")
        else ExplicitAllocParseResult(out, null)
    }

    private fun collectPaymentTargetRevenueUuids(
        p: AdxJsonValue.Obj,
        linkedRevs: List<String>?
    ): List<String> {
        val list = mutableListOf<String>()
        linkedRevs?.forEach { if (it.isNotBlank()) list.add(it) }
        (p.stringOrNull("revenueEntryUuid") ?: p.stringOrNull("revenue_entry_uuid"))
            ?.takeIf { it.isNotBlank() }
            ?.let { list.add(it) }
        val arrayKeys = listOf(
            "revenueEntryUuids", "revenue_entry_uuids",
            "settledRevenueUuids", "settled_revenue_uuids",
            "targetRevenueUuids", "target_revenue_uuids"
        )
        for (key in arrayKeys) {
            p.arrOrNull(key)?.items?.forEach { item ->
                (item as? AdxJsonValue.Str)?.value?.takeIf { it.isNotBlank() }?.let { list.add(it) }
            }
        }
        val allocArr = p.arrOrNull("allocations")
            ?: p.arrOrNull("paymentAllocations")
            ?: p.arrOrNull("payment_allocations")
        allocArr?.items?.forEach { item ->
            val obj = item as? AdxJsonValue.Obj ?: return@forEach
            (obj.stringOrNull("revenueEntryUuid") ?: obj.stringOrNull("revenue_entry_uuid"))
                ?.takeIf { it.isNotBlank() }
                ?.let { list.add(it) }
        }
        return list.distinct()
    }

    private fun extractPriorPaymentAllocations(
        priorMetaJson: String?,
        currentTargetUuids: List<String>
    ): Map<String, Long> {
        if (priorMetaJson.isNullOrBlank()) return emptyMap()
        return try {
            val oldObj = AdxCanonicalJson.parseObject(priorMetaJson)
            val storedAllocs = oldObj.objOrNull("_vexfin_payment_allocations")
            if (storedAllocs != null) {
                storedAllocs.entries.mapNotNull { (k, v) ->
                    val cents = when (v) {
                        is AdxJsonValue.Num -> v.raw.toLongOrNull()
                        is AdxJsonValue.Str -> v.value.toLongOrNull()
                        else -> null
                    }
                    if (cents != null && cents > 0L) k to cents else null
                }.toMap()
            } else {
                val oldSingleAmount = AdxCanonicalJson.parseMoneyToCents(
                    oldObj,
                    centsKeys = listOf("amountCents", "amount_cents", "paidAmountCents", "paid_amount_cents"),
                    decimalKeys = listOf("amountBrl", "amount_brl", "paidAmountBrl", "paid_amount_brl", "paidAmount", "paid_amount", "amount")
                ) ?: 0L
                val oldTarget = oldObj.stringOrNull("revenueEntryUuid")
                    ?: oldObj.stringOrNull("revenue_entry_uuid")
                    ?: currentTargetUuids.singleOrNull()
                if (oldSingleAmount > 0L && oldTarget != null) mapOf(oldTarget to oldSingleAmount) else emptyMap()
            }
        } catch (_: Exception) {
            emptyMap()
        }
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
            ?: p.longOrNull("settlementDateMillis")
            ?: p.longOrNull("settlement_date_millis")
            ?: p.longOrNull("timestamp")
            ?: p.longOrNull("passageTimestamp")
            ?: p.longOrNull("passage_timestamp")
            ?: p.longOrNull("startTimestamp")
            ?: p.longOrNull("start_timestamp")
            ?: p.longOrNull("referenceDate")
            ?: p.longOrNull("reference_date")
            ?: p.longOrNull("changedAt")
            ?: p.longOrNull("changed_at")
            ?: p.longOrNull("createdAt")
            ?: p.longOrNull("created_at")
            ?: p.longOrNull("dueDateMillis")
            ?: p.longOrNull("due_date_millis")
            ?: p.longOrNull("dueDate")
            ?: p.longOrNull("due_date")
            ?: fallback

    private fun parseStatus(p: AdxJsonValue.Obj, defaultStatus: TransactionStatus): TransactionStatus {
        val raw = (p.stringOrNull("status") ?: p.stringOrNull("state"))?.uppercase()
        if (raw != null) {
            return when (raw) {
                "SETTLED", "PAID", "RECEIVED", "PAGO", "RECEBIDO", "LIQUIDADO" -> TransactionStatus.SETTLED
                "PARTIALLY_SETTLED", "PARTIAL", "PARCIAL", "PARTIALLY_PAID" -> TransactionStatus.PARTIALLY_SETTLED
                "DUE", "OVERDUE", "VENCIDO", "A_VENCER" -> TransactionStatus.DUE
                "PLANNED", "PENDING", "PENDING_DUE", "PENDENTE", "PREVISTO", "OPEN" -> TransactionStatus.PLANNED
                "CANCELLED", "CANCELED", "CANCELADO" -> TransactionStatus.CANCELLED
                else -> defaultStatus
            }
        }
        val isPaid = p.boolOrNull("isPaid") ?: p.boolOrNull("is_paid")
        if (isPaid == false) return TransactionStatus.DUE
        if (isPaid == true) return TransactionStatus.SETTLED
        return defaultStatus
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

    private sealed class RevenuePeriodGuardDecision {
        data object Allowed : RevenuePeriodGuardDecision()
        data class Conflict(val reason: String) : RevenuePeriodGuardDecision()
    }

    private suspend fun getAllReimbursementTransactions(
        reimbId: String,
        existingTransactions: Map<String, TransactionEntity>,
        fallbackLinkedTxId: String? = null
    ): List<TransactionEntity> {
        val merged = linkedMapOf<String, TransactionEntity>()
        transactionDao.getByReimbursementId(reimbId).forEach { merged[it.id] = it }
        existingTransactions.values
            .filter { it.reimbursementId == reimbId }
            .forEach { merged[it.id] = it }
        if (!fallbackLinkedTxId.isNullOrBlank() && fallbackLinkedTxId !in merged) {
            val fallbackTx = existingTransactions[fallbackLinkedTxId] ?: transactionDao.getById(fallbackLinkedTxId)
            if (fallbackTx != null && (fallbackTx.reimbursementId == null || fallbackTx.reimbursementId == reimbId)) {
                merged[fallbackTx.id] = fallbackTx
            }
        }
        return merged.values.toList()
    }

    private suspend fun getActiveReimbursementTransactions(
        reimbId: String,
        existingTransactions: Map<String, TransactionEntity>,
        fallbackLinkedTxId: String? = null
    ): List<TransactionEntity> =
        getAllReimbursementTransactions(reimbId, existingTransactions, fallbackLinkedTxId)
            .filter {
                it.type == TransactionType.INCOME &&
                    it.status != TransactionStatus.CANCELLED
            }

    private suspend fun getActiveNonHeaderReimbursementTransactions(
        reimbId: String,
        headerTxId: String,
        existingTransactions: Map<String, TransactionEntity>
    ): List<TransactionEntity> =
        getActiveReimbursementTransactions(reimbId, existingTransactions)
            .filter { it.id != headerTxId }

    private fun selectLatestActiveReimbursementTxId(
        txs: Collection<TransactionEntity>
    ): String? =
        txs
            .filter { it.type == TransactionType.INCOME && it.status != TransactionStatus.CANCELLED }
            .maxWithOrNull(
                compareBy<TransactionEntity>(
                    { FinancialRulesEngine.effectiveDateMillis(it) },
                    { it.updatedAtMillis },
                    { it.createdAtMillis },
                    { it.id }
                )
            )
            ?.id

    /**
     * Pre-resolves reimbursement relationships for `revenue_entries` BEFORE period protection so:
     * - Situation A: creating a brand-new KM/Toll obligation tied to a CLOSED/RECONCILED trip/event is blocked.
     * - Situation B: altering an existing historical obligation (amountDueCents, distanceKm, ratePerKmCents, vehicleId)
     *   in a CLOSED/RECONCILED period is blocked.
     * - Situation C: recording an effective cash receipt in an OPEN period for an existing, unaltered obligation
     *   from a prior CLOSED/RECONCILED period is allowed (protecting the effective receipt competency, not the trip date),
     *   while receipts dated in a CLOSED/RECONCILED period remain blocked.
     *
     * Returns null for non-reimbursement generic service `revenue_entries` so the standard period guard runs unchanged.
     */
    private suspend fun evaluateRevenueEntryPeriodGuard(
        record: AdxEntityRecordV1,
        prior: AdxEntityMappingEntity?,
        eventDateMillis: Long,
        incomingByUuid: Map<String, AdxEntityRecordV1>,
        existingMappings: Map<String, AdxEntityMappingEntity>,
        existingPeriods: List<com.example.data.local.FinancialPeriodEntity>,
        existingVehicles: Map<String, VehicleEntity>,
        existingTransactions: Map<String, TransactionEntity>,
        existingVehicleEvents: Map<String, VehicleEventEntity>,
        existingReimbursements: Map<String, ReimbursementEntity>,
        revenueKmTripMap: Map<String, String>,
        revenueDerivedTripMap: Map<String, String>,
        tripAssociatedTollsMap: Map<String, List<String>>,
        revenueDirectTollMap: Map<String, List<String>>,
        tripKmRateConfigMap: Map<String, String>,
        revenueKmRateConfigMap: Map<String, String>
    ): RevenuePeriodGuardDecision? {
        val p = record.payload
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

        if (linkedKmTripUuid == null && !isTollReimbursement) {
            return null
        }

        val obligationDates = linkedSetOf<Long>()
        val existingReimb: ReimbursementEntity?
        val headerTxId: String
        val associatedTolls: List<String>

        if (linkedKmTripUuid != null) {
            associatedTolls = emptyList()
            val tripMapping = existingMappings[linkedKmTripUuid]
            val reimbIdCandidate = prior?.localEntityId
                ?: tripMapping?.secondaryLocalId
                ?: "reimb_adx_$linkedKmTripUuid"
            existingReimb = existingReimbursements[reimbIdCandidate]
                ?: reimbursementDao.getById(reimbIdCandidate)
            val vehicleEventId = existingReimb?.vehicleEventId
                ?: tripMapping?.localEntityId
                ?: "ev_adx_$linkedKmTripUuid"
            val linkedEvent = existingVehicleEvents[vehicleEventId]
                ?: vehicleDao.getEventById(vehicleEventId)
            linkedEvent?.let { obligationDates.add(it.eventDateMillis) }
            incomingByUuid[linkedKmTripUuid]?.payload?.let { tripPayload ->
                obligationDates.add(extractEventDateMillis(tripPayload, eventDateMillis))
            }
            if (obligationDates.isEmpty()) {
                obligationDates.add(existingReimb?.createdAtMillis ?: eventDateMillis)
            }
            headerTxId = "tx_km_reimb_$linkedKmTripUuid"
        } else {
            associatedTolls = (
                linkedTollTripUuid?.let { tripAssociatedTollsMap[it] }.orEmpty() + directTolls
            ).distinct()
            val reimbId = prior?.localEntityId ?: "reimb_toll_adx_${record.syncUuid}"
            existingReimb = existingReimbursements[reimbId] ?: reimbursementDao.getById(reimbId)
            val tripEventId = existingReimb?.vehicleEventId
                ?: linkedTollTripUuid?.let { existingMappings[it]?.localEntityId ?: "ev_adx_$it" }
                ?: associatedTolls.firstOrNull()?.let { existingMappings[it]?.localEntityId ?: "ev_adx_$it" }
            val linkedEvent = tripEventId?.let { existingVehicleEvents[it] ?: vehicleDao.getEventById(it) }
            linkedEvent?.let { obligationDates.add(it.eventDateMillis) }
            linkedTollTripUuid?.let { tripUuid ->
                incomingByUuid[tripUuid]?.payload?.let { tp ->
                    obligationDates.add(extractEventDateMillis(tp, eventDateMillis))
                }
            }
            for (tollUuid in associatedTolls) {
                val tollEventId = existingMappings[tollUuid]?.localEntityId ?: "ev_adx_$tollUuid"
                val tollEvent = existingVehicleEvents[tollEventId] ?: vehicleDao.getEventById(tollEventId)
                tollEvent?.let { obligationDates.add(it.eventDateMillis) }
                incomingByUuid[tollUuid]?.payload?.let { tp ->
                    obligationDates.add(extractEventDateMillis(tp, eventDateMillis))
                }
            }
            if (obligationDates.isEmpty()) {
                obligationDates.add(existingReimb?.createdAtMillis ?: eventDateMillis)
            }
            headerTxId = "tx_reimb_toll_${record.syncUuid}"
        }

        val closedObligationGuard = obligationDates
            .asSequence()
            .map { FinancialRulesEngine.checkPeriodProtection(it, existingPeriods, manualOverrideApproved = false) }
            .filterIsInstance<PeriodGuardResult.RequiresManualResolution>()
            .firstOrNull()

        val rawStatus = (
            p.stringOrNull("status")
                ?: p.stringOrNull("state")
                ?: p.stringOrNull("reimbursementStatus")
                ?: p.stringOrNull("reimbursement_status")
                ?: "PENDING"
            ).uppercase()
        val explicitReceivedCents = parseReimbursementReceivedCents(p)
        val hasExplicitReceiptIntent = (explicitReceivedCents != null && explicitReceivedCents > 0L) ||
            rawStatus in setOf("RECEIVED", "RECEBIDO", "PAID", "SETTLED", "COMPENSATED", "CONSOLIDATED")
        val existingHeaderTx = existingTransactions[headerTxId] ?: transactionDao.getById(headerTxId)
        val effectiveReceiptDate = extractReceivedAtMillis(p, null)
            ?: existingHeaderTx?.settlementDateMillis
            ?: eventDateMillis

        if (closedObligationGuard != null) {
            // Situação A — Criação de obrigação nova em período fechado/conciliado
            if (existingReimb == null) {
                return RevenuePeriodGuardDecision.Conflict(
                    "Criação de obrigação de reembolso bloqueada em período fechado (${closedObligationGuard.periodKey}): ${closedObligationGuard.reason}"
                )
            }

            // Situação B — Alteração de obrigação histórica existente em período fechado/conciliado
            val explicitPlannedCents = parseRevenueAmountCents(p)
                ?: extractNestedKmReimbursementObject(p)?.let { parseRevenueAmountCents(it) }
            val explicitVehicleUuid = (p.stringOrNull("vehicleUuid") ?: p.stringOrNull("vehicle_uuid"))?.takeIf { it.isNotBlank() }
            val vehicleAltered = explicitVehicleUuid != null &&
                resolveLocalVehicleId(explicitVehicleUuid, existingMappings, existingVehicles) != existingReimb.vehicleId

            val obligationAltered = if (linkedKmTripUuid != null) {
                val explicitDistanceKm = (
                    p.decimalOrNull("distanceKm")
                        ?: p.decimalOrNull("distance_km")
                        ?: p.decimalOrNull("reimbursableDistanceKm")
                        ?: p.decimalOrNull("reimbursable_distance_km")
                    )?.toDouble()
                val distanceAltered = explicitDistanceKm != null &&
                    kotlin.math.abs(explicitDistanceKm - existingReimb.distanceKm) > 0.0001
                val explicitRevRateCents = parseExplicitKmRateOnlyCents(p)
                val kmRateConfigUuid = p.stringOrNull("kmRateConfigUuid")?.takeIf { it.isNotBlank() }
                    ?: p.stringOrNull("km_rate_config_uuid")?.takeIf { it.isNotBlank() }
                    ?: revenueKmRateConfigMap[record.syncUuid]
                val configRateCents = kmRateConfigUuid?.let { cfgUuid ->
                    resolveRateFromKmConfigMapping(existingMappings[cfgUuid])
                        ?: incomingByUuid[cfgUuid]?.let { parseKmRateCents(it.payload) }
                }
                val incomingRateCents = explicitRevRateCents ?: configRateCents
                val rateAltered = incomingRateCents != null && incomingRateCents != existingReimb.ratePerKmCents
                val amountDueAltered = when {
                    explicitPlannedCents != null && explicitPlannedCents > 0L ->
                        explicitPlannedCents != existingReimb.amountDueCents
                    explicitDistanceKm != null || incomingRateCents != null -> {
                        val candidateDue = FinancialRulesEngine.calculateReimbursementDueCents(
                            tripMode = TripMode.WORK,
                            distanceKm = explicitDistanceKm ?: existingReimb.distanceKm,
                            ratePerKmCents = incomingRateCents ?: existingReimb.ratePerKmCents
                        )
                        candidateDue > 0L && candidateDue != existingReimb.amountDueCents
                    }
                    else -> false
                }
                amountDueAltered || distanceAltered || rateAltered || vehicleAltered
            } else {
                val sumTollsCents = associatedTolls.sumOf { tollUuid ->
                    val fromIncoming = incomingByUuid[tollUuid]?.payload?.let { tp -> parseTollAmountCents(tp) }
                    val mappedEventId = existingMappings[tollUuid]?.localEntityId ?: "ev_adx_$tollUuid"
                    fromIncoming ?: existingVehicleEvents[mappedEventId]?.totalAmountCents ?: 0L
                }
                val amountDueAltered = when {
                    explicitPlannedCents != null && explicitPlannedCents > 0L ->
                        explicitPlannedCents != existingReimb.amountDueCents
                    sumTollsCents > 0L ->
                        sumTollsCents != existingReimb.amountDueCents
                    else -> false
                }
                amountDueAltered || vehicleAltered
            }

            if (obligationAltered) {
                return RevenuePeriodGuardDecision.Conflict(
                    "Alteração de obrigação histórica bloqueada em período fechado (${closedObligationGuard.periodKey}): ${closedObligationGuard.reason}"
                )
            }

            // Situação C — Obrigação inalterada: permitir somente recebimento efetivo em período OPEN
            if (!hasExplicitReceiptIntent) {
                return RevenuePeriodGuardDecision.Conflict(
                    "Alteração sem recebimento efetivo bloqueada em período fechado (${closedObligationGuard.periodKey}): ${closedObligationGuard.reason}"
                )
            }

            val liquidationDates = linkedSetOf(effectiveReceiptDate)
            if (existingHeaderTx != null && existingHeaderTx.status != TransactionStatus.CANCELLED) {
                liquidationDates.add(FinancialRulesEngine.effectiveDateMillis(existingHeaderTx))
            }
            for (liqDate in liquidationDates) {
                val liqGuard = FinancialRulesEngine.checkPeriodProtection(
                    targetDateMillis = liqDate,
                    periods = existingPeriods,
                    manualOverrideApproved = false
                )
                if (liqGuard is PeriodGuardResult.RequiresManualResolution) {
                    return RevenuePeriodGuardDecision.Conflict(liqGuard.reason)
                }
            }
            return RevenuePeriodGuardDecision.Allowed
        }

        // Obrigação em período OPEN: proteger data do evento, data efetiva do recebimento e eventual transação de cabeçalho existente
        val openObligationDates = linkedSetOf(eventDateMillis)
        extractReceivedAtMillis(p, null)?.let { openObligationDates.add(it) }
        (p.longOrNull("changedAt") ?: p.longOrNull("changed_at"))?.let { openObligationDates.add(it) }
        extractDueDateMillisOrNull(p)?.let { dueMs ->
            val inferredStatus = parseStatus(p, TransactionStatus.PLANNED)
            if (inferredStatus != TransactionStatus.SETTLED) {
                openObligationDates.add(dueMs)
            }
        }
        if (existingHeaderTx != null && existingHeaderTx.status != TransactionStatus.CANCELLED) {
            openObligationDates.add(FinancialRulesEngine.effectiveDateMillis(existingHeaderTx))
        }
        for (targetDate in openObligationDates) {
            val guard = FinancialRulesEngine.checkPeriodProtection(
                targetDateMillis = targetDate,
                periods = existingPeriods,
                manualOverrideApproved = false
            )
            if (guard is PeriodGuardResult.RequiresManualResolution) {
                return RevenuePeriodGuardDecision.Conflict(guard.reason)
            }
        }
        return RevenuePeriodGuardDecision.Allowed
    }
}
