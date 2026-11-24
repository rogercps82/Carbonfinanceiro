package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * Records processed ADX 1.0 packages for replay protection, baseline tracking, and auditability.
 */
@Entity(
    tableName = "adx_package_history",
    indices = [
        Index(value = ["sourceApp", "processedAtMillis"]),
        Index(value = ["packageDigest"])
    ]
)
data class AdxPackageHistoryEntity(
    @PrimaryKey val packageId: String,
    val sourceApp: String,
    val protocolVersion: String,
    val syncType: String, // FULL or INCREMENTAL
    val profile: String, // FINANCIAL_CORE
    val packageDigest: String,
    val overallStatus: String, // ACCEPTED, PARTIAL_ACK, CONFLICT_PENDING, REJECTED
    val confirmedCursor: String? = null,
    val acceptedCount: Int = 0,
    val updatedCount: Int = 0,
    val duplicateCount: Int = 0,
    val deletedCount: Int = 0,
    val rejectedCount: Int = 0,
    val conflictCount: Int = 0,
    val processedAtMillis: Long = System.currentTimeMillis()
)

/**
 * Maps each opaque lowercase RFC 4122 syncUuid from AUTOVEX to VexFin local entities.
 * Preserves content digest, record version, changeId, and tombstone state without relying on Long IDs.
 */
@Entity(
    tableName = "adx_entity_mappings",
    indices = [
        Index(value = ["entityType", "localEntityId"]),
        Index(value = ["sourceApp", "entityType"]),
        Index(value = ["lastChangeId"])
    ]
)
data class AdxEntityMappingEntity(
    @PrimaryKey val syncUuid: String,
    val sourceApp: String,
    val entityType: String, // One of the 12 FINANCIAL_CORE entities
    val localTable: String, // vehicles, vehicle_events, transactions, reimbursements, adx_metadata
    val localEntityId: String,
    val secondaryLocalId: String? = null, // e.g., linked TransactionEntity or ReimbursementEntity id
    val contentDigest: String,
    val recordVersion: Long = 1L,
    val lastChangeId: String? = null,
    val lastPackageId: String,
    val isDeleted: Boolean = false,
    val metadataJson: String = "",
    val updatedAtMillis: Long = System.currentTimeMillis()
)

/**
 * Tracks unresolved or audited ADX conflicts (e.g., closed/reconciled period mutations or invalid references).
 */
@Entity(
    tableName = "adx_conflicts",
    indices = [
        Index(value = ["packageId"]),
        Index(value = ["syncUuid"]),
        Index(value = ["resolutionStatus"])
    ]
)
data class AdxConflictEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val packageId: String,
    val changeId: String? = null,
    val syncUuid: String,
    val entityType: String,
    val conflictCode: String,
    val reason: String,
    val resolutionStatus: String = "PENDING_MANUAL",
    val createdAtMillis: Long = System.currentTimeMillis()
)

/**
 * Stores signed ADX Receipts emitted by VexFin for return to AUTOVEX and offline auditability.
 */
@Entity(
    tableName = "adx_receipt_history",
    indices = [
        Index(value = ["packageId"]),
        Index(value = ["createdAtMillis"])
    ]
)
data class AdxReceiptHistoryEntity(
    @PrimaryKey val receiptId: String,
    val packageId: String,
    val sourceApp: String,
    val destinationApp: String,
    val protocolVersion: String,
    val syncType: String,
    val overallStatus: String,
    val confirmedCursor: String? = null,
    val packageDigest: String,
    val receiptJson: String,
    val signatureBase64: String,
    val createdAtMillis: Long = System.currentTimeMillis()
)

/**
 * Persists validated ADX attachments associated with recognized syncUuids in private VexFin storage.
 */
@Entity(
    tableName = "adx_attachments",
    indices = [
        Index(value = ["relatedSyncUuid"]),
        Index(value = ["packageId"]),
        Index(value = ["sha256"])
    ]
)
data class AdxAttachmentEntity(
    @PrimaryKey val attachmentId: String,
    val relatedSyncUuid: String,
    val originalName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val localPrivatePath: String,
    val packageId: String,
    val importedAtMillis: Long = System.currentTimeMillis()
)
