package com.example.integration.adx

/**
 * Official ADX 1.0 Receiver data contracts for AUTOVEX 2.0 -> VexFin integration.
 */
object AdxProtocolConstants {
    const val SUPPORTED_PROTOCOL_VERSION = "1.0"
    const val EXPECTED_SOURCE_APP = "AUTOVEX_2_0"
    const val DESTINATION_APP = "VEXFIN"
    const val PROFILE_FINANCIAL_CORE = "FINANCIAL_CORE"

    /**
     * Exact 12 entities authorized in the FINANCIAL_CORE profile.
     * measurement_entries and alert_records are explicitly excluded.
     */
    val FINANCIAL_CORE_ENTITIES: Set<String> = linkedSetOf(
        "vehicles",
        "fuel_entries",
        "financial_entries",
        "maintenance_entries",
        "trip_entries",
        "toll_import_batches",
        "toll_entries",
        "revenue_entries",
        "revenue_payments",
        "km_rate_configs",
        "maintenance_plans",
        "toll_reimbursement_history"
    )

    val EXCLUDED_NON_FINANCIAL_ENTITIES: Set<String> = setOf(
        "measurement_entries",
        "alert_records"
    )

    val ALLOWED_ATTACHMENT_MIME_TYPES: Set<String> = setOf(
        "application/pdf",
        "image/jpeg",
        "image/png",
        "image/webp",
        "text/plain",
        "text/csv"
    )
}

enum class AdxSyncType {
    FULL,
    INCREMENTAL
}

enum class AdxAuthenticityStatus(val labelPt: String) {
    VERIFIED("Autenticado (ECDSA P-256)"),
    UNTRUSTED_KEY("Chave pública do AUTOVEX não pareada"),
    INVALID_SIGNATURE("Assinatura digital inválida"),
    MISSING_SIGNATURE("Assinatura digital ausente")
}

enum class AdxReceiptItemOutcomeV1 {
    ACCEPTED,
    REJECTED,
    DUPLICATE,
    CONFLICT,
    SUPERSEDED
}

enum class AdxReceiptStatusV1 {
    ACCEPTED,
    PARTIAL_ACK,
    CONFLICT_PENDING,
    REJECTED
}

data class AdxManifestV1(
    val protocolVersion: String,
    val packageId: String,
    val sourceApp: String,
    val destinationApp: String,
    val profile: String,
    val syncType: AdxSyncType,
    val exportedAtMillis: Long,
    val sourceCursorStart: String? = null,
    val sourceCursorEnd: String? = null,
    val activeUuids: Set<String> = emptySet(),
    val entityCounts: Map<String, Int> = emptyMap(),
    val senderKeyId: String? = null,
    val activeUuidsByEntity: Map<String, Set<String>> = emptyMap()
)

data class AdxIntegrityV1(
    val framing: String,
    val hashAlgorithm: String,
    val rootDigest: String,
    val fileDigests: Map<String, String>,
    val signatureAlgorithm: String,
    val signatureBase64: String,
    val signerKeyId: String? = null,
    val signerFingerprintSha256: String? = null,
    val signerPublicKeySpkiBase64: String? = null
)

data class AdxEntityRecordV1(
    val entityType: String,
    val syncUuid: String,
    val changeId: String?,
    val changeSequence: Long,
    val recordVersion: Long,
    val contentDigest: String,
    val payload: AdxJsonValue.Obj
)

/**
 * Typed ADX 1.0 KM Reimbursement contract transported strictly inside [trip_entries]
 * (either as a nested `kmReimbursement` / `km_reimbursement` / `reimbursement` object
 * or as associated flat fields on the trip payload).
 *
 * Preserves the exact 12 FINANCIAL_CORE entities (never introduces a 13th entity)
 * and links trip, reimbursement, and eventual cash-flow INCOME exclusively via `syncUuid`.
 */
data class AdxKmReimbursementPayloadV1(
    val tripSyncUuid: String,
    val reimbursableDistanceKm: Double,
    val appliedRatePerKmCents: Long,
    val kmRateConfigUuid: String? = null,
    val estimatedAmountCents: Long,
    val amountDueCents: Long,
    val rawStatus: String? = null,
    val amountRequestedCents: Long = 0L,
    val requestedAtMillis: Long? = null,
    val amountReceivedCents: Long = 0L,
    val receivedAtMillis: Long? = null,
    val linkedFinancialEntryUuid: String? = null
)

data class AdxLinkV1(
    val linkUuid: String,
    val sourceEntityType: String,
    val sourceSyncUuid: String,
    val targetEntityType: String,
    val targetSyncUuid: String,
    val relationType: String // e.g., MIRRORS_EXPENSE, BELONGS_TO_VEHICLE, PAYMENT_FOR_REVENUE, REIMBURSES_TRIP, REIMBURSES_TOLL, PART_OF_BATCH
)

data class AdxTombstoneV1(
    val syncUuid: String,
    val entityType: String,
    val changeId: String?,
    val changeSequence: Long,
    val deletedAtMillis: Long,
    val reason: String = "",
    val authorizedCascadeUuids: Set<String> = emptySet()
)

data class AdxAttachmentMetaV1(
    val attachmentId: String,
    val relatedSyncUuid: String,
    val originalName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val blobPath: String
)

