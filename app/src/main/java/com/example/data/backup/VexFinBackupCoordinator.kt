package com.example.data.backup

import com.example.data.local.VexFinRevisionSource
import com.example.domain.backup.AutoBackupCopyMetadata
import com.example.domain.backup.AutoBackupStatus
import com.example.domain.backup.BackupAuditOverallStatus
import com.example.domain.backup.BackupAuditReport
import com.example.domain.backup.BackupCopyKind
import com.example.domain.backup.BackupHistoryEntry
import com.example.domain.backup.BackupHistoryKind
import com.example.domain.backup.MandatoryAuditStep
import com.example.domain.backup.ManualBackupStatus
import com.example.domain.backup.VexFinBackupAuditor
import com.example.domain.backup.VexFinBackupContract
import com.example.domain.backup.VexFinBackupControlState
import com.example.domain.backup.VexFinBackupManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * Coordinates Phase 1 (ACID change detection), Phase 2 (offline private auto-backup with
 * 5-copy retention & disk space checks), Phase 3 (strict independence between auto-backup and
 * manual ".vexfin" pending state), and Phase 5 (isolated post-backup audit + history).
 *
 * FUNDAMENTAL INVARIANT: Auto-backup protects data internally on the device, but NEVER replaces
 * the portable ".vexfin" export and NEVER clears [VexFinBackupControlState.manualBackupPending].
 */
