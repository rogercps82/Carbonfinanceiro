package com.example.ui.components

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.domain.backup.AutoBackupCopyMetadata
import com.example.domain.backup.DatabaseOccupancyCounts
import com.example.domain.backup.VexFinBackupContract
import com.example.domain.backup.VexFinBackupControlState
import com.example.domain.backup.VexFinBackupTableCounts
import com.example.ui.backup.VexFinBackupOperationKind
import com.example.ui.backup.VexFinBackupPreviewInfo
import com.example.ui.backup.VexFinBackupUiState
import com.example.ui.backup.VexFinSafReadSource
import com.example.ui.backup.VexFinSafWriteTarget
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Android SAF ContentResolver adapter for reading a selected ".vexfin" document on demand
 * without requiring broad storage permissions or holding extra copies in memory.
 */
private class ContentResolverSafReadSource(
    private val contentResolver: ContentResolver,
    private val uri: Uri
) : VexFinSafReadSource {

    private val metadata: Pair<String, Long?> by lazy { querySafDocumentMetadata(contentResolver, uri) }

    override val displayName: String
        get() = metadata.first

    override val sizeBytes: Long?
        get() = metadata.second

    override fun openInputStream(): InputStream =
        contentResolver.openInputStream(uri)
            ?: throw IOException("Não foi possível abrir o arquivo selecionado para leitura.")
}

/**
 * Android SAF ContentResolver adapter for writing a ".vexfin" backup and re-opening it
 * immediately afterwards to validate post-write integrity with [com.example.domain.backup.VexFinBackupCodec].
 */
private class ContentResolverSafWriteTarget(
    private val contentResolver: ContentResolver,
    private val uri: Uri
) : VexFinSafWriteTarget {

    override val displayName: String?
        get() = querySafDocumentMetadata(contentResolver, uri).first

    override fun openOutputStream(): OutputStream {
        val stream = try {
            contentResolver.openOutputStream(uri, "wt")
        } catch (_: Exception) {
            null
        } ?: contentResolver.openOutputStream(uri)
        return stream ?: throw IOException("Não foi possível abrir o destino escolhido para gravação.")
    }

    override fun openVerificationInputStream(): InputStream? =
        try {
            contentResolver.openInputStream(uri)
        } catch (_: Exception) {
            null
        }

    override fun queryWrittenSizeBytes(): Long? =
        querySafDocumentMetadata(contentResolver, uri).second
}

private fun querySafDocumentMetadata(contentResolver: ContentResolver, uri: Uri): Pair<String, Long?> {
    var name = "backup${VexFinBackupContract.FILE_EXTENSION}"
    var size: Long? = null
    try {
        contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIdx >= 0) {
                    val resolved = cursor.getString(nameIdx)
                    if (!resolved.isNullOrBlank()) name = resolved
                }
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    val rawSize = cursor.getLong(sizeIdx)
                    if (rawSize >= 0L) size = rawSize
                }
            }
        }
    } catch (_: Exception) {
        // Fallback safely to defaults if the document provider omits OpenableColumns
    }
    return name to size
}

private val PtBrLocale: Locale = Locale.forLanguageTag("pt-BR")

private fun formatBackupDatePtBr(millis: Long): String {
    if (millis <= 0L) return "Indisponível"
    val formatter = SimpleDateFormat("dd/MM/yyyy HH:mm", PtBrLocale)
    return formatter.format(Date(millis))
}

private fun formatFileSizePtBr(bytes: Long?): String {
    if (bytes == null || bytes < 0L) return "Tamanho indisponível"
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(PtBrLocale, "%.1f KB", bytes / 1024.0)
        else -> String.format(PtBrLocale, "%.2f MB", bytes / (1024.0 * 1024.0))
    }
}

/**
 * Dedicated "Backup e Restauração" section integrated into VexFin's brushed-steel & carbon UI.
 *
 * Uses zero-permission Android SAF contracts:
 * - [ActivityResultContracts.CreateDocument] for exporting ".vexfin" backups.
 * - [ActivityResultContracts.OpenDocument] for selecting ".vexfin" backups to inspect and restore.
 */
