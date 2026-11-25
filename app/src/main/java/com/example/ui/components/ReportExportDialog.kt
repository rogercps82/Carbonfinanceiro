package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.domain.export.CsvExportDataset
import com.example.domain.export.ExportArtifact
import com.example.domain.export.ExportFormat
import com.example.domain.export.ExportFormatting
import com.example.domain.export.PdfReportSection
import com.example.domain.export.ReportExportContext
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle

internal fun defaultCsvDatasetForPdfSections(sections: List<PdfReportSection>): CsvExportDataset =
    when (sections.firstOrNull()) {
        PdfReportSection.DRE -> CsvExportDataset.DRE
        PdfReportSection.CATEGORIES -> CsvExportDataset.CATEGORIES
        PdfReportSection.EVOLUTION -> CsvExportDataset.MONTHLY_EVOLUTION
        PdfReportSection.BALANCE_HISTORY, PdfReportSection.PROJECTED_CASH_FLOW -> CsvExportDataset.CASH_FLOW
        PdfReportSection.RECURRING -> CsvExportDataset.RECURRING
        PdfReportSection.TOP_EXPENSES -> CsvExportDataset.TOP_EXPENSES
        PdfReportSection.HISTORICAL_INDICATORS -> CsvExportDataset.HISTORICAL_INDICATORS
        PdfReportSection.ANNUAL_CONSOLIDATED -> CsvExportDataset.ANNUAL_CONSOLIDATED
        PdfReportSection.YEAR_COMPARISON -> CsvExportDataset.YEAR_COMPARISON
        PdfReportSection.REIMBURSEMENTS_VEHICLES -> CsvExportDataset.REIMBURSEMENTS_VEHICLES
        null -> CsvExportDataset.DRE
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReportExportDialog(
    initialFormat: ExportFormat,
    currentTabSections: List<PdfReportSection>,
    currentTabLabel: String,
    exportContext: ReportExportContext,
    isExporting: Boolean,
    lastArtifact: ExportArtifact?,
    statusMessage: String?,
    isError: Boolean,
    onDismiss: () -> Unit,
    onGeneratePdf: (sections: List<PdfReportSection>, autoShare: Boolean) -> Unit,
    onGenerateCsv: (dataset: CsvExportDataset, autoShare: Boolean) -> Unit,
    onShareArtifact: (ExportArtifact) -> Unit
) {
    val colors = LocalVexFinColors.current
    var selectedFormat by remember(initialFormat) { mutableStateOf(initialFormat) }
    var selectedPdfSections by remember(currentTabSections) {
        mutableStateOf(currentTabSections.ifEmpty { listOf(PdfReportSection.DRE) }.toSet())
    }
    var selectedCsvDataset by remember(currentTabSections) {
        mutableStateOf(defaultCsvDatasetForPdfSections(currentTabSections))
    }

    Dialog(
        onDismissRequest = { if (!isExporting) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        MetallicSteelCard(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 690.dp)
                .testTag("report_export_dialog"),
            cornerRadius = 22.dp,
            accent = if (selectedFormat == ExportFormat.PDF) SteelAccent.CYAN else SteelAccent.EMERALD,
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
                            text = "EXPORTAÇÃO & COMPARTILHAMENTO",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan
                        )
                        EngravedText(
                            text = "Exportar Relatório VexFin",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    IconButton(
                        onClick = { if (!isExporting) onDismiss() },
                        enabled = !isExporting,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("export_dialog_close_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Fechar janela de exportação",
                            tint = colors.steelHighlight
                        )
                    }
                }

                // Format Switcher (PDF / CSV)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MetallicFilterChip(
                        label = "Documento PDF",
                        selected = selectedFormat == ExportFormat.PDF,
                        accentColor = colors.telemetryCyan,
                        onClick = { if (!isExporting) selectedFormat = ExportFormat.PDF },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("export_format_pdf_chip")
                    )
                    MetallicFilterChip(
                        label = "Planilha CSV",
                        selected = selectedFormat == ExportFormat.CSV,
                        accentColor = colors.incomeGreen,
                        onClick = { if (!isExporting) selectedFormat = ExportFormat.CSV },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("export_format_csv_chip")
                    )
                }

                // Consistency Summary Well (exact Period, Regime, and Active Filters)
                DebossedWellBox(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 14.dp,
                    accent = SteelAccent.CYAN,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        EngravedLabel(
                            text = "DADOS E FILTROS ESPELHADOS DA TELA",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan
                        )
                        JustifiedKeyValueRow(
                            label = "Período",
                            value = exportContext.formattedPeriodLabel(),
                            valueTone = FinancialTone.NEUTRAL
                        )
                        JustifiedKeyValueRow(
                            label = "Regime",
                            value = exportContext.report.filter.regime.labelPt,
                            valueTone = FinancialTone.TELEMETRY
                        )
                        EngravedLabel(
                            text = "Filtros: ${exportContext.formattedFiltersSummary()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                            maxLines = 2
                        )
                    }
                }

                if (selectedFormat == ExportFormat.PDF) {
                    // Quick Mode Presets
                    EngravedLabel(
                        text = "ESCOPO DO DOCUMENTO PDF",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.steelHighlight
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isCurrentTabOnly = selectedPdfSections == currentTabSections.toSet()
                        val isAllSelected = selectedPdfSections.size == PdfReportSection.entries.size
                        MetallicFilterChip(
                            label = "Aba Atual ($currentTabLabel)",
                            selected = isCurrentTabOnly,
                            accentColor = colors.telemetryCyan,
                            onClick = {
                                if (!isExporting) {
                                    selectedPdfSections = currentTabSections.ifEmpty { listOf(PdfReportSection.DRE) }.toSet()
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("export_pdf_current_tab_chip")
                        )
                        MetallicFilterChip(
                            label = "Consolidado (${PdfReportSection.entries.size})",
                            selected = isAllSelected,
                            accentColor = colors.incomeGreen,
                            onClick = {
                                if (!isExporting) {
                                    selectedPdfSections = PdfReportSection.entries.toSet()
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("export_pdf_consolidated_chip")
                        )
                    }

                    // Individual Section Selector
                    EngravedLabel(
                        text = "SEÇÕES INCLUÍDAS (${selectedPdfSections.size} selecionada(s))",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PdfReportSection.entries.forEach { section ->
                            val isSelected = section in selectedPdfSections
                            MetallicFilterChip(
                                label = section.shortLabelPt,
                                selected = isSelected,
                                accentColor = colors.telemetryCyan,
                                onClick = {
                                    if (!isExporting) {
                                        selectedPdfSections = if (isSelected && selectedPdfSections.size > 1) {
                                            selectedPdfSections - section
                                        } else {
                                            selectedPdfSections + section
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("export_pdf_section_${section.fileSlug}")
                            )
                        }
                    }
                } else {
                    // CSV Dataset Selector (all 10 datasets)
                    EngravedLabel(
                        text = "CONJUNTO DE DADOS CSV (UTF-8 BOM • SEPARADOR ;)",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.steelHighlight
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CsvExportDataset.entries.forEach { dataset ->
                            MetallicFilterChip(
                                label = dataset.titlePt,
                                selected = selectedCsvDataset == dataset,
                                accentColor = colors.incomeGreen,
                                onClick = { if (!isExporting) selectedCsvDataset = dataset },
                                modifier = Modifier.testTag("export_csv_dataset_${dataset.fileSlug}")
                            )
                        }
                    }

                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 12.dp,
                        contentPadding = PaddingValues(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.TableChart,
                                contentDescription = null,
                                tint = colors.incomeGreen,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            EngravedLabel(
                                text = "${selectedCsvDataset.titlePt}: ${selectedCsvDataset.subtitlePt}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textPrimary,
                                maxLines = 2
                            )
                        }
                    }
                }

                // Processing indicator
                if (isExporting) {
                    DebossedWellBox(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("export_loading_box"),
                        cornerRadius = 12.dp,
                        accent = SteelAccent.CYAN,
                        contentPadding = PaddingValues(12.dp)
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
                            EngravedLabel(
                                text = "Gerando arquivo ${selectedFormat.labelPt} com os dados do relatório...",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textPrimary
                            )
                        }
                    }
                }

                // Status / Feedback banner
                if (!statusMessage.isNullOrBlank() && !isExporting) {
                    DebossedWellBox(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("export_status_box"),
                        cornerRadius = 12.dp,
                        accent = if (isError) SteelAccent.CRIMSON else SteelAccent.EMERALD,
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (isError) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = if (isError) colors.expenseRedBright else colors.incomeGreen,
                                modifier = Modifier.size(18.dp)
                            )
                            EngravedLabel(
                                text = statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isError) colors.expenseRedBright else colors.textPrimary,
                                maxLines = 3
                            )
                        }
                    }
                }

                // Generated Artifact Card + Direct Share CTA
                if (lastArtifact != null && !isExporting) {
                    DebossedWellBox(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("export_artifact_card"),
                        cornerRadius = 14.dp,
                        accent = SteelAccent.EMERALD,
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
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = if (lastArtifact.format == ExportFormat.PDF) Icons.Default.PictureAsPdf else Icons.Default.Description,
                                        contentDescription = null,
                                        tint = colors.incomeGreen,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    EngravedText(
                                        text = lastArtifact.fileName,
                                        style = NumericCompactStyle,
                                        tone = FinancialTone.POSITIVE,
                                        maxLines = 1
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                EngravedLabel(
                                    text = ExportFormatting.formatFileSize(lastArtifact.sizeBytes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.steelHighlight
                                )
                            }
                            EngravedLabel(
                                text = lastArtifact.summaryDetail,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textMuted,
                                maxLines = 2
                            )
                            MetallicButton(
                                text = "Compartilhar ${lastArtifact.format.labelPt}",
                                icon = Icons.Default.Share,
                                tone = FinancialTone.POSITIVE,
                                onClick = { onShareArtifact(lastArtifact) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("export_share_generated_btn")
                            )
                        }
                    }
                }

                EngravedDivider()

                // Primary Actions (Generate / Generate & Share)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MetallicButton(
                        text = if (selectedFormat == ExportFormat.PDF) "Gerar PDF" else "Gerar CSV",
                        icon = if (selectedFormat == ExportFormat.PDF) Icons.Default.PictureAsPdf else Icons.Default.TableChart,
                        tone = if (selectedFormat == ExportFormat.PDF) FinancialTone.TELEMETRY else FinancialTone.POSITIVE,
                        enabled = !isExporting,
                        onClick = {
                            if (selectedFormat == ExportFormat.PDF) {
                                val ordered = PdfReportSection.entries.filter { it in selectedPdfSections }
                                onGeneratePdf(ordered, false)
                            } else {
                                onGenerateCsv(selectedCsvDataset, false)
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("export_generate_only_btn")
                    )
                    MetallicButton(
                        text = "Gerar e Compartilhar",
                        icon = Icons.Default.Share,
                        tone = FinancialTone.POSITIVE,
                        enabled = !isExporting,
                        onClick = {
                            if (selectedFormat == ExportFormat.PDF) {
                                val ordered = PdfReportSection.entries.filter { it in selectedPdfSections }
                                onGeneratePdf(ordered, true)
                            } else {
                                onGenerateCsv(selectedCsvDataset, true)
                            }
                        },
                        modifier = Modifier
                            .weight(1.2f)
                            .testTag("export_generate_and_share_btn")
                    )
                }
            }
        }
    }
}