data class AdxParsedPackageV1(
    val manifest: AdxManifestV1,
    val integrity: AdxIntegrityV1,
    val entities: List<AdxEntityRecordV1>,
    val links: List<AdxLinkV1>,
    val tombstones: List<AdxTombstoneV1>,
    val attachments: List<AdxAttachmentMetaV1>,
    val attachmentBlobs: Map<String, ByteArray>,
    val sha256Valid: Boolean,
    val authenticityStatus: AdxAuthenticityStatus,
    val structuralErrors: List<String> = emptyList()
) {
    val isCryptographicallyValid: Boolean
        get() = sha256Valid && authenticityStatus == AdxAuthenticityStatus.VERIFIED && structuralErrors.isEmpty()
}

data class AdxReceiptItemConfirmationV1(
    val syncUuid: String,
    val entityType: String,
    val changeId: String?,
    val changeSequence: Long,
    val contentDigest: String,
    val outcome: AdxReceiptItemOutcomeV1,
    val reason: String,
    val localEntityId: String? = null,
    val isUpdate: Boolean = false,
    val isTombstone: Boolean = false
)

data class AdxReceiptV1(
    val receiptId: String,
    val traceId: String,
    val originApp: String,
    val destinationApp: String,
    val packageId: String,
    val protocolVersion: String,
    val syncType: AdxSyncType,
    val processedAtMillis: Long,
    val packageDigest: String,
    val overallStatus: AdxReceiptStatusV1,
    val confirmedCursor: String?,
    val dryRun: Boolean,
    val importedCount: Int,
    val updatedCount: Int,
    val duplicateCount: Int,
    val deletedCount: Int,
    val rejectedCount: Int,
    val conflictCount: Int,
    val attachmentsImportedCount: Int,
    val itemConfirmations: List<AdxReceiptItemConfirmationV1>,
    val signatureAlgorithm: String,
    val signerKeyId: String,
    val signerPublicKeyBase64: String,
    val signatureBase64: String
) {
    fun toCanonicalJson(includeSignature: Boolean = true): String {
        val entries = linkedMapOf<String, AdxJsonValue>(
            "receipt_id" to AdxJsonValue.Str(receiptId),
            "trace_id" to AdxJsonValue.Str(traceId),
            "origin_app" to AdxJsonValue.Str(originApp),
            "destination_app" to AdxJsonValue.Str(destinationApp),
            "package_id" to AdxJsonValue.Str(packageId),
            "protocol_version" to AdxJsonValue.Str(protocolVersion),
            "sync_type" to AdxJsonValue.Str(syncType.name),
            "processed_at_millis" to AdxJsonValue.Num(processedAtMillis.toString()),
            "package_digest" to AdxJsonValue.Str(packageDigest),
            "overall_status" to AdxJsonValue.Str(overallStatus.name),
            "confirmed_cursor" to (confirmedCursor?.let { AdxJsonValue.Str(it) } ?: AdxJsonValue.Null),
            "dry_run" to AdxJsonValue.Bool(dryRun),
            "summary" to AdxJsonValue.Obj(
                linkedMapOf(
                    "imported" to AdxJsonValue.Num(importedCount.toString()),
                    "updated" to AdxJsonValue.Num(updatedCount.toString()),
                    "duplicate" to AdxJsonValue.Num(duplicateCount.toString()),
                    "deleted" to AdxJsonValue.Num(deletedCount.toString()),
                    "rejected" to AdxJsonValue.Num(rejectedCount.toString()),
                    "conflict" to AdxJsonValue.Num(conflictCount.toString()),
                    "attachments" to AdxJsonValue.Num(attachmentsImportedCount.toString())
                )
            ),
            "confirmations" to AdxJsonValue.Arr(
                itemConfirmations.map { item ->
                    AdxJsonValue.Obj(
                        linkedMapOf(
                            "sync_uuid" to AdxJsonValue.Str(item.syncUuid),
                            "entity_type" to AdxJsonValue.Str(item.entityType),
                            "change_id" to (item.changeId?.let { AdxJsonValue.Str(it) } ?: AdxJsonValue.Null),
                            "change_sequence" to AdxJsonValue.Num(item.changeSequence.toString()),
                            "digest" to AdxJsonValue.Str(item.contentDigest),
                            "outcome" to AdxJsonValue.Str(item.outcome.name),
                            "reason" to AdxJsonValue.Str(item.reason),
                            "is_tombstone" to AdxJsonValue.Bool(item.isTombstone)
                        )
                    )
                }
            ),
            "signature_algorithm" to AdxJsonValue.Str(signatureAlgorithm),
            "signer_key_id" to AdxJsonValue.Str(signerKeyId),
            "signer_public_key_base64" to AdxJsonValue.Str(signerPublicKeyBase64)
        )
        if (includeSignature) {
            entries["signature_base64"] = AdxJsonValue.Str(signatureBase64)
        }
        return AdxCanonicalJson.canonicalize(AdxJsonValue.Obj(entries))
    }
}

data class AdxDiagnosticPreview(
    val sourceFileName: String,
    val parsedPackage: AdxParsedPackageV1?,
    val dryRunReceipt: AdxReceiptV1?,
    val fatalErrors: List<String> = emptyList(),
    val isPackageReplay: Boolean = false
) {
    val canConfirmImport: Boolean
        get() = fatalErrors.isEmpty() &&
            parsedPackage != null &&
            parsedPackage.isCryptographicallyValid &&
            dryRunReceipt != null &&
            !isPackageReplay
}
