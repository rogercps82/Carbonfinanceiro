package com.example.ui.screens

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.data.local.TransactionEntity
import com.example.domain.backup.AutoBackupCopyMetadata
import com.example.domain.backup.VexFinBackupControlState
import com.example.domain.export.CsvExportDataset
import com.example.domain.export.ExportArtifact
import com.example.domain.export.ExportFormat
import com.example.domain.export.PdfReportSection
import com.example.domain.export.ReportCsvExporter
import com.example.domain.export.ReportExportContext
import com.example.domain.export.ReportPdfExporter
import com.example.domain.export.ReportShareManager
import com.example.domain.export.ShareOutcome
import com.example.domain.model.AdvancedReportFilter
import com.example.domain.model.AuditLogFormatter
import com.example.domain.model.CategoryBreakdownItem
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.ReportRegime
import com.example.domain.model.TransactionType
import com.example.domain.rules.FinancialRulesEngine
import com.example.integration.adx.AdxPackageReader
import com.example.integration.adx.AdxReceipt
import com.example.integration.adx.AdxReceiptShareManager
import com.example.integration.adx.AdxReceiptStatus
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import com.example.ui.components.AdxImportDialog
import com.example.ui.components.AdxTrustPairingDialog
import com.example.ui.components.AdvancedFiltersModal
import com.example.ui.components.CategoryExpenseHorizontalBarChart
import com.example.ui.components.CategoryExpensesDetailDialog
import com.example.ui.components.DebossedWellBox
import com.example.ui.components.EngravedLabel
import com.example.ui.components.EngravedText
import com.example.ui.components.FinancialTone
import com.example.ui.components.JustifiedKeyValueRow
import com.example.ui.components.MetallicButton
import com.example.ui.components.MetallicFilterChip
import com.example.ui.components.MetallicSteelCard
import com.example.ui.components.MonthYearPickerDialog
import com.example.ui.components.ReportDateRangeDialog
import com.example.ui.components.ReportExportDialog
import com.example.ui.components.ReportTransactionInspectDialog
import com.example.ui.components.SteelAccent
import com.example.ui.components.asymmetricChamferShape
import com.example.ui.backup.VexFinBackupUiState
import com.example.ui.backup.VexFinSafReadSource
import com.example.ui.backup.VexFinSafWriteTarget
import com.example.ui.components.VexFinBackupSection
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import com.example.ui.viewmodel.AdxReceiverUiState
import com.example.ui.viewmodel.FinanceUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

internal enum class ReportTab(val label: String) {
    DRE_CATEGORIES("DRE & Categorias"),
    EVOLUTION_BALANCE("Evolução & Saldo"),
    ANNUAL_YEARLY("Anual & Comparativo"),
    PROJECTION("Projeção"),
    RECURRING_TOP("Recorrentes & Top"),
    VEHICLES_REIMB("Veículos & Reemb."),
    INDICATORS_ADX("Indicadores & ADX"),
    BACKUP_RESTORE("Backup & Restauração")
}

internal fun defaultPdfSectionsForReportTab(tab: ReportTab): List<PdfReportSection> = when (tab) {
    ReportTab.DRE_CATEGORIES -> listOf(PdfReportSection.DRE, PdfReportSection.CATEGORIES)
    ReportTab.EVOLUTION_BALANCE -> listOf(PdfReportSection.EVOLUTION, PdfReportSection.BALANCE_HISTORY)
    ReportTab.ANNUAL_YEARLY -> listOf(PdfReportSection.ANNUAL_CONSOLIDATED, PdfReportSection.YEAR_COMPARISON)
    ReportTab.PROJECTION -> listOf(PdfReportSection.PROJECTED_CASH_FLOW)
    ReportTab.RECURRING_TOP -> listOf(PdfReportSection.RECURRING, PdfReportSection.TOP_EXPENSES)
    ReportTab.VEHICLES_REIMB -> listOf(PdfReportSection.REIMBURSEMENTS_VEHICLES)
    ReportTab.INDICATORS_ADX -> listOf(PdfReportSection.HISTORICAL_INDICATORS)
    ReportTab.BACKUP_RESTORE -> listOf(PdfReportSection.DRE, PdfReportSection.CATEGORIES)
}

private data class CategoryDrillDownSelection(
    val item: CategoryBreakdownItem,
    val type: TransactionType
)

private data class TxInspectSelection(
    val transaction: TransactionEntity,
    val atypicalReason: String? = null
)

