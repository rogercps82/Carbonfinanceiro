package com.example

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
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
import com.example.domain.model.CategoryBreakdownItem
import com.example.domain.model.MonthlyEvolutionPoint
import com.example.domain.model.ReportRegime
import com.example.ui.backup.VexFinBackupUiState
import com.example.ui.components.CategoryDonutChart3D
import com.example.ui.components.InteractiveEvolutionChart3D
import com.example.ui.components.MonthlyEvolutionBarChart3D
import com.example.ui.components.VexFinBackupSection
import com.example.ui.screens.ReportsAdxScreen
import com.example.ui.theme.VexFinTheme
import com.example.ui.viewmodel.FinanceUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VexFinPhase6To8UiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleAuditReport(
        auditId: String = "audit-auto-12",
        copyKind: BackupCopyKind = BackupCopyKind.AUTO_INTERNAL,
        status: BackupAuditOverallStatus = BackupAuditOverallStatus.APPROVED
    ): BackupAuditReport = BackupAuditReport(
        auditId = auditId,
        backupType = copyKind,
        copyId = "copy_1",
        fileName = "vexfin_auto_rev12.vexfin",
        archiveSizeBytes = 14_336L,
        archiveSha256 = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789",
        rootSha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
        schemaVersion = 3,
        formatVersion = 1,
        appVersion = "1.0",
        revisionAtStart = 12L,
        revisionAtFinish = 12L,
        concurrentMutationDetected = false,
        executedAtMillis = 1_770_000_000_000L,
        overallStatus = status,
        summaryMessage = "Auditoria concluída com aprovação integral.",
        checks = listOf(
            BackupAuditCheckItem(
                id = "archive_sha256",
                title = "Hash SHA-256 do pacote",
                category = "Integridade",
                mandatory = true,
                executed = true,
                passed = true,
                severity = BackupAuditSeverity.OK,
                detail = "Assinatura íntegra confirmada."
            ),
            BackupAuditCheckItem(
                id = "tables_14",
                title = "Comparação das 14 tabelas Room",
                category = "Dados",
                mandatory = true,
                executed = true,
                passed = true,
                severity = BackupAuditSeverity.OK,
                detail = "Todas as 14 tabelas conferem com o snapshot."
            )
        ),
        tableChecks = listOf(
            BackupAuditTableCheck("accounts", 2, 2, true),
            BackupAuditTableCheck("categories", 10, 10, true),
            BackupAuditTableCheck("transactions", 18, 18, true),
            BackupAuditTableCheck("vehicles", 1, 1, true)
        ),
        attachmentCount = 1,
        verifiedAttachmentCount = 1,
        totalRecords = 31
    )

    private fun sampleBackupControlState(): VexFinBackupControlState {
        val autoAudit = sampleAuditReport()
        val copy1 = AutoBackupCopyMetadata(
            copyId = "copy_1",
            fileName = "vexfin_auto_rev12.vexfin",
            relativePath = "auto_backups/vexfin_auto_rev12.vexfin",
            revision = 12L,
            createdAtMillis = 1_770_000_000_000L,
            sizeBytes = 14_336L,
            archiveSha256 = autoAudit.archiveSha256,
            rootSha256 = autoAudit.rootSha256,
            totalRecords = 31,
            attachmentCount = 1,
            auditId = autoAudit.auditId,
            auditStatus = BackupAuditOverallStatus.APPROVED
        )
        return VexFinBackupControlState(
            currentRevision = 12L,
            lastChangeReason = "transaction_insert",
            lastChangedAtMillis = 1_770_000_000_000L,
            autoBackupStatus = AutoBackupStatus.VALIDATED,
            lastAutoBackupRevision = 12L,
            lastAutoBackupAtMillis = 1_770_000_000_000L,
            lastAutoBackupCopyId = copy1.copyId,
            lastAutoBackupAuditStatus = BackupAuditOverallStatus.APPROVED,
            manualBackupStatus = ManualBackupStatus.PENDING,
            manualBackupPending = true,
            lastManualBackupRevision = 5L,
            lastManualBackupAtMillis = 1_769_500_000_000L,
            lastManualBackupFileName = "backup_anterior.vexfin",
            lastManualBackupAuditStatus = BackupAuditOverallStatus.APPROVED,
            autoCopies = listOf(copy1),
            totalAutoBackupBytes = 14_336L,
            lastAutoAuditReport = autoAudit,
            auditReports = listOf(autoAudit),
            history = listOf(
                BackupHistoryEntry(
                    entryId = "hist-1",
                    timestampMillis = 1_770_000_000_000L,
                    kind = BackupHistoryKind.AUTO_BACKUP,
                    revision = 12L,
                    fileName = copy1.fileName,
                    sizeBytes = copy1.sizeBytes,
                    archiveSha256Short = "ABCDEF0123",
                    auditStatus = BackupAuditOverallStatus.APPROVED,
                    auditId = autoAudit.auditId,
                    summary = "Backup automático interno validado na Rev. #12.",
                    manualPendingAfterEvent = true
                ),
                BackupHistoryEntry(
                    entryId = "hist-2",
                    timestampMillis = 1_769_500_000_000L,
                    kind = BackupHistoryKind.MANUAL_EXPORT,
                    revision = 5L,
                    fileName = "backup_anterior.vexfin",
                    sizeBytes = 10_240L,
                    archiveSha256Short = "1122334455",
                    auditStatus = BackupAuditOverallStatus.APPROVED,
                    summary = "Exportação manual .vexfin validada na Rev. #5.",
                    manualPendingAfterEvent = false
                )
            )
        )
    }

    @Test
    fun `phase 6 backup dashboard separates auto vs manual status, shows pending banner, copies and audit dialog`() {
        var autoTriggered = false
        var restoredCopyId: String? = null
        val controlState = sampleBackupControlState()

        composeTestRule.setContent {
            VexFinTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    VexFinBackupSection(
                        uiState = VexFinBackupUiState.Idle,
                        onStartExport = {},
                        onExportTargetSelected = {},
                        onExportCancelled = {},
                        onStartRestoreSelect = {},
                        onRestoreSourceSelected = {},
                        onRestoreSelectCancelled = {},
                        onConfirmRestore = {},
                        onCancelRestorePreview = {},
                        onDismissStatus = {},
                        backupControlState = controlState,
                        onTriggerAutoBackupNow = { autoTriggered = true },
                        onRestoreAutoCopy = { restoredCopyId = it.copyId }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("vexfin_backup_restore_card").assertExists()
        composeTestRule.onNodeWithTag("vexfin_backup_revision_plate").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("vexfin_backup_auto_protected_manual_pending_banner")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("vexfin_auto_backup_status_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("vexfin_manual_backup_status_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("vexfin_backup_history_card").performScrollTo().assertIsDisplayed()

        // Trigger manual run of auto-backup
        composeTestRule.onNodeWithTag("vexfin_trigger_auto_backup_btn").performScrollTo().performClick()
        assertTrue("Expected onTriggerAutoBackupNow callback to fire", autoTriggered)

        // Expand retained internal copies and invoke restore on copy_1
        composeTestRule.onNodeWithTag("vexfin_toggle_auto_copies_btn").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("vexfin_auto_copies_list").assertExists()
        composeTestRule.onNodeWithTag("vexfin_restore_auto_copy_copy_1").performScrollTo().performClick()
        assertEquals("copy_1", restoredCopyId)

        // Filter persistent history
        composeTestRule.onNodeWithTag("vexfin_history_filter_manual").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("vexfin_history_entry_hist-2").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("vexfin_history_filter_all").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        // Open visual audit report dialog and verify details
        composeTestRule.onNodeWithTag("vexfin_view_auto_audit_btn").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("vexfin_audit_report_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("vexfin_audit_checks_box").assertExists()
        composeTestRule.onNodeWithTag("vexfin_audit_tables_box").assertExists()
    }

    @Test
    fun `phase 7 reports screen switches tabs smoothly with horizontal slide container and displays backup panel`() {
        val controlState = sampleBackupControlState()

        composeTestRule.setContent {
            VexFinTheme {
                ReportsAdxScreen(
                    state = FinanceUiState(),
                    onSelectPeriodType = {},
                    onShiftPeriod = {},
                    onSetCustomDateRange = { _, _ -> },
                    onUpdateReportFilter = {},
                    onResetReportFilters = {},
                    onSettleRemaining = {},
                    onRunAdxDiagnostic = {},
                    backupControlState = controlState
                )
            }
        }

        composeTestRule.onNodeWithTag("reports_list")
            .performScrollToNode(hasTestTag("reports_tab_animated_container"))
        composeTestRule.onNodeWithTag("reports_tab_animated_container").assertExists()

        // Scroll back up to tab bar and switch forward to Evolution & Balance
        composeTestRule.onNodeWithTag("reports_list")
            .performScrollToNode(hasTestTag("report_tab_evolution_balance"))
        composeTestRule.onNodeWithTag("report_tab_evolution_balance").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        // Switch forward to Backup & Restore and verify Phase 6 controls render inside the animated tab
        composeTestRule.onNodeWithTag("report_tab_backup_restore").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("reports_list")
            .performScrollToNode(hasTestTag("vexfin_backup_restore_card"))
        composeTestRule.onNodeWithTag("vexfin_backup_restore_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reports_list")
            .performScrollToNode(hasTestTag("vexfin_backup_auto_protected_manual_pending_banner"))
        composeTestRule.onNodeWithTag("vexfin_backup_auto_protected_manual_pending_banner").assertExists()

        // Switch back to DRE & Categories (reverse horizontal slide direction)
        composeTestRule.onNodeWithTag("reports_list")
            .performScrollToNode(hasTestTag("report_tab_dre_categories"))
        composeTestRule.onNodeWithTag("report_tab_dre_categories").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("reports_list")
            .performScrollToNode(hasTestTag("reports_tab_animated_container"))
        composeTestRule.onNodeWithTag("reports_tab_animated_container").assertExists()
    }

    @Test
    fun `phase 8 3D donut and monthly evolution 3D bar charts render accurately`() {
        val categories = listOf(
            CategoryBreakdownItem(
                categoryId = "c1",
                categoryName = "Moradia",
                amountCents = 250_000L,
                sharePercent = 62.5f,
                colorHex = 0xFFFF4557L,
                transactionCount = 2
            ),
            CategoryBreakdownItem(
                categoryId = "c2",
                categoryName = "Alimentação",
                amountCents = 150_000L,
                sharePercent = 37.5f,
                colorHex = 0xFFFFB020L,
                transactionCount = 5
            )
        )
        val evolutionPoints = listOf(
            MonthlyEvolutionPoint(
                monthKey = "2026-01",
                monthLabel = "Jan/26",
                incomeCents = 500_000L,
                expenseCents = 320_000L,
                netCents = 180_000L,
                plannedIncomeCents = 500_000L,
                plannedExpenseCents = 350_000L
            ),
            MonthlyEvolutionPoint(
                monthKey = "2026-02",
                monthLabel = "Fev/26",
                incomeCents = 620_000L,
                expenseCents = 410_000L,
                netCents = 210_000L,
                plannedIncomeCents = 620_000L,
                plannedExpenseCents = 400_000L
            )
        )

        composeTestRule.setContent {
            VexFinTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    CategoryDonutChart3D(items = categories)
                    MonthlyEvolutionBarChart3D(points = evolutionPoints)
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("TOTAL").assertExists()
        composeTestRule.onNodeWithText("Moradia").assertExists()
        composeTestRule.onNodeWithText("62%").assertExists()
        composeTestRule.onNodeWithText("Receitas").assertExists()
        composeTestRule.onNodeWithText("Despesas").assertExists()
    }

    @Test
    fun `phase 8 interactive 3D evolution chart renders and updates tooltip when tapping month chips`() {
        val evolutionPoints = listOf(
            MonthlyEvolutionPoint(
                monthKey = "2026-01",
                monthLabel = "Jan/26",
                incomeCents = 500_000L,
                expenseCents = 320_000L,
                netCents = 180_000L,
                plannedIncomeCents = 500_000L,
                plannedExpenseCents = 350_000L
            ),
            MonthlyEvolutionPoint(
                monthKey = "2026-02",
                monthLabel = "Fev/26",
                incomeCents = 620_000L,
                expenseCents = 410_000L,
                netCents = 210_000L,
                plannedIncomeCents = 620_000L,
                plannedExpenseCents = 400_000L
            )
        )

        composeTestRule.setContent {
            VexFinTheme {
                InteractiveEvolutionChart3D(
                    points = evolutionPoints,
                    regime = ReportRegime.EFFECTIVE
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("evolution_selected_tooltip").assertIsDisplayed()
        composeTestRule.onNodeWithText("Fev/26 (${ReportRegime.EFFECTIVE.labelPt})").assertExists()

        // Tap earlier month chip and verify tooltip updates to Jan/26
        composeTestRule.onNodeWithTag("evolution_month_chip_2026-01").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Jan/26 (${ReportRegime.EFFECTIVE.labelPt})").assertExists()
    }
}
