package com.example

import com.example.data.local.AccountEntity
import com.example.data.local.AuditLogEntity
import com.example.data.local.CategoryEntity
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
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.ReportRegime
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.AdvancedReportsCalculator
import com.example.domain.rules.FinancialRulesEngine
import com.example.ui.components.defaultCsvDatasetForPdfSections
import com.example.ui.screens.ReportTab
import com.example.ui.screens.defaultPdfSectionsForReportTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * Rodada 2B — Veículos, Reembolsos e Conciliação Veicular (DIV-05, DIV-09, DIV-10).
 *
 * Valida:
 * - DIV-05: Mapeamento dedicado da aba Veículos & Reemb. (sem fallback para DRE/Categorias),
 *   pré-seleção CSV, nova seção PDF (11. Veículos & Reembolsos) com resumo, por veículo,
 *   recebimentos parciais e estado vazio limpo.
 * - DIV-09: Fechamento contábil exato (PENDING_DUE + REQUESTED + PARTIALLY_RECEIVED pendente ==
 *   Pendente Líquido Total), recebimentos 1:N (manual + ADX sem dupla contagem e sem depender de
 *   linkedCashFlowTransactionId), separação KM/Pedágio pendentes e ausência de vazamento de ciclos
 *   semanais de outros períodos.
 * - DIV-10: Critério explícito de competência do evento na UI/modelo/CSV/PDF, preservação imutável
 *   da data de solicitação via audit_logs (nunca updatedAtMillis), exibição honesta de "Indisponível"
 *   quando sem origem confiável e preservação integral de FinancialRulesEngine.effectiveDateMillis().
 */
class Round2BVehicleReconciliationTest {

