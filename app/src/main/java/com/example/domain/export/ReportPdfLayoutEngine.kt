package com.example.domain.export

import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.ReportRegime

/**
 * Pure-Kotlin A4 PDF pagination and visual block layout engine.
 *
 * Page specification: A4 Portrait (595 x 842 pt), margins 36 pt,
 * fixed header band on every page, fixed footer with "Página X de Y",
 * atomic block placement, and automatic multi-page table splitting with repeating column headers.
 */
object ReportPdfLayoutEngine {

    const val PAGE_WIDTH = 595f
    const val PAGE_HEIGHT = 842f
    const val MARGIN_X = 36f
    const val CONTENT_WIDTH = PAGE_WIDTH - (MARGIN_X * 2f)
    const val HEADER_HEIGHT = 84f
    const val CONTINUATION_HEADER_HEIGHT = 46f
    const val FOOTER_HEIGHT = 28f
    const val CONTENT_BOTTOM_Y = PAGE_HEIGHT - FOOTER_HEIGHT - 12f

    enum class AccentTone {
        NEUTRAL, POSITIVE, NEGATIVE, CYAN, AMBER
    }

    data class KpiMetric(
        val label: String,
        val value: String,
        val detail: String = "",
        val tone: AccentTone = AccentTone.NEUTRAL
    )

    data class HorizontalBarRow(
        val label: String,
        val valueLabel: String,
        val sharePercent: Float,
        val countLabel: String,
        val colorHex: Long
    )

    data class EvolutionBarSeriesPoint(
        val label: String,
        val incomeCents: Long,
        val expenseCents: Long,
        val netCents: Long
    )

    data class LineSeriesPoint(
        val label: String,
        val valueCents: Long,
        val isAlert: Boolean = false
    )

    data class TableColumn(
        val header: String,
        val weight: Float,
        val alignRight: Boolean = false
    )

    sealed class PdfBlock(val heightPt: Float) {
        data class SectionTitle(
            val title: String,
            val subtitle: String,
            val tone: AccentTone
        ) : PdfBlock(38f)

        data class KpiRow(
            val metrics: List<KpiMetric>
        ) : PdfBlock(54f)

        data class CalloutBox(
            val title: String,
            val bodyLines: List<String>,
            val tone: AccentTone
        ) : PdfBlock(24f + (bodyLines.size * 13f))

        data class HorizontalBarChart(
            val title: String,
            val bars: List<HorizontalBarRow>,
            val tone: AccentTone
        ) : PdfBlock(26f + (bars.size * 22f) + 8f)

        data class EvolutionChart(
            val title: String,
            val subtitle: String,
            val points: List<EvolutionBarSeriesPoint>
        ) : PdfBlock(148f)

        data class LineChart(
            val title: String,
            val subtitle: String,
            val points: List<LineSeriesPoint>,
            val accent: AccentTone,
            val showZeroLine: Boolean = false
        ) : PdfBlock(136f)

        data class TableHeader(
            val columns: List<TableColumn>
        ) : PdfBlock(22f)

        data class TableRow(
            val columns: List<TableColumn>,
            val cells: List<String>,
            val striped: Boolean,
            val highlightTone: AccentTone? = null,
            val bold: Boolean = false
        ) : PdfBlock(20f)

        data class SpacerBlock(val spacePt: Float) : PdfBlock(spacePt)
    }

    data class PositionedBlock(
        val topY: Float,
        val block: PdfBlock
    )

    data class PdfPagePlan(
        val pageNumber: Int,
        val totalPages: Int,
        val isFirstPage: Boolean,
        val blocks: List<PositionedBlock>
    )

    data class PdfDocumentPlan(
        val reportTitle: String,
        val periodLabel: String,
        val generatedAtLabel: String,
        val regimeLabel: String,
        val filtersSummary: String,
        val sectionsIncluded: List<PdfReportSection>,
        val pages: List<PdfPagePlan>,
        val fileName: String
    ) {
        val totalPages: Int get() = pages.size
    }

