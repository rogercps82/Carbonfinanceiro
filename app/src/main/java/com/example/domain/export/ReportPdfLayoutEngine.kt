package com.example.domain.export

import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.ReportRegime
import com.example.domain.rules.FinancialRulesEngine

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

        // DIV-08: omit period-DRE executive KPIs when exporting exclusively Annual Consolidated and/or Year Comparison
        val annualOrComparisonSections = setOf(
            PdfReportSection.ANNUAL_CONSOLIDATED,
            PdfReportSection.YEAR_COMPARISON
        )
        val isAnnualOrComparisonOnly = normalizedSections.all { it in annualOrComparisonSections }
        val isVehicleReimbOnly = normalizedSections == listOf(PdfReportSection.REIMBURSEMENTS_VEHICLES)
        val periodScopeShort = context.formattedPeriodLabel().substringBefore(" (")

        if (!isAnnualOrComparisonOnly && !isVehicleReimbOnly) {
            // High-level executive KPIs at top of page 1 with explicit temporal scope
            paginator.addBlock(
                PdfBlock.KpiRow(
                    listOf(
                        KpiMetric(
                            label = "RECEITAS (${filter.regime.labelPt.uppercase()})",
                            value = CurrencyFormatter.formatCents(
                                if (filter.regime == ReportRegime.EFFECTIVE) report.dre.effectiveIncomeCents else report.dre.plannedIncomeCents
                            ),
                            detail = "Período: $periodScopeShort",
                            tone = AccentTone.POSITIVE
                        ),
                        KpiMetric(
                            label = "DESPESAS (${filter.regime.labelPt.uppercase()})",
                            value = CurrencyFormatter.formatCents(
                                if (filter.regime == ReportRegime.EFFECTIVE) report.dre.effectiveExpenseCents else report.dre.plannedExpenseCents
                            ),
                            detail = "Período: $periodScopeShort",
                            tone = AccentTone.NEGATIVE
                        ),
                        KpiMetric(
                            label = "RESULTADO LÍQUIDO",
                            value = CurrencyFormatter.formatCents(
                                if (filter.regime == ReportRegime.EFFECTIVE) report.dre.effectiveNetCents else report.dre.plannedNetCents,
                                showPositiveSign = true
                            ),
                            detail = "${filter.regime.labelPt} • $periodScopeShort",
                            tone = if ((if (filter.regime == ReportRegime.EFFECTIVE) report.dre.effectiveNetCents else report.dre.plannedNetCents) >= 0L) {
                                AccentTone.POSITIVE
                            } else {
                                AccentTone.NEGATIVE
                            }
                        ),
                        KpiMetric(
                            label = "SALDO FINAL DO PERÍODO",
                            value = CurrencyFormatter.formatCents(report.balanceEvolution.closingBalanceCents),
                            detail = "$periodScopeShort • ${report.balanceEvolution.scopeLabel.take(14)}",
                            tone = AccentTone.CYAN
                        )
                    )
                )
            )
            paginator.addBlock(PdfBlock.SpacerBlock(10f))
        }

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
                PdfReportSection.ANNUAL_CONSOLIDATED -> appendAnnualConsolidatedSection(paginator, context)
                PdfReportSection.YEAR_COMPARISON -> appendYearComparisonSection(paginator, context)
                PdfReportSection.REIMBURSEMENTS_VEHICLES -> appendVehicleReconciliationSection(paginator, context)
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

        val resolvedPeriodLabel = if (isAnnualOrComparisonOnly) {
            val annual = report.annualConsolidated
            val cmp = report.yearComparison
            val cmpScope = if (cmp.isYtdMode && cmp.ytdCutoffMonth != null) {
                "YTD Jan–${FinancialRulesEngine.monthShortNamePt(cmp.ytdCutoffMonth)}"
            } else {
                "Jan–Dez"
            }
            when {
                normalizedSections == listOf(PdfReportSection.ANNUAL_CONSOLIDATED) ->
                    "Ano ${annual.year} (Jan–Dez)"
                normalizedSections == listOf(PdfReportSection.YEAR_COMPARISON) ->
                    "Comparativo ${cmp.yearA} × ${cmp.yearB} ($cmpScope)"
                else ->
                    "Ano ${annual.year} (Jan–Dez) • Comparativo ${cmp.yearA} × ${cmp.yearB} ($cmpScope)"
            }
        } else {
            context.formattedPeriodLabel()
        }

        return PdfDocumentPlan(
            reportTitle = reportTitle,
            periodLabel = resolvedPeriodLabel,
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
            val yoyLines = buildList {
                add("Receitas: ${CurrencyFormatter.formatCents(evo.yoyCurrentIncomeCents)} vs ${CurrencyFormatter.formatCents(evo.yoyPreviousIncomeCents)} (${ExportFormatting.formatSignedPercentDisplay(evo.yoyIncomeDeltaPercent)}).")
                add("Despesas: ${CurrencyFormatter.formatCents(evo.yoyCurrentExpenseCents)} vs ${CurrencyFormatter.formatCents(evo.yoyPreviousExpenseCents)} (${ExportFormatting.formatSignedPercentDisplay(evo.yoyExpenseDeltaPercent)}).")
                if (evo.yoyIsYtd) {
                    add("Critério equivalente ${evo.yoyPeriodScopeLabel} (mesmo intervalo nos dois anos) • Regime ${regime.labelPt}.")
                }
            }
            p.addBlock(
                PdfBlock.CalloutBox(
                    title = "Comparação Anual (YoY: ${evo.yoyCurrentYearLabel} vs ${evo.yoyPreviousYearLabel})",
                    bodyLines = yoyLines,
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
        val fixedPctLabel = if (rec.hasExpenseBase) ExportFormatting.formatPercentDisplay(rec.fixedShareOfExpensesPercent) else "Sem base"
        val variablePctLabel = if (rec.hasExpenseBase) ExportFormatting.formatPercentDisplay(rec.variableShareOfExpensesPercent) else "Sem base"
        p.addBlock(
            PdfBlock.KpiRow(
                listOf(
                    KpiMetric("RECORRENTES", CurrencyFormatter.formatCents(rec.recurringTotalCents), "${rec.recurringCount} lanç. ($fixedPctLabel)", AccentTone.AMBER),
                    KpiMetric("VARIÁVEIS", CurrencyFormatter.formatCents(rec.variableTotalCents), "${rec.variableCount} lanç. ($variablePctLabel)", AccentTone.NEUTRAL),
                    KpiMetric("MENSAL COMPROM.", CurrencyFormatter.formatCents(rec.monthlyCommittedEstimateCents), "Estimativa mensal", AccentTone.NEGATIVE),
                    KpiMetric("PESO NA RENDA", ExportFormatting.formatPercentDisplay(rec.fixedShareOfIncomePercent), "Sobre despesas: $fixedPctLabel", AccentTone.CYAN)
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

    private fun appendAnnualConsolidatedSection(p: Paginator, ctx: ReportExportContext) {
        val annual = ctx.report.annualConsolidated
        val regime = ctx.report.filter.regime
        val activeTotalNet = annual.totalNetFor(regime)
        val activeAvgNet = annual.averageMonthlyNetFor(regime)
        val activeBest = annual.bestMonthFor(regime)
        val activeWorst = annual.worstMonthFor(regime)
        val activeMonthsCount = annual.activeMonthsCountFor(regime)
        val activeCriterion = annual.averageCriterionLabelFor(regime)

        p.addSectionHeader(
            PdfBlock.SectionTitle(
                title = "9. Relatório Anual Consolidado (${annual.year} • Jan–Dez • ${regime.labelPt})",
                subtitle = if (annual.isPartialCurrentYear) {
                    "ANO EM ANDAMENTO • Regime ${regime.labelPt} • Todos os 12 meses de janeiro a dezembro"
                } else {
                    "Grade anual completa de janeiro a dezembro • Regime ${regime.labelPt}"
                },
                tone = AccentTone.CYAN
            )
        )
        p.addBlock(
            PdfBlock.KpiRow(
                listOf(
                    KpiMetric(
                        "RESULTADO ANUAL",
                        CurrencyFormatter.formatCents(activeTotalNet, true),
                        "${regime.labelPt} ${annual.year}",
                        if (activeTotalNet >= 0L) AccentTone.POSITIVE else AccentTone.NEGATIVE
                    ),
                    KpiMetric(
                        if (regime == ReportRegime.EFFECTIVE) "MÉDIA MENSAL REAL" else "MÉDIA MENSAL PREVISTA",
                        CurrencyFormatter.formatCents(activeAvgNet, true),
                        "$activeMonthsCount mês(es) ativo(s)",
                        AccentTone.CYAN
                    ),
                    KpiMetric(
                        "MELHOR MÊS",
                        activeBest?.monthLabel ?: "—",
                        activeBest?.let { CurrencyFormatter.formatCents(it.netFor(regime), true) } ?: "Sem dados",
                        AccentTone.POSITIVE
                    ),
                    KpiMetric(
                        "PIOR MÊS",
                        activeWorst?.monthLabel ?: "—",
                        activeWorst?.let { CurrencyFormatter.formatCents(it.netFor(regime), true) } ?: "Sem dados",
                        AccentTone.AMBER
                    )
                )
            )
        )
        val cols = if (regime == ReportRegime.EFFECTIVE) {
            listOf(
                TableColumn("Mês", 0.14f),
                TableColumn("Rec. Efet.", 0.19f, alignRight = true),
                TableColumn("Desp. Efet.", 0.19f, alignRight = true),
                TableColumn("Res. Efet.", 0.19f, alignRight = true),
                TableColumn("Res. Prev.", 0.17f, alignRight = true),
                TableColumn("Status", 0.12f, alignRight = true)
            )
        } else {
            listOf(
                TableColumn("Mês", 0.14f),
                TableColumn("Rec. Prev.", 0.19f, alignRight = true),
                TableColumn("Desp. Prev.", 0.19f, alignRight = true),
                TableColumn("Res. Prev.", 0.19f, alignRight = true),
                TableColumn("Res. Efet.", 0.17f, alignRight = true),
                TableColumn("Status", 0.12f, alignRight = true)
            )
        }
        val rows = annual.months.map { m ->
            val primaryInc = m.incomeFor(regime)
            val primaryExp = m.expenseFor(regime)
            val primaryNet = m.netFor(regime)
            val secondaryNet = if (regime == ReportRegime.EFFECTIVE) m.plannedNetCents else m.effectiveNetCents
            val rowActive = m.hasActivityFor(regime)
            TableRowSpec(
                cells = listOf(
                    m.monthLabel,
                    CurrencyFormatter.formatCents(primaryInc),
                    CurrencyFormatter.formatCents(primaryExp),
                    CurrencyFormatter.formatCents(primaryNet, true),
                    CurrencyFormatter.formatCents(secondaryNet, true),
                    ExportFormatting.periodStatusLabelPt(m.periodStatus)
                ),
                tone = if (rowActive) {
                    if (primaryNet >= 0L) AccentTone.POSITIVE else AccentTone.NEGATIVE
                } else null
            )
        } + TableRowSpec(
            cells = listOf(
                "TOTAL",
                CurrencyFormatter.formatCents(annual.totalIncomeFor(regime)),
                CurrencyFormatter.formatCents(annual.totalExpenseFor(regime)),
                CurrencyFormatter.formatCents(activeTotalNet, true),
                CurrencyFormatter.formatCents(
                    if (regime == ReportRegime.EFFECTIVE) annual.totalPlannedNetCents else annual.totalEffectiveNetCents,
                    true
                ),
                "$activeMonthsCount/12"
            ),
            tone = AccentTone.CYAN,
            bold = true
        )
        p.addTable(cols, rows)
        p.addBlock(
            PdfBlock.CalloutBox(
                title = "Critério da Média Anual (${regime.labelPt})",
                bodyLines = wrapText(activeCriterion, 92),
                tone = AccentTone.CYAN
            )
        )
    }

    private fun appendYearComparisonSection(p: Paginator, ctx: ReportExportContext) {
        val cmp = ctx.report.yearComparison
        val regime = cmp.regime
        val regimeAdjFem = if (regime == ReportRegime.EFFECTIVE) "Efetiva" else "Prevista"
        val regimeAdjMasc = if (regime == ReportRegime.EFFECTIVE) "Efetivo" else "Previsto"
        val ytdEndShort = cmp.ytdCutoffMonth?.let { FinancialRulesEngine.monthShortNamePt(it) }
        val periodScopeTag = if (cmp.isYtdMode && ytdEndShort != null) "(YTD Jan–$ytdEndShort)" else "(Anual)"

        val sectionTitle = if (cmp.isYtdMode && ytdEndShort != null) {
            "10. Comparativo ${cmp.yearA} × ${cmp.yearB} (YTD Jan–$ytdEndShort) • ${regime.labelPt}"
        } else {
            "10. Comparativo ${cmp.yearA} × ${cmp.yearB} (Anual) • ${regime.labelPt}"
        }
        val sectionSubtitle = if (cmp.isYtdMode && ytdEndShort != null) {
            "Modo YTD equivalente (Jan–$ytdEndShort) • Regime ${regime.labelPt} • Inclui mesmo mês (${cmp.sameMonthShortName})"
        } else {
            "Comparativo anual (${regime.labelPt}) e mesmo mês (${cmp.sameMonthShortName}/${cmp.yearA} vs ${cmp.sameMonthShortName}/${cmp.yearB})"
        }

        p.addSectionHeader(
            PdfBlock.SectionTitle(
                title = sectionTitle,
                subtitle = sectionSubtitle,
                tone = AccentTone.CYAN
            )
        )
        if (cmp.isSameYearInvalid) {
            p.addBlock(
                PdfBlock.CalloutBox(
                    title = "Seleção de Anos Inválida",
                    bodyLines = wrapText(cmp.criterionLabel, 92),
                    tone = AccentTone.AMBER
                )
            )
            return
        }
        val cols = listOf(
            TableColumn("Indicador", 0.34f),
            TableColumn("${cmp.yearA}", 0.18f, alignRight = true),
            TableColumn("${cmp.yearB}", 0.18f, alignRight = true),
            TableColumn("Dif. (R$)", 0.16f, alignRight = true),
            TableColumn("Var. (%)", 0.14f, alignRight = true)
        )
        val rows = listOf(
            TableRowSpec(
                cells = listOf(
                    "Receita $regimeAdjFem $periodScopeTag",
                    CurrencyFormatter.formatCents(cmp.activeYearAIncomeCents),
                    CurrencyFormatter.formatCents(cmp.activeYearBIncomeCents),
                    CurrencyFormatter.formatCents(cmp.activeIncomeDiffCents, true),
                    cmp.activeIncomeDiffPercent?.let { ExportFormatting.formatSignedPercentDisplay(it) } ?: "Sem base"
                ),
                tone = AccentTone.POSITIVE
            ),
            TableRowSpec(
                cells = listOf(
                    "Despesa $regimeAdjFem $periodScopeTag",
                    CurrencyFormatter.formatCents(cmp.activeYearAExpenseCents),
                    CurrencyFormatter.formatCents(cmp.activeYearBExpenseCents),
                    CurrencyFormatter.formatCents(cmp.activeExpenseDiffCents, true),
                    cmp.activeExpenseDiffPercent?.let { ExportFormatting.formatSignedPercentDisplay(it) } ?: "Sem base"
                ),
                tone = AccentTone.NEGATIVE
            ),
            TableRowSpec(
                cells = listOf(
                    "Resultado $regimeAdjMasc $periodScopeTag",
                    CurrencyFormatter.formatCents(cmp.activeYearANetCents, true),
                    CurrencyFormatter.formatCents(cmp.activeYearBNetCents, true),
                    CurrencyFormatter.formatCents(cmp.activeNetDiffCents, true),
                    cmp.activeNetDiffPercent?.let { ExportFormatting.formatSignedPercentDisplay(it) } ?: "Sem base"
                ),
                tone = AccentTone.CYAN,
                bold = true
            ),
            TableRowSpec(
                cells = listOf(
                    "Mesmo Mês (${cmp.sameMonthShortName}) — Rec. $regimeAdjFem",
                    CurrencyFormatter.formatCents(cmp.activeSameMonthYearAIncomeCents),
                    CurrencyFormatter.formatCents(cmp.activeSameMonthYearBIncomeCents),
                    CurrencyFormatter.formatCents(cmp.activeSameMonthIncomeDiffCents, true),
                    cmp.activeSameMonthIncomeDiffPercent?.let { ExportFormatting.formatSignedPercentDisplay(it) } ?: "Sem base"
                )
            ),
            TableRowSpec(
                cells = listOf(
                    "Mesmo Mês (${cmp.sameMonthShortName}) — Desp. $regimeAdjFem",
                    CurrencyFormatter.formatCents(cmp.activeSameMonthYearAExpenseCents),
                    CurrencyFormatter.formatCents(cmp.activeSameMonthYearBExpenseCents),
                    CurrencyFormatter.formatCents(cmp.activeSameMonthExpenseDiffCents, true),
                    cmp.activeSameMonthExpenseDiffPercent?.let { ExportFormatting.formatSignedPercentDisplay(it) } ?: "Sem base"
                )
            ),
            TableRowSpec(
                cells = listOf(
                    "Mesmo Mês (${cmp.sameMonthShortName}) — Líq. $regimeAdjMasc",
                    CurrencyFormatter.formatCents(cmp.activeSameMonthYearANetCents, true),
                    CurrencyFormatter.formatCents(cmp.activeSameMonthYearBNetCents, true),
                    CurrencyFormatter.formatCents(cmp.activeSameMonthNetDiffCents, true),
                    cmp.activeSameMonthNetDiffPercent?.let { ExportFormatting.formatSignedPercentDisplay(it) } ?: "Sem base"
                ),
                bold = true
            )
        )
        p.addTable(cols, rows)
        p.addBlock(
            PdfBlock.CalloutBox(
                title = "Critério da Comparação Anual (${regime.labelPt})",
                bodyLines = wrapText(cmp.criterionLabel, 92),
                tone = if (cmp.isPartialComparison) AccentTone.AMBER else AccentTone.CYAN
            )
        )
    }

    private fun appendVehicleReconciliationSection(p: Paginator, ctx: ReportExportContext) {
        val rec = ctx.report.vehicleReconciliation
        val vb = rec.vehicleBreakdown
        val periodLabel = ctx.formattedPeriodLabel()
        val totalDueCents = rec.items.sumOf { it.amountDueCents }

        p.addSectionHeader(
            PdfBlock.SectionTitle(
                title = "11. Veículos (WORK/PERSONAL) & Reembolsos",
                subtitle = "Período: $periodLabel • ${rec.groupingCriterionLabel}",
                tone = AccentTone.AMBER
            )
        )

        p.addBlock(
            PdfBlock.KpiRow(
                listOf(
                    KpiMetric(
                        label = "PENDENTE LÍQUIDO",
                        value = CurrencyFormatter.formatCents(rec.netPendingCents),
                        detail = "Não solic. + Solic. + Parcial",
                        tone = if (rec.netPendingCents > 0L) AccentTone.AMBER else AccentTone.POSITIVE
                    ),
                    KpiMetric(
                        label = "EFETIV. RECEBIDO",
                        value = CurrencyFormatter.formatCents(rec.effectivelyReceivedCents),
                        detail = "Separado do pendente",
                        tone = AccentTone.POSITIVE
                    ),
                    KpiMetric(
                        label = "CUSTOS WORK",
                        value = CurrencyFormatter.formatCents(vb.workCents),
                        detail = "${vb.workCount} evento(s) • Pessoal: ${CurrencyFormatter.formatCents(vb.personalCents)}",
                        tone = AccentTone.CYAN
                    ),
                    KpiMetric(
                        label = "CONTAS A RECEBER",
                        value = CurrencyFormatter.formatCents(rec.totalAccountsReceivableCents),
                        detail = "Em aberto (todos períodos)",
                        tone = AccentTone.NEUTRAL
                    )
                )
            )
        )
        p.addBlock(PdfBlock.SpacerBlock(6f))

        // Table 1: Reconciled Reimbursement Summary (exact accounting closure)
        val summaryCols = listOf(
            TableColumn("Indicador de Reembolso & Veículos ($periodLabel)", 0.56f),
            TableColumn("Valor", 0.20f, alignRight = true),
            TableColumn("Observação", 0.24f)
        )
        val summaryRows = listOf(
            TableRowSpec(
                cells = listOf(
                    "Pendente Não Solicitado (PENDING_DUE)",
                    CurrencyFormatter.formatCents(rec.pendingUnrequestedCents),
                    "Direito ainda não solicitado"
                ),
                tone = AccentTone.AMBER
            ),
            TableRowSpec(
                cells = listOf(
                    "Solicitado (REQUESTED)",
                    CurrencyFormatter.formatCents(rec.requestedCents),
                    "Aguardando liquidação"
                ),
                tone = AccentTone.CYAN
            ),
            TableRowSpec(
                cells = listOf(
                    "Parcial (PARTIALLY_RECEIVED) — Saldo Pendente",
                    CurrencyFormatter.formatCents(rec.partiallyReceivedPendingCents),
                    "Já pago: ${CurrencyFormatter.formatCents(rec.partiallyReceivedPaidCents)}"
                ),
                tone = AccentTone.AMBER
            ),
            TableRowSpec(
                cells = listOf(
                    "Saldo Pendente Líquido Total (Fechamento)",
                    CurrencyFormatter.formatCents(rec.netPendingCents),
                    "Não Solic. + Solic. + Parcial"
                ),
                tone = AccentTone.AMBER,
                bold = true
            ),
            TableRowSpec(
                cells = listOf(
                    "KM Pendente / Pedágio Pendente",
                    CurrencyFormatter.formatCents(rec.kmPendingCents + rec.tollPendingCents),
                    "KM ${CurrencyFormatter.formatCents(rec.kmPendingCents)} • Ped. ${CurrencyFormatter.formatCents(rec.tollPendingCents)}"
                )
            ),
            TableRowSpec(
                cells = listOf(
                    "Efetivamente Recebido no Período (Separado)",
                    CurrencyFormatter.formatCents(rec.effectivelyReceivedCents),
                    "Parcelas ativas 1:N (caixa)"
                ),
                tone = AccentTone.POSITIVE,
                bold = true
            ),
            TableRowSpec(
                cells = listOf(
                    "Total Devido de Reembolsos no Período",
                    CurrencyFormatter.formatCents(totalDueCents),
                    "${rec.items.size} registro(s)"
                )
            ),
            TableRowSpec(
                cells = listOf(
                    "Custos Operacionais (WORK / PERSONAL / Manutenção)",
                    CurrencyFormatter.formatCents(vb.workCents + vb.personalCents),
                    "Manut.: ${CurrencyFormatter.formatCents(vb.maintenanceCents)}"
                )
            )
        )
        p.addTable(summaryCols, summaryRows)

        // Table 2: Per-Vehicle Reconciliation
        if (rec.byVehicle.isNotEmpty()) {
            p.addBlock(PdfBlock.SpacerBlock(6f))
            val vehicleCols = listOf(
                TableColumn("Veículo", 0.28f),
                TableColumn("WORK", 0.14f, alignRight = true),
                TableColumn("Pessoal", 0.14f, alignRight = true),
                TableColumn("Devido", 0.14f, alignRight = true),
                TableColumn("Recebido", 0.15f, alignRight = true),
                TableColumn("Pendente", 0.15f, alignRight = true)
            )
            val vehicleRows = rec.byVehicle.map { v ->
                TableRowSpec(
                    cells = listOf(
                        v.vehicleLabel.take(26),
                        CurrencyFormatter.formatCents(v.workCents),
                        CurrencyFormatter.formatCents(v.personalCents),
                        CurrencyFormatter.formatCents(v.reimbursementDueCents),
                        CurrencyFormatter.formatCents(v.reimbursementReceivedCents),
                        CurrencyFormatter.formatCents(v.reimbursementPendingCents)
                    ),
                    tone = if (v.reimbursementPendingCents > 0L) AccentTone.AMBER else AccentTone.POSITIVE
                )
            } + TableRowSpec(
                cells = listOf(
                    "TOTAL (${rec.byVehicle.size})",
                    CurrencyFormatter.formatCents(rec.byVehicle.sumOf { it.workCents }),
                    CurrencyFormatter.formatCents(rec.byVehicle.sumOf { it.personalCents }),
                    CurrencyFormatter.formatCents(rec.byVehicle.sumOf { it.reimbursementDueCents }),
                    CurrencyFormatter.formatCents(rec.byVehicle.sumOf { it.reimbursementReceivedCents }),
                    CurrencyFormatter.formatCents(rec.byVehicle.sumOf { it.reimbursementPendingCents })
                ),
                tone = AccentTone.CYAN,
                bold = true
            )
            p.addTable(vehicleCols, vehicleRows)
        }

        // Table 3: Individual Reimbursements Detail
        if (rec.items.isNotEmpty()) {
            p.addBlock(PdfBlock.SpacerBlock(6f))
            val itemCols = listOf(
                TableColumn("Reembolso / Tipo", 0.28f),
                TableColumn("Comp.", 0.10f),
                TableColumn("Solicit.", 0.12f),
                TableColumn("Devido", 0.12f, alignRight = true),
                TableColumn("Receb.", 0.12f, alignRight = true),
                TableColumn("Pend.", 0.12f, alignRight = true),
                TableColumn("Status", 0.14f)
            )
            val itemRows = rec.items.map { item ->
                val reqLabel = when {
                    item.requestDateMillis != null -> ExportFormatting.formatDatePtBr(item.requestDateMillis)
                    item.status == ReimbursementStatus.PENDING_DUE -> "—"
                    else -> "Indisponível"
                }
                val installmentsTag = if (item.receiptInstallmentCount > 1) " (${item.receiptInstallmentCount}x)" else ""
                TableRowSpec(
                    cells = listOf(
                        "[${item.kind.labelPt}] ${item.description}".take(28),
                        ExportFormatting.formatDatePtBr(item.competencyDateMillis),
                        reqLabel,
                        CurrencyFormatter.formatCents(item.amountDueCents),
                        "${CurrencyFormatter.formatCents(item.amountReceivedCents)}$installmentsTag",
                        CurrencyFormatter.formatCents(item.amountPendingCents),
                        ExportFormatting.reimbursementStatusLabelPt(item.status).take(14)
                    ),
                    tone = when (item.status) {
                        ReimbursementStatus.RECEIVED -> AccentTone.POSITIVE
                        ReimbursementStatus.REQUESTED -> AccentTone.CYAN
                        else -> AccentTone.AMBER
                    }
                )
            }
            p.addTable(itemCols, itemRows)
        } else if (vb.workCount == 0 && vb.personalCount == 0) {
            p.addBlock(
                PdfBlock.CalloutBox(
                    title = "Sem Registros Veiculares no Período",
                    bodyLines = listOf("Nenhum custo veicular ou reembolso registrado para $periodLabel."),
                    tone = AccentTone.NEUTRAL
                )
            )
        }

        // Table 4: Weekly Reimbursement Cycles (strictly scoped to requested period)
        p.addBlock(PdfBlock.SpacerBlock(6f))
        if (rec.weeklyCycles.isNotEmpty()) {
            val cycleCols = listOf(
                TableColumn("Ciclo Semanal (Seg–Dom)", 0.28f),
                TableColumn("Prev. Sexta", 0.14f),
                TableColumn("Devido", 0.14f, alignRight = true),
                TableColumn("Recebido", 0.14f, alignRight = true),
                TableColumn("Pendente", 0.14f, alignRight = true),
                TableColumn("Status", 0.16f)
            )
            val cycleRows = rec.weeklyCycles.map { c ->
                TableRowSpec(
                    cells = listOf(
                        "Sem. ${c.weekLabel} (${c.itemCount})",
                        ExportFormatting.formatDatePtBr(c.expectedPaymentDateMillis),
                        CurrencyFormatter.formatCents(c.totalDueCents),
                        CurrencyFormatter.formatCents(c.totalReceivedCents),
                        CurrencyFormatter.formatCents(c.totalPendingCents),
                        ExportFormatting.reimbursementStatusLabelPt(c.status).take(14)
                    ),
                    tone = if (c.totalPendingCents > 0L) AccentTone.AMBER else AccentTone.POSITIVE
                )
            }
            p.addTable(cycleCols, cycleRows)
        } else {
            p.addBlock(
                PdfBlock.CalloutBox(
                    title = "Ciclos Semanais no Período",
                    bodyLines = listOf("Nenhum ciclo semanal de reembolso no período selecionado ($periodLabel)."),
                    tone = AccentTone.NEUTRAL
                )
            )
        }

        // Temporal criterion & date provenance callout (DIV-10)
        p.addBlock(PdfBlock.SpacerBlock(6f))
        p.addBlock(
            PdfBlock.CalloutBox(
                title = "Critério Temporal & Origem das Datas",
                bodyLines = wrapText(
                    "${rec.groupingCriterionLabel}. A data efetiva de caixa/liquidação (DRE) permanece independente e preservada. " +
                        "Origens: Competência = data do evento/viagem; Solicitação = timestamp imutável de auditoria (ou 'Indisponível' quando ausente); " +
                        "Recebimento = parcelas ativas 1:N vinculadas ao reimbursementId.",
                    92
                ),
                tone = AccentTone.CYAN
            )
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
