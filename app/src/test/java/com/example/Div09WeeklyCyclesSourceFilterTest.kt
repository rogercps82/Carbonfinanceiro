package com.example

import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.export.CsvExportDataset
import com.example.domain.export.PdfReportSection
import com.example.domain.export.ReportCsvExporter
import com.example.domain.export.ReportExportContext
import com.example.domain.export.ReportPdfLayoutEngine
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
import com.example.domain.model.CurrencyFormatter
import com.example.domain.rules.AdvancedReportsCalculator
import com.example.domain.rules.FinancialRulesEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * Correção pontual da ressalva DIV-09:
 * Garante que os ciclos semanais de reembolso em VehicleReconciliationReport respeitem
 * exatamente o mesmo filtro de origem (filter.source), período e integridade 1:N de
 * TransactionEntity ativas INCOME que os itens individuais (rows), sem duplicidade e
 * com paridade em UI, CSV e PDF.
 */
class Div09WeeklyCyclesSourceFilterTest {

    private fun dateMillis(year: Int, monthOneBased: Int, day: Int, hour: Int = 12): Long =
        Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthOneBased - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private val accountMain = AccountEntity(
        id = "acc-main",
        name = "Conta Principal",
        institution = "Banco Vex",
        type = AccountType.CHECKING,
        initialBalanceCents = 100_000L
    )

    private val catReimb = CategoryEntity(
        id = "cat-reimb",
        name = "Reembolso Corporativo",
        type = TransactionType.INCOME,
        iconKey = "directions_car",
        colorHex = 0xFF10B981L,
        isVehicleCategory = true
    )

    private val vehicle = VehicleEntity(
        id = "veh-1",
        name = "Corolla Cross",
        plate = "ABC-1D23",
        reimbursementRatePerKmCents = 150L
    )

    private fun extractPdfText(plan: ReportPdfLayoutEngine.PdfDocumentPlan): String = buildString {
        appendLine(plan.reportTitle)
        appendLine(plan.periodLabel)
        plan.pages.forEach { page ->
            page.blocks.forEach { pb ->
                when (val b = pb.block) {
                    is ReportPdfLayoutEngine.PdfBlock.SectionTitle -> {
                        appendLine(b.title)
                        appendLine(b.subtitle)
                    }
                    is ReportPdfLayoutEngine.PdfBlock.KpiRow -> {
                        b.metrics.forEach { appendLine("${it.label}: ${it.value} (${it.detail})") }
                    }
                    is ReportPdfLayoutEngine.PdfBlock.CalloutBox -> {
                        appendLine(b.title)
                        b.bodyLines.forEach { appendLine(it) }
                    }
                    is ReportPdfLayoutEngine.PdfBlock.TableHeader -> {
                        appendLine(b.columns.joinToString(" | ") { it.header })
                    }
                    is ReportPdfLayoutEngine.PdfBlock.TableRow -> {
                        appendLine(b.cells.joinToString(" | "))
                    }
                    else -> Unit
                }
            }
        }
    }

    /**
     * Cenário base compartilhado (Abril/2026):
     * - Semana 1 (06/04–12/04/2026):
     *   - rManualKm (MANUAL, KM): devido 20_000, parcela MANUAL 8_000 + parcela ADX 2_000 (misto)
     *   - rAdxKm (AUTOVEX_ADX, KM): devido 30_000, parcela ADX 15_000 + parcela MANUAL 5_000 (misto)
     *   - rAdxToll (AUTOVEX_ADX, TOLL): devido 6_000, sem recebimento (PENDING_DUE)
     * - Semana 2 (13/04–19/04/2026):
     *   - rManualToll (MANUAL, TOLL): devido 4_500, parcela MANUAL 4_500 (RECEIVED)
     */
    private data class MixedFixture(
        val aprRef: Long,
        val events: List<VehicleEventEntity>,
        val reimbursements: List<ReimbursementEntity>,
        val transactions: List<TransactionEntity>
    )

