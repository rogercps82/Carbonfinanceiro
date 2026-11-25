package com.example.domain.export

import com.example.data.local.TransactionEntity
import com.example.domain.model.ReportRegime
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.FinancialRulesEngine
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

/**
 * Stage 3C CSV Exporter.
 *
 * Guarantees:
 * - UTF-8 with BOM (0xEF 0xBB 0xBF) for native Excel compatibility in PT-BR.
 * - Semicolon (;) delimiter for Brazilian spreadsheets.
 * - Full RFC-4180 escaping for quotes, delimiters, and line breaks.
 * - Numeric columns without currency symbols (e.g., 1234,56) for direct formulas/sums.
 * - Strict consistency with Etapa 3A/3B calculations and active filters/regime.
 */
object ReportCsvExporter {

    private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private const val DELIMITER = ';'
    private const val LINE_END = "\r\n"

    data class CsvGenerationOutput(
        val content: String,
        val dataRowCount: Int,
        val fileName: String
    )

    fun exportToFile(
        context: ReportExportContext,
        dataset: CsvExportDataset,
        outputDir: File
    ): ExportArtifact {
        if (!outputDir.exists()) outputDir.mkdirs()
        val generated = generateCsv(context, dataset)
        val file = File(outputDir, generated.fileName)
        FileOutputStream(file).use { out ->
            out.write(UTF8_BOM)
            out.write(generated.content.toByteArray(StandardCharsets.UTF_8))
            out.flush()
        }
        return ExportArtifact(
            file = file,
            fileName = generated.fileName,
            format = ExportFormat.CSV,
            title = "CSV • ${dataset.titlePt}",
            summaryDetail = "${generated.dataRowCount} linha(s) • Regime ${context.report.filter.regime.labelPt}",
            pageCount = 1,
            rowCount = generated.dataRowCount,
            sizeBytes = file.length()
        )
    }

    /**
     * Generates the raw CSV text (without leading BOM bytes; [exportToFile] prepends the UTF-8 BOM).
     * Pure Kotlin so JVM tests can assert exact formatting, escaping, filters, and values.
     */
    fun generateCsv(
        context: ReportExportContext,
        dataset: CsvExportDataset
    ): CsvGenerationOutput {
        val sb = StringBuilder()
        val filter = context.report.filter

        // Explicit metadata block so spreadsheets never mix or misinterpret regime / filters
        appendRow(sb, listOf("Relatório VexFin", dataset.titlePt))
        appendRow(sb, listOf("Período", context.formattedPeriodLabel()))
        appendRow(sb, listOf("Regime Selecionado", filter.regime.labelPt))
        appendRow(sb, listOf("Filtros Aplicados", context.formattedFiltersSummary()))
        appendRow(sb, listOf("Gerado em", ExportFormatting.formatDateTimePtBr(context.generatedAtMillis)))
        appendRow(sb, listOf("Observação de Integridade", "Valores numéricos em reais sem símbolo monetário (separador decimal vírgula). Regimes Efetivado e Previsto identificados explicitamente."))
        sb.append(LINE_END)

        val rowCount = when (dataset) {
            CsvExportDataset.INCOMES -> writeTransactionsTable(
                sb = sb,
                context = context,
                txs = FinancialRulesEngine.getTransactionsForReportExport(
                    transactions = context.transactions,
                    filter = filter,
                    typeFilter = TransactionType.INCOME,
                    includeTransfers = false
                )
            )
            CsvExportDataset.EXPENSES -> writeTransactionsTable(
                sb = sb,
                context = context,
                txs = FinancialRulesEngine.getTransactionsForReportExport(
                    transactions = context.transactions,
                    filter = filter,
                    typeFilter = TransactionType.EXPENSE,
                    includeTransfers = false
                )
            )
            CsvExportDataset.TRANSACTIONS -> writeTransactionsTable(
                sb = sb,
                context = context,
                txs = FinancialRulesEngine.getTransactionsForReportExport(
                    transactions = context.transactions,
                    filter = filter,
                    typeFilter = null,
                    includeTransfers = true
                )
            )
            CsvExportDataset.DRE -> writeDreTable(sb, context)
            CsvExportDataset.CATEGORIES -> writeCategoriesTable(sb, context)
            CsvExportDataset.MONTHLY_EVOLUTION -> writeEvolutionTable(sb, context)
            CsvExportDataset.CASH_FLOW -> writeCashFlowTable(sb, context)
            CsvExportDataset.RECURRING -> writeRecurringTable(sb, context)
            CsvExportDataset.TOP_EXPENSES -> writeTopExpensesTable(sb, context)
            CsvExportDataset.HISTORICAL_INDICATORS -> writeIndicatorsTable(sb, context)
            CsvExportDataset.REIMBURSEMENTS_VEHICLES -> writeVehicleReconciliationTable(sb, context)
            CsvExportDataset.ANNUAL_CONSOLIDATED -> writeAnnualConsolidatedTable(sb, context)
            CsvExportDataset.YEAR_COMPARISON -> writeYearComparisonTable(sb, context)
        }

        val fileName = ExportFormatting.buildSafeFileName(
            prefix = "VexFin",
            slug = dataset.fileSlug,
            regimeSlug = filter.regime.name,
            extension = ExportFormat.CSV.extension,
            timestampMillis = context.generatedAtMillis
        )
        return CsvGenerationOutput(content = sb.toString(), dataRowCount = rowCount, fileName = fileName)
    }