    fun buildPlan(
        context: ReportExportContext,
        sections: List<PdfReportSection>
    ): PdfDocumentPlan {
        val normalizedSections = if (sections.isEmpty()) PdfReportSection.entries else sections.distinct()
        val report = context.report
        val filter = report.filter

        val reportTitle = when {
            normalizedSections.size == 1 -> normalizedSections.first().titlePt
            normalizedSections.size == PdfReportSection.entries.size -> "Relatório Financeiro Consolidado"
            else -> "Relatório Financeiro Personalizado (${normalizedSections.size} seções)"
        }
        val slug = when {
            normalizedSections.size == 1 -> normalizedSections.first().fileSlug
            else -> "consolidado"
        }

        val paginator = Paginator()

        // High-level executive KPIs at top of page 1
        paginator.addBlock(
            PdfBlock.KpiRow(
                listOf(
                    KpiMetric(
                        label = "RECEITAS (${filter.regime.labelPt.uppercase()})",
                        value = CurrencyFormatter.formatCents(
                            if (filter.regime == ReportRegime.EFFECTIVE) report.dre.effectiveIncomeCents else report.dre.plannedIncomeCents
                        ),
                        detail = "Regime ativo",
                        tone = AccentTone.POSITIVE
                    ),
                    KpiMetric(
                        label = "DESPESAS (${filter.regime.labelPt.uppercase()})",
                        value = CurrencyFormatter.formatCents(
                            if (filter.regime == ReportRegime.EFFECTIVE) report.dre.effectiveExpenseCents else report.dre.plannedExpenseCents
                        ),
                        detail = "Sem transferências",
                        tone = AccentTone.NEGATIVE
                    ),
                    KpiMetric(
                        label = "RESULTADO LÍQUIDO",
                        value = CurrencyFormatter.formatCents(
                            if (filter.regime == ReportRegime.EFFECTIVE) report.dre.effectiveNetCents else report.dre.plannedNetCents,
                            showPositiveSign = true
                        ),
                        detail = "Efetivo vs Previsto",
                        tone = if ((if (filter.regime == ReportRegime.EFFECTIVE) report.dre.effectiveNetCents else report.dre.plannedNetCents) >= 0L) {
                            AccentTone.POSITIVE
                        } else {
                            AccentTone.NEGATIVE
                        }
                    ),
                    KpiMetric(
                        label = "SALDO FINAL DO PERÍODO",
                        value = CurrencyFormatter.formatCents(report.balanceEvolution.closingBalanceCents),
                        detail = report.balanceEvolution.scopeLabel.take(22),
                        tone = AccentTone.CYAN
                    )
                )
            )
        )
        paginator.addBlock(PdfBlock.SpacerBlock(10f))

        normalizedSections.forEach { section ->
            when (section) {
                PdfReportSection.DRE -> appendDreSection(paginator, context)
                PdfReportSection.CATEGORIES -> appendCategoriesSection(paginator, context)
                PdfReportSection.EVOLUTION -> appendEvolutionSection(paginator, context)
                PdfReportSection.BALANCE_HISTORY -> appendBalanceHistorySection(paginator, context)
                PdfReportSection.PROJECTED_CASH_FLOW -> appendProjectedCashFlowSection(paginator, context)
                PdfReportSection.RECURRING -> appendRecurringSection(paginator, context)
                PdfReportSection.TOP_EXPENSES -> appendTopExpensesSection(paginator, context)
                PdfReportSection.HISTORICAL_INDICATORS -> appendIndicatorsSection(paginator, context)
            }
            paginator.addBlock(PdfBlock.SpacerBlock(12f))
        }

        val pages = paginator.finish()
        val fileName = ExportFormatting.buildSafeFileName(
            prefix = "VexFin",
            slug = slug,
            regimeSlug = filter.regime.name,
            extension = ExportFormat.PDF.extension,
            timestampMillis = context.generatedAtMillis
        )

        return PdfDocumentPlan(
            reportTitle = reportTitle,
            periodLabel = context.formattedPeriodLabel(),
            generatedAtLabel = ExportFormatting.formatDateTimePtBr(context.generatedAtMillis),
            regimeLabel = filter.regime.labelPt,
            filtersSummary = context.formattedFiltersSummary(),
            sectionsIncluded = normalizedSections,
            pages = pages,
            fileName = fileName
        )
    }

