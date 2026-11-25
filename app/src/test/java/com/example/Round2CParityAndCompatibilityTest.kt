package com.example

import com.example.data.local.AccountEntity
import com.example.data.local.AuditLogEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.FinancialPeriodEntity
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.export.CsvExportDataset
import com.example.domain.export.ExportFormatting
import com.example.domain.export.PdfReportSection
import com.example.domain.export.ReportCsvExporter
import com.example.domain.export.ReportExportContext
import com.example.domain.export.ReportPdfLayoutEngine
import com.example.domain.model.AccountType
import com.example.domain.model.AdvancedReportFilter
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.PeriodStatus
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.ReportRegime
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.FinancialRulesEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * Rodada 2C — Testes direcionados das divergências DIV-11 e DIV-12.
 *
 * - DIV-11: Proteção contra divisão por zero no percentual de despesas variáveis, ausência de
 *   NaN/Infinity/100% fantasma, preservação de valores monetários e coerência entre calculadora,
 *   UI (modelo), CSV e PDF.
 * - DIV-12: Status de período em português no CSV anual, arredondamento consistente da média
 *   líquida sem divergência de centavos entre calculadora/UI/CSV/PDF, e compatibilidade do wrapper
 *   FinancialRulesEngine.computeAdvancedReport(...) com parâmetros opcionais de veículos/reembolsos.
 */
class Round2CParityAndCompatibilityTest {