    private fun dateMillis(year: Int, monthOneBased: Int, day: Int, hour: Int = 12): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.YEAR, year)
        cal.set(Calendar.MONTH, monthOneBased - 1)
        cal.set(Calendar.DAY_OF_MONTH, day)
        cal.set(Calendar.HOUR_OF_DAY, hour)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private val accountMain = AccountEntity(
        id = "acc-main",
        name = "Conta Principal",
        institution = "Banco Vex",
        type = AccountType.CHECKING,
        initialBalanceCents = 100_000L
    )

    private val catReimb = CategoryEntity(
        id = "cat-reimb",
        name = "Reembolso Trabalho",
        type = TransactionType.INCOME,
        iconKey = "directions_car",
        colorHex = 0xFF10B981L,
        isVehicleCategory = true
    )

    private val catFuel = CategoryEntity(
        id = "cat-fuel",
        name = "Combustível",
        type = TransactionType.EXPENSE,
        iconKey = "local_gas_station",
        colorHex = 0xFFF59E0BL,
        isVehicleCategory = true
    )

    private val vehicleA = VehicleEntity(
        id = "veh-a",
        name = "Corolla Cross",
        plate = "ABC-1D23",
        reimbursementRatePerKmCents = 150L
    )

    private val vehicleB = VehicleEntity(
        id = "veh-b",
        name = "Strada Work",
        plate = "XYZ-9K88",
        reimbursementRatePerKmCents = 150L
    )

    private fun extractAllPdfText(plan: ReportPdfLayoutEngine.PdfDocumentPlan): String {
        val sb = StringBuilder()
        sb.appendLine(plan.reportTitle)
        sb.appendLine(plan.periodLabel)
        sb.appendLine(plan.fileName)
        plan.pages.forEach { page ->
            page.blocks.forEach { pb ->
                when (val b = pb.block) {
                    is ReportPdfLayoutEngine.PdfBlock.SectionTitle -> {
                        sb.appendLine(b.title)
                        sb.appendLine(b.subtitle)
                    }
                    is ReportPdfLayoutEngine.PdfBlock.KpiRow -> {
                        b.metrics.forEach { m ->
                            sb.appendLine("${m.label} | ${m.value} | ${m.detail}")
                        }
                    }
                    is ReportPdfLayoutEngine.PdfBlock.CalloutBox -> {
                        sb.appendLine(b.title)
                        b.bodyLines.forEach { sb.appendLine(it) }
                    }
                    is ReportPdfLayoutEngine.PdfBlock.TableHeader -> {
                        sb.appendLine(b.columns.joinToString(" | ") { it.header })
                    }
                    is ReportPdfLayoutEngine.PdfBlock.TableRow -> {
                        sb.appendLine(b.cells.joinToString(" | "))
                    }
                    else -> Unit
                }
            }
        }
        return sb.toString()
    }

    // =========================================================================
    // DIV-05 — Mapeamento da aba Veículos & Reembolsos e exportação PDF/CSV
    // =========================================================================

    @Test
    fun div05_vehiclesReimbTabMapsToDedicatedPdfSectionWithoutDreFallback() {
        val sections = defaultPdfSectionsForReportTab(ReportTab.VEHICLES_REIMB)
        assertEquals(listOf(PdfReportSection.REIMBURSEMENTS_VEHICLES), sections)
        assertFalse(sections.contains(PdfReportSection.DRE))
        assertFalse(sections.contains(PdfReportSection.CATEGORIES))

        // Outras abas preservadas intactas
        assertEquals(
            listOf(PdfReportSection.DRE, PdfReportSection.CATEGORIES),
            defaultPdfSectionsForReportTab(ReportTab.DRE_CATEGORIES)
        )
        assertEquals(
            listOf(PdfReportSection.ANNUAL_CONSOLIDATED, PdfReportSection.YEAR_COMPARISON),
            defaultPdfSectionsForReportTab(ReportTab.ANNUAL_YEARLY)
        )
    }

    @Test
    fun div05_exportDialogPreselectsVehiclesCsvDataset() {
        val dataset = defaultCsvDatasetForPdfSections(listOf(PdfReportSection.REIMBURSEMENTS_VEHICLES))
        assertEquals(CsvExportDataset.REIMBURSEMENTS_VEHICLES, dataset)
    }

    @Test
    fun div05_pdfVehicleSectionContainsSummaryPerVehiclePartialReceiptsAndPeriodId() {
        val aprRef = dateMillis(2026, 4, 15)
        val tripDate = dateMillis(2026, 4, 6)
        val reqDate = dateMillis(2026, 4, 8)
        val p1Date = dateMillis(2026, 4, 10)
        val p2Date = dateMillis(2026, 4, 17)

        val evWork = VehicleEventEntity(
            id = "ev-1",
            vehicleId = vehicleA.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem Cliente Campinas",
            distanceKm = 200.0,
            totalAmountCents = 30_000L,
            eventDateMillis = tripDate
        )
        val evPersonal = VehicleEventEntity(
            id = "ev-2",
            vehicleId = vehicleB.id,
            costType = VehicleCostType.FUEL,
            tripMode = TripMode.PERSONAL,
            description = "Abastecimento passeio",
            totalAmountCents = 15_000L,
            eventDateMillis = dateMillis(2026, 4, 7)
        )
        val reimbPartial = ReimbursementEntity(
            id = "reimb-1",
            vehicleId = vehicleA.id,
            vehicleEventId = evWork.id,
            description = "KM Campinas",
            distanceKm = 200.0,
            ratePerKmCents = 150L,
            amountDueCents = 30_000L,
            amountRequestedCents = 30_000L,
            amountReceivedCents = 18_000L,
            status = ReimbursementStatus.PARTIALLY_RECEIVED,
            linkedCashFlowTransactionId = "tx-p2",
            updatedAtMillis = dateMillis(2026, 4, 28)
        )
        val txP1 = TransactionEntity(
            id = "tx-p1",
            title = "Reembolso parcela 1",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 10_000L,
            effectiveAmountCents = 10_000L,
            competencyDateMillis = p1Date,
            settlementDateMillis = p1Date,
            categoryId = catReimb.id,
            accountId = accountMain.id,
            vehicleId = vehicleA.id,
            reimbursementId = reimbPartial.id
        )
        val txP2 = TransactionEntity(
            id = "tx-p2",
            title = "Reembolso parcela 2",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 8_000L,
            effectiveAmountCents = 8_000L,
            competencyDateMillis = p2Date,
            settlementDateMillis = p2Date,
            categoryId = catReimb.id,
            accountId = accountMain.id,
            vehicleId = vehicleA.id,
            reimbursementId = reimbPartial.id
        )
        val auditReq = AuditLogEntity(
            entityType = "REIMBURSEMENT",
            entityId = reimbPartial.id,
            action = "REQUEST",
            summary = "Solicitado",
            timestampMillis = reqDate
        )

        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = aprRef),
            regime = ReportRegime.EFFECTIVE
        )
        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb, catFuel),
            transactions = listOf(txP1, txP2),
            vehicleEvents = listOf(evWork, evPersonal),
            reimbursements = listOf(reimbPartial),
            filter = filter,
            nowMillis = dateMillis(2026, 4, 20),
            vehicles = listOf(vehicleA, vehicleB),
            auditLogs = listOf(auditReq)
        )
        val ctx = ReportExportContext(
            report = report,
            accounts = listOf(accountMain),
            categories = listOf(catReimb, catFuel),
            transactions = listOf(txP1, txP2),
            vehicleEvents = listOf(evWork, evPersonal),
            reimbursements = listOf(reimbPartial),
            vehicles = listOf(vehicleA, vehicleB),
            generatedAtMillis = dateMillis(2026, 4, 20)
        )

        val plan = ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.REIMBURSEMENTS_VEHICLES))
        val text = extractAllPdfText(plan)

        assertTrue(plan.fileName.contains("veiculos_reembolsos"))
        assertEquals(listOf(PdfReportSection.REIMBURSEMENTS_VEHICLES), plan.sectionsIncluded)
        assertTrue(text.contains("11. Veículos (WORK/PERSONAL) & Reembolsos"))
        assertFalse("Seção dedicada não deve cair em fallback de DRE", text.contains("1. DRE"))
        assertTrue("Deve identificar período selecionado", text.contains(ctx.formattedPeriodLabel()))
        assertTrue("Deve incluir conciliação por veículo", text.contains("Corolla Cross (ABC-1D23)"))
        assertTrue("Deve incluir segundo veículo", text.contains("Strada Work (XYZ-9K88)"))
        assertTrue("Deve indicar múltiplas parcelas 1:N", text.contains("(2x)"))
        assertTrue("Deve conter saldo pendente líquido R$ 120,00", text.contains("120,00"))
        assertTrue("Deve conter efetivamente recebido R$ 180,00", text.contains("180,00"))
        assertTrue("Deve conter data original de solicitação da auditoria", text.contains("08/04/2026"))
    }

    @Test
    fun div05_pdfAndCsvEmptyVehiclePeriodExportCleanly() {
        val aprRef = dateMillis(2026, 4, 15)
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = aprRef),
            regime = ReportRegime.EFFECTIVE
        )
        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = emptyList(),
            vehicleEvents = emptyList(),
            reimbursements = emptyList(),
            filter = filter,
            nowMillis = aprRef,
            vehicles = emptyList(),
            auditLogs = emptyList()
        )
        val ctx = ReportExportContext(
            report = report,
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = emptyList(),
            vehicleEvents = emptyList(),
            reimbursements = emptyList(),
            vehicles = emptyList(),
            generatedAtMillis = aprRef
        )

        val csv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.REIMBURSEMENTS_VEHICLES)
        assertEquals(0, csv.dataRowCount)
        assertTrue(csv.content.contains("Nenhum ciclo semanal no período"))
        assertTrue(csv.content.contains("Agrupamento: competência do evento (data da viagem ou ocorrência)"))

        val pdf = ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.REIMBURSEMENTS_VEHICLES))
        val text = extractAllPdfText(pdf)
        assertTrue(pdf.totalPages >= 1)
        assertTrue(text.contains("11. Veículos (WORK/PERSONAL) & Reembolsos"))
        assertTrue(text.contains("Sem Registros Veiculares no Período"))
        assertTrue(text.contains("Nenhum ciclo semanal de reembolso no período selecionado"))
    }

    // =========================================================================
    // DIV-09 — Integridade dos totais, 1:N, KM/Pedágio e isolamento de ciclos
    // =========================================================================

    @Test
    fun div09_reconciliationHandlesAllStatusesWithExactAccountingClosure() {
        val aprRef = dateMillis(2026, 4, 15)

        val ev1 = VehicleEventEntity(
            id = "e1", vehicleId = vehicleA.id, costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK, description = "Viagem 1 (PENDING_DUE)",
            distanceKm = 100.0, totalAmountCents = 15_000L, eventDateMillis = dateMillis(2026, 4, 2)
        )
        val ev2 = VehicleEventEntity(
            id = "e2", vehicleId = vehicleA.id, costType = VehicleCostType.TOLL,
            tripMode = TripMode.WORK, description = "Pedágio 2 (REQUESTED)",
            tollSource = "Sem Parar", totalAmountCents = 4_500L, eventDateMillis = dateMillis(2026, 4, 3)
        )
        val ev3 = VehicleEventEntity(
            id = "e3", vehicleId = vehicleA.id, costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK, description = "Viagem 3 (PARTIAL)",
            distanceKm = 200.0, totalAmountCents = 30_000L, eventDateMillis = dateMillis(2026, 4, 6)
        )
        val ev4 = VehicleEventEntity(
            id = "e4", vehicleId = vehicleA.id, costType = VehicleCostType.TOLL,
            tripMode = TripMode.WORK, description = "Pedágio 4 (RECEIVED)",
            tollSource = "Veloe", totalAmountCents = 5_000L, eventDateMillis = dateMillis(2026, 4, 7)
        )

        val r1 = ReimbursementEntity(
            id = "r1", vehicleId = vehicleA.id, vehicleEventId = ev1.id, description = "KM 1",
            distanceKm = 100.0, ratePerKmCents = 150L, amountDueCents = 15_000L,
            amountRequestedCents = 0L, amountReceivedCents = 0L, status = ReimbursementStatus.PENDING_DUE
        )
        val r2 = ReimbursementEntity(
            id = "r2", vehicleId = vehicleA.id, vehicleEventId = ev2.id, description = "Pedágio 2",
            distanceKm = 0.0, ratePerKmCents = 0L, amountDueCents = 4_500L,
            amountRequestedCents = 4_500L, amountReceivedCents = 0L, status = ReimbursementStatus.REQUESTED
        )
        val r3 = ReimbursementEntity(
            id = "r3", vehicleId = vehicleA.id, vehicleEventId = ev3.id, description = "KM 3",
            distanceKm = 200.0, ratePerKmCents = 150L, amountDueCents = 30_000L,
            amountRequestedCents = 30_000L, amountReceivedCents = 12_000L, status = ReimbursementStatus.PARTIALLY_RECEIVED
        )
        val r4 = ReimbursementEntity(
            id = "r4", vehicleId = vehicleA.id, vehicleEventId = ev4.id, description = "Pedágio 4",
            distanceKm = 0.0, ratePerKmCents = 0L, amountDueCents = 5_000L,
            amountRequestedCents = 5_000L, amountReceivedCents = 5_000L, status = ReimbursementStatus.RECEIVED
        )

        val txR3 = TransactionEntity(
            id = "tx-r3", title = "Parcial KM 3", type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED, plannedAmountCents = 12_000L, effectiveAmountCents = 12_000L,
            competencyDateMillis = dateMillis(2026, 4, 10), settlementDateMillis = dateMillis(2026, 4, 10),
            categoryId = catReimb.id, accountId = accountMain.id, reimbursementId = r3.id
        )
        val txR4 = TransactionEntity(
            id = "tx-r4", title = "Quitado Pedágio 4", type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED, plannedAmountCents = 5_000L, effectiveAmountCents = 5_000L,
            competencyDateMillis = dateMillis(2026, 4, 11), settlementDateMillis = dateMillis(2026, 4, 11),
            categoryId = catReimb.id, accountId = accountMain.id, reimbursementId = r4.id
        )

        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = aprRef),
            regime = ReportRegime.EFFECTIVE
        )
        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = listOf(txR3, txR4),
            vehicleEvents = listOf(ev1, ev2, ev3, ev4),
            reimbursements = listOf(r1, r2, r3, r4),
            filter = filter,
            nowMillis = aprRef,
            vehicles = listOf(vehicleA)
        )
        val rec = report.vehicleReconciliation

        assertEquals(15_000L, rec.pendingUnrequestedCents)
        assertEquals(4_500L, rec.requestedCents)
        assertEquals(30_000L, rec.partiallyReceivedDueCents)
        assertEquals(12_000L, rec.partiallyReceivedPaidCents)
        assertEquals(18_000L, rec.partiallyReceivedPendingCents)
        assertEquals(17_000L, rec.effectivelyReceivedCents) // 12_000 + 5_000 (separado do pendente)
        assertEquals(37_500L, rec.netPendingCents) // 15_000 + 4_500 + 18_000

        // Fechamento contábil exato exigido pela DIV-09
        assertEquals(
            rec.netPendingCents,
            rec.pendingUnrequestedCents + rec.requestedCents + rec.partiallyReceivedPendingCents
        )
        // KM pendente (15_000 + 18_000 = 33_000) + Pedágio pendente (4_500) == 37_500
        assertEquals(33_000L, rec.kmPendingCents)
        assertEquals(4_500L, rec.tollPendingCents)
        assertEquals(rec.netPendingCents, rec.kmPendingCents + rec.tollPendingCents)

        // Paridade no CSV
        val ctx = ReportExportContext(
            report = report,
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = listOf(txR3, txR4),
            vehicleEvents = listOf(ev1, ev2, ev3, ev4),
            reimbursements = listOf(r1, r2, r3, r4),
            vehicles = listOf(vehicleA),
            generatedAtMillis = aprRef
        )
        val csv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.REIMBURSEMENTS_VEHICLES).content
        assertTrue(csv.contains("Reembolsos Pendentes Não Solicitados — PENDING_DUE (período);150,00"))
        assertTrue(csv.contains("Reembolsos Solicitados — REQUESTED (período);45,00"))
        assertTrue(csv.contains("Reembolsos Parciais — PARTIALLY_RECEIVED Devido (período);300,00"))
        assertTrue(csv.contains("Reembolsos Parciais — PARTIALLY_RECEIVED Pago (período);120,00"))
        assertTrue(csv.contains("Reembolsos Parciais — PARTIALLY_RECEIVED Saldo Pendente (período);180,00"))
        assertTrue(csv.contains("Saldo Pendente Líquido Total — Não Solicitado + Solicitado + Parcial Pendente (período);375,00"))
        assertTrue(csv.contains("KM Pendente (período);330,00"))
        assertTrue(csv.contains("Pedágio Pendente (período);45,00"))
        assertTrue(csv.contains("Reembolsos Efetivamente Recebidos — Separado do Pendente (período);170,00"))
    }

    @Test
    fun div09_multipleInstallments1toNManualAndAdxWithoutDoubleCountingOrLinkedPointerDependence() {
        val aprRef = dateMillis(2026, 4, 15)
        val ev = VehicleEventEntity(
            id = "ev-1n",
            vehicleId = vehicleA.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem 1:N Mista",
            distanceKm = 300.0,
            totalAmountCents = 45_000L,
            eventDateMillis = dateMillis(2026, 4, 5)
        )
        // linkedCashFlowTransactionId aponta APENAS para a parcela mais recente (tx-adx)
        // enquanto o campo amountReceivedCents está propositalmente desatualizado para provar
        // que o cálculo soma todas as parcelas ativas INCOME vinculadas ao reimbursementId.
        val reimb = ReimbursementEntity(
            id = "reimb-1n",
            vehicleId = vehicleA.id,
            vehicleEventId = ev.id,
            description = "KM 1:N Mista",
            distanceKm = 300.0,
            ratePerKmCents = 150L,
            amountDueCents = 45_000L,
            amountRequestedCents = 45_000L,
            amountReceivedCents = 10_000L, // valor defasado — deve prevalecer soma ativa 1:N = 25_000
            status = ReimbursementStatus.PARTIALLY_RECEIVED,
            linkedCashFlowTransactionId = "tx-adx"
        )
        val txManual = TransactionEntity(
            id = "tx-manual",
            title = "Recebimento manual 1",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 15_000L,
            effectiveAmountCents = 15_000L,
            competencyDateMillis = dateMillis(2026, 4, 10),
            settlementDateMillis = dateMillis(2026, 4, 10),
            categoryId = catReimb.id,
            accountId = accountMain.id,
            reimbursementId = reimb.id,
            externalSource = ExternalSourceSystem.MANUAL
        )
        val txAdx = TransactionEntity(
            id = "tx-adx",
            title = "Recebimento ADX 2",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 10_000L,
            effectiveAmountCents = 10_000L,
            competencyDateMillis = dateMillis(2026, 4, 14),
            settlementDateMillis = dateMillis(2026, 4, 14),
            categoryId = catReimb.id,
            accountId = accountMain.id,
            reimbursementId = reimb.id,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX,
            externalRecordId = "adx-rev-1"
        )
        val txCancelled = TransactionEntity(
            id = "tx-cancelled",
            title = "Estorno cancelado (deve ser ignorado)",
            type = TransactionType.INCOME,
            status = TransactionStatus.CANCELLED,
            plannedAmountCents = 5_000L,
            effectiveAmountCents = 5_000L,
            competencyDateMillis = dateMillis(2026, 4, 12),
            settlementDateMillis = dateMillis(2026, 4, 12),
            categoryId = catReimb.id,
            accountId = accountMain.id,
            reimbursementId = reimb.id
        )

        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = aprRef),
            regime = ReportRegime.EFFECTIVE
        )
        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = listOf(txManual, txAdx, txCancelled),
            vehicleEvents = listOf(ev),
            reimbursements = listOf(reimb),
            filter = filter,
            nowMillis = aprRef,
            vehicles = listOf(vehicleA)
        )
        val rec = report.vehicleReconciliation
        val row = rec.items.single()

        // Soma exata: 15_000 (manual) + 10_000 (ADX) = 25_000; cancelada ignorada; sem dupla contagem
        assertEquals(25_000L, row.amountReceivedCents)
        assertEquals(20_000L, row.amountPendingCents)
        assertEquals(2, row.receiptInstallmentCount)
        assertEquals(ReimbursementStatus.PARTIALLY_RECEIVED, row.status)
        assertEquals(25_000L, rec.effectivelyReceivedCents)
        assertEquals(20_000L, rec.netPendingCents)
        assertEquals(20_000L, rec.allOpenReimbursementsPendingCents)
        assertEquals(dateMillis(2026, 4, 14), row.receiptDateMillis)
    }

    @Test
    fun div09_emptyCyclesInSelectedPeriodNeverLeakCyclesFromOtherPeriods() {
        val marDate = dateMillis(2026, 3, 10)
        val aprRef = dateMillis(2026, 4, 15)

        val evMarch = VehicleEventEntity(
            id = "ev-mar",
            vehicleId = vehicleA.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem de Março",
            distanceKm = 120.0,
            totalAmountCents = 18_000L,
            eventDateMillis = marDate
        )
        val reimbMarch = ReimbursementEntity(
            id = "reimb-mar",
            vehicleId = vehicleA.id,
            vehicleEventId = evMarch.id,
            description = "KM Março",
            distanceKm = 120.0,
            ratePerKmCents = 150L,
            amountDueCents = 18_000L,
            amountRequestedCents = 18_000L,
            status = ReimbursementStatus.REQUESTED
        )

        // Consultando ABRIL/2026 — não há reembolsos em Abril; o ciclo de Março NÃO pode vazar
        val filterApr = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = aprRef),
            regime = ReportRegime.EFFECTIVE
        )
        val reportApr = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = emptyList(),
            vehicleEvents = listOf(evMarch),
            reimbursements = listOf(reimbMarch),
            filter = filterApr,
            nowMillis = aprRef,
            vehicles = listOf(vehicleA)
        )

        assertTrue(
            "Período sem ciclos deve retornar lista vazia (sem incorporar ciclos de Março)",
            reportApr.vehicleReconciliation.weeklyCycles.isEmpty()
        )
        assertTrue(reportApr.vehicleReconciliation.items.isEmpty())
        // Contas a receber geral (todos períodos) continua exibindo o saldo aberto de Março
        assertEquals(18_000L, reportApr.vehicleReconciliation.allOpenReimbursementsPendingCents)

        val ctx = ReportExportContext(
            report = reportApr,
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = emptyList(),
            vehicleEvents = listOf(evMarch),
            reimbursements = listOf(reimbMarch),
            vehicles = listOf(vehicleA),
            generatedAtMillis = aprRef
        )
        val csv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.REIMBURSEMENTS_VEHICLES)
        assertFalse(
            "CSV de Abril não pode conter CICLO_SEMANAL_REEMBOLSO vazado de Março",
            csv.content.contains("CICLO_SEMANAL_REEMBOLSO")
        )
        assertTrue(csv.content.contains("Ciclos Semanais no Período;Nenhum ciclo semanal no período"))

        val pdfText = extractAllPdfText(
            ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.REIMBURSEMENTS_VEHICLES))
        )
        assertTrue(pdfText.contains("Nenhum ciclo semanal de reembolso no período selecionado"))
    }

    // =========================================================================
    // DIV-10 — Competência do evento, data de solicitação e effectiveDateMillis
    // =========================================================================

    @Test
    fun div10_explicitCompetencyGroupingCriterionPresentInModelCsvAndPdf() {
        val aprRef = dateMillis(2026, 4, 15)
        val expectedLabel = "Agrupamento: competência do evento (data da viagem ou ocorrência)"
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = aprRef),
            regime = ReportRegime.EFFECTIVE
        )
        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = emptyList(),
            vehicleEvents = emptyList(),
            reimbursements = emptyList(),
            filter = filter,
            nowMillis = aprRef
        )

        assertEquals(expectedLabel, report.vehicleReconciliation.groupingCriterionLabel)

        val ctx = ReportExportContext(
            report = report,
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = emptyList(),
            vehicleEvents = emptyList(),
            reimbursements = emptyList(),
            generatedAtMillis = aprRef
        )
        val csv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.REIMBURSEMENTS_VEHICLES).content
        assertTrue(csv.contains("Critério de Agrupamento;$expectedLabel"))

        val pdfText = extractAllPdfText(
            ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.REIMBURSEMENTS_VEHICLES))
        )
        assertTrue(pdfText.contains(expectedLabel))
        assertTrue(pdfText.contains("Critério Temporal & Origem das Datas"))
    }

    @Test
    fun div10_originalRequestDatePreservedFromAuditLogAfterSubsequentSettlements() {
        val aprRef = dateMillis(2026, 4, 25)
        val tripDate = dateMillis(2026, 4, 5)
        val originalRequestDate = dateMillis(2026, 4, 8)
        val settlementDate = dateMillis(2026, 4, 18)
        val overwrittenUpdatedAt = dateMillis(2026, 4, 25)

        val ev = VehicleEventEntity(
            id = "ev-audit",
            vehicleId = vehicleA.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem Auditada",
            distanceKm = 100.0,
            totalAmountCents = 15_000L,
            eventDateMillis = tripDate
        )
        val reimb = ReimbursementEntity(
            id = "reimb-audit",
            vehicleId = vehicleA.id,
            vehicleEventId = ev.id,
            description = "KM Auditado",
            distanceKm = 100.0,
            ratePerKmCents = 150L,
            amountDueCents = 15_000L,
            amountRequestedCents = 15_000L,
            amountReceivedCents = 15_000L,
            status = ReimbursementStatus.RECEIVED,
            linkedCashFlowTransactionId = "tx-settle",
            updatedAtMillis = overwrittenUpdatedAt
        )
        val txSettle = TransactionEntity(
            id = "tx-settle",
            title = "Recebimento KM Auditado",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 15_000L,
            effectiveAmountCents = 15_000L,
            competencyDateMillis = settlementDate,
            settlementDateMillis = settlementDate,
            categoryId = catReimb.id,
            accountId = accountMain.id,
            reimbursementId = reimb.id
        )
        val auditLogs = listOf(
            AuditLogEntity(
                entityType = "REIMBURSEMENT",
                entityId = reimb.id,
                action = "REQUEST",
                summary = "Solicitação original",
                timestampMillis = originalRequestDate
            ),
            AuditLogEntity(
                entityType = "REIMBURSEMENT",
                entityId = reimb.id,
                action = "RECEIVE",
                summary = "Recebimento posterior",
                timestampMillis = settlementDate
            )
        )

        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = aprRef),
            regime = ReportRegime.EFFECTIVE
        )
        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = listOf(txSettle),
            vehicleEvents = listOf(ev),
            reimbursements = listOf(reimb),
            filter = filter,
            nowMillis = aprRef,
            vehicles = listOf(vehicleA),
            auditLogs = auditLogs
        )
        val row = report.vehicleReconciliation.items.single()

        assertEquals(originalRequestDate, row.requestDateMillis)
        assertEquals(settlementDate, row.receiptDateMillis)
        assertTrue(row.requestDateSourceNote.contains("auditoria", ignoreCase = true))

        val ctx = ReportExportContext(
            report = report,
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = listOf(txSettle),
            vehicleEvents = listOf(ev),
            reimbursements = listOf(reimb),
            vehicles = listOf(vehicleA),
            generatedAtMillis = aprRef
        )
        val csv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.REIMBURSEMENTS_VEHICLES).content
        val pdfText = extractAllPdfText(
            ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.REIMBURSEMENTS_VEHICLES))
        )

        val expectedReqStr = ExportFormatting.formatDatePtBr(originalRequestDate) // 08/04/2026
        val updatedAtStr = ExportFormatting.formatDatePtBr(overwrittenUpdatedAt) // 25/04/2026
        assertTrue("CSV deve exibir data original de solicitação", csv.contains(";$expectedReqStr;"))
        assertFalse("CSV não deve usar updatedAtMillis como data de solicitação", csv.contains(";$updatedAtStr;"))
        assertTrue("PDF deve exibir data original de solicitação", pdfText.contains(expectedReqStr))
    }

    @Test
    fun div10_missingAuditRequestDateYieldsNullAndIndisponivelNeverUpdatedAt() {
        val aprRef = dateMillis(2026, 4, 29)
        val tripDate = dateMillis(2026, 4, 4)
        val fakeUpdatedAt = dateMillis(2026, 4, 29)

        val evReq = VehicleEventEntity(
            id = "ev-no-audit",
            vehicleId = vehicleA.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem Legada Sem Audit",
            distanceKm = 80.0,
            totalAmountCents = 12_000L,
            eventDateMillis = tripDate
        )
        val evDue = VehicleEventEntity(
            id = "ev-due",
            vehicleId = vehicleA.id,
            costType = VehicleCostType.TOLL,
            tripMode = TripMode.WORK,
            description = "Pedágio Não Solicitado",
            totalAmountCents = 2_000L,
            eventDateMillis = dateMillis(2026, 4, 5)
        )
        val reimbLegacyRequested = ReimbursementEntity(
            id = "reimb-no-audit",
            vehicleId = vehicleA.id,
            vehicleEventId = evReq.id,
            description = "KM Legado",
            distanceKm = 80.0,
            ratePerKmCents = 150L,
            amountDueCents = 12_000L,
            amountRequestedCents = 12_000L,
            status = ReimbursementStatus.REQUESTED,
            updatedAtMillis = fakeUpdatedAt
        )
        val reimbPendingDue = ReimbursementEntity(
            id = "reimb-due",
            vehicleId = vehicleA.id,
            vehicleEventId = evDue.id,
            description = "Pedágio Pendente",
            distanceKm = 0.0,
            ratePerKmCents = 0L,
            amountDueCents = 2_000L,
            status = ReimbursementStatus.PENDING_DUE,
            updatedAtMillis = fakeUpdatedAt
        )

        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = aprRef),
            regime = ReportRegime.EFFECTIVE
        )
        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = emptyList(),
            vehicleEvents = listOf(evReq, evDue),
            reimbursements = listOf(reimbLegacyRequested, reimbPendingDue),
            filter = filter,
            nowMillis = aprRef,
            vehicles = listOf(vehicleA),
            auditLogs = emptyList() // sem log REQUEST
        )

        val rowLegacy = report.vehicleReconciliation.items.first { it.id == reimbLegacyRequested.id }
        val rowDue = report.vehicleReconciliation.items.first { it.id == reimbPendingDue.id }

        assertNull("Sem fonte confiável, requestDateMillis deve ser null (nunca updatedAtMillis)", rowLegacy.requestDateMillis)
        assertTrue(rowLegacy.requestDateSourceNote.contains("Indisponível"))
        assertNull("PENDING_DUE ainda não foi solicitado", rowDue.requestDateMillis)

        val ctx = ReportExportContext(
            report = report,
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = emptyList(),
            vehicleEvents = listOf(evReq, evDue),
            reimbursements = listOf(reimbLegacyRequested, reimbPendingDue),
            vehicles = listOf(vehicleA),
            generatedAtMillis = dateMillis(2026, 4, 20)
        )
        val csv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.REIMBURSEMENTS_VEHICLES).content
        val pdfText = extractAllPdfText(
            ReportPdfLayoutEngine.buildPlan(ctx, listOf(PdfReportSection.REIMBURSEMENTS_VEHICLES))
        )

        val updatedAtStr = ExportFormatting.formatDatePtBr(fakeUpdatedAt) // 29/04/2026
        assertTrue("CSV deve exibir Indisponível para solicitação sem origem", csv.contains(";Indisponível;"))
        assertFalse("CSV não pode inventar data de solicitação a partir de updatedAtMillis", csv.contains(";$updatedAtStr;"))
        assertTrue("PDF deve exibir Indisponível para solicitação sem origem", pdfText.contains("Indisponível"))
        assertFalse("PDF não pode inventar data de solicitação a partir de updatedAtMillis", pdfText.contains(updatedAtStr))
    }

    @Test
    fun div10_effectiveDateMillisForDreUnchangedAndIndependentFromVehicleCompetency() {
        val marTripDate = dateMillis(2026, 3, 28)
        val aprSettlementDate = dateMillis(2026, 4, 3)

        val txSettled = TransactionEntity(
            id = "tx-cross-month",
            title = "Recebimento de viagem de março em abril",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 20_000L,
            effectiveAmountCents = 20_000L,
            competencyDateMillis = marTripDate,
            dueDateMillis = dateMillis(2026, 4, 3),
            settlementDateMillis = aprSettlementDate,
            categoryId = catReimb.id,
            accountId = accountMain.id,
            reimbursementId = "reimb-cross"
        )
        val txPending = TransactionEntity(
            id = "tx-pending",
            title = "Receita prevista",
            type = TransactionType.INCOME,
            status = TransactionStatus.PLANNED,
            plannedAmountCents = 10_000L,
            effectiveAmountCents = 0L,
            competencyDateMillis = marTripDate,
            dueDateMillis = dateMillis(2026, 4, 10),
            settlementDateMillis = null,
            categoryId = catReimb.id,
            accountId = accountMain.id
        )

        // Regra central FinancialRulesEngine.effectiveDateMillis() preservada intacta
        assertEquals(aprSettlementDate, FinancialRulesEngine.effectiveDateMillis(txSettled))
        assertEquals(dateMillis(2026, 4, 10), FinancialRulesEngine.effectiveDateMillis(txPending))

        val evMar = VehicleEventEntity(
            id = "ev-cross",
            vehicleId = vehicleA.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem 28/03",
            distanceKm = 100.0,
            totalAmountCents = 20_000L,
            eventDateMillis = marTripDate
        )
        val reimbMar = ReimbursementEntity(
            id = "reimb-cross",
            vehicleId = vehicleA.id,
            vehicleEventId = evMar.id,
            description = "KM 28/03",
            distanceKm = 100.0,
            ratePerKmCents = 200L,
            amountDueCents = 20_000L,
            amountRequestedCents = 20_000L,
            amountReceivedCents = 20_000L,
            status = ReimbursementStatus.RECEIVED,
            linkedCashFlowTransactionId = txSettled.id
        )

        // Em Março: aparece na conciliação veicular (competência do evento = 28/03), mas DRE efetiva de Março é 0
        val reportMar = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = listOf(txSettled),
            vehicleEvents = listOf(evMar),
            reimbursements = listOf(reimbMar),
            filter = AdvancedReportFilter(FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = marTripDate), ReportRegime.EFFECTIVE),
            nowMillis = aprSettlementDate,
            vehicles = listOf(vehicleA)
        )
        assertEquals(1, reportMar.vehicleReconciliation.items.size)
        assertEquals(0L, reportMar.dre.effectiveIncomeCents)

        // Em Abril: caixa/DRE efetiva reflete R$ 200,00 (data efetiva = 03/04), enquanto conciliação veicular de Abril é vazia
        val reportApr = AdvancedReportsCalculator.compute(
            accounts = listOf(accountMain),
            categories = listOf(catReimb),
            transactions = listOf(txSettled),
            vehicleEvents = listOf(evMar),
            reimbursements = listOf(reimbMar),
            filter = AdvancedReportFilter(FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = aprSettlementDate), ReportRegime.EFFECTIVE),
            nowMillis = aprSettlementDate,
            vehicles = listOf(vehicleA)
        )
        assertEquals(0, reportApr.vehicleReconciliation.items.size)
        assertEquals(20_000L, reportApr.dre.effectiveIncomeCents)
    }
}
