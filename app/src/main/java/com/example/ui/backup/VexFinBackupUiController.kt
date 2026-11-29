package com.example.ui.backup

import com.example.data.backup.ManualExportAuditOutcome
import com.example.data.backup.VexFinBackupCoordinator
import com.example.data.backup.VexFinBackupManager
import com.example.data.backup.VexFinPreparedExport
import com.example.data.local.VexFinDatabase
import com.example.domain.backup.DatabaseOccupancyCounts
import com.example.domain.backup.DatabaseOccupancyResult
import com.example.domain.backup.ManualBackupStatus
import com.example.domain.backup.VexFinBackupCodec
import com.example.domain.backup.VexFinBackupContract
import com.example.domain.backup.VexFinBackupRestoreOutcome
import com.example.domain.backup.VexFinBackupTableCounts
import com.example.domain.backup.VexFinBackupValidationResult
import com.example.domain.backup.VexFinParsedBackup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

enum class VexFinBackupOperationKind {
    EXPORT,
    RESTORE
}

/**
 * Validated metadata preview shown to the user before executing any restore.
 */
data class VexFinBackupPreviewInfo(
    val sourceFileName: String,
    val sourceSizeBytes: Long?,
    val formatIdentifier: String,
    val formatVersion: Int,
    val schemaVersion: Int,
    val createdAtMillis: Long,
    val appVersion: String,
    val recordCounts: VexFinBackupTableCounts,
    val attachmentCount: Int,
    val integrityVerified: Boolean,
    val rootSha256Short: String,
    val archiveSha256Short: String,
    val compatibilityWarnings: List<String>,
    val hasPublicAdxPairing: Boolean
)

/**
 * Explicit UI state machine for VexFin full-backup export and restore flows (Stage 3).
 *
 * Covers every required lifecycle state without synthetic percentages:
 * Idle, SelectingFile, Inspecting, AwaitingConfirmation, Restoring, Exporting,
 * Success, Error, and Cancelled.
 */
sealed class VexFinBackupUiState {
    data object Idle : VexFinBackupUiState()

    data class SelectingFile(
        val operation: VexFinBackupOperationKind,
        val suggestedFileName: String? = null,
        val launchToken: Long = 0L
    ) : VexFinBackupUiState()

    data class Inspecting(
        val sourceFileName: String? = null,
        val statusLabel: String = "Validando integridade e estrutura do backup..."
    ) : VexFinBackupUiState()

    /**
     * Validated backup ready for restore decision:
     * - [requiresOverwriteConfirmation] == true: database is occupied (real or demo records);
     *   requires explicit destructive confirmation and runs automatic safety backup first.
     * - [requiresOverwriteConfirmation] == false: database is empty (only structural defaults);
     *   shows backup summary and allows starting restore directly without overwrite confirmation.
     */
    data class AwaitingConfirmation(
        val preview: VexFinBackupPreviewInfo,
        val requiresOverwriteConfirmation: Boolean,
        val currentOccupancy: DatabaseOccupancyCounts? = null
    ) : VexFinBackupUiState()

    data class Restoring(
        val sourceFileName: String,
        val creatingSafetyBackupFirst: Boolean,
        val statusLabel: String
    ) : VexFinBackupUiState()

    data class Exporting(
        val fileName: String? = null,
        val statusLabel: String = "Gerando e validando backup completo..."
    ) : VexFinBackupUiState()

    data class Success(
        val operation: VexFinBackupOperationKind,
        val title: String,
        val message: String,
        val fileName: String? = null,
        val fileSizeBytes: Long? = null,
        val recordCounts: VexFinBackupTableCounts? = null,
        val attachmentCount: Int = 0,
        val safetyBackupCreated: Boolean = false
    ) : VexFinBackupUiState()

    data class Error(
        val operation: VexFinBackupOperationKind?,
        val title: String,
        val message: String,
        val details: List<String> = emptyList()
    ) : VexFinBackupUiState()

    data class Cancelled(
        val operation: VexFinBackupOperationKind,
        val message: String
    ) : VexFinBackupUiState()