    private fun appendDreSection(p: Paginator, ctx: ReportExportContext) {
        val dre = ctx.report.dre
        p.addSectionHeader(
            PdfBlock.SectionTitle(
                title = "1. DRE Gerencial Simplificada",
                subtitle = "Regimes Efetivado e Previsto estritamente separados • Sem transferências internas ou dupla contagem",
                tone = AccentTone.CYAN
            )
        )
        val cols = listOf(
            TableColumn("Descrição da Linha", 0.44f),
            TableColumn("Efetivado", 0.19f, alignRight = true),
            TableColumn("Previsto", 0.19f, alignRight = true),
            TableColumn("Diferença", 0.18f, alignRight = true)
        )
        val rows = listOf(
            TableRowSpec(
                cells = listOf(
                    "Receitas Operacionais",
                    CurrencyFormatter.formatCents(dre.effectiveIncomeCents),
                    CurrencyFormatter.formatCents(dre.plannedIncomeCents),
                    CurrencyFormatter.formatCents(dre.effectiveIncomeCents - dre.plannedIncomeCents, true)
                ),
                tone = AccentTone.POSITIVE
            ),
            TableRowSpec(
                cells = listOf(
                    "  (-) Destaque: Reembolsos recebidos (inclusos)",
                    CurrencyFormatter.formatCents(dre.effectiveReimbursementsCents),
                    "—",
                    "—"
                )
            ),
            TableRowSpec(
                cells = listOf(
                    "Despesas Operacionais",
                    CurrencyFormatter.formatCents(dre.effectiveExpenseCents),
                    CurrencyFormatter.formatCents(dre.plannedExpenseCents),
                    CurrencyFormatter.formatCents(dre.effectiveExpenseCents - dre.plannedExpenseCents, true)
                ),
                tone = AccentTone.NEGATIVE
            ),
            TableRowSpec(
                cells = listOf(
                    "Resultado Líquido do Período",
                    CurrencyFormatter.formatCents(dre.effectiveNetCents, true),
                    CurrencyFormatter.formatCents(dre.plannedNetCents, true),
                    CurrencyFormatter.formatCents(dre.netVarianceCents, true)
                ),
                tone = if (dre.effectiveNetCents >= 0L) AccentTone.POSITIVE else AccentTone.NEGATIVE,
                bold = true
            )
        )
        p.addTable(cols, rows)
        p.addBlock(
            PdfBlock.CalloutBox(
                title = "Comparação Efetivo vs Projetado",
                bodyLines = listOf(
                    "Desvio líquido: ${CurrencyFormatter.formatCents(dre.netVarianceCents, true)} (${ExportFormatting.formatSignedPercentDisplay(dre.netVariancePercent)}) em relação ao resultado previsto.",
                    "Transferências entre contas próprias e pagamentos de fatura não entram como receita ou despesa na DRE."
                ),
                tone = AccentTone.CYAN
            )
        )
    }

    private fun appendCategoriesSection(p: Paginator, ctx: ReportExportContext) {
        val regimeLabel = ctx.report.filter.regime.labelPt
        val incomes = ctx.report.incomeByCategory
        val expenses = ctx.report.expenseByCategory

        p.addSectionHeader(
            PdfBlock.SectionTitle(
                title = "2. Receitas e Despesas por Categoria ($regimeLabel)",
                subtitle = "Distribuição percentual, valores consolidados e quantidade de lançamentos",
                tone = AccentTone.NEUTRAL
            )
        )

        if (incomes.isEmpty()) {
            p.addBlock(
                PdfBlock.CalloutBox(
                    title = "Receitas por Categoria ($regimeLabel)",
                    bodyLines = listOf("Nenhuma receita encontrada para o período, regime e filtros selecionados."),
                    tone = AccentTone.NEUTRAL
                )
            )
        } else {
            p.addBlock(
                PdfBlock.HorizontalBarChart(
                    title = "Distribuição de Receitas ($regimeLabel)",
                    bars = incomes.take(8).map {
                        HorizontalBarRow(
                            label = it.categoryName,
                            valueLabel = CurrencyFormatter.formatCents(it.amountCents),
                            sharePercent = it.sharePercent,
                            countLabel = "${it.transactionCount}x",
                            colorHex = it.colorHex
                        )
                    },
                    tone = AccentTone.POSITIVE
                )
            )
            val cols = listOf(
                TableColumn("Categoria de Receita", 0.46f),
                TableColumn("Valor ($regimeLabel)", 0.24f, alignRight = true),
                TableColumn("Participação", 0.16f, alignRight = true),
                TableColumn("Lanç.", 0.14f, alignRight = true)
            )
            p.addTable(
                cols,
                incomes.map {
                    TableRowSpec(
                        listOf(
                            it.categoryName,
                            CurrencyFormatter.formatCents(it.amountCents),
                            ExportFormatting.formatPercentDisplay(it.sharePercent),
                            it.transactionCount.toString()
                        )
                    )
                }
            )
        }

        p.addBlock(PdfBlock.SpacerBlock(6f))

        if (expenses.isEmpty()) {
            p.addBlock(
                PdfBlock.CalloutBox(
                    title = "Despesas por Categoria ($regimeLabel)",
                    bodyLines = listOf("Nenhuma despesa encontrada para o período, regime e filtros selecionados."),
                    tone = AccentTone.NEUTRAL
                )
            )
        } else {
            p.addBlock(
                PdfBlock.HorizontalBarChart(
                    title = "Distribuição de Despesas ($regimeLabel)",
                    bars = expenses.take(8).map {
                        HorizontalBarRow(
                            label = it.categoryName,
                            valueLabel = CurrencyFormatter.formatCents(it.amountCents),
                            sharePercent = it.sharePercent,
                            countLabel = "${it.transactionCount}x",
                            colorHex = it.colorHex
                        )
                    },
                    tone = AccentTone.NEGATIVE
                )
            )
            val cols = listOf(
                TableColumn("Categoria de Despesa", 0.46f),
                TableColumn("Valor ($regimeLabel)", 0.24f, alignRight = true),
                TableColumn("Participação", 0.16f, alignRight = true),
                TableColumn("Lanç.", 0.14f, alignRight = true)
            )
            p.addTable(
                cols,
                expenses.map {
                    TableRowSpec(
                        listOf(
                            it.categoryName,
                            CurrencyFormatter.formatCents(it.amountCents),
                            ExportFormatting.formatPercentDisplay(it.sharePercent),
                            it.transactionCount.toString()
                        )
                    )
                }
            )
        }
    }

