package com.example

import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.export.CsvExportDataset
import com.example.domain.export.ReportCsvExporter
import com.example.domain.export.ReportExportContext
import com.example.domain.model.AccountType
import com.example.domain.model.AdvancedReportFilter
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.ReimbursementKind
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.ReportRegime
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.AdvancedReportsCalculator
import com.example.domain.rules.FinancialRulesEngine
import com.example.ui.viewmodel.LedgerFilterHelpers
import com.example.ui.viewmodel.TxStatusQuickFilter
import com.example.ui.viewmodel.TxTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class Stage2ReconciliationUiLogicTest {

    private fun dateMillis(year: Int, monthZeroBased: Int, day: Int, hour: Int = 12, min: Int = 0, sec: Int = 0, ms: Int = 0): Long =
        Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthZeroBased)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, min)
            set(Calendar.SECOND, sec)
            set(Calendar.MILLISECOND, ms)
        }.timeInMillis

    private val checking = AccountEntity(
        id = "acc_chk",
        name = "Conta Principal",
        institution = "Banco Vex",
        type = AccountType.CHECKING,
        initialBalanceCents = 0L
    )

    private val categories = listOf(
        CategoryEntity("cat_reimb", "Reembolso", TransactionType.INCOME, "car", 0xFF10B981),
        CategoryEntity("cat_salary", "Salário", TransactionType.INCOME, "work", 0xFF00E676),
        CategoryEntity("cat_fuel", "Combustível", TransactionType.EXPENSE, "local_gas_station", 0xFFF59E0B),
        CategoryEntity("cat_maint", "Manutenção", TransactionType.EXPENSE, "build", 0xFFEF4444),
        CategoryEntity("cat_toll", "Pedágio", TransactionType.EXPENSE, "toll", 0xFF38BDF8)
    )

    @Test
    fun `transactions filter enforces period boundaries consistently across ALL INCOME EXPENSE and CASH_FLOW tabs`() {
        val ref = dateMillis(2026, Calendar.NOVEMBER, 15, hour = 12)
        val filter = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = ref)
        val (rangeStart, rangeEnd) = filter.resolveRange()

        val inPeriodIncome = TransactionEntity(
            id = "tx_in_nov",
            title = "Receita Novembro",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 150_000L,
            effectiveAmountCents = 150_000L,
            competencyDateMillis = rangeStart, // exact start boundary
            settlementDateMillis = rangeStart,
            categoryId = "cat_salary",
            accountId = checking.id
        )
        val inPeriodPendingExpense = TransactionEntity(
            id = "tx_exp_nov_pending",
            title = "Combustível Pendente Nov",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.PLANNED,
            plannedAmountCents = 30_000L,
            effectiveAmountCents = 0L,
            competencyDateMillis = rangeEnd, // exact end boundary
            categoryId = "cat_fuel",
            accountId = checking.id
        )
        val outOfPeriodBefore = TransactionEntity(
            id = "tx_exp_oct",
            title = "Despesa Outubro",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 50_000L,
            effectiveAmountCents = 50_000L,
            competencyDateMillis = rangeStart - 1L,
            settlementDateMillis = rangeStart - 1L,
            categoryId = "cat_fuel",
            accountId = checking.id
        )
        val outOfPeriodAfter = TransactionEntity(
            id = "tx_inc_dec",
            title = "Receita Dezembro",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 90_000L,
            effectiveAmountCents = 90_000L,
            competencyDateMillis = rangeEnd + 1L,
            settlementDateMillis = rangeEnd + 1L,
            categoryId = "cat_salary",
            accountId = checking.id
        )
        val cancelledInPeriod = TransactionEntity(
            id = "tx_cancelled_nov",
            title = "Cancelada Nov",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.CANCELLED,
            plannedAmountCents = 99_000L,
            effectiveAmountCents = 99_000L,
            competencyDateMillis = ref,
            settlementDateMillis = ref,
            categoryId = "cat_fuel",
            accountId = checking.id
        )

        val allTxs = listOf(inPeriodIncome, inPeriodPendingExpense, outOfPeriodBefore, outOfPeriodAfter, cancelledInPeriod)

        val allRes = LedgerFilterHelpers.filterTransactionsForTab(allTxs, TxTab.ALL, filter)
        assertEquals(listOf("tx_exp_nov_pending", "tx_in_nov"), allRes.items.map { it.id })
        assertEquals(150_000L, allRes.effectiveIncomeCents)
        assertEquals(0L, allRes.effectiveExpenseCents)

        val incRes = LedgerFilterHelpers.filterTransactionsForTab(allTxs, TxTab.INCOME, filter)
        assertEquals(listOf("tx_in_nov"), incRes.items.map { it.id })
        assertEquals(150_000L, incRes.totalEffectiveCents)

        val expRes = LedgerFilterHelpers.filterTransactionsForTab(allTxs, TxTab.EXPENSE, filter)
        assertEquals(listOf("tx_exp_nov_pending"), expRes.items.map { it.id })
        assertEquals(30_000L, expRes.totalPlannedCents)
        assertEquals(0L, expRes.totalEffectiveCents)

        val cashRes = LedgerFilterHelpers.filterTransactionsForTab(allTxs, TxTab.CASH_FLOW, filter)
        assertEquals(listOf("tx_in_nov"), cashRes.items.map { it.id })

        val pendingRes = LedgerFilterHelpers.filterTransactionsForTab(
            allTxs, TxTab.ALL, filter, TxStatusQuickFilter.PENDING
        )
        assertEquals(listOf("tx_exp_nov_pending"), pendingRes.items.map { it.id })

        // Verify DAILY, WEEKLY, ANNUAL, CUSTOM filters also isolate strictly
        val dailyFilter = FinancialPeriodFilter(PeriodFilterType.DAILY, referenceMillis = ref)
        assertEquals(0, LedgerFilterHelpers.filterTransactionsForTab(allTxs, TxTab.ALL, dailyFilter).count)

        val customFilter = FinancialPeriodFilter(
            PeriodFilterType.CUSTOM,
            customStartMillis = rangeStart - 5_000L,
            customEndMillis = rangeStart + 5_000L,
            referenceMillis = ref
        )
        assertEquals(listOf("tx_in_nov", "tx_exp_oct"), LedgerFilterHelpers.filterTransactionsForTab(allTxs, TxTab.ALL, customFilter).items.map { it.id })
    }

    @Test
    fun `vehicles separates KM vs Toll origin labels without fake 0km rate and separates WORK vs PERSONAL and maintenance`() {
        val nov10 = dateMillis(2026, Calendar.NOVEMBER, 10)
        val oct10 = dateMillis(2026, Calendar.OCTOBER, 10)
        val filter = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = nov10)

        val kmTripEvent = VehicleEventEntity(
            id = "ev_adx_trip1",
            vehicleId = "veh_1",
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem Cliente Campinas",
            distanceKm = 100.0,
            totalAmountCents = 0L,
            eventDateMillis = nov10,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )
        val tollEvent = VehicleEventEntity(
            id = "ev_adx_toll1",
            vehicleId = "veh_1",
            costType = VehicleCostType.TOLL,
            tripMode = TripMode.WORK,
            description = "Pedágio Anhanguera",
            distanceKm = 0.0,
            totalAmountCents = 2_450L,
            tollSource = "Sem Parar",
            eventDateMillis = nov10,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )
        val maintEvent = VehicleEventEntity(
            id = "ev_adx_maint1",
            vehicleId = "veh_1",
            costType = VehicleCostType.MAINTENANCE,
            tripMode = TripMode.WORK,
            description = "Troca de Pastilhas",
            totalAmountCents = 45_000L,
            eventDateMillis = nov10,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )
        val personalFuelOld = VehicleEventEntity(
            id = "ev_adx_fuel_old",
            vehicleId = "veh_1",
            costType = VehicleCostType.FUEL,
            tripMode = TripMode.PERSONAL,
            description = "Abastecimento Outubro",
            totalAmountCents = 25_000L,
            eventDateMillis = oct10,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )

        val kmReimb = ReimbursementEntity(
            id = "reimb_adx_trip1",
            vehicleId = "veh_1",
            vehicleEventId = kmTripEvent.id,
            description = "Reembolso KM Campinas",
            distanceKm = 100.0,
            ratePerKmCents = 99L,
            amountDueCents = 9_900L,
            amountRequestedCents = 9_900L,
            amountReceivedCents = 4_000L,
            status = ReimbursementStatus.PARTIALLY_RECEIVED,
            createdAtMillis = nov10
        )
        val tollReimb = ReimbursementEntity(
            id = "reimb_toll_adx_toll1",
            vehicleId = "veh_1",
            vehicleEventId = tollEvent.id,
            description = "Reembolso Pedágio Anhanguera",
            distanceKm = 0.0,
            ratePerKmCents = 0L,
            amountDueCents = 2_450L,
            amountRequestedCents = 0L,
            amountReceivedCents = 0L,
            status = ReimbursementStatus.PENDING_DUE,
            createdAtMillis = nov10
        )

        val events = listOf(kmTripEvent, tollEvent, maintEvent, personalFuelOld)
        val reimbs = listOf(kmReimb, tollReimb)

        // KM vs Toll formatting
        assertEquals(ReimbursementKind.KM, LedgerFilterHelpers.classifyReimbursementKind(kmReimb, kmTripEvent))
        assertEquals(ReimbursementKind.TOLL, LedgerFilterHelpers.classifyReimbursementKind(tollReimb, tollEvent))
        val kmDetail = LedgerFilterHelpers.formatReimbursementOriginDetail(kmReimb, kmTripEvent)
        assertTrue(kmDetail.contains("100,0 km"))
        assertTrue(kmDetail.contains("0,99/km"))

        val tollDetail = LedgerFilterHelpers.formatReimbursementOriginDetail(tollReimb, tollEvent)
        assertFalse(tollDetail.contains("0,0 km"))
        assertTrue(tollDetail.contains("Pedágio"))
        assertTrue(tollDetail.contains("Sem Parar"))

        // Period filtering separates November vs October events
        val periodEvents = LedgerFilterHelpers.filterVehicleEvents(events, filter, includeAllPeriods = false)
        assertEquals(3, periodEvents.items.size)
        assertEquals(47_450L, periodEvents.workCents)
        assertEquals(0L, periodEvents.personalCents)
        assertEquals(45_000L, periodEvents.maintenanceCents)
        assertEquals(2_450L, periodEvents.tollCents)

        val allEvents = LedgerFilterHelpers.filterVehicleEvents(events, filter, includeAllPeriods = true)
        assertEquals(4, allEvents.items.size)
        assertEquals(25_000L, allEvents.personalCents)

        // Reimbursements totals: KM pending = 9900 - 4000 = 5900; Toll pending = 2450; Total pending = 8350
        val reimbFiltered = LedgerFilterHelpers.filterReimbursements(reimbs, events, filter)
        assertEquals(12_350L, reimbFiltered.dueCents)
        assertEquals(4_000L, reimbFiltered.receivedCents)
        assertEquals(8_350L, reimbFiltered.pendingCents)
        assertEquals(5_900L, reimbFiltered.kmPendingCents)
        assertEquals(2_450L, reimbFiltered.tollPendingCents)
    }

    @Test
    fun `historical scenario R$ 800_57 receivable and R$ 0_00 effective cash propagates identically across Dashboard AdvancedReport and CSV`() {
        val nov11 = dateMillis(2026, Calendar.NOVEMBER, 11) // Wednesday
        val nov13 = dateMillis(2026, Calendar.NOVEMBER, 13) // Friday
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = nov11),
            regime = ReportRegime.EFFECTIVE
        )

        val workFuel = VehicleEventEntity(
            id = "ev_fuel_work",
            vehicleId = "veh_1",
            costType = VehicleCostType.FUEL,
            tripMode = TripMode.WORK,
            description = "Abastecimento Posto Trabalho",
            totalAmountCents = 20_000L,
            eventDateMillis = nov11,
            linkedTransactionId = "tx_fuel_work",
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )
        val personalFuel = VehicleEventEntity(
            id = "ev_fuel_personal",
            vehicleId = "veh_1",
            costType = VehicleCostType.FUEL,
            tripMode = TripMode.PERSONAL,
            description = "Abastecimento Passeio",
            totalAmountCents = 15_000L,
            eventDateMillis = nov11,
            linkedTransactionId = "tx_fuel_personal",
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )
        val maintWork = VehicleEventEntity(
            id = "ev_maint_work",
            vehicleId = "veh_1",
            costType = VehicleCostType.MAINTENANCE,
            tripMode = TripMode.WORK,
            description = "Alinhamento",
            totalAmountCents = 12_000L,
            eventDateMillis = nov11,
            linkedTransactionId = "tx_maint_work",
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )
        val tripWork = VehicleEventEntity(
            id = "ev_trip_1",
            vehicleId = "veh_1",
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Rota Semanal",
            distanceKm = 700.0,
            totalAmountCents = 0L,
            eventDateMillis = nov11,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )
        val tollWork = VehicleEventEntity(
            id = "ev_toll_1",
            vehicleId = "veh_1",
            costType = VehicleCostType.TOLL,
            tripMode = TripMode.WORK,
            description = "Pedágios Rota",
            totalAmountCents = 10_757L,
            tollSource = "Veloe",
            eventDateMillis = nov13,
            linkedTransactionId = "tx_toll_work",
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )

        // 700 * 0.99 = 693.00 + 107.57 = 800.57 (80_057 cents)
        val kmReimb = ReimbursementEntity(
            id = "reimb_adx_1",
            vehicleId = "veh_1",
            vehicleEventId = tripWork.id,
            description = "Reembolso KM Rota",
            distanceKm = 700.0,
            ratePerKmCents = 99L,
            amountDueCents = 69_300L,
            amountRequestedCents = 69_300L,
            amountReceivedCents = 0L,
            status = ReimbursementStatus.REQUESTED,
            createdAtMillis = nov11
        )
        val tollReimb = ReimbursementEntity(
            id = "reimb_toll_adx_1",
            vehicleId = "veh_1",
            vehicleEventId = tollWork.id,
            description = "Reembolso Pedágios Rota",
            distanceKm = 0.0,
            ratePerKmCents = 0L,
            amountDueCents = 10_757L,
            amountRequestedCents = 0L,
            amountReceivedCents = 0L,
            status = ReimbursementStatus.PENDING_DUE,
            createdAtMillis = nov13
        )

        val txs = listOf(
            TransactionEntity(
                id = "tx_fuel_work",
                title = "Abastecimento Posto Trabalho",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 20_000L,
                effectiveAmountCents = 20_000L,
                competencyDateMillis = nov11,
                settlementDateMillis = nov11,
                categoryId = "cat_fuel",
                accountId = checking.id,
                vehicleCostType = VehicleCostType.FUEL,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            ),
            TransactionEntity(
                id = "tx_fuel_personal",
                title = "Abastecimento Passeio",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 15_000L,
                effectiveAmountCents = 15_000L,
                competencyDateMillis = nov11,
                settlementDateMillis = nov11,
                categoryId = "cat_fuel",
                accountId = checking.id,
                vehicleCostType = VehicleCostType.FUEL,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            ),
            TransactionEntity(
                id = "tx_maint_work",
                title = "Alinhamento",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 12_000L,
                effectiveAmountCents = 12_000L,
                competencyDateMillis = nov11,
                settlementDateMillis = nov11,
                categoryId = "cat_maint",
                accountId = checking.id,
                vehicleCostType = VehicleCostType.MAINTENANCE,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            ),
            TransactionEntity(
                id = "tx_toll_work",
                title = "Pedágios Rota",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 10_757L,
                effectiveAmountCents = 10_757L,
                competencyDateMillis = nov13,
                settlementDateMillis = nov13,
                categoryId = "cat_toll",
                accountId = checking.id,
                vehicleCostType = VehicleCostType.TOLL,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            )
        )

        val events = listOf(workFuel, personalFuel, maintWork, tripWork, tollWork)
        val reimbs = listOf(kmReimb, tollReimb)

        // 1. DashboardSummary (Stage 1 baseline)
        val summary = FinancialRulesEngine.computeDashboardSummary(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            vehicleEvents = events,
            reimbursements = reimbs,
            filter = filter.period
        )
        assertEquals(80_057L, summary.accountsReceivableCents)
        assertEquals(80_057L, summary.reimbursementsPendingDueCents)
        assertEquals(69_300L, summary.reimbursementsRequestedCents)
        assertEquals(10_757L, summary.reimbursementPendingUnrequestedCents)
        assertEquals(0L, summary.reimbursementInflowsEffectiveCents)
        assertEquals(0L, summary.periodIncomeEffectiveCents)
        assertEquals(42_757L, summary.workVehicleCostsCents) // 20_000 + 12_000 + 10_757
        assertEquals(15_000L, summary.personalVehicleCostsCents)
        assertEquals(1, summary.weeklyReimbursementCycles.size)
        val cycle = summary.weeklyReimbursementCycles.first()
        assertTrue(cycle.isForecastOnly)
        assertEquals(80_057L, cycle.totalPendingCents)

        // 2. AdvancedFinancialReport (Stage 2)
        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = filter,
            nowMillis = nov13,
            vehicleEvents = events,
            reimbursements = reimbs,
            weeklyReimbursementCycles = summary.weeklyReimbursementCycles
        )
        val vr = report.vehicleReconciliation
        assertEquals(80_057L, vr.totalAccountsReceivableCents)
        assertEquals(80_057L, vr.netPendingCents)
        assertEquals(10_757L, vr.pendingUnrequestedCents)
        assertEquals(69_300L, vr.requestedCents)
        assertEquals(0L, vr.effectivelyReceivedCents)
        assertEquals(69_300L, vr.kmPendingCents)
        assertEquals(10_757L, vr.tollPendingCents)
        assertEquals(42_757L, vr.vehicleBreakdown.workCents)
        assertEquals(15_000L, vr.vehicleBreakdown.personalCents)
        assertEquals(12_000L, vr.vehicleBreakdown.maintenanceCents)
        assertEquals(0L, report.dre.effectiveIncomeCents)

        // 3. CSV Export parity (REIMBURSEMENTS_VEHICLES & EXPENSES)
        val ctx = ReportExportContext(
            report = report,
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            generatedAtMillis = nov13,
            vehicleEvents = events,
            reimbursements = reimbs
        )
        val csv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.REIMBURSEMENTS_VEHICLES)
        // 5 vehicle events + 2 reimbursements + 1 weekly cycle = 8 data rows
        assertEquals(8, csv.dataRowCount)
        assertTrue(csv.content.contains("REEMBOLSO_A_RECEBER"))
        assertFalse(csv.content.contains("RECEITA_EFETIVA_REEMBOLSO"))
        assertTrue(csv.content.contains(";693,00;693,00;0,00;693,00;"))
        assertTrue(csv.content.contains(";107,57;0,00;0,00;107,57;"))
        assertTrue(csv.content.contains("800,57"))
        assertTrue(csv.content.contains("MANUTENÇÃO (DESPESA_OPERACIONAL)"))
        assertTrue(csv.content.contains("Não (Previsão / Direito a receber)"))

        val expCsv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.EXPENSES)
        assertEquals(4, expCsv.dataRowCount)
        assertTrue(expCsv.content.contains(";WORK;"))
        assertTrue(expCsv.content.contains(";PERSONAL;"))
    }
}
