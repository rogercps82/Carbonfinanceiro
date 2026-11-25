package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AccountEntity
import com.example.data.local.AuditLogEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.FinancialPeriodEntity
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEntity
import com.example.data.local.VehicleEventEntity
import com.example.data.local.VexFinDatabase
import com.example.data.repository.FinanceRepository
import com.example.data.repository.OperationResult
import com.example.domain.export.CsvExportDataset
import com.example.domain.export.ReportCsvExporter
import com.example.domain.export.ReportExportContext
import com.example.domain.model.AccountType
import com.example.domain.model.AdvancedReportFilter
import com.example.domain.model.AuditLogFormatter
import com.example.domain.model.CategoryVisualCatalog
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.PeriodStatus
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.SyncState
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.AdvancedReportsCalculator
import com.example.domain.rules.FinancialRulesEngine
import com.example.integration.adx.AdxCanonicalJson
import com.example.integration.adx.AdxCryptoSecurity
import com.example.integration.adx.AdxJsonValue
import com.example.integration.adx.AdxManifestV1
import com.example.integration.adx.AdxPackageReader
import com.example.integration.adx.AdxProtocolConstants
import com.example.integration.adx.AdxReceiptStatusV1
import com.example.integration.adx.AdxSyncType
import com.example.integration.adx.InMemoryAdxKeyTrustStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.util.Base64
import java.util.Calendar
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TransactionAndCategoryManagementTest {

    private lateinit var context: Context
    private lateinit var db: VexFinDatabase
    private lateinit var repository: FinanceRepository
    private lateinit var trustStore: InMemoryAdxKeyTrustStore

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, VexFinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trustStore = InMemoryAdxKeyTrustStore()
        repository = FinanceRepository(db, trustStore)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun dateMillis(year: Int, monthZeroBased: Int, day: Int): Long =
        Calendar.getInstance().apply {
            set(year, monthZeroBased, day, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private suspend fun seedAccount(
        id: String = "acc_main",
        name: String = "Conta Principal",
        type: AccountType = AccountType.CHECKING,
        initialBalanceCents: Long = 100_000L
    ): AccountEntity {
        val acc = AccountEntity(
            id = id,
            name = name,
            institution = "Banco Teste",
            type = type,
            initialBalanceCents = initialBalanceCents,
            creditLimitCents = if (type == AccountType.CREDIT_CARD) 500_000L else 0L
        )
        db.accountDao().upsert(acc)
        return acc
    }

    // ---- 11.A CATEGORIAS E SEED ----

    @Test
    fun `ensureStructuralDefaults idempotently seeds Outro categories into existing non-empty database`() = runTest {
        // Simulate legacy existing database that already has categories except cat_inc_other and cat_exp_other
        db.categoryDao().upsert(
            CategoryEntity("cat_exp_housing", "Moradia & Contas", TransactionType.EXPENSE, "home", 0xFFFF4557)
        )
        assertEquals(1, db.categoryDao().count())

        repository.ensureStructuralDefaults()

        val all = db.categoryDao().getAllOnce()
        val expOther = all.firstOrNull { it.id == CategoryVisualCatalog.OTHER_EXPENSE_ID }
        val incOther = all.firstOrNull { it.id == CategoryVisualCatalog.OTHER_INCOME_ID }
        assertNotNull(expOther)
        assertNotNull(incOther)
        assertEquals("Outro", expOther!!.name)
        assertEquals(TransactionType.EXPENSE, expOther.type)
        assertFalse(expOther.isCustom)
        assertFalse(expOther.isArchived)
        assertEquals("Outro", incOther!!.name)
        assertEquals(TransactionType.INCOME, incOther.type)
        assertFalse(incOther.isCustom)

        // Calling again remains idempotent
        repository.ensureStructuralDefaults()
        assertEquals(all.size, db.categoryDao().getAllOnce().size)
    }

    @Test
    fun `custom category validates trim, per-type uniqueness, allows same name across types, and normalizes visual`() = runTest {
        repository.ensureStructuralDefaults()

        val blankRes = repository.createCategory("   ", TransactionType.EXPENSE, "shopping_bag", 0xFFF59E0BL)
        assertTrue(blankRes is OperationResult.Error)

        val expCreate = repository.createCategory("  Assinaturas SaaS  ", TransactionType.EXPENSE, "invalid_icon", 0x123456L)
        assertTrue(expCreate is OperationResult.Success)
        val expCat = (expCreate as OperationResult.Success).data
        assertEquals("Assinaturas SaaS", expCat.name)
        assertEquals(CategoryVisualCatalog.defaultIconFor(TransactionType.EXPENSE), expCat.iconKey)
        assertTrue(expCat.colorHex in CategoryVisualCatalog.selectableColors)
        assertTrue(expCat.isCustom)

        // Case-insensitive duplicate in same type must fail
        val dupSameType = repository.createCategory(" assinaturas saas ", TransactionType.EXPENSE, "devices", 0xFFA78BFAL)
        assertTrue(dupSameType is OperationResult.Error)

        // Same name in different type (INCOME) must succeed
        val incCreate = repository.createCategory("Assinaturas SaaS", TransactionType.INCOME, "payments", 0xFF00E676L)
        assertTrue(incCreate is OperationResult.Success)

        // Structural category cannot be renamed, archived, or deleted
        assertTrue(repository.renameCategory("cat_exp_other", "Outro Editado") is OperationResult.Error)
        assertTrue(repository.setCategoryArchived("cat_exp_other", true) is OperationResult.Error)
        assertTrue(repository.deleteCustomCategoryIfUnused("cat_exp_other") is OperationResult.Error)
    }

    @Test
    fun `archiving custom category preserves historical reports and CSV while blocking new usage`() = runTest {
        repository.ensureStructuralDefaults()
        val acc = seedAccount()
        val txDate = dateMillis(2026, Calendar.MARCH, 15)

        val catRes = repository.createCategory("Cursos & Livros", TransactionType.EXPENSE, "school", 0xFF38BDF8L)
        val cat = (catRes as OperationResult.Success).data

        val txRes = repository.createTransaction(
            title = "Curso Kotlin Avançado",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 25_000L,
            effectiveAmountCents = 25_000L,
            dateMillis = txDate,
            categoryId = cat.id,
            accountId = acc.id
        )
        assertTrue(txRes is OperationResult.Success)

        // Rename category
        val renameRes = repository.renameCategory(cat.id, "Educação Técnica")
        assertTrue(renameRes is OperationResult.Success)

        // Cannot delete custom category in use
        assertTrue(repository.deleteCustomCategoryIfUnused(cat.id) is OperationResult.Error)

        // Archive logically
        val archiveRes = repository.setCategoryArchived(cat.id, true)
        assertTrue(archiveRes is OperationResult.Success)
        assertTrue((archiveRes as OperationResult.Success).data.isArchived)

        // Cannot create new transaction with archived category
        val newTxBlocked = repository.createTransaction(
            title = "Novo Livro",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 5_000L,
            effectiveAmountCents = 5_000L,
            dateMillis = txDate,
            categoryId = cat.id,
            accountId = acc.id
        )
        assertTrue(newTxBlocked is OperationResult.Error)

        // Historical report and CSV export still reflect renamed archived category cleanly
        val categories = db.categoryDao().getAllOnce()
        val transactions = db.transactionDao().getAllOnce()
        val accounts = db.accountDao().getActiveAccountsOnce()
        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(
                type = PeriodFilterType.MONTHLY,
                referenceMillis = txDate
            )
        )
        val report = AdvancedReportsCalculator.compute(
            accounts = accounts,
            categories = categories,
            transactions = transactions,
            filter = filter
        )
        assertTrue(report.expenseByCategory.any { it.categoryId == cat.id && it.categoryName == "Educação Técnica" && it.amountCents == 25_000L })

        val csv = ReportCsvExporter.generateCsv(
            context = ReportExportContext(report = report, accounts = accounts, categories = categories, transactions = transactions),
            dataset = CsvExportDataset.EXPENSES
        ).content
        assertTrue(csv.contains("Educação Técnica"))
        assertTrue(csv.contains("Curso Kotlin Avançado"))
    }

    // ---- 11.B EDIÇÃO DE LANÇAMENTOS E RECÁLCULO DE SALDOS ----

    @Test
    fun `editing manual transaction recalculates balances across accounts, types, statuses, and credit cards`() = runTest {
        repository.ensureStructuralDefaults()
        val checking = seedAccount("acc_chk", "Conta Corrente", AccountType.CHECKING, initialBalanceCents = 100_000L)
        val savings = seedAccount("acc_sav", "Poupança", AccountType.SAVINGS, initialBalanceCents = 50_000L)
        val card = seedAccount("acc_card", "Cartão Black", AccountType.CREDIT_CARD, initialBalanceCents = 0L)
        val txDate = dateMillis(2026, Calendar.APRIL, 10)

        // 1. Create settled expense of R$ 200,00 on checking -> checking balance = R$ 800,00
        val created = (repository.createTransaction(
            title = "Mercado",
            notes = "Compras semana",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 20_000L,
            effectiveAmountCents = 20_000L,
            dateMillis = txDate,
            categoryId = "cat_exp_food",
            accountId = checking.id
        ) as OperationResult.Success).data.first()

        assertEquals(80_000L, FinancialRulesEngine.computeAccountBalanceCents(checking, db.transactionDao().getAllOnce()))

        // 2. Edit value from R$ 200,00 -> R$ 350,00 on checking -> balance = R$ 650,00
        val editAmount = repository.updateTransaction(
            transactionId = created.id,
            title = "Mercado Atacadão",
            notes = "Compras mês",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 35_000L,
            effectiveAmountCents = 35_000L,
            competencyDateMillis = txDate,
            categoryId = "cat_exp_food",
            accountId = checking.id
        )
        assertTrue(editAmount is OperationResult.Success)
        assertEquals(65_000L, FinancialRulesEngine.computeAccountBalanceCents(checking, db.transactionDao().getAllOnce()))

        // 3. Move to savings account -> checking = R$ 1.000,00, savings = R$ 150,00
        val moveAcc = repository.updateTransaction(
            transactionId = created.id,
            title = "Mercado Atacadão",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 35_000L,
            effectiveAmountCents = 35_000L,
            competencyDateMillis = txDate,
            categoryId = "cat_exp_food",
            accountId = savings.id
        )
        assertTrue(moveAcc is OperationResult.Success)
        val afterMove = db.transactionDao().getAllOnce()
        assertEquals(100_000L, FinancialRulesEngine.computeAccountBalanceCents(checking, afterMove))
        assertEquals(15_000L, FinancialRulesEngine.computeAccountBalanceCents(savings, afterMove))

        // 4. Convert EXPENSE -> INCOME on savings -> savings = R$ 500,00 + R$ 350,00 = R$ 850,00
        val switchType = repository.updateTransaction(
            transactionId = created.id,
            title = "Reembolso Fornecedor",
            notes = "",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 35_000L,
            effectiveAmountCents = 35_000L,
            competencyDateMillis = txDate,
            categoryId = "cat_inc_other",
            accountId = savings.id
        )
        assertTrue(switchType is OperationResult.Success)
        assertEquals(85_000L, FinancialRulesEngine.computeAccountBalanceCents(savings, db.transactionDao().getAllOnce()))

        // 5. Revert SETTLED -> PLANNED -> effectiveAmountCents = 0, settlementDateMillis = null, savings back to R$ 500,00
        val revertStatus = repository.updateTransaction(
            transactionId = created.id,
            title = "Reembolso Fornecedor",
            notes = "",
            type = TransactionType.INCOME,
            status = TransactionStatus.PLANNED,
            plannedAmountCents = 35_000L,
            effectiveAmountCents = 35_000L, // ignored/normalized to 0 for PLANNED
            competencyDateMillis = txDate,
            categoryId = "cat_inc_other",
            accountId = savings.id
        )
        assertTrue(revertStatus is OperationResult.Success)
        val revertedTx = (revertStatus as OperationResult.Success).data
        assertEquals(0L, revertedTx.effectiveAmountCents)
        assertEquals(null, revertedTx.settlementDateMillis)
        assertEquals(50_000L, FinancialRulesEngine.computeAccountBalanceCents(savings, db.transactionDao().getAllOnce()))

        // 6. Credit card expense edit recalculates card invoice
        val cardTx = (repository.createTransaction(
            title = "Monitor Ultrawide",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 120_000L,
            effectiveAmountCents = 120_000L,
            dateMillis = txDate,
            categoryId = "cat_exp_tech",
            accountId = card.id
        ) as OperationResult.Success).data.first()
        assertEquals(120_000L, FinancialRulesEngine.computeAccountBalanceCents(card, db.transactionDao().getAllOnce()))

        repository.updateTransaction(
            transactionId = cardTx.id,
            title = "Monitor Ultrawide",
            notes = "Desconto aplicado",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 95_000L,
            effectiveAmountCents = 95_000L,
            competencyDateMillis = txDate,
            categoryId = "cat_exp_tech",
            accountId = card.id
        )
        assertEquals(95_000L, FinancialRulesEngine.computeAccountBalanceCents(card, db.transactionDao().getAllOnce()))
    }

    @Test
    fun `closed period blocks edit on original or destination date and installment edit preserves group`() = runTest {
        repository.ensureStructuralDefaults()
        val acc = seedAccount()
        val febDate = dateMillis(2026, Calendar.FEBRUARY, 10)
        val marDate = dateMillis(2026, Calendar.MARCH, 10)

        // Create 3 installments (Feb, Mar, Apr)
        val installments = (repository.createTransaction(
            title = "Notebook Parcelado",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 300_000L,
            effectiveAmountCents = 100_000L,
            dateMillis = febDate,
            categoryId = "cat_exp_tech",
            accountId = acc.id,
            installments = 3
        ) as OperationResult.Success).data
        assertEquals(3, installments.size)
        val second = installments[1]
        val groupId = second.installmentGroupId
        assertNotNull(groupId)

        // Close February -> moving an OPEN March item INTO closed Feb must be blocked
        db.periodDao().upsert(FinancialPeriodEntity("2026-02", PeriodStatus.CLOSED))
        val moveIntoClosed = repository.updateTransaction(
            transactionId = second.id,
            title = second.title,
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 120_000L,
            effectiveAmountCents = 120_000L,
            competencyDateMillis = febDate,
            categoryId = "cat_exp_tech",
            accountId = acc.id
        )
        assertTrue(moveIntoClosed is OperationResult.PeriodConflict)

        // Close March -> editing March item (even moving to OPEN May) must be blocked by original date
        db.periodDao().upsert(FinancialPeriodEntity("2026-03", PeriodStatus.RECONCILED))
        val mayDate = dateMillis(2026, Calendar.MAY, 10)
        val moveOutOfClosed = repository.updateTransaction(
            transactionId = second.id,
            title = second.title,
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 120_000L,
            effectiveAmountCents = 120_000L,
            competencyDateMillis = mayDate,
            categoryId = "cat_exp_tech",
            accountId = acc.id
        )
        assertTrue(moveOutOfClosed is OperationResult.PeriodConflict)

        // With explicit manualPeriodOverride = true -> succeeds and updates ONLY installment 2/3
        val overrideEdit = repository.updateTransaction(
            transactionId = second.id,
            title = "Notebook Parcelado (2/3) Ajustado",
            notes = "Tarifa extra",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 120_000L,
            effectiveAmountCents = 120_000L,
            competencyDateMillis = marDate,
            categoryId = "cat_exp_tech",
            accountId = acc.id,
            manualPeriodOverride = true
        )
        assertTrue(overrideEdit is OperationResult.Success)
        val updated2 = (overrideEdit as OperationResult.Success).data
        assertEquals(groupId, updated2.installmentGroupId)
        assertEquals(2, updated2.installmentIndex)
        assertEquals(3, updated2.installmentTotal)
        assertEquals(120_000L, updated2.plannedAmountCents)

        // Installments 1/3 and 3/3 remain untouched
        assertEquals(100_000L, db.transactionDao().getById(installments[0].id)!!.plannedAmountCents)
        assertEquals(100_000L, db.transactionDao().getById(installments[2].id)!!.plannedAmountCents)
    }

    @Test
    fun `self deduplication does not block editing same transaction but blocks matching another rapid tx`() = runTest {
        repository.ensureStructuralDefaults()
        val acc = seedAccount()
        val txDate = dateMillis(2026, Calendar.MAY, 5)

        val tx1 = (repository.createTransaction(
            title = "Almoço Executivo",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 4_500L,
            effectiveAmountCents = 4_500L,
            dateMillis = txDate,
            categoryId = "cat_exp_food",
            accountId = acc.id
        ) as OperationResult.Success).data.first()

        // Editing notes on same tx1 must NOT trigger duplicate against itself
        val selfEdit = repository.updateTransaction(
            transactionId = tx1.id,
            title = "Almoço Executivo",
            notes = "Com nota fiscal",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 4_500L,
            effectiveAmountCents = 4_500L,
            competencyDateMillis = txDate,
            categoryId = "cat_exp_food",
            accountId = acc.id
        )
        assertTrue(selfEdit is OperationResult.Success)

        // Create second distinct tx2, then try editing tx2 to become identical to tx1 within 60s -> blocked
        val tx2 = (repository.createTransaction(
            title = "Café",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 1_200L,
            effectiveAmountCents = 1_200L,
            dateMillis = txDate,
            categoryId = "cat_exp_food",
            accountId = acc.id
        ) as OperationResult.Success).data.first()

        val dupEdit = repository.updateTransaction(
            transactionId = tx2.id,
            title = "Almoço Executivo",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 4_500L,
            effectiveAmountCents = 4_500L,
            competencyDateMillis = txDate,
            categoryId = "cat_exp_food",
            accountId = acc.id
        )
        assertTrue(dupEdit is OperationResult.Error)
    }

    // ---- 11.C EXCLUSÃO LÓGICA E PROTEÇÕES ----

    @Test
    fun `logical delete marks transaction CANCELLED, reverses cash impact, and guards closed periods and linked entities`() = runTest {
        repository.ensureStructuralDefaults()
        val acc = seedAccount(initialBalanceCents = 100_000L)
        val txDate = dateMillis(2026, Calendar.MAY, 12)

        val tx = (repository.createTransaction(
            title = "Freela Design",
            notes = "",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 40_000L,
            effectiveAmountCents = 40_000L,
            dateMillis = txDate,
            categoryId = "cat_inc_services",
            accountId = acc.id
        ) as OperationResult.Success).data.first()
        assertEquals(140_000L, FinancialRulesEngine.computeAccountBalanceCents(acc, db.transactionDao().getAllOnce()))

        // Close May -> cancel must return PeriodConflict
        db.periodDao().upsert(FinancialPeriodEntity("2026-05", PeriodStatus.CLOSED))
        val blockedPeriodCancel = repository.cancelTransaction(tx.id, reason = "Erro lançamento")
        assertTrue(blockedPeriodCancel is OperationResult.PeriodConflict)

        // Override -> logical delete sets CANCELLED without physical removal and restores balance
        val cancelOk = repository.cancelTransaction(tx.id, reason = "Duplicidade manual", manualPeriodOverride = true)
        assertTrue(cancelOk is OperationResult.Success)
        val persisted = db.transactionDao().getById(tx.id)
        assertNotNull(persisted)
        assertEquals(TransactionStatus.CANCELLED, persisted!!.status)
        assertEquals(100_000L, FinancialRulesEngine.computeAccountBalanceCents(acc, db.transactionDao().getAllOnce()))

        // Protected: AUTOVEX_ADX transaction cannot be edited or cancelled
        val adxTx = TransactionEntity(
            title = "Receita ADX Importada",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 15_000L,
            effectiveAmountCents = 15_000L,
            competencyDateMillis = txDate,
            settlementDateMillis = txDate,
            categoryId = "cat_inc_reimb",
            accountId = acc.id,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX,
            externalRecordId = "avx-123",
            syncState = SyncState.SYNCED
        )
        db.transactionDao().upsert(adxTx)
        assertTrue(
            repository.updateTransaction(
                adxTx.id, "Alterado", "", TransactionType.INCOME, TransactionStatus.SETTLED,
                20_000L, 20_000L, txDate, null, "cat_inc_reimb", acc.id, manualPeriodOverride = true
            ) is OperationResult.Error
        )
        assertTrue(repository.cancelTransaction(adxTx.id, manualPeriodOverride = true) is OperationResult.Error)

        // Protected: Linked Reimbursement & VehicleEvent transactions cannot be edited or cancelled
        val reimbTx = TransactionEntity(
            title = "Reembolso Vinculado",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 8_000L,
            effectiveAmountCents = 8_000L,
            competencyDateMillis = txDate,
            settlementDateMillis = txDate,
            categoryId = "cat_inc_reimb",
            accountId = acc.id,
            reimbursementId = "reimb_1"
        )
        db.transactionDao().upsert(reimbTx)
        db.reimbursementDao().upsert(
            ReimbursementEntity(
                id = "reimb_1",
                vehicleId = "veh_1",
                vehicleEventId = "ev_1",
                description = "Reembolso",
                distanceKm = 50.0,
                ratePerKmCents = 160L,
                amountDueCents = 8_000L,
                amountReceivedCents = 8_000L,
                status = ReimbursementStatus.RECEIVED,
                linkedCashFlowTransactionId = reimbTx.id
            )
        )
        assertTrue(repository.cancelTransaction(reimbTx.id, manualPeriodOverride = true) is OperationResult.Error)

        val vehTx = TransactionEntity(
            title = "Abastecimento Veículo",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 22_000L,
            effectiveAmountCents = 22_000L,
            competencyDateMillis = txDate,
            settlementDateMillis = txDate,
            categoryId = "cat_exp_fuel",
            accountId = acc.id,
            vehicleId = "veh_1",
            vehicleCostType = VehicleCostType.FUEL
        )
        db.transactionDao().upsert(vehTx)
        db.vehicleDao().upsertEvent(
            VehicleEventEntity(
                id = "ev_fuel_1",
                vehicleId = "veh_1",
                costType = VehicleCostType.FUEL,
                description = "Abastecimento",
                totalAmountCents = 22_000L,
                eventDateMillis = txDate,
                linkedTransactionId = vehTx.id
            )
        )
        assertTrue(repository.cancelTransaction(vehTx.id, manualPeriodOverride = true) is OperationResult.Error)
    }

    // ---- 11.D HISTÓRICO POR LANÇAMENTO & PARSER LEGADO ----

    @Test
    fun `per-transaction history retains structured diffs beyond global LIMIT 60 and parses legacy logs`() = runTest {
        repository.ensureStructuralDefaults()
        val acc = seedAccount()
        val txDate = dateMillis(2026, Calendar.JUNE, 2)

        val created = (repository.createTransaction(
            title = "Internet Fibra",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.PLANNED,
            plannedAmountCents = 11_000L,
            effectiveAmountCents = 0L,
            dateMillis = txDate,
            categoryId = "cat_exp_tech",
            accountId = acc.id,
            installments = 2
        ) as OperationResult.Success).data

        // Each installment has its own CREATE log
        assertEquals(1, repository.getTransactionAuditLogsOnce(created[0].id).size)
        assertEquals(1, repository.getTransactionAuditLogsOnce(created[1].id).size)

        val targetTx = created[0]

        // Insert > 65 unrelated audit logs (would push targetTx out of global LIMIT 60)
        repeat(70) { idx ->
            db.auditLogDao().insert(
                AuditLogEntity(
                    entityType = "TRANSACTION",
                    entityId = "other_$idx",
                    action = "CREATE",
                    summary = "Evento paralelo #$idx",
                    timestampMillis = System.currentTimeMillis() + idx
                )
            )
        }

        // Edit targetTx
        repository.updateTransaction(
            transactionId = targetTx.id,
            title = "Internet Fibra 1Gbps",
            notes = "Upgrade plano",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.PARTIALLY_SETTLED,
            plannedAmountCents = 13_000L,
            effectiveAmountCents = 6_000L,
            competencyDateMillis = txDate,
            categoryId = "cat_exp_other",
            accountId = acc.id
        )

        // Settle remaining
        repository.settleTransaction(targetTx.id, 7_000L)

        // Cancel
        repository.cancelTransaction(targetTx.id, reason = "Plano cancelado")

        val txLogs = repository.observeTransactionAuditLogs(targetTx.id).first()
        assertEquals(4, txLogs.size)
        assertEquals(listOf("CREATE", "UPDATE", "SETTLE", "CANCEL"), txLogs.map { it.action })

        val updateDetail = AuditLogFormatter.parse(txLogs[1].summary)
        assertTrue(updateDetail.isStructuredJson)
        assertTrue(updateDetail.changes.any { it.field == "Descrição" && it.oldValue == "Internet Fibra (1/2)" && it.newValue == "Internet Fibra 1Gbps" })
        assertTrue(updateDetail.changes.any { it.field == "Categoria" && it.oldValue == "Tecnologia & Assinaturas" && it.newValue == "Outro" })

        // Legacy plain-text compatibility
        val legacyParsed = AuditLogFormatter.parse("EXPENSE: 'Antigo' (R$ 50,00)")
        assertFalse(legacyParsed.isStructuredJson)
        assertEquals("EXPENSE: 'Antigo' (R$ 50,00)", legacyParsed.headline)
        assertTrue(legacyParsed.changes.isEmpty())
    }

    // ---- 11.E MIGRAÇÃO V2 -> V3 & INTEROPERABILIDADE ADX ----

    @Test
    fun `migration 2 to 3 preserves existing data and adds isArchived column cleanly`() {
        val dbFile = File(context.cacheDir, "migration_v2_v3_test.db")
        if (dbFile.exists()) dbFile.delete()

        val sqliteDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        sqliteDb.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `categories` (
                `id` TEXT NOT NULL,
                `name` TEXT NOT NULL,
                `type` TEXT NOT NULL,
                `iconKey` TEXT NOT NULL,
                `colorHex` INTEGER NOT NULL,
                `isVehicleCategory` INTEGER NOT NULL,
                `isCustom` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent()
        )
        sqliteDb.execSQL(
            "INSERT INTO `categories` (`id`, `name`, `type`, `iconKey`, `colorHex`, `isVehicleCategory`, `isCustom`) VALUES ('cat_legacy_1', 'Legada', 'EXPENSE', 'home', 4294919511, 0, 1)"
        )
        sqliteDb.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `audit_logs` (
                `id` TEXT NOT NULL,
                `entityType` TEXT NOT NULL,
                `entityId` TEXT NOT NULL,
                `action` TEXT NOT NULL,
                `summary` TEXT NOT NULL,
                `actor` TEXT NOT NULL,
                `timestampMillis` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent()
        )
        sqliteDb.version = 2
        sqliteDb.close()

        val helper: SupportSQLiteOpenHelper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                    override fun onCreate(db: SupportSQLiteDatabase) {}
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        VexFinDatabase.MIGRATION_2_3.migrate(db)
                    }
                })
                .build()
        )

        val migrated = helper.writableDatabase
        migrated.query("SELECT id, name, isArchived FROM categories WHERE id = 'cat_legacy_1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Legada", c.getString(1))
            assertEquals(0, c.getInt(2))
        }
        migrated.query("SELECT name FROM sqlite_master WHERE type='index' AND name='index_audit_logs_entityType_entityId'").use { c ->
            assertTrue(c.moveToFirst())
        }
        helper.close()
        dbFile.delete()
    }

    @Test
    fun `adx import protects imported records and subsequent ADX update leaves manual entries and custom categories untouched`() = runTest {
        repository.ensureStructuralDefaults()
        val acc = seedAccount()
        val senderKp = AdxCryptoSecurity.generateEphemeralP256KeyPair()
        val senderPubBase64 = Base64.getEncoder().encodeToString(senderKp.public.encoded)
        assertTrue(repository.registerTrustedAutovexPublicKey(senderPubBase64) is OperationResult.Success)

        // Create manual custom category & manual transaction first
        val customCat = (repository.createCategory("Consultoria Local", TransactionType.EXPENSE, "work", 0xFF38BDF8L) as OperationResult.Success).data
        val manualTx = (repository.createTransaction(
            title = "Serviço Local",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 12_000L,
            effectiveAmountCents = 12_000L,
            dateMillis = dateMillis(2026, Calendar.MARCH, 20),
            categoryId = customCat.id,
            accountId = acc.id
        ) as OperationResult.Success).data.first()

        // Import valid ADX 1.0 FULL package with a vehicle + fuel expense
        val vehUuid = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1"
        val fuelUuid = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa2"
        val fuelDate = dateMillis(2026, Calendar.MARCH, 21)
        val pkg1 = buildSignedAdxPackageZip(
            senderKp = senderKp,
            packageId = "pkg-full-01",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "2",
            activeUuids = listOf(vehUuid, fuelUuid),
            entitiesByType = mapOf(
                "vehicles" to listOf(
                    adxRecord(
                        syncUuid = vehUuid,
                        changeSequence = 1L,
                        recordVersion = 1L,
                        fields = mapOf(
                            "name" to AdxJsonValue.Str("Fiorino"),
                            "plate" to AdxJsonValue.Str("AVX1A23"),
                            "odometerKm" to AdxJsonValue.Num("15000.0"),
                            "reimbursementRatePerKmCents" to AdxJsonValue.Num("99")
                        )
                    )
                ),
                "fuel_entries" to listOf(
                    adxRecord(
                        syncUuid = fuelUuid,
                        changeSequence = 2L,
                        recordVersion = 1L,
                        fields = mapOf(
                            "vehicleUuid" to AdxJsonValue.Str(vehUuid),
                            "amountCents" to AdxJsonValue.Num("18500"),
                            "liters" to AdxJsonValue.Num("32.0"),
                            "fuelStation" to AdxJsonValue.Str("Posto AutoVex"),
                            "eventDateMillis" to AdxJsonValue.Num(fuelDate.toString())
                        )
                    )
                )
            )
        )
        val preview1 = repository.inspectAdxPackage("pkg1.adx", pkg1)
        assertTrue(preview1.canConfirmImport)
        val receipt1 = repository.commitAdxPackage(preview1.parsedPackage!!, context.cacheDir)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, receipt1.overallStatus)

        val importedFuelTx = db.transactionDao().getAllOnce().firstOrNull {
            it.externalSource == ExternalSourceSystem.AUTOVEX_ADX && it.plannedAmountCents == 18_500L
        }
        assertNotNull(importedFuelTx)

        // Attempt manual edit or cancel of ADX record must fail
        assertTrue(
            repository.updateTransaction(
                importedFuelTx!!.id, "Editado", "", TransactionType.EXPENSE, TransactionStatus.SETTLED,
                19_000L, 19_000L, importedFuelTx.competencyDateMillis, null,
                importedFuelTx.categoryId, importedFuelTx.accountId
            ) is OperationResult.Error
        )
        assertTrue(repository.cancelTransaction(importedFuelTx.id) is OperationResult.Error)

        // Import incremental ADX package updating fuel record from 18500 -> 19200
        val pkg2 = buildSignedAdxPackageZip(
            senderKp = senderKp,
            packageId = "pkg-delta-02",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "2",
            sourceCursorEnd = "3",
            activeUuids = listOf(vehUuid, fuelUuid),
            entitiesByType = mapOf(
                "fuel_entries" to listOf(
                    adxRecord(
                        syncUuid = fuelUuid,
                        changeSequence = 3L,
                        recordVersion = 2L,
                        fields = mapOf(
                            "vehicleUuid" to AdxJsonValue.Str(vehUuid),
                            "amountCents" to AdxJsonValue.Num("19200"),
                            "liters" to AdxJsonValue.Num("33.0"),
                            "fuelStation" to AdxJsonValue.Str("Posto AutoVex Ajustado"),
                            "eventDateMillis" to AdxJsonValue.Num(fuelDate.toString())
                        )
                    )
                )
            )
        )
        val preview2 = repository.inspectAdxPackage("pkg2.adx", pkg2)
        assertTrue(preview2.canConfirmImport)
        val receipt2 = repository.commitAdxPackage(preview2.parsedPackage!!, context.cacheDir)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, receipt2.overallStatus)

        val updatedFuelTx = db.transactionDao().getById(importedFuelTx.id)
        assertEquals(19_200L, updatedFuelTx!!.plannedAmountCents)

        // Manual transaction & custom category remain 100% untouched
        assertEquals(12_000L, db.transactionDao().getById(manualTx.id)!!.plannedAmountCents)
        assertEquals("Consultoria Local", db.categoryDao().getById(customCat.id)!!.name)
    }

    private fun adxRecord(
        syncUuid: String,
        changeSequence: Long,
        recordVersion: Long,
        fields: Map<String, AdxJsonValue>
    ): AdxJsonValue.Obj {
        val dataObj = AdxJsonValue.Obj(LinkedHashMap(fields))
        val digest = AdxCryptoSecurity.computeCanonicalDigest(dataObj)
        return AdxJsonValue.Obj(
            linkedMapOf(
                "syncUuid" to AdxJsonValue.Str(syncUuid),
                "changeId" to AdxJsonValue.Str("chg-$changeSequence"),
                "changeSequence" to AdxJsonValue.Num(changeSequence.toString()),
                "recordVersion" to AdxJsonValue.Num(recordVersion.toString()),
                "contentDigest" to AdxJsonValue.Str(digest),
                "data" to dataObj
            )
        )
    }

    private fun buildSignedAdxPackageZip(
        senderKp: KeyPair,
        packageId: String,
        syncType: AdxSyncType,
        sourceCursorStart: String,
        sourceCursorEnd: String,
        activeUuids: List<String>,
        entitiesByType: Map<String, List<AdxJsonValue.Obj>>
    ): ByteArray {
        val files = linkedMapOf<String, ByteArray>()
        val entityCountsMap = linkedMapOf<String, AdxJsonValue>()
        entitiesByType.forEach { (entityType, records) ->
            entityCountsMap[entityType] = AdxJsonValue.Num(records.size.toString())
            val json = AdxCanonicalJson.canonicalize(AdxJsonValue.Obj(linkedMapOf("records" to AdxJsonValue.Arr(records))))
            files["entities/$entityType.json"] = json.toByteArray(StandardCharsets.UTF_8)
        }
        val exportedAt = 1770000000000L
        val manifestFields = linkedMapOf<String, AdxJsonValue>(
            "protocol_version" to AdxJsonValue.Str(AdxProtocolConstants.SUPPORTED_PROTOCOL_VERSION),
            "package_id" to AdxJsonValue.Str(packageId),
            "source_app" to AdxJsonValue.Str(AdxProtocolConstants.EXPECTED_SOURCE_APP),
            "destination_app" to AdxJsonValue.Str(AdxProtocolConstants.DESTINATION_APP),
            "profile" to AdxJsonValue.Str(AdxProtocolConstants.PROFILE_FINANCIAL_CORE),
            "sync_type" to AdxJsonValue.Str(syncType.name),
            "exported_at_millis" to AdxJsonValue.Num(exportedAt.toString()),
            "source_cursor_start" to AdxJsonValue.Str(sourceCursorStart),
            "source_cursor_end" to AdxJsonValue.Str(sourceCursorEnd),
            "active_uuids" to AdxJsonValue.Arr(activeUuids.map { AdxJsonValue.Str(it) }),
            "entity_counts" to AdxJsonValue.Obj(entityCountsMap)
        )
        files["manifest.json"] = AdxCanonicalJson.canonicalize(AdxJsonValue.Obj(manifestFields)).toByteArray(StandardCharsets.UTF_8)
        files["relationships/links.json"] = AdxCanonicalJson.canonicalize(
            AdxJsonValue.Obj(linkedMapOf("links" to AdxJsonValue.Arr(emptyList())))
        ).toByteArray(StandardCharsets.UTF_8)
        files["deletions/tombstones.json"] = AdxCanonicalJson.canonicalize(
            AdxJsonValue.Obj(linkedMapOf("tombstones" to AdxJsonValue.Arr(emptyList())))
        ).toByteArray(StandardCharsets.UTF_8)
        files["attachments/index.json"] = AdxCanonicalJson.canonicalize(
            AdxJsonValue.Obj(linkedMapOf("attachments" to AdxJsonValue.Arr(emptyList())))
        ).toByteArray(StandardCharsets.UTF_8)

        val fileHashes = linkedMapOf<String, String>()
        files.forEach { (path, bytes) -> fileHashes[path] = AdxCryptoSecurity.sha256Hex(bytes) }
        val rootDigest = AdxCryptoSecurity.computeFramedRootDigest(fileHashes)
        val manifestForSig = AdxManifestV1(
            protocolVersion = AdxProtocolConstants.SUPPORTED_PROTOCOL_VERSION,
            packageId = packageId,
            sourceApp = AdxProtocolConstants.EXPECTED_SOURCE_APP,
            destinationApp = AdxProtocolConstants.DESTINATION_APP,
            profile = AdxProtocolConstants.PROFILE_FINANCIAL_CORE,
            syncType = syncType,
            exportedAtMillis = exportedAt
        )
        val sigPayload = AdxPackageReader.buildSignaturePayload(manifestForSig, rootDigest)
        val signatureBase64 = Base64.getEncoder().encodeToString(
            AdxCryptoSecurity.signBytes(senderKp.private, sigPayload)
        )
        val integrityObj = AdxJsonValue.Obj(
            linkedMapOf(
                "framing" to AdxJsonValue.Str(AdxCryptoSecurity.ROOT_FRAMING_V1),
                "hash_algorithm" to AdxJsonValue.Str("SHA-256"),
                "root_digest" to AdxJsonValue.Str(rootDigest),
                "signature_algorithm" to AdxJsonValue.Str(AdxCryptoSecurity.SIGNATURE_ALGORITHM_LABEL),
                "signature_base64" to AdxJsonValue.Str(signatureBase64),
                "files" to AdxJsonValue.Obj(
                    fileHashes.entries.associate { (k, v) -> k to AdxJsonValue.Str(v) }.let { LinkedHashMap(it) }
                )
            )
        )
        files["integrity.json"] = AdxCanonicalJson.canonicalize(integrityObj).toByteArray(StandardCharsets.UTF_8)

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos, StandardCharsets.UTF_8).use { zos ->
            files.forEach { (path, data) ->
                zos.putNextEntry(ZipEntry(path))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
