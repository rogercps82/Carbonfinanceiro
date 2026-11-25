package com.example

import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.FinancialPeriodEntity
import com.example.data.local.TransactionEntity
import com.example.domain.export.CsvExportDataset
import com.example.domain.export.JvmPdf14Backend
import com.example.domain.export.PdfReportSection
import com.example.domain.export.ReportCsvExporter
import com.example.domain.export.ReportExportContext
import com.example.domain.export.ReportPdfExporter
import com.example.domain.export.ReportPdfLayoutEngine
import com.example.domain.model.AccountType
import com.example.domain.model.AdvancedReportFilter
import com.example.domain.model.EvolutionWindowMonths
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.PeriodStatus
import com.example.domain.model.ReportRegime
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.rules.AdvancedReportsCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.charset.StandardCharsets
import java.util.Calendar

class Round2AReportParityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val checking = AccountEntity(
        id = "acc_chk",
        name = "Conta Principal",
        institution = "Banco Vex",
        type = AccountType.CHECKING,
        initialBalanceCents = 100_000L
    )

    private val categories = listOf(
        CategoryEntity(id = "cat_salary", name = "Salário", type = TransactionType.INCOME, iconKey = "payments", colorHex = 0xFF00E676),
        CategoryEntity(id = "cat_housing", name = "Moradia", type = TransactionType.EXPENSE, iconKey = "home", colorHex = 0xFFFF4557)
    )

    private fun dateMillis(year: Int, monthZeroBased: Int, day: Int): Long {
        return Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthZeroBased)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun settledTx(
        id: String,
        type: TransactionType,
        year: Int,
        monthZeroBased: Int,
        day: Int,
        amountCents: Long,
        plannedAmountCents: Long = amountCents
    ): TransactionEntity {
        val ts = dateMillis(year, monthZeroBased, day)
        return TransactionEntity(
            id = id,
            title = id,
            type = type,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = plannedAmountCents,
            effectiveAmountCents = amountCents,
            competencyDateMillis = ts,
            settlementDateMillis = ts,
            categoryId = if (type == TransactionType.INCOME) "cat_salary" else "cat_housing",
            accountId = checking.id
        )
    }

    private fun plannedTx(
        id: String,
        type: TransactionType,
        year: Int,
        monthZeroBased: Int,
        day: Int,
        plannedAmountCents: Long
    ): TransactionEntity {
        val ts = dateMillis(year, monthZeroBased, day)
        return TransactionEntity(
            id = id,
            title = id,
            type = type,
            status = TransactionStatus.PLANNED,
            plannedAmountCents = plannedAmountCents,
            effectiveAmountCents = 0L,
            competencyDateMillis = ts,
            dueDateMillis = ts,
            categoryId = if (type == TransactionType.INCOME) "cat_salary" else "cat_housing",
            accountId = checking.id
        )
    }

    private fun parseCsvRows(content: String): List<List<String>> {
        return content
            .removePrefix("\uFEFF")
            .split("\r\n", "\n")
            .filter { it.isNotBlank() }
            .map { line -> line.split(";") }
    }

    // -------------------------------------------------------------------------
    // A. DIV-01: MONTHLY_EVOLUTION CSV (EFFECTIVE vs PLANNED column indices)
    // -------------------------------------------------------------------------

    @Test
    fun `DIV-01 monthly evolution CSV routes average and YoY to planned cols 6-8 in PLANNED and keeps effective cols 3-5 empty`() {
        val refMay2026 = dateMillis(2026, Calendar.MAY, 15)
        val txs = listOf(
            // 2026 May: Effective = 1.000 / 400; Planned = 3.000 / 1.200
            settledTx("inc_26_may_eff", TransactionType.INCOME, 2026, Calendar.MAY, 10, 100_000L, 100_000L),
            plannedTx("inc_26_may_plan", TransactionType.INCOME, 2026, Calendar.MAY, 12, 200_000L),
            settledTx("exp_26_may_eff", TransactionType.EXPENSE, 2026, Calendar.MAY, 10, 40_000L, 40_000L),
            plannedTx("exp_26_may_plan", TransactionType.EXPENSE, 2026, Calendar.MAY, 12, 80_000L),
            // 2025 May (for YoY): Effective = 500 / 200; Planned = 1.500 / 600
            settledTx("inc_25_may_eff", TransactionType.INCOME, 2025, Calendar.MAY, 10, 50_000L, 50_000L),
            plannedTx("inc_25_may_plan", TransactionType.INCOME, 2025, Calendar.MAY, 12, 100_000L),
            settledTx("exp_25_may_eff", TransactionType.EXPENSE, 2025, Calendar.MAY, 10, 20_000L, 20_000L),
            plannedTx("exp_25_may_plan", TransactionType.EXPENSE, 2025, Calendar.MAY, 12, 40_000L)
        )

        // 1. EFFECTIVE regime
        val effFilter = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = refMay2026),
            regime = ReportRegime.EFFECTIVE,
            evolutionWindow = EvolutionWindowMonths.MONTHS_6
        )
        val effReport = AdvancedReportsCalculator.compute(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = effFilter,
            nowMillis = refMay2026
        )
        val effCsv = ReportCsvExporter.generateCsv(
            ReportExportContext(effReport, listOf(checking), categories, txs, refMay2026),
            CsvExportDataset.MONTHLY_EVOLUTION
        )
        val effRows = parseCsvRows(effCsv.content)
        val effHeader = effRows.first { it.firstOrNull() == "Competência" }
        assertEquals("Receitas Efetivadas", effHeader[3])
        assertEquals("Despesas Efetivadas", effHeader[4])
        assertEquals("Resultado Líquido Efetivado", effHeader[5])
        assertEquals("Receitas Previstas", effHeader[6])
        assertEquals("Despesas Previstas", effHeader[7])
        assertEquals("Resultado Líquido Previsto", effHeader[8])

        val effAvgRow = effRows.first { it.firstOrNull()?.startsWith("MÉDIA (") == true }
        assertEquals("Efetivado", effAvgRow[2])
        assertEquals("1000,00", effAvgRow[3])
        assertEquals("400,00", effAvgRow[4])
        assertEquals("600,00", effAvgRow[5])
        assertEquals("", effAvgRow[6])
        assertEquals("", effAvgRow[7])
        assertEquals("", effAvgRow[8])

        val effYoyRow = effRows.first { it.firstOrNull()?.startsWith("YoY (") == true }
        assertEquals("Efetivado", effYoyRow[2])
        assertEquals("100,00", effYoyRow[3]) // (100k - 50k)/50k = +100%
        assertEquals("100,00", effYoyRow[4]) // (40k - 20k)/20k = +100%
        assertEquals("", effYoyRow[6])
        assertEquals("", effYoyRow[7])

        // 2. PLANNED regime: planned averages & YoY MUST go into cols 6..8, NEVER cols 3..5!
        val planFilter = effFilter.copy(regime = ReportRegime.PLANNED)
        val planReport = AdvancedReportsCalculator.compute(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = planFilter,
            nowMillis = refMay2026
        )
        val planCsv = ReportCsvExporter.generateCsv(
            ReportExportContext(planReport, listOf(checking), categories, txs, refMay2026),
            CsvExportDataset.MONTHLY_EVOLUTION
        )
        val planRows = parseCsvRows(planCsv.content)
        val planAvgRow = planRows.first { it.firstOrNull()?.startsWith("MÉDIA (") == true }
        assertEquals("Previsto", planAvgRow[2])
        assertEquals("", planAvgRow[3])
        assertEquals("", planAvgRow[4])
        assertEquals("", planAvgRow[5])
        assertEquals("3000,00", planAvgRow[6])
        assertEquals("1200,00", planAvgRow[7])
        assertEquals("1800,00", planAvgRow[8])

        val planYoyRow = planRows.first { it.firstOrNull()?.startsWith("YoY (") == true }
        assertEquals("Previsto", planYoyRow[2])
        assertEquals("", planYoyRow[3])
        assertEquals("", planYoyRow[4])
        assertEquals("", planYoyRow[5])
        assertEquals("100,00", planYoyRow[6]) // (300k - 150k)/150k = +100%
        assertEquals("100,00", planYoyRow[7]) // (120k - 60k)/60k = +100%
        assertEquals("", planYoyRow[8])
    }

    // -------------------------------------------------------------------------
    // B. DIV-02: ANNUAL_CONSOLIDATED (EFFECTIVE & PLANNED parity across Calc, CSV, PDF)
    // -------------------------------------------------------------------------

    @Test
    fun `DIV-02 annual consolidated preserves effective fields and computes planned averages, best, worst consistently across calculator CSV and PDF`() {
        val nowMid2026 = dateMillis(2026, Calendar.JUNE, 15)
        val txs = listOf(
            // Jan 2026: Effective net = +2.000 (2.000 - 0); Planned net = +2.000
            settledTx("jan_inc_eff", TransactionType.INCOME, 2026, Calendar.JANUARY, 10, 200_000L),
            // Mar 2026: Effective net = -500 (1.000 - 1.500); Planned net = -500
            settledTx("mar_inc_eff", TransactionType.INCOME, 2026, Calendar.MARCH, 10, 100_000L),
            settledTx("mar_exp_eff", TransactionType.EXPENSE, 2026, Calendar.MARCH, 12, 150_000L),
            // Aug 2026: PLANNED ONLY! Net = +5.000 (6.000 - 1.000) -> best PLANNED month, NOT effective
            plannedTx("aug_inc_plan", TransactionType.INCOME, 2026, Calendar.AUGUST, 10, 600_000L),
            plannedTx("aug_exp_plan", TransactionType.EXPENSE, 2026, Calendar.AUGUST, 12, 100_000L),
            // Nov 2026: PLANNED ONLY! Net = -2.000 (0 - 2.000) -> worst PLANNED month, NOT effective
            plannedTx("nov_exp_plan", TransactionType.EXPENSE, 2026, Calendar.NOVEMBER, 12, 200_000L)
        )
        val periods = listOf(FinancialPeriodEntity("2026-01", PeriodStatus.CLOSED))

        val planFilter = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = dateMillis(2026, Calendar.JANUARY, 15)),
            regime = ReportRegime.PLANNED
        )
        val planReport = AdvancedReportsCalculator.compute(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = planFilter,
            periods = periods,
            nowMillis = nowMid2026
        )
        val annual = planReport.annualConsolidated

        // Fixed 12 months with zero-activity months preserved (Feb = 0)
        assertEquals(12, annual.months.size)
        assertEquals("2026-01", annual.months.first().monthKey)
        assertEquals("2026-12", annual.months.last().monthKey)
        assertFalse(annual.months[1].hasActivityFor(ReportRegime.EFFECTIVE))
        assertFalse(annual.months[1].hasActivityFor(ReportRegime.PLANNED))

        // Effective fields strictly preserved and NEVER overwritten by PLANNED
        assertEquals(300_000L, annual.totalEffectiveIncomeCents)
        assertEquals(150_000L, annual.totalEffectiveExpenseCents)
        assertEquals(150_000L, annual.totalEffectiveNetCents)
        assertEquals(2, annual.activeMonthsCount)
        assertEquals(150_000L, annual.averageMonthlyEffectiveIncomeCents)
        assertEquals(75_000L, annual.averageMonthlyEffectiveExpenseCents)
        assertEquals(75_000L, annual.averageMonthlyEffectiveNetCents)
        assertEquals("2026-01", annual.bestMonth?.monthKey)
        assertEquals("2026-03", annual.worstMonth?.monthKey)

        // Planned fields computed independently over 4 active planned months (Jan, Mar, Aug, Nov)
        assertEquals(900_000L, annual.totalPlannedIncomeCents)
        assertEquals(450_000L, annual.totalPlannedExpenseCents)
        assertEquals(450_000L, annual.totalPlannedNetCents)
        assertEquals(4, annual.activePlannedMonthsCount)
        assertEquals(225_000L, annual.averageMonthlyPlannedIncomeCents)
        assertEquals(112_500L, annual.averageMonthlyPlannedExpenseCents)
        assertEquals(112_500L, annual.averageMonthlyPlannedNetCents)
        assertEquals("2026-08", annual.bestPlannedMonth?.monthKey)
        assertEquals("2026-11", annual.worstPlannedMonth?.monthKey)

        // Active-regime helpers return planned values when regime == PLANNED
        assertEquals(ReportRegime.PLANNED, annual.regime)
        assertEquals(annual.bestPlannedMonth, annual.bestMonthFor())
        assertEquals(annual.worstPlannedMonth, annual.worstMonthFor())
        assertEquals(112_500L, annual.averageMonthlyNetFor())

        // CSV in PLANNED regime: MEDIA_MENSAL, MELHOR_MES, PIOR_MES in cols 6..8; cols 3..5 empty!
        val planCtx = ReportExportContext(planReport, listOf(checking), categories, txs, nowMid2026)
        val planCsv = ReportCsvExporter.generateCsv(planCtx, CsvExportDataset.ANNUAL_CONSOLIDATED)
        val rows = parseCsvRows(planCsv.content)
        val mediaRow = rows.first { it.getOrNull(1) == "MEDIA_MENSAL" }
        assertEquals("", mediaRow[3])
        assertEquals("", mediaRow[4])
        assertEquals("", mediaRow[5])
        assertEquals("2250,00", mediaRow[6])
        assertEquals("1125,00", mediaRow[7])
        assertEquals("1125,00", mediaRow[8])

        val bestRow = rows.first { it.getOrNull(1) == "MELHOR_MES" }
        assertEquals("Ago/26", bestRow[2])
        assertEquals("", bestRow[5])
        assertEquals("5000,00", bestRow[8])

        val worstRow = rows.first { it.getOrNull(1) == "PIOR_MES" }
        assertEquals("Nov/26", worstRow[2])
        assertEquals("", worstRow[5])
        assertEquals("-2000,00", worstRow[8])

        // PDF in PLANNED regime: KPIs & table columns reflect PLANNED (Rec. Prev., Desp. Prev., Res. Prev., Res. Efet.)
        val pdfPlan = ReportPdfLayoutEngine.buildPlan(planCtx, listOf(PdfReportSection.ANNUAL_CONSOLIDATED))
        val allBlocks = pdfPlan.pages.flatMap { it.blocks.map { pb -> pb.block } }
        val kpiRows = allBlocks.filterIsInstance<ReportPdfLayoutEngine.PdfBlock.KpiRow>()
        assertEquals(1, kpiRows.size) // Only Section 9's annual KPI strip (DIV-08 omitted top DRE KPI strip!)
        val annualKpis = kpiRows.first().metrics
        assertEquals("Previsto 2026", annualKpis[0].detail)
        assertTrue(annualKpis[0].value.contains("4.500,00"))
        assertEquals("MÉDIA MENSAL PREVISTA", annualKpis[1].label)
        assertTrue(annualKpis[1].value.contains("1.125,00"))
        assertEquals("Ago/26", annualKpis[2].value)
        assertEquals("Nov/26", annualKpis[3].value)

        val tableHeader = allBlocks.filterIsInstance<ReportPdfLayoutEngine.PdfBlock.TableHeader>().first()
        assertEquals(listOf("Mês", "Rec. Prev.", "Desp. Prev.", "Res. Prev.", "Res. Efet.", "Status"), tableHeader.columns.map { it.header })

        // Verify EFFECTIVE CSV & PDF still match EFFECTIVE values cleanly
        val effReport = AdvancedReportsCalculator.compute(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = planFilter.copy(regime = ReportRegime.EFFECTIVE),
            periods = periods,
            nowMillis = nowMid2026
        )
        val effCtx = ReportExportContext(effReport, listOf(checking), categories, txs, nowMid2026)
        val effCsvRows = parseCsvRows(ReportCsvExporter.generateCsv(effCtx, CsvExportDataset.ANNUAL_CONSOLIDATED).content)
        val effMediaRow = effCsvRows.first { it.getOrNull(1) == "MEDIA_MENSAL" }
        assertEquals("1500,00", effMediaRow[3])
        assertEquals("750,00", effMediaRow[4])
        assertEquals("750,00", effMediaRow[5])
        assertEquals("", effMediaRow[6])
        assertEquals("", effMediaRow[7])
        assertEquals("", effMediaRow[8])
    }

    // -------------------------------------------------------------------------
    // C. DIV-03, DIV-06, DIV-07: YEAR_COMPARISON (EFFECTIVE, PLANNED, Full, YTD, Future, Same-Year)
    // -------------------------------------------------------------------------

    @Test
    fun `DIV-03 and DIV-06 year comparison respects PLANNED regime and formats YTD labels in Portuguese without Jan-6`() {
        val nowJun2026 = dateMillis(2026, Calendar.JUNE, 20)
        val txs = listOf(
            // 2026 Jan: Effective 1.000 / 400; Planned total 4.000 / 1.000
            settledTx("26_jan_inc_e", TransactionType.INCOME, 2026, Calendar.JANUARY, 10, 100_000L),
            plannedTx("26_jan_inc_p", TransactionType.INCOME, 2026, Calendar.JANUARY, 12, 300_000L),
            settledTx("26_jan_exp_e", TransactionType.EXPENSE, 2026, Calendar.JANUARY, 15, 40_000L),
            plannedTx("26_jan_exp_p", TransactionType.EXPENSE, 2026, Calendar.JANUARY, 18, 60_000L),
            // 2025 Jan: Effective 500 / 200; Planned total 2.000 / 500
            settledTx("25_jan_inc_e", TransactionType.INCOME, 2025, Calendar.JANUARY, 10, 50_000L),
            plannedTx("25_jan_inc_p", TransactionType.INCOME, 2025, Calendar.JANUARY, 12, 150_000L),
            settledTx("25_jan_exp_e", TransactionType.EXPENSE, 2025, Calendar.JANUARY, 15, 20_000L),
            plannedTx("25_jan_exp_p", TransactionType.EXPENSE, 2025, Calendar.JANUARY, 18, 30_000L),
            // 2025 Oct (MUST be excluded in YTD Jan-Jun, included in Full Year)
            settledTx("25_oct_inc_e", TransactionType.INCOME, 2025, Calendar.OCTOBER, 10, 500_000L)
        )

        val planYtdFilter = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = dateMillis(2026, Calendar.JANUARY, 15)),
            regime = ReportRegime.PLANNED,
            compareYearA = 2026,
            compareYearB = 2025,
            compareMonthNumber = 1,
            useYtdComparison = true
        )
        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = planYtdFilter,
            nowMillis = nowJun2026
        )
        val cmp = report.yearComparison

        assertFalse(cmp.isSameYearInvalid)
        assertTrue(cmp.isYtdMode)
        assertEquals(6, cmp.ytdCutoffMonth)
        assertEquals(ReportRegime.PLANNED, cmp.regime)

        // Effective fields remain strictly separated and accurate (100k vs 50k)
        assertEquals(100_000L, cmp.yearAEffectiveIncomeCents)
        assertEquals(50_000L, cmp.yearBEffectiveIncomeCents)
        assertEquals(50_000L, cmp.incomeEffectiveDiffCents)

        // Planned fields reflect YTD planned totals (400k vs 200k -> +200k / +100%; Oct 2025 excluded!)
        assertEquals(400_000L, cmp.activeYearAIncomeCents)
        assertEquals(200_000L, cmp.activeYearBIncomeCents)
        assertEquals(200_000L, cmp.activeIncomeDiffCents)
        assertEquals(100f, cmp.activeIncomeDiffPercent!!, 0.01f)
        assertEquals(100_000L, cmp.activeYearAExpenseCents)
        assertEquals(50_000L, cmp.activeYearBExpenseCents)
        assertEquals(50_000L, cmp.activeExpenseDiffCents)
        assertEquals(300_000L, cmp.activeYearANetCents)
        assertEquals(150_000L, cmp.activeYearBNetCents)
        assertEquals(150_000L, cmp.activeNetDiffCents)

        // Same-month planned comparison (Jan/2026 vs Jan/2025)
        assertEquals(400_000L, cmp.activeSameMonthYearAIncomeCents)
        assertEquals(200_000L, cmp.activeSameMonthYearBIncomeCents)
        assertEquals(200_000L, cmp.activeSameMonthIncomeDiffCents)
        assertEquals(100f, cmp.activeSameMonthIncomeDiffPercent!!, 0.01f)

        // CSV parity in PLANNED + YTD
        val ctx = ReportExportContext(report, listOf(checking), categories, txs, nowJun2026)
        val csv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.YEAR_COMPARISON)
        val csvRows = parseCsvRows(csv.content)
        val incRow = csvRows.first { it.getOrNull(1) == "Receita Prevista" }
        assertTrue(incRow[0].contains("Anual YTD (Jan–Jun)"))
        assertTrue(incRow[0].contains("Previsto"))
        assertEquals("4000,00", incRow[2])
        assertEquals("2000,00", incRow[3])
        assertEquals("2000,00", incRow[4])
        assertEquals("100,00", incRow[5])
        assertFalse(csv.content.contains("Jan–6"))

        // PDF parity in PLANNED + YTD (DIV-06: Jan–Jun, NEVER Jan–6, NO "(Anual)" in YTD rows)
        val pdfPlan = ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.YEAR_COMPARISON))
        val blocks = pdfPlan.pages.flatMap { it.blocks.map { pb -> pb.block } }
        val sectionTitle = blocks.filterIsInstance<ReportPdfLayoutEngine.PdfBlock.SectionTitle>().first()
        assertTrue("Expected YTD Jan–Jun in title, got: ${sectionTitle.title}", sectionTitle.title.contains("2026 × 2025 (YTD Jan–Jun)"))
        assertTrue(sectionTitle.title.contains("Previsto"))
        assertTrue(sectionTitle.subtitle.contains("Jan–Jun"))
        assertFalse(sectionTitle.subtitle.contains("Jan–6"))

        val tableRows = blocks.filterIsInstance<ReportPdfLayoutEngine.PdfBlock.TableRow>()
        assertEquals(6, tableRows.size)
        assertEquals("Receita Prevista (YTD Jan–Jun)", tableRows[0].cells[0])
        assertTrue(tableRows[0].cells[1].contains("4.000,00"))
        assertTrue(tableRows[0].cells[2].contains("2.000,00"))
        assertEquals("Despesa Prevista (YTD Jan–Jun)", tableRows[1].cells[0])
        assertEquals("Resultado Previsto (YTD Jan–Jun)", tableRows[2].cells[0])
        tableRows.forEach { row ->
            assertFalse("YTD row should not say (Anual): ${row.cells[0]}", row.cells[0].contains("(Anual)"))
            assertFalse("YTD row must never contain Jan–6: ${row.cells[0]}", row.cells[0].contains("Jan–6"))
        }

        // Full-year completed historical comparison (2025 vs 2024) preserves "(Anual)" label
        val fullFilter = planYtdFilter.copy(
            regime = ReportRegime.EFFECTIVE,
            compareYearA = 2025,
            compareYearB = 2024,
            useYtdComparison = true
        )
        val fullReport = AdvancedReportsCalculator.compute(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = fullFilter,
            nowMillis = nowJun2026
        )
        assertFalse(fullReport.yearComparison.isYtdMode)
        assertFalse(fullReport.yearComparison.isPartialComparison)
        assertEquals(550_000L, fullReport.yearComparison.activeYearAIncomeCents) // Jan + Oct 2025
        val fullPdfPlan = ReportPdfLayoutEngine.buildPlan(
            ReportExportContext(fullReport, listOf(checking), categories, txs, nowJun2026),
            listOf(PdfReportSection.YEAR_COMPARISON)
        )
        val fullTableRows = fullPdfPlan.pages.flatMap { it.blocks.map { pb -> pb.block } }
            .filterIsInstance<ReportPdfLayoutEngine.PdfBlock.TableRow>()
        assertEquals("Receita Efetiva (Anual)", fullTableRows[0].cells[0])
    }

    @Test
    fun `DIV-07 marks future year as partial and rejects identical compareYearA and compareYearB across calculator CSV and PDF`() {
        val nowJun2026 = dateMillis(2026, Calendar.JUNE, 15)
        val txs = listOf(
            plannedTx("future_2027", TransactionType.INCOME, 2027, Calendar.FEBRUARY, 10, 500_000L),
            settledTx("past_2025", TransactionType.INCOME, 2025, Calendar.FEBRUARY, 10, 200_000L)
        )

        // 1. Future year (2027 vs 2025 while now = 2026)
        val futureFilter = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = nowJun2026),
            regime = ReportRegime.PLANNED,
            compareYearA = 2027,
            compareYearB = 2025,
            useYtdComparison = true
        )
        val futureReport = AdvancedReportsCalculator.compute(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = futureFilter,
            nowMillis = nowJun2026
        )
        val futureCmp = futureReport.yearComparison
        assertTrue(futureCmp.isPartialComparison)
        assertTrue(futureCmp.hasFutureYear)
        assertFalse(futureCmp.isSameYearInvalid)
        assertTrue(futureCmp.criterionLabel.contains("ANO FUTURO"))
        assertFalse(futureCmp.criterionLabel.contains("Comparação anual completa"))

        // 2. Identical years (2026 vs 2026) -> rejected cleanly across Calculator, CSV, PDF
        val sameYearFilter = futureFilter.copy(compareYearA = 2026, compareYearB = 2026)
        val sameYearReport = AdvancedReportsCalculator.compute(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = sameYearFilter,
            nowMillis = nowJun2026
        )
        val invalidCmp = sameYearReport.yearComparison
        assertTrue(invalidCmp.isSameYearInvalid)
        assertTrue(invalidCmp.criterionLabel.contains("não podem ser iguais"))
        assertEquals(0L, invalidCmp.activeIncomeDiffCents)
        assertNull(invalidCmp.activeIncomeDiffPercent)

        val invalidCtx = ReportExportContext(sameYearReport, listOf(checking), categories, txs, nowJun2026)
        val invalidCsv = ReportCsvExporter.generateCsv(invalidCtx, CsvExportDataset.YEAR_COMPARISON)
        assertEquals(0, invalidCsv.dataRowCount)
        assertTrue(invalidCsv.content.contains("Comparação inválida"))

        val invalidPdfPlan = ReportPdfLayoutEngine.buildPlan(invalidCtx, listOf(PdfReportSection.YEAR_COMPARISON))
        val invalidBlocks = invalidPdfPlan.pages.flatMap { it.blocks.map { pb -> pb.block } }
        assertTrue(invalidBlocks.filterIsInstance<ReportPdfLayoutEngine.PdfBlock.TableRow>().isEmpty())
        val callouts = invalidBlocks.filterIsInstance<ReportPdfLayoutEngine.PdfBlock.CalloutBox>()
        assertTrue(callouts.any { it.title == "Seleção de Anos Inválida" })
    }

    // -------------------------------------------------------------------------
    // D. DIV-04: EVOLUTION YoY WITH EQUIVALENT YTD CUTOFF
    // -------------------------------------------------------------------------

    @Test
    fun `DIV-04 evolution YoY cuts both current ongoing year and previous year at reference month preventing 5m vs 12m distortion`() {
        val nowMay2026 = dateMillis(2026, Calendar.MAY, 15)
        val txs = mutableListOf<TransactionEntity>()

        // 2026: Jan..May = R$ 5.000/month (5 months = R$ 25.000)
        for (m in Calendar.JANUARY..Calendar.MAY) {
            txs += settledTx("inc_26_$m", TransactionType.INCOME, 2026, m, 10, 500_000L)
            txs += settledTx("exp_26_$m", TransactionType.EXPENSE, 2026, m, 12, 200_000L)
        }
        // 2025: Jan..Dec = R$ 5.000/month (12 months = R$ 60.000, of which Jan..May = R$ 25.000!)
        for (m in Calendar.JANUARY..Calendar.DECEMBER) {
            txs += settledTx("inc_25_$m", TransactionType.INCOME, 2025, m, 10, 500_000L)
            txs += settledTx("exp_25_$m", TransactionType.EXPENSE, 2025, m, 12, 200_000L)
        }

        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = nowMay2026),
            regime = ReportRegime.EFFECTIVE,
            evolutionWindow = EvolutionWindowMonths.MONTHS_6
        )
        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = filter,
            nowMillis = nowMay2026
        )
        val evo = report.evolution

        assertTrue(evo.hasYoYData)
        assertNull(evo.yoyNotice)
        assertTrue(evo.yoyIsYtd)
        assertEquals(5, evo.yoyCutoffMonth)
        assertEquals("YTD Jan–Mai", evo.yoyPeriodScopeLabel)
        assertEquals("2026 (Jan–Mai)", evo.yoyCurrentYearLabel)
        assertEquals("2025 (Jan–Mai)", evo.yoyPreviousYearLabel)
        // Equal 5-month pace -> 25.000 vs 25.000 => 0.0% (NOT -58.3%!)
        assertEquals(2_500_000L, evo.yoyCurrentIncomeCents)
        assertEquals(2_500_000L, evo.yoyPreviousIncomeCents)
        assertEquals(0f, evo.yoyIncomeDeltaPercent!!, 0.01f)
        assertEquals(1_000_000L, evo.yoyCurrentExpenseCents)
        assertEquals(1_000_000L, evo.yoyPreviousExpenseCents)
        assertEquals(0f, evo.yoyExpenseDeltaPercent!!, 0.01f)

        // Completed historical year (2025 vs 2024 when now = May 2026) compares full Jan–Dez
        val txsWith2024 = txs + listOf(
            settledTx("inc_24_dec", TransactionType.INCOME, 2024, Calendar.DECEMBER, 10, 3_000_000L)
        )
        val histReport = AdvancedReportsCalculator.compute(
            accounts = listOf(checking),
            categories = categories,
            transactions = txsWith2024,
            filter = filter.copy(
                period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = dateMillis(2025, Calendar.DECEMBER, 15))
            ),
            nowMillis = nowMay2026
        )
        assertFalse(histReport.evolution.yoyIsYtd)
        assertNull(histReport.evolution.yoyCutoffMonth)
        assertEquals("2025", histReport.evolution.yoyCurrentYearLabel)
        assertEquals("2024", histReport.evolution.yoyPreviousYearLabel)
        assertEquals(6_000_000L, histReport.evolution.yoyCurrentIncomeCents) // All 12 months of 2025
        assertEquals(3_000_000L, histReport.evolution.yoyPreviousIncomeCents)
    }

    // -------------------------------------------------------------------------
    // E. DIV-08: PDF PAGE 1 KPIs SCOPE (Isolated Annual/Comparison vs Compatible Sections)
    // -------------------------------------------------------------------------

    @Test
    fun `DIV-08 PDF omits top period-DRE KPIs for isolated annual and year-comparison exports and preserves scoped KPIs for DRE exports`() {
        val nowJun2026 = dateMillis(2026, Calendar.JUNE, 15)
        val txs = listOf(
            settledTx("inc_26_may", TransactionType.INCOME, 2026, Calendar.MAY, 10, 300_000L),
            settledTx("exp_26_may", TransactionType.EXPENSE, 2026, Calendar.MAY, 12, 100_000L),
            settledTx("inc_25_may", TransactionType.INCOME, 2025, Calendar.MAY, 10, 200_000L)
        )
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = dateMillis(2026, Calendar.MAY, 15)),
            regime = ReportRegime.EFFECTIVE,
            compareYearA = 2026,
            compareYearB = 2025,
            useYtdComparison = true
        )
        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = filter,
            nowMillis = nowJun2026
        )
        val ctx = ReportExportContext(report, listOf(checking), categories, txs, nowJun2026)

        // 1. Isolated ANNUAL_CONSOLIDATED: starts directly with SectionTitle (no top DRE KpiRow)
        val annualOnlyPlan = ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.ANNUAL_CONSOLIDATED))
        val annualFirstBlock = annualOnlyPlan.pages.first().blocks.first().block
        assertTrue("Isolated ANNUAL_CONSOLIDATED should start with SectionTitle, not period DRE KpiRow", annualFirstBlock is ReportPdfLayoutEngine.PdfBlock.SectionTitle)
        assertEquals("Ano 2026 (Jan–Dez)", annualOnlyPlan.periodLabel)

        // 2. Isolated YEAR_COMPARISON: zero KpiRow blocks on Page 1; periodLabel shows YTD Jan–Jun
        val compareOnlyPlan = ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.YEAR_COMPARISON))
        val compareKpis = compareOnlyPlan.pages.flatMap { it.blocks.map { pb -> pb.block } }
            .filterIsInstance<ReportPdfLayoutEngine.PdfBlock.KpiRow>()
        assertTrue("Isolated YEAR_COMPARISON must omit top period-DRE KPIs", compareKpis.isEmpty())
        assertEquals("Comparativo 2026 × 2025 (YTD Jan–Jun)", compareOnlyPlan.periodLabel)

        // 3. Joint ANNUAL_CONSOLIDATED + YEAR_COMPARISON: starts directly with SectionTitle (no top DRE KpiRow), valid binary PDF
        val jointPlan = ReportPdfLayoutEngine.buildPlan(
            ctx,
            listOf(PdfReportSection.ANNUAL_CONSOLIDATED, PdfReportSection.YEAR_COMPARISON)
        )
        assertTrue(jointPlan.pages.first().blocks.first().block is ReportPdfLayoutEngine.PdfBlock.SectionTitle)
        assertTrue(jointPlan.periodLabel.contains("Ano 2026"))
        assertTrue(jointPlan.periodLabel.contains("YTD Jan–Jun"))

        val outDir = tempFolder.newFolder("round2a_pdf")
        val jointArtifact = ReportPdfExporter.exportToFile(
            ctx,
            listOf(PdfReportSection.ANNUAL_CONSOLIDATED, PdfReportSection.YEAR_COMPARISON),
            outDir,
            JvmPdf14Backend
        )
        assertTrue(jointArtifact.file.exists())
        val pdfBytesStr = jointArtifact.file.readText(StandardCharsets.ISO_8859_1)
        assertTrue(pdfBytesStr.startsWith("%PDF-1.4"))
        assertTrue(pdfBytesStr.trimEnd().endsWith("%%EOF"))

        // 4. Compatible export (DRE + ANNUAL_CONSOLIDATED): PRESERVES top 4-KPI strip with explicit period scope
        val drePlan = ReportPdfLayoutEngine.buildPlan(
            ctx,
            listOf(PdfReportSection.DRE, PdfReportSection.ANNUAL_CONSOLIDATED)
        )
        val firstDreBlock = drePlan.pages.first().blocks.first().block
        assertTrue("DRE export must preserve top executive KpiRow", firstDreBlock is ReportPdfLayoutEngine.PdfBlock.KpiRow)
        val topKpis = (firstDreBlock as ReportPdfLayoutEngine.PdfBlock.KpiRow).metrics
        assertEquals(4, topKpis.size)
        assertTrue("Top KPI detail must explicitly state period scope: ${topKpis[0].detail}", topKpis[0].detail.contains("Mai/26"))
        assertTrue(topKpis[2].detail.contains("Mai/26"))
    }
}