    private fun writeTransactionsTable(
        sb: StringBuilder,
        context: ReportExportContext,
        txs: List<TransactionEntity>
    ): Int {
        val regime = context.report.filter.regime
        val eventsByTxId = context.vehicleEvents
            .filter { !it.linkedTransactionId.isNullOrBlank() }
            .associateBy { it.linkedTransactionId!! }
        val eventsByExtId = context.vehicleEvents
            .filter { !it.externalRecordId.isNullOrBlank() }
            .associateBy { it.externalRecordId!! }

        appendRow(
            sb,
            listOf(
                "Identificador",
                "Tipo",
                "Descrição",
                "Categoria",
                "Conta",
                "Conta Destino",
                "Regime Ativo",
                "Valor no Regime (${regime.labelPt})",
                "Valor Efetivado",
                "Valor Previsto",
                "Situação",
                "Origem",
                "Recorrência",
                "Parcela",
                "Data Competência",
                "Data Vencimento",
                "Data Liquidação",
                "Reembolso Vinculado",
                "Impacta DRE",
                "Observações",
                "Classificação (WORK/PERSONAL)",
                "Natureza Contábil"
            )
        )
        txs.forEach { tx ->
            val activeAmount = when (regime) {
                ReportRegime.EFFECTIVE -> tx.effectiveAmountCents
                ReportRegime.PLANNED -> tx.plannedAmountCents
            }
            val categoryName = context.categoryMap[tx.categoryId]?.name ?: tx.categoryId
            val accountName = context.accountMap[tx.accountId]?.name ?: tx.accountId
            val destAccountName = tx.destinationAccountId?.let { context.accountMap[it]?.name ?: it }.orEmpty()
            val installmentLabel = if (tx.installmentTotal > 1) "${tx.installmentIndex}/${tx.installmentTotal}" else ""
            val impactsDre = if (tx.type == TransactionType.TRANSFER) "Não (Transferência Interna)" else "Sim"
            val matchedEvent = eventsByTxId[tx.id] ?: tx.externalRecordId?.let { eventsByExtId[it] }
            val classificationLabel = matchedEvent?.tripMode?.name ?: "N/A"
            val natureLabel = when {
                !tx.reimbursementId.isNullOrBlank() -> "REEMBOLSO_RECEBIDO"
                tx.vehicleCostType == VehicleCostType.MAINTENANCE -> "MANUTENÇÃO (DESPESA_OPERACIONAL)"
                tx.vehicleCostType != null -> "DESPESA_VEICULAR_${tx.vehicleCostType.name}"
                tx.type == TransactionType.TRANSFER -> "TRANSFERÊNCIA"
                tx.type == TransactionType.INCOME -> "RECEITA_OPERACIONAL"
                else -> "DESPESA_OPERACIONAL"
            }
            appendRow(
                sb,
                listOf(
                    tx.id,
                    ExportFormatting.typeLabelPt(tx.type),
                    tx.title,
                    categoryName,
                    accountName,
                    destAccountName,
                    regime.labelPt,
                    ExportFormatting.formatCsvDecimal(activeAmount),
                    ExportFormatting.formatCsvDecimal(tx.effectiveAmountCents),
                    ExportFormatting.formatCsvDecimal(tx.plannedAmountCents),
                    ExportFormatting.statusLabelPt(tx.status),
                    ExportFormatting.sourceLabelPt(tx.externalSource),
                    ExportFormatting.recurrenceLabelPt(tx.recurrence),
                    installmentLabel,
                    ExportFormatting.formatDatePtBr(tx.competencyDateMillis),
                    ExportFormatting.formatDatePtBr(tx.dueDateMillis),
                    ExportFormatting.formatDatePtBr(tx.settlementDateMillis),
                    tx.reimbursementId.orEmpty(),
                    impactsDre,
                    tx.notes,
                    classificationLabel,
                    natureLabel
                )
            )
        }
        return txs.size
    }

    private fun writeDreTable(sb: StringBuilder, context: ReportExportContext): Int {
        val dre = context.report.dre
        appendRow(sb, listOf("Linha DRE", "Regime", "Valor Efetivado", "Valor Previsto", "Diferença (Efetivo - Previsto)"))
        val rows = listOf(
            listOf(
                "Receitas Operacionais (inclui reembolsos recebidos uma única vez)",
                "Separado por coluna",
                ExportFormatting.formatCsvDecimal(dre.effectiveIncomeCents),
                ExportFormatting.formatCsvDecimal(dre.plannedIncomeCents),
                ExportFormatting.formatCsvDecimal(dre.effectiveIncomeCents - dre.plannedIncomeCents)
            ),
            listOf(
                "Destaque Informativo: Reembolsos Recebidos (já inclusos nas receitas efetivas)",
                "Efetivado",
                ExportFormatting.formatCsvDecimal(dre.effectiveReimbursementsCents),
                "",
                ""
            ),
            listOf(
                "Despesas Operacionais (sem transferências internas ou pagamento de fatura)",
                "Separado por coluna",
                ExportFormatting.formatCsvDecimal(dre.effectiveExpenseCents),
                ExportFormatting.formatCsvDecimal(dre.plannedExpenseCents),
                ExportFormatting.formatCsvDecimal(dre.effectiveExpenseCents - dre.plannedExpenseCents)
            ),
            listOf(
                "Resultado Líquido",
                "Separado por coluna",
                ExportFormatting.formatCsvDecimal(dre.effectiveNetCents),
                ExportFormatting.formatCsvDecimal(dre.plannedNetCents),
                ExportFormatting.formatCsvDecimal(dre.netVarianceCents)
            ),
            listOf(
                "Variação Percentual do Resultado (%)",
                "Efetivo vs Previsto",
                ExportFormatting.formatCsvPercent(dre.netVariancePercent),
                "",
                ""
            )
        )
        rows.forEach { appendRow(sb, it) }
        return rows.size
    }