    val isBusy: Boolean
        get() = this is SelectingFile || this is Inspecting || this is Restoring || this is Exporting
}

/**
 * Abstraction over Android SAF `ContentResolver` read access (`OpenDocument` URI).
 * Opens a fresh stream on demand without holding duplicate byte copies in memory.
 */
interface VexFinSafReadSource {
    val displayName: String
    val sizeBytes: Long?
    fun openInputStream(): InputStream
}

/**
 * Abstraction over Android SAF `ContentResolver` write + post-write read-back verification (`CreateDocument` URI).
 */
interface VexFinSafWriteTarget {
    val displayName: String?
    fun openOutputStream(): OutputStream
    fun openVerificationInputStream(): InputStream?
    fun queryWrittenSizeBytes(): Long?
}

/**
 * Stage 3 UI/SAF coordinator wired directly to the existing Stage 1 ([VexFinBackupCodec])
 * and Stage 2 ([VexFinBackupManager]) engines.
 *
 * Guarantees:
 * - Zero reimplementation of codec, DAO, occupancy detection, safety backup, or transactional restore.
 * - Rejects concurrent operations and rapid double-taps deterministically.
 * - Never executes restore before explicit confirmation when the database is occupied.
 * - Blocks restore fail-closed on [DatabaseOccupancyResult.QueryFailure].
 * - Re-validates every SAF-exported file via [VexFinBackupCodec.decodeAndValidateStream].
 * - Sanitizes all user-facing error messages so internal paths, stack traces, and sensitive data never leak.
 */
