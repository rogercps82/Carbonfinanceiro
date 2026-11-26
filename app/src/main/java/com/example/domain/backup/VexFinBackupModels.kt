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

/**
 * Contract constants for the proprietary VexFin full-backup container (".vexfin").
 * Completely independent from the ADX 1.0 synchronization protocol.
 */
object VexFinBackupContract {
    const val FORMAT_IDENTIFIER = "VEXFIN_BACKUP"
    const val FORMAT_VERSION = 1
    const val SUPPORTED_SCHEMA_VERSION = 3
    const val FILE_EXTENSION = ".vexfin"
    const val MIME_TYPE = "application/octet-stream"

    const val ENTRY_MANIFEST = "manifest.json"
    const val ENTRY_DATA = "data.json"
    const val ENTRY_INTEGRITY = "integrity.json"
    const val ATTACHMENTS_DIR_PREFIX = "attachments/"

    const val HASH_ALGORITHM = "SHA-256"
    const val ROOT_HASH_FRAMING = "VEXFIN_BACKUP_ROOT_V1"

    // Hardened archive security limits (ZIP bomb & memory exhaustion protection)
    const val MAX_ENTRY_COUNT = 512
    const val MAX_SINGLE_ENTRY_BYTES = 16L * 1024L * 1024L // 16 MB
    const val MAX_TOTAL_UNCOMPRESSED_BYTES = 64L * 1024L * 1024L // 64 MB
    const val MAX_COMPRESSION_RATIO = 120.0
    const val COMPRESSION_RATIO_CHECK_THRESHOLD_BYTES = 64L * 1024L // 64 KB
}

/**
 * Per-table record counts stored inside manifest.json and displayed to the user
 * for pre-restore preview and post-restore confirmation.
 */
data class VexFinBackupTableCounts(
    val accounts: Int = 0,
    val categories: Int = 0,
    val transactions: Int = 0,
    val vehicles: Int = 0,
    val vehicleEvents: Int = 0,
    val reimbursements: Int = 0,
    val financialPeriods: Int = 0,
    val auditLogs: Int = 0,
    val adxImportLogs: Int = 0,
    val adxPackageHistory: Int = 0,
    val adxEntityMappings: Int = 0,
    val adxConflicts: Int = 0,
    val adxReceiptHistory: Int = 0,
    val adxAttachments: Int = 0
) {
    val totalRecords: Int
        get() = accounts + categories + transactions + vehicles + vehicleEvents +
            reimbursements + financialPeriods + auditLogs + adxImportLogs +
            adxPackageHistory + adxEntityMappings + adxConflicts +
            adxReceiptHistory + adxAttachments

    val totalAdxRecords: Int
        get() = adxImportLogs + adxPackageHistory + adxEntityMappings +
            adxConflicts + adxReceiptHistory + adxAttachments
}

/**
 * Metadata for an attachment binary embedded under "attachments/<attachmentId>".
 */
data class VexFinBackupAttachmentManifestEntry(
    val attachmentId: String,
    val archivePath: String,
    val originalName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String
)

/**
 * Root metadata stored in "manifest.json".
 */
data class VexFinBackupManifest(
    val format: String = VexFinBackupContract.FORMAT_IDENTIFIER,
    val formatVersion: Int = VexFinBackupContract.FORMAT_VERSION,
    val schemaVersion: Int = VexFinBackupContract.SUPPORTED_SCHEMA_VERSION,
    val createdAtMillis: Long,
    val appVersion: String,
    val recordCounts: VexFinBackupTableCounts,
    val attachments: List<VexFinBackupAttachmentManifestEntry> = emptyList()
)

/**
 * Non-secret public ADX pairing metadata optionally preserved in "data.json".
 * Private keys, secret tokens, and AndroidKeyStore material are strictly excluded.
 */
data class VexFinBackupPublicAdxPairing(
    val trustedSenderSourceApp: String,
    val trustedSenderPublicKeyBase64: String,
    val trustedSenderFingerprint: String? = null
)

/**
 * Complete snapshot of all 14 Room v3 tables plus optional public ADX pairing metadata.
 */
data class VexFinBackupPayload(
    val accounts: List<AccountEntity> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    val transactions: List<TransactionEntity> = emptyList(),
    val vehicles: List<VehicleEntity> = emptyList(),
    val vehicleEvents: List<VehicleEventEntity> = emptyList(),
    val reimbursements: List<ReimbursementEntity> = emptyList(),
    val financialPeriods: List<FinancialPeriodEntity> = emptyList(),
    val auditLogs: List<AuditLogEntity> = emptyList(),
    val adxImportLogs: List<AdxImportLogEntity> = emptyList(),
    val adxPackageHistory: List<AdxPackageHistoryEntity> = emptyList(),
    val adxEntityMappings: List<AdxEntityMappingEntity> = emptyList(),
    val adxConflicts: List<AdxConflictEntity> = emptyList(),
    val adxReceiptHistory: List<AdxReceiptHistoryEntity> = emptyList(),
    val adxAttachments: List<AdxAttachmentEntity> = emptyList(),
    val publicAdxPairing: VexFinBackupPublicAdxPairing? = null
) {
    fun computeTableCounts(): VexFinBackupTableCounts = VexFinBackupTableCounts(
        accounts = accounts.size,
        categories = categories.size,
        transactions = transactions.size,
        vehicles = vehicles.size,
        vehicleEvents = vehicleEvents.size,
        reimbursements = reimbursements.size,
        financialPeriods = financialPeriods.size,
        auditLogs = auditLogs.size,
        adxImportLogs = adxImportLogs.size,
        adxPackageHistory = adxPackageHistory.size,
        adxEntityMappings = adxEntityMappings.size,
        adxConflicts = adxConflicts.size,
        adxReceiptHistory = adxReceiptHistory.size,
        adxAttachments = adxAttachments.size
    )
}

