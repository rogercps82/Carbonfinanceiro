package com.example.domain.backup

/**
 * Independent lifecycle state of the internal offline auto-backup engine.
 * Auto-backup protects data locally on the device and NEVER clears [VexFinBackupControlState.manualBackupPending].
 */
enum class AutoBackupStatus {
    NOT_RUN,
    PENDING,
    RUNNING,
    VALIDATED,
    FAILED
}

/**
 * Independent lifecycle state of the external portable ".vexfin" manual export.
 * Pending status is ONLY cleared after a full SAF write + reopen + integrity + audit + revision check.
 */
enum class ManualBackupStatus {
    NEVER_EXPORTED,
    PENDING,
    EXPORTING,
    EXPORTED_AWAITING_AUDIT,
    VALIDATED,
    FAILED
}

enum class BackupCopyKind {
    AUTO_INTERNAL,
    MANUAL_VEXFIN,
    SAFETY_BACKUP
}

enum class BackupHistoryKind {
    AUTO_BACKUP,
    MANUAL_EXPORT,
    RESTORE,
    AUDIT_FAILURE
}

enum class BackupAuditSeverity {
    OK,
    ALERT,
    FAIL,
    NOT_EXECUTED
}

enum class BackupAuditOverallStatus {
    APPROVED,
    APPROVED_WITH_WARNINGS,
    REJECTED,
    NOT_COMPLETED
}

data class BackupAuditCheckItem(
    val id: String,
    val title: String,
    val category: String,
    val mandatory: Boolean,
    val executed: Boolean,
    val passed: Boolean,
    val severity: BackupAuditSeverity,
    val detail: String
)

data class BackupAuditTableCheck(
    val tableName: String,
    val liveCount: Int?,
    val backupCount: Int,
    val matchesLiveSnapshot: Boolean
)

data class BackupAuditReport(
    val auditId: String,
    val backupType: BackupCopyKind,
    val copyId: String,
    val fileName: String,
    val archiveSizeBytes: Long,
    val archiveSha256: String,
    val rootSha256: String,
    val schemaVersion: Int,
    val formatVersion: Int,
    val appVersion: String,
    val revisionAtStart: Long,
    val revisionAtFinish: Long,
    val concurrentMutationDetected: Boolean,
    val executedAtMillis: Long,
    val overallStatus: BackupAuditOverallStatus,
    val summaryMessage: String,
    val checks: List<BackupAuditCheckItem>,
    val tableChecks: List<BackupAuditTableCheck>,
    val attachmentCount: Int,
    val verifiedAttachmentCount: Int,
    val totalRecords: Int,
    val warnings: List<String> = emptyList(),
    val failures: List<String> = emptyList()
)

data class AutoBackupCopyMetadata(
    val copyId: String,
    val fileName: String,
    val relativePath: String,
    val revision: Long,
    val createdAtMillis: Long,
    val sizeBytes: Long,
    val archiveSha256: String,
    val rootSha256: String,
    val totalRecords: Int,
    val attachmentCount: Int,
    val auditId: String,
    val auditStatus: BackupAuditOverallStatus
)

data class BackupHistoryEntry(
    val entryId: String,
    val timestampMillis: Long,
    val kind: BackupHistoryKind,
    val revision: Long,
    val fileName: String? = null,
    val sizeBytes: Long? = null,
    val archiveSha256Short: String? = null,
    val auditStatus: BackupAuditOverallStatus? = null,
    val auditId: String? = null,
    val summary: String,
    val manualPendingAfterEvent: Boolean
)

data class SqliteRevisionState(
    val dataRevision: Long = 0L,
    val lastChangeReason: String? = null,
    val lastChangedAtMillis: Long = 0L
)

data class VexFinBackupControlState(
    val currentRevision: Long = 0L,
    val lastChangeReason: String? = null,
    val lastChangedAtMillis: Long = 0L,
    val autoBackupStatus: AutoBackupStatus = AutoBackupStatus.NOT_RUN,
    val lastAutoBackupRevision: Long = 0L,
    val lastAutoBackupAtMillis: Long? = null,
    val lastAutoBackupCopyId: String? = null,
    val lastAutoBackupAuditStatus: BackupAuditOverallStatus? = null,
    val lastAutoBackupError: String? = null,
    val manualBackupStatus: ManualBackupStatus = ManualBackupStatus.NEVER_EXPORTED,
    val manualBackupPending: Boolean = false,
    val lastManualBackupRevision: Long = 0L,
    val lastManualBackupAtMillis: Long? = null,
    val lastManualBackupFileName: String? = null,
    val lastManualBackupCopyId: String? = null,
    val lastManualBackupAuditStatus: BackupAuditOverallStatus? = null,
    val lastManualBackupError: String? = null,
    val autoCopies: List<AutoBackupCopyMetadata> = emptyList(),
    val totalAutoBackupBytes: Long = 0L,
    val lastAutoAuditReport: BackupAuditReport? = null,
    val lastManualAuditReport: BackupAuditReport? = null,
    val auditReports: List<BackupAuditReport> = emptyList(),
    val history: List<BackupHistoryEntry> = emptyList(),
    val lastRestoredAtMillis: Long? = null,
    val storageSpaceWarning: String? = null
) {
    val autoBackupUpToDate: Boolean
        get() = autoBackupStatus == AutoBackupStatus.VALIDATED &&
            lastAutoBackupRevision >= currentRevision &&
            currentRevision > 0L

    val showAutoProtectedManualPendingWarning: Boolean
        get() = manualBackupPending && autoBackupUpToDate
}
