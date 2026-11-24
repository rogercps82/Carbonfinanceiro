package com.example.integration.adx

import com.example.domain.model.TripMode

/**
 * Independent ADX Integration Preparation Layer ("AdxIntegration").
 *
 * Architectural contract:
 * - Origin: AUTOVEX 2.0 (external producer, zero database dependency)
 * - Destination: VexFin (independent consumer)
 * - Direction: Strictly UNIDIRECTIONAL (AUTOVEX 2.0 -> VexFin)
 * - Guarantees: Package validation, idempotency, anti-duplication, conflict detection,
 *   partial controlled import, and structured ADX Receipt emission.
 */
data class AdxEnvelope(
    val packageId: String,
    val schemaVersion: String = "1.0",
    val sourceApp: String = "AUTOVEX_2_0",
    val exportedAtMillis: Long,
    val checksum: String,
    val allowPartialImport: Boolean = true,
    val items: List<AdxPayloadItem>
)

sealed class AdxPayloadItem {
    abstract val externalRecordId: String
    abstract val externalVehicleId: String
    abstract val eventDateMillis: Long
    abstract val amountCents: Long
    abstract val isLegacyAggregated: Boolean

    data class FuelRecord(
        override val externalRecordId: String,
        override val externalVehicleId: String,
        override val eventDateMillis: Long,
        override val amountCents: Long,
        val liters: Double,
        val odometerKm: Double,
        val fuelStation: String = "",
        override val isLegacyAggregated: Boolean = false,
        val tripMode: TripMode = TripMode.PERSONAL
    ) : AdxPayloadItem()

    data class MaintenanceRecord(
        override val externalRecordId: String,
        override val externalVehicleId: String,
        override val eventDateMillis: Long,
        override val amountCents: Long,
        val serviceSummary: String,
        val workshopName: String = "",
        override val isLegacyAggregated: Boolean = false,
        val tripMode: TripMode = TripMode.PERSONAL
    ) : AdxPayloadItem()

    data class TollRecord(
        override val externalRecordId: String,
        override val externalVehicleId: String,
        override val eventDateMillis: Long,
        override val amountCents: Long,
        val originalTollSource: String,
        val plazaName: String = "",
        override val isLegacyAggregated: Boolean = false,
        val tripMode: TripMode = TripMode.PERSONAL
    ) : AdxPayloadItem()

    data class OperationalExpenseRecord(
        override val externalRecordId: String,
        override val externalVehicleId: String,
        override val eventDateMillis: Long,
        override val amountCents: Long,
        val description: String,
        override val isLegacyAggregated: Boolean = false,
        val tripMode: TripMode = TripMode.PERSONAL
    ) : AdxPayloadItem()

    data class TripRecord(
        override val externalRecordId: String,
        override val externalVehicleId: String,
        override val eventDateMillis: Long,
        override val amountCents: Long,
        val tripMode: TripMode,
        val distanceKm: Double,
        val routeLabel: String,
        override val isLegacyAggregated: Boolean = false
    ) : AdxPayloadItem()
}

sealed class AdxValidationResult {
    data object Valid : AdxValidationResult()
    data class Invalid(val errors: List<String>) : AdxValidationResult()
}

enum class AdxConflictType {
    DUPLICATE_RECORD,
    CLOSED_PERIOD_CONFLICT,
    LEGACY_VALUE_OVERLAP,
    UNMAPPED_VEHICLE
}

data class AdxConflict(
    val externalRecordId: String,
    val type: AdxConflictType,
    val message: String,
    val requiresManualResolution: Boolean = true
)

enum class AdxReceiptStatus {
    ACCEPTED,
    PARTIALLY_ACCEPTED,
    CONFLICT_PENDING,
    REJECTED
}

enum class AdxItemOutcome {
    ACCEPTED,
    DRY_RUN_VALID,
    SKIPPED_DUPLICATE,
    CONFLICT_DETECTED,
    INVALID
}

data class AdxItemReceipt(
    val externalRecordId: String,
    val recordType: String,
    val outcome: AdxItemOutcome,
    val localEntityId: String? = null,
    val detail: String
)

data class AdxReceipt(
    val receiptId: String,
    val packageId: String,
    val sourceApp: String,
    val processedAtMillis: Long,
    val status: AdxReceiptStatus,
    val dryRun: Boolean,
    val acceptedCount: Int,
    val skippedDuplicateCount: Int,
    val conflictCount: Int,
    val conflicts: List<AdxConflict>,
    val itemReceipts: List<AdxItemReceipt>
)

interface AdxPackageValidator {
    fun validate(envelope: AdxEnvelope): AdxValidationResult
}

interface AdxImporter {
    /**
     * Evaluates or imports an [AdxEnvelope] idempotently and returns a structured [AdxReceipt].
     * When [dryRun] is true, validates contracts, idempotency, period locks, and deduplication
     * without mutating the local database.
     */
    suspend fun processEnvelope(envelope: AdxEnvelope, dryRun: Boolean = true): AdxReceipt
}
