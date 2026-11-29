package com.example.integration.adx

import com.example.data.local.AdxImportDao
import com.example.data.local.AdxImportLogEntity
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.PeriodDao
import com.example.data.local.VehicleDao
import com.example.data.local.VehicleEventEntity
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.DeduplicationResult
import com.example.domain.rules.FinancialRulesEngine
import com.example.domain.rules.PeriodGuardResult
import java.util.UUID

class DefaultAdxPackageValidator : AdxPackageValidator {
    override fun validate(envelope: AdxEnvelope): AdxValidationResult {
        val errors = mutableListOf<String>()
        if (envelope.packageId.isBlank()) {
            errors.add("packageId obrigatório no envelope ADX.")
        }
        if (envelope.sourceApp != "AUTOVEX_2_0") {
            errors.add("Origem não autorizada: esperado AUTOVEX_2_0 (fluxo unidirecional).")
        }
        if (envelope.checksum.isBlank()) {
            errors.add("Checksum de integridade ausente.")
        }
        if (envelope.items.isEmpty()) {
            errors.add("Pacote ADX sem registros para processamento.")
        }
        envelope.items.forEach { item ->
            if (item.externalRecordId.isBlank()) {
                errors.add("Registro ADX sem externalRecordId.")
            }
            if (item.amountCents < 0L) {
                errors.add("Valor negativo inválido no registro ${item.externalRecordId}.")
            }
            if (item is AdxPayloadItem.TollRecord && item.originalTollSource.isBlank()) {
                errors.add("Pedágio ${item.externalRecordId} sem fonte original informada.")
            }
        }
        return if (errors.isEmpty()) AdxValidationResult.Valid else AdxValidationResult.Invalid(errors)
    }
}

/**
 * Extension point implementation for future AUTOVEX 2.0 -> VexFin ingestion.
 * Performs validation, idempotency registry checks, closed-period protection,
 * maintenance/toll deduplication, and emits a complete [AdxReceipt].
 */