    private fun writeCategoriesTable(sb: StringBuilder, context: ReportExportContext): Int {
        val regime = context.report.filter.regime.labelPt
        appendRow(
            sb,
            listOf(
                "Tipo",
                "Regime",
                "ID Categoria",
                "Categoria",
                "Valor Total",
                "Participação (%)",
                "Quantidade de Lançamentos"
            )
        )
        var count = 0
        context.report.incomeByCategory.forEach { item ->
            appendRow(
                sb,
                listOf(
                    "Receita",
                    regime,
                    item.categoryId,
                    item.categoryName,
                    ExportFormatting.formatCsvDecimal(item.amountCents),
                    ExportFormatting.formatCsvPercent(item.sharePercent),
                    item.transactionCount.toString()
                )
            )
            count++
        }
        context.report.expenseByCategory.forEach { item ->
            appendRow(
                sb,
                listOf(
                    "Despesa",
                    regime,
                    item.categoryId,
                    item.categoryName,
                    ExportFormatting.formatCsvDecimal(item.amountCents),
                    ExportFormatting.formatCsvPercent(item.sharePercent),
                    item.transactionCount.toString()
                )
            )
            count++
        }
        return count
    }

    private fun writeEvolutionTable(sb: StringBuilder, context: ReportExportContext): Int {
        val evo = context.report.evolution
        val regime = context.report.filter.regime.labelPt
        appendRow(
            sb,
            listOf(
                "Competência",
                "Mês",
                "Regime Selecionado",
                "Receitas Efetivadas",
                "Despesas Efetivadas",
                "Resultado Líquido Efetivado",
                "Receitas Previstas",
                "Despesas Previstas",
                "Resultado Líquido Previsto"
            )
        )
        evo.points.forEach { pt ->
            appendRow(
                sb,
                listOf(
                    pt.monthKey,
                    pt.monthLabel,
                    regime,
                    ExportFormatting.formatCsvDecimal(pt.incomeCents),
                    ExportFormatting.formatCsvDecimal(pt.expenseCents),
                    ExportFormatting.formatCsvDecimal(pt.netCents),
                    ExportFormatting.formatCsvDecimal(pt.plannedIncomeCents),
                    ExportFormatting.formatCsvDecimal(pt.plannedExpenseCents),
                    ExportFormatting.formatCsvDecimal(pt.plannedIncomeCents - pt.plannedExpenseCents)
                )
            )
        }
        val activeRegime = context.report.filter.regime
        // Summary lines (DIV-01: strictly separate EFFECTIVE cols 3..5 vs PLANNED cols 6..8)
        if (activeRegime == ReportRegime.EFFECTIVE) {
            appendRow(
                sb,
                listOf(
                    "MÉDIA (${evo.window.labelPt})",
                    "",
                    regime,
                    ExportFormatting.formatCsvDecimal(evo.averageMonthlyIncomeCents),
                    ExportFormatting.formatCsvDecimal(evo.averageMonthlyExpenseCents),
                    ExportFormatting.formatCsvDecimal(evo.averageMonthlyNetCents),
                    "",
                    "",
                    ""
                )
            )
            if (evo.hasYoYData) {
                appendRow(
                    sb,
                    listOf(
                        "YoY (${evo.yoyCurrentYearLabel} vs ${evo.yoyPreviousYearLabel})",
                        "Variação %",
                        regime,
                        ExportFormatting.formatCsvPercent(evo.yoyIncomeDeltaPercent),
                        ExportFormatting.formatCsvPercent(evo.yoyExpenseDeltaPercent),
                        "",
                        "",
                        "",
                        ""
                    )
                )
            }
        } else {
            appendRow(
                sb,
                listOf(
                    "MÉDIA (${evo.window.labelPt})",
                    "",
                    regime,
                    "",
                    "",
                    "",
                    ExportFormatting.formatCsvDecimal(evo.averageMonthlyIncomeCents),
                    ExportFormatting.formatCsvDecimal(evo.averageMonthlyExpenseCents),
                    ExportFormatting.formatCsvDecimal(evo.averageMonthlyNetCents)
                )
            )
            if (evo.hasYoYData) {
                appendRow(
                    sb,
                    listOf(
                        "YoY (${evo.yoyCurrentYearLabel} vs ${evo.yoyPreviousYearLabel})",
                        "Variação %",
                        regime,
                        "",
                        "",
                        "",
                        ExportFormatting.formatCsvPercent(evo.yoyIncomeDeltaPercent),
                        ExportFormatting.formatCsvPercent(evo.yoyExpenseDeltaPercent),
                        ""
                    )
                )
            }
        }
        return evo.points.size
    }

