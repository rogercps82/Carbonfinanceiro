package com.example.data.backup

import com.example.domain.backup.AutoBackupCopyMetadata
import com.example.domain.backup.AutoBackupStatus
import com.example.domain.backup.BackupAuditCheckItem
import com.example.domain.backup.BackupAuditOverallStatus
import com.example.domain.backup.BackupAuditReport
import com.example.domain.backup.BackupAuditSeverity
import com.example.domain.backup.BackupAuditTableCheck
import com.example.domain.backup.BackupCopyKind
import com.example.domain.backup.BackupHistoryEntry
import com.example.domain.backup.BackupHistoryKind
import com.example.domain.backup.ManualBackupStatus
import com.example.domain.backup.VexFinBackupControlState
import com.example.integration.adx.AdxCanonicalJson
import com.example.integration.adx.AdxJsonValue
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Atomic file-backed persistence for VexFin backup control state, auto-backup retention registry,
 * audit reports, and backup/audit history inside private app storage (`filesDir/vexfin_backup_state/`).
 *
 * Completely isolated from the Room v3 financial database and ".vexfin" backup payloads.
 */
class VexFinBackupControlStore(
    private val filesDir: File
) {
    private val stateDir: File
        get() = File(filesDir, STATE_DIR_NAME)

    private val stateFile: File
        get() = File(stateDir, STATE_FILE_NAME)

    @Synchronized
    fun load(): VexFinBackupControlState {
        if (!stateFile.exists() || !stateFile.isFile) {
            return VexFinBackupControlState()
        }
        return try {
            val text = stateFile.readText(StandardCharsets.UTF_8)
            val obj = AdxCanonicalJson.parseObject(text)
            fromJson(obj)
        } catch (_: Throwable) {
            VexFinBackupControlState()
        }
    }

    @Synchronized
    fun save(state: VexFinBackupControlState) {
        if (!stateDir.exists() && !stateDir.mkdirs()) {
            throw IOException("Não foi possível criar diretório de controle de backup '${stateDir.absolutePath}'.")
        }
        val capped = state.copy(
            auditReports = state.auditReports.take(MAX_AUDIT_REPORTS),
            history = state.history.take(MAX_HISTORY_ENTRIES)
        )
        val json = AdxCanonicalJson.canonicalize(toJson(capped))
        val tmpFile = File(stateDir, "$STATE_FILE_NAME.tmp")
        if (tmpFile.exists()) tmpFile.delete()

        FileOutputStream(tmpFile).use { fos ->
            fos.write(json.toByteArray(StandardCharsets.UTF_8))
            fos.flush()
            fos.fd.sync()
        }
        try {
            Files.move(
                tmpFile.toPath(),
                stateFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: Exception) {
            if (stateFile.exists()) stateFile.delete()
            if (!tmpFile.renameTo(stateFile)) {
                throw IOException("Falha ao atualizar arquivo de estado de backup '${stateFile.name}'.")
            }
        }
    }

    // =========================================================================
    // JSON Serialization / Deserialization (using zero-dep AdxCanonicalJson)
    // =========================================================================

    private fun toJson(s: VexFinBackupControlState): AdxJsonValue.Obj = AdxJsonValue.Obj(
        linkedMapOf(
            "currentRevision" to num(s.currentRevision),
            "lastChangeReason" to strOrNull(s.lastChangeReason),
            "lastChangedAtMillis" to num(s.lastChangedAtMillis),
            "autoBackupStatus" to AdxJsonValue.Str(s.autoBackupStatus.name),
            "lastAutoBackupRevision" to num(s.lastAutoBackupRevision),
            "lastAutoBackupAtMillis" to numOrNull(s.lastAutoBackupAtMillis),
            "lastAutoBackupCopyId" to strOrNull(s.lastAutoBackupCopyId),
            "lastAutoBackupAuditStatus" to strOrNull(s.lastAutoBackupAuditStatus?.name),
            "lastAutoBackupError" to strOrNull(s.lastAutoBackupError),
            "manualBackupStatus" to AdxJsonValue.Str(s.manualBackupStatus.name),
            "manualBackupPending" to AdxJsonValue.Bool(s.manualBackupPending),
            "lastManualBackupRevision" to num(s.lastManualBackupRevision),
            "lastManualBackupAtMillis" to numOrNull(s.lastManualBackupAtMillis),
            "lastManualBackupFileName" to strOrNull(s.lastManualBackupFileName),
            "lastManualBackupCopyId" to strOrNull(s.lastManualBackupCopyId),
            "lastManualBackupAuditStatus" to strOrNull(s.lastManualBackupAuditStatus?.name),
            "lastManualBackupError" to strOrNull(s.lastManualBackupError),
            "autoCopies" to AdxJsonValue.Arr(s.autoCopies.map(::copyToJson)),
            "totalAutoBackupBytes" to num(s.totalAutoBackupBytes),
            "lastAutoAuditReport" to (s.lastAutoAuditReport?.let(::reportToJson) ?: AdxJsonValue.Null),
            "lastManualAuditReport" to (s.lastManualAuditReport?.let(::reportToJson) ?: AdxJsonValue.Null),
            "auditReports" to AdxJsonValue.Arr(s.auditReports.map(::reportToJson)),
            "history" to AdxJsonValue.Arr(s.history.map(::historyToJson)),
            "lastRestoredAtMillis" to numOrNull(s.lastRestoredAtMillis),
            "storageSpaceWarning" to strOrNull(s.storageSpaceWarning)
        )
    )

    private fun copyToJson(c: AutoBackupCopyMetadata): AdxJsonValue.Obj = AdxJsonValue.Obj(
        linkedMapOf(
            "copyId" to AdxJsonValue.Str(c.copyId),
            "fileName" to AdxJsonValue.Str(c.fileName),
            "relativePath" to AdxJsonValue.Str(c.relativePath),
            "revision" to num(c.revision),
            "createdAtMillis" to num(c.createdAtMillis),
            "sizeBytes" to num(c.sizeBytes),
            "archiveSha256" to AdxJsonValue.Str(c.archiveSha256),
            "rootSha256" to AdxJsonValue.Str(c.rootSha256),
            "totalRecords" to num(c.totalRecords.toLong()),
            "attachmentCount" to num(c.attachmentCount.toLong()),
            "auditId" to AdxJsonValue.Str(c.auditId),
            "auditStatus" to AdxJsonValue.Str(c.auditStatus.name)
        )
    )

    private fun reportToJson(r: BackupAuditReport): AdxJsonValue.Obj = AdxJsonValue.Obj(
        linkedMapOf(
            "auditId" to AdxJsonValue.Str(r.auditId),
            "backupType" to AdxJsonValue.Str(r.backupType.name),
            "copyId" to AdxJsonValue.Str(r.copyId),
            "fileName" to AdxJsonValue.Str(r.fileName),
            "archiveSizeBytes" to num(r.archiveSizeBytes),
            "archiveSha256" to AdxJsonValue.Str(r.archiveSha256),
            "rootSha256" to AdxJsonValue.Str(r.rootSha256),
            "schemaVersion" to num(r.schemaVersion.toLong()),
            "formatVersion" to num(r.formatVersion.toLong()),
            "appVersion" to AdxJsonValue.Str(r.appVersion),
            "revisionAtStart" to num(r.revisionAtStart),
            "revisionAtFinish" to num(r.revisionAtFinish),
            "concurrentMutationDetected" to AdxJsonValue.Bool(r.concurrentMutationDetected),
            "executedAtMillis" to num(r.executedAtMillis),
            "overallStatus" to AdxJsonValue.Str(r.overallStatus.name),
            "summaryMessage" to AdxJsonValue.Str(r.summaryMessage),
            "checks" to AdxJsonValue.Arr(r.checks.map { chk ->
                AdxJsonValue.Obj(
                    linkedMapOf(
                        "id" to AdxJsonValue.Str(chk.id),
                        "title" to AdxJsonValue.Str(chk.title),
                        "category" to AdxJsonValue.Str(chk.category),
                        "mandatory" to AdxJsonValue.Bool(chk.mandatory),
                        "executed" to AdxJsonValue.Bool(chk.executed),
                        "passed" to AdxJsonValue.Bool(chk.passed),
                        "severity" to AdxJsonValue.Str(chk.severity.name),
                        "detail" to AdxJsonValue.Str(chk.detail)
                    )
                )
            }),
            "tableChecks" to AdxJsonValue.Arr(r.tableChecks.map { tc ->
                AdxJsonValue.Obj(
                    linkedMapOf(
                        "tableName" to AdxJsonValue.Str(tc.tableName),
                        "liveCount" to numOrNull(tc.liveCount?.toLong()),
                        "backupCount" to num(tc.backupCount.toLong()),
                        "matchesLiveSnapshot" to AdxJsonValue.Bool(tc.matchesLiveSnapshot)
                    )
                )
            }),
            "attachmentCount" to num(r.attachmentCount.toLong()),
            "verifiedAttachmentCount" to num(r.verifiedAttachmentCount.toLong()),
            "totalRecords" to num(r.totalRecords.toLong()),
            "warnings" to AdxJsonValue.Arr(r.warnings.map { AdxJsonValue.Str(it) }),
            "failures" to AdxJsonValue.Arr(r.failures.map { AdxJsonValue.Str(it) })
        )
    )

    private fun historyToJson(h: BackupHistoryEntry): AdxJsonValue.Obj = AdxJsonValue.Obj(
        linkedMapOf(
            "entryId" to AdxJsonValue.Str(h.entryId),
            "timestampMillis" to num(h.timestampMillis),
            "kind" to AdxJsonValue.Str(h.kind.name),
            "revision" to num(h.revision),
            "fileName" to strOrNull(h.fileName),
            "sizeBytes" to numOrNull(h.sizeBytes),
            "archiveSha256Short" to strOrNull(h.archiveSha256Short),
            "auditStatus" to strOrNull(h.auditStatus?.name),
            "auditId" to strOrNull(h.auditId),
            "summary" to AdxJsonValue.Str(h.summary),
            "manualPendingAfterEvent" to AdxJsonValue.Bool(h.manualPendingAfterEvent)
        )
    )

    private fun fromJson(obj: AdxJsonValue.Obj): VexFinBackupControlState = VexFinBackupControlState(
        currentRevision = obj.longVal("currentRevision", 0L),
        lastChangeReason = obj.strNull("lastChangeReason"),
        lastChangedAtMillis = obj.longVal("lastChangedAtMillis", 0L),
        autoBackupStatus = obj.enumVal("autoBackupStatus", AutoBackupStatus.NOT_RUN),
        lastAutoBackupRevision = obj.longVal("lastAutoBackupRevision", 0L),
        lastAutoBackupAtMillis = obj.longNull("lastAutoBackupAtMillis"),
        lastAutoBackupCopyId = obj.strNull("lastAutoBackupCopyId"),
        lastAutoBackupAuditStatus = obj.enumNull("lastAutoBackupAuditStatus"),
        lastAutoBackupError = obj.strNull("lastAutoBackupError"),
        manualBackupStatus = obj.enumVal("manualBackupStatus", ManualBackupStatus.NEVER_EXPORTED),
        manualBackupPending = obj.boolVal("manualBackupPending", false),
        lastManualBackupRevision = obj.longVal("lastManualBackupRevision", 0L),
        lastManualBackupAtMillis = obj.longNull("lastManualBackupAtMillis"),
        lastManualBackupFileName = obj.strNull("lastManualBackupFileName"),
        lastManualBackupCopyId = obj.strNull("lastManualBackupCopyId"),
        lastManualBackupAuditStatus = obj.enumNull("lastManualBackupAuditStatus"),
        lastManualBackupError = obj.strNull("lastManualBackupError"),
        autoCopies = obj.arrVal("autoCopies").mapNotNull { (it as? AdxJsonValue.Obj)?.let(::copyFromJson) },
        totalAutoBackupBytes = obj.longVal("totalAutoBackupBytes", 0L),
        lastAutoAuditReport = obj.objOrNull("lastAutoAuditReport")?.let(::reportFromJson),
        lastManualAuditReport = obj.objOrNull("lastManualAuditReport")?.let(::reportFromJson),
        auditReports = obj.arrVal("auditReports").mapNotNull { (it as? AdxJsonValue.Obj)?.let(::reportFromJson) },
        history = obj.arrVal("history").mapNotNull { (it as? AdxJsonValue.Obj)?.let(::historyFromJson) },
        lastRestoredAtMillis = obj.longNull("lastRestoredAtMillis"),
        storageSpaceWarning = obj.strNull("storageSpaceWarning")
    )

    private fun copyFromJson(obj: AdxJsonValue.Obj): AutoBackupCopyMetadata = AutoBackupCopyMetadata(
        copyId = obj.strVal("copyId", ""),
        fileName = obj.strVal("fileName", ""),
        relativePath = obj.strVal("relativePath", ""),
        revision = obj.longVal("revision", 0L),
        createdAtMillis = obj.longVal("createdAtMillis", 0L),
        sizeBytes = obj.longVal("sizeBytes", 0L),
        archiveSha256 = obj.strVal("archiveSha256", ""),
        rootSha256 = obj.strVal("rootSha256", ""),
        totalRecords = obj.longVal("totalRecords", 0L).toInt(),
        attachmentCount = obj.longVal("attachmentCount", 0L).toInt(),
        auditId = obj.strVal("auditId", ""),
        auditStatus = obj.enumVal("auditStatus", BackupAuditOverallStatus.NOT_COMPLETED)
    )

    private fun reportFromJson(obj: AdxJsonValue.Obj): BackupAuditReport = BackupAuditReport(
        auditId = obj.strVal("auditId", ""),
        backupType = obj.enumVal("backupType", BackupCopyKind.AUTO_INTERNAL),
        copyId = obj.strVal("copyId", ""),
        fileName = obj.strVal("fileName", ""),
        archiveSizeBytes = obj.longVal("archiveSizeBytes", 0L),
        archiveSha256 = obj.strVal("archiveSha256", ""),
        rootSha256 = obj.strVal("rootSha256", ""),
        schemaVersion = obj.longVal("schemaVersion", 3L).toInt(),
        formatVersion = obj.longVal("formatVersion", 1L).toInt(),
        appVersion = obj.strVal("appVersion", ""),
        revisionAtStart = obj.longVal("revisionAtStart", 0L),
        revisionAtFinish = obj.longVal("revisionAtFinish", 0L),
        concurrentMutationDetected = obj.boolVal("concurrentMutationDetected", false),
        executedAtMillis = obj.longVal("executedAtMillis", 0L),
        overallStatus = obj.enumVal("overallStatus", BackupAuditOverallStatus.NOT_COMPLETED),
        summaryMessage = obj.strVal("summaryMessage", ""),
        checks = obj.arrVal("checks").mapNotNull { item ->
            val co = item as? AdxJsonValue.Obj ?: return@mapNotNull null
            BackupAuditCheckItem(
                id = co.strVal("id", ""),
                title = co.strVal("title", ""),
                category = co.strVal("category", ""),
                mandatory = co.boolVal("mandatory", true),
                executed = co.boolVal("executed", false),
                passed = co.boolVal("passed", false),
                severity = co.enumVal("severity", BackupAuditSeverity.NOT_EXECUTED),
                detail = co.strVal("detail", "")
            )
        },
        tableChecks = obj.arrVal("tableChecks").mapNotNull { item ->
            val to = item as? AdxJsonValue.Obj ?: return@mapNotNull null
            BackupAuditTableCheck(
                tableName = to.strVal("tableName", ""),
                liveCount = to.longNull("liveCount")?.toInt(),
                backupCount = to.longVal("backupCount", 0L).toInt(),
                matchesLiveSnapshot = to.boolVal("matchesLiveSnapshot", false)
            )
        },
        attachmentCount = obj.longVal("attachmentCount", 0L).toInt(),
        verifiedAttachmentCount = obj.longVal("verifiedAttachmentCount", 0L).toInt(),
        totalRecords = obj.longVal("totalRecords", 0L).toInt(),
        warnings = obj.arrVal("warnings").mapNotNull { (it as? AdxJsonValue.Str)?.value },
        failures = obj.arrVal("failures").mapNotNull { (it as? AdxJsonValue.Str)?.value }
    )

    private fun historyFromJson(obj: AdxJsonValue.Obj): BackupHistoryEntry = BackupHistoryEntry(
        entryId = obj.strVal("entryId", ""),
        timestampMillis = obj.longVal("timestampMillis", 0L),
        kind = obj.enumVal("kind", BackupHistoryKind.AUTO_BACKUP),
        revision = obj.longVal("revision", 0L),
        fileName = obj.strNull("fileName"),
        sizeBytes = obj.longNull("sizeBytes"),
        archiveSha256Short = obj.strNull("archiveSha256Short"),
        auditStatus = obj.enumNull("auditStatus"),
        auditId = obj.strNull("auditId"),
        summary = obj.strVal("summary", ""),
        manualPendingAfterEvent = obj.boolVal("manualPendingAfterEvent", false)
    )

    private fun strOrNull(v: String?): AdxJsonValue = if (v == null) AdxJsonValue.Null else AdxJsonValue.Str(v)
    private fun num(v: Long): AdxJsonValue = AdxJsonValue.Num(v.toString())
    private fun numOrNull(v: Long?): AdxJsonValue = if (v == null) AdxJsonValue.Null else AdxJsonValue.Num(v.toString())

    private fun AdxJsonValue.Obj.strVal(k: String, default: String): String =
        stringOrNull(k) ?: default

    private fun AdxJsonValue.Obj.strNull(k: String): String? =
        stringOrNull(k)

    private fun AdxJsonValue.Obj.longVal(k: String, default: Long): Long =
        longOrNull(k) ?: default

    private fun AdxJsonValue.Obj.longNull(k: String): Long? =
        longOrNull(k)

    private fun AdxJsonValue.Obj.boolVal(k: String, default: Boolean): Boolean =
        boolOrNull(k) ?: default

    private fun AdxJsonValue.Obj.arrVal(k: String): List<AdxJsonValue> =
        arrOrNull(k)?.items ?: emptyList()

    private inline fun <reified E : Enum<E>> AdxJsonValue.Obj.enumVal(k: String, default: E): E {
        val raw = stringOrNull(k) ?: return default
        return enumValues<E>().firstOrNull { it.name == raw } ?: default
    }

    private inline fun <reified E : Enum<E>> AdxJsonValue.Obj.enumNull(k: String): E? {
        val raw = stringOrNull(k) ?: return null
        return enumValues<E>().firstOrNull { it.name == raw }
    }

    companion object {
        const val STATE_DIR_NAME = "vexfin_backup_state"
        private const val STATE_FILE_NAME = "backup_control_state.json"
        private const val MAX_AUDIT_REPORTS = 25
        private const val MAX_HISTORY_ENTRIES = 60
    }
}