    private fun appendEvolutionSection(p: Paginator, ctx: ReportExportContext) {
        val evo = ctx.report.evolution
        val regime = ctx.report.filter.regime
        p.addSectionHeader(
            PdfBlock.SectionTitle(
                title = "3. Evolução Mensal e Anual (${evo.window.labelPt})",
                subtitle = "Comparativo de receitas, despesas, resultado líquido, MoM, médias e YoY (${regime.labelPt})",
                tone = AccentTone.CYAN
            )
        )
        p.addBlock(
            PdfBlock.KpiRow(
                listOf(
                    KpiMetric(
                        "MÉDIA RECEITAS",
                        CurrencyFormatter.formatCents(evo.averageMonthlyIncomeCents),
                        "Tendência: ${evo.incomeTrend.labelPt}",
                        AccentTone.POSITIVE
                    ),
                    KpiMetric(
                        "MÉDIA DESPESAS",
                        CurrencyFormatter.formatCents(evo.averageMonthlyExpenseCents),
                        "Tendência: ${evo.expenseTrend.labelPt}",
                        AccentTone.NEGATIVE
                    ),
                    KpiMetric(
                        "MÉDIA RESULTADO",
                        CurrencyFormatter.formatCents(evo.averageMonthlyNetCents, true),
                        "MoM: ${ExportFormatting.formatSignedPercentDisplay(evo.momNetDeltaPercent)}",
                        if (evo.averageMonthlyNetCents >= 0L) AccentTone.POSITIVE else AccentTone.NEGATIVE
                    ),
                    KpiMetric(
                        "VARIAÇÃO MoM",
                        "Rec ${ExportFormatting.formatSignedPercentDisplay(evo.momIncomeDeltaPercent)}",
                        "Desp ${ExportFormatting.formatSignedPercentDisplay(evo.momExpenseDeltaPercent)}",
                        AccentTone.CYAN
                    )
                )
            )
        )
        p.addBlock(
            PdfBlock.EvolutionChart(
                title = "Série Mensal — Receitas x Despesas x Líquido (${regime.labelPt})",
                subtitle = "Verde: Receitas | Vermelho: Despesas | Linha Ciano: Resultado Líquido",
                points = evo.points.map { pt ->
                    val inc = if (regime == ReportRegime.EFFECTIVE) pt.incomeCents else pt.plannedIncomeCents
                    val exp = if (regime == ReportRegime.EFFECTIVE) pt.expenseCents else pt.plannedExpenseCents
                    EvolutionBarSeriesPoint(pt.monthLabel, inc, exp, inc - exp)
                }
            )
        )

        val cols = listOf(
            TableColumn("Mês", 0.22f),
            TableColumn("Receitas (${regime.labelPt})", 0.26f, alignRight = true),
            TableColumn("Despesas (${regime.labelPt})", 0.26f, alignRight = true),
            TableColumn("Resultado Líquido", 0.26f, alignRight = true)
        )
        p.addTable(
            cols,
            evo.points.map { pt ->
                val inc = if (regime == ReportRegime.EFFECTIVE) pt.incomeCents else pt.plannedIncomeCents
                val exp = if (regime == ReportRegime.EFFECTIVE) pt.expenseCents else pt.plannedExpenseCents
                val net = inc - exp
                TableRowSpec(
                    cells = listOf(
                        pt.monthLabel,
                        CurrencyFormatter.formatCents(inc),
                        CurrencyFormatter.formatCents(exp),
                        CurrencyFormatter.formatCents(net, true)
                    ),
                    tone = if (net >= 0L) AccentTone.POSITIVE else AccentTone.NEGATIVE
                )
            }
        )

        if (evo.hasYoYData) {
            p.addBlock(
                PdfBlock.CalloutBox(
                    title = "Comparação Anual (YoY: ${evo.yoyCurrentYearLabel} vs ${evo.yoyPreviousYearLabel})",
                    bodyLines = listOf(
                        "Receitas: ${CurrencyFormatter.formatCents(evo.yoyCurrentIncomeCents)} vs ${CurrencyFormatter.formatCents(evo.yoyPreviousIncomeCents)} (${ExportFormatting.formatSignedPercentDisplay(evo.yoyIncomeDeltaPercent)}).",
                        "Despesas: ${CurrencyFormatter.formatCents(evo.yoyCurrentExpenseCents)} vs ${CurrencyFormatter.formatCents(evo.yoyPreviousExpenseCents)} (${ExportFormatting.formatSignedPercentDisplay(evo.yoyExpenseDeltaPercent)})."
                    ),
                    tone = AccentTone.CYAN
                )
            )
        } else {
            p.addBlock(
                PdfBlock.CalloutBox(
                    title = "Comparação Anual (YoY)",
                    bodyLines = listOf(evo.yoyNotice ?: "Histórico insuficiente no ano anterior para comparação anual."),
                    tone = AccentTone.AMBER
                )
            )
        }
    }