    private fun writeCashFlowTable(sb: StringBuilder, context: ReportExportContext): Int {
        val bal = context.report.balanceEvolution
        val proj = context.report.projectedCashFlow
        var count = 0

        appendRow(sb, listOf("Bloco", "Escopo", "Data / Período", "Tipo", "Entradas", "Saídas", "Saldo", "Alerta"))
        bal.points.forEach { pt ->
            appendRow(
                sb,
                listOf(
                    "Histórico de Saldo",
                    bal.scopeLabel,
                    ExportFormatting.formatDatePtBr(pt.dateMillis),
                    "Efetivado",
                    ExportFormatting.formatCsvDecimal(pt.inflowsCents),
                    ExportFormatting.formatCsvDecimal(pt.outflowsCents),
                    ExportFormatting.formatCsvDecimal(pt.balanceCents),
                    ""
                )
            )
            count++
        }
        proj.buckets.forEach { b ->
            appendRow(
                sb,
                listOf(
                    "Projeção (${proj.horizon.labelPt})",
                    proj.scopeLabel,
                    b.label,
                    "Previsto",
                    ExportFormatting.formatCsvDecimal(b.plannedInflowsCents),
                    ExportFormatting.formatCsvDecimal(b.plannedOutflowsCents),
                    ExportFormatting.formatCsvDecimal(b.projectedClosingBalanceCents),
                    if (b.isNegativeAlert) "SALDO NEGATIVO PROJETADO" else "OK"
                )
            )
            count++
        }
        return count
    }

    private fun writeRecurringTable(sb: StringBuilder, context: ReportExportContext): Int {
        val rec = context.report.recurringExpenses
        val regime = context.report.filter.regime
        appendRow(sb, listOf("Resumo Recorrentes vs Variáveis", "Regime", "Valor", "Percentual (%)", "Quantidade"))
        appendRow(
            sb,
            listOf(
                "Despesas Recorrentes / Fixas",
                regime.labelPt,
                ExportFormatting.formatCsvDecimal(rec.recurringTotalCents),
                if (rec.hasExpenseBase) ExportFormatting.formatCsvPercent(rec.fixedShareOfExpensesPercent) else "Sem base",
                rec.recurringCount.toString()
            )
        )
        appendRow(
            sb,
            listOf(
                "Despesas Variáveis",
                regime.labelPt,
                ExportFormatting.formatCsvDecimal(rec.variableTotalCents),
                if (rec.hasExpenseBase) ExportFormatting.formatCsvPercent(rec.variableShareOfExpensesPercent) else "Sem base",
                rec.variableCount.toString()
            )
        )
        appendRow(
            sb,
            listOf(
                "Comprometimento Mensal Estimado (Recorrentes)",
                regime.labelPt,
                ExportFormatting.formatCsvDecimal(rec.monthlyCommittedEstimateCents),
                ExportFormatting.formatCsvPercent(rec.fixedShareOfIncomePercent),
                rec.recurringCount.toString()
            )
        )
        sb.append(LINE_END)
        return writeTransactionsTable(sb, context, rec.recurringTransactions)
    }

    private fun writeTopExpensesTable(sb: StringBuilder, context: ReportExportContext): Int {
        val top = context.report.topExpenses
        val regime = context.report.filter.regime
        appendRow(
            sb,
            listOf(
                "Posição",
                "Identificador",
                "Descrição",
                "Categoria",
                "Conta",
                "Regime Ativo",
                "Valor no Regime",
                "Valor Efetivado",
                "Valor Previsto",
                "Participação nas Despesas (%)",
                "Situação",
                "Origem",
                "Data Competência",
                "Data Vencimento",
                "Data Liquidação",
                "Destaque Atípico",
                "Critério Estatístico"
            )
        )
        top.items.forEachIndexed { idx, item ->
            val tx = item.transaction
            appendRow(
                sb,
                listOf(
                    (idx + 1).toString(),
                    tx.id,
                    tx.title,
                    item.categoryName,
                    item.accountName,
                    regime.labelPt,
                    ExportFormatting.formatCsvDecimal(item.displayAmountCents),
                    ExportFormatting.formatCsvDecimal(tx.effectiveAmountCents),
                    ExportFormatting.formatCsvDecimal(tx.plannedAmountCents),
                    ExportFormatting.formatCsvPercent(item.shareOfTotalExpensesPercent),
                    ExportFormatting.statusLabelPt(tx.status),
                    ExportFormatting.sourceLabelPt(tx.externalSource),
                    ExportFormatting.formatDatePtBr(tx.competencyDateMillis),
                    ExportFormatting.formatDatePtBr(tx.dueDateMillis),
                    ExportFormatting.formatDatePtBr(tx.settlementDateMillis),
                    if (item.isAtypical) "Sim" else "Não",
                    item.atypicalReason.orEmpty()
                )
            )
        }
        return top.items.size
    }