@Composable
fun VexFinBackupSection(
    uiState: VexFinBackupUiState,
    onStartExport: () -> Unit,
    onExportTargetSelected: (VexFinSafWriteTarget) -> Unit,
    onExportCancelled: () -> Unit,
    onStartRestoreSelect: () -> Unit,
    onRestoreSourceSelected: (VexFinSafReadSource) -> Unit,
    onRestoreSelectCancelled: () -> Unit,
    onConfirmRestore: (Boolean) -> Unit,
    onCancelRestorePreview: () -> Unit,
    onDismissStatus: () -> Unit,
    backupControlState: VexFinBackupControlState = VexFinBackupControlState(),
    onTriggerAutoBackupNow: () -> Unit = {},
    onRestoreAutoCopy: (AutoBackupCopyMetadata) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    val context = LocalContext.current

    // Track last launched SAF token so recompositions never double-launch the system picker
    var lastLaunchedToken by remember { mutableStateOf(-1L) }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(VexFinBackupContract.MIME_TYPE)
    ) { uri ->
        if (uri == null) {
            onExportCancelled()
        } else {
            onExportTargetSelected(ContentResolverSafWriteTarget(context.contentResolver, uri))
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) {
            onRestoreSelectCancelled()
        } else {
            onRestoreSourceSelected(ContentResolverSafReadSource(context.contentResolver, uri))
        }
    }

    LaunchedEffect(uiState) {
        if (uiState is VexFinBackupUiState.SelectingFile && uiState.launchToken != lastLaunchedToken) {
            lastLaunchedToken = uiState.launchToken
            when (uiState.operation) {
                VexFinBackupOperationKind.EXPORT -> {
                    val fileName = uiState.suggestedFileName
                        ?.takeIf { it.isNotBlank() }
                        ?: "vexfin_backup${VexFinBackupContract.FILE_EXTENSION}"
                    createDocumentLauncher.launch(fileName)
                }
                VexFinBackupOperationKind.RESTORE -> {
                    openDocumentLauncher.launch(arrayOf("*/*"))
                }
            }
        }
    }

    val controlsEnabled = !uiState.isBusy && uiState !is VexFinBackupUiState.AwaitingConfirmation

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        MetallicSteelCard(
            accent = SteelAccent.EMERALD,
            contentPadding = PaddingValues(18.dp),
            modifier = Modifier.testTag("vexfin_backup_restore_card")
        ) {
        // Section Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Backup,
                contentDescription = "Backup e Restauração",
                tint = colors.incomeGreen,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                EngravedLabel(
                    text = "BACKUP INTEGRAL • FORMATO .VEXFIN",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.telemetryCyan
                )
                EngravedText(
                    text = "Backup e Restauração",
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Guarantees Summary inside recessed debossed well
        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 13.dp,
            accent = SteelAccent.CYAN,
            contentPadding = PaddingValues(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                val guarantees = listOf(
                    "Snapshot completo das 14 tabelas Room v3 e anexos físicos (independente do ADX 1.0)",
                    "Integridade criptográfica por SHA-256 e root hash determinístico",
                    "Backup de segurança automático e validado antes de qualquer substituição",
                    "Acesso seguro via Android SAF, sem permissões amplas de armazenamento"
                )
                guarantees.forEach { text ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = null,
                            tint = colors.incomeGreen,
                            modifier = Modifier.size(14.dp)
                        )
                        EngravedLabel(
                            text = text,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textPrimary,
                            maxLines = 2
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Immediate above-the-fold persistent alert whenever data changed after last manual ".vexfin" export
        if (backupControlState.manualBackupPending) {
            DebossedWellBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vexfin_backup_pending_inline_notice"),
                cornerRadius = 12.dp,
                accent = SteelAccent.AMBER,
                contentPadding = PaddingValues(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = "Backup manual pendente",
                            tint = colors.warningAmber,
                            modifier = Modifier.size(18.dp)
                        )
                        EngravedLabel(
                            text = "BACKUP MANUAL PENDENTE • REV. #${backupControlState.currentRevision}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.warningAmber,
                            maxLines = 2
                        )
                    }
                    EngravedLabel(
                        text = PENDING_MANUAL_BACKUP_MESSAGE,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textPrimary,
                        maxLines = 4
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        // Primary Actions: Export (Positive Green) & Restore (Neutral/Telemetry)
        MetallicButton(
            text = if (uiState is VexFinBackupUiState.Exporting) "Exportando backup..." else "Exportar Backup (.vexfin)",
            icon = Icons.Default.Backup,
            tone = FinancialTone.POSITIVE,
            enabled = controlsEnabled,
            onClick = onStartExport,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vexfin_backup_export_button")
        )

        Spacer(modifier = Modifier.height(8.dp))

        MetallicButton(
            text = if (uiState is VexFinBackupUiState.Inspecting || uiState is VexFinBackupUiState.Restoring) {
                "Processando restauração..."
            } else {
                "Restaurar Backup (.vexfin)"
            },
            icon = Icons.Default.FileOpen,
            tone = FinancialTone.TELEMETRY,
            enabled = controlsEnabled,
            onClick = onStartRestoreSelect,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vexfin_backup_restore_button")
        )

        // Active Progress Banner (NO synthetic percentages)
        when (uiState) {
            is VexFinBackupUiState.SelectingFile -> {
                Spacer(modifier = Modifier.height(12.dp))
                BackupProgressWell(
                    label = if (uiState.operation == VexFinBackupOperationKind.EXPORT) {
                        "Aguardando seleção do local para salvar o backup..."
                    } else {
                        "Aguardando seleção do arquivo '.vexfin'..."
                    },
                    testTag = "vexfin_backup_selecting_banner"
                )
            }
            is VexFinBackupUiState.Exporting -> {
                Spacer(modifier = Modifier.height(12.dp))
                BackupProgressWell(
                    label = uiState.statusLabel,
                    subtitle = uiState.fileName,
                    testTag = "vexfin_backup_exporting_banner"
                )
            }
            is VexFinBackupUiState.Inspecting -> {
                Spacer(modifier = Modifier.height(12.dp))
                BackupProgressWell(
                    label = uiState.statusLabel,
                    subtitle = uiState.sourceFileName,
                    testTag = "vexfin_backup_inspecting_banner"
                )
            }
            is VexFinBackupUiState.Restoring -> {
                Spacer(modifier = Modifier.height(12.dp))
                BackupProgressWell(
                    label = uiState.statusLabel,
                    subtitle = uiState.sourceFileName,
                    testTag = "vexfin_backup_restoring_banner"
                )
            }
            is VexFinBackupUiState.Success -> {
                Spacer(modifier = Modifier.height(12.dp))
                BackupTerminalStatusCard(
                    accent = SteelAccent.EMERALD,
                    icon = Icons.Default.CheckCircle,
                    iconTint = colors.incomeGreen,
                    title = uiState.title,
                    message = uiState.message,
                    extraLines = buildList {
                        uiState.fileName?.let { add("Arquivo: $it") }
                        uiState.fileSizeBytes?.let { add("Tamanho: ${formatFileSizePtBr(it)}") }
                        uiState.recordCounts?.let {
                            add("Registros: ${it.totalRecords} • Anexos: ${uiState.attachmentCount}")
                        }
                        if (uiState.safetyBackupCreated) {
                            add("Backup de segurança do estado anterior salvo e verificado.")
                        }
                    },
                    onDismiss = onDismissStatus,
                    testTag = "vexfin_backup_success_banner"
                )
            }
            is VexFinBackupUiState.Error -> {
                Spacer(modifier = Modifier.height(12.dp))
                BackupTerminalStatusCard(
                    accent = SteelAccent.CRIMSON,
                    icon = Icons.Default.ErrorOutline,
                    iconTint = colors.expenseRedBright,
                    title = uiState.title,
                    message = uiState.message,
                    extraLines = uiState.details,
                    onDismiss = onDismissStatus,
                    testTag = "vexfin_backup_error_banner"
                )
            }
            is VexFinBackupUiState.Cancelled -> {
                Spacer(modifier = Modifier.height(12.dp))
                BackupTerminalStatusCard(
                    accent = SteelAccent.AMBER,
                    icon = Icons.Default.Info,
                    iconTint = colors.warningAmber,
                    title = "Operação cancelada",
                    message = uiState.message,
                    extraLines = emptyList(),
                    onDismiss = onDismissStatus,
                    testTag = "vexfin_backup_cancelled_banner"
                )
            }
            is VexFinBackupUiState.Idle,
            is VexFinBackupUiState.AwaitingConfirmation -> Unit
        }
        }

        // Phase 6: Visual Backup Intelligence, Independent Auto/Manual Controls, Audit Reports & History
        VexFinBackupControlDashboard(
            controlState = backupControlState,
            controlsEnabled = controlsEnabled,
            onTriggerAutoBackupNow = onTriggerAutoBackupNow,
            onRestoreAutoCopy = onRestoreAutoCopy
        )
    }

    // Preview & Confirmation Modal (strictly blocks accidental tap-outside / back dismissal)
    if (uiState is VexFinBackupUiState.AwaitingConfirmation) {
        VexFinBackupRestorePreviewDialog(
            preview = uiState.preview,
            requiresOverwriteConfirmation = uiState.requiresOverwriteConfirmation,
            currentOccupancy = uiState.currentOccupancy,
            onConfirmRestore = onConfirmRestore,
            onCancel = onCancelRestorePreview
        )
    }
}

@Composable
private fun BackupProgressWell(
    label: String,
    subtitle: String? = null,
    testTag: String
) {
    val colors = LocalVexFinColors.current
    DebossedWellBox(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
        cornerRadius = 12.dp,
        accent = SteelAccent.CYAN,
        contentPadding = PaddingValues(14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.4.dp,
                color = colors.telemetryCyan
            )
            Column(modifier = Modifier.weight(1f)) {
                EngravedLabel(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textPrimary,
                    maxLines = 3
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    EngravedLabel(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun BackupTerminalStatusCard(
    accent: SteelAccent,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: androidx.compose.ui.graphics.Color,
    title: String,
    message: String,
    extraLines: List<String>,
    onDismiss: () -> Unit,
    testTag: String
) {
    val colors = LocalVexFinColors.current
    DebossedWellBox(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
        cornerRadius = 12.dp,
        accent = accent,
        contentPadding = PaddingValues(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = iconTint,
                        modifier = Modifier.size(18.dp)
                    )
                    EngravedLabel(
                        text = title,
                        style = MaterialTheme.typography.labelMedium,
                        color = iconTint,
                        maxLines = 2
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("${testTag}_dismiss_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Fechar aviso",
                        tint = colors.steelHighlight,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            EngravedLabel(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textPrimary,
                maxLines = 4
            )
            extraLines.forEach { line ->
                EngravedLabel(
                    text = "• $line",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted,
                    maxLines = 3
                )
            }
        }
    }
}

/**
 * Full pre-restore preview and explicit confirmation dialog.
 *
 * Security & UX guarantees:
 * - `dismissOnClickOutside = false` and `dismissOnBackPress = false` prevent accidental closure/confirmation.
 * - Shows format version, schema version, generation timestamp, per-table counts (all 14 tables),
 *   attachment count, integrity status, and compatibility warnings.
 * - When DB is occupied, requires explicit user checkbox acknowledgment before enabling the red
 *   destructive confirmation button, and clearly informs that a safety backup will be created first.
 * - When DB is empty, shows summary and allows starting restore directly in green without overwrite warning.
 */
@Composable
fun VexFinBackupRestorePreviewDialog(
    preview: VexFinBackupPreviewInfo,
    requiresOverwriteConfirmation: Boolean,
    currentOccupancy: DatabaseOccupancyCounts?,
    onConfirmRestore: (Boolean) -> Unit,
    onCancel: () -> Unit
) {
    val colors = LocalVexFinColors.current
    var explicitOverwriteChecked by remember(preview.archiveSha256Short, requiresOverwriteConfirmation) {
        mutableStateOf(false)
    }

    Dialog(
        onDismissRequest = { /* Intentionally blocked to prevent accidental dismissal */ },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            dismissOnBackPress = false
        )
    ) {
        MetallicSteelCard(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 740.dp)
                .testTag("vexfin_backup_restore_dialog"),
            cornerRadius = 22.dp,
            accent = if (requiresOverwriteConfirmation) SteelAccent.CRIMSON else SteelAccent.EMERALD,
            contentPadding = PaddingValues(18.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        EngravedLabel(
                            text = if (requiresOverwriteConfirmation) {
                                "CONFIRMAÇÃO DE SUBSTITUIÇÃO • BACKUP .VEXFIN"
                            } else {
                                "PRÉ-VISUALIZAÇÃO DO BACKUP • BANCO VAZIO"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (requiresOverwriteConfirmation) colors.expenseRedBright else colors.incomeGreen
                        )
                        EngravedText(
                            text = preview.sourceFileName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1
                        )
                    }
                    IconButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("vexfin_backup_dialog_close_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Cancelar restauração",
                            tint = colors.steelHighlight
                        )
                    }
                }

                // Metadata & Cryptographic Integrity Summary
                DebossedWellBox(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 14.dp,
                    accent = SteelAccent.CYAN,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        EngravedLabel(
                            text = "METADADOS E INTEGRIDADE",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan
                        )
                        JustifiedKeyValueRow(
                            label = "Formato",
                            value = "${preview.formatIdentifier} v${preview.formatVersion}",
                            valueTone = FinancialTone.NEUTRAL
                        )
                        JustifiedKeyValueRow(
                            label = "Esquema do banco",
                            value = "Room v${preview.schemaVersion}",
                            valueTone = FinancialTone.NEUTRAL
                        )
                        JustifiedKeyValueRow(
                            label = "Data de geração",
                            value = formatBackupDatePtBr(preview.createdAtMillis),
                            valueStyle = NumericCompactStyle,
                            valueTone = FinancialTone.NEUTRAL
                        )
                        if (preview.sourceSizeBytes != null) {
                            JustifiedKeyValueRow(
                                label = "Tamanho do arquivo",
                                value = formatFileSizePtBr(preview.sourceSizeBytes),
                                valueStyle = NumericCompactStyle,
                                valueTone = FinancialTone.NEUTRAL
                            )
                        }
                        JustifiedKeyValueRow(
                            label = "Anexos incluídos",
                            value = "${preview.attachmentCount}",
                            valueStyle = NumericCompactStyle,
                            valueTone = FinancialTone.NEUTRAL
                        )
                        EngravedDivider()
                        JustifiedKeyValueRow(
                            label = "Integridade SHA-256",
                            value = if (preview.integrityVerified) "ÍNTEGRO (${preview.rootSha256Short})" else "INVÁLIDO",
                            valueTone = if (preview.integrityVerified) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
                        )
                    }
                }

                // Per-Table Record Counts (all 14 tables)
                BackupTableCountsWell(counts = preview.recordCounts)

                // Compatibility Warnings (if any)
                if (preview.compatibilityWarnings.isNotEmpty()) {
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 14.dp,
                        accent = SteelAccent.AMBER,
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Info,
                                    contentDescription = "Avisos de compatibilidade",
                                    tint = colors.warningAmber,
                                    modifier = Modifier.size(16.dp)
                                )
                                EngravedLabel(
                                    text = "AVISOS DE COMPATIBILIDADE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.warningAmber
                                )
                            }
                            preview.compatibilityWarnings.forEach { warning ->
                                EngravedLabel(
                                    text = "• $warning",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textPrimary,
                                    maxLines = 4
                                )
                            }
                        }
                    }
                }

                // Occupied DB Destructive Warning + Safety Backup Notice + Explicit Confirmation Gate
                if (requiresOverwriteConfirmation) {
                    DebossedWellBox(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vexfin_backup_occupied_warning_box"),
                        cornerRadius = 14.dp,
                        accent = SteelAccent.CRIMSON,
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = "Aviso de substituição",
                                    tint = colors.expenseRedBright,
                                    modifier = Modifier.size(18.dp)
                                )
                                EngravedLabel(
                                    text = "OS DADOS ATUAIS SERÃO SUBSTITUÍDOS",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.expenseRedBright
                                )
                            }
                            EngravedLabel(
                                text = buildOccupiedSummaryText(currentOccupancy),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textPrimary,
                                maxLines = 4
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Security,
                                    contentDescription = null,
                                    tint = colors.incomeGreen,
                                    modifier = Modifier.size(15.dp)
                                )
                                EngravedLabel(
                                    text = "Antes da substituição, o VexFin criará e validará automaticamente um backup de segurança do estado atual.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.incomeGreen,
                                    maxLines = 3
                                )
                            }
                            EngravedDivider()
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(asymmetricChamferShape(8.dp))
                                    .clickable { explicitOverwriteChecked = !explicitOverwriteChecked }
                                    .padding(vertical = 4.dp)
                                    .testTag("vexfin_backup_overwrite_confirm_checkbox_row")
                            ) {
                                Checkbox(
                                    checked = explicitOverwriteChecked,
                                    onCheckedChange = { explicitOverwriteChecked = it },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = colors.expenseRedBright,
                                        uncheckedColor = colors.steelHighlight,
                                        checkmarkColor = colors.obsidianVoid
                                    ),
                                    modifier = Modifier.testTag("vexfin_backup_overwrite_confirm_checkbox")
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                EngravedLabel(
                                    text = "Entendo e confirmo a substituição integral dos dados atuais.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textPrimary,
                                    maxLines = 3
                                )
                            }
                        }
                    }
                } else {
                    // Empty DB — no overwrite confirmation needed
                    DebossedWellBox(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vexfin_backup_empty_db_notice"),
                        cornerRadius = 14.dp,
                        accent = SteelAccent.EMERALD,
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "Banco vazio",
                                tint = colors.incomeGreen,
                                modifier = Modifier.size(18.dp)
                            )
                            EngravedLabel(
                                text = "Banco de dados atual sem registros financeiros. Você pode iniciar a restauração diretamente.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textPrimary,
                                maxLines = 3
                            )
                        }
                    }
                }

                // Action Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MetallicButton(
                        text = "Cancelar",
                        icon = Icons.Default.Close,
                        tone = FinancialTone.NEUTRAL,
                        onClick = onCancel,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("vexfin_backup_cancel_restore_btn")
                    )
                    if (requiresOverwriteConfirmation) {
                        MetallicButton(
                            text = "Substituir",
                            icon = Icons.Default.Restore,
                            tone = FinancialTone.NEGATIVE,
                            enabled = explicitOverwriteChecked,
                            onClick = { onConfirmRestore(true) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("vexfin_backup_confirm_overwrite_btn")
                        )
                    } else {
                        MetallicButton(
                            text = "Restaurar",
                            icon = Icons.Default.Restore,
                            tone = FinancialTone.POSITIVE,
                            enabled = true,
                            onClick = { onConfirmRestore(false) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("vexfin_backup_direct_restore_btn")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupTableCountsWell(counts: VexFinBackupTableCounts) {
    val colors = LocalVexFinColors.current
    DebossedWellBox(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vexfin_backup_table_counts_box"),
        cornerRadius = 14.dp,
        accent = SteelAccent.NONE,
        contentPadding = PaddingValues(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                EngravedLabel(
                    text = "CONTAGEM POR TABELA (14 TABELAS)",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.telemetryCyan,
                    autoSize = true,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                EngravedText(
                    text = "${counts.totalRecords} total",
                    style = NumericCompactStyle,
                    tone = FinancialTone.POSITIVE
                )
            }
            EngravedDivider()
            val rows = listOf(
                "Contas" to counts.accounts,
                "Categorias" to counts.categories,
                "Lançamentos" to counts.transactions,
                "Veículos" to counts.vehicles,
                "Eventos veiculares" to counts.vehicleEvents,
                "Reembolsos" to counts.reimbursements,
                "Períodos financeiros" to counts.financialPeriods,
                "Logs de auditoria" to counts.auditLogs,
                "ADX — Importações" to counts.adxImportLogs,
                "ADX — Histórico de pacotes" to counts.adxPackageHistory,
                "ADX — Mapeamentos" to counts.adxEntityMappings,
                "ADX — Conflitos" to counts.adxConflicts,
                "ADX — Recibos" to counts.adxReceiptHistory,
                "ADX — Anexos" to counts.adxAttachments
            )
            rows.forEach { (label, value) ->
                JustifiedKeyValueRow(
                    label = label,
                    value = value.toString(),
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.NEUTRAL
                )
            }
        }
    }
}

private fun buildOccupiedSummaryText(counts: DatabaseOccupancyCounts?): String {
    if (counts == null) {
        return "O banco de dados atual contém registros existentes que serão substituídos integralmente por este backup."
    }
    val parts = buildList {
        if (counts.totalRealRecords > 0) add("${counts.totalRealRecords} registro(s) real(is)")
        if (counts.totalDemoRecords > 0) add("${counts.totalDemoRecords} registro(s) de demonstração")
    }
    val summary = if (parts.isEmpty()) {
        "${counts.totalOccupiedRecords} registro(s)"
    } else {
        parts.joinToString(" e ")
    }
    return "Foram detectados $summary no dispositivo. Continuar substituirá integralmente os dados atuais pelo conteúdo deste backup."
}