@Composable
fun ReportsAdxScreen(
    state: FinanceUiState,
    onSelectPeriodType: (PeriodFilterType) -> Unit,
    onShiftPeriod: (Int) -> Unit,
    onSetCustomDateRange: (Long, Long) -> Unit,
    onUpdateReportFilter: ((AdvancedReportFilter) -> AdvancedReportFilter) -> Unit,
    onResetReportFilters: () -> Unit,
    onSettleRemaining: (TransactionEntity) -> Unit,
    onRunAdxDiagnostic: () -> Unit,
    adxReceiverState: AdxReceiverUiState = AdxReceiverUiState(),
    onInspectAdxFile: (String, ByteArray) -> Unit = { _, _ -> },
    onConfirmAdxImport: () -> Unit = {},
    onDismissAdxDialog: () -> Unit = {},
    onRegisterAutovexPublicKey: (String) -> Unit = {},
    onEditTransaction: (TransactionEntity) -> Unit = {},
    onDeleteTransaction: (TransactionEntity) -> Unit = {},
    onOpenHistory: (TransactionEntity) -> Unit = {},
    onSelectMonthYear: (Int, Int) -> Unit = { _, _ -> },
    backupUiState: VexFinBackupUiState = VexFinBackupUiState.Idle,
    onStartBackupExport: () -> Unit = {},
    onCompleteBackupExport: (VexFinSafWriteTarget) -> Unit = {},
    onCancelBackupExport: () -> Unit = {},
    onStartBackupRestoreSelect: () -> Unit = {},
    onInspectBackupSource: (VexFinSafReadSource) -> Unit = {},
    onCancelBackupRestoreSelect: () -> Unit = {},
    onConfirmBackupRestore: (Boolean) -> Unit = {},
    onCancelBackupRestorePreview: () -> Unit = {},
    onDismissBackupStatus: () -> Unit = {},
    backupControlState: VexFinBackupControlState = VexFinBackupControlState(),
    onTriggerAutoBackupNow: () -> Unit = {},
    onRestoreAutoCopy: (AutoBackupCopyMetadata) -> Unit = {},
    openBackupTabSignal: Int = 0,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val report = state.advancedReport
    val filter = state.reportFilter

    var selectedTab by rememberSaveable { mutableStateOf(ReportTab.DRE_CATEGORIES) }
    val tabsScrollState = rememberScrollState()

    LaunchedEffect(openBackupTabSignal) {
        if (openBackupTabSignal > 0) {
            selectedTab = ReportTab.BACKUP_RESTORE
            tabsScrollState.animateScrollTo(tabsScrollState.maxValue)
        }
    }
    var showDateRangeDialog by remember { mutableStateOf(false) }
    var showMonthYearPicker by remember { mutableStateOf(false) }
    var showAdvancedFilters by remember { mutableStateOf(false) }
    var drillDownSelection by remember { mutableStateOf<CategoryDrillDownSelection?>(null) }
    var inspectedTx by remember { mutableStateOf<TxInspectSelection?>(null) }
    var showAdxPairingDialog by remember { mutableStateOf(false) }
    var adxFileReadError by remember { mutableStateOf<String?>(null) }
    var adxShareFeedback by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    // Android SAF zero-permission document picker for .adx packages
    val adxDocumentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        adxFileReadError = null
        adxShareFeedback = null
        scope.launch {
            val readResult = withContext(Dispatchers.IO) {
                try {
                    var displayName = "pacote.adx"
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) {
                                val resolved = cursor.getString(idx)
                                if (!resolved.isNullOrBlank()) displayName = resolved
                            }
                        }
                    }
                    val maxBytes = AdxPackageReader.MAX_TOTAL_UNCOMPRESSED_BYTES
                    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > maxBytes) {
                                throw IllegalArgumentException("Arquivo excede o limite de segurança ADX (${maxBytes / (1024 * 1024)} MB).")
                            }
                            out.write(buf, 0, n)
                        }
                        out.toByteArray()
                    } ?: throw IllegalArgumentException("Não foi possível abrir o arquivo selecionado.")
                    Result.success(displayName to bytes)
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            readResult.onSuccess { (fileName, bytes) ->
                onInspectAdxFile(fileName, bytes)
            }.onFailure { err ->
                adxFileReadError = err.message ?: "Erro ao ler arquivo .adx selecionado."
            }
        }
    }

    // Stage 3C Export & Native Share state
    var exportDialogInitialFormat by remember { mutableStateOf<ExportFormat?>(null) }
    var isExporting by remember { mutableStateOf(false) }
    var lastExportArtifact by remember { mutableStateOf<ExportArtifact?>(null) }
    var exportStatusMessage by remember { mutableStateOf<String?>(null) }
    var exportStatusIsError by remember { mutableStateOf(false) }

    // Invalidate cached artifact whenever filters or report data change to keep exports 100% consistent
    LaunchedEffect(report, filter) {
        lastExportArtifact = null
        exportStatusMessage = null
        exportStatusIsError = false
    }

    val currentTabPdfSections = remember(selectedTab) {
        defaultPdfSectionsForReportTab(selectedTab)
    }

    fun triggerShare(artifact: ExportArtifact) {
        when (val outcome = ReportShareManager.shareArtifact(context, artifact)) {
            ShareOutcome.Launched -> {
                exportStatusMessage = "Compartilhamento iniciado para ${artifact.fileName}."
                exportStatusIsError = false
            }
            is ShareOutcome.NoCompatibleApp -> {
                exportStatusMessage = outcome.message
                exportStatusIsError = true
            }
            is ShareOutcome.Error -> {
                exportStatusMessage = outcome.message
                exportStatusIsError = true
            }
        }
    }

    fun runPdfExport(sections: List<PdfReportSection>, autoShare: Boolean) {
        if (isExporting) return
        isExporting = true
        exportStatusMessage = null
        exportStatusIsError = false
        scope.launch {
            try {
                val exportCtx = ReportExportContext(
                    report = report,
                    accounts = state.accounts,
                    categories = state.categories,
                    transactions = state.transactions,
                    vehicleEvents = state.vehicleEvents,
                    reimbursements = state.reimbursements,
                    vehicles = state.vehicles
                )
                val artifact = withContext(Dispatchers.IO) {
                    val dir = ReportShareManager.resolveExportDirectory(context)
                    ReportPdfExporter.exportToFile(exportCtx, sections, dir)
                }
                lastExportArtifact = artifact
                exportStatusMessage = "PDF gerado com sucesso (${artifact.pageCount} página(s))."
                exportStatusIsError = false
                if (autoShare) {
                    triggerShare(artifact)
                }
            } catch (e: Exception) {
                exportStatusMessage = "Erro ao gerar PDF: ${e.message ?: "falha inesperada"}."
                exportStatusIsError = true
            } finally {
                isExporting = false
            }
        }
    }

    fun runCsvExport(dataset: CsvExportDataset, autoShare: Boolean) {
        if (isExporting) return
        isExporting = true
        exportStatusMessage = null
        exportStatusIsError = false
        scope.launch {
            try {
                val exportCtx = ReportExportContext(
                    report = report,
                    accounts = state.accounts,
                    categories = state.categories,
                    transactions = state.transactions,
                    vehicleEvents = state.vehicleEvents,
                    reimbursements = state.reimbursements,
                    vehicles = state.vehicles
                )
                val artifact = withContext(Dispatchers.IO) {
                    val dir = ReportShareManager.resolveExportDirectory(context)
                    ReportCsvExporter.exportToFile(exportCtx, dataset, dir)
                }
                lastExportArtifact = artifact
                exportStatusMessage = "CSV gerado com sucesso (${artifact.rowCount} linha(s))."
                exportStatusIsError = false
                if (autoShare) {
                    triggerShare(artifact)
                }
            } catch (e: Exception) {
                exportStatusMessage = "Erro ao gerar CSV: ${e.message ?: "falha inesperada"}."
                exportStatusIsError = true
            } finally {
                isExporting = false
            }
        }
    }

    val categoryMap = remember(state.categories) { state.categories.associateBy { it.id } }
    val accountMap = remember(state.accounts) { state.accounts.associateBy { it.id } }

    val periodRange = remember(filter.period) { filter.period.resolveRange() }
    val activePeriodLabel = remember(filter.period, periodRange) {
        when (filter.period.type) {
            PeriodFilterType.MONTHLY -> CurrencyFormatter.formatMonthLabel(
                CurrencyFormatter.formatMonthKey(filter.period.referenceMillis)
            )
            PeriodFilterType.ANNUAL -> CurrencyFormatter.formatMonthKey(filter.period.referenceMillis).substringBefore("-")
            PeriodFilterType.CUSTOM -> "${CurrencyFormatter.formatDayMonth(periodRange.first)}–${CurrencyFormatter.formatDayMonth(periodRange.second)}"
            else -> "${filter.period.type.labelPt} (${CurrencyFormatter.formatDayMonth(periodRange.first)})"
        }
    }
    val extraFilterCount = filter.activeExtraFilterCount()

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("reports_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Header
            item {
                Column {
                    EngravedLabel(
                        text = "RELATÓRIOS AVANÇADOS • AUDITORIA • ADX • BACKUP",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.telemetryCyan
                    )
                    EngravedText(
                        text = "Relatórios & ADX",
                        style = MaterialTheme.typography.headlineLarge
                    )
                }
            }

            // Unified Advanced Filter Control Plate
            item {
                MetallicSteelCard(
                    modifier = Modifier.testTag("reports_filter_plate"),
                    cornerRadius = 18.dp,
                    accent = SteelAccent.CYAN,
                    contentPadding = PaddingValues(14.dp)
                ) {
                    // Row 1: Full-width Period Navigation Well (eliminates crowding on 360dp screens)
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 12.dp,
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = { onShiftPeriod(-1) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("report_prev_period_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                    contentDescription = "Período anterior",
                                    tint = colors.steelHighlight
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(asymmetricChamferShape(6.dp))
                                    .clickable { showMonthYearPicker = true }
                                    .padding(horizontal = 6.dp, vertical = 10.dp)
                                    .testTag("report_month_year_picker_btn"),
                                contentAlignment = Alignment.Center
                            ) {
                                EngravedText(
                                    text = activePeriodLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    tone = FinancialTone.TELEMETRY,
                                    textAlign = TextAlign.Center,
                                    autoSize = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            IconButton(
                                onClick = { onShiftPeriod(1) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("report_next_period_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "Próximo período",
                                    tint = colors.steelHighlight
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Row 1B: Balanced Custom Date Picker + Advanced Filters triggers
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetallicFilterChip(
                            label = "Datas",
                            selected = filter.period.type == PeriodFilterType.CUSTOM,
                            accentColor = colors.telemetryCyan,
                            onClick = { showDateRangeDialog = true },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("report_custom_dates_chip")
                        )
                        MetallicFilterChip(
                            label = if (extraFilterCount > 0) "Filtros ($extraFilterCount)" else "Filtros",
                            selected = extraFilterCount > 0,
                            accentColor = colors.warningAmber,
                            onClick = { showAdvancedFilters = true },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("report_advanced_filters_chip")
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Row 2: Period Presets + Regime Toggle (Efetivado / Previsto)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf(
                            PeriodFilterType.MONTHLY,
                            PeriodFilterType.ANNUAL,
                            PeriodFilterType.WEEKLY,
                            PeriodFilterType.DAILY
                        ).forEach { pt ->
                            MetallicFilterChip(
                                label = pt.labelPt,
                                selected = filter.period.type == pt,
                                accentColor = colors.steelHighlight,
                                onClick = { onSelectPeriodType(pt) }
                            )
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        ReportRegime.entries.forEach { reg ->
                            MetallicFilterChip(
                                label = reg.labelPt,
                                selected = filter.regime == reg,
                                accentColor = if (reg == ReportRegime.EFFECTIVE) colors.incomeGreen else colors.warningAmber,
                                onClick = { onUpdateReportFilter { it.copy(regime = reg) } },
                                modifier = Modifier.testTag("report_regime_${reg.name.lowercase()}")
                            )
                        }
                    }

                    // Active Extra Filters Summary Pill
                    if (extraFilterCount > 0) {
                        Spacer(modifier = Modifier.height(8.dp))
                        val activeParts = buildList {
                            filter.accountId?.let { add("Conta: ${accountMap[it]?.name ?: it}") }
                            filter.categoryId?.let { add("Cat: ${categoryMap[it]?.name ?: it}") }
                            filter.status?.let { add("Status: ${it.name}") }
                            filter.source?.let { add("Origem: ${it.name}") }
                        }.joinToString(" • ")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            EngravedLabel(
                                text = activeParts,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.warningAmber,
                                maxLines = 2,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            MetallicFilterChip(
                                label = "Limpar",
                                selected = false,
                                accentColor = colors.expenseRedBright,
                                onClick = onResetReportFilters
                            )
                        }
                    }
                }
            }

            // Stage 3C Export & Native Share Action Bar
            item(key = "reports_export_bar") {
                MetallicSteelCard(
                    modifier = Modifier.testTag("reports_export_bar"),
                    cornerRadius = 16.dp,
                    accent = SteelAccent.EMERALD,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        EngravedLabel(
                            text = "EXPORTAR & COMPARTILHAR (${filter.regime.labelPt.uppercase()})",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan,
                            autoSize = true,
                            modifier = Modifier.weight(1f)
                        )
                        lastExportArtifact?.let { art ->
                            Spacer(modifier = Modifier.width(8.dp))
                            EngravedLabel(
                                text = "${art.format.labelPt} pronto",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.incomeGreen
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MetallicButton(
                            text = "PDF",
                            icon = Icons.Default.PictureAsPdf,
                            tone = FinancialTone.TELEMETRY,
                            enabled = !isExporting,
                            onClick = { exportDialogInitialFormat = ExportFormat.PDF },
                            modifier = Modifier
                                .weight(0.85f)
                                .testTag("report_export_pdf_btn")
                        )
                        MetallicButton(
                            text = "CSV",
                            icon = Icons.Default.TableChart,
                            tone = FinancialTone.POSITIVE,
                            enabled = !isExporting,
                            onClick = { exportDialogInitialFormat = ExportFormat.CSV },
                            modifier = Modifier
                                .weight(0.85f)
                                .testTag("report_export_csv_btn")
                        )
                        MetallicButton(
                            text = "Compartilhar",
                            icon = Icons.Default.Share,
                            tone = FinancialTone.NEUTRAL,
                            enabled = !isExporting,
                            onClick = {
                                val existing = lastExportArtifact
                                if (existing != null && existing.file.exists()) {
                                    triggerShare(existing)
                                } else {
                                    exportDialogInitialFormat = ExportFormat.PDF
                                }
                            },
                            modifier = Modifier
                                .weight(1.3f)
                                .testTag("report_share_btn")
                        )
                    }
                    if (!exportStatusMessage.isNullOrBlank() && exportDialogInitialFormat == null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        EngravedLabel(
                            text = exportStatusMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (exportStatusIsError) colors.expenseRedBright else colors.incomeGreen,
                            maxLines = 2
                        )
                    }
                }
            }

            // Analytical Module Sub-Tabs
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(tabsScrollState)
                        .testTag("reports_tabs_row"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ReportTab.entries.forEach { tab ->
                        val isBackupPendingTab = tab == ReportTab.BACKUP_RESTORE && backupControlState.manualBackupPending
                        val chipAccent = if (isBackupPendingTab) {
                            colors.warningAmber
                        } else {
                            colors.telemetryCyan
                        }
                        MetallicFilterChip(
                            label = if (isBackupPendingTab) "${tab.label} • Pendente" else tab.label,
                            selected = selectedTab == tab,
                            accentColor = chipAccent,
                            onClick = { selectedTab = tab },
                            modifier = Modifier.testTag("report_tab_${tab.name.lowercase()}")
                        )
                    }
                }
            }

            // Phase 7: Directional Horizontal Slide Animated Tab Content (preserves scroll & ViewModel operations)
            item(key = "report_tab_animated_content") {
                AnimatedContent(
                    targetState = selectedTab,
                    transitionSpec = {
                        val movingForward = targetState.ordinal >= initialState.ordinal
                        val enterOffset: (Int) -> Int = { width -> if (movingForward) width / 3 else -width / 3 }
                        val exitOffset: (Int) -> Int = { width -> if (movingForward) -width / 4 else width / 4 }
                        (slideInHorizontally(
                            animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
                            initialOffsetX = enterOffset
                        ) + fadeIn(tween(durationMillis = 220, easing = FastOutSlowInEasing))) togetherWith
                            (slideOutHorizontally(
                                animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                targetOffsetX = exitOffset
                            ) + fadeOut(tween(durationMillis = 160, easing = FastOutSlowInEasing)))
                    },
                    label = "reports_tab_horizontal_slide",
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("reports_tab_animated_container")
                ) { activeTab ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        when (activeTab) {
                            ReportTab.DRE_CATEGORIES -> {
                                DreReportCard(
                                    dre = report.dre,
                                    periodSummaryLabel = activePeriodLabel
                                )

                                // Receitas por Categoria (reuses CategoryExpenseHorizontalBarChart!)
                                MetallicSteelCard(
                                    accent = SteelAccent.EMERALD,
                                    contentPadding = PaddingValues(18.dp),
                                    modifier = Modifier.testTag("report_income_categories_card")
                                ) {
                                    SectionPlateHeader(
                                        title = "Receitas por Categoria (${filter.regime.labelPt})",
                                        subtitle = "Toque em uma barra para ver os recebimentos detalhados",
                                        icon = Icons.AutoMirrored.Filled.TrendingUp
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    CategoryExpenseHorizontalBarChart(
                                        items = report.incomeByCategory,
                                        periodKey = "INC:${filter.regime.name}:$activePeriodLabel:$extraFilterCount",
                                        valueTone = FinancialTone.POSITIVE,
                                        emptyMessage = "Nenhuma receita registrada no período/regime selecionado.",
                                        hintText = "Toque em qualquer barra para abrir as receitas detalhadas da categoria.",
                                        onBarClick = { item ->
                                            drillDownSelection = CategoryDrillDownSelection(item, TransactionType.INCOME)
                                        }
                                    )
                                }

                                // Despesas por Categoria (reuses CategoryExpenseHorizontalBarChart without duplicate Donut!)
                                MetallicSteelCard(
                                    accent = SteelAccent.CRIMSON,
                                    contentPadding = PaddingValues(18.dp),
                                    modifier = Modifier.testTag("report_expense_categories_card")
                                ) {
                                    SectionPlateHeader(
                                        title = "Despesas por Categoria (${filter.regime.labelPt})",
                                        subtitle = "Toque em uma barra para ver os lançamentos filtrados",
                                        icon = Icons.AutoMirrored.Filled.TrendingDown
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    CategoryExpenseHorizontalBarChart(
                                        items = report.expenseByCategory,
                                        periodKey = "EXP:${filter.regime.name}:$activePeriodLabel:$extraFilterCount",
                                        valueTone = FinancialTone.NEGATIVE,
                                        emptyMessage = "Nenhuma despesa registrada no período/regime selecionado.",
                                        hintText = "Toque em qualquer barra para abrir as despesas detalhadas da categoria.",
                                        onBarClick = { item ->
                                            drillDownSelection = CategoryDrillDownSelection(item, TransactionType.EXPENSE)
                                        }
                                    )
                                }
                            }

                            ReportTab.EVOLUTION_BALANCE -> {
                                EvolutionComparisonSection(
                                    evolution = report.evolution,
                                    regime = filter.regime,
                                    onSelectWindow = { win -> onUpdateReportFilter { it.copy(evolutionWindow = win) } }
                                )
                                BalanceEvolutionSection(balance = report.balanceEvolution)
                            }

                            ReportTab.ANNUAL_YEARLY -> {
                                AnnualConsolidatedSection(
                                    annual = report.annualConsolidated,
                                    regime = filter.regime,
                                    onSelectMonth = onSelectMonthYear
                                )
                                YearComparisonSection(
                                    comparison = report.yearComparison,
                                    onSelectYearA = { yA ->
                                        if (yA != report.yearComparison.yearB) {
                                            onUpdateReportFilter { it.copy(compareYearA = yA) }
                                        }
                                    },
                                    onSelectYearB = { yB ->
                                        if (yB != report.yearComparison.yearA) {
                                            onUpdateReportFilter { it.copy(compareYearB = yB) }
                                        }
                                    },
                                    onSelectSameMonth = { m -> onUpdateReportFilter { it.copy(compareMonthNumber = m) } },
                                    onToggleYtd = { ytd -> onUpdateReportFilter { it.copy(useYtdComparison = ytd) } }
                                )
                            }

                            ReportTab.PROJECTION -> {
                                ProjectedCashFlowSection(
                                    projection = report.projectedCashFlow,
                                    onSelectHorizon = { h -> onUpdateReportFilter { it.copy(projectionHorizon = h) } }
                                )
                            }

                            ReportTab.RECURRING_TOP -> {
                                RecurringExpensesSection(
                                    report = report.recurringExpenses,
                                    regime = filter.regime,
                                    onTransactionClick = { tx -> inspectedTx = TxInspectSelection(tx) }
                                )
                                TopExpensesSection(
                                    report = report.topExpenses,
                                    onSelectLimit = { lim -> onUpdateReportFilter { it.copy(topLimit = lim) } },
                                    onInspectItem = { item ->
                                        inspectedTx = TxInspectSelection(item.transaction, item.atypicalReason)
                                    }
                                )
                            }

                            ReportTab.VEHICLES_REIMB -> {
                                VehicleReconciliationSection(
                                    reconciliation = report.vehicleReconciliation,
                                    periodSummaryLabel = activePeriodLabel
                                )
                                if (report.vehicleReconciliation.weeklyCycles.isNotEmpty()) {
                                    WeeklyReimbursementCyclesCard(
                                        cycles = report.vehicleReconciliation.weeklyCycles
                                    )
                                } else {
                                    DebossedWellBox(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("report_weekly_cycles_empty"),
                                        cornerRadius = 14.dp,
                                        accent = SteelAccent.CYAN,
                                        contentPadding = PaddingValues(14.dp)
                                    ) {
                                        EngravedLabel(
                                            text = "CICLOS SEMANAIS DE REEMBOLSO",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.telemetryCyan
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        EngravedText(
                                            text = "Sem ciclos semanais de reembolso no período selecionado ($activePeriodLabel).",
                                            style = MaterialTheme.typography.bodySmall,
                                            tone = FinancialTone.NEUTRAL
                                        )
                                    }
                                }
                            }

                            ReportTab.INDICATORS_ADX -> {
                                HistoricalIndicatorsSection(report = report.historicalIndicators)

                                // ADX Integration Preparation Layer Card (preserved intact)
                                MetallicSteelCard(
                                    accent = SteelAccent.CYAN,
                                    contentPadding = PaddingValues(18.dp),
                                    modifier = Modifier.testTag("adx_readiness_card")
                                ) {
                            SectionPlateHeader(
                                title = "Receptor ADX 1.0 (AUTOVEX 2.0 → VexFin)",
                                subtitle = "Importação offline assinada • Escopo FINANCIAL_CORE (12 entidades)",
                                icon = Icons.Default.Hub
                            )
                            Spacer(modifier = Modifier.height(12.dp))

                            // Cryptographic pairing status indicator
                            DebossedWellBox(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 12.dp,
                                accent = if (adxReceiverState.trustedAutovexFingerprint != null) SteelAccent.EMERALD else SteelAccent.AMBER,
                                contentPadding = PaddingValues(12.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.VerifiedUser,
                                        contentDescription = "Status da chave confiável AUTOVEX",
                                        tint = if (adxReceiverState.trustedAutovexFingerprint != null) colors.incomeGreen else colors.warningAmber,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        EngravedLabel(
                                            text = if (adxReceiverState.trustedAutovexFingerprint != null)
                                                "Chave Pública AUTOVEX Pareada (ECDSA P-256)"
                                            else
                                                "Chave Pública AUTOVEX Não Pareada",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = colors.textPrimary
                                        )
                                        EngravedLabel(
                                            text = if (adxReceiverState.trustedAutovexFingerprint != null)
                                                "Fingerprint: ${adxReceiverState.trustedAutovexFingerprint}"
                                            else
                                                "Pareie a chave pública do AUTOVEX 2.0 antes de importar pacotes reais.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textMuted,
                                            maxLines = 2
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            val guarantees = listOf(
                                "Protocolo ADX 1.0 offline (ZIP UTF-8) com SHA-256, ADX_ROOT_V1 e ECDSA P-256",
                                "Idempotência por pacote e registro (syncUuid + contentDigest) sem duplicação",
                                "Modos FULL, INCREMENTAL e PARTIAL_ACK com cursor contínuo confirmado",
                                "Proteção rígida de períodos fechados/conciliados e registro de conflitos",
                                "Emissão de ADX Receipt assinado no Android Keystore para devolução ao AUTOVEX"
                            )
                            guarantees.forEach { line ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(vertical = 3.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = colors.incomeGreen,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    EngravedLabel(
                                        text = line,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textPrimary,
                                        maxLines = 2
                                    )
                                }
                            }

                            adxFileReadError?.let { err ->
                                Spacer(modifier = Modifier.height(8.dp))
                                EngravedLabel(
                                    text = err,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.expenseRed,
                                    maxLines = 3
                                )
                            }

                            Spacer(modifier = Modifier.height(14.dp))
                            MetallicButton(
                                text = "Receber Pacote .adx (AUTOVEX 2.0)",
                                icon = Icons.Default.FileOpen,
                                tone = FinancialTone.POSITIVE,
                                onClick = { adxDocumentPicker.launch(arrayOf("*/*")) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("adx_pick_file_button")
                            )

                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                MetallicButton(
                                    text = "Parear Chave",
                                    icon = Icons.Default.Key,
                                    tone = FinancialTone.NEUTRAL,
                                    onClick = { showAdxPairingDialog = true },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("adx_pair_key_button")
                                )
                                MetallicButton(
                                    text = "Dry-Run Local",
                                    icon = Icons.Default.PlayArrow,
                                    tone = FinancialTone.TELEMETRY,
                                    onClick = onRunAdxDiagnostic,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("adx_diagnostic_button")
                                )
                            }

                            // Recent ADX 1.0 imported packages
                            if (state.adxPackageHistory.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(14.dp))
                                EngravedLabel(
                                    text = "HISTÓRICO DE PACOTES ADX 1.0 (${state.adxPackageHistory.size})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.telemetryCyan
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    state.adxPackageHistory.take(5).forEach { pkg ->
                                        DebossedWellBox(
                                            modifier = Modifier.fillMaxWidth(),
                                            cornerRadius = 10.dp,
                                            contentPadding = PaddingValues(10.dp)
                                        ) {
                                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    EngravedLabel(
                                                        text = "${pkg.packageId} • ${pkg.syncType}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = colors.textPrimary,
                                                        autoSize = true,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    Spacer(modifier = Modifier.width(8.dp))
                                                    EngravedText(
                                                        text = pkg.overallStatus,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        tone = when (pkg.overallStatus) {
                                                            "ACCEPTED" -> FinancialTone.POSITIVE
                                                            "PARTIAL_ACK", "CONFLICT_PENDING" -> FinancialTone.WARNING
                                                            else -> FinancialTone.NEGATIVE
                                                        }
                                                    )
                                                }
                                                EngravedLabel(
                                                    text = "+${pkg.acceptedCount} novos • ${pkg.updatedCount} atualiz. • ${pkg.duplicateCount} dup • ${pkg.conflictCount} confl. • ${pkg.rejectedCount} rej. | Cursor: ${pkg.confirmedCursor ?: "-"}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = colors.textMuted,
                                                    maxLines = 2
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            state.lastAdxDiagnosticReceipt?.let { receipt ->
                                Spacer(modifier = Modifier.height(14.dp))
                                AdxReceiptViewer(receipt = receipt)
                            }
                        }

                        // Audit Log History
                        SectionPlateHeader(
                            title = "Histórico de Alterações (Auditoria Local)",
                            subtitle = "${state.auditLogs.size} eventos registrados",
                            icon = Icons.Default.History
                        )

                        if (state.auditLogs.isEmpty()) {
                            MetallicSteelCard(contentPadding = PaddingValues(16.dp)) {
                                EngravedLabel(
                                    text = "Nenhuma alteração registrada ainda. Todas as criações, liquidações e fechamentos de período ficam auditados aqui.",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 3
                                )
                            }
                        } else {
                            state.auditLogs.take(15).forEach { log ->
                                MetallicSteelCard(
                                    cornerRadius = 14.dp,
                                    contentPadding = PaddingValues(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = Icons.Default.Shield,
                                                contentDescription = null,
                                                tint = colors.steelHighlight,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            EngravedLabel(
                                                text = "${log.entityType} • ${log.action}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.telemetryCyan
                                            )
                                        }
                                        EngravedLabel(
                                            text = CurrencyFormatter.formatShortDate(log.timestampMillis),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textMuted
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    EngravedLabel(
                                        text = AuditLogFormatter.formatHeadline(log.summary),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textPrimary,
                                        maxLines = 3
                                    )
                                }
                            }
                        }
                    }

                    ReportTab.BACKUP_RESTORE -> {
                        VexFinBackupSection(
                            uiState = backupUiState,
                            onStartExport = onStartBackupExport,
                            onExportTargetSelected = onCompleteBackupExport,
                            onExportCancelled = onCancelBackupExport,
                            onStartRestoreSelect = onStartBackupRestoreSelect,
                            onRestoreSourceSelected = onInspectBackupSource,
                            onRestoreSelectCancelled = onCancelBackupRestoreSelect,
                            onConfirmRestore = onConfirmBackupRestore,
                            onCancelRestorePreview = onCancelBackupRestorePreview,
                            onDismissStatus = onDismissBackupStatus,
                            backupControlState = backupControlState,
                            onTriggerAutoBackupNow = onTriggerAutoBackupNow,
                            onRestoreAutoCopy = onRestoreAutoCopy
                        )
                    }
                }
            }
        }
    }

            item { Spacer(modifier = Modifier.height(20.dp)) }
        }

        // Category Drill-Down Dialog (reused for BOTH Income & Expense categories!)
        drillDownSelection?.let { sel ->
            val txs = remember(sel, state.transactions, filter) {
                FinancialRulesEngine.getTransactionsForCategoryInReport(
                    transactions = state.transactions,
                    categoryId = sel.item.categoryId,
                    type = sel.type,
                    filter = filter
                )
            }
            val isIncome = sel.type == TransactionType.INCOME
            CategoryExpensesDetailDialog(
                category = sel.item,
                periodLabel = "$activePeriodLabel • ${filter.regime.labelPt}",
                expenses = txs,
                accounts = state.accounts,
                onDismiss = { drillDownSelection = null },
                categoryTypeLabel = if (isIncome) "CLASSE DE RECEITA" else "CLASSE DE DESPESA",
                valueTone = if (isIncome) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                accent = if (isIncome) SteelAccent.EMERALD else SteelAccent.CRIMSON,
                usePlannedAmounts = filter.regime == ReportRegime.PLANNED,
                onTransactionClick = { tx ->
                    drillDownSelection = null
                    inspectedTx = TxInspectSelection(tx)
                }
            )
        }

        // Full Transaction Detail Inspection Dialog
        inspectedTx?.let { sel ->
            val catName = categoryMap[sel.transaction.categoryId]?.name ?: "Categoria"
            val accName = accountMap[sel.transaction.accountId]?.name ?: "Conta"
            ReportTransactionInspectDialog(
                transaction = sel.transaction,
                categoryName = catName,
                accountName = accName,
                atypicalReason = sel.atypicalReason,
                onDismiss = { inspectedTx = null },
                onSettleRemaining = onSettleRemaining,
                onEditClick = onEditTransaction,
                onDeleteClick = onDeleteTransaction,
                onHistoryClick = onOpenHistory
            )
        }

        // Custom Start/End Date Picker Dialog
        if (showDateRangeDialog) {
            ReportDateRangeDialog(
                initialStartMillis = periodRange.first,
                initialEndMillis = periodRange.second,
                onDismiss = { showDateRangeDialog = false },
                onApply = { start, end ->
                    onSetCustomDateRange(start, end)
                    showDateRangeDialog = false
                }
            )
        }

        if (showMonthYearPicker) {
            MonthYearPickerDialog(
                initialYear = state.monthlySnapshot.year,
                initialMonthOneBased = state.monthlySnapshot.monthOneBased,
                onDismiss = { showMonthYearPicker = false },
                onSelect = { selectedYear, selectedMonth ->
                    showMonthYearPicker = false
                    onSelectMonthYear(selectedYear, selectedMonth)
                }
            )
        }

        // Advanced Multi-Dimension Filters Modal
        if (showAdvancedFilters) {
            AdvancedFiltersModal(
                currentFilter = filter,
                accounts = state.accounts,
                categories = state.categories,
                onDismiss = { showAdvancedFilters = false },
                onApply = { updated -> onUpdateReportFilter { updated } },
                onReset = onResetReportFilters
            )
        }

        // Stage 3C Export PDF / CSV & Native Android Share Dialog
        exportDialogInitialFormat?.let { initialFmt ->
            val exportCtx = remember(report, state.accounts, state.categories, state.transactions, state.vehicleEvents, state.reimbursements, state.vehicles) {
                ReportExportContext(
                    report = report,
                    accounts = state.accounts,
                    categories = state.categories,
                    transactions = state.transactions,
                    vehicleEvents = state.vehicleEvents,
                    reimbursements = state.reimbursements,
                    vehicles = state.vehicles
                )
            }
            ReportExportDialog(
                initialFormat = initialFmt,
                currentTabSections = currentTabPdfSections,
                currentTabLabel = selectedTab.label,
                exportContext = exportCtx,
                isExporting = isExporting,
                lastArtifact = lastExportArtifact,
                statusMessage = exportStatusMessage,
                isError = exportStatusIsError,
                onDismiss = { exportDialogInitialFormat = null },
                onGeneratePdf = { sections, autoShare -> runPdfExport(sections, autoShare) },
                onGenerateCsv = { dataset, autoShare -> runCsvExport(dataset, autoShare) },
                onShareArtifact = { artifact -> triggerShare(artifact) }
            )
        }

        // ADX 1.0 Receiver Import, Diagnostic, Dry-Run & Signed Receipt Share Dialog
        if (adxReceiverState.showImportDialog) {
            val effectiveMessage = adxShareFeedback?.first ?: adxReceiverState.statusMessage
            val effectiveIsError = adxShareFeedback?.second ?: adxReceiverState.isError
            AdxImportDialog(
                preview = adxReceiverState.preview,
                committedReceipt = adxReceiverState.committedReceipt,
                isBusy = adxReceiverState.isBusy,
                statusMessage = effectiveMessage,
                isError = effectiveIsError,
                onDismiss = {
                    adxShareFeedback = null
                    onDismissAdxDialog()
                },
                onConfirmImport = {
                    adxShareFeedback = null
                    onConfirmAdxImport()
                },
                onShareReceipt = { receipt ->
                    when (val outcome = AdxReceiptShareManager.shareReceipt(context, receipt)) {
                        ShareOutcome.Launched -> {
                            adxShareFeedback = "Recibo assinado pronto para envio ao AUTOVEX 2.0." to false
                        }
                        is ShareOutcome.NoCompatibleApp -> {
                            adxShareFeedback = outcome.message to true
                        }
                        is ShareOutcome.Error -> {
                            adxShareFeedback = outcome.message to true
                        }
                    }
                }
            )
        }

        // Offline ECDSA P-256 Key Pairing Dialog (AUTOVEX 2.0 <-> VexFin)
        if (showAdxPairingDialog) {
            AdxTrustPairingDialog(
                vexFinPublicKeyBase64 = adxReceiverState.vexFinPublicKeyBase64,
                vexFinFingerprint = adxReceiverState.vexFinKeyFingerprint,
                vexFinFullFingerprintSha256 = adxReceiverState.vexFinFullFingerprintSha256,
                vexFinPublicKeyPem = adxReceiverState.vexFinPublicKeyPem,
                vexFinIdentityShareText = adxReceiverState.vexFinIdentityShareText,
                trustedAutovexFingerprint = adxReceiverState.trustedAutovexFingerprint,
                onDismiss = { showAdxPairingDialog = false },
                onSaveAutovexPublicKey = { keyText ->
                    onRegisterAutovexPublicKey(keyText)
                    showAdxPairingDialog = false
                }
            )
        }
    }
}

@Composable
private fun AdxReceiptViewer(receipt: AdxReceipt) {
    val colors = LocalVexFinColors.current
    val statusTone = when (receipt.status) {
        AdxReceiptStatus.ACCEPTED -> FinancialTone.POSITIVE
        AdxReceiptStatus.PARTIALLY_ACCEPTED, AdxReceiptStatus.CONFLICT_PENDING -> FinancialTone.WARNING
        AdxReceiptStatus.REJECTED -> FinancialTone.NEGATIVE
    }

    DebossedWellBox(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("adx_receipt_box"),
        cornerRadius = 14.dp,
        accent = SteelAccent.CYAN,
        contentPadding = PaddingValues(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                EngravedText(
                    text = "ADX RECEIPT • ${receipt.receiptId}",
                    style = NumericCompactStyle,
                    tone = FinancialTone.TELEMETRY,
                    autoSize = true,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                EngravedText(
                    text = receipt.status.name,
                    style = MaterialTheme.typography.labelSmall,
                    tone = statusTone
                )
            }
            JustifiedKeyValueRow(
                label = "Pacote / Origem",
                value = "${receipt.packageId} • ${receipt.sourceApp}",
                valueTone = FinancialTone.NEUTRAL
            )
            JustifiedKeyValueRow(
                label = "Modo",
                value = if (receipt.dryRun) "SIMULAÇÃO (DRY-RUN)" else "IMPORTAÇÃO",
                valueTone = FinancialTone.TELEMETRY
            )
            JustifiedKeyValueRow(
                label = "Validados",
                value = "${receipt.acceptedCount}",
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.POSITIVE
            )
            JustifiedKeyValueRow(
                label = "Duplicados ignorados",
                value = "${receipt.skippedDuplicateCount}",
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEUTRAL
            )
            JustifiedKeyValueRow(
                label = "Conflitos",
                value = "${receipt.conflictCount}",
                valueStyle = NumericCompactStyle,
                valueTone = if (receipt.conflictCount > 0) FinancialTone.WARNING else FinancialTone.NEUTRAL
            )
            receipt.itemReceipts.forEach { item ->
                EngravedLabel(
                    text = "• [${item.recordType}] ${item.externalRecordId} → ${item.outcome.name}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted
                )
            }
        }
    }
}