    private fun appendBalanceHistorySection(p: Paginator, ctx: ReportExportContext) {
        val bal = ctx.report.balanceEvolution
        p.addSectionHeader(
            PdfBlock.SectionTitle(
                title = "4. Evolução Histórica do Saldo",
                subtitle = "Escopo: ${bal.scopeLabel} • Movimentações efetivadas em ordem cronológica",
                tone = AccentTone.CYAN
            )
        )
        p.addBlock(
            PdfBlock.KpiRow(
                listOf(
                    KpiMetric("SALDO INICIAL", CurrencyFormatter.formatCents(bal.openingBalanceCents), "Abertura", AccentTone.NEUTRAL),
                    KpiMetric("ENTRADAS EFETIVAS", CurrencyFormatter.formatCents(bal.effectiveInflowsCents), "No período", AccentTone.POSITIVE),
                    KpiMetric("SAÍDAS EFETIVAS", CurrencyFormatter.formatCents(bal.effectiveOutflowsCents), "No período", AccentTone.NEGATIVE),
                    KpiMetric(
                        "SALDO FINAL",
                        CurrencyFormatter.formatCents(bal.closingBalanceCents),
                        "Var: ${CurrencyFormatter.formatCents(bal.balanceVariationCents, true)}",
                        AccentTone.CYAN
                    )
                )
            )
        )
        if (bal.points.isNotEmpty()) {
            p.addBlock(
                PdfBlock.LineChart(
                    title = "Trajetória Cronológica do Saldo",
                    subtitle = "${bal.points.size} ponto(s) cronológico(s) consolidados",
                    points = bal.points.map { LineSeriesPoint(it.label, it.balanceCents, it.balanceCents < 0L) },
                    accent = AccentTone.CYAN,
                    showZeroLine = true
                )
            )
            val cols = listOf(
                TableColumn("Data", 0.22f),
                TableColumn("Entradas", 0.26f, alignRight = true),
                TableColumn("Saídas", 0.26f, alignRight = true),
                TableColumn("Saldo Acumulado", 0.26f, alignRight = true)
            )
            p.addTable(
                cols,
                bal.points.map { pt ->
                    TableRowSpec(
                        listOf(
                            ExportFormatting.formatDatePtBr(pt.dateMillis),
                            CurrencyFormatter.formatCents(pt.inflowsCents),
                            CurrencyFormatter.formatCents(pt.outflowsCents),
                            CurrencyFormatter.formatCents(pt.balanceCents)
                        )
                    )
                }
            )
        } else {
            p.addBlock(
                PdfBlock.CalloutBox(
                    title = "Sem movimentações efetivas no período",
                    bodyLines = listOf("Saldo mantido em ${CurrencyFormatter.formatCents(bal.closingBalanceCents)}."),
                    tone = AccentTone.NEUTRAL
                )
            )
        }
    }