    private fun dateMillis(year: Int, monthOneBased: Int, day: Int): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.YEAR, year)
        cal.set(Calendar.MONTH, monthOneBased - 1)
        cal.set(Calendar.DAY_OF_MONTH, day)
        cal.set(Calendar.HOUR_OF_DAY, 12)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private val account = AccountEntity(
        id = "acc-2c",
        name = "Conta Principal",
        institution = "Banco Vex",
        type = AccountType.CHECKING,
        initialBalanceCents = 100_000L
    )

    private val catIncome = CategoryEntity(
        id = "cat-inc",
        name = "Salário",
        type = TransactionType.INCOME,
        iconKey = "payments",
        colorHex = 0xFF10B981L
    )

    private val catExpense = CategoryEntity(
        id = "cat-exp",
        name = "Moradia",
        type = TransactionType.EXPENSE,
        iconKey = "home",
        colorHex = 0xFFEF4444L
    )

    private fun extractPdfText(plan: ReportPdfLayoutEngine.PdfDocumentPlan): String {
        val sb = StringBuilder()
        plan.pages.forEach { page ->
            page.blocks.forEach { pb ->
                when (val b = pb.block) {
                    is ReportPdfLayoutEngine.PdfBlock.SectionTitle -> {
                        sb.appendLine(b.title)
                        sb.appendLine(b.subtitle)
                    }
                    is ReportPdfLayoutEngine.PdfBlock.KpiRow -> {
                        b.metrics.forEach { m -> sb.appendLine("${m.label}|${m.value}|${m.detail}") }
                    }
                    is ReportPdfLayoutEngine.PdfBlock.CalloutBox -> {
                        sb.appendLine(b.title)
                        b.bodyLines.forEach { sb.appendLine(it) }
                    }
                    is ReportPdfLayoutEngine.PdfBlock.TableRow -> {
                        sb.appendLine(b.cells.joinToString("|"))
                    }
                    else -> Unit
                }
            }
        }
        return sb.toString()
    }

    // =========================================================================
    // DIV-11 — Proteção contra divisão por zero (Despesas Variáveis/Fixas)
    // =========================================================================

    @Test
    fun div11_zeroTotalExpensesDenominatorHandledWithoutNaNInfinityOrPhantom100Percent() {
        val ref = dateMillis(2026, 4, 15)
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = ref),
            regime = ReportRegime.EFFECTIVE
        )
        // Somente receita, nenhuma despesa -> denominador totalExpenses == 0
        val incomeOnly = TransactionEntity(
            id = "tx-inc-only",
            title = "Receita Mensal",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 500_000L,
            effectiveAmountCents = 500_000L,
            competencyDateMillis = ref,
            settlementDateMillis = ref,
            categoryId = catIncome.id,
            accountId = account.id
        )

        val report = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(account),
            categories = listOf(catIncome, catExpense),
            transactions = listOf(incomeOnly),
            filter = filter,
            nowMillis = ref
        )
        val rec = report.recurringExpenses

        assertEquals(0L, rec.recurringTotalCents)
        assertEquals(0L, rec.variableTotalCents)
        assertFalse("Sem despesas não há base percentual", rec.hasExpenseBase)
        assertTrue(rec.fixedShareOfExpensesPercent.isFinite())
        assertTrue(rec.variableShareOfExpensesPercent.isFinite())
        assertEquals(0f, rec.fixedShareOfExpensesPercent, 0.001f)
        assertEquals(0f, rec.variableShareOfExpensesPercent, 0.001f)
        assertNull(rec.safeFixedShareOfExpensesPercent)
        assertNull(rec.safeVariableShareOfExpensesPercent)

        val ctx = ReportExportContext(
            report = report,
            accounts = listOf(account),
            categories = listOf(catIncome, catExpense),
            transactions = listOf(incomeOnly),
            generatedAtMillis = ref
        )
        val csv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.RECURRING).content
        assertFalse("CSV não pode conter NaN", csv.contains("NaN"))
        assertFalse("CSV não pode conter Infinity", csv.contains("Infinity"))
        assertTrue(
            "CSV deve marcar Despesas Recorrentes como Sem base quando total de despesas é 0",
            csv.contains("Despesas Recorrentes / Fixas;Efetivado;0,00;Sem base;0")
        )
        assertTrue(
            "CSV deve marcar Despesas Variáveis como Sem base (nunca 100,00%)",
            csv.contains("Despesas Variáveis;Efetivado;0,00;Sem base;0")
        )
        assertFalse("CSV não pode inventar 100,00% para variáveis zeradas", csv.contains("Despesas Variáveis;Efetivado;0,00;100,00"))

        val pdfText = extractPdfText(ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.RECURRING)))
        assertFalse(pdfText.contains("NaN"))
        assertFalse(pdfText.contains("Infinity"))
        assertTrue("PDF deve indicar Sem base para recorrentes sem despesas", pdfText.contains("RECORRENTES|${CurrencyFormatter.formatCents(0L)}|0 lanç. (Sem base)"))
        assertTrue("PDF deve indicar Sem base para variáveis sem despesas", pdfText.contains("VARIÁVEIS|${CurrencyFormatter.formatCents(0L)}|0 lanç. (Sem base)"))
    }

    @Test
    fun div11_onlyRecurringExpensesWithZeroVariableExpensesReportsZeroPercentVariable() {
        val ref = dateMillis(2026, 4, 15)
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = ref),
            regime = ReportRegime.EFFECTIVE
        )
        val recurringOnly = TransactionEntity(
            id = "tx-rec-only",
            title = "Aluguel Mensal",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 250_000L,
            effectiveAmountCents = 250_000L,
            competencyDateMillis = ref,
            settlementDateMillis = ref,
            categoryId = catExpense.id,
            accountId = account.id,
            recurrence = RecurrenceFrequency.MONTHLY
        )

        val report = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(account),
            categories = listOf(catIncome, catExpense),
            transactions = listOf(recurringOnly),
            filter = filter,
            nowMillis = ref
        )
        val rec = report.recurringExpenses

        assertEquals(250_000L, rec.recurringTotalCents)
        assertEquals(0L, rec.variableTotalCents)
        assertTrue(rec.hasExpenseBase)
        assertEquals(100f, rec.fixedShareOfExpensesPercent, 0.01f)
        assertEquals(0f, rec.variableShareOfExpensesPercent, 0.01f)

        val ctx = ReportExportContext(
            report = report,
            accounts = listOf(account),
            categories = listOf(catIncome, catExpense),
            transactions = listOf(recurringOnly),
            generatedAtMillis = ref
        )
        val csv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.RECURRING).content
        assertTrue(csv.contains("Despesas Recorrentes / Fixas;Efetivado;2500,00;100,00;1"))
        assertTrue(csv.contains("Despesas Variáveis;Efetivado;0,00;0,00;0"))

        val pdfText = extractPdfText(ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.RECURRING)))
        assertTrue(pdfText.contains("RECORRENTES|${CurrencyFormatter.formatCents(250_000L)}|1 lanç. (100,0%)"))
        assertTrue(pdfText.contains("VARIÁVEIS|${CurrencyFormatter.formatCents(0L)}|0 lanç. (0,0%)"))
    }

    @Test
    fun div11_missingIncomeComparisonBaseAndNonFiniteFormatGuardsAreSafe() {
        val ref = dateMillis(2026, 4, 15)
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = ref),
            regime = ReportRegime.EFFECTIVE
        )
        // Sem receita (periodIncome == 0) e com despesa recorrente -> fixedShareOfIncome deve ser 0f finito
        val exp = TransactionEntity(
            id = "tx-exp-no-inc",
            title = "Internet Fibra",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 12_000L,
            effectiveAmountCents = 12_000L,
            competencyDateMillis = ref,
            settlementDateMillis = ref,
            categoryId = catExpense.id,
            accountId = account.id,
            recurrence = RecurrenceFrequency.MONTHLY
        )
        val report = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(account),
            categories = listOf(catIncome, catExpense),
            transactions = listOf(exp),
            filter = filter,
            nowMillis = ref
        )
        assertEquals(12_000L, report.recurringExpenses.recurringTotalCents)
        assertTrue(report.recurringExpenses.fixedShareOfIncomePercent.isFinite())
        assertEquals(0f, report.recurringExpenses.fixedShareOfIncomePercent, 0.001f)

        // Proteção defensiva contra NaN / Infinity nos formatadores de exportação
        assertEquals("", ExportFormatting.formatCsvPercent(Float.NaN))
        assertEquals("", ExportFormatting.formatCsvPercent(Float.POSITIVE_INFINITY))
        assertEquals("—", ExportFormatting.formatPercentDisplay(Float.NaN))
        assertEquals("—", ExportFormatting.formatPercentDisplay(Float.NEGATIVE_INFINITY))
        assertEquals("—", ExportFormatting.formatSignedPercentDisplay(Float.NaN))
    }

    @Test
    fun div11_normalMixedExpensesProduceConsistentPercentagesAcrossCalcCsvAndPdf() {
        val ref = dateMillis(2026, 4, 15)
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = ref),
            regime = ReportRegime.EFFECTIVE
        )
        val txs = listOf(
            TransactionEntity(
                id = "tx-inc",
                title = "Salário",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 300_000L,
                effectiveAmountCents = 300_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = catIncome.id,
                accountId = account.id
            ),
            TransactionEntity(
                id = "tx-fixed",
                title = "Condomínio",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 60_000L,
                effectiveAmountCents = 60_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = catExpense.id,
                accountId = account.id,
                recurrence = RecurrenceFrequency.MONTHLY
            ),
            TransactionEntity(
                id = "tx-var",
                title = "Supermercado",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 40_000L,
                effectiveAmountCents = 40_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = catExpense.id,
                accountId = account.id,
                recurrence = RecurrenceFrequency.NONE
            )
        )

        val report = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(account),
            categories = listOf(catIncome, catExpense),
            transactions = txs,
            filter = filter,
            nowMillis = ref
        )
        val rec = report.recurringExpenses

        assertEquals(60_000L, rec.recurringTotalCents)
        assertEquals(40_000L, rec.variableTotalCents)
        assertTrue(rec.hasExpenseBase)
        assertEquals(60f, rec.fixedShareOfExpensesPercent, 0.01f)
        assertEquals(40f, rec.variableShareOfExpensesPercent, 0.01f)
        assertEquals(100f, rec.fixedShareOfExpensesPercent + rec.variableShareOfExpensesPercent, 0.01f)

        val ctx = ReportExportContext(
            report = report,
            accounts = listOf(account),
            categories = listOf(catIncome, catExpense),
            transactions = txs,
            generatedAtMillis = ref
        )
        val csv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.RECURRING).content
        assertTrue(csv.contains("Despesas Recorrentes / Fixas;Efetivado;600,00;60,00;1"))
        assertTrue(csv.contains("Despesas Variáveis;Efetivado;400,00;40,00;1"))

        val pdfText = extractPdfText(ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.RECURRING)))
        assertTrue(pdfText.contains("RECORRENTES|${CurrencyFormatter.formatCents(60_000L)}|1 lanç. (60,0%)"))
        assertTrue(pdfText.contains("VARIÁVEIS|${CurrencyFormatter.formatCents(40_000L)}|1 lanç. (40,0%)"))
    }

    // =========================================================================
    // DIV-12 — Status anual em PT, Média líquida e Wrapper compatível
    // =========================================================================

    @Test
    fun div12_annualCsvExportsPeriodStatusesInPortugueseMatchingPdfAndUi() {
        val ref = dateMillis(2026, 4, 15)
        val periods = listOf(
            FinancialPeriodEntity(periodKey = "2026-01", status = PeriodStatus.CLOSED),
            FinancialPeriodEntity(periodKey = "2026-02", status = PeriodStatus.RECONCILED),
            FinancialPeriodEntity(periodKey = "2026-03", status = PeriodStatus.OPEN)
        )
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.ANNUAL, referenceMillis = ref),
            regime = ReportRegime.EFFECTIVE
        )
        val report = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(account),
            categories = listOf(catIncome, catExpense),
            transactions = emptyList(),
            filter = filter,
            nowMillis = ref,
            periods = periods
        )
        val ctx = ReportExportContext(
            report = report,
            accounts = listOf(account),
            categories = listOf(catIncome, catExpense),
            transactions = emptyList(),
            generatedAtMillis = ref
        )

        val janLabel = CurrencyFormatter.formatMonthLabel("2026-01")
        val fevLabel = CurrencyFormatter.formatMonthLabel("2026-02")
        val marLabel = CurrencyFormatter.formatMonthLabel("2026-03")
        val csv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.ANNUAL_CONSOLIDATED).content
        assertTrue("Janeiro fechado deve aparecer como Fechado no CSV", csv.contains("2026;2026-01;$janLabel;0,00;0,00;0,00;0,00;0,00;0,00;Fechado"))
        assertTrue("Fevereiro conciliado deve aparecer como Conciliado no CSV", csv.contains("2026;2026-02;$fevLabel;0,00;0,00;0,00;0,00;0,00;0,00;Conciliado"))
        assertTrue("Março aberto deve aparecer como Aberto no CSV", csv.contains("2026;2026-03;$marLabel;0,00;0,00;0,00;0,00;0,00;0,00;Aberto"))
        assertFalse("CSV anual não deve expor estado técnico OPEN", csv.contains(";OPEN"))
        assertFalse("CSV anual não deve expor estado técnico CLOSED", csv.contains(";CLOSED"))
        assertFalse("CSV anual não deve expor estado técnico RECONCILED", csv.contains(";RECONCILED"))

        val pdfText = extractPdfText(ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.ANNUAL_CONSOLIDATED)))
        assertTrue(pdfText.contains(janLabel) && pdfText.contains("|Fechado"))
        assertTrue(pdfText.contains(fevLabel) && pdfText.contains("|Conciliado"))
        assertTrue(pdfText.contains(marLabel) && pdfText.contains("|Aberto"))
    }

    @Test
    fun div12_averageMonthlyNetRoundingConsistentWithoutOneCentDivergenceAcrossCalcCsvAndPdf() {
        val ref = dateMillis(2026, 3, 20)
        // 3 meses ativos (Jan, Fev, Mar/2026):
        // Receita total = 100_000 centavos (R$ 1.000,00) -> média arredondada = 33_333 (R$ 333,33)
        // Despesa total = 20_000 centavos (R$ 200,00)   -> média arredondada = 6_667  (R$ 66,67)
        // Média líquida = 33_333 - 6_667 = 26_666 (R$ 266,66) — fechamento exato sem divergência de 1 centavo!
        val txs = listOf(
            TransactionEntity(
                id = "inc-jan", title = "Rec Jan", type = TransactionType.INCOME, status = TransactionStatus.SETTLED,
                plannedAmountCents = 40_000L, effectiveAmountCents = 40_000L,
                competencyDateMillis = dateMillis(2026, 1, 10), settlementDateMillis = dateMillis(2026, 1, 10),
                categoryId = catIncome.id, accountId = account.id
            ),
            TransactionEntity(
                id = "inc-fev", title = "Rec Fev", type = TransactionType.INCOME, status = TransactionStatus.SETTLED,
                plannedAmountCents = 30_000L, effectiveAmountCents = 30_000L,
                competencyDateMillis = dateMillis(2026, 2, 10), settlementDateMillis = dateMillis(2026, 2, 10),
                categoryId = catIncome.id, accountId = account.id
            ),
            TransactionEntity(
                id = "inc-mar", title = "Rec Mar", type = TransactionType.INCOME, status = TransactionStatus.SETTLED,
                plannedAmountCents = 30_000L, effectiveAmountCents = 30_000L,
                competencyDateMillis = dateMillis(2026, 3, 10), settlementDateMillis = dateMillis(2026, 3, 10),
                categoryId = catIncome.id, accountId = account.id
            ),
            TransactionEntity(
                id = "exp-jan", title = "Desp Jan", type = TransactionType.EXPENSE, status = TransactionStatus.SETTLED,
                plannedAmountCents = 8_000L, effectiveAmountCents = 8_000L,
                competencyDateMillis = dateMillis(2026, 1, 15), settlementDateMillis = dateMillis(2026, 1, 15),
                categoryId = catExpense.id, accountId = account.id
            ),
            TransactionEntity(
                id = "exp-fev", title = "Desp Fev", type = TransactionType.EXPENSE, status = TransactionStatus.SETTLED,
                plannedAmountCents = 6_000L, effectiveAmountCents = 6_000L,
                competencyDateMillis = dateMillis(2026, 2, 15), settlementDateMillis = dateMillis(2026, 2, 15),
                categoryId = catExpense.id, accountId = account.id
            ),
            TransactionEntity(
                id = "exp-mar", title = "Desp Mar", type = TransactionType.EXPENSE, status = TransactionStatus.SETTLED,
                plannedAmountCents = 6_000L, effectiveAmountCents = 6_000L,
                competencyDateMillis = dateMillis(2026, 3, 15), settlementDateMillis = dateMillis(2026, 3, 15),
                categoryId = catExpense.id, accountId = account.id
            )
        )

        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = ref),
            regime = ReportRegime.EFFECTIVE
        )
        val report = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(account),
            categories = listOf(catIncome, catExpense),
            transactions = txs,
            filter = filter,
            nowMillis = ref
        )

        val evo = report.evolution
        val annual = report.annualConsolidated

        // Paridade exata entre evolução mensal e consolidado anual (efetivo e previsto)
        assertEquals(33_333L, evo.averageMonthlyIncomeCents)
        assertEquals(6_667L, evo.averageMonthlyExpenseCents)
        assertEquals(26_666L, evo.averageMonthlyNetCents)
        assertEquals(evo.averageMonthlyIncomeCents - evo.averageMonthlyExpenseCents, evo.averageMonthlyNetCents)

        assertEquals(33_333L, annual.averageMonthlyEffectiveIncomeCents)
        assertEquals(6_667L, annual.averageMonthlyEffectiveExpenseCents)
        assertEquals(26_666L, annual.averageMonthlyEffectiveNetCents)
        assertEquals(annual.averageMonthlyEffectiveIncomeCents - annual.averageMonthlyEffectiveExpenseCents, annual.averageMonthlyEffectiveNetCents)
        assertEquals(evo.averageMonthlyNetCents, annual.averageMonthlyNetFor(ReportRegime.EFFECTIVE))

        assertEquals(33_333L, annual.averageMonthlyPlannedIncomeCents)
        assertEquals(6_667L, annual.averageMonthlyPlannedExpenseCents)
        assertEquals(26_666L, annual.averageMonthlyPlannedNetCents)
        assertEquals(annual.averageMonthlyPlannedIncomeCents - annual.averageMonthlyPlannedExpenseCents, annual.averageMonthlyPlannedNetCents)

        val ctx = ReportExportContext(
            report = report,
            accounts = listOf(account),
            categories = listOf(catIncome, catExpense),
            transactions = txs,
            generatedAtMillis = ref
        )
        // CSV Evolução & CSV Anual
        val evoCsv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.MONTHLY_EVOLUTION).content
        assertTrue(evoCsv.contains(";333,33;66,67;266,66;"))

        val annualCsv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.ANNUAL_CONSOLIDATED).content
        assertTrue(annualCsv.contains("2026;MEDIA_MENSAL;Média Real (3 mês(es) ativo(s));333,33;66,67;266,66;"))

        // PDF Evolução & PDF Anual
        val evoPdfText = extractPdfText(ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.EVOLUTION)))
        assertTrue(evoPdfText.contains("MÉDIA RESULTADO|${CurrencyFormatter.formatCents(26_666L, true)}"))

        val annualPdfText = extractPdfText(ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.ANNUAL_CONSOLIDATED)))
        assertTrue(annualPdfText.contains("MÉDIA MENSAL REAL|${CurrencyFormatter.formatCents(26_666L, true)}"))
    }

    @Test
    fun div12_wrapperComputeAdvancedReportAcceptsOptionalVehicleEventsAndReimbursements() {
        val ref = dateMillis(2026, 4, 15)
        val reqDate = dateMillis(2026, 4, 8)
        val vehicle = VehicleEntity(id = "veh-2c", name = "HB20 Work", plate = "DEF-4G56", reimbursementRatePerKmCents = 150L)
        val ev = VehicleEventEntity(
            id = "ev-2c",
            vehicleId = vehicle.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Visita cliente Santos",
            distanceKm = 140.0,
            totalAmountCents = 21_000L,
            eventDateMillis = dateMillis(2026, 4, 6)
        )
        val reimb = ReimbursementEntity(
            id = "reimb-2c",
            vehicleId = vehicle.id,
            vehicleEventId = ev.id,
            description = "KM Santos",
            distanceKm = 140.0,
            ratePerKmCents = 150L,
            amountDueCents = 21_000L,
            amountRequestedCents = 21_000L,
            amountReceivedCents = 0L,
            status = ReimbursementStatus.REQUESTED
        )
        val audit = AuditLogEntity(
            entityType = "REIMBURSEMENT",
            entityId = reimb.id,
            action = "REQUEST",
            summary = "Solicitado",
            timestampMillis = reqDate
        )

        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = ref),
            regime = ReportRegime.EFFECTIVE
        )

        val report = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(account),
            categories = listOf(catIncome, catExpense),
            transactions = emptyList(),
            filter = filter,
            nowMillis = ref,
            vehicleEvents = listOf(ev),
            reimbursements = listOf(reimb),
            vehicles = listOf(vehicle),
            auditLogs = listOf(audit)
        )

        val vr = report.vehicleReconciliation
        assertEquals(21_000L, vr.vehicleBreakdown.workCents)
        assertEquals(21_000L, vr.requestedCents)
        assertEquals(21_000L, vr.netPendingCents)
        assertEquals(1, vr.items.size)
        assertEquals(reqDate, vr.items.single().requestDateMillis)
        assertEquals("HB20 Work (DEF-4G56)", vr.items.single().vehicleLabel)
    }

    @Test
    fun div12_wrapperComputeAdvancedReportPreservesBackwardsCompatibilityWhenOptionalParamsOmitted() {
        val ref = dateMillis(2026, 4, 15)
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = ref),
            regime = ReportRegime.EFFECTIVE
        )
        // Chamada legada (4 parâmetros posicionais — sem vehicleEvents, reimbursements, periods, etc.)
        val legacyPositional = FinancialRulesEngine.computeAdvancedReport(
            listOf(account),
            listOf(catIncome, catExpense),
            emptyList(),
            filter
        )
        assertEquals(0L, legacyPositional.vehicleReconciliation.netPendingCents)
        assertTrue(legacyPositional.vehicleReconciliation.items.isEmpty())
        assertTrue(legacyPositional.vehicleReconciliation.weeklyCycles.isEmpty())

        // Chamada legada com nowMillis e periods apenas
        val legacyWithPeriods = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(account),
            categories = listOf(catIncome, catExpense),
            transactions = emptyList(),
            filter = filter,
            nowMillis = ref,
            periods = listOf(FinancialPeriodEntity("2026-04", PeriodStatus.OPEN))
        )
        assertEquals(0L, legacyWithPeriods.dre.effectiveNetCents)
        assertEquals(0L, legacyWithPeriods.vehicleReconciliation.totalAccountsReceivableCents)
    }
}
