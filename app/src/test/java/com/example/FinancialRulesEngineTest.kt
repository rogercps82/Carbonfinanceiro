package com.example

import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.FinancialPeriodEntity
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.model.AccountType
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.PeriodStatus
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.DeduplicationResult
import com.example.domain.rules.FinancialRulesEngine
import com.example.domain.rules.PeriodGuardResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FinancialRulesEngineTest {

    @Test
    fun `work trip generates reimbursement while personal trip yields zero`() {
        val workDue = FinancialRulesEngine.calculateReimbursementDueCents(
            tripMode = TripMode.WORK,
            distanceKm = 120.0,
            ratePerKmCents = 150L
        )
        val personalDue = FinancialRulesEngine.calculateReimbursementDueCents(
            tripMode = TripMode.PERSONAL,
            distanceKm = 120.0,
            ratePerKmCents = 150L
        )
        assertEquals(18_000L, workDue)
        assertEquals(0L, personalDue)
    }

    @Test
    fun `dashboard separates planned vs effective and never double counts reimbursements`() {
        val now = System.currentTimeMillis()
        val acc = AccountEntity(
            id = "acc1",
            name = "Conta Principal",
            institution = "Banco",
            type = AccountType.CHECKING,
            initialBalanceCents = 100_000L // R$ 1.000,00
        )
        val cats = listOf(
            CategoryEntity("cat_inc", "Salário", TransactionType.INCOME, "work", 0xFF00E676),
            CategoryEntity("cat_reimb", "Reembolso", TransactionType.INCOME, "car", 0xFF10B981),
            CategoryEntity("cat_exp", "Moradia", TransactionType.EXPENSE, "home", 0xFFFF4557)
        )
        val txs = listOf(
            // Effective income: R$ 500,00
            TransactionEntity(
                title = "Salário",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 50_000L,
                effectiveAmountCents = 50_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_inc",
                accountId = "acc1"
            ),
            // Planned income (not settled yet): R$ 300,00
            TransactionEntity(
                title = "Freelance Previsto",
                type = TransactionType.INCOME,
                status = TransactionStatus.PLANNED,
                plannedAmountCents = 30_000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = now,
                categoryId = "cat_inc",
                accountId = "acc1"
            ),
            // Received reimbursement cash-flow inflow: R$ 150,00 (linked to reimb_1)
            TransactionEntity(
                title = "Reembolso Viagem",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 15_000L,
                effectiveAmountCents = 15_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_reimb",
                accountId = "acc1",
                reimbursementId = "reimb_1"
            ),
            // Effective expense: R$ 200,00
            TransactionEntity(
                title = "Aluguel",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 20_000L,
                effectiveAmountCents = 20_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_exp",
                accountId = "acc1"
            )
        )
        val reimbs = listOf(
            ReimbursementEntity(
                id = "reimb_1",
                vehicleId = "v1",
                vehicleEventId = "ev1",
                description = "Viagem Trabalho",
                distanceKm = 100.0,
                ratePerKmCents = 150L,
                amountDueCents = 15_000L,
                amountRequestedCents = 15_000L,
                amountReceivedCents = 15_000L,
                status = ReimbursementStatus.RECEIVED,
                linkedCashFlowTransactionId = txs[2].id
            )
        )

        val summary = FinancialRulesEngine.computeDashboardSummary(
            accounts = listOf(acc),
            categories = cats,
            transactions = txs,
            vehicleEvents = emptyList(),
            reimbursements = reimbs,
            filter = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = now)
        )

        // Initial 1000 + 500 + 150 (reimb counted ONCE) - 200 = 1450 (145_000 cents)
        assertEquals(145_000L, summary.totalAvailableBalanceCents)
        // Effective inflows: 500 + 150 = 650 (65_000 cents), NOT 800
        assertEquals(65_000L, summary.periodIncomeEffectiveCents)
        assertEquals(15_000L, summary.reimbursementInflowsEffectiveCents)
        // Planned inflows: 500 + 300 + 150 = 950 (95_000 cents)
        assertEquals(95_000L, summary.periodIncomePlannedCents)
        // Accounts receivable: only the 300 planned income
        assertEquals(30_000L, summary.accountsReceivableCents)
        // Pending reimbursements: 0 (fully received)
        assertEquals(0L, summary.reimbursementsPendingDueCents)
    }

    @Test
    fun `closed period blocks silent writes and requires manual resolution`() {
        val now = System.currentTimeMillis()
        val key = CurrencyFormatter.formatMonthKey(now)
        val periods = listOf(FinancialPeriodEntity(periodKey = key, status = PeriodStatus.CLOSED))

        val blocked = FinancialRulesEngine.checkPeriodProtection(now, periods, manualOverrideApproved = false)
        assertTrue(blocked is PeriodGuardResult.RequiresManualResolution)

        val allowedAfterOverride = FinancialRulesEngine.checkPeriodProtection(now, periods, manualOverrideApproved = true)
        assertEquals(PeriodGuardResult.Allowed, allowedAfterOverride)
    }

    @Test
    fun `maintenance and toll anti-duplication detects repeated imports and legacy overlap`() {
        val now = System.currentTimeMillis()
        val existing = listOf(
            VehicleEventEntity(
                id = "ev_maint_1",
                vehicleId = "v1",
                costType = VehicleCostType.MAINTENANCE,
                description = "Troca de óleo",
                totalAmountCents = 45_000L,
                eventDateMillis = now,
                externalRecordId = "AVX-MNT-99"
            )
        )

        val duplicateImport = VehicleEventEntity(
            vehicleId = "v1",
            costType = VehicleCostType.MAINTENANCE,
            description = "Troca de óleo (reimport)",
            totalAmountCents = 45_000L,
            eventDateMillis = now,
            externalRecordId = "AVX-MNT-99"
        )
        assertTrue(
            FinancialRulesEngine.checkVehicleEventDuplicate(duplicateImport, existing) is DeduplicationResult.DuplicateDetected
        )

        val legacyOverlap = VehicleEventEntity(
            vehicleId = "v1",
            costType = VehicleCostType.MAINTENANCE,
            description = "Histórico legado",
            totalAmountCents = 45_000L,
            eventDateMillis = now,
            isLegacyAggregated = true
        )
        assertTrue(
            FinancialRulesEngine.checkVehicleEventDuplicate(legacyOverlap, existing) is DeduplicationResult.DuplicateDetected
        )
    }

    @Test
    fun `financial health analysis reports standby when empty and computes valid score with data`() {
        val emptySummary = FinancialRulesEngine.computeDashboardSummary(
            accounts = emptyList(),
            categories = emptyList(),
            transactions = emptyList(),
            vehicleEvents = emptyList(),
            reimbursements = emptyList(),
            filter = FinancialPeriodFilter()
        )
        val emptyAnalysis = FinancialRulesEngine.computeFinancialHealthAnalysis(
            summary = emptySummary,
            accounts = emptyList(),
            transactions = emptyList(),
            reimbursements = emptyList()
        )
        assertEquals(false, emptyAnalysis.hasSufficientData)
        assertEquals(0, emptyAnalysis.score)

        val now = System.currentTimeMillis()
        val acc = AccountEntity(
            id = "acc1",
            name = "Conta",
            institution = "Banco",
            type = AccountType.CHECKING,
            initialBalanceCents = 500_000L
        )
        val txs = listOf(
            TransactionEntity(
                title = "Receita",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 1_000_000L,
                effectiveAmountCents = 1_000_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_inc",
                accountId = "acc1"
            ),
            TransactionEntity(
                title = "Despesa",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 400_000L,
                effectiveAmountCents = 400_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_exp",
                accountId = "acc1"
            )
        )
        val summary = FinancialRulesEngine.computeDashboardSummary(
            accounts = listOf(acc),
            categories = listOf(CategoryEntity("cat_exp", "Moradia", TransactionType.EXPENSE, "home", 0xFFFF4557)),
            transactions = txs,
            vehicleEvents = emptyList(),
            reimbursements = emptyList(),
            filter = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = now)
        )
        val analysis = FinancialRulesEngine.computeFinancialHealthAnalysis(
            summary = summary,
            accounts = listOf(acc),
            transactions = txs,
            reimbursements = emptyList()
        )
        assertTrue(analysis.hasSufficientData)
        assertTrue(analysis.score in 80..100)
        assertEquals(4, analysis.pillars.size)
        assertEquals("COMPROMETIMENTO", analysis.pillars[3].title)
        assertTrue(analysis.recommendations.isNotEmpty())
    }

    @Test
    fun `categories and monthly evolution strictly separate effective cash from planned and partial amounts`() {
        val now = System.currentTimeMillis()
        val acc = AccountEntity(
            id = "acc_chk",
            name = "Conta Corrente",
            institution = "Banco",
            type = AccountType.CHECKING,
            initialBalanceCents = 500_000L
        )
        val cats = listOf(
            CategoryEntity("cat_inc", "Salário", TransactionType.INCOME, "work", 0xFF00E676),
            CategoryEntity("cat_housing", "Moradia", TransactionType.EXPENSE, "home", 0xFFFF4557),
            CategoryEntity("cat_health", "Saúde", TransactionType.EXPENSE, "favorite", 0xFF38BDF8)
        )
        val txs = listOf(
            // Partially settled income: planned 400_000, effective 150_000
            TransactionEntity(
                title = "Consultoria",
                type = TransactionType.INCOME,
                status = TransactionStatus.PARTIALLY_SETTLED,
                plannedAmountCents = 400_000L,
                effectiveAmountCents = 150_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_inc",
                accountId = "acc_chk"
            ),
            // Planned-only income: planned 200_000, effective 0
            TransactionEntity(
                title = "Bônus Previsto",
                type = TransactionType.INCOME,
                status = TransactionStatus.PLANNED,
                plannedAmountCents = 200_000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = now,
                categoryId = "cat_inc",
                accountId = "acc_chk"
            ),
            // Partially settled expense: planned 100_000, effective 40_000
            TransactionEntity(
                title = "Condomínio Parcial",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.PARTIALLY_SETTLED,
                plannedAmountCents = 100_000L,
                effectiveAmountCents = 40_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_housing",
                accountId = "acc_chk"
            ),
            // Unpaid DUE expense: planned 89_000, effective 0
            TransactionEntity(
                title = "Plano de Saúde",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.DUE,
                plannedAmountCents = 89_000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = now,
                dueDateMillis = now,
                categoryId = "cat_health",
                accountId = "acc_chk"
            )
        )

        val filter = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = now)
        val summary = FinancialRulesEngine.computeDashboardSummary(
            accounts = listOf(acc),
            categories = cats,
            transactions = txs,
            vehicleEvents = emptyList(),
            reimbursements = emptyList(),
            filter = filter
        )

        // Effective category breakdown must match periodExpenseEffectiveCents 1:1 (40_000 only, no DUE leak)
        assertEquals(40_000L, summary.periodExpenseEffectiveCents)
        assertEquals(40_000L, summary.expensesByCategory.sumOf { it.amountCents })
        assertEquals(1, summary.expensesByCategory.size)
        assertEquals("cat_housing", summary.expensesByCategory.first().categoryId)

        // Planned category breakdown must match periodExpensePlannedCents 1:1 (100_000 + 89_000 = 189_000)
        assertEquals(189_000L, summary.periodExpensePlannedCents)
        assertEquals(189_000L, summary.plannedExpensesByCategory.sumOf { it.amountCents })
        assertEquals(2, summary.plannedExpensesByCategory.size)

        // Drill-down list matches effective category item count 1:1
        val drillDownEffective = FinancialRulesEngine.getExpensesForCategoryInPeriod(txs, "cat_housing", filter)
        assertEquals(1, drillDownEffective.size)
        val drillDownUnpaid = FinancialRulesEngine.getExpensesForCategoryInPeriod(txs, "cat_health", filter)
        assertEquals(0, drillDownUnpaid.size)

        // Current month point in monthlyEvolution strictly separates effective vs planned
        val currentMonthKey = CurrencyFormatter.formatMonthKey(now)
        val currentPoint = summary.monthlyEvolution.first { it.monthKey == currentMonthKey }
        assertEquals(150_000L, currentPoint.incomeCents)
        assertEquals(40_000L, currentPoint.expenseCents)
        assertEquals(110_000L, currentPoint.netCents)
        assertEquals(600_000L, currentPoint.plannedIncomeCents)
        assertEquals(189_000L, currentPoint.plannedExpenseCents)
    }

    @Test
    fun `credit card bill payment transfer reduces open invoice without double counting expenses or distorting cash flow`() {
        val now = System.currentTimeMillis()
        val checking = AccountEntity(
            id = "acc_chk",
            name = "Conta Corrente",
            institution = "Banco",
            type = AccountType.CHECKING,
            initialBalanceCents = 1_000_000L // R$ 10.000,00
        )
        val savings = AccountEntity(
            id = "acc_sav",
            name = "Reserva",
            institution = "Banco",
            type = AccountType.SAVINGS,
            initialBalanceCents = 200_000L // R$ 2.000,00
        )
        val card = AccountEntity(
            id = "acc_card",
            name = "Cartão Black",
            institution = "Banco",
            type = AccountType.CREDIT_CARD,
            initialBalanceCents = 0L,
            creditLimitCents = 500_000L
        )

        val txs = listOf(
            // Card purchase R$ 1.200,00 (does not leave liquid cash immediately)
            TransactionEntity(
                title = "Compra Cartão",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 120_000L,
                effectiveAmountCents = 120_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_exp_food",
                accountId = "acc_card"
            ),
            // Card refund R$ 200,00
            TransactionEntity(
                title = "Estorno Cartão",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 20_000L,
                effectiveAmountCents = 20_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_inc_services",
                accountId = "acc_card"
            ),
            // Partial bill payment via TRANSFER Checking -> Card: R$ 600,00
            TransactionEntity(
                title = "Pagamento Fatura",
                type = TransactionType.TRANSFER,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 60_000L,
                effectiveAmountCents = 60_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_trf_internal",
                accountId = "acc_chk",
                destinationAccountId = "acc_card"
            ),
            // Internal liquid transfer Checking -> Savings: R$ 100,00 (must net to 0 on total liquid cash)
            TransactionEntity(
                title = "Aporte Reserva",
                type = TransactionType.TRANSFER,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 10_000L,
                effectiveAmountCents = 10_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_trf_internal",
                accountId = "acc_chk",
                destinationAccountId = "acc_sav"
            )
        )

        // Open card invoice = 120_000 - 60_000 (bill payment) - 20_000 (refund) = 40_000
        assertEquals(40_000L, FinancialRulesEngine.computeAccountBalanceCents(card, txs))

        val summary = FinancialRulesEngine.computeDashboardSummary(
            accounts = listOf(checking, savings, card),
            categories = emptyList(),
            transactions = txs,
            vehicleEvents = emptyList(),
            reimbursements = emptyList(),
            filter = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = now)
        )

        // Total liquid balance = 1_000_000 + 200_000 - 60_000 (card payment) = 1_140_000
        assertEquals(1_140_000L, summary.totalAvailableBalanceCents)
        // Expense counted ONCE (card purchase 120_000), transfer never duplicated as expense
        assertEquals(120_000L, summary.periodExpenseEffectiveCents)

        // Cash flow timeline opening balance = 1_200_000 (NOT inflated by 120_000 card purchase!)
        val initialPoint = summary.cashFlowTimeline[0]
        val effectivePoint = summary.cashFlowTimeline[1]
        assertEquals(1_200_000L, initialPoint.closingBalanceCents)
        assertEquals(0L, effectivePoint.inflowsCents)
        assertEquals(60_000L, effectivePoint.outflowsCents)
        assertEquals(1_140_000L, effectivePoint.closingBalanceCents)
    }

    @Test
    fun `cash flow timeline reconstructs historical opening balance for past period and scopes projections`() {
        val cal = java.util.Calendar.getInstance()
        cal.set(2026, java.util.Calendar.MARCH, 15, 12, 0, 0)
        val marchMillis = cal.timeInMillis
        cal.set(2026, java.util.Calendar.APRIL, 15, 12, 0, 0)
        val aprilMillis = cal.timeInMillis
        cal.set(2026, java.util.Calendar.MAY, 15, 12, 0, 0)
        val mayMillis = cal.timeInMillis

        val acc = AccountEntity(
            id = "acc1",
            name = "Conta",
            institution = "Banco",
            type = AccountType.CHECKING,
            initialBalanceCents = 100_000L
        )
        val txs = listOf(
            // March: +50_000 settled
            TransactionEntity(
                title = "Receita Março",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 50_000L,
                effectiveAmountCents = 50_000L,
                competencyDateMillis = marchMillis,
                settlementDateMillis = marchMillis,
                categoryId = "cat_inc",
                accountId = "acc1"
            ),
            // April: -20_000 settled + 10_000 DUE payable
            TransactionEntity(
                title = "Despesa Abril",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 20_000L,
                effectiveAmountCents = 20_000L,
                competencyDateMillis = aprilMillis,
                settlementDateMillis = aprilMillis,
                categoryId = "cat_exp",
                accountId = "acc1"
            ),
            TransactionEntity(
                title = "Conta Abril Aberta",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.DUE,
                plannedAmountCents = 10_000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = aprilMillis,
                dueDateMillis = aprilMillis,
                categoryId = "cat_exp",
                accountId = "acc1"
            ),
            // May (future relative to April): +80_000 settled + 30_000 planned expense (must NOT leak into April cash flow)
            TransactionEntity(
                title = "Receita Maio",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 80_000L,
                effectiveAmountCents = 80_000L,
                competencyDateMillis = mayMillis,
                settlementDateMillis = mayMillis,
                categoryId = "cat_inc",
                accountId = "acc1"
            ),
            TransactionEntity(
                title = "Parcela Maio",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.PLANNED,
                plannedAmountCents = 30_000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = mayMillis,
                dueDateMillis = mayMillis,
                categoryId = "cat_exp",
                accountId = "acc1"
            )
        )

        val aprilSummary = FinancialRulesEngine.computeDashboardSummary(
            accounts = listOf(acc),
            categories = emptyList(),
            transactions = txs,
            vehicleEvents = emptyList(),
            reimbursements = emptyList(),
            filter = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = aprilMillis)
        )

        // April opening = 100_000 + 50_000 (March) = 150_000
        assertEquals(150_000L, aprilSummary.cashFlowTimeline[0].closingBalanceCents)
        // April effective closing = 150_000 - 20_000 = 130_000 (unaffected by May's +80_000)
        assertEquals(130_000L, aprilSummary.cashFlowTimeline[1].closingBalanceCents)
        // April projection deducts only April's 10_000 DUE (not May's 30_000) -> 120_000
        assertEquals(120_000L, aprilSummary.cashFlowTimeline[3].closingBalanceCents)
    }

    @Test
    fun `transaction deduplication blocks duplicate externalRecordId and rapid identical submissions`() {
        val now = System.currentTimeMillis()
        val existing = listOf(
            TransactionEntity(
                id = "tx_1",
                title = "Aluguel",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 250_000L,
                effectiveAmountCents = 250_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_exp_housing",
                accountId = "acc1",
                externalRecordId = "EXT-TX-01",
                createdAtMillis = now
            )
        )

        // Duplicate externalRecordId blocked
        val dupExt = existing.first().copy(id = "tx_2", title = "Aluguel Reimportado", createdAtMillis = now + 500_000L)
        assertTrue(FinancialRulesEngine.checkTransactionDuplicate(dupExt, existing) is DeduplicationResult.DuplicateDetected)

        // Rapid identical manual submission within 60s blocked
        val rapidDup = existing.first().copy(id = "tx_3", externalRecordId = null, createdAtMillis = now + 5_000L)
        assertTrue(FinancialRulesEngine.checkTransactionDuplicate(rapidDup, existing) is DeduplicationResult.DuplicateDetected)

        // Distinct legitimate submission after window allowed
        val laterDistinct = existing.first().copy(id = "tx_4", externalRecordId = null, createdAtMillis = now + 120_000L)
        assertEquals(DeduplicationResult.Unique, FinancialRulesEngine.checkTransactionDuplicate(laterDistinct, existing))
    }

    @Test
    fun `accounts receivable combines operational income and pending reimbursements without double counting partial receipts`() {
        val now = System.currentTimeMillis()
        val acc = AccountEntity(
            id = "acc1",
            name = "Conta",
            institution = "Banco",
            type = AccountType.CHECKING,
            initialBalanceCents = 100_000L
        )
        val txs = listOf(
            // Non-reimbursement open PLANNED income: 30_000 open
            TransactionEntity(
                id = "tx_op_1",
                title = "Frete Previsto",
                type = TransactionType.INCOME,
                status = TransactionStatus.PLANNED,
                plannedAmountCents = 30_000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = now,
                categoryId = "cat_inc_services",
                accountId = "acc1"
            ),
            // Non-reimbursement PARTIALLY_SETTLED income: 40_000 planned, 15_000 effective -> 25_000 remaining
            TransactionEntity(
                id = "tx_op_2",
                title = "Serviço Parcial",
                type = TransactionType.INCOME,
                status = TransactionStatus.PARTIALLY_SETTLED,
                plannedAmountCents = 40_000L,
                effectiveAmountCents = 15_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_inc_services",
                accountId = "acc1"
            ),
            // Linked partial reimbursement cash-flow transaction (MUST NOT be counted twice in accountsReceivable!)
            TransactionEntity(
                id = "tx_reimb_part",
                title = "Recebimento Parcial Reembolso KM",
                type = TransactionType.INCOME,
                status = TransactionStatus.PARTIALLY_SETTLED,
                plannedAmountCents = 20_000L,
                effectiveAmountCents = 8_000L,
                competencyDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_inc_reimb",
                accountId = "acc1",
                reimbursementId = "reimb_part"
            )
        )
        val reimbs = listOf(
            ReimbursementEntity(
                id = "reimb_part",
                vehicleId = "v1",
                vehicleEventId = "ev_1",
                description = "KM Parcial",
                distanceKm = 200.0,
                ratePerKmCents = 100L,
                amountDueCents = 20_000L,
                amountRequestedCents = 20_000L,
                amountReceivedCents = 8_000L,
                status = ReimbursementStatus.PARTIALLY_RECEIVED,
                linkedCashFlowTransactionId = "tx_reimb_part"
            )
        )

        val summary = FinancialRulesEngine.computeDashboardSummary(
            accounts = listOf(acc),
            categories = emptyList(),
            transactions = txs,
            vehicleEvents = emptyList(),
            reimbursements = reimbs,
            filter = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = now)
        )

        // Operational open receivables = 30_000 + 25_000 = 55_000
        assertEquals(55_000L, summary.operationalReceivableCents)
        // Net pending reimbursement = 20_000 - 8_000 = 12_000
        assertEquals(12_000L, summary.reimbursementsPendingDueCents)
        // Combined accountsReceivableCents = 55_000 + 12_000 = 67_000 (NOT 79_000!)
        assertEquals(67_000L, summary.accountsReceivableCents)
        // Cash inflows effective = 15_000 + 8_000 = 23_000
        assertEquals(23_000L, summary.periodIncomeEffectiveCents)
        assertEquals(8_000L, summary.reimbursementInflowsEffectiveCents)
    }

    @Test
    fun `weekly reimbursement cycles group Monday to Sunday and project payment on following Friday without inflating cash`() {
        val cal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.MAY, 13, 10, 0, 0) // Wednesday May 13, 2026 (Week: Mon May 11 - Sun May 17, Pay: Fri May 22)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val wedWeek1 = cal.timeInMillis
        val sunWeek1 = (cal.clone() as java.util.Calendar).apply {
            set(2026, java.util.Calendar.MAY, 17, 18, 30, 0)
        }.timeInMillis
        val tueWeek2 = (cal.clone() as java.util.Calendar).apply {
            set(2026, java.util.Calendar.MAY, 19, 9, 0, 0) // Week 2: Mon May 18 - Sun May 24, Pay: Fri May 29
        }.timeInMillis

        val (w1Start, w1End, w1Pay) = FinancialRulesEngine.resolveWeeklyCycleWindow(wedWeek1)
        val payCal = java.util.Calendar.getInstance().apply { timeInMillis = w1Pay }
        assertEquals(java.util.Calendar.FRIDAY, payCal.get(java.util.Calendar.DAY_OF_WEEK))
        assertEquals(22, payCal.get(java.util.Calendar.DAY_OF_MONTH))
        assertTrue(sunWeek1 in w1Start..w1End)

        val events = listOf(
            VehicleEventEntity(id = "ev_km_1", vehicleId = "v1", costType = VehicleCostType.TRIP, tripMode = TripMode.WORK, description = "W1 KM", distanceKm = 100.0, totalAmountCents = 0L, eventDateMillis = wedWeek1),
            VehicleEventEntity(id = "ev_trip_toll_1", vehicleId = "v1", costType = VehicleCostType.TRIP, tripMode = TripMode.WORK, description = "W1 Toll", distanceKm = 0.0, totalAmountCents = 0L, eventDateMillis = sunWeek1),
            VehicleEventEntity(id = "ev_km_2", vehicleId = "v1", costType = VehicleCostType.TRIP, tripMode = TripMode.WORK, description = "W2 KM", distanceKm = 50.0, totalAmountCents = 0L, eventDateMillis = tueWeek2)
        )
        val reimbs = listOf(
            ReimbursementEntity(
                id = "reimb_adx_trip1",
                vehicleId = "v1",
                vehicleEventId = "ev_km_1",
                description = "KM W1",
                distanceKm = 100.0,
                ratePerKmCents = 99L,
                amountDueCents = 9_900L,
                amountRequestedCents = 0L,
                amountReceivedCents = 0L,
                status = ReimbursementStatus.PENDING_DUE
            ),
            ReimbursementEntity(
                id = "reimb_toll_adx_1",
                vehicleId = "v1",
                vehicleEventId = "ev_trip_toll_1",
                description = "Pedágios W1",
                distanceKm = 0.0,
                ratePerKmCents = 0L,
                amountDueCents = 4_500L,
                amountRequestedCents = 4_500L,
                amountReceivedCents = 0L,
                status = ReimbursementStatus.REQUESTED
            ),
            ReimbursementEntity(
                id = "reimb_adx_trip2",
                vehicleId = "v1",
                vehicleEventId = "ev_km_2",
                description = "KM W2",
                distanceKm = 50.0,
                ratePerKmCents = 99L,
                amountDueCents = 4_950L,
                amountRequestedCents = 4_950L,
                amountReceivedCents = 2_000L,
                status = ReimbursementStatus.PARTIALLY_RECEIVED
            )
        )

        val summary = FinancialRulesEngine.computeDashboardSummary(
            accounts = listOf(AccountEntity(id = "acc1", name = "Conta", institution = "Banco", type = AccountType.CHECKING, initialBalanceCents = 0L)),
            categories = emptyList(),
            transactions = emptyList(),
            vehicleEvents = events,
            reimbursements = reimbs,
            filter = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = wedWeek1)
        )

        assertEquals(2, summary.weeklyReimbursementCycles.size)
        val cycle1 = summary.weeklyReimbursementCycles[0]
        assertEquals(9_900L, cycle1.kmDueCents)
        assertEquals(4_500L, cycle1.tollDueCents)
        assertEquals(14_400L, cycle1.totalPendingCents)
        assertEquals(0L, cycle1.totalReceivedCents)
        assertTrue(cycle1.isForecastOnly)

        val cycle2 = summary.weeklyReimbursementCycles[1]
        assertEquals(4_950L, cycle2.kmDueCents)
        assertEquals(2_000L, cycle2.kmReceivedCents)
        assertEquals(2_950L, cycle2.kmPendingCents)
        assertEquals(ReimbursementStatus.PARTIALLY_RECEIVED, cycle2.status)
        assertEquals(false, cycle2.isForecastOnly)

        // Unpaid Friday forecasts never enter effective cash
        assertEquals(0L, summary.periodIncomeEffectiveCents)
    }

    @Test
    fun `vehicle costs separate WORK vs PERSONAL and maintenance is strictly non-reimbursable`() {
        val now = System.currentTimeMillis()
        assertEquals(false, FinancialRulesEngine.isReimbursableVehicleCostType(VehicleCostType.MAINTENANCE))
        assertEquals(true, FinancialRulesEngine.isReimbursableVehicleCostType(VehicleCostType.TRIP))
        assertEquals(true, FinancialRulesEngine.isReimbursableVehicleCostType(VehicleCostType.TOLL))

        val events = listOf(
            VehicleEventEntity(id = "ev1", vehicleId = "v1", costType = VehicleCostType.MAINTENANCE, tripMode = TripMode.WORK, description = "Revisão", totalAmountCents = 50_000L, eventDateMillis = now),
            VehicleEventEntity(id = "ev2", vehicleId = "v1", costType = VehicleCostType.FUEL, tripMode = TripMode.PERSONAL, description = "Gasolina", totalAmountCents = 20_000L, eventDateMillis = now),
            VehicleEventEntity(id = "ev3", vehicleId = "v1", costType = VehicleCostType.TOLL, tripMode = TripMode.WORK, description = "Pedágio", totalAmountCents = 1_500L, eventDateMillis = now)
        )
        val summary = FinancialRulesEngine.computeDashboardSummary(
            accounts = emptyList(),
            categories = emptyList(),
            transactions = emptyList(),
            vehicleEvents = events,
            reimbursements = emptyList(),
            filter = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = now)
        )
        assertEquals(51_500L, summary.workVehicleCostsCents)
        assertEquals(20_000L, summary.personalVehicleCostsCents)
        assertEquals(71_500L, summary.totalVehicleCostsCents)
    }
}