    private fun appendProjectedCashFlowSection(p: Paginator, ctx: ReportExportContext) {
        val proj = ctx.report.projectedCashFlow
        p.addSectionHeader(
            PdfBlock.SectionTitle(
                title = "5. Fluxo de Caixa Projetado (${proj.horizon.labelPt})",
                subtitle = "Baseado em saldo efetivo atual + recebimentos e compromissos previstos • ${proj.scopeLabel}",
                tone = if (proj.hasNegativeProjectionAlert) AccentTone.NEGATIVE else AccentTone.CYAN
            )
        )
        p.addBlock(
            PdfBlock.KpiRow(
                listOf(
                    KpiMetric("SALDO ATUAL", CurrencyFormatter.formatCents(proj.currentEffectiveBalanceCents), "Efetivo", AccentTone.CYAN),
                    KpiMetric("ENTRADAS PREV.", CurrencyFormatter.formatCents(proj.totalPlannedInflowsCents), proj.horizon.labelPt, AccentTone.POSITIVE),
                    KpiMetric("SAÍDAS PREV.", CurrencyFormatter.formatCents(proj.totalPlannedOutflowsCents), proj.horizon.labelPt, AccentTone.NEGATIVE),
                    KpiMetric(
                        "SALDO PROJETADO",
                        CurrencyFormatter.formatCents(proj.finalProjectedBalanceCents),
                        "Mín: ${CurrencyFormatter.formatCents(proj.lowestProjectedBalanceCents)}",
                        if (proj.finalProjectedBalanceCents < 0L) AccentTone.NEGATIVE else AccentTone.POSITIVE
                    )
                )
            )
        )
        if (proj.hasNegativeProjectionAlert) {
            p.addBlock(
                PdfBlock.CalloutBox(
                    title = "ALERTA DE INSUFICIÊNCIA DE CAIXA PROJETADA",
                    bodyLines = listOf(
                        "Saldo projetado atinge valor negativo em ${proj.firstNegativePeriodLabel ?: "horizonte futuro"}.",
                        "Menor saldo previsto no período: ${CurrencyFormatter.formatCents(proj.lowestProjectedBalanceCents)}."
                    ),
                    tone = AccentTone.NEGATIVE
                )
            )
        }
        if (proj.buckets.isNotEmpty()) {
            p.addBlock(
                PdfBlock.LineChart(
                    title = "Curva de Saldo Projetado (${proj.horizon.labelPt})",
                    subtitle = "Linha tracejada indica zero; pontos vermelhos indicam saldo projetado negativo",
                    points = proj.buckets.map { LineSeriesPoint(it.label, it.projectedClosingBalanceCents, it.isNegativeAlert) },
                    accent = if (proj.hasNegativeProjectionAlert) AccentTone.NEGATIVE else AccentTone.POSITIVE,
                    showZeroLine = true
                )
            )
            val cols = listOf(
                TableColumn("Janela", 0.24f),
                TableColumn("Entradas Prev.", 0.22f, alignRight = true),
                TableColumn("Saídas Prev.", 0.22f, alignRight = true),
                TableColumn("Saldo Projetado", 0.22f, alignRight = true),
                TableColumn("Comp.", 0.10f, alignRight = true)
            )
            p.addTable(
                cols,
                proj.buckets.map { b ->
                    TableRowSpec(
                        cells = listOf(
                            b.label,
                            CurrencyFormatter.formatCents(b.plannedInflowsCents),
                            CurrencyFormatter.formatCents(b.plannedOutflowsCents),
                            CurrencyFormatter.formatCents(b.projectedClosingBalanceCents),
                            b.pendingCommitmentsCount.toString()
                        ),
                        tone = if (b.isNegativeAlert) AccentTone.NEGATIVE else null
                    )
                }
            )
        }
    }

