package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FactCheck
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.domain.backup.AutoBackupCopyMetadata
import com.example.domain.backup.AutoBackupStatus
import com.example.domain.backup.BackupAuditOverallStatus
import com.example.domain.backup.BackupAuditReport
import com.example.domain.backup.BackupAuditSeverity
import com.example.domain.backup.BackupCopyKind
import com.example.domain.backup.BackupHistoryEntry
import com.example.domain.backup.BackupHistoryKind
import com.example.domain.backup.ManualBackupStatus
import com.example.domain.backup.VexFinBackupControlState
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val AuditPtBrLocale: Locale = Locale.forLanguageTag("pt-BR")

internal const val PENDING_MANUAL_BACKUP_MESSAGE: String =
    "Dados alterados desde o último backup manual. Exporte um novo arquivo .vexfin para manter sua cópia externa atualizada."

/**
 * Global persistent Dark Brushed Steel 3D pending-backup strip shown across all app modules
 * whenever persisted data (real or Demo) has advanced past the last validated manual ".vexfin" export.
 * Tapping navigates directly to the Backup & Restauração section.
 */
@Composable
fun VexFinGlobalManualBackupPendingBanner(
    controlState: VexFinBackupControlState,
    onOpenBackupSection: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    MetallicSteelCard(
        accent = SteelAccent.AMBER,
        cornerRadius = 12.dp,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(asymmetricChamferShape(12.dp))
            .clickable(onClick = onOpenBackupSection)
            .testTag("vexfin_global_manual_backup_pending_banner")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = "Backup manual pendente",
                tint = colors.warningAmber,
                modifier = Modifier.size(20.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    EngravedLabel(
                        text = if (controlState.showAutoProtectedManualPendingWarning) {
                            "BACKUP MANUAL .VEXFIN PENDENTE • AUTO EM DIA"
                        } else {
                            "BACKUP MANUAL .VEXFIN PENDENTE"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.warningAmber,
                        maxLines = 1,
                        autoSize = true,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    EngravedText(
                        text = "Rev. #${controlState.currentRevision}",
                        style = NumericCompactStyle,
                        tone = FinancialTone.WARNING
                    )
                }
                EngravedLabel(
                    text = PENDING_MANUAL_BACKUP_MESSAGE,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textPrimary,
                    maxLines = 3
                )
            }
            Icon(
                imageVector = Icons.Default.SaveAlt,
                contentDescription = "Abrir Backup e Restauração",
                tint = colors.warningAmber,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

private enum class BackupHistoryFilter(val labelPt: String) {
    ALL("Todos"),
    AUTO("Automático"),
    MANUAL("Manual .vexfin"),
    RESTORE("Restaurações"),
    FAILURES("Falhas")
}

private fun formatAuditTimestamp(millis: Long?): String {
    if (millis == null || millis <= 0L) return "Nunca"
    return SimpleDateFormat("dd/MM/yyyy HH:mm:ss", AuditPtBrLocale).format(Date(millis))
}

private fun formatAuditBytes(bytes: Long?): String {
    if (bytes == null || bytes < 0L) return "—"
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(AuditPtBrLocale, "%.1f KB", bytes / 1024.0)
        else -> String.format(AuditPtBrLocale, "%.2f MB", bytes / (1024.0 * 1024.0))
    }
}

internal fun autoStatusLabel(status: AutoBackupStatus): String = when (status) {
    AutoBackupStatus.NOT_RUN -> "Não realizado"
    AutoBackupStatus.PENDING -> "Pendente"
    AutoBackupStatus.RUNNING -> "Em execução"
    AutoBackupStatus.VALIDATED -> "Validado"
    AutoBackupStatus.FAILED -> "Falhou"
}

internal fun manualStatusLabel(status: ManualBackupStatus): String = when (status) {
    ManualBackupStatus.NEVER_EXPORTED -> "Nunca exportado"
    ManualBackupStatus.PENDING -> "Pendente"
    ManualBackupStatus.EXPORTING -> "Exportando"
    ManualBackupStatus.EXPORTED_AWAITING_AUDIT -> "Aguardando auditoria"
    ManualBackupStatus.VALIDATED -> "Validado"
    ManualBackupStatus.FAILED -> "Falhou"
}

internal fun auditStatusLabel(status: BackupAuditOverallStatus?): String = when (status) {
    BackupAuditOverallStatus.APPROVED -> "Aprovada"
    BackupAuditOverallStatus.APPROVED_WITH_WARNINGS -> "Aprovada c/ alertas"
    BackupAuditOverallStatus.REJECTED -> "Reprovada"
    BackupAuditOverallStatus.NOT_COMPLETED -> "Não concluída"
    null -> "Sem auditoria"
}

private fun auditStatusTone(status: BackupAuditOverallStatus?): FinancialTone = when (status) {
    BackupAuditOverallStatus.APPROVED -> FinancialTone.POSITIVE
    BackupAuditOverallStatus.APPROVED_WITH_WARNINGS -> FinancialTone.WARNING
    BackupAuditOverallStatus.REJECTED,
    BackupAuditOverallStatus.NOT_COMPLETED -> FinancialTone.NEGATIVE
    null -> FinancialTone.NEUTRAL
}

private fun tableLabelPt(tableName: String): String = when (tableName) {
    "accounts" -> "Contas"
    "categories" -> "Categorias"
    "transactions" -> "Lançamentos"
    "vehicles" -> "Veículos"
    "vehicle_events" -> "Eventos veiculares"
    "reimbursements" -> "Reembolsos"
    "financial_periods" -> "Períodos financeiros"
    "audit_logs" -> "Logs de auditoria"
    "adx_import_logs" -> "ADX — Importações"
    "adx_package_history" -> "ADX — Pacotes"
    "adx_entity_mappings" -> "ADX — Mapeamentos"
    "adx_conflicts" -> "ADX — Conflitos"
    "adx_receipt_history" -> "ADX — Recibos"
    "adx_attachments" -> "ADX — Anexos"
    else -> tableName
}

/**
 * Phase 6 — Complete Visual Backup, Audit & Persistent History Panel.
 *
 * Clearly separates:
 * 1. Current database revision & space telemetry.
 * 2. Mandatory non-dismissible warning when auto-backup is up-to-date while manual ".vexfin" is pending.
 * 3. Independent Internal Auto-Backup card (private offline copies, max 5 retention, restore action).
 * 4. Independent Portable Manual ".vexfin" card (external SAF export state & audit).
 * 5. Persistent filterable Backup & Audit History with one-tap detailed audit report dialog.
 */
@Composable
fun VexFinBackupControlDashboard(
    controlState: VexFinBackupControlState,
    controlsEnabled: Boolean,
    onTriggerAutoBackupNow: () -> Unit,
    onRestoreAutoCopy: (AutoBackupCopyMetadata) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    var inspectedAuditReport by remember { mutableStateOf<BackupAuditReport?>(null) }
    var showAutoCopiesExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Current Data Revision & Integrity Telemetry Well
        DebossedWellBox(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vexfin_backup_revision_plate"),
            cornerRadius = 10.dp,
            contentPadding = PaddingValues(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Storage,
                            contentDescription = "Controle de revisão dos dados",
                            tint = colors.telemetryCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        EngravedLabel(
                            text = "CONTROLE DE REVISÃO DOS DADOS",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan,
                            autoSize = true
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    EngravedText(
                        text = "Rev. #${controlState.currentRevision}",
                        style = NumericCompactStyle,
                        tone = FinancialTone.TELEMETRY
                    )
                }
                EngravedDivider()
                JustifiedKeyValueRow(
                    label = "Última alteração persistida",
                    value = if (controlState.lastChangedAtMillis > 0L) {
                        formatAuditTimestamp(controlState.lastChangedAtMillis)
                    } else {
                        "Sem alterações"
                    },
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.NEUTRAL
                )
                JustifiedKeyValueRow(
                    label = "Espaço ocupado (cópias internas)",
                    value = "${controlState.autoCopies.size}/5 • ${formatAuditBytes(controlState.totalAutoBackupBytes)}",
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.NEUTRAL
                )
                controlState.lastRestoredAtMillis?.let { restoredAt ->
                    JustifiedKeyValueRow(
                        label = "Última restauração",
                        value = formatAuditTimestamp(restoredAt),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.WARNING
                    )
                }
            }
        }

        // 2. Mandatory Explicit Warning: Auto-Protected Internally vs Manual ".vexfin" Pending
        if (controlState.manualBackupPending) {
            DebossedWellBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vexfin_backup_auto_protected_manual_pending_banner"),
                cornerRadius = 10.dp,
                accent = SteelAccent.AMBER,
                contentPadding = PaddingValues(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                            text = if (controlState.showAutoProtectedManualPendingWarning) {
                                "AUTO-BACKUP EM DIA • BACKUP MANUAL .VEXFIN PENDENTE"
                            } else {
                                "BACKUP MANUAL PORTÁTIL (.VEXFIN) PENDENTE"
                            },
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
                    EngravedLabel(
                        text = if (controlState.showAutoProtectedManualPendingWarning) {
                            "Rev. atual #${controlState.currentRevision} (protegida no backup automático interno) • Último .vexfin manual: Rev. #${controlState.lastManualBackupRevision}. O backup interno não substitui o arquivo externo."
                        } else {
                            "Rev. atual #${controlState.currentRevision} • Último .vexfin manual: Rev. #${controlState.lastManualBackupRevision}. O backup automático interno nunca substitui a cópia portátil externa."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                        maxLines = 4
                    )
                }
            }
        }

        // Low-storage warning if reported by auto-backup retention guard
        controlState.storageSpaceWarning?.let { warningMsg ->
            DebossedWellBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vexfin_backup_storage_warning_banner"),
                cornerRadius = 10.dp,
                accent = SteelAccent.CRIMSON,
                contentPadding = PaddingValues(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = "Alerta de armazenamento",
                        tint = colors.expenseRedBright,
                        modifier = Modifier.size(18.dp)
                    )
                    EngravedLabel(
                        text = warningMsg,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.expenseRedBright,
                        maxLines = 4
                    )
                }
            }
        }

        // 3. Independent Card A: Internal Offline Auto-Backup
        MetallicSteelCard(
            modifier = Modifier.testTag("vexfin_auto_backup_status_card"),
            cornerRadius = 10.dp,
            accent = SteelAccent.CYAN,
            contentPadding = PaddingValues(16.dp)
        ) {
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
                        imageVector = Icons.Default.Autorenew,
                        contentDescription = "Backup Automático Interno",
                        tint = colors.telemetryCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        EngravedLabel(
                            text = "CÓPIA INTERNA OFFLINE • NÃO SUBSTITUI .VEXFIN",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                            autoSize = true
                        )
                        EngravedText(
                            text = "Backup Automático Interno",
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                EngravedText(
                    text = autoStatusLabel(controlState.autoBackupStatus),
                    style = MaterialTheme.typography.labelSmall,
                    tone = when (controlState.autoBackupStatus) {
                        AutoBackupStatus.VALIDATED -> FinancialTone.POSITIVE
                        AutoBackupStatus.PENDING, AutoBackupStatus.RUNNING -> FinancialTone.WARNING
                        AutoBackupStatus.FAILED -> FinancialTone.NEGATIVE
                        AutoBackupStatus.NOT_RUN -> FinancialTone.NEUTRAL
                    }
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            DebossedWellBox(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 8.dp,
                contentPadding = PaddingValues(10.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    JustifiedKeyValueRow(
                        label = "Revisão protegida / atual",
                        value = "Rev. #${controlState.lastAutoBackupRevision} / #${controlState.currentRevision}",
                        valueStyle = NumericCompactStyle,
                        valueTone = if (controlState.autoBackupUpToDate) FinancialTone.POSITIVE else FinancialTone.WARNING
                    )
                    JustifiedKeyValueRow(
                        label = "Última cópia validada",
                        value = formatAuditTimestamp(controlState.lastAutoBackupAtMillis),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.NEUTRAL
                    )
                    JustifiedKeyValueRow(
                        label = "Última auditoria interna",
                        value = auditStatusLabel(controlState.lastAutoBackupAuditStatus),
                        valueTone = auditStatusTone(controlState.lastAutoBackupAuditStatus)
                    )
                    controlState.lastAutoBackupError?.let { err ->
                        EngravedDivider()
                        EngravedLabel(
                            text = "Falha recente: $err",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.expenseRedBright,
                            maxLines = 3
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MetallicButton(
                    text = if (controlState.autoBackupStatus == AutoBackupStatus.RUNNING) {
                        "Executando..."
                    } else {
                        "Executar Agora"
                    },
                    icon = Icons.Default.Autorenew,
                    tone = FinancialTone.TELEMETRY,
                    enabled = controlsEnabled &&
                        controlState.currentRevision > 0L &&
                        controlState.autoBackupStatus != AutoBackupStatus.RUNNING,
                    onClick = onTriggerAutoBackupNow,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("vexfin_trigger_auto_backup_btn")
                )
                controlState.lastAutoAuditReport?.let { autoReport ->
                    MetallicButton(
                        text = "Auditoria",
                        icon = Icons.Default.FactCheck,
                        tone = FinancialTone.NEUTRAL,
                        onClick = { inspectedAuditReport = autoReport },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("vexfin_view_auto_audit_btn")
                    )
                }
            }

            // Retained Auto-Backup Copies (max 5 valid copies)
            if (controlState.autoCopies.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(asymmetricChamferShape(6.dp))
                        .clickable { showAutoCopiesExpanded = !showAutoCopiesExpanded }
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                        .testTag("vexfin_toggle_auto_copies_btn"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.FolderZip,
                            contentDescription = "Cópias automáticas retidas",
                            tint = colors.steelHighlight,
                            modifier = Modifier.size(16.dp)
                        )
                        EngravedLabel(
                            text = "Cópias Internas Retidas (${controlState.autoCopies.size}/5)",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textPrimary
                        )
                    }
                    Icon(
                        imageVector = if (showAutoCopiesExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = if (showAutoCopiesExpanded) "Recolher cópias" else "Expandir cópias",
                        tint = colors.steelHighlight,
                        modifier = Modifier.size(20.dp)
                    )
                }

                AnimatedVisibility(visible = showAutoCopiesExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vexfin_auto_copies_list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        controlState.autoCopies.forEach { copy ->
                            DebossedWellBox(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 8.dp,
                                contentPadding = PaddingValues(10.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        EngravedText(
                                            text = "Rev. #${copy.revision} • ${formatAuditTimestamp(copy.createdAtMillis)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            tone = FinancialTone.NEUTRAL,
                                            autoSize = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        EngravedText(
                                            text = auditStatusLabel(copy.auditStatus),
                                            style = MaterialTheme.typography.labelSmall,
                                            tone = auditStatusTone(copy.auditStatus)
                                        )
                                    }
                                    EngravedLabel(
                                        text = "${copy.totalRecords} reg. • ${copy.attachmentCount} anexos • ${formatAuditBytes(copy.sizeBytes)} • SHA ${copy.archiveSha256.take(10).uppercase()}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textMuted,
                                        maxLines = 2
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    MetallicButton(
                                        text = "Restaurar Esta Cópia Interna",
                                        icon = Icons.Default.Restore,
                                        tone = FinancialTone.NEUTRAL,
                                        enabled = controlsEnabled,
                                        onClick = { onRestoreAutoCopy(copy) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("vexfin_restore_auto_copy_${copy.copyId}")
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Independent Card B: Portable Manual Backup (.vexfin via Android SAF)
        MetallicSteelCard(
            modifier = Modifier.testTag("vexfin_manual_backup_status_card"),
            cornerRadius = 10.dp,
            accent = if (controlState.manualBackupPending) SteelAccent.AMBER else SteelAccent.EMERALD,
            contentPadding = PaddingValues(16.dp)
        ) {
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
                        imageVector = Icons.Default.SaveAlt,
                        contentDescription = "Backup Manual Portátil .vexfin",
                        tint = if (controlState.manualBackupPending) colors.warningAmber else colors.incomeGreen,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        EngravedLabel(
                            text = "ARQUIVO EXTERNO PORTÁTIL • FORMATO .VEXFIN",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                            autoSize = true
                        )
                        EngravedText(
                            text = "Backup Manual (.vexfin)",
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                EngravedText(
                    text = manualStatusLabel(controlState.manualBackupStatus),
                    style = MaterialTheme.typography.labelSmall,
                    tone = when (controlState.manualBackupStatus) {
                        ManualBackupStatus.VALIDATED -> FinancialTone.POSITIVE
                        ManualBackupStatus.PENDING,
                        ManualBackupStatus.EXPORTING,
                        ManualBackupStatus.EXPORTED_AWAITING_AUDIT -> FinancialTone.WARNING
                        ManualBackupStatus.FAILED -> FinancialTone.NEGATIVE
                        ManualBackupStatus.NEVER_EXPORTED -> FinancialTone.NEUTRAL
                    }
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            DebossedWellBox(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 8.dp,
                contentPadding = PaddingValues(10.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    JustifiedKeyValueRow(
                        label = "Pendência manual",
                        value = if (controlState.manualBackupPending) "PENDENTE" else "EM DIA",
                        valueTone = if (controlState.manualBackupPending) FinancialTone.WARNING else FinancialTone.POSITIVE
                    )
                    JustifiedKeyValueRow(
                        label = "Revisão exportada / atual",
                        value = "Rev. #${controlState.lastManualBackupRevision} / #${controlState.currentRevision}",
                        valueStyle = NumericCompactStyle,
                        valueTone = if (!controlState.manualBackupPending && controlState.lastManualBackupRevision > 0L) {
                            FinancialTone.POSITIVE
                        } else {
                            FinancialTone.WARNING
                        }
                    )
                    JustifiedKeyValueRow(
                        label = "Última exportação validada",
                        value = formatAuditTimestamp(controlState.lastManualBackupAtMillis),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.NEUTRAL
                    )
                    controlState.lastManualBackupFileName?.let { fileName ->
                        JustifiedKeyValueRow(
                            label = "Último arquivo externo",
                            value = fileName,
                            valueTone = FinancialTone.NEUTRAL
                        )
                    }
                    JustifiedKeyValueRow(
                        label = "Última auditoria manual",
                        value = auditStatusLabel(controlState.lastManualBackupAuditStatus),
                        valueTone = auditStatusTone(controlState.lastManualBackupAuditStatus)
                    )
                    controlState.lastManualBackupError?.let { err ->
                        EngravedDivider()
                        EngravedLabel(
                            text = "Último erro: $err",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.expenseRedBright,
                            maxLines = 3
                        )
                    }
                }
            }

            controlState.lastManualAuditReport?.let { manualReport ->
                Spacer(modifier = Modifier.height(10.dp))
                MetallicButton(
                    text = "Ver Relatório da Auditoria Manual",
                    icon = Icons.Default.FactCheck,
                    tone = FinancialTone.NEUTRAL,
                    onClick = { inspectedAuditReport = manualReport },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vexfin_view_manual_audit_btn")
                )
            }
        }

        // 5. Persistent Backup & Audit History Card
        VexFinBackupHistoryCard(
            history = controlState.history,
            auditReports = controlState.auditReports,
            onInspectAudit = { inspectedAuditReport = it }
        )
    }

    // 6. Full Interactive Visual Audit Report Dialog
    inspectedAuditReport?.let { report ->
        VexFinBackupAuditReportDialog(
            report = report,
            onDismiss = { inspectedAuditReport = null }
        )
    }
}

@Composable
private fun VexFinBackupHistoryCard(
    history: List<BackupHistoryEntry>,
    auditReports: List<BackupAuditReport>,
    onInspectAudit: (BackupAuditReport) -> Unit
) {
    val colors = LocalVexFinColors.current
    var selectedFilter by remember { mutableStateOf(BackupHistoryFilter.ALL) }
    val auditById = remember(auditReports) { auditReports.associateBy { it.auditId } }

    val filtered = remember(history, selectedFilter) {
        when (selectedFilter) {
            BackupHistoryFilter.ALL -> history
            BackupHistoryFilter.AUTO -> history.filter { it.kind == BackupHistoryKind.AUTO_BACKUP }
            BackupHistoryFilter.MANUAL -> history.filter { it.kind == BackupHistoryKind.MANUAL_EXPORT }
            BackupHistoryFilter.RESTORE -> history.filter { it.kind == BackupHistoryKind.RESTORE }
            BackupHistoryFilter.FAILURES -> history.filter {
                it.kind == BackupHistoryKind.AUDIT_FAILURE ||
                    it.auditStatus == BackupAuditOverallStatus.REJECTED ||
                    it.auditStatus == BackupAuditOverallStatus.NOT_COMPLETED
            }
        }
    }

    MetallicSteelCard(
        modifier = Modifier.testTag("vexfin_backup_history_card"),
        cornerRadius = 10.dp,
        contentPadding = PaddingValues(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.History,
                    contentDescription = "Histórico de backups e auditorias",
                    tint = colors.steelHighlight,
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    EngravedLabel(
                        text = "REGISTRO PERSISTENTE NO DISPOSITIVO",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.telemetryCyan
                    )
                    EngravedText(
                        text = "Histórico de Backups & Auditorias",
                        style = MaterialTheme.typography.titleSmall
                    )
                }
            }
            EngravedText(
                text = "${history.size}",
                style = NumericCompactStyle,
                tone = FinancialTone.NEUTRAL
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            BackupHistoryFilter.entries.forEach { filter ->
                MetallicFilterChip(
                    label = filter.labelPt,
                    selected = selectedFilter == filter,
                    accentColor = colors.telemetryCyan,
                    onClick = { selectedFilter = filter },
                    modifier = Modifier.testTag("vexfin_history_filter_${filter.name.lowercase()}")
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (filtered.isEmpty()) {
            DebossedWellBox(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 8.dp,
                contentPadding = PaddingValues(12.dp)
            ) {
                EngravedLabel(
                    text = "Nenhum evento registrado neste filtro ainda. Backups automáticos, exportações .vexfin, auditorias e restaurações aparecem aqui.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 3
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                filtered.take(20).forEach { entry ->
                    val linkedReport = entry.auditId?.let { auditById[it] }
                    val kindLabel = when (entry.kind) {
                        BackupHistoryKind.AUTO_BACKUP -> "AUTO INTERNO"
                        BackupHistoryKind.MANUAL_EXPORT -> "MANUAL .VEXFIN"
                        BackupHistoryKind.RESTORE -> "RESTAURAÇÃO"
                        BackupHistoryKind.AUDIT_FAILURE -> "FALHA AUDITORIA"
                    }
                    val kindColor = when (entry.kind) {
                        BackupHistoryKind.AUTO_BACKUP -> colors.telemetryCyan
                        BackupHistoryKind.MANUAL_EXPORT -> colors.incomeGreen
                        BackupHistoryKind.RESTORE -> colors.warningAmber
                        BackupHistoryKind.AUDIT_FAILURE -> colors.expenseRedBright
                    }

                    DebossedWellBox(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(asymmetricChamferShape(7.dp))
                            .then(
                                if (linkedReport != null) {
                                    Modifier.clickable { onInspectAudit(linkedReport) }
                                } else {
                                    Modifier
                                }
                            )
                            .testTag("vexfin_history_entry_${entry.entryId}"),
                        cornerRadius = 8.dp,
                        contentPadding = PaddingValues(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                EngravedLabel(
                                    text = "$kindLabel • Rev. #${entry.revision}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = kindColor,
                                    autoSize = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                EngravedLabel(
                                    text = formatAuditTimestamp(entry.timestampMillis),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted
                                )
                            }
                            EngravedLabel(
                                text = entry.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textPrimary,
                                maxLines = 3
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val metaText = buildList {
                                    entry.fileName?.let { add(it) }
                                    entry.sizeBytes?.let { add(formatAuditBytes(it)) }
                                    entry.archiveSha256Short?.let { add("SHA $it") }
                                }.joinToString(" • ")
                                if (metaText.isNotBlank()) {
                                    EngravedLabel(
                                        text = metaText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textMuted,
                                        maxLines = 1,
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                                if (entry.auditStatus != null) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    EngravedText(
                                        text = auditStatusLabel(entry.auditStatus),
                                        style = MaterialTheme.typography.labelSmall,
                                        tone = auditStatusTone(entry.auditStatus)
                                    )
                                }
                            }
                            if (entry.manualPendingAfterEvent || linkedReport != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    EngravedLabel(
                                        text = if (entry.manualPendingAfterEvent) {
                                            "Manual .vexfin: pendente após evento"
                                        } else {
                                            "Manual .vexfin: sincronizado"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (entry.manualPendingAfterEvent) colors.warningAmber else colors.incomeGreen
                                    )
                                    if (linkedReport != null) {
                                        EngravedLabel(
                                            text = "Ver auditoria →",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.telemetryCyan
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Full visual audit report modal showing verdict, cryptographic hashes, all 8 mandatory check items,
 * dynamic 14-table comparison counts, attachments verification, and concurrency/warning details.
 */
@Composable
fun VexFinBackupAuditReportDialog(
    report: BackupAuditReport,
    onDismiss: () -> Unit
) {
    val colors = LocalVexFinColors.current
    val verdictColor: Color = when (report.overallStatus) {
        BackupAuditOverallStatus.APPROVED -> colors.incomeGreen
        BackupAuditOverallStatus.APPROVED_WITH_WARNINGS -> colors.warningAmber
        BackupAuditOverallStatus.REJECTED,
        BackupAuditOverallStatus.NOT_COMPLETED -> colors.expenseRedBright
    }
    val verdictAccent = when (report.overallStatus) {
        BackupAuditOverallStatus.APPROVED -> SteelAccent.EMERALD
        BackupAuditOverallStatus.APPROVED_WITH_WARNINGS -> SteelAccent.AMBER
        BackupAuditOverallStatus.REJECTED,
        BackupAuditOverallStatus.NOT_COMPLETED -> SteelAccent.CRIMSON
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        MetallicSteelCard(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 760.dp)
                .testTag("vexfin_audit_report_dialog"),
            cornerRadius = 12.dp,
            accent = verdictAccent,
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
                        val copyKindText = when (report.backupType) {
                            BackupCopyKind.AUTO_INTERNAL -> "AUDITORIA • BACKUP AUTOMÁTICO INTERNO"
                            BackupCopyKind.MANUAL_VEXFIN -> "AUDITORIA • BACKUP MANUAL .VEXFIN"
                            BackupCopyKind.SAFETY_BACKUP -> "AUDITORIA • BACKUP DE SEGURANÇA"
                        }
                        EngravedLabel(
                            text = copyKindText,
                            style = MaterialTheme.typography.labelSmall,
                            color = verdictColor,
                            autoSize = true
                        )
                        EngravedText(
                            text = "Veredito: ${auditStatusLabel(report.overallStatus).uppercase()}",
                            style = MaterialTheme.typography.titleMedium,
                            tone = auditStatusTone(report.overallStatus)
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("vexfin_audit_report_close_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Fechar relatório de auditoria",
                            tint = colors.steelHighlight
                        )
                    }
                }

                // Summary & Cryptographic Metadata
                DebossedWellBox(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 9.dp,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        EngravedLabel(
                            text = report.summaryMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textPrimary,
                            maxLines = 4
                        )
                        EngravedDivider()
                        JustifiedKeyValueRow(
                            label = "ID da auditoria",
                            value = report.auditId,
                            valueStyle = NumericCompactStyle,
                            valueTone = FinancialTone.TELEMETRY
                        )
                        JustifiedKeyValueRow(
                            label = "Arquivo auditado",
                            value = report.fileName,
                            valueTone = FinancialTone.NEUTRAL
                        )
                        JustifiedKeyValueRow(
                            label = "Executada em",
                            value = formatAuditTimestamp(report.executedAtMillis),
                            valueStyle = NumericCompactStyle,
                            valueTone = FinancialTone.NEUTRAL
                        )
                        JustifiedKeyValueRow(
                            label = "Tamanho / Registros",
                            value = "${formatAuditBytes(report.archiveSizeBytes)} • ${report.totalRecords} reg.",
                            valueStyle = NumericCompactStyle,
                            valueTone = FinancialTone.NEUTRAL
                        )
                        JustifiedKeyValueRow(
                            label = "Revisão (início → fim)",
                            value = "#${report.revisionAtStart} → #${report.revisionAtFinish}",
                            valueStyle = NumericCompactStyle,
                            valueTone = if (report.concurrentMutationDetected) FinancialTone.WARNING else FinancialTone.POSITIVE
                        )
                        JustifiedKeyValueRow(
                            label = "Formato / Esquema",
                            value = "v${report.formatVersion} • Room v${report.schemaVersion}",
                            valueStyle = NumericCompactStyle,
                            valueTone = FinancialTone.NEUTRAL
                        )
                        JustifiedKeyValueRow(
                            label = "Anexos verificados",
                            value = "${report.verifiedAttachmentCount}/${report.attachmentCount}",
                            valueStyle = NumericCompactStyle,
                            valueTone = if (report.verifiedAttachmentCount == report.attachmentCount) {
                                FinancialTone.POSITIVE
                            } else {
                                FinancialTone.NEGATIVE
                            }
                        )
                        if (report.archiveSha256.isNotBlank()) {
                            JustifiedKeyValueRow(
                                label = "SHA-256 arquivo",
                                value = report.archiveSha256.take(18).uppercase(),
                                valueStyle = NumericCompactStyle,
                                valueTone = FinancialTone.NEUTRAL
                            )
                        }
                        if (report.rootSha256.isNotBlank()) {
                            JustifiedKeyValueRow(
                                label = "Root SHA-256",
                                value = report.rootSha256.take(18).uppercase(),
                                valueStyle = NumericCompactStyle,
                                valueTone = FinancialTone.NEUTRAL
                            )
                        }
                    }
                }

                // Mandatory Audit Checks Breakdown
                DebossedWellBox(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vexfin_audit_checks_box"),
                    cornerRadius = 9.dp,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val executedCount = report.checks.count { it.executed }
                        JustifiedKeyValueRow(
                            label = "VERIFICAÇÕES OBRIGATÓRIAS",
                            value = "$executedCount/${report.checks.size} executadas",
                            valueStyle = NumericCompactStyle,
                            valueTone = if (executedCount == report.checks.size) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
                        )
                        EngravedDivider()
                        report.checks.forEach { check ->
                            val (sevLabel, sevColor, iconVec) = when (check.severity) {
                                BackupAuditSeverity.OK -> Triple("OK", colors.incomeGreen, Icons.Default.CheckCircle)
                                BackupAuditSeverity.ALERT -> Triple("ALERTA", colors.warningAmber, Icons.Default.Warning)
                                BackupAuditSeverity.FAIL -> Triple("FALHA", colors.expenseRedBright, Icons.Default.ErrorOutline)
                                BackupAuditSeverity.NOT_EXECUTED -> Triple("NÃO EXEC.", colors.expenseRedBright, Icons.Default.Info)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = iconVec,
                                            contentDescription = sevLabel,
                                            tint = sevColor,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        EngravedLabel(
                                            text = "${check.category} • ${check.title}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textPrimary,
                                            maxLines = 2
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    EngravedLabel(
                                        text = sevLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = sevColor
                                    )
                                }
                                EngravedLabel(
                                    text = check.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textMuted,
                                    maxLines = 3
                                )
                            }
                        }
                    }
                }

                // Dynamic 14-Table Verification Matrix
                if (report.tableChecks.isNotEmpty()) {
                    DebossedWellBox(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vexfin_audit_tables_box"),
                        cornerRadius = 9.dp,
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Shield,
                                        contentDescription = null,
                                        tint = colors.telemetryCyan,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    EngravedLabel(
                                        text = "COBERTURA DAS ${report.tableChecks.size} TABELAS",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.telemetryCyan
                                    )
                                }
                                EngravedText(
                                    text = "${report.totalRecords} total",
                                    style = NumericCompactStyle,
                                    tone = FinancialTone.POSITIVE
                                )
                            }
                            EngravedDivider()
                            report.tableChecks.forEach { tc ->
                                val countStr = if (tc.liveCount != null) {
                                    "${tc.backupCount} / ${tc.liveCount}"
                                } else {
                                    "${tc.backupCount}"
                                }
                                JustifiedKeyValueRow(
                                    label = tableLabelPt(tc.tableName),
                                    value = countStr,
                                    valueStyle = NumericCompactStyle,
                                    valueTone = if (tc.matchesLiveSnapshot) FinancialTone.NEUTRAL else FinancialTone.NEGATIVE
                                )
                            }
                        }
                    }
                }

                // Warnings & Failures Lists
                if (report.warnings.isNotEmpty()) {
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 9.dp,
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            EngravedLabel(
                                text = "ALERTAS REGISTRADOS (${report.warnings.size})",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.warningAmber
                            )
                            report.warnings.forEach { warn ->
                                EngravedLabel(
                                    text = "• $warn",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textPrimary,
                                    maxLines = 4
                                )
                            }
                        }
                    }
                }

                if (report.failures.isNotEmpty()) {
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 9.dp,
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            EngravedLabel(
                                text = "FALHAS DETECTADAS (${report.failures.size})",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.expenseRedBright
                            )
                            report.failures.forEach { fail ->
                                EngravedLabel(
                                    text = "• $fail",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.expenseRedBright,
                                    maxLines = 4
                                )
                            }
                        }
                    }
                }

                MetallicButton(
                    text = "Fechar Relatório",
                    icon = Icons.Default.Close,
                    tone = FinancialTone.NEUTRAL,
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