class AdxIntegrationGateway(
    private val validator: AdxPackageValidator = DefaultAdxPackageValidator(),
    private val adxImportDao: AdxImportDao,
    private val vehicleDao: VehicleDao,
    private val periodDao: PeriodDao,
    private val auditLogDao: AuditLogDao,
    private val receiverEngine: AdxReceiverEngine? = null
) : AdxImporter {

    /**
     * ADX 1.0 Receiver entry point: validates structure, SHA-256 ADX_ROOT_V1, ECDSA P-256 authenticity,
     * replay protection, and executes a non-mutating Dry-Run preview.
     */
    suspend fun inspectAdxPackage(sourceFileName: String, packageBytes: ByteArray): AdxDiagnosticPreview {
        val engine = requireNotNull(receiverEngine) {
            "AdxReceiverEngine não configurado no AdxIntegrationGateway."
        }
        return engine.inspectAndDryRun(sourceFileName, packageBytes)
    }

    /**
     * ADX 1.0 Receiver entry point: commits a previously validated package after explicit user confirmation
     * and returns the signed [AdxReceiptV1] (supporting ACCEPTED, PARTIAL_ACK, CONFLICT_PENDING, REJECTED).
     */
    suspend fun commitAdxPackage(
        parsedPackage: AdxParsedPackageV1,
        attachmentsPrivateDir: java.io.File? = null
    ): AdxReceiptV1 {
        val engine = requireNotNull(receiverEngine) {
            "AdxReceiverEngine não configurado no AdxIntegrationGateway."
        }
        return engine.processPackage(
            pkg = parsedPackage,
            dryRun = false,
            attachmentsPrivateDir = attachmentsPrivateDir
        )
    }

    override suspend fun processEnvelope(envelope: AdxEnvelope, dryRun: Boolean): AdxReceipt {
        val now = System.currentTimeMillis()
        val receiptId = "ADXR-${UUID.randomUUID().toString().take(8).uppercase()}"

        val validation = validator.validate(envelope)
        if (validation is AdxValidationResult.Invalid) {
            return AdxReceipt(
                receiptId = receiptId,
                packageId = envelope.packageId,
                sourceApp = envelope.sourceApp,
                processedAtMillis = now,
                status = AdxReceiptStatus.REJECTED,
                dryRun = dryRun,
                acceptedCount = 0,
                skippedDuplicateCount = 0,
                conflictCount = validation.errors.size,
                conflicts = validation.errors.mapIndexed { idx, err ->
                    AdxConflict(
                        externalRecordId = "ENVELOPE_$idx",
                        type = AdxConflictType.DUPLICATE_RECORD,
                        message = err
                    )
                },
                itemReceipts = emptyList()
            )
        }

        val existingEvents = vehicleDao.getVehicleEventsOnce().toMutableList()
        val existingPeriods = periodDao.getPeriodsOnce()
        val existingVehicles = vehicleDao.getVehiclesOnce().toMutableList()

        val itemReceipts = mutableListOf<AdxItemReceipt>()
        val conflicts = mutableListOf<AdxConflict>()
        val pendingVehicleWrites = linkedMapOf<String, com.example.data.local.VehicleEntity>()
        val pendingWrites = mutableListOf<Pair<VehicleEventEntity, AdxImportLogEntity>>()
        var accepted = 0
        var skippedDuplicates = 0

        for (item in envelope.items) {
            val recordType = item.recordTypeName()

            // 1. Idempotency check against ADX import log
            val previouslyImported = adxImportDao.findByExternalId(item.externalRecordId)
            if (previouslyImported != null) {
                skippedDuplicates++
                itemReceipts.add(
                    AdxItemReceipt(
                        externalRecordId = item.externalRecordId,
                        recordType = recordType,
                        outcome = AdxItemOutcome.SKIPPED_DUPLICATE,
                        localEntityId = previouslyImported.localEntityId,
                        detail = "Registro já importado anteriormente (idempotência preservada)."
                    )
                )
                continue
            }

            // 2. Closed / Reconciled period guard
            val periodCheck = FinancialRulesEngine.checkPeriodProtection(
                targetDateMillis = item.eventDateMillis,
                periods = existingPeriods,
                manualOverrideApproved = false
            )
            if (periodCheck is PeriodGuardResult.RequiresManualResolution) {
                conflicts.add(
                    AdxConflict(
                        externalRecordId = item.externalRecordId,
                        type = AdxConflictType.CLOSED_PERIOD_CONFLICT,
                        message = periodCheck.reason
                    )
                )
                itemReceipts.add(
                    AdxItemReceipt(
                        externalRecordId = item.externalRecordId,
                        recordType = recordType,
                        outcome = AdxItemOutcome.CONFLICT_DETECTED,
                        detail = periodCheck.reason
                    )
                )
                continue
            }

            // 3. Map vehicle & construct candidate event for anti-duplication inspection
            val existingMatchedVehicle = existingVehicles.firstOrNull {
                it.externalVehicleId == item.externalVehicleId || it.id == item.externalVehicleId
            } ?: existingVehicles.firstOrNull()
            val mappedVehicleId = if (existingMatchedVehicle != null) {
                existingMatchedVehicle.id
            } else {
                val safeVehicleId = item.externalVehicleId.ifBlank { "veh_adx_default" }
                if (!dryRun && safeVehicleId !in pendingVehicleWrites) {
                    val createdVehicle = com.example.data.local.VehicleEntity(
                        id = safeVehicleId,
                        name = "Veículo ADX ($safeVehicleId)",
                        plate = "",
                        externalVehicleId = item.externalVehicleId.ifBlank { null },
                        updatedAtMillis = now
                    )
                    pendingVehicleWrites[safeVehicleId] = createdVehicle
                    existingVehicles.add(createdVehicle)
                }
                safeVehicleId
            }

            val candidate = item.toCandidateEvent(mappedVehicleId)
            val dupCheck = FinancialRulesEngine.checkVehicleEventDuplicate(candidate, existingEvents)
            if (dupCheck is DeduplicationResult.DuplicateDetected) {
                val conflictType = if (item.isLegacyAggregated) {
                    AdxConflictType.LEGACY_VALUE_OVERLAP
                } else {
                    AdxConflictType.DUPLICATE_RECORD
                }
                conflicts.add(
                    AdxConflict(
                        externalRecordId = item.externalRecordId,
                        type = conflictType,
                        message = dupCheck.reason
                    )
                )
                itemReceipts.add(
                    AdxItemReceipt(
                        externalRecordId = item.externalRecordId,
                        recordType = recordType,
                        outcome = AdxItemOutcome.CONFLICT_DETECTED,
                        localEntityId = dupCheck.existingRecordId,
                        detail = dupCheck.reason
                    )
                )
                continue
            }

            // 4. Stage validated item (persist only after full envelope evaluation for atomicity)
            accepted++
            existingEvents.add(candidate)
            pendingWrites.add(
                candidate to AdxImportLogEntity(
                    packageId = envelope.packageId,
                    recordExternalId = item.externalRecordId,
                    recordType = recordType,
                    checksum = envelope.checksum,
                    importStatus = "ACCEPTED",
                    localEntityId = candidate.id
                )
            )
            itemReceipts.add(
                AdxItemReceipt(
                    externalRecordId = item.externalRecordId,
                    recordType = recordType,
                    outcome = if (dryRun) AdxItemOutcome.DRY_RUN_VALID else AdxItemOutcome.ACCEPTED,
                    localEntityId = if (dryRun) null else candidate.id,
                    detail = if (dryRun) {
                        "Validado com sucesso (modo simulação de contrato — sem gravar dados)."
                    } else {
                        "Importado via ADX com sucesso."
                    }
                )
            )
        }

        val blockedByAtomicMode = conflicts.isNotEmpty() && !envelope.allowPartialImport
        val finalAcceptedCount = if (blockedByAtomicMode) 0 else accepted
        val finalItemReceipts = if (blockedByAtomicMode) {
            itemReceipts.map { receipt ->
                if (receipt.outcome == AdxItemOutcome.ACCEPTED || receipt.outcome == AdxItemOutcome.DRY_RUN_VALID) {
                    receipt.copy(
                        outcome = AdxItemOutcome.CONFLICT_DETECTED,
                        localEntityId = null,
                        detail = "Cancelado: importação parcial desabilitada e o pacote contém conflitos."
                    )
                } else {
                    receipt
                }
            }
        } else {
            itemReceipts
        }

        if (!dryRun && !blockedByAtomicMode) {
            pendingVehicleWrites.values.forEach { vehicle ->
                vehicleDao.upsertVehicle(vehicle)
            }
            pendingWrites.forEach { (event, log) ->
                vehicleDao.upsertEvent(event)
                adxImportDao.insert(log)
            }
        }

        val status = when {
            blockedByAtomicMode -> AdxReceiptStatus.CONFLICT_PENDING
            conflicts.isNotEmpty() && finalAcceptedCount > 0 -> AdxReceiptStatus.PARTIALLY_ACCEPTED
            conflicts.isNotEmpty() && finalAcceptedCount == 0 -> AdxReceiptStatus.CONFLICT_PENDING
            else -> AdxReceiptStatus.ACCEPTED
        }

        if (!dryRun) {
            auditLogDao.insert(
                AuditLogEntity(
                    entityType = "ADX_PACKAGE",
                    entityId = envelope.packageId,
                    action = status.name,
                    summary = "Pacote ADX ${envelope.packageId}: $finalAcceptedCount aceitos, $skippedDuplicates duplicados ignorados, ${conflicts.size} conflitos.",
                    actor = envelope.sourceApp
                )
            )
        }

        return AdxReceipt(
            receiptId = receiptId,
            packageId = envelope.packageId,
            sourceApp = envelope.sourceApp,
            processedAtMillis = now,
            status = status,
            dryRun = dryRun,
            acceptedCount = finalAcceptedCount,
            skippedDuplicateCount = skippedDuplicates,
            conflictCount = conflicts.size,
            conflicts = conflicts,
            itemReceipts = finalItemReceipts
        )
    }

    private fun AdxPayloadItem.recordTypeName(): String = when (this) {
        is AdxPayloadItem.FuelRecord -> "ABASTECIMENTO"
        is AdxPayloadItem.MaintenanceRecord -> "MANUTENCAO"
        is AdxPayloadItem.TollRecord -> "PEDAGIO"
        is AdxPayloadItem.OperationalExpenseRecord -> "DESPESA_OPERACIONAL"
        is AdxPayloadItem.TripRecord -> "VIAGEM"
    }

    private fun AdxPayloadItem.toCandidateEvent(vehicleId: String): VehicleEventEntity = when (this) {
        is AdxPayloadItem.FuelRecord -> VehicleEventEntity(
            vehicleId = vehicleId,
            costType = VehicleCostType.FUEL,
            tripMode = tripMode,
            description = fuelStation.ifBlank { "Abastecimento ADX" },
            liters = liters,
            totalAmountCents = amountCents,
            eventDateMillis = eventDateMillis,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX,
            externalRecordId = externalRecordId,
            isLegacyAggregated = isLegacyAggregated
        )
        is AdxPayloadItem.MaintenanceRecord -> VehicleEventEntity(
            vehicleId = vehicleId,
            costType = VehicleCostType.MAINTENANCE,
            tripMode = tripMode,
            description = serviceSummary,
            totalAmountCents = amountCents,
            eventDateMillis = eventDateMillis,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX,
            externalRecordId = externalRecordId,
            isLegacyAggregated = isLegacyAggregated
        )
        is AdxPayloadItem.TollRecord -> VehicleEventEntity(
            vehicleId = vehicleId,
            costType = VehicleCostType.TOLL,
            tripMode = tripMode,
            description = plazaName.ifBlank { "Pedágio ADX" },
            totalAmountCents = amountCents,
            tollSource = originalTollSource,
            eventDateMillis = eventDateMillis,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX,
            externalRecordId = externalRecordId,
            isLegacyAggregated = isLegacyAggregated
        )
        is AdxPayloadItem.OperationalExpenseRecord -> VehicleEventEntity(
            vehicleId = vehicleId,
            costType = VehicleCostType.OPERATIONAL,
            tripMode = tripMode,
            description = description,
            totalAmountCents = amountCents,
            eventDateMillis = eventDateMillis,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX,
            externalRecordId = externalRecordId,
            isLegacyAggregated = isLegacyAggregated
        )
        is AdxPayloadItem.TripRecord -> VehicleEventEntity(
            vehicleId = vehicleId,
            costType = VehicleCostType.TRIP,
            tripMode = tripMode,
            description = routeLabel,
            distanceKm = distanceKm,
            totalAmountCents = amountCents,
            eventDateMillis = eventDateMillis,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX,
            externalRecordId = externalRecordId,
            isLegacyAggregated = isLegacyAggregated
        )
    }
}