    private fun writeIndicatorsTable(sb: StringBuilder, context: ReportExportContext): Int {
        val ind = context.report.historicalIndicators
        val regime = context.report.filter.regime.labelPt
        appendRow(
            sb,
            listOf(
                "Competência",
                "Mês",
                "Regime",
                "Receitas",
                "Despesas",
                "Resultado Líquido",
                "Taxa de Poupança (%)",
                "Comprometimento da Renda (%)",
                "Recorrentes sobre Renda (%)"
            )
        )
        ind.points.forEach { pt ->
            appendRow(
                sb,
                listOf(
                    pt.monthKey,
                    pt.monthLabel,
                    regime,
                    ExportFormatting.formatCsvDecimal(pt.incomeCents),
                    ExportFormatting.formatCsvDecimal(pt.expenseCents),
                    ExportFormatting.formatCsvDecimal(pt.netCents),
                    ExportFormatting.formatCsvPercent(pt.savingsRatePercent),
                    ExportFormatting.formatCsvPercent(pt.commitmentRatioPercent),
                    ExportFormatting.formatCsvPercent(pt.recurringShareOfIncomePercent)
                )
            )
        }
        return ind.points.size
    }

    private fun writeVehicleReconciliationTable(sb: StringBuilder, context: ReportExportContext): Int {
        val rec = context.report.vehicleReconciliation
        val vb = rec.vehicleBreakdown
        val periodLabel = context.formattedPeriodLabel()
        val (rangeStart, rangeEnd) = context.report.filter.period.resolveRange()

        // Block 1: Summary consistency block matching screen report 1:1
        appendRow(
            sb,
            listOf(
                "Período de Referência",
                "Tipo de Registro",
                "Classificação (WORK/PERSONAL)",
                "Categoria / Origem",
                "Descrição",
                "Valor Devido",
                "Valor Solicitado",
                "Valor Recebido",
                "Saldo Pendente",
                "Data Competência / Evento",
                "Data Solicitação",
                "Previsão Pagamento (Sexta)",
                "Data Recebimento",
                "Situação da Conciliação",
                "Impacta Saldo Disponível"
            )
        )

        var rowCount = 0

        // Period Vehicle Events (FUEL / MAINTENANCE / TOLL / TRIP)
        val periodEvents = context.vehicleEvents
            .filter { !it.isLegacyAggregated && it.eventDateMillis in rangeStart..rangeEnd }
            .filter { ev -> context.report.filter.source == null || ev.externalSource == context.report.filter.source }
            .sortedByDescending { it.eventDateMillis }

        periodEvents.forEach { ev ->
            val categoryLabel = when (ev.costType) {
                VehicleCostType.FUEL -> "COMBUSTÍVEL"
                VehicleCostType.MAINTENANCE -> "MANUTENÇÃO (DESPESA_OPERACIONAL)"
                VehicleCostType.TOLL -> "PEDÁGIO"
                VehicleCostType.TRIP -> "VIAGEM (${String.format(java.util.Locale("pt", "BR"), "%.1f", ev.distanceKm)} km)"
                VehicleCostType.OPERATIONAL -> "OPERACIONAL"
                VehicleCostType.INSURANCE_TAX -> "SEGURO/IMPOSTO"
            }
            appendRow(
                sb,
                listOf(
                    periodLabel,
                    "DESPESA_VEICULAR",
                    ev.tripMode.name,
                    categoryLabel,
                    ev.description,
                    ExportFormatting.formatCsvDecimal(ev.totalAmountCents),
                    "0,00",
                    "0,00",
                    "0,00",
                    ExportFormatting.formatDatePtBr(ev.eventDateMillis),
                    "",
                    "",
                    "",
                    if (ev.costType == VehicleCostType.MAINTENANCE) "Despesa operacional (sem reembolso)" else "Custo registrado (${ev.tripMode.name})",
                    if (ev.linkedTransactionId != null) "Sim (Despesa vinculada)" else "Não (Telemetria)"
                )
            )
            rowCount++
        }

        // Individual Reimbursements (KM & Toll) — never exported as realized income unless amountReceivedCents > 0
        rec.items.forEach { item ->
            val recordType = when (item.status) {
                ReimbursementStatus.RECEIVED -> "RECEITA_EFETIVA_REEMBOLSO"
                ReimbursementStatus.PARTIALLY_RECEIVED -> "REEMBOLSO_PARCIAL"
                else -> "REEMBOLSO_A_RECEBER"
            }
            val cashImpact = if (item.amountReceivedCents > 0L) {
                "Parcial/Efetivo (somente R$ ${ExportFormatting.formatCsvDecimal(item.amountReceivedCents)})"
            } else {
                "Não (Previsão / Direito a receber)"
            }
            val requestDateText = when {
                item.requestDateMillis != null -> ExportFormatting.formatDatePtBr(item.requestDateMillis)
                item.status == ReimbursementStatus.PENDING_DUE -> ""
                else -> "Indisponível"
            }
            appendRow(
                sb,
                listOf(
                    periodLabel,
                    recordType,
                    "WORK",
                    item.kind.labelPt.uppercase(),
                    item.description,
                    ExportFormatting.formatCsvDecimal(item.amountDueCents),
                    ExportFormatting.formatCsvDecimal(item.amountRequestedCents),
                    ExportFormatting.formatCsvDecimal(item.amountReceivedCents),
                    ExportFormatting.formatCsvDecimal(item.amountPendingCents),
                    ExportFormatting.formatDatePtBr(item.competencyDateMillis),
                    requestDateText,
                    ExportFormatting.formatDatePtBr(item.expectedPaymentDateMillis),
                    ExportFormatting.formatDatePtBr(item.receiptDateMillis),
                    ExportFormatting.reimbursementStatusLabelPt(item.status),
                    cashImpact
                )
            )
            rowCount++
        }

        // Weekly Reimbursement Cycles (strictly scoped to the requested period — never leaked from other periods)
        rec.weeklyCycles.forEach { cycle ->
            appendRow(
                sb,
                listOf(
                    periodLabel,
                    "CICLO_SEMANAL_REEMBOLSO",
                    "WORK",
                    "KM + PEDÁGIO (${cycle.itemCount} item(ns))",
                    "Semana ${cycle.weekLabel}",
                    ExportFormatting.formatCsvDecimal(cycle.totalDueCents),
                    ExportFormatting.formatCsvDecimal(cycle.totalRequestedCents),
                    ExportFormatting.formatCsvDecimal(cycle.totalReceivedCents),
                    ExportFormatting.formatCsvDecimal(cycle.totalPendingCents),
                    ExportFormatting.formatDatePtBr(cycle.weekStartMillis),
                    "",
                    ExportFormatting.formatDatePtBr(cycle.expectedPaymentDateMillis),
                    "",
                    if (cycle.isForecastOnly) "${ExportFormatting.reimbursementStatusLabelPt(cycle.status)} (Previsão não confirmada)" else ExportFormatting.reimbursementStatusLabelPt(cycle.status),
                    if (cycle.totalReceivedCents > 0L) "Somente valor recebido" else "Não (Previsão semanal)"
                )
            )
            rowCount++
        }

        // Summary reconciliation block (exact accounting closure — does not increment dataRowCount)
        sb.append(LINE_END)
        appendRow(sb, listOf("RESUMO CONCILIADO ($periodLabel)", "Valor"))
        appendRow(sb, listOf("Critério de Agrupamento", rec.groupingCriterionLabel))
        appendRow(sb, listOf("Distinção Temporal", "Competência do evento (viagem/ocorrência) separada da data efetiva de caixa (DRE)"))
        appendRow(sb, listOf("Origem das Datas", "Competência = data do evento; Solicitação = registro original de auditoria (ou Indisponível); Recebimento = parcelas ativas 1:N (reimbursementId)"))
        appendRow(sb, listOf("Custos WORK (período)", ExportFormatting.formatCsvDecimal(vb.workCents)))
        appendRow(sb, listOf("Custos PERSONAL (período)", ExportFormatting.formatCsvDecimal(vb.personalCents)))
        appendRow(sb, listOf("Manutenção (estritamente despesa)", ExportFormatting.formatCsvDecimal(vb.maintenanceCents)))
        appendRow(sb, listOf("Reembolsos Pendentes Não Solicitados — PENDING_DUE (período)", ExportFormatting.formatCsvDecimal(rec.pendingUnrequestedCents)))
        appendRow(sb, listOf("Reembolsos Solicitados — REQUESTED (período)", ExportFormatting.formatCsvDecimal(rec.requestedCents)))
        appendRow(sb, listOf("Reembolsos Parciais — PARTIALLY_RECEIVED Devido (período)", ExportFormatting.formatCsvDecimal(rec.partiallyReceivedDueCents)))
        appendRow(sb, listOf("Reembolsos Parciais — PARTIALLY_RECEIVED Pago (período)", ExportFormatting.formatCsvDecimal(rec.partiallyReceivedPaidCents)))
        appendRow(sb, listOf("Reembolsos Parciais — PARTIALLY_RECEIVED Saldo Pendente (período)", ExportFormatting.formatCsvDecimal(rec.partiallyReceivedPendingCents)))
        appendRow(sb, listOf("Saldo Pendente Líquido Total — Não Solicitado + Solicitado + Parcial Pendente (período)", ExportFormatting.formatCsvDecimal(rec.netPendingCents)))
        appendRow(sb, listOf("KM Pendente (período)", ExportFormatting.formatCsvDecimal(rec.kmPendingCents)))
        appendRow(sb, listOf("Pedágio Pendente (período)", ExportFormatting.formatCsvDecimal(rec.tollPendingCents)))
        appendRow(sb, listOf("Reembolsos Efetivamente Recebidos — Separado do Pendente (período)", ExportFormatting.formatCsvDecimal(rec.effectivelyReceivedCents)))
        appendRow(sb, listOf("Ciclos Semanais no Período", if (rec.weeklyCycles.isEmpty()) "Nenhum ciclo semanal no período" else "${rec.weeklyCycles.size} ciclo(s)"))
        appendRow(sb, listOf("Total Contas a Receber em Aberto (geral)", ExportFormatting.formatCsvDecimal(rec.totalAccountsReceivableCents)))

        if (rec.byVehicle.isNotEmpty()) {
            sb.append(LINE_END)
            appendRow(sb, listOf("CONCILIAÇÃO POR VEÍCULO ($periodLabel)", "WORK", "PERSONAL", "Manutenção", "Reemb. Devido", "Reemb. Recebido", "Reemb. Pendente"))
            rec.byVehicle.forEach { v ->
                appendRow(
                    sb,
                    listOf(
                        v.vehicleLabel,
                        ExportFormatting.formatCsvDecimal(v.workCents),
                        ExportFormatting.formatCsvDecimal(v.personalCents),
                        ExportFormatting.formatCsvDecimal(v.maintenanceCents),
                        ExportFormatting.formatCsvDecimal(v.reimbursementDueCents),
                        ExportFormatting.formatCsvDecimal(v.reimbursementReceivedCents),
                        ExportFormatting.formatCsvDecimal(v.reimbursementPendingCents)
                    )
                )
            }
        }

        return rowCount
    }