    private fun buildMixedFixture(): MixedFixture {
        val aprRef = dateMillis(2026, 4, 15)
        val evManualKm = VehicleEventEntity(
            id = "ev-manual-km",
            vehicleId = vehicle.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem Manual S1",
            distanceKm = 133.33,
            totalAmountCents = 20_000L,
            eventDateMillis = dateMillis(2026, 4, 7),
            externalSource = ExternalSourceSystem.MANUAL
        )
        val evAdxKm = VehicleEventEntity(
            id = "ev-adx-km",
            vehicleId = vehicle.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem AUTOVEX S1",
            distanceKm = 200.0,
            totalAmountCents = 30_000L,
            eventDateMillis = dateMillis(2026, 4, 8),
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )
        val evAdxToll = VehicleEventEntity(
            id = "ev-adx-toll",
            vehicleId = vehicle.id,
            costType = VehicleCostType.TOLL,
            tripMode = TripMode.WORK,
            description = "Pedágio AUTOVEX S1",
            tollSource = "Sem Parar",
            totalAmountCents = 6_000L,
            eventDateMillis = dateMillis(2026, 4, 9),
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )
        val evManualToll = VehicleEventEntity(
            id = "ev-manual-toll",
            vehicleId = vehicle.id,
            costType = VehicleCostType.TOLL,
            tripMode = TripMode.WORK,
            description = "Pedágio Manual S2",
            tollSource = "Veloe",
            totalAmountCents = 4_500L,
            eventDateMillis = dateMillis(2026, 4, 15),
            externalSource = ExternalSourceSystem.MANUAL
        )

        val rManualKm = ReimbursementEntity(
            id = "reimb-manual-km",
            vehicleId = vehicle.id,
            vehicleEventId = evManualKm.id,
            description = "KM Manual S1",
            distanceKm = 133.33,
            ratePerKmCents = 150L,
            amountDueCents = 20_000L,
            amountRequestedCents = 20_000L,
            amountReceivedCents = 10_000L,
            status = ReimbursementStatus.PARTIALLY_RECEIVED,
            linkedCashFlowTransactionId = "tx-m-km-2-adx"
        )
        val rAdxKm = ReimbursementEntity(
            id = "reimb_km_adx_1",
            vehicleId = vehicle.id,
            vehicleEventId = evAdxKm.id,
            description = "KM ADX S1",
            distanceKm = 200.0,
            ratePerKmCents = 150L,
            amountDueCents = 30_000L,
            amountRequestedCents = 30_000L,
            amountReceivedCents = 20_000L,
            status = ReimbursementStatus.PARTIALLY_RECEIVED,
            linkedCashFlowTransactionId = "tx-adx-km-2-man"
        )
        val rAdxToll = ReimbursementEntity(
            id = "reimb_toll_adx_1",
            vehicleId = vehicle.id,
            vehicleEventId = evAdxToll.id,
            description = "Pedágio ADX S1",
            distanceKm = 0.0,
            ratePerKmCents = 0L,
            amountDueCents = 6_000L,
            amountRequestedCents = 0L,
            amountReceivedCents = 0L,
            status = ReimbursementStatus.PENDING_DUE
        )
        val rManualToll = ReimbursementEntity(
            id = "reimb-manual-toll",
            vehicleId = vehicle.id,
            vehicleEventId = evManualToll.id,
            description = "Pedágio Manual S2",
            distanceKm = 0.0,
            ratePerKmCents = 0L,
            amountDueCents = 4_500L,
            amountRequestedCents = 4_500L,
            amountReceivedCents = 4_500L,
            status = ReimbursementStatus.RECEIVED,
            linkedCashFlowTransactionId = "tx-m-toll-1"
        )

        val txs = listOf(
            TransactionEntity(
                id = "tx-m-km-1",
                title = "Parcela Manual KM S1",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 8_000L,
                effectiveAmountCents = 8_000L,
                competencyDateMillis = dateMillis(2026, 4, 10),
                settlementDateMillis = dateMillis(2026, 4, 10),
                categoryId = catReimb.id,
                accountId = accountMain.id,
                reimbursementId = rManualKm.id,
                externalSource = ExternalSourceSystem.MANUAL
            ),
            TransactionEntity(
                id = "tx-m-km-2-adx",
                title = "Parcela ADX em Reembolso Manual",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 2_000L,
                effectiveAmountCents = 2_000L,
                competencyDateMillis = dateMillis(2026, 4, 11),
                settlementDateMillis = dateMillis(2026, 4, 11),
                categoryId = catReimb.id,
                accountId = accountMain.id,
                reimbursementId = rManualKm.id,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            ),
            TransactionEntity(
                id = "tx-adx-km-1",
                title = "Parcela ADX KM S1",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 15_000L,
                effectiveAmountCents = 15_000L,
                competencyDateMillis = dateMillis(2026, 4, 12),
                settlementDateMillis = dateMillis(2026, 4, 12),
                categoryId = catReimb.id,
                accountId = accountMain.id,
                reimbursementId = rAdxKm.id,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            ),
            TransactionEntity(
                id = "tx-adx-km-2-man",
                title = "Parcela Manual em Reembolso ADX",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 5_000L,
                effectiveAmountCents = 5_000L,
                competencyDateMillis = dateMillis(2026, 4, 13),
                settlementDateMillis = dateMillis(2026, 4, 13),
                categoryId = catReimb.id,
                accountId = accountMain.id,
                reimbursementId = rAdxKm.id,
                externalSource = ExternalSourceSystem.MANUAL
            ),
            TransactionEntity(
                id = "tx-m-toll-1",
                title = "Recebimento Pedágio Manual S2",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 4_500L,
                effectiveAmountCents = 4_500L,
                competencyDateMillis = dateMillis(2026, 4, 17),
                settlementDateMillis = dateMillis(2026, 4, 17),
                categoryId = catReimb.id,
                accountId = accountMain.id,
                reimbursementId = rManualToll.id,
                externalSource = ExternalSourceSystem.MANUAL
            )
        )

        return MixedFixture(
            aprRef = aprRef,
            events = listOf(evManualKm, evAdxKm, evAdxToll, evManualToll),
            reimbursements = listOf(rManualKm, rAdxKm, rAdxToll, rManualToll),
            transactions = txs
        )
    }

