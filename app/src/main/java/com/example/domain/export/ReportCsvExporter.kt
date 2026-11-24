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
        // Summary lines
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
                ExportFormatting.formatCsvPercent(rec.fixedShareOfExpensesPercent),
                rec.recurringCount.toString()
            )
        )
        appendRow(
            sb,
            listOf(
                "Despesas Variáveis",
                regime.labelPt,
                ExportFormatting.formatCsvDecimal(rec.variableTotalCents),
                ExportFormatting.formatCsvPercent((100f - rec.fixedShareOfExpensesPercent).coerceAtLeast(0f)),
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
                    ExportFormatting.formatDatePtBr(item.requestDateMillis),
                    ExportFormatting.formatDatePtBr(item.expectedPaymentDateMillis),
                    ExportFormatting.formatDatePtBr(item.receiptDateMillis),
                    ExportFormatting.reimbursementStatusLabelPt(item.status),
                    cashImpact
                )
            )
            rowCount++
        }

        // Weekly Reimbursement Cycles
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

        // Summary reconciliation block
        sb.append(LINE_END)
        appendRow(sb, listOf("RESUMO CONCILIADO ($periodLabel)", "Valor"))
        appendRow(sb, listOf("Custos WORK (período)", ExportFormatting.formatCsvDecimal(vb.workCents)))
        appendRow(sb, listOf("Custos PERSONAL (período)", ExportFormatting.formatCsvDecimal(vb.personalCents)))
        appendRow(sb, listOf("Manutenção (estritamente despesa)", ExportFormatting.formatCsvDecimal(vb.maintenanceCents)))
        appendRow(sb, listOf("Reembolsos Pendentes Não Solicitados (período)", ExportFormatting.formatCsvDecimal(rec.pendingUnrequestedCents)))
        appendRow(sb, listOf("Reembolsos Solicitados (período)", ExportFormatting.formatCsvDecimal(rec.requestedCents)))
        appendRow(sb, listOf("Reembolsos Efetivamente Recebidos (período)", ExportFormatting.formatCsvDecimal(rec.effectivelyReceivedCents)))
        appendRow(sb, listOf("Saldo Pendente de Reembolsos (período)", ExportFormatting.formatCsvDecimal(rec.netPendingCents)))
        appendRow(sb, listOf("Total Contas a Receber em Aberto (geral)", ExportFormatting.formatCsvDecimal(rec.totalAccountsReceivableCents)))

        return rowCount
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