    private fun writeAnnualConsolidatedTable(sb: StringBuilder, context: ReportExportContext): Int {
        val annual = context.report.annualConsolidated
        appendRow(
            sb,
            listOf(
                "Ano",
                "Competência",
                "Mês",
                "Receita Efetiva",
                "Despesa Efetiva",
                "Resultado Efetivo",
                "Receita Prevista",
                "Despesa Prevista",
                "Resultado Projetado",
                "Status do Período"
            )
        )
        annual.months.forEach { m ->
            appendRow(
                sb,
                listOf(
                    annual.year.toString(),
                    m.monthKey,
                    m.monthLabel,
                    ExportFormatting.formatCsvDecimal(m.effectiveIncomeCents),
                    ExportFormatting.formatCsvDecimal(m.effectiveExpenseCents),
                    ExportFormatting.formatCsvDecimal(m.effectiveNetCents),
                    ExportFormatting.formatCsvDecimal(m.plannedIncomeCents),
                    ExportFormatting.formatCsvDecimal(m.plannedExpenseCents),
                    ExportFormatting.formatCsvDecimal(m.plannedNetCents),
                    ExportFormatting.periodStatusLabelPt(m.periodStatus)
                )
            )
        }
        sb.append(LINE_END)
        appendRow(
            sb,
            listOf(
                annual.year.toString(),
                "TOTAL_ANUAL",
                "Total ${annual.year} (Jan–Dez)",
                ExportFormatting.formatCsvDecimal(annual.totalEffectiveIncomeCents),
                ExportFormatting.formatCsvDecimal(annual.totalEffectiveExpenseCents),
                ExportFormatting.formatCsvDecimal(annual.totalEffectiveNetCents),
                ExportFormatting.formatCsvDecimal(annual.totalPlannedIncomeCents),
                ExportFormatting.formatCsvDecimal(annual.totalPlannedExpenseCents),
                ExportFormatting.formatCsvDecimal(annual.totalPlannedNetCents),
                if (annual.isPartialCurrentYear) "ANO EM ANDAMENTO" else "COMPLETO"
            )
        )
        val activeRegime = context.report.filter.regime
        if (activeRegime == ReportRegime.EFFECTIVE) {
            appendRow(
                sb,
                listOf(
                    annual.year.toString(),
                    "MEDIA_MENSAL",
                    "Média Real (${annual.activeMonthsCount} mês(es) ativo(s))",
                    ExportFormatting.formatCsvDecimal(annual.averageMonthlyEffectiveIncomeCents),
                    ExportFormatting.formatCsvDecimal(annual.averageMonthlyEffectiveExpenseCents),
                    ExportFormatting.formatCsvDecimal(annual.averageMonthlyEffectiveNetCents),
                    "",
                    "",
                    "",
                    annual.averageCriterionLabel
                )
            )
            annual.bestMonth?.let { best ->
                appendRow(sb, listOf(annual.year.toString(), "MELHOR_MES", best.monthLabel, "", "", ExportFormatting.formatCsvDecimal(best.effectiveNetCents), "", "", "", "Efetivado"))
            }
            annual.worstMonth?.let { worst ->
                appendRow(sb, listOf(annual.year.toString(), "PIOR_MES", worst.monthLabel, "", "", ExportFormatting.formatCsvDecimal(worst.effectiveNetCents), "", "", "", "Efetivado"))
            }
        } else {
            appendRow(
                sb,
                listOf(
                    annual.year.toString(),
                    "MEDIA_MENSAL",
                    "Média Prevista (${annual.activePlannedMonthsCount} mês(es) ativo(s))",
                    "",
                    "",
                    "",
                    ExportFormatting.formatCsvDecimal(annual.averageMonthlyPlannedIncomeCents),
                    ExportFormatting.formatCsvDecimal(annual.averageMonthlyPlannedExpenseCents),
                    ExportFormatting.formatCsvDecimal(annual.averageMonthlyPlannedNetCents),
                    annual.plannedAverageCriterionLabel
                )
            )
            annual.bestPlannedMonth?.let { best ->
                appendRow(sb, listOf(annual.year.toString(), "MELHOR_MES", best.monthLabel, "", "", "", "", "", ExportFormatting.formatCsvDecimal(best.plannedNetCents), "Previsto"))
            }
            annual.worstPlannedMonth?.let { worst ->
                appendRow(sb, listOf(annual.year.toString(), "PIOR_MES", worst.monthLabel, "", "", "", "", "", ExportFormatting.formatCsvDecimal(worst.plannedNetCents), "Previsto"))
            }
        }
        return annual.months.size
    }

