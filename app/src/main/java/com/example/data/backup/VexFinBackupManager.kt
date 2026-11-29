package com.example.data.backup

import android.content.Context
import androidx.room.withTransaction
import com.example.data.local.AdxAttachmentEntity
import com.example.data.local.RoomSqliteRevisionSource
import com.example.data.local.VexFinBackupDao
import com.example.data.local.VexFinDatabase
import com.example.data.local.VexFinRevisionSource
import com.example.domain.backup.DatabaseOccupancyCounts
import com.example.domain.backup.DatabaseOccupancyResult
import com.example.domain.backup.VexFinBackupCodec
import com.example.domain.backup.VexFinBackupContract
import com.example.domain.backup.VexFinBackupEncodeResult
import com.example.domain.backup.VexFinBackupExportOutcome
import com.example.domain.backup.VexFinBackupManifest
import com.example.domain.backup.VexFinBackupPayload
import com.example.domain.backup.VexFinBackupPublicAdxPairing
import com.example.domain.backup.VexFinBackupRestoreOutcome
import com.example.domain.backup.VexFinBackupValidationResult
import com.example.domain.backup.VexFinParsedBackup
import com.example.integration.adx.AdxCryptoSecurity
import com.example.integration.adx.AdxKeyTrustStore
import com.example.integration.adx.AdxProtocolConstants
import com.example.integration.adx.AndroidKeystoreAdxTrustStore
import com.example.integration.adx.InMemoryAdxKeyTrustStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.TimeZone
import java.util.UUID

/**
 * Abstraction over Room's [androidx.room.withTransaction] so the backup engine runs against
 * real Room SQLite transactions in production and deterministic transactional fakes on pure JVM.
 */
interface VexFinTransactionRunner {
    suspend fun <R> runInTransaction(block: suspend () -> R): R
}

/**
 * Result of generating a validated full backup snapshot before SAF/file writing.
 */
sealed class VexFinPreparedExport {
    data class Ready(
        val fileName: String,
        val archiveBytes: ByteArray,
        val sizeBytes: Long,
        val archiveSha256: String,
        val rootSha256: String,
        val manifest: VexFinBackupManifest,
        val snapshotRevision: Long = 0L
    ) : VexFinPreparedExport()

    data class Error(
        val message: String,
        val details: List<String> = emptyList()
    ) : VexFinPreparedExport()
}

sealed class PrivateBackupSnapshotWriteResult {
    data class Written(
        val file: File,
        val prepared: VexFinPreparedExport.Ready
    ) : PrivateBackupSnapshotWriteResult()

    data object Busy : PrivateBackupSnapshotWriteResult()

    data class Error(
        val message: String,
        val details: List<String> = emptyList()
    ) : PrivateBackupSnapshotWriteResult()
}

/**
 * Result of creating and validating an automatic on-device safety backup before overwrite.
 */
sealed class SafetyBackupResult {
    data class Verified(
        val file: File,
        val archiveSha256: String,
        val rootSha256: String,
        val manifest: VexFinBackupManifest
    ) : SafetyBackupResult()

    data class Failed(
        val reason: String,
        val details: List<String> = emptyList()
    ) : SafetyBackupResult()
}

/**
 * Result of checking/executing pending attachment promotion recovery after an unexpected crash.
 */
sealed class PendingRestoreRecoveryResult {
    data object NonePending : PendingRestoreRecoveryResult()
    data class CleanedAbortedStaging(val token: String) : PendingRestoreRecoveryResult()
    data class PromotedPendingAttachments(val token: String, val attachmentCount: Int) : PendingRestoreRecoveryResult()
    data class RolledBackToSafetyBackup(val token: String, val safetyBackupPath: String) : PendingRestoreRecoveryResult()
    data class Failed(val reason: String) : PendingRestoreRecoveryResult()
}

/**
 * Coordinates the filesystem promotion of staged attachment binaries into the live directory
 * AFTER Room commits, while preserving previous attachments until verification completes.
 *
 * SQLite transactions do NOT protect physical files on disk; this coordinator handles the
 * filesystem phase explicitly and supports deterministic failure injection in tests.
 */
interface VexFinAttachmentPromoter {
    fun promote(
        stagingDir: File,
        liveAttachmentsDir: File,
        backupPrevDir: File,
        expectedAttachments: List<AdxAttachmentEntity>
    )
}

/**
 * Default production filesystem promoter with preservation of previous attachments
 * and post-promotion size + SHA-256 verification.
 */
object DefaultVexFinAttachmentPromoter : VexFinAttachmentPromoter {
    override fun promote(
        stagingDir: File,
        liveAttachmentsDir: File,
        backupPrevDir: File,
        expectedAttachments: List<AdxAttachmentEntity>
    ) {
        if (backupPrevDir.exists()) {
            backupPrevDir.deleteRecursively()
        }
        backupPrevDir.parentFile?.mkdirs()

        // Step 1: Preserve previous live attachments directory intact before swapping.
        if (liveAttachmentsDir.exists()) {
            moveDirectorySafely(liveAttachmentsDir, backupPrevDir)
        }

        // Step 2: Promote validated staging directory to live attachments directory.
        if (expectedAttachments.isEmpty()) {
            if (!liveAttachmentsDir.exists() && !liveAttachmentsDir.mkdirs()) {
                throw IOException("Não foi possível recriar diretório de anexos '${liveAttachmentsDir.absolutePath}'.")
            }
        } else {
            if (!stagingDir.exists()) {
                throw IOException("Diretório de staging de anexos não encontrado: '${stagingDir.absolutePath}'.")
            }
            moveDirectorySafely(stagingDir, liveAttachmentsDir)
        }

        // Step 3: Verify every promoted attachment exists at its final localPrivatePath with valid size & SHA-256.
        for (att in expectedAttachments) {
            val promotedFile = File(att.localPrivatePath)
            if (!promotedFile.exists() || !promotedFile.isFile) {
                throw IOException("Anexo promovido ausente no destino final: '${att.attachmentId}'.")
            }
            if (promotedFile.length() != att.sizeBytes) {
                throw IOException(
                    "Tamanho do anexo promovido '${att.attachmentId}' (${promotedFile.length()}) diverge do esperado (${att.sizeBytes})."
                )
            }
            val actualSha = VexFinBackupManager.computeFileSha256Streaming(promotedFile)
            if (!actualSha.equals(att.sha256, ignoreCase = true)) {
                throw IOException("SHA-256 do anexo promovido '${att.attachmentId}' não confere após promoção.")
            }
        }
    }

    internal fun moveDirectorySafely(source: File, target: File) {
        target.parentFile?.mkdirs()
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE
            )
            return
        } catch (_: Exception) {
            // Fallback for filesystems that do not support ATOMIC_MOVE across directories
        }
        if (source.renameTo(target)) {
            return
        }
        copyDirectoryRecursively(source, target)
        if (!source.deleteRecursively()) {
            throw IOException("Falha ao remover diretório temporário após cópia: '${source.absolutePath}'.")
        }
    }

    private fun copyDirectoryRecursively(source: File, target: File) {
        if (source.isDirectory) {
            if (!target.exists() && !target.mkdirs()) {
                throw IOException("Não foi possível criar diretório '${target.absolutePath}'.")
            }
            source.listFiles()?.forEach { child ->
                copyDirectoryRecursively(child, File(target, child.name))
            }
        } else {
            target.parentFile?.mkdirs()
            FileInputStream(source).use { fis ->
                FileOutputStream(target).use { fos ->
                    val buffer = ByteArray(VexFinBackupManager.IO_BUFFER_SIZE)
                    while (true) {
                        val read = fis.read(buffer)
                        if (read <= 0) break
                        fos.write(buffer, 0, read)
                    }
                    fos.flush()
                    fos.fd.sync()
                }
            }
        }
    }
}

/**
 * Core transactional backup, fail-closed occupancy detection, automatic safety backup,
 * full-database Room v3 restore, and two-phase physical attachment coordinator for VexFin.
 *
 * Guarantees:
 * - Single-writer concurrency protection via [Mutex] (rejects overlapping operations immediately).
 * - All disk/database/crypto work executes off the main thread on [ioDispatcher].
 * - Zero database modifications during export or failed validations.
 * - Mandatory fsync'd & re-validated safety backup in `filesDir/vexfin_safety_backups/`
 *   BEFORE any DELETE on an occupied database.
 * - Full-database replacement inside a single Room `withTransaction` using `OnConflictStrategy.ABORT`
 *   and pre-commit 14-table count verification.
 * - Explicit two-phase staging, persistent recovery journal, and coordinated rollback for physical
 *   attachments (independent of SQLite transactions).
 */
