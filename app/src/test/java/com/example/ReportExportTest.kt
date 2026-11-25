package com.example

import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.TransactionEntity
import com.example.domain.export.CsvExportDataset
import com.example.domain.export.ExportArtifact
import com.example.domain.export.ExportFormat
import com.example.domain.export.ExportFormatting
import com.example.domain.export.JvmPdf14Backend
import com.example.domain.export.PdfReportSection
import com.example.domain.export.ReportCsvExporter
import com.example.domain.export.ReportExportContext
import com.example.domain.export.ReportPdfExporter
import com.example.domain.export.ReportPdfLayoutEngine
import com.example.domain.export.ReportShareManager
import com.example.domain.model.AccountType
import com.example.domain.model.AdvancedReportFilter
import com.example.domain.model.EvolutionWindowMonths
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.ProjectionHorizonDays
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.ReportRegime
import com.example.domain.model.TopExpensesLimit
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.rules.FinancialRulesEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Calendar

class ReportExportTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun dateMillis(year: Int, monthZeroBased: Int, day: Int, hour: Int = 12): Long =
        Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthZeroBased)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private val checking = AccountEntity(
        id = "acc_chk",
        name = "Conta Principal",
        institution = "Banco Vex",
        type = AccountType.CHECKING,
        initialBalanceCents = 1_500_000L // R$ 15.000,00
    )

    private val savings = AccountEntity(
        id = "acc_sav",
        name = "Reserva Emergência",
        institution = "Banco Vex",
        type = AccountType.SAVINGS,
        initialBalanceCents = 500_000L
    )

    private val card = AccountEntity(
        id = "acc_card",
        name = "Cartão Carbono",
        institution = "Banco Vex",
        type = AccountType.CREDIT_CARD,
        initialBalanceCents = 0L,
        creditLimitCents = 800_000L
    )

    private val categories = listOf(
        CategoryEntity("cat_salary", "Salário & Pró-labore", TransactionType.INCOME, "work", 0xFF00E676),
        CategoryEntity("cat_reimb", "Reembolso KM", TransactionType.INCOME, "car", 0xFF10B981),
        CategoryEntity("cat_housing", "Moradia & Condomínio", TransactionType.EXPENSE, "home", 0xFFFF4557),
        CategoryEntity("cat_vehicle", "Manutenção Veicular", TransactionType.EXPENSE, "directions_car", 0xFFEF4444),
        CategoryEntity("cat_food", "Alimentação", TransactionType.EXPENSE, "restaurant", 0xFFF59E0B),
        CategoryEntity("cat_trf", "Transferência Interna", TransactionType.TRANSFER, "swap_horiz", 0xFF94A3B8)
    )

    private fun buildContext(
        txs: List<TransactionEntity>,
        filter: AdvancedReportFilter,
        nowMillis: Long
    ): ReportExportContext {
        val accounts = listOf(checking, savings, card)
        val report = FinancialRulesEngine.computeAdvancedReport(
            accounts = accounts,
            categories = categories,
            transactions = txs,
            filter = filter,
            nowMillis = nowMillis
        )
        return ReportExportContext(
            report = report,
            accounts = accounts,
            categories = categories,
            transactions = txs,
            generatedAtMillis = nowMillis
        )
    }

    @Test
    fun `csv export writes UTF-8 BOM, semicolon delimiter, clean numeric values, and preserves PT-BR accents and RFC-4180 escaping`() {
        val ref = dateMillis(2026, Calendar.MAY, 15)
        val due = dateMillis(2026, Calendar.MAY, 18)
        val settled = dateMillis(2026, Calendar.MAY, 19)
        val txs = listOf(
            TransactionEntity(
                id = "tx_special_1",
                title = "Manutenção \"Freios\"; revisão\ncompleta — São Paulo",
                notes = "Nota com ; ponto e vírgula e \"aspas\"\ne quebra de linha",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 123_456L, // R$ 1.234,56 -> 1234,56 in CSV
                effectiveAmountCents = 123_456L,
                competencyDateMillis = ref,
                dueDateMillis = due,
                settlementDateMillis = settled,
                categoryId = "cat_vehicle",
                accountId = checking.id,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            )
        )
        val ctx = buildContext(
            txs = txs,
            filter = AdvancedReportFilter(
                period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = ref),
                regime = ReportRegime.EFFECTIVE
            ),
            nowMillis = ref
        )

        val outDir = tempFolder.newFolder("csv_utf8")
        val artifact = ReportCsvExporter.exportToFile(ctx, CsvExportDataset.EXPENSES, outDir)

        assertTrue(artifact.file.exists())
        assertEquals(ExportFormat.CSV, artifact.format)
        assertEquals(1, artifact.rowCount)

        val rawBytes = artifact.file.readBytes()
        // UTF-8 BOM: EF BB BF
        assertEquals(0xEF.toByte(), rawBytes[0])
        assertEquals(0xBB.toByte(), rawBytes[1])
        assertEquals(0xBF.toByte(), rawBytes[2])

        val text = String(rawBytes, 3, rawBytes.size - 3, StandardCharsets.UTF_8)
        // Semicolon delimiter & metadata header
        assertTrue(text.contains("Relatório VexFin;Despesas"))
        assertTrue(text.contains("Regime Selecionado;Efetivado"))
        // PT-BR accents preserved + quotes escaped per RFC-4180
        assertTrue(text.contains("\"Manutenção \"\"Freios\"\"; revisão\ncompleta — São Paulo\""))
        assertTrue(text.contains("\"Nota com ; ponto e vírgula e \"\"aspas\"\"\ne quebra de linha\""))
        // Pure numeric column without R$ currency symbol
        assertTrue(text.contains(";1234,56;1234,56;1234,56;"))
        assertFalse(text.contains(";R$"))
        // Distinct competency, due, and settlement dates in dd/MM/yyyy
        assertTrue(text.contains(";15/05/2026;18/05/2026;19/05/2026;"))
    }

    @Test
    fun `csv export supports all 10 datasets and strictly excludes transfers and cancelled items from income and expense exports`() {
        val ref = dateMillis(2026, Calendar.MAY, 15)
        val txs = listOf(
            TransactionEntity(
                id = "inc_1",
                title = "Salário",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 600_000L,
                effectiveAmountCents = 600_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_salary",
                accountId = checking.id
            ),
            TransactionEntity(
                id = "reimb_tx_1",
                title = "Reembolso KM",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 50_000L,
                effectiveAmountCents = 50_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_reimb",
                accountId = checking.id,
                reimbursementId = "reimb_1"
            ),
            TransactionEntity(
                id = "exp_1",
                title = "Aluguel",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 220_000L,
                effectiveAmountCents = 220_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_housing",
                accountId = checking.id,
                recurrence = RecurrenceFrequency.MONTHLY
            ),
            // Internal transfer: must NOT appear in INCOMES, EXPENSES, or DRE totals
            TransactionEntity(
                id = "trf_internal",
                title = "Aporte Reserva",
                type = TransactionType.TRANSFER,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 100_000L,
                effectiveAmountCents = 100_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_trf",
                accountId = checking.id,
                destinationAccountId = savings.id
            ),
            // Credit card bill payment transfer: must NOT duplicate expenses
            TransactionEntity(
                id = "trf_card_bill",
                title = "Pagamento Fatura Cartão",
                type = TransactionType.TRANSFER,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 80_000L,
                effectiveAmountCents = 80_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_trf",
                accountId = checking.id,
                destinationAccountId = card.id
            ),
            // Cancelled expense: excluded everywhere
            TransactionEntity(
                id = "exp_cancelled",
                title = "Cancelada",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.CANCELLED,
                plannedAmountCents = 999_000L,
                effectiveAmountCents = 999_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_food",
                accountId = checking.id
            )
        )

        val ctx = buildContext(
            txs = txs,
            filter = AdvancedReportFilter(
                period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = ref),
                regime = ReportRegime.EFFECTIVE
            ),
            nowMillis = ref
        )
        val outDir = tempFolder.newFolder("csv_all10")

        // Verify every single one of the 10 datasets exports cleanly
        CsvExportDataset.entries.forEach { ds ->
            val artifact = ReportCsvExporter.exportToFile(ctx, ds, outDir)
            assertTrue("Dataset $ds file should exist", artifact.file.exists())
            assertTrue("Dataset $ds file should be non-empty", artifact.sizeBytes > 20L)
        }

        // Verify zero double counting in DRE CSV: income = 6500,00 (6000 + 500 reimb ONCE), expense = 2200,00
        val dreCsv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.DRE).content
        assertTrue(dreCsv.contains(";6500,00;6500,00;"))
        assertTrue(dreCsv.contains(";2200,00;2200,00;"))
        assertTrue(dreCsv.contains(";4300,00;4300,00;"))
        assertFalse(dreCsv.contains("9990,00"))

        // INCOMES CSV contains 2 rows (salary + reimbursement), zero transfers
        val incCsv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.INCOMES)
        assertEquals(2, incCsv.dataRowCount)
        assertFalse(incCsv.content.contains("trf_internal"))

        // EXPENSES CSV contains 1 row, zero bill payment transfers or cancelled items
        val expCsv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.EXPENSES)
        assertEquals(1, expCsv.dataRowCount)
        assertFalse(expCsv.content.contains("trf_card_bill"))
        assertFalse(expCsv.content.contains("exp_cancelled"))

        // TRANSACTIONS CSV includes transfers explicitly labeled as "Não (Transferência Interna)"
        val movCsv = ReportCsvExporter.generateCsv(ctx, CsvExportDataset.TRANSACTIONS)
        assertEquals(5, movCsv.dataRowCount)
        assertTrue(movCsv.content.contains("Não (Transferência Interna)"))
    }

    @Test
    fun `effective vs planned exports and combined filters stay 100 percent consistent with screen report`() {
        val start = dateMillis(2026, Calendar.MAY, 1)
        val inside = dateMillis(2026, Calendar.MAY, 12)
        val end = dateMillis(2026, Calendar.MAY, 20, hour = 23)
        val outside = dateMillis(2026, Calendar.MAY, 28)

        val txs = listOf(
            // Matches filter in PLANNED regime only (effective = 0, planned = 450,00)
            TransactionEntity(
                id = "tx_planned_adx",
                title = "Revisão Agendada ADX",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.PLANNED,
                plannedAmountCents = 45_000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = inside,
                dueDateMillis = inside,
                categoryId = "cat_vehicle",
                accountId = checking.id,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            ),
            // Matches filter in BOTH regimes (effective = 300,00, planned = 300,00)
            TransactionEntity(
                id = "tx_settled_adx",
                title = "Troca de Óleo ADX",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 30_000L,
                effectiveAmountCents = 30_000L,
                competencyDateMillis = inside,
                settlementDateMillis = inside,
                categoryId = "cat_vehicle",
                accountId = checking.id,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            ),
            // Different source (MANUAL) -> excluded
            TransactionEntity(
                id = "tx_manual",
                title = "Lavagem Manual",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 15_000L,
                effectiveAmountCents = 15_000L,
                competencyDateMillis = inside,
                settlementDateMillis = inside,
                categoryId = "cat_vehicle",
                accountId = checking.id,
                externalSource = ExternalSourceSystem.MANUAL
            ),
            // Outside custom range -> excluded
            TransactionEntity(
                id = "tx_outside",
                title = "Fora do Período",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 90_000L,
                effectiveAmountCents = 90_000L,
                competencyDateMillis = outside,
                settlementDateMillis = outside,
                categoryId = "cat_vehicle",
                accountId = checking.id,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            )
        )

        val baseFilter = AdvancedReportFilter(
            period = FinancialPeriodFilter(
                type = PeriodFilterType.CUSTOM,
                referenceMillis = inside,
                customStartMillis = start,
                customEndMillis = end
            ),
            accountId = checking.id,
            categoryId = "cat_vehicle",
            source = ExternalSourceSystem.AUTOVEX_ADX
        )

        // EFFECTIVE regime -> only tx_settled_adx (R$ 300,00)
        val effCtx = buildContext(txs, baseFilter.copy(regime = ReportRegime.EFFECTIVE), inside)
        val effCsv = ReportCsvExporter.generateCsv(effCtx, CsvExportDataset.EXPENSES)
        assertEquals(1, effCsv.dataRowCount)
        assertTrue(effCsv.content.contains("tx_settled_adx"))
        assertFalse(effCsv.content.contains("tx_planned_adx"))
        assertFalse(effCsv.content.contains("tx_manual"))
        assertFalse(effCsv.content.contains("tx_outside"))
        assertTrue(effCsv.content.contains("Regime Selecionado;Efetivado"))

        val effPlan = ReportPdfLayoutEngine.buildPlan(effCtx, listOf(PdfReportSection.DRE, PdfReportSection.CATEGORIES))
        assertEquals("Efetivado", effPlan.regimeLabel)
        assertTrue(effPlan.filtersSummary.contains("Conta Principal"))
        assertTrue(effPlan.filtersSummary.contains("AUTOVEX ADX"))

        // PLANNED regime -> both tx_planned_adx and tx_settled_adx (R$ 750,00)
        val planCtx = buildContext(txs, baseFilter.copy(regime = ReportRegime.PLANNED), inside)
        val planCsv = ReportCsvExporter.generateCsv(planCtx, CsvExportDataset.EXPENSES)
        assertEquals(2, planCsv.dataRowCount)
        assertTrue(planCsv.content.contains("tx_planned_adx"))
        assertTrue(planCsv.content.contains("tx_settled_adx"))
        assertTrue(planCsv.content.contains("Regime Selecionado;Previsto"))
    }

    @Test
    fun `empty data reports export cleanly in both PDF and CSV without crashing`() {
        val ref = dateMillis(2026, Calendar.MAY, 15)
        val ctx = buildContext(
            txs = emptyList(),
            filter = AdvancedReportFilter(
                period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = ref),
                regime = ReportRegime.EFFECTIVE
            ),
            nowMillis = ref
        )
        val outDir = tempFolder.newFolder("empty_exports")

        val pdfArtifact = ReportPdfExporter.exportToFile(
            context = ctx,
            sections = PdfReportSection.entries,
            outputDir = outDir,
            backend = JvmPdf14Backend
        )
        assertTrue(pdfArtifact.file.exists())
        assertTrue(pdfArtifact.pageCount >= 1)
        val pdfText = pdfArtifact.file.readText(StandardCharsets.ISO_8859_1)
        assertTrue(pdfText.startsWith("%PDF-1.4"))
        assertTrue(pdfText.trimEnd().endsWith("%%EOF"))

        val csvArtifact = ReportCsvExporter.exportToFile(ctx, CsvExportDataset.EXPENSES, outDir)
        assertTrue(csvArtifact.file.exists())
        assertEquals(0, csvArtifact.rowCount)
    }

    @Test
    fun `extensive consolidated PDF splits cleanly across multiple pages with repeating table headers, zero cut blocks, and valid PDF binary`() {
        val ref = dateMillis(2026, Calendar.MAY, 20)
        val txs = mutableListOf<TransactionEntity>()

        // Income for multiple months + 35 distinct expenses across days to force multi-page tables & balance points
        for (monthOffset in 0..5) {
            val mDate = dateMillis(2026, Calendar.MAY - monthOffset, 5)
            txs += TransactionEntity(
                title = "Receita Mensal $monthOffset",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 800_000L,
                effectiveAmountCents = 800_000L,
                competencyDateMillis = mDate,
                settlementDateMillis = mDate,
                categoryId = "cat_salary",
                accountId = checking.id
            )
        }
        for (day in 1..25) {
            val d = dateMillis(2026, Calendar.MAY, day)
            txs += TransactionEntity(
                title = "Despesa Operacional Dia $day",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 15_000L + (day * 1_234L),
                effectiveAmountCents = 15_000L + (day * 1_234L),
                competencyDateMillis = d,
                settlementDateMillis = d,
                categoryId = if (day % 2 == 0) "cat_food" else "cat_vehicle",
                accountId = checking.id,
                recurrence = if (day <= 10) RecurrenceFrequency.MONTHLY else RecurrenceFrequency.NONE
            )
        }
        // Add future planned expense to populate projected cash flow
        txs += TransactionEntity(
            title = "IPVA Projetado",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.PLANNED,
            plannedAmountCents = 2_500_000L,
            effectiveAmountCents = 0L,
            competencyDateMillis = dateMillis(2026, Calendar.JUNE, 10),
            dueDateMillis = dateMillis(2026, Calendar.JUNE, 10),
            categoryId = "cat_vehicle",
            accountId = checking.id
        )

        val ctx = buildContext(
            txs = txs,
            filter = AdvancedReportFilter(
                period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = ref),
                regime = ReportRegime.EFFECTIVE,
                evolutionWindow = EvolutionWindowMonths.MONTHS_12,
                projectionHorizon = ProjectionHorizonDays.DAYS_90,
                topLimit = TopExpensesLimit.TOP_20
            ),
            nowMillis = ref
        )

        val plan = ReportPdfLayoutEngine.buildPlan(ctx, PdfReportSection.entries)

        // Must paginate into multiple pages cleanly
        assertTrue("Expected multi-page consolidated PDF, got ${plan.totalPages}", plan.totalPages >= 4)
        assertEquals(PdfReportSection.entries.size, plan.sectionsIncluded.size)

        // Verify NO block exceeds CONTENT_BOTTOM_Y (zero mid-row/mid-chart cuts!) and page numbers are sequential
        plan.pages.forEachIndexed { idx, page ->
            assertEquals(idx + 1, page.pageNumber)
            assertEquals(plan.totalPages, page.totalPages)
            page.blocks.forEach { positioned ->
                val blockBottom = positioned.topY + positioned.block.heightPt
                assertTrue(
                    "Block ${positioned.block::class.simpleName} overflowed page ${page.pageNumber}: $blockBottom > ${ReportPdfLayoutEngine.CONTENT_BOTTOM_Y}",
                    blockBottom <= ReportPdfLayoutEngine.CONTENT_BOTTOM_Y + 0.5f
                )
            }
        }

        // Verify continuation pages that start with a table row repeat a TableHeader immediately before it
        plan.pages.drop(1).forEach { page ->
            val firstBlock = page.blocks.firstOrNull()?.block
            assertFalse(
                "Continuation page ${page.pageNumber} started with orphan TableRow without repeated TableHeader",
                firstBlock is ReportPdfLayoutEngine.PdfBlock.TableRow
            )
        }

        // Verify actual %PDF-1.4 file generation on disk matches totalPages count
        val outDir = tempFolder.newFolder("pdf_multipage")
        val artifact = ReportPdfExporter.exportToFile(ctx, PdfReportSection.entries, outDir, JvmPdf14Backend)
        assertTrue(artifact.file.exists())
        assertEquals(plan.totalPages, artifact.pageCount)
        assertTrue(artifact.sizeBytes > 1000L)

        val pdfBinaryText = artifact.file.readText(StandardCharsets.ISO_8859_1)
        assertTrue(pdfBinaryText.startsWith("%PDF-1.4"))
        assertTrue(pdfBinaryText.contains("/Count ${plan.totalPages}"))
        assertTrue(pdfBinaryText.contains("Pagina 1 de ${plan.totalPages}"))
        assertTrue(pdfBinaryText.contains("Pagina ${plan.totalPages} de ${plan.totalPages}"))
        assertTrue(pdfBinaryText.contains("R$"))
        assertTrue(pdfBinaryText.trimEnd().endsWith("%%EOF"))
    }

    @Test
    fun `share manager resolves scoped authority, cleans stale exports older than 24h, and keeps recent files`() {
        assertEquals("com.aistudio.vexfin.fileprovider", ReportShareManager.resolveAuthority("com.aistudio.vexfin"))

        val exportDir = tempFolder.newFolder("exports_cleanup")
        val now = 1_800_000_000_000L
        val oldFile = File(exportDir, "VexFin_old.pdf").apply {
            writeText("old")
            setLastModified(now - 30L * 60L * 60L * 1000L) // 30h old
        }
        val recentFile = File(exportDir, "VexFin_recent.csv").apply {
            writeText("recent")
            setLastModified(now - 2L * 60L * 60L * 1000L) // 2h old
        }

        val deletedCount = ReportShareManager.cleanupStaleFiles(exportDir, now)
        assertEquals(1, deletedCount)
        assertFalse(oldFile.exists())
        assertTrue(recentFile.exists())

        // Verify formatting helpers produce clean filenames and sizes
        val safeName = ExportFormatting.buildSafeFileName("VexFin", "dre", "EFFECTIVE", "pdf", now)
        assertTrue(safeName.startsWith("VexFin_dre_effective_"))
        assertTrue(safeName.endsWith(".pdf"))
        assertEquals("1,5 KB", ExportFormatting.formatFileSize(1536L))

        val dummyArtifact = ExportArtifact(
            file = recentFile,
            fileName = recentFile.name,
            format = ExportFormat.CSV,
            title = "CSV Teste",
            summaryDetail = "1 linha"
        )
        assertEquals("text/csv", dummyArtifact.format.mimeType)
        assertEquals("application/pdf", ExportFormat.PDF.mimeType)
    }
}