    private fun writeYearComparisonTable(sb: StringBuilder, context: ReportExportContext): Int {
        val cmp = context.report.yearComparison
        val regime = cmp.regime
        val regimeLabel = regime.labelPt
        val regimeAdjFem = if (regime == ReportRegime.EFFECTIVE) "Efetiva" else "Prevista"
        val regimeAdjMasc = if (regime == ReportRegime.EFFECTIVE) "Efetivo" else "Previsto"
        appendRow(
            sb,
            listOf(
                "Escopo",
                "Indicador",
                "Ano ${cmp.yearA}",
                "Ano ${cmp.yearB}",
                "Diferença (R$)",
                "Variação (%)",
                "Critério"
            )
        )
        if (cmp.isSameYearInvalid) {
            appendRow(
                sb,
                listOf(
                    "Validação • $regimeLabel",
                    "Comparação inválida",
                    "",
                    "",
                    "",
                    "",
                    cmp.criterionLabel
                )
            )
            return 0
        }
        val annualScope = if (cmp.isYtdMode && cmp.ytdCutoffMonth != null) {
            "Anual YTD (Jan–${FinancialRulesEngine.monthShortNamePt(cmp.ytdCutoffMonth)}) • $regimeLabel"
        } else {
            "Anual (Jan–Dez) • $regimeLabel"
        }
        val sameMonthScope = "Mesmo Mês (${cmp.sameMonthShortName}) • $regimeLabel"
        val sameMonthCriterion = "${cmp.sameMonthShortName}/${cmp.yearA} vs ${cmp.sameMonthShortName}/${cmp.yearB} • Regime $regimeLabel"
        val rows = listOf(
            listOf(
                annualScope,
                "Receita $regimeAdjFem",
                ExportFormatting.formatCsvDecimal(cmp.activeYearAIncomeCents),
                ExportFormatting.formatCsvDecimal(cmp.activeYearBIncomeCents),
                ExportFormatting.formatCsvDecimal(cmp.activeIncomeDiffCents),
                cmp.activeIncomeDiffPercent?.let { ExportFormatting.formatCsvPercent(it) } ?: "Sem base anterior",
                cmp.criterionLabel
            ),
            listOf(
                annualScope,
                "Despesa $regimeAdjFem",
                ExportFormatting.formatCsvDecimal(cmp.activeYearAExpenseCents),
                ExportFormatting.formatCsvDecimal(cmp.activeYearBExpenseCents),
                ExportFormatting.formatCsvDecimal(cmp.activeExpenseDiffCents),
                cmp.activeExpenseDiffPercent?.let { ExportFormatting.formatCsvPercent(it) } ?: "Sem base anterior",
                cmp.criterionLabel
            ),
            listOf(
                annualScope,
                "Resultado $regimeAdjMasc",
                ExportFormatting.formatCsvDecimal(cmp.activeYearANetCents),
                ExportFormatting.formatCsvDecimal(cmp.activeYearBNetCents),
                ExportFormatting.formatCsvDecimal(cmp.activeNetDiffCents),
                cmp.activeNetDiffPercent?.let { ExportFormatting.formatCsvPercent(it) } ?: "Sem base anterior",
                cmp.criterionLabel
            ),
            listOf(
                sameMonthScope,
                "Receita $regimeAdjFem (${cmp.sameMonthShortName})",
                ExportFormatting.formatCsvDecimal(cmp.activeSameMonthYearAIncomeCents),
                ExportFormatting.formatCsvDecimal(cmp.activeSameMonthYearBIncomeCents),
                ExportFormatting.formatCsvDecimal(cmp.activeSameMonthIncomeDiffCents),
                cmp.activeSameMonthIncomeDiffPercent?.let { ExportFormatting.formatCsvPercent(it) } ?: "Sem base anterior",
                sameMonthCriterion
            ),
            listOf(
                sameMonthScope,
                "Despesa $regimeAdjFem (${cmp.sameMonthShortName})",
                ExportFormatting.formatCsvDecimal(cmp.activeSameMonthYearAExpenseCents),
                ExportFormatting.formatCsvDecimal(cmp.activeSameMonthYearBExpenseCents),
                ExportFormatting.formatCsvDecimal(cmp.activeSameMonthExpenseDiffCents),
                cmp.activeSameMonthExpenseDiffPercent?.let { ExportFormatting.formatCsvPercent(it) } ?: "Sem base anterior",
                sameMonthCriterion
            ),
            listOf(
                sameMonthScope,
                "Resultado $regimeAdjMasc (${cmp.sameMonthShortName})",
                ExportFormatting.formatCsvDecimal(cmp.activeSameMonthYearANetCents),
                ExportFormatting.formatCsvDecimal(cmp.activeSameMonthYearBNetCents),
                ExportFormatting.formatCsvDecimal(cmp.activeSameMonthNetDiffCents),
                cmp.activeSameMonthNetDiffPercent?.let { ExportFormatting.formatCsvPercent(it) } ?: "Sem base anterior",
                sameMonthCriterion
            )
        )
        rows.forEach { appendRow(sb, it) }
        return rows.size
    }

    internal fun escapeCsvField(value: String): String {
        val needsQuotes = value.indexOf(DELIMITER) >= 0 ||
            value.indexOf('"') >= 0 ||
            value.indexOf('\n') >= 0 ||
            value.indexOf('\r') >= 0
        if (!needsQuotes) return value
        val escaped = value.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    private fun appendRow(sb: StringBuilder, columns: List<String>) {
        columns.forEachIndexed { idx, col ->
            if (idx > 0) sb.append(DELIMITER)
            sb.append(escapeCsvField(col))
        }
        sb.append(LINE_END)
    }
}
