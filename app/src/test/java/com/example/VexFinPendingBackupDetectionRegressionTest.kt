package com.example

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.example.data.backup.VexFinBackupControlStore
import com.example.data.backup.VexFinBackupCoordinator
import com.example.data.backup.VexFinBackupManager
import com.example.data.backup.VexFinTransactionRunner
import com.example.data.local.RoomSqliteRevisionSource
import com.example.data.local.TransactionEntity
import com.example.data.local.VexFinDatabase
import com.example.data.repository.FinanceRepository
import com.example.data.repository.OperationResult
import com.example.domain.backup.AutoBackupStatus
import com.example.domain.backup.ManualBackupStatus
import com.example.domain.model.AccountType
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.integration.adx.InMemoryAdxKeyTrustStore
import com.example.ui.backup.VexFinBackupUiController
import com.example.ui.backup.VexFinBackupUiState
import com.example.ui.backup.VexFinSafWriteTarget
import com.example.ui.components.VexFinBackupSection
import com.example.ui.components.VexFinGlobalManualBackupPendingBanner
import com.example.ui.theme.VexFinTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Targeted regression suite proving end-to-end detection, persistence, Demo-mode parity,
 * auto/manual independence, rollback safety, and immediate live Compose UI updates for
 * pending manual ".vexfin" backups after adding incomes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VexFinPendingBackupDetectionRegressionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: VexFinDatabase
    private lateinit var filesDir: File
    private lateinit var revisionSource: RoomSqliteRevisionSource
    private lateinit var backupManager: VexFinBackupManager
    private lateinit var coordinatorScope: CoroutineScope
    private lateinit var coordinator: VexFinBackupCoordinator
    private lateinit var uiController: VexFinBackupUiController
    private lateinit var repository: FinanceRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        filesDir = File(context.cacheDir, "vexfin_pending_reg_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
        database = Room.inMemoryDatabaseBuilder(context, VexFinDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(VexFinDatabase.createRevisionCallback())
            .build()

        revisionSource = RoomSqliteRevisionSource(database)
        val trustStore = InMemoryAdxKeyTrustStore()

        backupManager = VexFinBackupManager(
            backupDao = database.backupDao(),
            transactionRunner = object : VexFinTransactionRunner {
                override suspend fun <R> runInTransaction(block: suspend () -> R): R =
                    database.withTransaction { block() }
            },
            filesDir = filesDir,
            adxTrustStore = trustStore,
            ioDispatcher = Dispatchers.Unconfined,
            revisionSource = revisionSource
        )

        coordinatorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        coordinator = VexFinBackupCoordinator(
            filesDir = filesDir,
            backupManager = backupManager,
            revisionSource = revisionSource,
            controlStore = VexFinBackupControlStore(filesDir),
            ioDispatcher = Dispatchers.Unconfined,
            scope = coordinatorScope,
            debounceMillis = 60_000L // Controlled auto-backup execution inside tests
        )

        uiController = VexFinBackupUiController(
            backupManager = backupManager,
            ioDispatcher = Dispatchers.Unconfined,
            backupCoordinator = coordinator
        )

        repository = FinanceRepository(
            db = database,
            adxTrustStore = trustStore,
            onDataCommitted = { reason ->
                runBlocking {
                    coordinator.onDatabaseCommitted(reasonOverride = reason)
                    if (coordinator.state.value.manualBackupPending) {
                        uiController.clearStaleExportSuccessIfPending()
                    }
                }
            }
        )

        runBlocking {
            repository.ensureStructuralDefaults()
            coordinator.initializeAndSyncWithDatabase()
        }
    }

    @After
    fun tearDown() {
        coordinatorScope.cancel()
        database.close()
        filesDir.deleteRecursively()
    }

    private class InMemorySafWriteTarget(
        override val displayName: String = "manual_test_backup.vexfin"
    ) : VexFinSafWriteTarget {
        private var writtenBytes: ByteArray = ByteArray(0)

        override fun openOutputStream(): OutputStream = object : ByteArrayOutputStream() {
            override fun close() {
                super.close()
                writtenBytes = toByteArray()
            }
        }

        override fun openVerificationInputStream(): InputStream = ByteArrayInputStream(writtenBytes)

        override fun queryWrittenSizeBytes(): Long = writtenBytes.size.toLong()
    }

    private suspend fun performValidatedManualExport(fileName: String = "vexfin_manual.vexfin") {
        val prepared = uiController.startExportPreparation()
        assertTrue("Expected manual export preparation to succeed", prepared)
        val target = InMemorySafWriteTarget(fileName)
        uiController.completeExportToSafTarget(target)
        assertTrue(
            "Expected manual export to reach Success, got: ${uiController.uiState.value}",
            uiController.uiState.value is VexFinBackupUiState.Success
        )
    }

    // -------------------------------------------------------------------------
    // Scenario 1: Manual backup validated -> add income -> manual pending active
    // -------------------------------------------------------------------------
    @Test
    fun `scenario 1 - validated manual backup then add income immediately reactivates manualBackupPending`() = runBlocking {
        val accResult = repository.createAccount(
            name = "Conta Corrente Principal",
            institution = "Banco Teste",
            type = AccountType.CHECKING,
            initialBalanceCents = 100_000L
        )
        assertTrue(accResult is OperationResult.Success)
        val accountId = (accResult as OperationResult.Success).data.id

        performValidatedManualExport("export_real_1.vexfin")
        val afterExport = coordinator.state.value
        assertFalse("Manual pending must be cleared after validated export", afterExport.manualBackupPending)
        assertEquals(ManualBackupStatus.VALIDATED, afterExport.manualBackupStatus)
        val exportedRev = afterExport.lastManualBackupRevision
        assertTrue("Exported revision should be > 0", exportedRev > 0L)

        // Add new Income via normal FinanceRepository.createTransaction
        val incomeRes = repository.createTransaction(
            title = "Consultoria Técnica",
            notes = "Honorários mensais",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 450_000L,
            effectiveAmountCents = 450_000L,
            dateMillis = System.currentTimeMillis(),
            categoryId = "cat_inc_services",
            accountId = accountId
        )
        assertTrue("Income creation should succeed", incomeRes is OperationResult.Success)

        val afterIncome = coordinator.state.value
        assertTrue(
            "SQLite revision must advance after committed income (before=$exportedRev, after=${afterIncome.currentRevision})",
            afterIncome.currentRevision > exportedRev
        )
        assertTrue("manualBackupPending MUST become true after new income", afterIncome.manualBackupPending)
        assertEquals(ManualBackupStatus.PENDING, afterIncome.manualBackupStatus)
        assertEquals(exportedRev, afterIncome.lastManualBackupRevision)
    }

    // -------------------------------------------------------------------------
    // Scenario 2: Demo mode enabled -> manual backup -> add income -> pending active
    // -------------------------------------------------------------------------
    @Test
    fun `scenario 2 - demo mode active then validated manual export then add income reactivates manualBackupPending`() = runBlocking {
        repository.loadExplicitDemoDataset()
        assertTrue(
            "Loading demo data should mark manual backup pending before first export",
            coordinator.state.value.manualBackupPending
        )

        performValidatedManualExport("export_demo_1.vexfin")
        assertFalse(
            "Manual pending must be false right after validated export in Demo mode",
            coordinator.state.value.manualBackupPending
        )
        val exportedRev = coordinator.state.value.lastManualBackupRevision
        assertTrue(uiController.uiState.value is VexFinBackupUiState.Success)

        // Add a new Income using the Demo checking account (exact user reproduction path!)
        val incomeRes = repository.createTransaction(
            title = "Receita Extra Demo",
            notes = "Teste real com modo Demo",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 125_000L,
            effectiveAmountCents = 125_000L,
            dateMillis = System.currentTimeMillis(),
            categoryId = "cat_inc_salary",
            accountId = "demo_acc_checking"
        )
        assertTrue("Income creation in Demo mode must succeed", incomeRes is OperationResult.Success)

        val afterIncome = coordinator.state.value
        assertTrue("Revision must advance in Demo mode", afterIncome.currentRevision > exportedRev)
        assertTrue("Demo mode MUST NOT suppress manualBackupPending", afterIncome.manualBackupPending)
        assertEquals(ManualBackupStatus.PENDING, afterIncome.manualBackupStatus)
        assertFalse(
            "Stale green export Success banner must be dismissed once new income invalidates it",
            uiController.uiState.value is VexFinBackupUiState.Success
        )
    }

    // -------------------------------------------------------------------------
    // Scenario 3: Auto-backup after adding income NEVER clears manual pending
    // -------------------------------------------------------------------------
    @Test
    fun `scenario 3 - auto backup after new income protects internally without clearing manualBackupPending`() = runBlocking {
        repository.loadExplicitDemoDataset()
        performValidatedManualExport("export_demo_before_auto.vexfin")
        val exportedRev = coordinator.state.value.lastManualBackupRevision

        val incomeRes = repository.createTransaction(
            title = "Dividendos Mensais",
            notes = "",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 85_000L,
            effectiveAmountCents = 85_000L,
            dateMillis = System.currentTimeMillis(),
            categoryId = "cat_inc_invest",
            accountId = "demo_acc_checking"
        )
        assertTrue(incomeRes is OperationResult.Success)
        assertTrue(coordinator.state.value.manualBackupPending)

        // Execute and audit internal auto-backup now
        val autoAudit = coordinator.runAutoBackupNow(triggerSource = "TEST_AUTO")
        assertNotNull("Auto-backup must produce an audit report", autoAudit)

        val afterAuto = coordinator.state.value
        assertEquals(AutoBackupStatus.VALIDATED, afterAuto.autoBackupStatus)
        assertEquals(afterAuto.currentRevision, afterAuto.lastAutoBackupRevision)
        assertTrue(
            "Auto-backup MUST NEVER clear manualBackupPending",
            afterAuto.manualBackupPending
        )
        assertEquals(ManualBackupStatus.PENDING, afterAuto.manualBackupStatus)
        assertEquals(exportedRev, afterAuto.lastManualBackupRevision)
        assertTrue(
            "showAutoProtectedManualPendingWarning should be true when auto is validated and manual is pending",
            afterAuto.showAutoProtectedManualPendingWarning
        )
    }

    // -------------------------------------------------------------------------
    // Scenario 4, 6 & 7: Immediate live Compose UI updates (no app restart),
    // clearing after re-export, and reactivation after another income
    // -------------------------------------------------------------------------
    @Test
    fun `scenarios 4, 6 and 7 - UI immediately shows pending banner on income, clears on re-export, and reappears on second income`() {
        runBlocking {
            repository.loadExplicitDemoDataset()
            performValidatedManualExport("export_ui_1.vexfin")
        }

        val expectedWarningText =
            "Dados alterados desde o último backup manual. Exporte um novo arquivo .vexfin para manter sua cópia externa atualizada."

        composeTestRule.setContent {
            VexFinTheme {
                val controlState by coordinator.state.collectAsStateWithLifecycle()
                val backupUiState by uiController.uiState.collectAsStateWithLifecycle()

                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    if (controlState.manualBackupPending) {
                        VexFinGlobalManualBackupPendingBanner(
                            controlState = controlState,
                            onOpenBackupSection = {}
                        )
                    }
                    VexFinBackupSection(
                        uiState = backupUiState,
                        onStartExport = {},
                        onExportTargetSelected = {},
                        onExportCancelled = {},
                        onStartRestoreSelect = {},
                        onRestoreSourceSelected = {},
                        onRestoreSelectCancelled = {},
                        onConfirmRestore = {},
                        onCancelRestorePreview = {},
                        onDismissStatus = {},
                        backupControlState = controlState
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        // Immediately after validated manual export: NO pending banners, green Success banner visible
        composeTestRule.onNodeWithTag("vexfin_global_manual_backup_pending_banner").assertDoesNotExist()
        composeTestRule.onNodeWithTag("vexfin_backup_pending_inline_notice").assertDoesNotExist()
        composeTestRule.onNodeWithTag("vexfin_backup_success_banner").assertExists()

        // Scenario 4: Add new Income WITHOUT restarting UI -> banner MUST appear immediately!
        runBlocking {
            val res = repository.createTransaction(
                title = "Receita ao Vivo 1",
                notes = "",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 200_000L,
                effectiveAmountCents = 200_000L,
                dateMillis = System.currentTimeMillis(),
                categoryId = "cat_inc_services",
                accountId = "demo_acc_checking"
            )
            assertTrue(res is OperationResult.Success)
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("vexfin_global_manual_backup_pending_banner")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("vexfin_backup_pending_inline_notice")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("vexfin_backup_auto_protected_manual_pending_banner")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("vexfin_backup_success_banner").assertDoesNotExist()
        composeTestRule.onNodeWithText(expectedWarningText, substring = true)

        // Scenario 6: New validated manual export -> pending banners MUST clear immediately!
        runBlocking {
            performValidatedManualExport("export_ui_2.vexfin")
        }
        composeTestRule.waitForIdle()

        assertFalse(coordinator.state.value.manualBackupPending)
        composeTestRule.onNodeWithTag("vexfin_global_manual_backup_pending_banner").assertDoesNotExist()
        composeTestRule.onNodeWithTag("vexfin_backup_pending_inline_notice").assertDoesNotExist()
        composeTestRule.onNodeWithTag("vexfin_backup_auto_protected_manual_pending_banner").assertDoesNotExist()

        // Scenario 7: Add another Income after second export -> pending banners MUST reappear immediately!
        runBlocking {
            val res2 = repository.createTransaction(
                title = "Receita ao Vivo 2",
                notes = "",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 95_000L,
                effectiveAmountCents = 95_000L,
                dateMillis = System.currentTimeMillis() + 60_000L,
                categoryId = "cat_inc_salary",
                accountId = "demo_acc_checking"
            )
            assertTrue(res2 is OperationResult.Success)
        }
        composeTestRule.waitForIdle()

        assertTrue(coordinator.state.value.manualBackupPending)
        composeTestRule.onNodeWithTag("vexfin_global_manual_backup_pending_banner")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("vexfin_backup_pending_inline_notice")
            .performScrollTo()
            .assertIsDisplayed()
    }

    // -------------------------------------------------------------------------
    // Scenario 5: Cancelled/invalid creation or rolled-back transaction -> NO false revision
    // -------------------------------------------------------------------------
    @Test
    fun `scenario 5 - invalid creation and rolled back transaction do not advance revision or set pending`() = runBlocking {
        repository.loadExplicitDemoDataset()
        performValidatedManualExport("export_rollback_guard.vexfin")
        val baselineRev = coordinator.state.value.currentRevision
        assertFalse(coordinator.state.value.manualBackupPending)

        // 5a. Validation failure (blank title / zero amount) -> zero DB write, zero revision bump
        val invalidRes = repository.createTransaction(
            title = "   ",
            notes = "",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 0L,
            effectiveAmountCents = 0L,
            dateMillis = System.currentTimeMillis(),
            categoryId = "cat_inc_salary",
            accountId = "demo_acc_checking"
        )
        assertTrue("Invalid transaction should fail validation", invalidRes is OperationResult.Error)
        assertEquals(baselineRev, revisionSource.readRevisionState().dataRevision)
        assertFalse(coordinator.state.value.manualBackupPending)

        // 5b. Rolled-back SQLite transaction after inserting a transaction row -> trigger MUST roll back too!
        var caughtRollback = false
        try {
            database.withTransaction {
                database.transactionDao().upsert(
                    TransactionEntity(
                        title = "Receita Revertida",
                        type = TransactionType.INCOME,
                        status = TransactionStatus.SETTLED,
                        plannedAmountCents = 50_000L,
                        effectiveAmountCents = 50_000L,
                        competencyDateMillis = System.currentTimeMillis(),
                        dueDateMillis = System.currentTimeMillis(),
                        categoryId = "cat_inc_salary",
                        accountId = "demo_acc_checking"
                    )
                )
                throw IllegalStateException("Forced rollback for ACID verification")
            }
        } catch (_: IllegalStateException) {
            caughtRollback = true
        }
        assertTrue("Rollback exception must be thrown", caughtRollback)

        coordinator.onDatabaseCommitted(reasonOverride = "ROLLBACK_CHECK")
        assertEquals(
            "SQLite revision must remain unchanged after rolled-back transaction",
            baselineRev,
            revisionSource.readRevisionState().dataRevision
        )
        assertEquals(baselineRev, coordinator.state.value.currentRevision)
        assertFalse(
            "manualBackupPending must remain false after rolled-back transaction",
            coordinator.state.value.manualBackupPending
        )
    }
}