    private fun appendRecurringSection(p: Paginator, ctx: ReportExportContext) {
        val rec = ctx.report.recurringExpenses
        val regime = ctx.report.filter.regime
        p.addSectionHeader(
            PdfBlock.SectionTitle(
                title = "6. Despesas Recorrentes e Fixas/Variáveis (${regime.labelPt})",
                subtitle = "Baseado exclusivamente em lançamentos cadastrados com recorrência ativa",
                tone = AccentTone.AMBER
            )
        )
        p.addBlock(
            PdfBlock.KpiRow(
                listOf(
                    KpiMetric("RECORRENTES", CurrencyFormatter.formatCents(rec.recurringTotalCents), "${rec.recurringCount} lançamento(s)", AccentTone.AMBER),
                    KpiMetric("VARIÁVEIS", CurrencyFormatter.formatCents(rec.variableTotalCents), "${rec.variableCount} lançamento(s)", AccentTone.NEUTRAL),
                    KpiMetric("MENSAL COMPROM.", CurrencyFormatter.formatCents(rec.monthlyCommittedEstimateCents), "Estimativa mensal", AccentTone.NEGATIVE),
                    KpiMetric("PESO NA RENDA", ExportFormatting.formatPercentDisplay(rec.fixedShareOfIncomePercent), "Sobre despesas: ${ExportFormatting.formatPercentDisplay(rec.fixedShareOfExpensesPercent)}", AccentTone.CYAN)
                )
            )
        )
        if (rec.recurringTransactions.isEmpty()) {
            p.addBlock(
                PdfBlock.CalloutBox(
                    title = "Nenhuma despesa recorrente no período",
                    bodyLines = listOf("Não foram encontrados lançamentos com recorrência semanal, mensal ou anual nos filtros atuais."),
                    tone = AccentTone.NEUTRAL
                )
            )
        } else {
            val cols = listOf(
                TableColumn("Descrição", 0.34f),
                TableColumn("Frequência", 0.18f),
                TableColumn("Conta", 0.18f),
                TableColumn("Data", 0.14f),
                TableColumn("Valor", 0.16f, alignRight = true)
            )
            p.addTable(
                cols,
                rec.recurringTransactions.map { tx ->
                    val amt = if (regime == ReportRegime.EFFECTIVE) tx.effectiveAmountCents else tx.plannedAmountCents
                    TableRowSpec(
                        listOf(
                            tx.title,
                            ExportFormatting.recurrenceLabelPt(tx.recurrence),
                            ctx.accountMap[tx.accountId]?.name ?: tx.accountId,
                            ExportFormatting.formatDatePtBr(tx.settlementDateMillis ?: tx.dueDateMillis ?: tx.competencyDateMillis),
                            CurrencyFormatter.formatCents(amt)
                        )
                    )
                }
            )
        }
    }

    private fun appendTopExpensesSection(p: Paginator, ctx: ReportExportContext) {
        val top = ctx.report.topExpenses
        p.addSectionHeader(
            PdfBlock.SectionTitle(
                title = "7. Maiores Despesas e Gastos Atípicos (${top.limit.labelPt})",
                subtitle = "${top.items.size} item(ns) • ${top.atypicalCount} destaque(s) atípico(s) sob critério estatístico transparente",
                tone = AccentTone.NEGATIVE
            )
        )
        if (top.items.isEmpty()) {
            p.addBlock(
                PdfBlock.CalloutBox(
                    title = "Sem despesas no período",
                    bodyLines = listOf("Nenhuma despesa encontrada para compor o ranking com os filtros atuais."),
                    tone = AccentTone.NEUTRAL
                )
            )
        } else {
            val cols = listOf(
                TableColumn("#", 0.06f),
                TableColumn("Descrição", 0.28f),
                TableColumn("Categoria / Conta", 0.24f),
                TableColumn("Data", 0.13f),
                TableColumn("Valor", 0.17f, alignRight = true),
                TableColumn("Atípico", 0.12f, alignRight = true)
            )
            p.addTable(
                cols,
                top.items.mapIndexed { idx, item ->
                    TableRowSpec(
                        cells = listOf(
                            "${idx + 1}",
                            item.transaction.title,
                            "${item.categoryName} • ${item.accountName}",
                            ExportFormatting.formatDatePtBr(item.effectiveDateMillis),
                            CurrencyFormatter.formatCents(item.displayAmountCents),
                            if (item.isAtypical) "Sim" else "Não"
                        ),
                        tone = if (item.isAtypical) AccentTone.AMBER else null
                    )
                }
            )
            p.addBlock(
                PdfBlock.CalloutBox(
                    title = "Critério de Destaque Atípico",
                    bodyLines = wrapText(top.atypicalCriteriaSummary, 92),
                    tone = AccentTone.AMBER
                )
            )
        }
    }