class VexFinBackupManager(
    private val backupDao: VexFinBackupDao,
    private val transactionRunner: VexFinTransactionRunner,
    private val filesDir: File,
    private val appVersion: String = DEFAULT_APP_VERSION,
    private val adxTrustStore: AdxKeyTrustStore? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val attachmentPromoter: VexFinAttachmentPromoter = DefaultVexFinAttachmentPromoter,
    private val safetyBackupOverride: (suspend () -> SafetyBackupResult)? = null,
    private val revisionSource: VexFinRevisionSource? = null
) {

    private val operationMutex = Mutex()

    private val liveAttachmentsDir: File
        get() = File(filesDir, ATTACHMENTS_DIR_NAME)

    private val safetyBackupsDir: File
        get() = File(filesDir, SAFETY_BACKUPS_DIR_NAME)

    private val stagingRootDir: File
        get() = File(filesDir, RESTORE_STAGING_DIR_NAME)

    private val prevAttachmentsRootDir: File
        get() = File(filesDir, RESTORE_PREV_ATTACHMENTS_DIR_NAME)

    private val recoveryJournalFile: File
        get() = File(filesDir, RECOVERY_JOURNAL_FILE_NAME)

    /**
     * Exposes current lock status for diagnostics/UI throttling without touching the DB.
     */
    fun isOperationInProgress(): Boolean = operationMutex.isLocked

    /**
     * Lists existing verified safety backups on disk (newest first), without deleting anything.
     */
    suspend fun listSafetyBackups(): List<File> = withContext(ioDispatcher) {
        if (!safetyBackupsDir.exists() || !safetyBackupsDir.isDirectory) {
            emptyList()
        } else {
            safetyBackupsDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(VexFinBackupContract.FILE_EXTENSION) }
                ?.sortedByDescending { it.lastModified() }
                ?: emptyList()
        }
    }

    // =========================================================================
    // 1. FAIL-CLOSED OCCUPANCY INSPECTION
    // =========================================================================

    /**
     * Inspects database occupancy across all relevant tables inside a consistent read transaction.
     *
     * Rules:
     * - Occupied if ANY real financial record, demo record (`isDemoData = 1`), ADX record,
     *   non-demo audit log, or custom category (`isCustom = 1`) exists.
     * - Structural default categories (`isCustom = 0`) and isolated preferences do NOT count.
     * - Fail-closed: ANY exception returns [DatabaseOccupancyResult.QueryFailure] and NEVER Empty.
     */
    suspend fun inspectDatabaseOccupancy(): DatabaseOccupancyResult = withContext(ioDispatcher) {
        inspectOccupancyInternal()
    }

    private suspend fun inspectOccupancyInternal(): DatabaseOccupancyResult {
        return try {
            val counts = transactionRunner.runInTransaction {
                val realAccounts = backupDao.countRealAccounts()
                val demoAccounts = backupDao.countDemoAccounts()
                val customCategories = backupDao.countCustomCategories()
                val structuralDefaultCategories = backupDao.countStructuralDefaultCategories()
                val realTransactions = backupDao.countRealTransactions()
                val demoTransactions = backupDao.countDemoTransactions()
                val realVehicles = backupDao.countRealVehicles()
                val demoVehicles = backupDao.countDemoVehicles()
                val realVehicleEvents = backupDao.countRealVehicleEvents()
                val demoVehicleEvents = backupDao.countDemoVehicleEvents()
                val realReimbursements = backupDao.countRealReimbursements()
                val demoReimbursements = backupDao.countDemoReimbursements()
                val financialPeriods = backupDao.countFinancialPeriods()
                val nonDemoAuditLogs = backupDao.countNonDemoAuditLogs()
                val adxRecords = backupDao.countAdxImportLogs() +
                    backupDao.countAdxPackageHistory() +
                    backupDao.countAdxEntityMappings() +
                    backupDao.countAdxConflicts() +
                    backupDao.countAdxReceiptHistory() +
                    backupDao.countAdxAttachments()

                val allCounts = listOf(
                    realAccounts, demoAccounts, customCategories, structuralDefaultCategories,
                    realTransactions, demoTransactions, realVehicles, demoVehicles,
                    realVehicleEvents, demoVehicleEvents, realReimbursements, demoReimbursements,
                    financialPeriods, nonDemoAuditLogs, adxRecords
                )
                if (allCounts.any { it < 0 }) {
                    throw IllegalStateException("Contagem negativa retornada pela consulta de ocupação do banco.")
                }

                DatabaseOccupancyCounts(
                    realAccountsCount = realAccounts,
                    demoAccountsCount = demoAccounts,
                    customCategoriesCount = customCategories,
                    realTransactionsCount = realTransactions,
                    demoTransactionsCount = demoTransactions,
                    realVehiclesCount = realVehicles,
                    demoVehiclesCount = demoVehicles,
                    realVehicleEventsCount = realVehicleEvents,
                    demoVehicleEventsCount = demoVehicleEvents,
                    realReimbursementsCount = realReimbursements,
                    demoReimbursementsCount = demoReimbursements,
                    financialPeriodsCount = financialPeriods,
                    auditLogsCount = nonDemoAuditLogs,
                    adxRecordsCount = adxRecords,
                    structuralDefaultCategoriesCount = structuralDefaultCategories
                )
            }
            DatabaseOccupancyResult.fromCounts(counts)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            DatabaseOccupancyResult.QueryFailure(
                reason = "Falha ao verificar ocupação do banco de dados: ${t.message ?: "erro desconhecido"}",
                causeType = t::class.java.simpleName
            )
        }
    }

    // =========================================================================
    // 2. FULL READ-ONLY EXPORT (READY FOR FUTURE SAF INTEGRATION)
    // =========================================================================

    /**
     * Builds and fully re-validates a complete ".vexfin" snapshot from all 14 Room v3 tables
     * and valid physical attachments, without modifying any database data.
     */
    suspend fun prepareFullExport(): VexFinPreparedExport = executeExclusive(
        onBusy = {
            VexFinPreparedExport.Error(
                message = "Operação bloqueada: já existe um backup ou restauração em andamento."
            )
        }
    ) {
        withContext(ioDispatcher) {
            buildValidatedExportSnapshotInternal(timestampMillis = clock())
        }
    }

    /**
     * Captures a consistent snapshot (14 tables + attachments + exact SQLite revision) and writes it
     * atomically (`.tmp` -> `fd.sync()` -> rename -> reopen & verify) into a private file under a single
     * exclusive [operationMutex] lock. Never modifies the database and never touches external `.vexfin` files.
     */
    suspend fun captureAndWritePrivateSnapshot(
        resolveTargetFile: (VexFinPreparedExport.Ready) -> File
    ): PrivateBackupSnapshotWriteResult = executeExclusive(
        onBusy = { PrivateBackupSnapshotWriteResult.Busy }
    ) {
        withContext(ioDispatcher) {
            val prepared = buildValidatedExportSnapshotInternal(timestampMillis = clock())
            when (prepared) {
                is VexFinPreparedExport.Error -> PrivateBackupSnapshotWriteResult.Error(
                    message = prepared.message,
                    details = prepared.details
                )
                is VexFinPreparedExport.Ready -> {
                    val targetFile = resolveTargetFile(prepared)
                    try {
                        writeAtomicFileAndVerify(
                            bytes = prepared.archiveBytes,
                            targetFile = targetFile,
                            expectedArchiveSha256 = prepared.archiveSha256,
                            expectedRootSha256 = prepared.rootSha256,
                            expectedManifest = prepared.manifest
                        )
                        PrivateBackupSnapshotWriteResult.Written(
                            file = targetFile,
                            prepared = prepared
                        )
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        PrivateBackupSnapshotWriteResult.Error(
                            message = "Falha ao gravar cópia interna: ${t.message ?: "erro de I/O"}"
                        )
                    }
                }
            }
        }
    }

    /**
     * Exports a complete ".vexfin" backup to [destinationFile] atomically (`.tmp` -> `fd.sync()` -> rename)
     * and re-opens the written file from disk to verify full codec + SHA-256 + root hash integrity.
     * Never modifies database data.
     */
    suspend fun exportToFile(destinationFile: File): VexFinBackupExportOutcome = executeExclusive(
        onBusy = {
            VexFinBackupExportOutcome.Error(
                message = "Operação bloqueada: já existe um backup ou restauração em andamento."
            )
        }
    ) {
        withContext(ioDispatcher) {
            val prepared = buildValidatedExportSnapshotInternal(timestampMillis = clock())
            when (prepared) {
                is VexFinPreparedExport.Error -> VexFinBackupExportOutcome.Error(
                    message = formatErrorWithDetails(prepared.message, prepared.details)
                )
                is VexFinPreparedExport.Ready -> {
                    try {
                        writeAtomicFileAndVerify(
                            bytes = prepared.archiveBytes,
                            targetFile = destinationFile,
                            expectedArchiveSha256 = prepared.archiveSha256,
                            expectedRootSha256 = prepared.rootSha256,
                            expectedManifest = prepared.manifest
                        )
                        VexFinBackupExportOutcome.Success(
                            fileName = destinationFile.name,
                            sizeBytes = destinationFile.length(),
                            archiveSha256 = prepared.archiveSha256,
                            manifest = prepared.manifest
                        )
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        VexFinBackupExportOutcome.Error(
                            message = "Falha ao gravar e validar arquivo de exportação: ${t.message ?: "erro de I/O"}"
                        )
                    }
                }
            }
        }
    }

    /**
     * Exports a complete, pre-validated ".vexfin" backup into an already-opened [OutputStream]
     * (designed for direct Stage 3 SAF `ContentResolver.openOutputStream(uri)` integration).
     * Never modifies database data.
     */
    suspend fun exportToOutputStream(
        outputStream: OutputStream,
        suggestedFileName: String = generateExportFileName(clock())
    ): VexFinBackupExportOutcome = executeExclusive(
        onBusy = {
            VexFinBackupExportOutcome.Error(
                message = "Operação bloqueada: já existe um backup ou restauração em andamento."
            )
        }
    ) {
        withContext(ioDispatcher) {
            val prepared = buildValidatedExportSnapshotInternal(timestampMillis = clock())
            when (prepared) {
                is VexFinPreparedExport.Error -> VexFinBackupExportOutcome.Error(
                    message = formatErrorWithDetails(prepared.message, prepared.details)
                )
                is VexFinPreparedExport.Ready -> {
                    try {
                        writeBytesChunked(prepared.archiveBytes, outputStream)
                        outputStream.flush()
                        VexFinBackupExportOutcome.Success(
                            fileName = suggestedFileName,
                            sizeBytes = prepared.sizeBytes,
                            archiveSha256 = prepared.archiveSha256,
                            manifest = prepared.manifest
                        )
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        VexFinBackupExportOutcome.Error(
                            message = "Falha ao gravar backup no destino selecionado: ${t.message ?: "erro de I/O"}"
                        )
                    }
                }
            }
        }
    }

    // =========================================================================
    // 3. AUTOMATIC VALIDATED SAFETY BACKUP (MANDATORY BEFORE OVERWRITE)
    // =========================================================================

    /**
     * Generates and validates a safety snapshot in `filesDir/vexfin_safety_backups/`.
     * Can also be invoked independently for diagnostics; acquires [operationMutex].
     */
    suspend fun createSafetyBackup(): SafetyBackupResult = executeExclusive(
        onBusy = {
            SafetyBackupResult.Failed("Operação bloqueada: já existe um backup ou restauração em andamento.")
        }
    ) {
        withContext(ioDispatcher) {
            createValidatedSafetyBackupInternal()
        }
    }

    private suspend fun createValidatedSafetyBackupInternal(): SafetyBackupResult {
        safetyBackupOverride?.let { return it.invoke() }

        val now = clock()
        val prepared = buildValidatedExportSnapshotInternal(timestampMillis = now)
        if (prepared is VexFinPreparedExport.Error) {
            return SafetyBackupResult.Failed(
                reason = "Falha ao montar snapshot de segurança do banco atual: ${prepared.message}",
                details = prepared.details
            )
        }
        val ready = prepared as VexFinPreparedExport.Ready

        if (!safetyBackupsDir.exists() && !safetyBackupsDir.mkdirs()) {
            return SafetyBackupResult.Failed(
                reason = "Não foi possível criar diretório de backups de segurança '${safetyBackupsDir.absolutePath}'."
            )
        }

        val targetFile = resolveUniqueSafetyBackupFile(now)
        return try {
            writeAtomicFileAndVerify(
                bytes = ready.archiveBytes,
                targetFile = targetFile,
                expectedArchiveSha256 = ready.archiveSha256,
                expectedRootSha256 = ready.rootSha256,
                expectedManifest = ready.manifest
            )
            SafetyBackupResult.Verified(
                file = targetFile,
                archiveSha256 = ready.archiveSha256,
                rootSha256 = ready.rootSha256,
                manifest = ready.manifest
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            SafetyBackupResult.Failed(
                reason = "Falha na gravação ou validação do backup de segurança: ${t.message ?: "erro desconhecido"}"
            )
        }
    }

    // =========================================================================
    // 4. TRANSACTIONAL FULL-DATABASE RESTORE + TWO-PHASE ATTACHMENT RECOVERY
    // =========================================================================

    /**
     * Restores a complete ".vexfin" archive from a [File] on disk.
     *
     * @param sourceFile Source ".vexfin" file.
     * @param confirmedOverwrite Must be `true` when the database is occupied; ignored when empty.
     */
    suspend fun restoreFromFile(
        sourceFile: File,
        confirmedOverwrite: Boolean
    ): VexFinBackupRestoreOutcome = executeExclusive(
        onBusy = {
            VexFinBackupRestoreOutcome.Error(
                message = "Operação bloqueada: já existe um backup ou restauração em andamento."
            )
        }
    ) {
        withContext(ioDispatcher) {
            if (!sourceFile.exists() || !sourceFile.isFile) {
                return@withContext VexFinBackupRestoreOutcome.Error(
                    message = "Arquivo de backup '.vexfin' não encontrado: '${sourceFile.name}'."
                )
            }
            val maxRawArchiveBytes = VexFinBackupContract.MAX_TOTAL_UNCOMPRESSED_BYTES + 1024L * 1024L
            if (sourceFile.length() > maxRawArchiveBytes) {
                return@withContext VexFinBackupRestoreOutcome.Error(
                    message = "Arquivo '.vexfin' excede o limite máximo permitido (${maxRawArchiveBytes / (1024 * 1024)} MB)."
                )
            }
            val validation = try {
                FileInputStream(sourceFile).use { fis ->
                    VexFinBackupCodec.decodeAndValidateStream(fis)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                return@withContext VexFinBackupRestoreOutcome.Error(
                    message = "Falha ao abrir arquivo '.vexfin': ${t.message ?: "erro de I/O"}"
                )
            }
            executeValidatedRestoreInternal(validation, confirmedOverwrite)
        }
    }

    /**
     * Restores a complete ".vexfin" archive from an [InputStream] (prepared for SAF integration).
     */
    suspend fun restoreFromStream(
        inputStream: InputStream,
        confirmedOverwrite: Boolean
    ): VexFinBackupRestoreOutcome = executeExclusive(
        onBusy = {
            VexFinBackupRestoreOutcome.Error(
                message = "Operação bloqueada: já existe um backup ou restauração em andamento."
            )
        }
    ) {
        withContext(ioDispatcher) {
            val validation = try {
                VexFinBackupCodec.decodeAndValidateStream(inputStream)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                return@withContext VexFinBackupRestoreOutcome.Error(
                    message = "Falha ao ler fluxo de backup '.vexfin': ${t.message ?: "erro de I/O"}"
                )
            }
            executeValidatedRestoreInternal(validation, confirmedOverwrite)
        }
    }

    /**
     * Restores a complete ".vexfin" archive from raw [ByteArray].
     */
    suspend fun restoreFromBytes(
        archiveBytes: ByteArray,
        confirmedOverwrite: Boolean
    ): VexFinBackupRestoreOutcome = executeExclusive(
        onBusy = {
            VexFinBackupRestoreOutcome.Error(
                message = "Operação bloqueada: já existe um backup ou restauração em andamento."
            )
        }
    ) {
        withContext(ioDispatcher) {
            val validation = VexFinBackupCodec.decodeAndValidate(archiveBytes)
            executeValidatedRestoreInternal(validation, confirmedOverwrite)
        }
    }

    /**
     * Checks whether a previous restore was interrupted between Room commit and physical
     * attachment promotion, and completes promotion or performs coordinated rollback.
     */
    suspend fun recoverPendingAttachmentPromotionIfNeeded(): PendingRestoreRecoveryResult = executeExclusive(
        onBusy = {
            PendingRestoreRecoveryResult.Failed("Operação concorrente em andamento; recuperação adiada.")
        }
    ) {
        withContext(ioDispatcher) {
            recoverPendingRestoreInternal()
        }
    }

    private suspend fun executeValidatedRestoreInternal(
        validation: VexFinBackupValidationResult,
        confirmedOverwrite: Boolean
    ): VexFinBackupRestoreOutcome {
        // Step 0: Recover any interrupted previous attachment promotion before starting a new restore.
        val pendingRecovery = recoverPendingRestoreInternal()
        if (pendingRecovery is PendingRestoreRecoveryResult.Failed) {
            return VexFinBackupRestoreOutcome.Error(
                message = "Restauração abortada: falha ao recuperar estado pendente de restauração anterior.",
                details = listOf(pendingRecovery.reason)
            )
        }

        // Step 1-4: Verify full codec validation passed (ZIP, manifest, integrity, 14 tables, FKs, attachments).
        val parsedBackup: VexFinParsedBackup = when (validation) {
            is VexFinBackupValidationResult.Invalid -> {
                return VexFinBackupRestoreOutcome.Error(
                    message = "Arquivo de backup '.vexfin' inválido ou incompatível.",
                    details = validation.errors
                )
            }
            is VexFinBackupValidationResult.Valid -> validation.backup
        }

        // Step 5-8: Fail-closed occupancy inspection and confirmation gate.
        val occupancy = inspectOccupancyInternal()
        val isOccupied: Boolean = when (occupancy) {
            is DatabaseOccupancyResult.QueryFailure -> {
                return VexFinBackupRestoreOutcome.Error(
                    message = "Restauração abortada por segurança: não foi possível verificar se o banco contém dados.",
                    details = listOfNotNull(occupancy.reason, occupancy.causeType)
                )
            }
            is DatabaseOccupancyResult.Occupied -> {
                if (!confirmedOverwrite) {
                    return VexFinBackupRestoreOutcome.RequiresConfirmation(
                        backup = parsedBackup,
                        currentOccupancy = occupancy.counts
                    )
                }
                true
            }
            is DatabaseOccupancyResult.Empty -> false
        }

        // Step 9: Mandatory automatic safety backup when replacing an occupied database.
        var safetyBackup: SafetyBackupResult.Verified? = null
        if (isOccupied) {
            when (val safety = createValidatedSafetyBackupInternal()) {
                is SafetyBackupResult.Failed -> {
                    return VexFinBackupRestoreOutcome.Error(
                        message = "Restauração abortada antes de qualquer alteração: falha ao criar/validar o backup de segurança.",
                        details = listOf(safety.reason) + safety.details
                    )
                }
                is SafetyBackupResult.Verified -> {
                    safetyBackup = safety
                }
            }
        }

        // Step 10a: Extract and validate all incoming attachments into a private staging directory.
        val txToken = "${clock()}_${UUID.randomUUID().toString().take(8)}"
        val stagingDir = File(stagingRootDir, txToken)
        val prevAttachmentsDir = File(prevAttachmentsRootDir, txToken)

        val rebuiltAttachments: List<AdxAttachmentEntity> = try {
            stageAndVerifyIncomingAttachments(
                attachments = parsedBackup.payload.adxAttachments,
                attachmentBinaries = parsedBackup.attachmentBinaries,
                stagingDir = stagingDir
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            stagingDir.deleteRecursively()
            return VexFinBackupRestoreOutcome.Error(
                message = "Falha ao preparar anexos físicos em staging; banco mantido intacto.",
                details = listOf(t.message ?: "erro de I/O")
            )
        }

        // Step 10b: Write persistent recovery journal BEFORE Room transaction begins.
        try {
            writeRecoveryJournal(
                state = JOURNAL_STATE_STAGED_BEFORE_COMMIT,
                txToken = txToken,
                stagingPath = stagingDir.absolutePath,
                prevAttachmentsPath = prevAttachmentsDir.absolutePath,
                safetyBackupPath = safetyBackup?.file?.absolutePath ?: ""
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            stagingDir.deleteRecursively()
            return VexFinBackupRestoreOutcome.Error(
                message = "Falha ao gravar journal de recuperação antes da transação; banco mantido intacto.",
                details = listOf(t.message ?: "erro de I/O")
            )
        }

        // Step 10c: Execute full replacement inside a SINGLE Room transaction.
        // Any exception during delete, insert, or pre-commit count check triggers full SQLite rollback.
        val payloadWithLocalPaths = parsedBackup.payload.copy(adxAttachments = rebuiltAttachments)
        try {
            replaceAllTablesAtomically(payloadWithLocalPaths)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            // SQLite rolled back the entire transaction; clean up staging and journal only.
            stagingDir.deleteRecursively()
            deleteRecoveryJournalQuietly()
            return VexFinBackupRestoreOutcome.Error(
                message = "Falha na transação de restauração; todas as alterações no banco foram revertidas (rollback integral).",
                details = listOfNotNull(
                    t.message ?: t::class.java.simpleName,
                    safetyBackup?.let { "Backup de segurança preservado em: ${it.file.absolutePath}" }
                )
            )
        }

        // Step 10d: Mark journal COMMITTED_PENDING_PROMOTION right after Room commit succeeds.
        try {
            writeRecoveryJournal(
                state = JOURNAL_STATE_COMMITTED_PENDING_PROMOTION,
                txToken = txToken,
                stagingPath = stagingDir.absolutePath,
                prevAttachmentsPath = prevAttachmentsDir.absolutePath,
                safetyBackupPath = safetyBackup?.file?.absolutePath ?: ""
            )
        } catch (_: Throwable) {
            // Continue into immediate promotion attempt; failure path below still executes coordinated recovery.
        }

        // Step 10e: Promote staged physical attachments ONLY AFTER Room commit.
        try {
            attachmentPromoter.promote(
                stagingDir = stagingDir,
                liveAttachmentsDir = liveAttachmentsDir,
                backupPrevDir = prevAttachmentsDir,
                expectedAttachments = rebuiltAttachments
            )
        } catch (promotionError: Throwable) {
            if (promotionError is CancellationException) throw promotionError
            val recoveryNotes = executeCoordinatedPromotionRecovery(
                stagingDir = stagingDir,
                prevAttachmentsDir = prevAttachmentsDir,
                safetyBackup = safetyBackup
            )
            return VexFinBackupRestoreOutcome.Error(
                message = "Falha ao promover anexos físicos após commit; recuperação coordenada executada.",
                details = listOf(promotionError.message ?: promotionError::class.java.simpleName) + recoveryNotes
            )
        }

        // Step 10f: Promotion verified — clean up previous attachment snapshot and journal.
        prevAttachmentsDir.deleteRecursively()
        stagingDir.deleteRecursively()
        deleteRecoveryJournalQuietly()

        // Step 10g: Best-effort restore of optional non-secret public ADX pairing metadata.
        restorePublicAdxPairingBestEffort(parsedBackup.payload.publicAdxPairing)

        return VexFinBackupRestoreOutcome.Restored(
            manifest = parsedBackup.manifest,
            safetyBackupPath = safetyBackup?.file?.absolutePath,
            safetyBackupSha256 = safetyBackup?.archiveSha256
        )
    }

    // =========================================================================
    // INTERNAL TRANSACTIONAL & FILESYSTEM HELPERS
    // =========================================================================

    private suspend fun buildValidatedExportSnapshotInternal(timestampMillis: Long): VexFinPreparedExport {
        // 1. Read all 14 tables AND current committed revision inside a single consistent read transaction.
        var capturedSnapshotRevision = 0L
        val rawSnapshot: VexFinBackupPayload = try {
            transactionRunner.runInTransaction {
                capturedSnapshotRevision = revisionSource?.readRevisionStateInActiveTxOrDb()?.dataRevision ?: 0L
                VexFinBackupPayload(
                    accounts = backupDao.getAllAccounts(),
                    categories = backupDao.getAllCategories(),
                    transactions = backupDao.getAllTransactions(),
                    vehicles = backupDao.getAllVehicles(),
                    vehicleEvents = backupDao.getAllVehicleEvents(),
                    reimbursements = backupDao.getAllReimbursements(),
                    financialPeriods = backupDao.getAllFinancialPeriods(),
                    auditLogs = backupDao.getAllAuditLogs(),
                    adxImportLogs = backupDao.getAllAdxImportLogs(),
                    adxPackageHistory = backupDao.getAllAdxPackageHistory(),
                    adxEntityMappings = backupDao.getAllAdxEntityMappings(),
                    adxConflicts = backupDao.getAllAdxConflicts(),
                    adxReceiptHistory = backupDao.getAllAdxReceiptHistory(),
                    adxAttachments = backupDao.getAllAdxAttachments(),
                    publicAdxPairing = readPublicAdxPairingOrNull()
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            logExportDiagnostic(
                stage = "BUILD_SNAPSHOT_READ",
                revision = capturedSnapshotRevision,
                payload = null,
                errorSummary = listOf("exception=${t::class.java.simpleName}")
            )
            return VexFinPreparedExport.Error(
                message = "Falha ao ler tabelas do banco Room v3 para exportação.",
                details = listOf(t.message ?: t::class.java.simpleName)
            )
        }

        // 2. Validate physical attachments with streaming SHA-256 and normalize portable relative paths.
        val attachmentBinaries = linkedMapOf<String, ByteArray>()
        val normalizedAttachments = mutableListOf<AdxAttachmentEntity>()
        val attachmentErrors = mutableListOf<String>()
        var cumulativeAttachmentBytes = 0L

        for (att in rawSnapshot.adxAttachments) {
            val physicalFile = resolveExistingAttachmentFile(att)
            if (physicalFile == null || !physicalFile.exists() || !physicalFile.isFile) {
                attachmentErrors.add("Arquivo físico ausente para o anexo '${att.attachmentId}' (${att.originalName}).")
                continue
            }
            val fileLength = physicalFile.length()
            if (fileLength > MAX_SINGLE_ATTACHMENT_BYTES) {
                attachmentErrors.add(
                    "Anexo '${att.attachmentId}' excede o limite máximo por arquivo (${MAX_SINGLE_ATTACHMENT_BYTES / (1024 * 1024)} MB)."
                )
                continue
            }
            cumulativeAttachmentBytes += fileLength
            if (cumulativeAttachmentBytes > MAX_TOTAL_ATTACHMENTS_BYTES) {
                attachmentErrors.add(
                    "Total de anexos excede o limite máximo de memória/pacote (${MAX_TOTAL_ATTACHMENTS_BYTES / (1024 * 1024)} MB)."
                )
                break
            }
            if (fileLength != att.sizeBytes) {
                attachmentErrors.add(
                    "Tamanho do anexo '${att.attachmentId}' em disco ($fileLength bytes) diverge do registro (${att.sizeBytes} bytes)."
                )
                continue
            }
            val computedSha = try {
                computeFileSha256Streaming(physicalFile)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                attachmentErrors.add("Falha ao calcular SHA-256 do anexo '${att.attachmentId}': ${t.message}")
                continue
            }
            if (!computedSha.equals(att.sha256, ignoreCase = true)) {
                attachmentErrors.add("Integridade comprometida (SHA-256 divergente) no anexo '${att.attachmentId}'.")
                continue
            }
            val bytes = try {
                readFileWithLimit(physicalFile, MAX_SINGLE_ATTACHMENT_BYTES)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                attachmentErrors.add("Falha ao ler bytes do anexo '${att.attachmentId}': ${t.message}")
                continue
            }
            attachmentBinaries[att.attachmentId] = bytes
            // Portable relative path — independent from device-specific /data/user/0/... absolute paths
            normalizedAttachments.add(att.copy(localPrivatePath = buildPortableRelativeAttachmentPath(att)))
        }

        if (attachmentErrors.isNotEmpty()) {
            logExportDiagnostic(
                stage = "BUILD_SNAPSHOT_ATTACHMENTS",
                revision = capturedSnapshotRevision,
                payload = rawSnapshot,
                errorSummary = attachmentErrors.map(::classifyValidationErrorAnonymously)
            )
            return VexFinPreparedExport.Error(
                message = "Inconsistência encontrada nos anexos físicos durante a exportação.",
                details = attachmentErrors
            )
        }

        val exportPayload = rawSnapshot.copy(adxAttachments = normalizedAttachments)

        // 3. Encode via Stage 1 deterministic codec.
        val encoded = VexFinBackupCodec.encode(
            payload = exportPayload,
            appVersion = appVersion,
            createdAtMillis = timestampMillis,
            attachmentBinaries = attachmentBinaries,
            schemaVersion = VexFinDatabase.CURRENT_VERSION
        )
        if (encoded is VexFinBackupEncodeResult.Failure) {
            logExportDiagnostic(
                stage = "BUILD_SNAPSHOT_ENCODE",
                revision = capturedSnapshotRevision,
                payload = exportPayload,
                errorSummary = encoded.errors.map(::classifyValidationErrorAnonymously)
            )
            return VexFinPreparedExport.Error(
                message = "Falha na codificação do arquivo '.vexfin'.",
                details = encoded.errors
            )
        }
        val success = encoded as VexFinBackupEncodeResult.Success

        // 4. Mandatory full re-validation of the generated ".vexfin" archive.
        val revalidated = VexFinBackupCodec.decodeAndValidate(success.bytes)
        if (revalidated is VexFinBackupValidationResult.Invalid) {
            logExportDiagnostic(
                stage = "BUILD_SNAPSHOT_REVALIDATE",
                revision = capturedSnapshotRevision,
                payload = exportPayload,
                errorSummary = revalidated.errors.map(::classifyValidationErrorAnonymously)
            )
            return VexFinPreparedExport.Error(
                message = "O arquivo '.vexfin' gerado falhou na autovalidação pós-codificação.",
                details = revalidated.errors
            )
        }
        val parsed = (revalidated as VexFinBackupValidationResult.Valid).backup
        if (parsed.archiveSha256 != success.archiveSha256 ||
            parsed.integrity.rootSha256 != success.integrity.rootSha256 ||
            parsed.manifest.recordCounts != success.manifest.recordCounts
        ) {
            logExportDiagnostic(
                stage = "BUILD_SNAPSHOT_INTEGRITY",
                revision = capturedSnapshotRevision,
                payload = exportPayload,
                errorSummary = listOf("checksum_or_count_mismatch")
            )
            return VexFinPreparedExport.Error(
                message = "Divergência de integridade detectada na autovalidação do arquivo '.vexfin'."
            )
        }

        return VexFinPreparedExport.Ready(
            fileName = generateExportFileName(timestampMillis),
            archiveBytes = success.bytes,
            sizeBytes = success.bytes.size.toLong(),
            archiveSha256 = success.archiveSha256,
            rootSha256 = success.integrity.rootSha256,
            manifest = success.manifest,
            snapshotRevision = capturedSnapshotRevision
        )
    }

    private suspend fun replaceAllTablesAtomically(payload: VexFinBackupPayload) {
        // Compute missing structural default categories without duplicating any existing backup IDs.
        val backupCategoryIds = payload.categories.mapTo(HashSet()) { it.id }
        val missingDefaults = VexFinDatabase.defaultStructuralCategories()
            .filter { it.id !in backupCategoryIds }
        val finalCategories = payload.categories + missingDefaults

        transactionRunner.runInTransaction {
            revisionSource?.suppressTriggersInsideActiveTx()
            // 1. Delete all 14 tables in child-to-parent dependency order.
            backupDao.deleteAllAdxAttachments()
            backupDao.deleteAllAdxReceiptHistory()
            backupDao.deleteAllAdxConflicts()
            backupDao.deleteAllAdxEntityMappings()
            backupDao.deleteAllAdxPackageHistory()
            backupDao.deleteAllAdxImportLogs()
            backupDao.deleteAllAuditLogs()
            backupDao.deleteAllFinancialPeriods()
            backupDao.deleteAllReimbursements()
            backupDao.deleteAllVehicleEvents()
            backupDao.deleteAllTransactions()
            backupDao.deleteAllVehicles()
            backupDao.deleteAllCategories()
            backupDao.deleteAllAccounts()

            // 2. Insert all 14 tables in parent-to-child order using OnConflictStrategy.ABORT.
            if (payload.accounts.isNotEmpty()) backupDao.insertAccounts(payload.accounts)
            if (finalCategories.isNotEmpty()) backupDao.insertCategories(finalCategories)
            if (payload.vehicles.isNotEmpty()) backupDao.insertVehicles(payload.vehicles)
            if (payload.financialPeriods.isNotEmpty()) backupDao.insertFinancialPeriods(payload.financialPeriods)
            if (payload.transactions.isNotEmpty()) backupDao.insertTransactions(payload.transactions)
            if (payload.vehicleEvents.isNotEmpty()) backupDao.insertVehicleEvents(payload.vehicleEvents)
            if (payload.reimbursements.isNotEmpty()) backupDao.insertReimbursements(payload.reimbursements)
            if (payload.auditLogs.isNotEmpty()) backupDao.insertAuditLogs(payload.auditLogs)
            if (payload.adxPackageHistory.isNotEmpty()) backupDao.insertAdxPackageHistory(payload.adxPackageHistory)
            if (payload.adxImportLogs.isNotEmpty()) backupDao.insertAdxImportLogs(payload.adxImportLogs)
            if (payload.adxEntityMappings.isNotEmpty()) backupDao.insertAdxEntityMappings(payload.adxEntityMappings)
            if (payload.adxConflicts.isNotEmpty()) backupDao.insertAdxConflicts(payload.adxConflicts)
            if (payload.adxReceiptHistory.isNotEmpty()) backupDao.insertAdxReceiptHistory(payload.adxReceiptHistory)
            if (payload.adxAttachments.isNotEmpty()) backupDao.insertAdxAttachments(payload.adxAttachments)

            // 3. Pre-commit in-transaction count verification across all 14 tables.
            val mismatches = mutableListOf<String>()
            fun verifyCount(table: String, expected: Int, actual: Int) {
                if (actual != expected) {
                    mismatches.add("$table (esperado=$expected, gravado=$actual)")
                }
            }
            verifyCount("accounts", payload.accounts.size, backupDao.countAllAccounts())
            verifyCount("categories", finalCategories.size, backupDao.countAllCategories())
            verifyCount("transactions", payload.transactions.size, backupDao.countAllTransactions())
            verifyCount("vehicles", payload.vehicles.size, backupDao.countAllVehicles())
            verifyCount("vehicle_events", payload.vehicleEvents.size, backupDao.countAllVehicleEvents())
            verifyCount("reimbursements", payload.reimbursements.size, backupDao.countAllReimbursements())
            verifyCount("financial_periods", payload.financialPeriods.size, backupDao.countFinancialPeriods())
            verifyCount("audit_logs", payload.auditLogs.size, backupDao.countAllAuditLogs())
            verifyCount("adx_import_logs", payload.adxImportLogs.size, backupDao.countAdxImportLogs())
            verifyCount("adx_package_history", payload.adxPackageHistory.size, backupDao.countAdxPackageHistory())
            verifyCount("adx_entity_mappings", payload.adxEntityMappings.size, backupDao.countAdxEntityMappings())
            verifyCount("adx_conflicts", payload.adxConflicts.size, backupDao.countAdxConflicts())
            verifyCount("adx_receipt_history", payload.adxReceiptHistory.size, backupDao.countAdxReceiptHistory())
            verifyCount("adx_attachments", payload.adxAttachments.size, backupDao.countAdxAttachments())

            if (mismatches.isNotEmpty()) {
                throw IllegalStateException(
                    "Divergência de contagem pré-commit nas tabelas: ${mismatches.joinToString(", ")}"
                )
            }
            revisionSource?.finishRestoreRevisionBumpInsideActiveTx(clock())
        }
    }

    private fun stageAndVerifyIncomingAttachments(
        attachments: List<AdxAttachmentEntity>,
        attachmentBinaries: Map<String, ByteArray>,
        stagingDir: File
    ): List<AdxAttachmentEntity> {
        if (stagingDir.exists()) {
            stagingDir.deleteRecursively()
        }
        if (attachments.isEmpty()) {
            return emptyList()
        }
        if (!stagingDir.mkdirs()) {
            throw IOException("Não foi possível criar diretório de staging '${stagingDir.absolutePath}'.")
        }

        val stagingCanonical = stagingDir.canonicalFile
        val liveCanonical = liveAttachmentsDir.canonicalFile
        var totalStagedBytes = 0L
        val rebuilt = ArrayList<AdxAttachmentEntity>(attachments.size)

        for (att in attachments) {
            val bytes = attachmentBinaries[att.attachmentId]
                ?: throw IOException("Binário ausente no backup para o anexo '${att.attachmentId}'.")
            if (bytes.size.toLong() > MAX_SINGLE_ATTACHMENT_BYTES) {
                throw IOException("Anexo '${att.attachmentId}' excede limite máximo permitido.")
            }
            totalStagedBytes += bytes.size.toLong()
            if (totalStagedBytes > MAX_TOTAL_ATTACHMENTS_BYTES) {
                throw IOException("Total de anexos excede limite de segurança em staging.")
            }

            val safeSyncDir = sanitizePathSegment(att.relatedSyncUuid)
            val safeFileName = buildSafeAttachmentFileName(att)

            val stagedFile = File(File(stagingDir, safeSyncDir), safeFileName).canonicalFile
            if (!stagedFile.path.startsWith(stagingCanonical.path + File.separator)) {
                throw SecurityException("Caminho de staging inválido para o anexo '${att.attachmentId}'.")
            }
            stagedFile.parentFile?.mkdirs()

            // Write with fsync
            FileOutputStream(stagedFile).use { fos ->
                writeBytesChunked(bytes, fos)
                fos.flush()
                fos.fd.sync()
            }

            // Re-read from disk to validate exact size and SHA-256
            if (stagedFile.length() != att.sizeBytes) {
                throw IOException(
                    "Tamanho do anexo '${att.attachmentId}' em staging (${stagedFile.length()}) diverge do esperado (${att.sizeBytes})."
                )
            }
            val diskSha = computeFileSha256Streaming(stagedFile)
            if (!diskSha.equals(att.sha256, ignoreCase = true)) {
                throw IOException("SHA-256 do anexo '${att.attachmentId}' falhou na validação em staging.")
            }

            // Reconstruct device-local path inside current device's liveAttachmentsDir
            val finalLiveFile = File(File(liveAttachmentsDir, safeSyncDir), safeFileName).canonicalFile
            if (!finalLiveFile.path.startsWith(liveCanonical.path + File.separator)) {
                throw SecurityException("Caminho final inválido para o anexo '${att.attachmentId}'.")
            }
            rebuilt.add(att.copy(localPrivatePath = finalLiveFile.absolutePath))
        }
        return rebuilt
    }

    private suspend fun executeCoordinatedPromotionRecovery(
        stagingDir: File,
        prevAttachmentsDir: File,
        safetyBackup: SafetyBackupResult.Verified?
    ): List<String> {
        val notes = mutableListOf<String>()

        // 1. Restore previous live attachments directory if it was moved aside.
        try {
            if (prevAttachmentsDir.exists()) {
                if (liveAttachmentsDir.exists()) {
                    liveAttachmentsDir.deleteRecursively()
                }
                DefaultVexFinAttachmentPromoter.moveDirectorySafely(prevAttachmentsDir, liveAttachmentsDir)
                notes.add("Diretório anterior de anexos restaurado com sucesso.")
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            notes.add("Aviso: falha ao mover de volta anexos anteriores (${t.message}).")
        }

        // 2. Restore coherent database state so no DB record points to missing attachment files.
        try {
            if (safetyBackup != null && safetyBackup.file.exists()) {
                val decoded = FileInputStream(safetyBackup.file).use { fis ->
                    VexFinBackupCodec.decodeAndValidateStream(fis)
                }
                if (decoded is VexFinBackupValidationResult.Valid) {
                    val rebuiltSafetyAttachments = decoded.backup.payload.adxAttachments.map { att ->
                        val resolved = resolveFinalLiveAttachmentFile(att)
                        if (!resolved.exists() || resolved.length() != att.sizeBytes) {
                            val safetyBytes = decoded.backup.attachmentBinaries[att.attachmentId]
                            if (safetyBytes != null) {
                                resolved.parentFile?.mkdirs()
                                FileOutputStream(resolved).use { fos ->
                                    writeBytesChunked(safetyBytes, fos)
                                    fos.flush()
                                    fos.fd.sync()
                                }
                            }
                        }
                        att.copy(localPrivatePath = resolved.absolutePath)
                    }
                    replaceAllTablesAtomically(
                        decoded.backup.payload.copy(adxAttachments = rebuiltSafetyAttachments)
                    )
                    notes.add("Banco Room v3 revertido de forma coerente a partir do backup de segurança validado.")
                } else {
                    notes.add("Backup de segurança localizado, mas inválido na leitura de recuperação.")
                }
            } else {
                // Database was originally empty before restore -> restore clean empty state with structural defaults.
                replaceAllTablesAtomically(VexFinBackupPayload())
                notes.add("Banco originalmente vazio restaurado ao estado limpo (somente categorias estruturais padrão).")
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            notes.add("Erro durante reversão coordenada do banco: ${t.message ?: t::class.java.simpleName}.")
        } finally {
            stagingDir.deleteRecursively()
            deleteRecoveryJournalQuietly()
        }

        return notes
    }

    private suspend fun recoverPendingRestoreInternal(): PendingRestoreRecoveryResult {
        if (!recoveryJournalFile.exists()) {
            return PendingRestoreRecoveryResult.NonePending
        }
        val props = Properties()
        try {
            FileInputStream(recoveryJournalFile).use { props.load(it) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            deleteRecoveryJournalQuietly()
            return PendingRestoreRecoveryResult.Failed("Journal de recuperação corrompido: ${t.message}")
        }

        val state = props.getProperty("state").orEmpty()
        val token = props.getProperty("txToken").orEmpty()
        val stagingPath = props.getProperty("stagingPath").orEmpty()
        val prevPath = props.getProperty("prevAttachmentsPath").orEmpty()
        val safetyPath = props.getProperty("safetyBackupPath").orEmpty()
        val stagingDir = if (stagingPath.isNotBlank()) File(stagingPath) else null
        val prevDir = if (prevPath.isNotBlank()) File(prevPath) else null

        if (state == JOURNAL_STATE_STAGED_BEFORE_COMMIT) {
            // Interruption happened before Room commit completed -> discard stale staging and journal.
            stagingDir?.deleteRecursively()
            deleteRecoveryJournalQuietly()
            return PendingRestoreRecoveryResult.CleanedAbortedStaging(token)
        }

        if (state == JOURNAL_STATE_COMMITTED_PENDING_PROMOTION) {
            val committedAttachments = try {
                backupDao.getAllAdxAttachments()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                return PendingRestoreRecoveryResult.Failed("Falha ao consultar anexos comprometidos no Room: ${t.message}")
            }

            // Check if staging is intact and can finish promotion safely.
            if (stagingDir != null &&
                prevDir != null &&
                verifyStagingMatchesCommittedAttachments(stagingDir, committedAttachments)
            ) {
                try {
                    attachmentPromoter.promote(
                        stagingDir = stagingDir,
                        liveAttachmentsDir = liveAttachmentsDir,
                        backupPrevDir = prevDir,
                        expectedAttachments = committedAttachments
                    )
                    prevDir.deleteRecursively()
                    stagingDir.deleteRecursively()
                    deleteRecoveryJournalQuietly()
                    return PendingRestoreRecoveryResult.PromotedPendingAttachments(token, committedAttachments.size)
                } catch (_: Throwable) {
                    // Fall through to safety rollback below
                }
            }

            // Otherwise roll back coherently using previous attachments + safety backup (or clean empty DB).
            val safetyFile = safetyPath.takeIf { it.isNotBlank() }?.let { File(it) }
            val verifiedSafety = safetyFile?.takeIf { it.exists() }?.let { f ->
                val res = FileInputStream(f).use { VexFinBackupCodec.decodeAndValidateStream(it) }
                if (res is VexFinBackupValidationResult.Valid) {
                    SafetyBackupResult.Verified(
                        file = f,
                        archiveSha256 = res.backup.archiveSha256,
                        rootSha256 = res.backup.integrity.rootSha256,
                        manifest = res.backup.manifest
                    )
                } else {
                    null
                }
            }
            executeCoordinatedPromotionRecovery(
                stagingDir = stagingDir ?: File(stagingRootDir, token),
                prevAttachmentsDir = prevDir ?: File(prevAttachmentsRootDir, token),
                safetyBackup = verifiedSafety
            )
            return if (verifiedSafety != null) {
                PendingRestoreRecoveryResult.RolledBackToSafetyBackup(token, verifiedSafety.file.absolutePath)
            } else {
                PendingRestoreRecoveryResult.CleanedAbortedStaging(token)
            }
        }

        deleteRecoveryJournalQuietly()
        return PendingRestoreRecoveryResult.NonePending
    }

    private fun verifyStagingMatchesCommittedAttachments(
        stagingDir: File,
        committedAttachments: List<AdxAttachmentEntity>
    ): Boolean {
        if (committedAttachments.isEmpty()) return true
        if (!stagingDir.exists() || !stagingDir.isDirectory) return false
        val stagingCanonical = stagingDir.canonicalFile
        for (att in committedAttachments) {
            val stagedFile = File(
                File(stagingDir, sanitizePathSegment(att.relatedSyncUuid)),
                buildSafeAttachmentFileName(att)
            ).canonicalFile
            if (!stagedFile.path.startsWith(stagingCanonical.path + File.separator)) return false
            if (!stagedFile.exists() || !stagedFile.isFile) return false
            if (stagedFile.length() != att.sizeBytes) return false
            val sha = try {
                computeFileSha256Streaming(stagedFile)
            } catch (_: Throwable) {
                return false
            }
            if (!sha.equals(att.sha256, ignoreCase = true)) return false
        }
        return true
    }

    private fun writeAtomicFileAndVerify(
        bytes: ByteArray,
        targetFile: File,
        expectedArchiveSha256: String,
        expectedRootSha256: String,
        expectedManifest: VexFinBackupManifest
    ) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Não foi possível criar diretório destino '${parent.absolutePath}'.")
        }
        val tmpFile = File(parent ?: filesDir, "${targetFile.name}.tmp")
        if (tmpFile.exists()) {
            tmpFile.delete()
        }

        try {
            FileOutputStream(tmpFile).use { fos ->
                writeBytesChunked(bytes, fos)
                fos.flush()
                fos.fd.sync()
            }

            // Atomic rename .tmp -> .vexfin
            var moved = false
            try {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
                moved = true
            } catch (_: Exception) {
                // Fallback on filesystems without ATOMIC_MOVE
            }
            if (!moved) {
                if (targetFile.exists() && !targetFile.delete()) {
                    throw IOException("Não foi possível substituir arquivo destino '${targetFile.name}'.")
                }
                if (!tmpFile.renameTo(targetFile)) {
                    throw IOException("Falha ao renomear arquivo temporário '${tmpFile.name}' para '${targetFile.name}'.")
                }
            }

            // Re-open from disk and validate with Stage 1 codec + SHA-256 + root hash confirmation
            val reopened = FileInputStream(targetFile).use { fis ->
                VexFinBackupCodec.decodeAndValidateStream(fis)
            }
            if (reopened is VexFinBackupValidationResult.Invalid) {
                targetFile.delete()
                throw IOException(
                    "Arquivo gravado falhou na revalidação: ${reopened.errors.joinToString("; ")}"
                )
            }
            val parsed = (reopened as VexFinBackupValidationResult.Valid).backup
            if (!parsed.archiveSha256.equals(expectedArchiveSha256, ignoreCase = true)) {
                targetFile.delete()
                throw IOException("SHA-256 do arquivo gravado diverge do esperado.")
            }
            if (!parsed.integrity.rootSha256.equals(expectedRootSha256, ignoreCase = true)) {
                targetFile.delete()
                throw IOException("Root hash do arquivo gravado diverge do esperado.")
            }
            if (parsed.manifest.recordCounts != expectedManifest.recordCounts) {
                targetFile.delete()
                throw IOException("Contagem de registros do manifesto gravado diverge do esperado.")
            }
        } catch (t: Throwable) {
            if (tmpFile.exists()) {
                tmpFile.delete()
            }
            throw t
        }
    }

    private fun writeRecoveryJournal(
        state: String,
        txToken: String,
        stagingPath: String,
        prevAttachmentsPath: String,
        safetyBackupPath: String
    ) {
        if (!filesDir.exists()) filesDir.mkdirs()
        val tmp = File(filesDir, "$RECOVERY_JOURNAL_FILE_NAME.tmp")
        val props = Properties().apply {
            setProperty("state", state)
            setProperty("txToken", txToken)
            setProperty("stagingPath", stagingPath)
            setProperty("prevAttachmentsPath", prevAttachmentsPath)
            setProperty("safetyBackupPath", safetyBackupPath)
            setProperty("updatedAtMillis", clock().toString())
        }
        FileOutputStream(tmp).use { fos ->
            props.store(fos, "VexFin Restore Recovery Journal")
            fos.flush()
            fos.fd.sync()
        }
        try {
            Files.move(
                tmp.toPath(),
                recoveryJournalFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: Exception) {
            if (recoveryJournalFile.exists()) recoveryJournalFile.delete()
            if (!tmp.renameTo(recoveryJournalFile)) {
                throw IOException("Falha ao atualizar journal de recuperação.")
            }
        }
    }

    private fun deleteRecoveryJournalQuietly() {
        try {
            if (recoveryJournalFile.exists()) recoveryJournalFile.delete()
        } catch (_: Throwable) {
            // Best effort cleanup
        }
    }

    private fun resolveExistingAttachmentFile(att: AdxAttachmentEntity): File? {
        val rawPath = att.localPrivatePath.trim()
        if (rawPath.isNotEmpty()) {
            val direct = File(rawPath)
            if (direct.isAbsolute) {
                if (direct.exists() && direct.isFile) return direct
            } else {
                val relativeResolved = File(filesDir, rawPath).canonicalFile
                val filesCanonical = filesDir.canonicalFile
                if (relativeResolved.path.startsWith(filesCanonical.path + File.separator) &&
                    relativeResolved.exists() && relativeResolved.isFile
                ) {
                    return relativeResolved
                }
            }
        }
        val canonicalFallback = resolveFinalLiveAttachmentFile(att)
        return canonicalFallback.takeIf { it.exists() && it.isFile }
    }

    private fun resolveFinalLiveAttachmentFile(att: AdxAttachmentEntity): File {
        val safeSyncDir = sanitizePathSegment(att.relatedSyncUuid)
        val safeFileName = buildSafeAttachmentFileName(att)
        return File(File(liveAttachmentsDir, safeSyncDir), safeFileName).canonicalFile
    }

    private fun buildPortableRelativeAttachmentPath(att: AdxAttachmentEntity): String {
        val safeSyncDir = sanitizePathSegment(att.relatedSyncUuid)
        val safeFileName = buildSafeAttachmentFileName(att)
        return "$ATTACHMENTS_DIR_NAME/$safeSyncDir/$safeFileName"
    }

    private fun buildSafeAttachmentFileName(att: AdxAttachmentEntity): String {
        val sanitizedOriginal = att.originalName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "attachment.bin" }
        return "${sanitizePathSegment(att.attachmentId)}_$sanitizedOriginal"
    }

    private fun sanitizePathSegment(segment: String): String {
        val cleaned = segment.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        if (cleaned.isBlank() || cleaned == "." || cleaned == ".." || cleaned.contains("..")) {
            throw SecurityException("Segmento de caminho inseguro: '$segment'")
        }
        return cleaned
    }

    private fun resolveUniqueSafetyBackupFile(timestampMillis: Long): File {
        val base = formatTimestamp(timestampMillis)
        val primary = File(safetyBackupsDir, "vexfin_safety_$base${VexFinBackupContract.FILE_EXTENSION}")
        if (!primary.exists()) return primary
        return File(
            safetyBackupsDir,
            "vexfin_safety_${base}_${UUID.randomUUID().toString().take(6)}${VexFinBackupContract.FILE_EXTENSION}"
        )
    }

    private fun readPublicAdxPairingOrNull(): VexFinBackupPublicAdxPairing? {
        val store = adxTrustStore ?: return null
        val sourceApp = AdxProtocolConstants.EXPECTED_SOURCE_APP
        val pubKey = try {
            store.getTrustedSenderPublicKey(sourceApp)
        } catch (_: Throwable) {
            null
        } ?: return null
        return VexFinBackupPublicAdxPairing(
            trustedSenderSourceApp = sourceApp,
            trustedSenderPublicKeyBase64 = AdxCryptoSecurity.encodePublicKeyBase64(pubKey),
            trustedSenderFingerprint = AdxCryptoSecurity.publicKeyFingerprint(pubKey)
        )
    }

    private fun restorePublicAdxPairingBestEffort(pairing: VexFinBackupPublicAdxPairing?) {
        val store = adxTrustStore ?: return
        if (pairing == null) return
        try {
            when (store) {
                is AndroidKeystoreAdxTrustStore -> store.registerTrustedSenderPublicKey(
                    pairing.trustedSenderSourceApp,
                    pairing.trustedSenderPublicKeyBase64
                )
                is InMemoryAdxKeyTrustStore -> {
                    val pub = AdxCryptoSecurity.decodePublicKeyFromBase64OrPem(pairing.trustedSenderPublicKeyBase64)
                    store.trustSender(pairing.trustedSenderSourceApp, pub)
                }
            }
        } catch (_: Throwable) {
            // Non-fatal: public ADX pairing can always be re-paired independently of Room data
        }
    }

    private suspend inline fun <T> executeExclusive(
        onBusy: () -> T,
        crossinline block: suspend () -> T
    ): T {
        if (!operationMutex.tryLock()) {
            return onBusy()
        }
        return try {
            block()
        } finally {
            operationMutex.unlock()
        }
    }

    private fun formatErrorWithDetails(message: String, details: List<String>): String {
        if (details.isEmpty()) return message
        return "$message (${details.joinToString("; ")})"
    }

    companion object {
        const val DEFAULT_APP_VERSION = "1.0"
        const val ATTACHMENTS_DIR_NAME = "adx_attachments"
        const val SAFETY_BACKUPS_DIR_NAME = "vexfin_safety_backups"
        private const val RESTORE_STAGING_DIR_NAME = "vexfin_restore_staging"
        private const val RESTORE_PREV_ATTACHMENTS_DIR_NAME = "vexfin_restore_prev_attachments"
        private const val RECOVERY_JOURNAL_FILE_NAME = "vexfin_restore_journal.properties"

        private const val JOURNAL_STATE_STAGED_BEFORE_COMMIT = "STAGED_BEFORE_COMMIT"
        private const val JOURNAL_STATE_COMMITTED_PENDING_PROMOTION = "COMMITTED_PENDING_PROMOTION"

        internal const val IO_BUFFER_SIZE = 16 * 1024 // 16 KB streaming chunks
        internal const val MAX_SINGLE_ATTACHMENT_BYTES = VexFinBackupContract.MAX_SINGLE_ENTRY_BYTES // 16 MB
        internal const val MAX_TOTAL_ATTACHMENTS_BYTES = 48L * 1024L * 1024L // 48 MB headroom under 64 MB archive cap

        /**
         * Production factory wiring [VexFinBackupManager] to the live Room v3 [VexFinDatabase]
         * and private application storage (`context.filesDir`).
         */
        fun create(
            context: Context,
            database: VexFinDatabase,
            adxTrustStore: AdxKeyTrustStore? = null,
            appVersion: String = resolveAppVersion(context)
        ): VexFinBackupManager {
            val appCtx = context.applicationContext
            return VexFinBackupManager(
                backupDao = database.backupDao(),
                transactionRunner = object : VexFinTransactionRunner {
                    override suspend fun <R> runInTransaction(block: suspend () -> R): R =
                        database.withTransaction { block() }
                },
                filesDir = appCtx.filesDir,
                appVersion = appVersion,
                adxTrustStore = adxTrustStore,
                revisionSource = RoomSqliteRevisionSource(database)
            )
        }

        fun generateExportFileName(timestampMillis: Long = System.currentTimeMillis()): String =
            "vexfin_backup_${formatTimestamp(timestampMillis)}${VexFinBackupContract.FILE_EXTENSION}"

        internal fun formatTimestamp(timestampMillis: Long): String {
            val formatter = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            return formatter.format(Date(timestampMillis))
        }

        internal fun computeFileSha256Streaming(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buf = ByteArray(IO_BUFFER_SIZE)
                while (true) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        internal fun readFileWithLimit(file: File, maxBytes: Long): ByteArray {
            val size = file.length()
            if (size > maxBytes) {
                throw IOException("Arquivo '${file.name}' excede o limite de $maxBytes bytes.")
            }
            val expected = size.toInt()
            val out = ByteArray(expected)
            var offset = 0
            FileInputStream(file).use { fis ->
                while (offset < expected) {
                    val read = fis.read(out, offset, minOf(IO_BUFFER_SIZE, expected - offset))
                    if (read <= 0) break
                    offset += read
                }
            }
            if (offset != expected) {
                throw IOException("Leitura incompleta do arquivo '${file.name}' ($offset de $expected bytes).")
            }
            return out
        }

        internal fun writeBytesChunked(bytes: ByteArray, outputStream: OutputStream) {
            var offset = 0
            while (offset < bytes.size) {
                val len = minOf(IO_BUFFER_SIZE, bytes.size - offset)
                outputStream.write(bytes, offset, len)
                offset += len
            }
        }

        private fun resolveAppVersion(context: Context): String {
            return try {
                val pkgInfo = context.packageManager.getPackageInfo(context.packageName, 0)
                pkgInfo.versionName?.takeIf { it.isNotBlank() } ?: DEFAULT_APP_VERSION
            } catch (_: Throwable) {
                DEFAULT_APP_VERSION
            }
        }

        private const val DIAGNOSTIC_TAG = "VexFinBackupDiag"
        private val REF_ERROR_PATTERN = Regex("Referência inválida em ([a-z_]+)\\([^)]*\\)\\.([a-zA-Z0-9_]+)")

        internal fun classifyValidationErrorAnonymously(rawError: String): String {
            REF_ERROR_PATTERN.find(rawError)?.let { match ->
                return "invalid_ref(table=${match.groupValues[1]},field=${match.groupValues[2]})"
            }
            return when {
                rawError.contains("Arquivo físico ausente", ignoreCase = true) -> "missing_attachment_file"
                rawError.contains("SHA-256", ignoreCase = true) -> "sha256_mismatch"
                rawError.contains("Parcelamento", ignoreCase = true) -> "installment_inconsistency"
                rawError.contains("Chave primária duplicada", ignoreCase = true) -> "duplicate_primary_key"
                rawError.contains("adx_attachments", ignoreCase = true) -> "attachment_validation_error"
                else -> "validation_error"
            }
        }

        internal fun logExportDiagnostic(
            stage: String,
            revision: Long,
            payload: VexFinBackupPayload?,
            errorSummary: List<String>
        ) {
            val countsPart = if (payload != null) {
                "counts[acc=${payload.accounts.size},cat=${payload.categories.size},tx=${payload.transactions.size}," +
                    "veh=${payload.vehicles.size},vev=${payload.vehicleEvents.size},reimb=${payload.reimbursements.size}," +
                    "per=${payload.financialPeriods.size},aud=${payload.auditLogs.size},adxLog=${payload.adxImportLogs.size}," +
                    "adxPkg=${payload.adxPackageHistory.size},adxMap=${payload.adxEntityMappings.size}," +
                    "adxConf=${payload.adxConflicts.size},adxRec=${payload.adxReceiptHistory.size},adxAtt=${payload.adxAttachments.size}]"
            } else {
                "counts[unavailable]"
            }
            val classes = errorSummary.distinct().take(6).joinToString(",")
            val msg = "stage=$stage rev=$revision errorCount=${errorSummary.size} classes=[$classes] $countsPart"
            runCatching { android.util.Log.w(DIAGNOSTIC_TAG, msg) }
        }
    }
}