    @Test
    fun noSourceFilter_preservesCombinedManualAndAdxWeeklyCycles() {
        val fx = buildMixedFixture()
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = fx.aprRef),
            regime = ReportRegime.EFFECTIVE,
            source = null
        )

        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = fx.transactions,
            filter = filter,
            nowMillis = fx.aprRef,
            vehicleEvents = fx.events,
            reimbursements = fx.reimbursements,
            vehicles = listOf(vehicle)
        )
        val rec = report.vehicleReconciliation

        assertEquals(4, rec.items.size)
        assertEquals(2, rec.weeklyCycles.size)

        // Semana 1: 20_000 + 30_000 + 6_000 = 56_000 devido; 10_000 + 20_000 = 30_000 recebido; 26_000 pendente
        val week1 = rec.weeklyCycles[0]
        assertEquals(3, week1.itemCount)
        assertEquals(56_000L, week1.totalDueCents)
        assertEquals(30_000L, week1.totalReceivedCents)
        assertEquals(26_000L, week1.totalPendingCents)
        assertEquals(20_000L, week1.kmPendingCents)
        assertEquals(6_000L, week1.tollPendingCents)

        // Semana 2: 4_500 devido; 4_500 recebido; 0 pendente
        val week2 = rec.weeklyCycles[1]
        assertEquals(1, week2.itemCount)
        assertEquals(4_500L, week2.totalDueCents)
        assertEquals(4_500L, week2.totalReceivedCents)
        assertEquals(0L, week2.totalPendingCents)
    }

    @Test
    fun manualSourceFilter_includesOnlyManualReimbursementsAndManualReceipts() {
        val fx = buildMixedFixture()
        // Mesmo passando ciclos pré-calculados sem filtro (compatibilidade de assinatura),
        // o filtro MANUAL deve prevalecer tanto nas linhas quanto nos ciclos semanais.
        val unfilteredCycles = FinancialRulesEngine.computeWeeklyReimbursementCycles(fx.reimbursements, fx.events)
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = fx.aprRef),
            regime = ReportRegime.EFFECTIVE,
            source = ExternalSourceSystem.MANUAL
        )

        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = fx.transactions,
            filter = filter,
            nowMillis = fx.aprRef,
            vehicleEvents = fx.events,
            reimbursements = fx.reimbursements,
            weeklyReimbursementCycles = unfilteredCycles,
            vehicles = listOf(vehicle)
        )
        val rec = report.vehicleReconciliation

        // Apenas rManualKm (20_000 devido, apenas 8_000 parcela MANUAL -> 12_000 pendente) e rManualToll (4_500/4_500/0)
        assertEquals(2, rec.items.size)
        assertEquals(2, rec.weeklyCycles.size)

        val week1 = rec.weeklyCycles[0]
        assertEquals(1, week1.itemCount)
        assertEquals(listOf("reimb-manual-km"), week1.reimbursementIds)
        assertEquals(20_000L, week1.totalDueCents)
        assertEquals(8_000L, week1.totalReceivedCents) // exclui parcela ADX de 2_000
        assertEquals(12_000L, week1.totalPendingCents)
        assertEquals(0L, week1.tollDueCents)

        val week2 = rec.weeklyCycles[1]
        assertEquals(1, week2.itemCount)
        assertEquals(listOf("reimb-manual-toll"), week2.reimbursementIds)
        assertEquals(4_500L, week2.totalDueCents)
        assertEquals(4_500L, week2.totalReceivedCents)
        assertEquals(0L, week2.totalPendingCents)
    }

    @Test
    fun autovexAdxSourceFilter_includesOnlyAdxReimbursementsAndAdxReceipts() {
        val fx = buildMixedFixture()
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = fx.aprRef),
            regime = ReportRegime.EFFECTIVE,
            source = ExternalSourceSystem.AUTOVEX_ADX
        )

        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = fx.transactions,
            filter = filter,
            nowMillis = fx.aprRef,
            vehicleEvents = fx.events,
            reimbursements = fx.reimbursements,
            vehicles = listOf(vehicle)
        )
        val rec = report.vehicleReconciliation

        // Apenas Semana 1 (rAdxKm + rAdxToll); Semana 2 (somente Manual) desaparece por completo
        assertEquals(2, rec.items.size)
        assertEquals(1, rec.weeklyCycles.size)

        val week1 = rec.weeklyCycles.single()
        assertEquals(2, week1.itemCount)
        assertEquals(setOf("reimb_km_adx_1", "reimb_toll_adx_1"), week1.reimbursementIds.toSet())
        assertEquals(36_000L, week1.totalDueCents) // 30_000 KM + 6_000 Pedágio
        assertEquals(15_000L, week1.totalReceivedCents) // exclui parcela MANUAL de 5_000
        assertEquals(21_000L, week1.totalPendingCents) // 15_000 KM + 6_000 Pedágio
        assertEquals(15_000L, week1.kmPendingCents)
        assertEquals(6_000L, week1.tollPendingCents)
    }

    @Test
    fun partialReceipts_aggregateOnlyActiveIncomeByReimbursementIdWithoutUsingLinkedPointerOrStaleField() {
        val aprRef = dateMillis(2026, 4, 15)
        val ev = VehicleEventEntity(
            id = "ev-adx-only-manual-pay",
            vehicleId = vehicle.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem ADX paga manualmente",
            distanceKm = 100.0,
            totalAmountCents = 15_000L,
            eventDateMillis = dateMillis(2026, 4, 8),
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )
        // linkedCashFlowTransactionId aponta para tx-manual-1 e amountReceivedCents = 9_000 (defasado / de outra origem)
        val reimb = ReimbursementEntity(
            id = "reimb_km_adx_99",
            vehicleId = vehicle.id,
            vehicleEventId = ev.id,
            description = "KM ADX pago só manualmente",
            distanceKm = 100.0,
            ratePerKmCents = 150L,
            amountDueCents = 15_000L,
            amountRequestedCents = 15_000L,
            amountReceivedCents = 9_000L,
            status = ReimbursementStatus.PARTIALLY_RECEIVED,
            linkedCashFlowTransactionId = "tx-manual-1"
        )
        val manualTx = TransactionEntity(
            id = "tx-manual-1",
            title = "Pagamento manual parcial",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 6_000L,
            effectiveAmountCents = 6_000L,
            competencyDateMillis = dateMillis(2026, 4, 10),
            settlementDateMillis = dateMillis(2026, 4, 10),
            categoryId = catReimb.id,
            accountId = accountMain.id,
            reimbursementId = reimb.id,
            externalSource = ExternalSourceSystem.MANUAL
        )
        val zeroEffectiveTx = TransactionEntity(
            id = "tx-adx-planned",
            title = "Previsto ADX sem efetivação",
            type = TransactionType.INCOME,
            status = TransactionStatus.PLANNED,
            plannedAmountCents = 9_000L,
            effectiveAmountCents = 0L,
            competencyDateMillis = dateMillis(2026, 4, 12),
            settlementDateMillis = null,
            categoryId = catReimb.id,
            accountId = accountMain.id,
            reimbursementId = reimb.id,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )

        val adxReport = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = listOf(manualTx, zeroEffectiveTx),
            filter = AdvancedReportFilter(
                period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = aprRef),
                regime = ReportRegime.EFFECTIVE,
                source = ExternalSourceSystem.AUTOVEX_ADX
            ),
            nowMillis = aprRef,
            vehicleEvents = listOf(ev),
            reimbursements = listOf(reimb),
            vehicles = listOf(vehicle)
        ).vehicleReconciliation

        // Sob filtro AUTOVEX_ADX, não há INCOME efetiva ADX (> 0): recebido deve ser 0 (nunca vazar 9_000 nem 6_000)
        assertEquals(1, adxReport.items.size)
        assertEquals(0L, adxReport.items.single().amountReceivedCents)
        assertEquals(15_000L, adxReport.items.single().amountPendingCents)

        val cycle = adxReport.weeklyCycles.single()
        assertEquals(0L, cycle.totalReceivedCents)
        assertEquals(15_000L, cycle.totalPendingCents)
        assertTrue(cycle.isForecastOnly)
    }

    @Test
    fun cancelledTransactions_excludedFromWeeklyCyclesAndRowsEvenWithStaleReimbursementField() {
        val aprRef = dateMillis(2026, 4, 15)
        val ev = VehicleEventEntity(
            id = "ev-cancel",
            vehicleId = vehicle.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem com estorno",
            distanceKm = 100.0,
            totalAmountCents = 15_000L,
            eventDateMillis = dateMillis(2026, 4, 8),
            externalSource = ExternalSourceSystem.MANUAL
        )
        // Campo amountReceivedCents propositalmente defasado (15_000), enquanto a única transação está CANCELLED
        val reimb = ReimbursementEntity(
            id = "reimb-cancelled",
            vehicleId = vehicle.id,
            vehicleEventId = ev.id,
            description = "KM com recebimento cancelado",
            distanceKm = 100.0,
            ratePerKmCents = 150L,
            amountDueCents = 15_000L,
            amountRequestedCents = 15_000L,
            amountReceivedCents = 15_000L,
            status = ReimbursementStatus.RECEIVED,
            linkedCashFlowTransactionId = "tx-cancelled"
        )
        val cancelledTx = TransactionEntity(
            id = "tx-cancelled",
            title = "Recebimento estornado",
            type = TransactionType.INCOME,
            status = TransactionStatus.CANCELLED,
            plannedAmountCents = 15_000L,
            effectiveAmountCents = 15_000L,
            competencyDateMillis = dateMillis(2026, 4, 10),
            settlementDateMillis = dateMillis(2026, 4, 10),
            categoryId = catReimb.id,
            accountId = accountMain.id,
            reimbursementId = reimb.id,
            externalSource = ExternalSourceSystem.MANUAL
        )

        listOf(null, ExternalSourceSystem.MANUAL).forEach { source ->
            val rec = AdvancedReportsCalculator.compute(
                accounts = listOf(accountMain),
                categories = listOf(catReimb),
                transactions = listOf(cancelledTx),
                filter = AdvancedReportFilter(
                    period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = aprRef),
                    regime = ReportRegime.EFFECTIVE,
                    source = source
                ),
                nowMillis = aprRef,
                vehicleEvents = listOf(ev),
                reimbursements = listOf(reimb),
                vehicles = listOf(vehicle)
            ).vehicleReconciliation

            assertEquals("source=$source row received", 0L, rec.items.single().amountReceivedCents)
            assertEquals("source=$source row pending", 15_000L, rec.items.single().amountPendingCents)
            assertEquals("source=$source cycle received", 0L, rec.weeklyCycles.single().totalReceivedCents)
            assertEquals("source=$source cycle pending", 15_000L, rec.weeklyCycles.single().totalPendingCents)
            assertEquals("source=$source global open pending", 15_000L, rec.allOpenReimbursementsPendingCents)
        }
    }

    @Test
    fun multiInstallment1ToNReimbursement_sumsExactlyOnceWithoutDuplicatingCycleTotalsOrItemCount() {
        val aprRef = dateMillis(2026, 4, 15)
        val ev = VehicleEventEntity(
            id = "ev-1n",
            vehicleId = vehicle.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem 1:N",
            distanceKm = 200.0,
            totalAmountCents = 30_000L,
            eventDateMillis = dateMillis(2026, 4, 7),
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )
        // linkedCashFlowTransactionId aponta apenas para a última parcela (7_000) e amountReceivedCents está defasado (5_000)
        val reimb = ReimbursementEntity(
            id = "reimb_km_adx_1n",
            vehicleId = vehicle.id,
            vehicleEventId = ev.id,
            description = "KM 1:N com 3 parcelas",
            distanceKm = 200.0,
            ratePerKmCents = 150L,
            amountDueCents = 30_000L,
            amountRequestedCents = 30_000L,
            amountReceivedCents = 5_000L,
            status = ReimbursementStatus.PARTIALLY_RECEIVED,
            linkedCashFlowTransactionId = "tx-1n-3"
        )
        val txs = listOf(
            TransactionEntity(
                id = "tx-1n-1",
                title = "Parcela 1 ADX",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 8_000L,
                effectiveAmountCents = 8_000L,
                competencyDateMillis = dateMillis(2026, 4, 9),
                settlementDateMillis = dateMillis(2026, 4, 9),
                categoryId = catReimb.id,
                accountId = accountMain.id,
                reimbursementId = reimb.id,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            ),
            TransactionEntity(
                id = "tx-1n-2",
                title = "Parcela 2 ADX",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 9_000L,
                effectiveAmountCents = 9_000L,
                competencyDateMillis = dateMillis(2026, 4, 10),
                settlementDateMillis = dateMillis(2026, 4, 10),
                categoryId = catReimb.id,
                accountId = accountMain.id,
                reimbursementId = reimb.id,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            ),
            TransactionEntity(
                id = "tx-1n-3",
                title = "Parcela 3 ADX",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 7_000L,
                effectiveAmountCents = 7_000L,
                competencyDateMillis = dateMillis(2026, 4, 11),
                settlementDateMillis = dateMillis(2026, 4, 11),
                categoryId = catReimb.id,
                accountId = accountMain.id,
                reimbursementId = reimb.id,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            ),
            // Transação EXPENSE vinculada ao mesmo reimbursementId não pode somar como recebimento
            TransactionEntity(
                id = "tx-1n-expense",
                title = "Despesa associada",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 5_000L,
                effectiveAmountCents = 5_000L,
                competencyDateMillis = dateMillis(2026, 4, 7),
                settlementDateMillis = dateMillis(2026, 4, 7),
                categoryId = catReimb.id,
                accountId = accountMain.id,
                reimbursementId = reimb.id,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            )
        )

        val rec = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = txs,
            filter = AdvancedReportFilter(
                period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = aprRef),
                regime = ReportRegime.EFFECTIVE,
                source = ExternalSourceSystem.AUTOVEX_ADX
            ),
            nowMillis = aprRef,
            vehicleEvents = listOf(ev),
            reimbursements = listOf(reimb),
            vehicles = listOf(vehicle)
        ).vehicleReconciliation

        assertEquals(1, rec.items.size)
        assertEquals(3, rec.items.single().receiptInstallmentCount)
        assertEquals(24_000L, rec.items.single().amountReceivedCents) // 8_000 + 9_000 + 7_000
        assertEquals(6_000L, rec.items.single().amountPendingCents)

        assertEquals(1, rec.weeklyCycles.size)
        val cycle = rec.weeklyCycles.single()
        assertEquals(1, cycle.itemCount) // sem duplicação de contagem
        assertEquals(30_000L, cycle.totalDueCents)
        assertEquals(24_000L, cycle.totalReceivedCents)
        assertEquals(6_000L, cycle.totalPendingCents)
    }

    @Test
    fun outOfPeriodCycles_remainExcludedWithAndWithoutSourceFilter() {
        val marEv = VehicleEventEntity(
            id = "ev-mar-adx",
            vehicleId = vehicle.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem Março ADX",
            distanceKm = 100.0,
            totalAmountCents = 15_000L,
            eventDateMillis = dateMillis(2026, 3, 10),
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )
        val marReimb = ReimbursementEntity(
            id = "reimb_km_adx_mar",
            vehicleId = vehicle.id,
            vehicleEventId = marEv.id,
            description = "KM Março ADX",
            distanceKm = 100.0,
            ratePerKmCents = 150L,
            amountDueCents = 15_000L,
            amountRequestedCents = 15_000L,
            amountReceivedCents = 10_000L,
            status = ReimbursementStatus.PARTIALLY_RECEIVED
        )
        val marTx = TransactionEntity(
            id = "tx-mar-adx",
            title = "Recebimento Março",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 10_000L,
            effectiveAmountCents = 10_000L,
            competencyDateMillis = dateMillis(2026, 3, 14),
            settlementDateMillis = dateMillis(2026, 3, 14),
            categoryId = catReimb.id,
            accountId = accountMain.id,
            reimbursementId = marReimb.id,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX
        )

        val aprRef = dateMillis(2026, 4, 15)
        val precomputedCycles = FinancialRulesEngine.computeWeeklyReimbursementCycles(listOf(marReimb), listOf(marEv))

        listOf(null, ExternalSourceSystem.AUTOVEX_ADX, ExternalSourceSystem.MANUAL).forEach { source ->
            val rec = AdvancedReportsCalculator.compute(
                accounts = listOf(accountMain),
                categories = listOf(catReimb),
                transactions = listOf(marTx),
                filter = AdvancedReportFilter(
                    period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = aprRef),
                    regime = ReportRegime.EFFECTIVE,
                    source = source
                ),
                nowMillis = aprRef,
                vehicleEvents = listOf(marEv),
                reimbursements = listOf(marReimb),
                weeklyReimbursementCycles = precomputedCycles,
                vehicles = listOf(vehicle)
            ).vehicleReconciliation

            assertTrue("source=$source items must be empty", rec.items.isEmpty())
            assertTrue("source=$source weeklyCycles must be empty", rec.weeklyCycles.isEmpty())
        }
    }

    @Test
    fun filteredWeeklyCycles_exactMathematicalCoherenceWithIndividualRowsCsvAndPdf() {
        val fx = buildMixedFixture()

        listOf(null, ExternalSourceSystem.MANUAL, ExternalSourceSystem.AUTOVEX_ADX).forEach { source ->
            val filter = AdvancedReportFilter(
                period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = fx.aprRef),
                regime = ReportRegime.EFFECTIVE,
                source = source
            )
            val report = AdvancedReportsCalculator.compute(
                accounts = listOf(accountMain),
                categories = listOf(catReimb),
                transactions = fx.transactions,
                filter = filter,
                nowMillis = fx.aprRef,
                vehicleEvents = fx.events,
                reimbursements = fx.reimbursements,
                vehicles = listOf(vehicle)
            )
            val rec = report.vehicleReconciliation

            assertTrue("source=$source items must not be empty", rec.items.isNotEmpty())
            assertTrue("source=$source weeklyCycles must not be empty", rec.weeklyCycles.isNotEmpty())

            // Invariante matemática exata: soma dos ciclos == soma das linhas individuais filtradas
            assertEquals("source=$source totalDue", rec.items.sumOf { it.amountDueCents }, rec.weeklyCycles.sumOf { it.totalDueCents })
            assertEquals("source=$source totalReceived", rec.items.sumOf { it.amountReceivedCents }, rec.weeklyCycles.sumOf { it.totalReceivedCents })
            assertEquals("source=$source totalPending", rec.items.sumOf { it.amountPendingCents }, rec.weeklyCycles.sumOf { it.totalPendingCents })
            assertEquals("source=$source totalReceived vs KPI", rec.effectivelyReceivedCents, rec.weeklyCycles.sumOf { it.totalReceivedCents })
            assertEquals("source=$source totalPending vs KPI", rec.netPendingCents, rec.weeklyCycles.sumOf { it.totalPendingCents })
            assertEquals(
                "source=$source kmPending",
                rec.items.filter { it.kind == ReimbursementKind.KM }.sumOf { it.amountPendingCents },
                rec.weeklyCycles.sumOf { it.kmPendingCents }
            )
            assertEquals(
                "source=$source tollPending",
                rec.items.filter { it.kind == ReimbursementKind.TOLL }.sumOf { it.amountPendingCents },
                rec.weeklyCycles.sumOf { it.tollPendingCents }
            )
            assertEquals("source=$source itemCount", rec.items.size, rec.weeklyCycles.sumOf { it.itemCount })

            // Paridade com CSV e PDF (consomem diretamente report.vehicleReconciliation.weeklyCycles)
            val ctx = ReportExportContext(
                report = report,
                accounts = listOf(accountMain),
                categories = listOf(catReimb),
                transactions = fx.transactions,
                generatedAtMillis = fx.aprRef,
                vehicleEvents = fx.events,
                reimbursements = fx.reimbursements
            )
            val csv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.REIMBURSEMENTS_VEHICLES)
            val cycleCsvLines = csv.content.lines().filter { it.contains(";CICLO_SEMANAL_REEMBOLSO;") }
            assertEquals("source=$source CSV cycle row count", rec.weeklyCycles.size, cycleCsvLines.size)
            rec.weeklyCycles.forEach { c ->
                val expectedLineMatch = cycleCsvLines.any { line ->
                    line.contains("Semana ${c.weekLabel}") &&
                        line.contains(";${com.example.domain.export.ExportFormatting.formatCsvDecimal(c.totalDueCents)};") &&
                        line.contains(";${com.example.domain.export.ExportFormatting.formatCsvDecimal(c.totalReceivedCents)};") &&
                        line.contains(";${com.example.domain.export.ExportFormatting.formatCsvDecimal(c.totalPendingCents)};")
                }
                assertTrue("source=$source CSV cycle row matches exact totals for ${c.weekLabel}", expectedLineMatch)
            }

            val pdfPlan = ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.REIMBURSEMENTS_VEHICLES))
            val pdfText = extractPdfText(pdfPlan)
            rec.weeklyCycles.forEach { c ->
                assertTrue("source=$source PDF contains cycle label ${c.weekLabel}", pdfText.contains(c.weekLabel))
                assertTrue(
                    "source=$source PDF contains cycle received ${CurrencyFormatter.formatCents(c.totalReceivedCents)}",
                    pdfText.contains(CurrencyFormatter.formatCents(c.totalReceivedCents))
                )
                assertTrue(
                    "source=$source PDF contains cycle pending ${CurrencyFormatter.formatCents(c.totalPendingCents)}",
                    pdfText.contains(CurrencyFormatter.formatCents(c.totalPendingCents))
                )
            }

            if (source == ExternalSourceSystem.AUTOVEX_ADX) {
                // Semana 2 é exclusivamente manual -> nunca deve aparecer no CSV ou PDF filtrado por AUTOVEX_ADX
                assertFalse(csv.content.contains("Pedágio Manual S2"))
                assertFalse(pdfText.contains("13/04"))
            }
        }
    }
}