    private fun appendIndicatorsSection(p: Paginator, ctx: ReportExportContext) {
        val ind = ctx.report.historicalIndicators
        p.addSectionHeader(
            PdfBlock.SectionTitle(
                title = "8. Indicadores Financeiros Históricos",
                subtitle = "Evolução mensal de poupança, comprometimento da renda e peso recorrente",
                tone = AccentTone.CYAN
            )
        )
        p.addBlock(
            PdfBlock.KpiRow(
                listOf(
                    KpiMetric("POUPANÇA", ind.savingsTrend.labelPt, "Tendência no período", AccentTone.POSITIVE),
                    KpiMetric("COMPROMETIMENTO", ind.commitmentTrend.labelPt, "Tendência no período", AccentTone.AMBER),
                    KpiMetric("RESULTADO LÍQ.", ind.netTrend.labelPt, "Tendência no período", AccentTone.CYAN),
                    KpiMetric("RECORRENTES", ind.recurringTrend.labelPt, "Tendência na renda", AccentTone.NEUTRAL)
                )
            )
        )
        val cols = listOf(
            TableColumn("Mês", 0.16f),
            TableColumn("Receitas", 0.18f, alignRight = true),
            TableColumn("Despesas", 0.18f, alignRight = true),
            TableColumn("Poupança %", 0.16f, alignRight = true),
            TableColumn("Comprom. %", 0.16f, alignRight = true),
            TableColumn("Recorr. %", 0.16f, alignRight = true)
        )
        p.addTable(
            cols,
            ind.points.map { pt ->
                TableRowSpec(
                    listOf(
                        pt.monthLabel,
                        CurrencyFormatter.formatCents(pt.incomeCents),
                        CurrencyFormatter.formatCents(pt.expenseCents),
                        ExportFormatting.formatPercentDisplay(pt.savingsRatePercent),
                        ExportFormatting.formatPercentDisplay(pt.commitmentRatioPercent),
                        ExportFormatting.formatPercentDisplay(pt.recurringShareOfIncomePercent)
                    )
                )
            }
        )
    }

    private data class TableRowSpec(
        val cells: List<String>,
        val tone: AccentTone? = null,
        val bold: Boolean = false
    )

    private fun wrapText(text: String, maxCharsPerLine: Int): List<String> {
        if (text.length <= maxCharsPerLine) return listOf(text)
        val words = text.split(" ")
        val lines = mutableListOf<String>()
        var current = StringBuilder()
        for (w in words) {
            if (current.isNotEmpty() && current.length + 1 + w.length > maxCharsPerLine) {
                lines.add(current.toString())
                current = StringBuilder(w)
            } else {
                if (current.isNotEmpty()) current.append(' ')
                current.append(w)
            }
        }
        if (current.isNotEmpty()) lines.add(current.toString())
        return lines
    }

    private class Paginator {
        private val rawPages = mutableListOf<MutableList<PositionedBlock>>()
        private var currentPageBlocks = mutableListOf<PositionedBlock>()
        private var cursorY = HEADER_HEIGHT + 14f

        init {
            rawPages.add(currentPageBlocks)
        }

        private fun startNewPage() {
            currentPageBlocks = mutableListOf()
            rawPages.add(currentPageBlocks)
            cursorY = CONTINUATION_HEADER_HEIGHT + 14f
        }

        private fun ensureSpace(neededHeight: Float) {
            if (cursorY + neededHeight > CONTENT_BOTTOM_Y && currentPageBlocks.isNotEmpty()) {
                startNewPage()
            }
        }

        fun addSectionHeader(header: PdfBlock.SectionTitle) {
            // Keep section header together with at least 60pt of following content (prevents orphan titles)
            ensureSpace(header.heightPt + 64f)
            currentPageBlocks.add(PositionedBlock(cursorY, header))
            cursorY += header.heightPt + 6f
        }

        fun addBlock(block: PdfBlock) {
            ensureSpace(block.heightPt)
            currentPageBlocks.add(PositionedBlock(cursorY, block))
            cursorY += block.heightPt + 6f
        }

        fun addTable(columns: List<TableColumn>, rows: List<TableRowSpec>) {
            val headerBlock = PdfBlock.TableHeader(columns)
            // Keep table header with at least 1 row
            ensureSpace(headerBlock.heightPt + 24f)
            currentPageBlocks.add(PositionedBlock(cursorY, headerBlock))
            cursorY += headerBlock.heightPt

            rows.forEachIndexed { idx, rowSpec ->
                val rowBlock = PdfBlock.TableRow(
                    columns = columns,
                    cells = rowSpec.cells,
                    striped = idx % 2 == 1,
                    highlightTone = rowSpec.tone,
                    bold = rowSpec.bold
                )
                if (cursorY + rowBlock.heightPt > CONTENT_BOTTOM_Y) {
                    startNewPage()
                    // Repeat column header cleanly on the new page!
                    currentPageBlocks.add(PositionedBlock(cursorY, headerBlock))
                    cursorY += headerBlock.heightPt
                }
                currentPageBlocks.add(PositionedBlock(cursorY, rowBlock))
                cursorY += rowBlock.heightPt
            }
            cursorY += 8f
        }

        fun finish(): List<PdfPagePlan> {
            val total = rawPages.size
            return rawPages.mapIndexed { idx, blocks ->
                PdfPagePlan(
                    pageNumber = idx + 1,
                    totalPages = total,
                    isFirstPage = idx == 0,
                    blocks = blocks
                )
            }
        }
    }
}