class VexFinBackupCoordinator(
    private val filesDir: File,
    private val backupManager: VexFinBackupManager,
    private val revisionSource: VexFinRevisionSource,
    private val controlStore: VexFinBackupControlStore = VexFinBackupControlStore(filesDir),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
    private val maxAutoCopies: Int = DEFAULT_MAX_AUTO_COPIES,
    private val minRequiredFreeBytes: Long = DEFAULT_MIN_FREE_BYTES,
    private val usableSpaceProvider: (File) -> Long = { dir -> dir.usableSpace },
    private val systemJobSchedulerHook: ((delayMs: Long) -> Unit)? = null,
    private val skippedAuditStepsForTest: () -> Set<MandatoryAuditStep> = { emptySet() }
) {

    private val stateMutex = Mutex()
    private val autoBackupRunMutex = Mutex()

    private val _state = MutableStateFlow(controlStore.load())
    val state: StateFlow<VexFinBackupControlState> = _state.asStateFlow()

    @Volatile
    private var debouncedAutoBackupJob: Job? = null

    val autoBackupsDir: File
        get() = File(filesDir, AUTO_BACKUPS_DIR_NAME)

    /**
     * Reconciles persisted backup metadata with the authoritative SQLite revision table on startup.
     * Recovers cleanly if the app terminated mid-operation without ever clearing manual pending status.
     */
    suspend fun initializeAndSyncWithDatabase() = withContext(ioDispatcher) {
        var shouldScheduleAuto = false
        stateMutex.withLock {
            val persisted = controlStore.load()
            val sqliteRev = revisionSource.readRevisionState()
            val liveRev = sqliteRev.dataRevision

            // Prune missing files from metadata registry without touching valid copies on disk
            val verifiedCopies = persisted.autoCopies.filter { copy ->
                val f = File(filesDir, copy.relativePath)
                f.exists() && f.isFile && f.length() == copy.sizeBytes
            }
            val totalAutoBytes = verifiedCopies.sumOf { it.sizeBytes }

            val recoveredAutoStatus = when {
                liveRev == 0L -> AutoBackupStatus.NOT_RUN
                persisted.autoBackupStatus == AutoBackupStatus.RUNNING -> AutoBackupStatus.PENDING
                liveRev > persisted.lastAutoBackupRevision ->
                    if (persisted.autoBackupStatus == AutoBackupStatus.FAILED) AutoBackupStatus.FAILED else AutoBackupStatus.PENDING
                verifiedCopies.isEmpty() && persisted.lastAutoBackupRevision > 0L -> AutoBackupStatus.PENDING
                else -> persisted.autoBackupStatus
            }

            val manualPending = liveRev > 0L && liveRev > persisted.lastManualBackupRevision
            val recoveredManualStatus = when {
                liveRev == 0L && persisted.lastManualBackupAtMillis == null -> ManualBackupStatus.NEVER_EXPORTED
                manualPending ->
                    if (persisted.manualBackupStatus == ManualBackupStatus.FAILED) ManualBackupStatus.FAILED else ManualBackupStatus.PENDING
                persisted.manualBackupStatus == ManualBackupStatus.EXPORTING ||
                    persisted.manualBackupStatus == ManualBackupStatus.EXPORTED_AWAITING_AUDIT ->
                    if (persisted.lastManualBackupAtMillis != null) ManualBackupStatus.VALIDATED else ManualBackupStatus.NEVER_EXPORTED
                else -> persisted.manualBackupStatus
            }

            val reconciled = persisted.copy(
                currentRevision = liveRev,
                lastChangeReason = sqliteRev.lastChangeReason ?: persisted.lastChangeReason,
                lastChangedAtMillis = maxOf(persisted.lastChangedAtMillis, sqliteRev.lastChangedAtMillis),
                autoBackupStatus = recoveredAutoStatus,
                autoCopies = verifiedCopies,
                totalAutoBackupBytes = totalAutoBytes,
                manualBackupStatus = recoveredManualStatus,
                manualBackupPending = manualPending
            )
            persistAndPublish(reconciled)
            shouldScheduleAuto = liveRev > 0L && (recoveredAutoStatus == AutoBackupStatus.PENDING || verifiedCopies.isEmpty())
        }
        if (shouldScheduleAuto) {
            scheduleDebouncedAutoBackup()
        }
    }

    /**
     * Called on Room table invalidations, explicit Repository writes, or non-Room settings updates
     * (e.g., ADX key pairing). Only advances pending states if the committed SQLite revision grew
     * or if auto/manual pending status is out of sync with the committed revision.
     */
    suspend fun onDatabaseCommitted(reasonOverride: String? = null) = withContext(ioDispatcher) {
        var scheduleNeeded = false
        stateMutex.withLock {
            val current = _state.value
            val sqliteRev = revisionSource.readRevisionState()
            val liveRev = sqliteRev.dataRevision
            if (liveRev <= 0L && current.currentRevision <= 0L) {
                return@withLock
            }

            val revisionAdvanced = liveRev > current.currentRevision
            val autoNeedsWork = liveRev > current.lastAutoBackupRevision
            val manualNeedsWork = liveRev > current.lastManualBackupRevision

            val autoAlreadySynced = !autoNeedsWork ||
                current.autoBackupStatus == AutoBackupStatus.PENDING ||
                current.autoBackupStatus == AutoBackupStatus.RUNNING
            val manualAlreadySynced = (!manualNeedsWork && !current.manualBackupPending) ||
                (manualNeedsWork && current.manualBackupPending &&
                    (current.manualBackupStatus == ManualBackupStatus.PENDING ||
                        current.manualBackupStatus == ManualBackupStatus.EXPORTING ||
                        current.manualBackupStatus == ManualBackupStatus.EXPORTED_AWAITING_AUDIT))

            if (!revisionAdvanced && autoAlreadySynced && manualAlreadySynced) {
                return@withLock
            }

            val nextAutoStatus = when {
                !autoNeedsWork -> current.autoBackupStatus
                current.autoBackupStatus == AutoBackupStatus.RUNNING -> AutoBackupStatus.RUNNING
                else -> AutoBackupStatus.PENDING
            }

            val nextManualStatus = when {
                !manualNeedsWork -> current.manualBackupStatus
                current.manualBackupStatus == ManualBackupStatus.EXPORTING ||
                    current.manualBackupStatus == ManualBackupStatus.EXPORTED_AWAITING_AUDIT -> current.manualBackupStatus
                else -> ManualBackupStatus.PENDING
            }

            val updated = current.copy(
                currentRevision = liveRev,
                lastChangeReason = reasonOverride ?: sqliteRev.lastChangeReason ?: current.lastChangeReason,
                lastChangedAtMillis = maxOf(sqliteRev.lastChangedAtMillis, clock()),
                autoBackupStatus = nextAutoStatus,
                lastAutoBackupError = if (autoNeedsWork) null else current.lastAutoBackupError,
                manualBackupStatus = nextManualStatus,
                manualBackupPending = manualNeedsWork
            )
            persistAndPublish(updated)
            scheduleNeeded = autoNeedsWork
        }
        if (scheduleNeeded) {
            scheduleDebouncedAutoBackup()
        }
    }

    /**
     * Schedules a coalesced background auto-backup after [debounceMillis] so bursts of edits
     * do not generate excessive redundant copies.
     */
    fun scheduleDebouncedAutoBackup() {
        // WorkManager scheduling is an optimization; a scheduler failure must not escape a
        // committed financial operation or prevent the in-process fallback from running.
        runCatching { systemJobSchedulerHook?.invoke(debounceMillis) }
        debouncedAutoBackupJob?.cancel()
        debouncedAutoBackupJob = scope.launch(ioDispatcher) {
            try {
                if (debounceMillis > 0L) {
                    delay(debounceMillis)
                }
                runAutoBackupNow(triggerSource = "DEBOUNCED_AUTO")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Backup failures are recorded when possible, but must never crash the host app.
                val revision = runCatching { revisionSource.readRevisionState().dataRevision }
                    .getOrDefault(_state.value.currentRevision)
                runCatching {
                    recordAutoBackupFailure(
                        revision = revision,
                        errorMessage = "Falha inesperada no backup automático: ${error.message ?: error.javaClass.simpleName}",
                        spaceWarning = null,
                        report = null
                    )
                }
            }
        }
    }

    /**
     * Cancels a queued (not-yet-running) debounced auto-backup timer, e.g. when the user
     * explicitly starts a manual SAF export or restore.
     */
    fun cancelPendingDebouncedAutoBackup() {
        debouncedAutoBackupJob?.cancel()
        debouncedAutoBackupJob = null
    }

    /**
     * Executes an internal offline auto-backup immediately under [autoBackupRunMutex], writes to
     * `filesDir/vexfin_auto_backups/`, runs full isolated audit on the actual written file,
     * applies safe 5-copy retention, and updates ONLY auto-backup state (NEVER clearing manual pending).
     */
    suspend fun runAutoBackupNow(triggerSource: String = "AUTO"): BackupAuditReport? = withContext(ioDispatcher) {
        autoBackupRunMutex.withLock {
            val revBeforeStart = revisionSource.readRevisionState().dataRevision
            if (revBeforeStart <= 0L) {
                return@withLock null
            }

        val snapshotState = stateMutex.withLock { _state.value }
        val hasValidCopy = snapshotState.autoCopies.any {
            File(filesDir, it.relativePath).let { f -> f.exists() && f.isFile }
        }
        if (revBeforeStart <= snapshotState.lastAutoBackupRevision &&
            snapshotState.autoBackupStatus == AutoBackupStatus.VALIDATED &&
            hasValidCopy
        ) {
            return@withLock snapshotState.lastAutoAuditReport
        }

        // Transition AutoBackupStatus -> RUNNING (NEVER alter manualBackupPending / manualBackupStatus)
        stateMutex.withLock {
            val cur = _state.value
            val latestRev = maxOf(cur.currentRevision, revBeforeStart)
            persistAndPublish(
                cur.copy(
                    currentRevision = latestRev,
                    autoBackupStatus = AutoBackupStatus.RUNNING,
                    lastAutoBackupError = null
                )
            )
        }

        // Ensure private directory & check available disk space BEFORE writing anything
        if (!autoBackupsDir.exists() && !autoBackupsDir.mkdirs()) {
            val errMsg = "Não foi possível criar diretório interno de backup automático."
            recordAutoBackupFailure(revBeforeStart, errMsg, spaceWarning = errMsg, report = null)
            return@withLock null
        }

        val lastKnownSize = _state.value.autoCopies.firstOrNull()?.sizeBytes ?: 0L
        val requiredFree = maxOf(lastKnownSize * 2L, minRequiredFreeBytes)
        val usableBytes = try {
            usableSpaceProvider(autoBackupsDir)
        } catch (_: Throwable) {
            Long.MAX_VALUE
        }
        if (usableBytes < requiredFree) {
            val mbNeeded = (requiredFree / (1024L * 1024L)).coerceAtLeast(1L)
            val spaceMsg = "Espaço insuficiente no dispositivo para gerar novo backup automático (necessário ~${mbNeeded} MB livres). Cópias anteriores válidas foram preservadas."
            recordAutoBackupFailure(revBeforeStart, spaceMsg, spaceWarning = spaceMsg, report = null)
            return@withLock null
        }

        // Capture consistent snapshot (14 tables + attachments + SQLite revision) and write atomically
        var plannedTargetFile: File? = null
        val writeResult = backupManager.captureAndWritePrivateSnapshot { prepared ->
            val file = resolveUniqueAutoBackupFile(prepared.snapshotRevision, clock())
            plannedTargetFile = file
            file
        }

        when (writeResult) {
            is PrivateBackupSnapshotWriteResult.Busy -> {
                // Another backup/restore holds Mutex -> revert back to PENDING cleanly without marking FAILED
                stateMutex.withLock {
                    val cur = _state.value
                    persistAndPublish(cur.copy(autoBackupStatus = AutoBackupStatus.PENDING))
                }
                scheduleDebouncedAutoBackup()
                return@withLock null
            }
            is PrivateBackupSnapshotWriteResult.Error -> {
                plannedTargetFile?.let { if (it.exists()) it.delete() }
                recordAutoBackupFailure(
                    revision = revBeforeStart,
                    errorMessage = writeResult.message,
                    spaceWarning = null,
                    report = null
                )
                return@withLock null
            }
            is PrivateBackupSnapshotWriteResult.Written -> {
                val writtenFile = writeResult.file
                val prepared = writeResult.prepared
                val revAfterWrite = revisionSource.readRevisionState().dataRevision
                val copyId = "AUTO-REV${prepared.snapshotRevision}-${UUID.randomUUID().toString().take(6).uppercase()}"

                // Mandatory full isolated audit reading the actual written file on disk
                val auditReport = try {
                    VexFinBackupAuditor.auditFile(
                        file = writtenFile,
                        backupType = BackupCopyKind.AUTO_INTERNAL,
                        copyId = copyId,
                        expectedArchiveSha256 = prepared.archiveSha256,
                        expectedRootSha256 = prepared.rootSha256,
                        expectedSizeBytes = prepared.sizeBytes,
                        expectedSnapshotCounts = prepared.manifest.recordCounts,
                        revisionAtStart = prepared.snapshotRevision,
                        revisionAtFinish = revAfterWrite,
                        executedAtMillis = clock(),
                        skippedStepsForTest = skippedAuditStepsForTest()
                    )
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    writtenFile.delete()
                    recordAutoBackupFailure(
                        revision = prepared.snapshotRevision,
                        errorMessage = "Falha inesperada ao auditar backup automático: ${t.message ?: "erro"}",
                        spaceWarning = null,
                        report = null
                    )
                    return@withLock null
                }

                val auditAccepted = auditReport.overallStatus == BackupAuditOverallStatus.APPROVED ||
                    auditReport.overallStatus == BackupAuditOverallStatus.APPROVED_WITH_WARNINGS

                if (!auditAccepted) {
                    // Never keep an invalid/un-audited copy as valid; never delete older valid copies!
                    writtenFile.delete()
                    recordAutoBackupFailure(
                        revision = prepared.snapshotRevision,
                        errorMessage = auditReport.summaryMessage,
                        spaceWarning = null,
                        report = auditReport
                    )
                    return@withLock auditReport
                }

                // New auto copy is validated! Register it FIRST, then safely prune > maxAutoCopies.
                val relativePath = "$AUTO_BACKUPS_DIR_NAME/${writtenFile.name}"
                val newCopyMeta = AutoBackupCopyMetadata(
                    copyId = copyId,
                    fileName = writtenFile.name,
                    relativePath = relativePath,
                    revision = prepared.snapshotRevision,
                    createdAtMillis = auditReport.executedAtMillis,
                    sizeBytes = writtenFile.length(),
                    archiveSha256 = auditReport.archiveSha256,
                    rootSha256 = auditReport.rootSha256,
                    totalRecords = auditReport.totalRecords,
                    attachmentCount = auditReport.attachmentCount,
                    auditId = auditReport.auditId,
                    auditStatus = auditReport.overallStatus
                )

                var needFollowUpRun = false
                stateMutex.withLock {
                    val cur = _state.value
                    val latestRev = maxOf(
                        cur.currentRevision,
                        revAfterWrite,
                        revisionSource.readRevisionState().dataRevision
                    )
                    val allValidCopies = (listOf(newCopyMeta) + cur.autoCopies)
                        .distinctBy { it.copyId }
                    val keptCopies = allValidCopies.take(maxAutoCopies)
                    val evictedCopies = allValidCopies.drop(maxAutoCopies)

                    // Delete evicted older copies ONLY AFTER new valid copy is safely in `keptCopies`
                    evictedCopies.forEach { old ->
                        if (old.copyId != newCopyMeta.copyId) {
                            runCatching { File(filesDir, old.relativePath).delete() }
                        }
                    }

                    val stillHasNewerChanges = latestRev > prepared.snapshotRevision
                    needFollowUpRun = stillHasNewerChanges

                    // FUNDAMENTAL RULE CHECK: Manual pending is NEVER cleared by auto-backup!
                    val manualStillPending = latestRev > cur.lastManualBackupRevision && latestRev > 0L
                    val nextManualStatus = when {
                        manualStillPending &&
                            cur.manualBackupStatus != ManualBackupStatus.EXPORTING &&
                            cur.manualBackupStatus != ManualBackupStatus.EXPORTED_AWAITING_AUDIT ->
                            if (cur.manualBackupStatus == ManualBackupStatus.FAILED) ManualBackupStatus.FAILED else ManualBackupStatus.PENDING
                        else -> cur.manualBackupStatus
                    }

                    val historyEntry = BackupHistoryEntry(
                        entryId = "HIST-${UUID.randomUUID().toString().take(8).uppercase()}",
                        timestampMillis = auditReport.executedAtMillis,
                        kind = BackupHistoryKind.AUTO_BACKUP,
                        revision = prepared.snapshotRevision,
                        fileName = writtenFile.name,
                        sizeBytes = newCopyMeta.sizeBytes,
                        archiveSha256Short = auditReport.archiveSha256.take(12).uppercase(),
                        auditStatus = auditReport.overallStatus,
                        auditId = auditReport.auditId,
                        summary = if (stillHasNewerChanges) {
                            "Cópia automática validada (rev. ${prepared.snapshotRevision}); alterações posteriores já agendadas ($triggerSource)."
                        } else {
                            "Backup automático validado e auditado (${auditReport.totalRecords} registros, rev. ${prepared.snapshotRevision})."
                        },
                        manualPendingAfterEvent = manualStillPending
                    )

                    val updated = cur.copy(
                        currentRevision = latestRev,
                        autoBackupStatus = if (stillHasNewerChanges) AutoBackupStatus.PENDING else AutoBackupStatus.VALIDATED,
                        lastAutoBackupRevision = prepared.snapshotRevision,
                        lastAutoBackupAtMillis = auditReport.executedAtMillis,
                        lastAutoBackupCopyId = copyId,
                        lastAutoBackupAuditStatus = auditReport.overallStatus,
                        lastAutoBackupError = null,
                        manualBackupStatus = nextManualStatus,
                        manualBackupPending = manualStillPending,
                        autoCopies = keptCopies,
                        totalAutoBackupBytes = keptCopies.sumOf { it.sizeBytes },
                        lastAutoAuditReport = auditReport,
                        auditReports = listOf(auditReport) + cur.auditReports,
                        history = listOf(historyEntry) + cur.history,
                        storageSpaceWarning = null
                    )
                    persistAndPublish(updated)
                }

                if (needFollowUpRun) {
                    scheduleDebouncedAutoBackup()
                }
                return@withLock auditReport
            }
        }
    }
    }

    // =========================================================================
    // MANUAL ".vexfin" BACKUP INDEPENDENT LIFECYCLE (Phase 3 & 5)
    // =========================================================================

    suspend fun onManualExportStarted(suggestedFileName: String? = null) = withContext(ioDispatcher) {
        stateMutex.withLock {
            val cur = _state.value
            persistAndPublish(
                cur.copy(
                    manualBackupStatus = ManualBackupStatus.EXPORTING,
                    lastManualBackupError = null
                )
            )
        }
    }

    suspend fun onManualExportCancelled() = withContext(ioDispatcher) {
        stateMutex.withLock {
            val cur = _state.value
            val liveRev = maxOf(cur.currentRevision, revisionSource.readRevisionState().dataRevision)
            val stillPending = liveRev > 0L && liveRev > cur.lastManualBackupRevision
            val restoredStatus = when {
                stillPending -> ManualBackupStatus.PENDING
                cur.lastManualBackupAtMillis != null && cur.lastManualBackupRevision == liveRev -> ManualBackupStatus.VALIDATED
                else -> ManualBackupStatus.NEVER_EXPORTED
            }
            persistAndPublish(
                cur.copy(
                    currentRevision = liveRev,
                    manualBackupStatus = restoredStatus,
                    manualBackupPending = stillPending
                )
            )
        }
    }

    suspend fun onManualExportFailedBeforeWrite(errorMessage: String) = withContext(ioDispatcher) {
        stateMutex.withLock {
            val cur = _state.value
            val liveRev = maxOf(cur.currentRevision, revisionSource.readRevisionState().dataRevision)
            val stillPending = liveRev > 0L && liveRev > cur.lastManualBackupRevision
            val now = clock()
            val entry = BackupHistoryEntry(
                entryId = "HIST-${UUID.randomUUID().toString().take(8).uppercase()}",
                timestampMillis = now,
                kind = BackupHistoryKind.MANUAL_EXPORT,
                revision = liveRev,
                fileName = cur.lastManualBackupFileName,
                summary = "Falha na exportação manual .vexfin: $errorMessage",
                manualPendingAfterEvent = stillPending
            )
            persistAndPublish(
                cur.copy(
                    currentRevision = liveRev,
                    manualBackupStatus = ManualBackupStatus.FAILED,
                    manualBackupPending = stillPending,
                    lastManualBackupError = errorMessage,
                    history = listOf(entry) + cur.history
                )
            )
        }
    }

    suspend fun onManualExportWrittenAwaitingAudit(fileName: String) = withContext(ioDispatcher) {
        stateMutex.withLock {
            val cur = _state.value
            persistAndPublish(
                cur.copy(
                    manualBackupStatus = ManualBackupStatus.EXPORTED_AWAITING_AUDIT,
                    lastManualBackupFileName = fileName,
                    lastManualBackupError = null
                )
            )
        }
    }

    /**
     * Step 10-12 of Phase 3: Reopens the actual SAF-written ".vexfin" stream, executes the complete
     * isolated [VexFinBackupAuditor], verifies all 6 Phase 3.4 clearing conditions, and clears
     * `manualBackupPending` ONLY if write + reopen + SHA-256 + audit + zero concurrent drift hold.
     */
    suspend fun auditAndFinalizeManualExport(
        reopenedStream: InputStream?,
        actualWrittenSizeBytes: Long?,
        fileName: String,
        preparedSnapshot: VexFinPreparedExport.Ready
    ): ManualExportAuditOutcome = withContext(ioDispatcher) {
        val copyId = "MAN-REV${preparedSnapshot.snapshotRevision}-${UUID.randomUUID().toString().take(6).uppercase()}"
        val now = clock()
        val revAfterWrite = revisionSource.readRevisionState().dataRevision

        if (reopenedStream == null) {
            val msg = "Não foi possível reabrir o arquivo '.vexfin' gravado para auditoria obrigatória."
            recordManualAuditFailure(
                revision = preparedSnapshot.snapshotRevision,
                fileName = fileName,
                errorMessage = msg,
                report = null
            )
            return@withContext ManualExportAuditOutcome.Failed(msg, null)
        }

        val auditReport = try {
            reopenedStream.use { stream ->
                VexFinBackupAuditor.auditStream(
                    inputStream = stream,
                    fileName = fileName,
                    actualWrittenSizeBytes = actualWrittenSizeBytes,
                    backupType = BackupCopyKind.MANUAL_VEXFIN,
                    copyId = copyId,
                    expectedArchiveSha256 = preparedSnapshot.archiveSha256,
                    expectedRootSha256 = preparedSnapshot.rootSha256,
                    expectedSizeBytes = preparedSnapshot.sizeBytes,
                    expectedSnapshotCounts = preparedSnapshot.manifest.recordCounts,
                    revisionAtStart = preparedSnapshot.snapshotRevision,
                    revisionAtFinish = revAfterWrite,
                    executedAtMillis = now,
                    skippedStepsForTest = skippedAuditStepsForTest()
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val msg = "Erro ao auditar arquivo '.vexfin' exportado: ${t.message ?: "falha de leitura"}"
            recordManualAuditFailure(
                revision = preparedSnapshot.snapshotRevision,
                fileName = fileName,
                errorMessage = msg,
                report = null
            )
            return@withContext ManualExportAuditOutcome.Failed(msg, null)
        }

        val allMandatoryExecuted = auditReport.checks.none { it.mandatory && !it.executed }
        val auditApproved = allMandatoryExecuted && (
            auditReport.overallStatus == BackupAuditOverallStatus.APPROVED ||
                auditReport.overallStatus == BackupAuditOverallStatus.APPROVED_WITH_WARNINGS
            )

        if (!auditApproved) {
            recordManualAuditFailure(
                revision = preparedSnapshot.snapshotRevision,
                fileName = fileName,
                errorMessage = auditReport.summaryMessage,
                report = auditReport
            )
            return@withContext ManualExportAuditOutcome.Failed(auditReport.summaryMessage, auditReport)
        }

        // Check condition 6 (Phase 3.4 & 3.5): Did any new mutation occur after snapshotRevision?
        var pendingDueToConcurrentEdit = false
        stateMutex.withLock {
            val cur = _state.value
            val latestRev = maxOf(
                cur.currentRevision,
                revAfterWrite,
                revisionSource.readRevisionState().dataRevision
            )
            val hasPostExportChanges = latestRev > preparedSnapshot.snapshotRevision
            pendingDueToConcurrentEdit = hasPostExportChanges

            val nextManualStatus = if (hasPostExportChanges) {
                ManualBackupStatus.PENDING
            } else {
                ManualBackupStatus.VALIDATED
            }

            val historyEntry = BackupHistoryEntry(
                entryId = "HIST-${UUID.randomUUID().toString().take(8).uppercase()}",
                timestampMillis = auditReport.executedAtMillis,
                kind = BackupHistoryKind.MANUAL_EXPORT,
                revision = preparedSnapshot.snapshotRevision,
                fileName = fileName,
                sizeBytes = auditReport.archiveSizeBytes,
                archiveSha256Short = auditReport.archiveSha256.take(12).uppercase(),
                auditStatus = auditReport.overallStatus,
                auditId = auditReport.auditId,
                summary = if (hasPostExportChanges) {
                    "Exportação manual '.vexfin' auditada (rev. ${preparedSnapshot.snapshotRevision}), mas novas alterações ocorreram (rev. $latestRev) — pendência mantida."
                } else {
                    "Backup manual '.vexfin' exportado, reaberto e auditado com aprovação (rev. ${preparedSnapshot.snapshotRevision})."
                },
                manualPendingAfterEvent = hasPostExportChanges
            )

            persistAndPublish(
                cur.copy(
                    currentRevision = latestRev,
                    manualBackupStatus = nextManualStatus,
                    manualBackupPending = hasPostExportChanges,
                    lastManualBackupRevision = preparedSnapshot.snapshotRevision,
                    lastManualBackupAtMillis = auditReport.executedAtMillis,
                    lastManualBackupFileName = fileName,
                    lastManualBackupCopyId = copyId,
                    lastManualBackupAuditStatus = auditReport.overallStatus,
                    lastManualBackupError = null,
                    lastManualAuditReport = auditReport,
                    auditReports = listOf(auditReport) + cur.auditReports,
                    history = listOf(historyEntry) + cur.history
                )
            )
        }

        ManualExportAuditOutcome.Passed(
            report = auditReport,
            pendingDueToConcurrentMutation = pendingDueToConcurrentEdit
        )
    }

    // =========================================================================
    // POST-RESTORE STATE BEHAVIOR (Cuidado #4)
    // =========================================================================

    /**
     * Invoked strictly AFTER [VexFinBackupManager] finishes committing a validated restore.
     *
     * Rules:
     * - Reads the new post-restore SQLite revision (`RESTORE_COMPLETED`).
     * - Marks auto-backup as [AutoBackupStatus.PENDING] (prior internal auto-copies remain intact
     *   under retention, and a fresh auto-backup of the restored state is scheduled).
     * - Marks manual backup as [ManualBackupStatus.PENDING] with `manualBackupPending = true` so
     *   the user explicitly knows the newly restored device state hasn't been manually exported yet.
     */
    suspend fun onRestoreCompleted(restoredManifest: VexFinBackupManifest) = withContext(ioDispatcher) {
        val now = clock()
        stateMutex.withLock {
            val cur = _state.value
            val liveRev = maxOf(cur.currentRevision + 1L, revisionSource.readRevisionState().dataRevision)
            val entry = BackupHistoryEntry(
                entryId = "HIST-${UUID.randomUUID().toString().take(8).uppercase()}",
                timestampMillis = now,
                kind = BackupHistoryKind.RESTORE,
                revision = liveRev,
                fileName = null,
                sizeBytes = null,
                archiveSha256Short = null,
                auditStatus = null,
                auditId = null,
                summary = "Restauração concluída (${restoredManifest.recordCounts.totalRecords} registros, rev. $liveRev). Backup automático reagendado.",
                manualPendingAfterEvent = true
            )
            persistAndPublish(
                cur.copy(
                    currentRevision = liveRev,
                    lastChangeReason = "RESTORE_COMPLETED",
                    lastChangedAtMillis = now,
                    autoBackupStatus = AutoBackupStatus.PENDING,
                    lastAutoBackupError = null,
                    manualBackupStatus = ManualBackupStatus.PENDING,
                    manualBackupPending = true,
                    lastManualBackupError = null,
                    lastRestoredAtMillis = now,
                    history = listOf(entry) + cur.history
                )
            )
        }
        scheduleDebouncedAutoBackup()
    }

    /**
     * Restores an internal valid auto-backup copy by delegating straight to [VexFinBackupManager.restoreFromFile],
     * preserving fail-closed occupancy confirmation and mandatory safety backup rules.
     */
    fun resolveAutoBackupFileForCopy(copy: AutoBackupCopyMetadata): File? {
        val f = File(filesDir, copy.relativePath)
        return f.takeIf { it.exists() && it.isFile }
    }

    // =========================================================================
    // INTERNAL STATE HELPERS
    // =========================================================================

    private suspend fun recordAutoBackupFailure(
        revision: Long,
        errorMessage: String,
        spaceWarning: String?,
        report: BackupAuditReport?
    ) {
        val now = clock()
        stateMutex.withLock {
            val cur = _state.value
            val liveRev = maxOf(cur.currentRevision, revision, revisionSource.readRevisionState().dataRevision)
            val manualPending = liveRev > 0L && liveRev > cur.lastManualBackupRevision
            val entry = BackupHistoryEntry(
                entryId = "HIST-${UUID.randomUUID().toString().take(8).uppercase()}",
                timestampMillis = now,
                kind = if (report != null) BackupHistoryKind.AUDIT_FAILURE else BackupHistoryKind.AUTO_BACKUP,
                revision = revision,
                fileName = report?.fileName,
                sizeBytes = report?.archiveSizeBytes,
                archiveSha256Short = report?.archiveSha256?.takeIf { it.isNotBlank() }?.take(12)?.uppercase(),
                auditStatus = report?.overallStatus,
                auditId = report?.auditId,
                summary = "Falha no backup automático: $errorMessage",
                manualPendingAfterEvent = manualPending
            )
            persistAndPublish(
                cur.copy(
                    currentRevision = liveRev,
                    autoBackupStatus = AutoBackupStatus.FAILED,
                    lastAutoBackupAuditStatus = report?.overallStatus ?: cur.lastAutoBackupAuditStatus,
                    lastAutoBackupError = errorMessage,
                    lastAutoAuditReport = report ?: cur.lastAutoAuditReport,
                    auditReports = if (report != null) listOf(report) + cur.auditReports else cur.auditReports,
                    history = listOf(entry) + cur.history,
                    storageSpaceWarning = spaceWarning ?: cur.storageSpaceWarning
                )
            )
        }
    }

    private suspend fun recordManualAuditFailure(
        revision: Long,
        fileName: String,
        errorMessage: String,
        report: BackupAuditReport?
    ) {
        val now = clock()
        stateMutex.withLock {
            val cur = _state.value
            val liveRev = maxOf(cur.currentRevision, revision, revisionSource.readRevisionState().dataRevision)
            val manualPending = liveRev > 0L && liveRev > cur.lastManualBackupRevision
            val entry = BackupHistoryEntry(
                entryId = "HIST-${UUID.randomUUID().toString().take(8).uppercase()}",
                timestampMillis = now,
                kind = if (report != null) BackupHistoryKind.AUDIT_FAILURE else BackupHistoryKind.MANUAL_EXPORT,
                revision = revision,
                fileName = fileName,
                sizeBytes = report?.archiveSizeBytes,
                archiveSha256Short = report?.archiveSha256?.takeIf { it.isNotBlank() }?.take(12)?.uppercase(),
                auditStatus = report?.overallStatus,
                auditId = report?.auditId,
                summary = "Falha na auditoria do backup manual '.vexfin': $errorMessage",
                manualPendingAfterEvent = manualPending
            )
            persistAndPublish(
                cur.copy(
                    currentRevision = liveRev,
                    manualBackupStatus = ManualBackupStatus.FAILED,
                    manualBackupPending = manualPending,
                    lastManualBackupAuditStatus = report?.overallStatus ?: cur.lastManualBackupAuditStatus,
                    lastManualBackupError = errorMessage,
                    lastManualAuditReport = report ?: cur.lastManualAuditReport,
                    auditReports = if (report != null) listOf(report) + cur.auditReports else cur.auditReports,
                    history = listOf(entry) + cur.history
                )
            )
        }
    }

    private fun persistAndPublish(next: VexFinBackupControlState) {
        controlStore.save(next)
        _state.value = next
    }

    private fun resolveUniqueAutoBackupFile(revision: Long, timestampMillis: Long): File {
        val stamp = VexFinBackupManager.formatTimestamp(timestampMillis)
        val primary = File(autoBackupsDir, "vexfin_auto_${stamp}_rev$revision${VexFinBackupContract.FILE_EXTENSION}")
        if (!primary.exists()) return primary
        return File(
            autoBackupsDir,
            "vexfin_auto_${stamp}_rev${revision}_${UUID.randomUUID().toString().take(5)}${VexFinBackupContract.FILE_EXTENSION}"
        )
    }

    companion object {
        const val AUTO_BACKUPS_DIR_NAME = "vexfin_auto_backups"
        const val DEFAULT_DEBOUNCE_MILLIS = 2_500L
        const val DEFAULT_MAX_AUTO_COPIES = 5
        const val DEFAULT_MIN_FREE_BYTES = 4L * 1024L * 1024L
    }
}

sealed class ManualExportAuditOutcome {
    data class Passed(
        val report: BackupAuditReport,
        val pendingDueToConcurrentMutation: Boolean
    ) : ManualExportAuditOutcome()

    data class Failed(
        val message: String,
        val report: BackupAuditReport?
    ) : ManualExportAuditOutcome()
}
