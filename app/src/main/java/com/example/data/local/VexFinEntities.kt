package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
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
import java.util.UUID

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val institution: String,
    val type: AccountType,
    val initialBalanceCents: Long = 0L,
    val creditLimitCents: Long = 0L,
    val closingDay: Int? = null,
    val dueDay: Int? = null,
    val lastFourDigits: String = "",
    val isActive: Boolean = true,
    val isDemoData: Boolean = false,
    val syncState: SyncState = SyncState.LOCAL_ONLY,
    val syncVersion: Int = 1,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: TransactionType,
    val iconKey: String,
    val colorHex: Long,
    val isVehicleCategory: Boolean = false,
    val isCustom: Boolean = false,
    val isArchived: Boolean = false
)

@Entity(
    tableName = "transactions",
    indices = [
        Index(value = ["competencyDateMillis"]),
        Index(value = ["accountId"]),
        Index(value = ["categoryId"]),
        Index(value = ["externalSource", "externalRecordId"])
    ]
)
data class TransactionEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String,
    val notes: String = "",
    val type: TransactionType,
    val status: TransactionStatus,
    val plannedAmountCents: Long,
    val effectiveAmountCents: Long,
    val competencyDateMillis: Long,
    val dueDateMillis: Long? = null,
    val settlementDateMillis: Long? = null,
    val categoryId: String,
    val accountId: String,
    val destinationAccountId: String? = null,
    val recurrence: RecurrenceFrequency = RecurrenceFrequency.NONE,
    val installmentIndex: Int = 1,
    val installmentTotal: Int = 1,
    val installmentGroupId: String? = null,
    val vehicleId: String? = null,
    val vehicleCostType: VehicleCostType? = null,
    val reimbursementId: String? = null,
    val externalSource: ExternalSourceSystem = ExternalSourceSystem.MANUAL,
    val externalRecordId: String? = null,
    val isDemoData: Boolean = false,
    val syncState: SyncState = SyncState.LOCAL_ONLY,
    val syncVersion: Int = 1,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "vehicles")
data class VehicleEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val plate: String,
    val odometerKm: Double = 0.0,
    val reimbursementRatePerKmCents: Long = 145L, // e.g. R$ 1,45/km
    val externalVehicleId: String? = null,
    val isDemoData: Boolean = false,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "vehicle_events",
    indices = [
        Index(value = ["vehicleId"]),
        Index(value = ["eventDateMillis"]),
        Index(value = ["externalRecordId"])
    ]
)
data class VehicleEventEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val vehicleId: String,
    val costType: VehicleCostType,
    val tripMode: TripMode = TripMode.PERSONAL,
    val description: String,
    val distanceKm: Double = 0.0,
    val liters: Double = 0.0,
    val totalAmountCents: Long,
    val tollSource: String? = null,
    val eventDateMillis: Long,
    val linkedTransactionId: String? = null,
    val externalSource: ExternalSourceSystem = ExternalSourceSystem.MANUAL,
    val externalRecordId: String? = null,
    val isLegacyAggregated: Boolean = false,
    val isDemoData: Boolean = false,
    val createdAtMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "reimbursements",
    indices = [
        Index(value = ["vehicleId"]),
        Index(value = ["vehicleEventId"])
    ]
)
data class ReimbursementEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val vehicleId: String,
    val vehicleEventId: String,
    val description: String,
    val distanceKm: Double,
    val ratePerKmCents: Long,
    val amountDueCents: Long,
    val amountRequestedCents: Long = 0L,
    val amountReceivedCents: Long = 0L,
    val status: ReimbursementStatus = ReimbursementStatus.PENDING_DUE,
    val linkedCashFlowTransactionId: String? = null,
    val isDemoData: Boolean = false,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "financial_periods")
data class FinancialPeriodEntity(
    @PrimaryKey val periodKey: String, // YYYY-MM
    val status: PeriodStatus = PeriodStatus.OPEN,
    val closedAtMillis: Long? = null,
    val notes: String = ""
)

@Entity(
    tableName = "audit_logs",
    indices = [
        Index(value = ["timestampMillis"]),
        Index(value = ["entityType", "entityId"])
    ]
)
data class AuditLogEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val entityType: String,
    val entityId: String,
    val action: String,
    val summary: String,
    val actor: String = "USUARIO_LOCAL",
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "adx_import_logs",
    indices = [
        Index(value = ["packageId"]),
        Index(value = ["recordExternalId"], unique = true)
    ]
)
data class AdxImportLogEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val packageId: String,
    val recordExternalId: String,
    val recordType: String,
    val checksum: String,
    val importStatus: String,
    val localEntityId: String? = null,
    val conflictReason: String? = null,
    val importedAtMillis: Long = System.currentTimeMillis()
)