/**
 * Cryptographic integrity manifest stored in "integrity.json".
 */
data class VexFinBackupIntegrity(
    val algorithm: String = VexFinBackupContract.HASH_ALGORITHM,
    val framing: String = VexFinBackupContract.ROOT_HASH_FRAMING,
    val entryHashes: Map<String, String>,
    val rootSha256: String
)

/**
 * Complete validated in-memory representation of a ".vexfin" backup archive.
 */
data class VexFinParsedBackup(
    val manifest: VexFinBackupManifest,
    val payload: VexFinBackupPayload,
    val integrity: VexFinBackupIntegrity,
    val attachmentBinaries: Map<String, ByteArray> = emptyMap(),
    val archiveSha256: String
)

/**
 * Result of reading and validating a ".vexfin" archive before any restore step.
 */
sealed class VexFinBackupValidationResult {
    data class Valid(val backup: VexFinParsedBackup) : VexFinBackupValidationResult()
    data class Invalid(val errors: List<String>) : VexFinBackupValidationResult()
}

/**
 * Result of encoding a ".vexfin" backup archive.
 */
sealed class VexFinBackupEncodeResult {
    data class Success(
        val bytes: ByteArray,
        val manifest: VexFinBackupManifest,
        val integrity: VexFinBackupIntegrity,
        val archiveSha256: String
    ) : VexFinBackupEncodeResult()

    data class Failure(val errors: List<String>) : VexFinBackupEncodeResult()
}

/**
 * Approved occupancy rule contract for future Stage 2 database inspection:
 * - Any real financial/operational record classifies the database as OCCUPIED.
 * - Any demonstration record (`isDemoData = 1`) ALSO classifies the database as OCCUPIED.
 * - Structural default categories (`isCustom = 0`) do NOT classify the database as occupied.
 * - Isolated preferences/configurations (e.g. SharedPreferences) do NOT classify the database as occupied.
 * - Any query failure MUST emit [DatabaseOccupancyResult.QueryFailure] and NEVER [DatabaseOccupancyResult.Empty].
 */
data class DatabaseOccupancyCounts(
    val realAccountsCount: Int = 0,
    val demoAccountsCount: Int = 0,
    val customCategoriesCount: Int = 0,
    val realTransactionsCount: Int = 0,
    val demoTransactionsCount: Int = 0,
    val realVehiclesCount: Int = 0,
    val demoVehiclesCount: Int = 0,
    val realVehicleEventsCount: Int = 0,
    val demoVehicleEventsCount: Int = 0,
    val realReimbursementsCount: Int = 0,
    val demoReimbursementsCount: Int = 0,
    val financialPeriodsCount: Int = 0,
    val auditLogsCount: Int = 0,
    val adxRecordsCount: Int = 0,
    val structuralDefaultCategoriesCount: Int = 0
) {
    val totalRealRecords: Int
        get() = realAccountsCount + customCategoriesCount + realTransactionsCount +
            realVehiclesCount + realVehicleEventsCount + realReimbursementsCount +
            financialPeriodsCount + auditLogsCount + adxRecordsCount

    val totalDemoRecords: Int
        get() = demoAccountsCount + demoTransactionsCount + demoVehiclesCount +
            demoVehicleEventsCount + demoReimbursementsCount

    val totalOccupiedRecords: Int
        get() = totalRealRecords + totalDemoRecords

    val hasOccupiedData: Boolean
        get() = totalOccupiedRecords > 0
}

/**
 * Fail-closed occupancy classification for conditional restore flows (Scenario A vs Scenario B).
 */
sealed class DatabaseOccupancyResult {
    data class Occupied(val counts: DatabaseOccupancyCounts) : DatabaseOccupancyResult()
    data class Empty(val structuralDefaultCategoriesCount: Int = 0) : DatabaseOccupancyResult()
    data class QueryFailure(
        val reason: String,
        val causeType: String? = null
    ) : DatabaseOccupancyResult()

    companion object {
        fun fromCounts(counts: DatabaseOccupancyCounts): DatabaseOccupancyResult =
            if (counts.hasOccupiedData) {
                Occupied(counts)
            } else {
                Empty(structuralDefaultCategoriesCount = counts.structuralDefaultCategoriesCount)
            }
    }
}

/**
 * Typed outcomes reserved for future Stage 2 backup/restore orchestration.
 */
sealed class VexFinBackupExportOutcome {
    data class Success(
        val fileName: String,
        val sizeBytes: Long,
        val archiveSha256: String,
        val manifest: VexFinBackupManifest
    ) : VexFinBackupExportOutcome()

    data class Error(val message: String) : VexFinBackupExportOutcome()
}

sealed class VexFinBackupRestoreOutcome {
    data class RequiresConfirmation(
        val backup: VexFinParsedBackup,
        val currentOccupancy: DatabaseOccupancyCounts
    ) : VexFinBackupRestoreOutcome()

    data class Restored(
        val manifest: VexFinBackupManifest,
        val safetyBackupPath: String? = null,
        val safetyBackupSha256: String? = null
    ) : VexFinBackupRestoreOutcome()

    data class Error(
        val message: String,
        val details: List<String> = emptyList()
    ) : VexFinBackupRestoreOutcome()
}