class VexFinBackupUiController(
    private val backupManager: VexFinBackupManager,
    private val currentAppVersion: String = VexFinBackupManager.DEFAULT_APP_VERSION,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onRestoreSucceeded: () -> Unit = {},
    private val backupCoordinator: VexFinBackupCoordinator? = null
) {
    private val _uiState = MutableStateFlow<VexFinBackupUiState>(VexFinBackupUiState.Idle)
    val uiState: StateFlow<VexFinBackupUiState> = _uiState.asStateFlow()

    // Atomic gate prevents rapid double-taps and overlapping coroutines before Mutex acquisition.
    private val activeWorkGuard = AtomicBoolean(false)

    // Held only between prepareFullExport() and CreateDocument completion/cancellation.
    @Volatile
    private var preparedExport: VexFinPreparedExport.Ready? = null

    // Held only between OpenDocument inspection and restore confirmation/cancellation.
    @Volatile
    private var pendingRestoreSource: VexFinSafReadSource? = null

    @Volatile
    private var pendingRestorePreview: VexFinBackupPreviewInfo? = null

    @Volatile
    private var pendingRequiresOverwriteConfirmation: Boolean = true

    @Volatile
    private var launchCounter: Long = 0L

    // =========================================================================
    // 1. EXPORT FLOW (Prepare -> SAF CreateDocument -> Stream Write -> Re-validate)
    // =========================================================================

    /**
     * Step 1-2 of Export: generates and validates the complete ".vexfin" snapshot via
     * [VexFinBackupManager.prepareFullExport] (read-only on DB), then transitions to
     * [VexFinBackupUiState.SelectingFile] so the UI opens SAF `CreateDocument`.
     */
    suspend fun startExportPreparation(): Boolean {
        backupCoordinator?.cancelPendingDebouncedAutoBackup()
        if (!acquireWorkGate()) return false
        clearPendingRestoreState()
        preparedExport = null
        backupCoordinator?.onManualExportStarted()
        _uiState.value = VexFinBackupUiState.Exporting(
            statusLabel = "Preparando e validando snapshot completo..."
        )
        return try {
            val result = backupManager.prepareFullExport()
            when (result) {
                is VexFinPreparedExport.Error -> {
                    val safeMsg = sanitizeUserError(result.message)
                    val safeClasses = result.details.map(VexFinBackupManager::classifyValidationErrorAnonymously).distinct()
                    runCatching {
                        android.util.Log.w(
                            "VexFinBackupUiDiag",
                            "stage=EXPORT_PREP_ERROR detailCount=${result.details.size} classes=$safeClasses"
                        )
                    }
                    backupCoordinator?.onManualExportFailedBeforeWrite(safeMsg)
                    _uiState.value = VexFinBackupUiState.Error(
                        operation = VexFinBackupOperationKind.EXPORT,
                        title = "Falha ao preparar backup",
                        message = safeMsg,
                        details = result.details.map(::sanitizeUserError).filter { it.isNotBlank() }
                    )
                    activeWorkGuard.set(false)
                    false
                }
                is VexFinPreparedExport.Ready -> {
                    preparedExport = result
                    val token = ++launchCounter
                    // Keep activeWorkGuard held while SAF picker is open so concurrent ops are blocked.
                    _uiState.value = VexFinBackupUiState.SelectingFile(
                        operation = VexFinBackupOperationKind.EXPORT,
                        suggestedFileName = result.fileName,
                        launchToken = token
                    )
                    true
                }
            }
        } catch (t: Throwable) {
            if (t is CancellationException) {
                activeWorkGuard.set(false)
                throw t
            }
            runCatching {
                android.util.Log.w(
                    "VexFinBackupUiDiag",
                    "stage=EXPORT_PREP_EXCEPTION type=${t::class.java.simpleName}"
                )
            }
            val msg = "Não foi possível preparar os dados para exportação. Tente novamente."
            backupCoordinator?.onManualExportFailedBeforeWrite(msg)
            _uiState.value = VexFinBackupUiState.Error(
                operation = VexFinBackupOperationKind.EXPORT,
                title = "Falha ao preparar backup",
                message = msg
            )
            activeWorkGuard.set(false)
            false
        }
    }

    /**
     * Called when the user cancels the SAF `CreateDocument` picker.
     * Ends cleanly with [VexFinBackupUiState.Cancelled], zero error, and zero DB mutation.
     */
    fun onExportCancelled() {
        val current = _uiState.value
        if (current !is VexFinBackupUiState.SelectingFile || current.operation != VexFinBackupOperationKind.EXPORT) {
            return
        }
        preparedExport = null
        activeWorkGuard.set(false)
        _uiState.value = VexFinBackupUiState.Cancelled(
            operation = VexFinBackupOperationKind.EXPORT,
            message = "Exportação cancelada. Nenhum arquivo foi gravado e os dados permanecem inalterados."
        )
    }

    suspend fun onExportCancelledAndSync() {
        onExportCancelled()
        backupCoordinator?.onManualExportCancelled()
        if (backupCoordinator?.state?.value?.autoBackupStatus == com.example.domain.backup.AutoBackupStatus.PENDING) {
            backupCoordinator.scheduleDebouncedAutoBackup()
        }
    }

    /**
     * Step 4-6 of Export: writes the validated ".vexfin" bytes to the SAF destination via
     * [VexFinSafWriteTarget.openOutputStream] and re-reads/re-validates the written file via
     * [VexFinBackupCodec.decodeAndValidateStream] to guarantee post-write integrity.
     */
    suspend fun completeExportToSafTarget(target: VexFinSafWriteTarget) {
        val snapshot = preparedExport
        val current = _uiState.value
        if (snapshot == null ||
            current !is VexFinBackupUiState.SelectingFile ||
            current.operation != VexFinBackupOperationKind.EXPORT
        ) {
            return
        }

        val resolvedDisplayName = target.displayName?.takeIf { it.isNotBlank() } ?: snapshot.fileName
        _uiState.value = VexFinBackupUiState.Exporting(
            fileName = resolvedDisplayName,
            statusLabel = "Gravando e verificando integridade do arquivo..."
        )

        try {
            var concurrentMutationPending = false
            val verifiedSizeBytes = withContext(ioDispatcher) {
                // 1. Stream-write prepared ".vexfin" bytes to SAF OutputStream in 16 KB chunks
                target.openOutputStream().use { out ->
                    var offset = 0
                    val chunkSize = 16 * 1024
                    while (offset < snapshot.archiveBytes.size) {
                        val len = minOf(chunkSize, snapshot.archiveBytes.size - offset)
                        out.write(snapshot.archiveBytes, offset, len)
                        offset += len
                    }
                    out.flush()
                }

                backupCoordinator?.onManualExportWrittenAwaitingAudit(resolvedDisplayName)
                _uiState.value = VexFinBackupUiState.Exporting(
                    fileName = resolvedDisplayName,
                    statusLabel = "Executando auditoria completa pós-gravação..."
                )

                // 2. Mandatory post-write verification & audit by re-opening the written SAF document
                val verifyStream = target.openVerificationInputStream()
                    ?: throw IOException("Não foi possível reabrir o arquivo gravado para confirmação de integridade.")

                val reportedSize = target.queryWrittenSizeBytes()
                if (backupCoordinator != null) {
                    val outcome = backupCoordinator.auditAndFinalizeManualExport(
                        reopenedStream = verifyStream,
                        actualWrittenSizeBytes = reportedSize,
                        fileName = resolvedDisplayName,
                        preparedSnapshot = snapshot
                    )
                    when (outcome) {
                        is ManualExportAuditOutcome.Failed -> {
                            throw IOException(outcome.message)
                        }
                        is ManualExportAuditOutcome.Passed -> {
                            concurrentMutationPending = outcome.pendingDueToConcurrentMutation
                        }
                    }
                } else {
                    val revalidated = verifyStream.use { input ->
                        VexFinBackupCodec.decodeAndValidateStream(input)
                    }
                    when (revalidated) {
                        is VexFinBackupValidationResult.Invalid -> {
                            throw IOException(
                                "O arquivo gravado falhou na verificação pós-gravação: ${revalidated.errors.firstOrNull() ?: "conteúdo inconsistente"}."
                            )
                        }
                        is VexFinBackupValidationResult.Valid -> {
                            val parsed = revalidated.backup
                            if (!parsed.archiveSha256.equals(snapshot.archiveSha256, ignoreCase = true) ||
                                !parsed.integrity.rootSha256.equals(snapshot.rootSha256, ignoreCase = true)
                            ) {
                                throw IOException("O arquivo gravado não corresponde à assinatura de integridade esperada.")
                            }
                        }
                    }
                }

                reportedSize?.takeIf { it > 0L } ?: snapshot.sizeBytes
            }

            preparedExport = null
            activeWorkGuard.set(false)
            _uiState.value = VexFinBackupUiState.Success(
                operation = VexFinBackupOperationKind.EXPORT,
                title = "Backup exportado e auditado com sucesso",
                message = if (concurrentMutationPending) {
                    "Arquivo '.vexfin' gravado e aprovado na auditoria, porém alterações feitas durante a exportação mantêm uma nova pendência manual."
                } else {
                    "Arquivo '.vexfin' gravado, reaberto e aprovado integralmente na auditoria pós-backup."
                },
                fileName = resolvedDisplayName,
                fileSizeBytes = verifiedSizeBytes,
                recordCounts = snapshot.manifest.recordCounts,
                attachmentCount = snapshot.manifest.attachments.size,
                safetyBackupCreated = false
            )
        } catch (t: Throwable) {
            if (t is CancellationException) {
                preparedExport = null
                activeWorkGuard.set(false)
                throw t
            }
            val safeError = sanitizeUserError(
                t.message ?: "Não foi possível gravar ou verificar o arquivo de backup no local escolhido."
            )
            if (backupCoordinator != null && backupCoordinator.state.value.manualBackupStatus != ManualBackupStatus.FAILED) {
                backupCoordinator.onManualExportFailedBeforeWrite(safeError)
            }
            preparedExport = null
            activeWorkGuard.set(false)
            _uiState.value = VexFinBackupUiState.Error(
                operation = VexFinBackupOperationKind.EXPORT,
                title = "Erro ao gravar ou auditar backup",
                message = safeError
            )
        }
    }

    // =========================================================================
    // 2. RESTORE FLOW (SAF OpenDocument -> Inspect + Occupancy -> Confirm -> Restore)
    // =========================================================================

    /**
     * Step 1-2 of Restore: enters [VexFinBackupUiState.SelectingFile] so the UI launches SAF `OpenDocument`.
     * Rejects invocation if another operation is already active.
     */
    fun beginRestoreFileSelection(): Boolean {
        backupCoordinator?.cancelPendingDebouncedAutoBackup()
        if (!acquireWorkGate()) return false
        preparedExport = null
        clearPendingRestoreState()
        val token = ++launchCounter
        _uiState.value = VexFinBackupUiState.SelectingFile(
            operation = VexFinBackupOperationKind.RESTORE,
            launchToken = token
        )
        return true
    }

    /**
     * Called when the user cancels the SAF `OpenDocument` picker.
     */
    fun onRestoreSelectionCancelled() {
        val current = _uiState.value
        if (current !is VexFinBackupUiState.SelectingFile || current.operation != VexFinBackupOperationKind.RESTORE) {
            return
        }
        clearPendingRestoreState()
        activeWorkGuard.set(false)
        _uiState.value = VexFinBackupUiState.Cancelled(
            operation = VexFinBackupOperationKind.RESTORE,
            message = "Seleção de backup cancelada. Os dados atuais não foram alterados."
        )
    }

    /**
     * Inspects an internal private auto-backup file using the exact same validation + occupancy
     * confirmation flow without bypassing overwrite protections.
     */
    suspend fun inspectInternalAutoBackupFile(file: File) {
        backupCoordinator?.cancelPendingDebouncedAutoBackup()
        if (!acquireWorkGate()) return
        preparedExport = null
        clearPendingRestoreState()
        val fileSource = object : VexFinSafReadSource {
            override val displayName: String = file.name
            override val sizeBytes: Long? = file.length()
            override fun openInputStream(): InputStream = FileInputStream(file)
        }
        inspectSelectedRestoreSource(fileSource, alreadyHoldsGate = true)
    }

    /**
     * Step 3-6 of Restore: streams the selected SAF document directly through
     * [VexFinBackupCodec.decodeAndValidateStream] (no duplicate in-memory byte copy),
     * then checks current database occupancy via [VexFinBackupManager.inspectDatabaseOccupancy].
     */
    suspend fun inspectSelectedRestoreSource(
        source: VexFinSafReadSource,
        alreadyHoldsGate: Boolean = false
    ) {
        val current = _uiState.value
        if (!alreadyHoldsGate &&
            (current !is VexFinBackupUiState.SelectingFile || current.operation != VexFinBackupOperationKind.RESTORE)
        ) {
            // Also guard against direct invocation while busy with another operation
            if (!acquireWorkGate()) return
        }

        val safeName = sanitizeDisplayName(source.displayName)
        _uiState.value = VexFinBackupUiState.Inspecting(
            sourceFileName = safeName,
            statusLabel = "Validando integridade, manifesto e referências do backup..."
        )

        try {
            // 1. Stream-validate directly through Stage 1 codec without creating intermediate copies
            val validation: VexFinBackupValidationResult = withContext(ioDispatcher) {
                val maxRawBytes = VexFinBackupContract.MAX_TOTAL_UNCOMPRESSED_BYTES + 1024L * 1024L
                val declaredSize = source.sizeBytes
                if (declaredSize != null && declaredSize > maxRawBytes) {
                    return@withContext VexFinBackupValidationResult.Invalid(
                        listOf("O arquivo selecionado excede o tamanho máximo suportado pelo VexFin.")
                    )
                }
                source.openInputStream().use { input ->
                    VexFinBackupCodec.decodeAndValidateStream(input)
                }
            }

            val parsed: VexFinParsedBackup = when (validation) {
                is VexFinBackupValidationResult.Invalid -> {
                    clearPendingRestoreState()
                    activeWorkGuard.set(false)
                    _uiState.value = VexFinBackupUiState.Error(
                        operation = VexFinBackupOperationKind.RESTORE,
                        title = "Backup inválido ou corrompido",
                        message = "O arquivo selecionado não passou na validação de integridade do VexFin.",
                        details = validation.errors.map(::sanitizeUserError).filter { it.isNotBlank() }.take(6)
                    )
                    return
                }
                is VexFinBackupValidationResult.Valid -> validation.backup
            }

            // 2. Inspect current DB occupancy via Stage 2 fail-closed method
            _uiState.value = VexFinBackupUiState.Inspecting(
                sourceFileName = safeName,
                statusLabel = "Verificando estado atual do banco de dados..."
            )
            val occupancy = backupManager.inspectDatabaseOccupancy()

            val preview = buildPreviewInfo(
                sourceFileName = safeName,
                sourceSizeBytes = source.sizeBytes,
                parsed = parsed
            )

            when (occupancy) {
                is DatabaseOccupancyResult.QueryFailure -> {
                    clearPendingRestoreState()
                    activeWorkGuard.set(false)
                    _uiState.value = VexFinBackupUiState.Error(
                        operation = VexFinBackupOperationKind.RESTORE,
                        title = "Restauração bloqueada por segurança",
                        message = "Não foi possível verificar se o banco de dados atual possui registros. Por segurança, a restauração foi bloqueada e nenhum dado foi alterado."
                    )
                }
                is DatabaseOccupancyResult.Occupied -> {
                    pendingRestoreSource = source
                    pendingRestorePreview = preview
                    pendingRequiresOverwriteConfirmation = true
                    activeWorkGuard.set(false)
                    _uiState.value = VexFinBackupUiState.AwaitingConfirmation(
                        preview = preview,
                        requiresOverwriteConfirmation = true,
                        currentOccupancy = occupancy.counts
                    )
                }
                is DatabaseOccupancyResult.Empty -> {
                    pendingRestoreSource = source
                    pendingRestorePreview = preview
                    pendingRequiresOverwriteConfirmation = false
                    activeWorkGuard.set(false)
                    _uiState.value = VexFinBackupUiState.AwaitingConfirmation(
                        preview = preview,
                        requiresOverwriteConfirmation = false,
                        currentOccupancy = null
                    )
                }
            }
        } catch (t: Throwable) {
            if (t is CancellationException) {
                clearPendingRestoreState()
                activeWorkGuard.set(false)
                throw t
            }
            clearPendingRestoreState()
            activeWorkGuard.set(false)
            _uiState.value = VexFinBackupUiState.Error(
                operation = VexFinBackupOperationKind.RESTORE,
                title = "Erro ao ler arquivo de backup",
                message = sanitizeUserError(t.message ?: "Não foi possível ler o arquivo selecionado.")
            )
        }
    }

    /**
     * Executes transactional restore through [VexFinBackupManager.restoreFromStream] ONLY when:
     * - State is [VexFinBackupUiState.AwaitingConfirmation]
     * - No concurrent operation is active
     * - If the DB is occupied ([pendingRequiresOverwriteConfirmation] == true),
     *   [explicitOverwriteConfirmation] MUST be `true`!
     */
    suspend fun executePendingRestore(explicitOverwriteConfirmation: Boolean): Boolean {
        val current = _uiState.value
        if (current !is VexFinBackupUiState.AwaitingConfirmation) return false

        val source = pendingRestoreSource ?: return false
        val preview = pendingRestorePreview ?: current.preview
        val needsOverwriteConfirmation = pendingRequiresOverwriteConfirmation

        // Hard safety invariant: NEVER call transactional restore on an occupied DB without explicit confirmation.
        if (needsOverwriteConfirmation && !explicitOverwriteConfirmation) {
            return false
        }

        if (!acquireWorkGate()) return false

        _uiState.value = VexFinBackupUiState.Restoring(
            sourceFileName = preview.sourceFileName,
            creatingSafetyBackupFirst = needsOverwriteConfirmation,
            statusLabel = if (needsOverwriteConfirmation) {
                "Criando backup de segurança e restaurando dados..."
            } else {
                "Restaurando dados do backup..."
            }
        )

        return try {
            val outcome = withContext(ioDispatcher) {
                source.openInputStream().use { stream ->
                    backupManager.restoreFromStream(
                        inputStream = stream,
                        confirmedOverwrite = needsOverwriteConfirmation && explicitOverwriteConfirmation
                    )
                }
            }

            when (outcome) {
                is VexFinBackupRestoreOutcome.Restored -> {
                    clearPendingRestoreState()
                    activeWorkGuard.set(false)
                    backupCoordinator?.onRestoreCompleted(outcome.manifest)
                    onRestoreSucceeded()
                    _uiState.value = VexFinBackupUiState.Success(
                        operation = VexFinBackupOperationKind.RESTORE,
                        title = "Restauração concluída com sucesso",
                        message = if (outcome.safetyBackupPath != null) {
                            "Os dados foram restaurados integralmente. Um backup de segurança do estado anterior foi salvo e validado no dispositivo."
                        } else {
                            "Os dados do backup foram restaurados integralmente."
                        },
                        fileName = preview.sourceFileName,
                        fileSizeBytes = preview.sourceSizeBytes,
                        recordCounts = outcome.manifest.recordCounts,
                        attachmentCount = outcome.manifest.attachments.size,
                        safetyBackupCreated = outcome.safetyBackupPath != null
                    )
                    true
                }
                is VexFinBackupRestoreOutcome.RequiresConfirmation -> {
                    // DB became occupied between preview and execution -> enforce explicit confirmation!
                    pendingRequiresOverwriteConfirmation = true
                    activeWorkGuard.set(false)
                    _uiState.value = VexFinBackupUiState.AwaitingConfirmation(
                        preview = preview,
                        requiresOverwriteConfirmation = true,
                        currentOccupancy = outcome.currentOccupancy
                    )
                    false
                }
                is VexFinBackupRestoreOutcome.Error -> {
                    clearPendingRestoreState()
                    activeWorkGuard.set(false)
                    _uiState.value = VexFinBackupUiState.Error(
                        operation = VexFinBackupOperationKind.RESTORE,
                        title = "Falha na restauração",
                        message = sanitizeUserError(outcome.message),
                        details = outcome.details.map(::sanitizeUserError).filter { it.isNotBlank() }.take(5)
                    )
                    false
                }
            }
        } catch (t: Throwable) {
            if (t is CancellationException) {
                activeWorkGuard.set(false)
                throw t
            }
            clearPendingRestoreState()
            activeWorkGuard.set(false)
            _uiState.value = VexFinBackupUiState.Error(
                operation = VexFinBackupOperationKind.RESTORE,
                title = "Erro ao restaurar backup",
                message = sanitizeUserError(t.message ?: "Não foi possível ler ou restaurar o arquivo selecionado.")
            )
            false
        }
    }

    /**
     * Cancels a pending restore preview/confirmation dialog without altering database data.
     */
    fun cancelPendingRestore() {
        val current = _uiState.value
        if (current !is VexFinBackupUiState.AwaitingConfirmation) return
        clearPendingRestoreState()
        _uiState.value = VexFinBackupUiState.Cancelled(
            operation = VexFinBackupOperationKind.RESTORE,
            message = "Restauração cancelada. Nenhum dado foi modificado."
        )
    }

    /**
     * Dismisses terminal states (Success, Error, Cancelled) back to Idle.
     * Ignored while any operation is busy.
     */
    fun dismissTerminalState() {
        val current = _uiState.value
        if (current.isBusy || current is VexFinBackupUiState.AwaitingConfirmation) return
        _uiState.value = VexFinBackupUiState.Idle
    }

    /**
     * Clears a stale EXPORT Success banner when subsequent persisted data mutations reactivate
     * `manualBackupPending`, preventing contradictory "Backup exportado com sucesso" vs pending UI.
     */
    fun clearStaleExportSuccessIfPending() {
        val current = _uiState.value
        if (current is VexFinBackupUiState.Success && current.operation == VexFinBackupOperationKind.EXPORT) {
            _uiState.value = VexFinBackupUiState.Idle
        }
    }

    // =========================================================================
    // INTERNAL HELPERS
    // =========================================================================

    private fun acquireWorkGate(): Boolean {
        if (_uiState.value.isBusy || backupManager.isOperationInProgress()) return false
        return activeWorkGuard.compareAndSet(false, true)
    }

    private fun clearPendingRestoreState() {
        pendingRestoreSource = null
        pendingRestorePreview = null
        pendingRequiresOverwriteConfirmation = true
    }

    private fun buildPreviewInfo(
        sourceFileName: String,
        sourceSizeBytes: Long?,
        parsed: VexFinParsedBackup
    ): VexFinBackupPreviewInfo {
        val manifest = parsed.manifest
        val warnings = mutableListOf<String>()

        if (manifest.appVersion.isNotBlank() && manifest.appVersion != currentAppVersion) {
            warnings.add(
                "Backup gerado na versão ${manifest.appVersion} do aplicativo (versão atual: $currentAppVersion). Compatível com o esquema v${manifest.schemaVersion}."
            )
        }
        val defaultCategoryIds = VexFinDatabase.defaultStructuralCategories().map { it.id }.toSet()
        val backupCategoryIds = parsed.payload.categories.map { it.id }.toSet()
        val missingDefaultCount = defaultCategoryIds.count { it !in backupCategoryIds }
        if (missingDefaultCount > 0) {
            warnings.add(
                "$missingDefaultCount categoria(s) estrutural(is) padrão ausente(s) serão completadas automaticamente sem alterar as categorias do backup."
            )
        }
        val hasDemoRecords = parsed.payload.accounts.any { it.isDemoData } ||
            parsed.payload.transactions.any { it.isDemoData } ||
            parsed.payload.vehicles.any { it.isDemoData }
        if (hasDemoRecords) {
            warnings.add("Este backup contém registros marcados como demonstração (DEMO), que serão preservados.")
        }
        if (parsed.payload.publicAdxPairing != null) {
            warnings.add("Contém metadado público de pareamento ADX (chaves privadas do dispositivo nunca são exportadas).")
        }

        return VexFinBackupPreviewInfo(
            sourceFileName = sourceFileName,
            sourceSizeBytes = sourceSizeBytes,
            formatIdentifier = manifest.format,
            formatVersion = manifest.formatVersion,
            schemaVersion = manifest.schemaVersion,
            createdAtMillis = manifest.createdAtMillis,
            appVersion = manifest.appVersion,
            recordCounts = manifest.recordCounts,
            attachmentCount = manifest.attachments.size,
            integrityVerified = true,
            rootSha256Short = parsed.integrity.rootSha256.take(16).uppercase(),
            archiveSha256Short = parsed.archiveSha256.take(16).uppercase(),
            compatibilityWarnings = warnings,
            hasPublicAdxPairing = parsed.payload.publicAdxPairing != null
        )
    }

    companion object {
        private val INTERNAL_PATH_REGEX = Regex(
            "(?:/[\\w.-]+)+(?:/[\\w.-]*)*|[A-Za-z]:\\\\[^\\s\"']+|file://[^\\s\"']+"
        )
        private val EXCEPTION_PREFIX_REGEX = Regex(
            "(?:java|kotlin|android|androidx)\\.[\\w.$]+Exception:\\s*"
        )
        private val STACK_TRACE_REGEX = Regex("\\s+at\\s+[\\w.$]+\\([^)]*\\)")

        internal fun sanitizeDisplayName(name: String?): String {
            val cleaned = name
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                ?.trim()
                .orEmpty()
            return cleaned.ifBlank { "backup${VexFinBackupContract.FILE_EXTENSION}" }
        }

        /**
         * Strips internal file system paths, stack traces, and raw JVM/Android exception class names
         * so the UI never leaks sensitive storage paths or technical traces to end users.
         */
        internal fun sanitizeUserError(raw: String): String {
            val cleaned = raw
                .replace(STACK_TRACE_REGEX, "")
                .replace(EXCEPTION_PREFIX_REGEX, "")
                .replace(INTERNAL_PATH_REGEX, "[armazenamento interno]")
                .replace(Regex("Backup de segurança preservado em:.*"), "Backup de segurança preservado no dispositivo.")
                .replace(Regex("\\s+"), " ")
                .trim()
            return if (cleaned.isBlank()) {
                "Ocorreu uma falha inesperada durante a operação. Tente novamente."
            } else {
                cleaned
            }
        }
    }
}
