package com.example

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.example.data.backup.ManualExportAuditOutcome
import com.example.data.backup.VexFinBackupControlStore
import com.example.data.backup.VexFinBackupCoordinator
import com.example.data.backup.VexFinBackupManager
import com.example.data.local.AccountEntity
import com.example.data.local.AdxAttachmentEntity
import com.example.data.local.RoomSqliteRevisionSource
import com.example.data.local.TransactionEntity
import com.example.data.local.VexFinDatabase
import com.example.data.local.VexFinRevisionSqliteBridge
import com.example.data.repository.FinanceRepository
import com.example.data.repository.OperationResult
import com.example.domain.backup.AutoBackupStatus
import com.example.domain.backup.BackupAuditOverallStatus
import com.example.domain.backup.BackupCopyKind
import com.example.domain.backup.BackupHistoryKind
import com.example.domain.backup.MandatoryAuditStep
import com.example.domain.backup.ManualBackupStatus
import com.example.domain.backup.VexFinBackupAuditor
import com.example.domain.backup.VexFinBackupCodec
import com.example.domain.backup.VexFinBackupContract
import com.example.domain.backup.VexFinBackupRestoreOutcome
import com.example.domain.model.AccountType
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.integration.adx.AdxCryptoSecurity
import com.example.integration.adx.InMemoryAdxKeyTrustStore
import com.example.ui.backup.VexFinBackupUiController
import com.example.ui.backup.VexFinBackupUiState
import com.example.ui.backup.VexFinSafWriteTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VexFinBackupEvolutionPhase1To5Test {

    private lateinit var tempDir: File
    private lateinit var db: VexFinDatabase
    private lateinit var trustStore: InMemoryAdxKeyTrustStore
    private lateinit var revisionSource: RoomSqliteRevisionSource
    private lateinit var backupManager: VexFinBackupManager
    private lateinit var repository: FinanceRepository
    private var fakeTime = 1_780_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        tempDir = Files.createTempDirectory("vexfin_p1_5_test_").toFile()
        db = Room.inMemoryDatabaseBuilder(context, VexFinDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(VexFinDatabase.createRevisionCallback())
            .build()
        // Trigger DB open so triggers are installed before any DAO write
        VexFinRevisionSqliteBridge.ensureInstalled(db.openHelper.writableDatabase)

        trustStore = InMemoryAdxKeyTrustStore()
        revisionSource = RoomSqliteRevisionSource(db)
        backupManager = VexFinBackupManager.create(
            context = context,
            database = db,
            adxTrustStore = trustStore
        ).let {
            // Re-wrap with isolated temp filesDir so tests never pollute shared context.filesDir
            VexFinBackupManager(
                backupDao = db.backupDao(),
                transactionRunner = object : com.example.data.backup.VexFinTransactionRunner {
                    override suspend fun <R> runInTransaction(block: suspend () -> R): R =
                        db.withTransaction { block() }
                },
                filesDir = tempDir,
                appVersion = "1.0-test",
                adxTrustStore = trustStore,
                clock = { fakeTime },
                revisionSource = revisionSource
            )
        }
        repository = FinanceRepository(db = db, adxTrustStore = trustStore)
    }

    private val createdCoordinators = mutableListOf<VexFinBackupCoordinator>()

    @After
    fun tearDown() {
        createdCoordinators.forEach { it.cancelPendingDebouncedAutoBackup() }
        db.close()
        tempDir.deleteRecursively()
    }

    private fun createCoordinator(
        usableSpaceBytes: Long = 200L * 1024L * 1024L,
        debounceMillis: Long = 60_000L,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined,
        skippedSteps: () -> Set<MandatoryAuditStep> = { emptySet() }
    ): VexFinBackupCoordinator = VexFinBackupCoordinator(
        filesDir = tempDir,
        backupManager = backupManager,
        revisionSource = revisionSource,
        controlStore = VexFinBackupControlStore(tempDir),
        ioDispatcher = ioDispatcher,
        clock = { fakeTime += 1000L; fakeTime },
        debounceMillis = debounceMillis,
        maxAutoCopies = 5,
        minRequiredFreeBytes = 4L * 1024L * 1024L,
        usableSpaceProvider = { usableSpaceBytes },
        skippedAuditStepsForTest = skippedSteps
    ).also { createdCoordinators.add(it) }

    @Test
    fun `Cuidado 1 & 2 - structural defaults stay clean, rolled back tx does not bump revision, direct DAO and ADX key pairing do`() = runBlocking {
        repository.ensureStructuralDefaults()
        assertEquals(0L, revisionSource.readRevisionState().dataRevision)

        // Rolled back Room transaction must NOT advance revision
        val rolledBack = runCatching {
            db.withTransaction {
                db.accountDao().upsert(
                    AccountEntity(id = "acc_rb", name = "Conta Rollback", institution = "Banco", type = AccountType.CHECKING)
                )
                error("Erro simulado antes do commit")
            }
        }
        assertTrue(rolledBack.isFailure)
        assertEquals(0L, revisionSource.readRevisionState().dataRevision)

        // Direct DAO write bypassing FinanceRepository MUST atomically increment revision
        db.accountDao().upsert(
            AccountEntity(id = "acc_direct", name = "Conta Direta DAO", institution = "Banco", type = AccountType.CHECKING, initialBalanceCents = 1500_00L)
        )
        val afterDaoRev = revisionSource.readRevisionState().dataRevision
        assertTrue("Direct DAO write must bump SQLite revision", afterDaoRev > 0L)

        // Non-Room ADX public key registration MUST increment revision
        val senderKp = AdxCryptoSecurity.generateEphemeralP256KeyPair()
        val pubB64 = AdxCryptoSecurity.encodePublicKeyBase64(senderKp.public)
        val regResult = repository.registerTrustedAutovexPublicKey(pubB64)
        assertTrue(regResult is OperationResult.Success)
        val afterAdxKeyRev = revisionSource.readRevisionState().dataRevision
        assertTrue("ADX pairing update must bump revision", afterAdxKeyRev > afterDaoRev)

        // Simulated process restart: fresh coordinator reading persisted store + SQLite recovers pending state
        val coordinatorAfterRestart = createCoordinator()
        coordinatorAfterRestart.initializeAndSyncWithDatabase()
        val state = coordinatorAfterRestart.state.value
        assertEquals(afterAdxKeyRev, state.currentRevision)
        assertTrue(state.manualBackupPending)
        assertEquals(ManualBackupStatus.PENDING, state.manualBackupStatus)
    }

    @Test
    fun `Fase 1-3-5 - auto backup protects internally and passes audit while NEVER clearing manualBackupPending`() = runBlocking {
        repository.ensureStructuralDefaults()
        val coordinator = createCoordinator()
        coordinator.initializeAndSyncWithDatabase()

        val accRes = repository.createAccount("Banco Vex", "Inst", AccountType.CHECKING, 1000_00L) as OperationResult.Success
        val txRes = repository.createTransaction(
            title = "Compra Ferramentas",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 250_00L,
            effectiveAmountCents = 250_00L,
            dateMillis = fakeTime,
            categoryId = "cat_exp_other",
            accountId = accRes.data.id,
            recurrence = RecurrenceFrequency.NONE,
            installments = 1
        )
        assertTrue(txRes is OperationResult.Success)
        coordinator.onDatabaseCommitted("EXPENSE_CREATED")

        // Before auto-backup: both auto and manual are pending
        assertEquals(AutoBackupStatus.PENDING, coordinator.state.value.autoBackupStatus)
        assertEquals(ManualBackupStatus.PENDING, coordinator.state.value.manualBackupStatus)
        assertTrue(coordinator.state.value.manualBackupPending)

        // Run auto-backup + full isolated audit
        val autoAudit = coordinator.runAutoBackupNow(triggerSource = "TEST")
        assertNotNull(autoAudit)
        assertEquals(BackupAuditOverallStatus.APPROVED, autoAudit!!.overallStatus)
        assertTrue(autoAudit.tableChecks.size == 14)

        val stateAfterAuto = coordinator.state.value
        assertEquals(AutoBackupStatus.VALIDATED, stateAfterAuto.autoBackupStatus)
        assertTrue(stateAfterAuto.autoBackupUpToDate)
        assertEquals(1, stateAfterAuto.autoCopies.size)

        // FUNDAMENTAL RULE: Auto-backup NEVER clears manual pending!
        assertTrue("Manual backup MUST remain pending after auto-backup!", stateAfterAuto.manualBackupPending)
        assertEquals(ManualBackupStatus.PENDING, stateAfterAuto.manualBackupStatus)
        assertTrue(stateAfterAuto.showAutoProtectedManualPendingWarning)

        // Simulate user cancelling SAF export -> manual pending MUST remain active
        val controller = VexFinBackupUiController(
            backupManager = backupManager,
            backupCoordinator = coordinator,
            ioDispatcher = Dispatchers.Unconfined
        )
        assertTrue(controller.startExportPreparation())
        assertTrue(controller.uiState.value is VexFinBackupUiState.SelectingFile)
        controller.onExportCancelledAndSync()
        assertTrue(controller.uiState.value is VexFinBackupUiState.Cancelled)
        assertTrue(coordinator.state.value.manualBackupPending)
        assertEquals(ManualBackupStatus.PENDING, coordinator.state.value.manualBackupStatus)

        // Complete full manual SAF export -> write -> reopen -> SHA-256 -> audit -> clears pending ONLY now!
        assertTrue(controller.startExportPreparation())
        val buffer = ByteArrayOutputStream()
        val safTarget = object : VexFinSafWriteTarget {
            override val displayName: String = "meu_backup_manual.vexfin"
            override fun openOutputStream(): OutputStream = buffer
            override fun openVerificationInputStream(): InputStream = ByteArrayInputStream(buffer.toByteArray())
            override fun queryWrittenSizeBytes(): Long = buffer.size().toLong()
        }
        controller.completeExportToSafTarget(safTarget)

        assertTrue(controller.uiState.value is VexFinBackupUiState.Success)
        val afterManual = coordinator.state.value
        assertFalse("Manual pending MUST clear once SAF write+reopen+audit passes with zero drift", afterManual.manualBackupPending)
        assertEquals(ManualBackupStatus.VALIDATED, afterManual.manualBackupStatus)
        assertEquals(BackupAuditOverallStatus.APPROVED, afterManual.lastManualBackupAuditStatus)
        assertEquals("meu_backup_manual.vexfin", afterManual.lastManualBackupFileName)

        // Verify exported ".vexfin" preserves VEXFIN_BACKUP v1 + Room schema v3
        val decodedManual = VexFinBackupCodec.decodeAndValidate(buffer.toByteArray())
        assertTrue(decodedManual is com.example.domain.backup.VexFinBackupValidationResult.Valid)
        val parsed = (decodedManual as com.example.domain.backup.VexFinBackupValidationResult.Valid).backup
        assertEquals(VexFinBackupContract.FORMAT_IDENTIFIER, parsed.manifest.format)
        assertEquals(VexFinBackupContract.FORMAT_VERSION, parsed.manifest.formatVersion)
        assertEquals(VexFinBackupContract.SUPPORTED_SCHEMA_VERSION, parsed.manifest.schemaVersion)

        // New expense after manual export -> re-activates manualBackupPending immediately!
        repository.createTransaction(
            title = "Nova Despesa Pós-Manual",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 80_00L,
            effectiveAmountCents = 80_00L,
            dateMillis = fakeTime,
            categoryId = "cat_exp_other",
            accountId = accRes.data.id,
            recurrence = RecurrenceFrequency.NONE,
            installments = 1
        )
        coordinator.onDatabaseCommitted("POST_MANUAL_EXPENSE")
        assertTrue(coordinator.state.value.manualBackupPending)
        assertEquals(ManualBackupStatus.PENDING, coordinator.state.value.manualBackupStatus)
    }

    @Test
    fun `Cuidado 3 & Fase 3-5 - concurrent modification during manual export keeps manualBackupPending active`() = runBlocking {
        repository.ensureStructuralDefaults()
        val accRes = repository.createAccount("Conta Concorrência", "Banco", AccountType.CHECKING, 500_00L) as OperationResult.Success
        val coordinator = createCoordinator()
        coordinator.initializeAndSyncWithDatabase()

        val controller = VexFinBackupUiController(
            backupManager = backupManager,
            backupCoordinator = coordinator,
            ioDispatcher = Dispatchers.Unconfined
        )

        // Start export preparation (captures consistent snapshot at revision R1)
        assertTrue(controller.startExportPreparation())
        val revAtPreparation = coordinator.state.value.currentRevision

        // Concurrent edit happens BEFORE SAF export writes & audits!
        repository.createTransaction(
            title = "Lançamento Concorrente",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 99_00L,
            effectiveAmountCents = 99_00L,
            dateMillis = fakeTime,
            categoryId = "cat_exp_food",
            accountId = accRes.data.id
        )
        coordinator.onDatabaseCommitted("CONCURRENT_DURING_EXPORT")
        assertTrue(coordinator.state.value.currentRevision > revAtPreparation)

        val buffer = ByteArrayOutputStream()
        val safTarget = object : VexFinSafWriteTarget {
            override val displayName: String = "concorrente.vexfin"
            override fun openOutputStream(): OutputStream = buffer
            override fun openVerificationInputStream(): InputStream = ByteArrayInputStream(buffer.toByteArray())
            override fun queryWrittenSizeBytes(): Long = buffer.size().toLong()
        }
        controller.completeExportToSafTarget(safTarget)

        val stateAfter = coordinator.state.value
        assertEquals(BackupAuditOverallStatus.APPROVED_WITH_WARNINGS, stateAfter.lastManualBackupAuditStatus)
        assertTrue(stateAfter.lastManualAuditReport!!.concurrentMutationDetected)
        // Crucial: because a newer revision exists after the exported snapshot, manualBackupPending stays TRUE!
        assertTrue("Manual pending MUST stay true on concurrent modification", stateAfter.manualBackupPending)
        assertEquals(ManualBackupStatus.PENDING, stateAfter.manualBackupStatus)
    }

    @Test
    fun `Fase 2-4 - auto-backup retains max 5 valid copies, preserves last valid copy on failure and low space, never touches external files`() = runBlocking {
        repository.ensureStructuralDefaults()
        val externalUserBackup = File(tempDir, "externo_usuario.vexfin").apply { writeText("keep-me") }
        val accRes = repository.createAccount("Conta Retenção", "Banco", AccountType.CHECKING, 100_00L) as OperationResult.Success

        // Generate 7 sequential auto-backups
        val coordinator = createCoordinator()
        coordinator.initializeAndSyncWithDatabase()
        repeat(7) { idx ->
            repository.createTransaction(
                title = "Mov #$idx",
                notes = "",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 10_00L * (idx + 1),
                effectiveAmountCents = 10_00L * (idx + 1),
                dateMillis = fakeTime + idx,
                categoryId = "cat_inc_salary",
                accountId = accRes.data.id
            )
            coordinator.onDatabaseCommitted("TX_$idx")
            val report = coordinator.runAutoBackupNow("RETENTION_$idx")
            assertEquals(BackupAuditOverallStatus.APPROVED, report?.overallStatus)
        }

        val stateAfter7 = coordinator.state.value
        assertEquals(5, stateAfter7.autoCopies.size)
        val diskFiles = coordinator.autoBackupsDir.listFiles()?.filter { it.name.endsWith(".vexfin") }.orEmpty()
        assertEquals(5, diskFiles.size)
        assertTrue(externalUserBackup.exists() && externalUserBackup.readText() == "keep-me")

        // Now simulate low disk space on next mutation -> must FAIL safely and KEEP all 5 previous valid copies!
        val lowSpaceCoordinator = createCoordinator(usableSpaceBytes = 512L)
        lowSpaceCoordinator.initializeAndSyncWithDatabase()
        repository.createTransaction(
            title = "Mov Sem Espaço",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 50_00L,
            effectiveAmountCents = 50_00L,
            dateMillis = fakeTime + 99,
            categoryId = "cat_exp_other",
            accountId = accRes.data.id
        )
        lowSpaceCoordinator.onDatabaseCommitted("LOW_SPACE_TX")
        lowSpaceCoordinator.runAutoBackupNow("LOW_SPACE_TEST")

        val afterLowSpace = lowSpaceCoordinator.state.value
        assertEquals(AutoBackupStatus.FAILED, afterLowSpace.autoBackupStatus)
        assertNotNull(afterLowSpace.storageSpaceWarning)
        assertEquals(5, afterLowSpace.autoCopies.size)
        assertEquals(5, lowSpaceCoordinator.autoBackupsDir.listFiles()?.count { it.name.endsWith(".vexfin") })
    }

    @Test
    fun `Cuidado 7 - audit NEVER reports APPROVED if any mandatory check did not run, and corrupted export fails`() = runBlocking {
        repository.ensureStructuralDefaults()
        repository.createAccount("Conta Audit", "Banco", AccountType.CHECKING, 100_00L)

        // 1. Coordinator configured to skip a mandatory step -> MUST produce NOT_COMPLETED and NOT clear manual pending!
        val incompleteAuditCoordinator = createCoordinator(
            skippedSteps = { setOf(MandatoryAuditStep.RELATIONAL_AND_DOMAIN_CONSISTENCY) }
        )
        incompleteAuditCoordinator.initializeAndSyncWithDatabase()

        val controller = VexFinBackupUiController(
            backupManager = backupManager,
            backupCoordinator = incompleteAuditCoordinator,
            ioDispatcher = Dispatchers.Unconfined
        )
        assertTrue(controller.startExportPreparation())
        val buf = ByteArrayOutputStream()
        val target = object : VexFinSafWriteTarget {
            override val displayName: String = "audit_incompleta.vexfin"
            override fun openOutputStream(): OutputStream = buf
            override fun openVerificationInputStream(): InputStream = ByteArrayInputStream(buf.toByteArray())
            override fun queryWrittenSizeBytes(): Long = buf.size().toLong()
        }
        controller.completeExportToSafTarget(target)

        assertTrue(controller.uiState.value is VexFinBackupUiState.Error)
        val afterIncomplete = incompleteAuditCoordinator.state.value
        assertEquals(BackupAuditOverallStatus.NOT_COMPLETED, afterIncomplete.lastManualBackupAuditStatus)
        assertEquals(ManualBackupStatus.FAILED, afterIncomplete.manualBackupStatus)
        assertTrue("Manual pending MUST remain active when mandatory check did not execute", afterIncomplete.manualBackupPending)

        // 2. Direct archive corruption detection (truncated/mutated byte) -> REJECTED
        val corrupted = buf.toByteArray().copyOf(buf.size() / 2)
        val corruptedReport = VexFinBackupAuditor.auditBytes(
            archiveBytes = corrupted,
            fileName = "corrupted.vexfin",
            backupType = BackupCopyKind.MANUAL_VEXFIN,
            copyId = "TEST-CORRUPT",
            expectedArchiveSha256 = null,
            expectedRootSha256 = null,
            expectedSizeBytes = buf.size().toLong(),
            expectedSnapshotCounts = null,
            revisionAtStart = 1L,
            revisionAtFinish = 1L
        )
        assertEquals(BackupAuditOverallStatus.REJECTED, corruptedReport.overallStatus)
        assertTrue(corruptedReport.failures.isNotEmpty())
    }

    @Test
    fun `Cuidado 4 - post-restore state marks auto and manual backups PENDING, preserves existing auto copies, and records RESTORE history`() = runBlocking {
        repository.ensureStructuralDefaults()
        val accRes = repository.createAccount("Conta Origem", "Banco", AccountType.CHECKING, 900_00L) as OperationResult.Success

        val coordinator = createCoordinator()
        coordinator.initializeAndSyncWithDatabase()

        // Create and validate auto-backup copy #1
        coordinator.runAutoBackupNow("PRE_RESTORE")
        assertEquals(AutoBackupStatus.VALIDATED, coordinator.state.value.autoBackupStatus)
        val autoCopyFile = File(tempDir, coordinator.state.value.autoCopies.first().relativePath)
        assertTrue(autoCopyFile.exists())

        // Export a valid manual ".vexfin" snapshot to disk
        val manualExportFile = File(tempDir, "snapshot_to_restore.vexfin")
        val exportOutcome = backupManager.exportToFile(manualExportFile)
        assertTrue(exportOutcome is com.example.domain.backup.VexFinBackupExportOutcome.Success)

        // Execute restore via controller (occupied DB requires explicit confirmation + safety backup)
        val controller = VexFinBackupUiController(
            backupManager = backupManager,
            backupCoordinator = coordinator,
            ioDispatcher = Dispatchers.Unconfined
        )
        controller.inspectInternalAutoBackupFile(manualExportFile)
        val confirmState = controller.uiState.value as VexFinBackupUiState.AwaitingConfirmation
        assertTrue(confirmState.requiresOverwriteConfirmation)

        val restored = controller.executePendingRestore(explicitOverwriteConfirmation = true)
        assertTrue(restored)

        val stateAfterRestore = coordinator.state.value
        assertNotNull(stateAfterRestore.lastRestoredAtMillis)
        assertEquals(ManualBackupStatus.PENDING, stateAfterRestore.manualBackupStatus)
        assertTrue(stateAfterRestore.manualBackupPending)
        assertTrue(stateAfterRestore.history.any { it.kind == BackupHistoryKind.RESTORE })
        // Pre-existing valid auto-backup copy MUST still be preserved on disk
        assertTrue(autoCopyFile.exists())
        // Re-running auto backup after restore validates the restored revision without clearing manual pending
        val postRestoreAutoAudit = coordinator.runAutoBackupNow("POST_RESTORE")
        assertEquals(BackupAuditOverallStatus.APPROVED, postRestoreAutoAudit?.overallStatus)
        assertEquals(AutoBackupStatus.VALIDATED, coordinator.state.value.autoBackupStatus)
        assertTrue(coordinator.state.value.manualBackupPending)
    }

    @Test
    fun `Fase 2-2 - burst edits coalesce via debounce and concurrent runAutoBackupNow calls serialize safely`() = runBlocking {
        repository.ensureStructuralDefaults()
        val accRes = repository.createAccount("Conta Burst", "Banco", AccountType.CHECKING, 100_00L) as OperationResult.Success
        val coordinator = createCoordinator(
            debounceMillis = 120L,
            ioDispatcher = Dispatchers.IO
        )
        coordinator.initializeAndSyncWithDatabase()

        // Burst 5 commits rapidly -> should coalesce instead of writing 5 separate backups
        repeat(5) { idx ->
            repository.createTransaction(
                title = "Burst #$idx",
                notes = "",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 15_00L,
                effectiveAmountCents = 15_00L,
                dateMillis = fakeTime + idx,
                categoryId = "cat_exp_food",
                accountId = accRes.data.id
            )
            coordinator.onDatabaseCommitted("BURST_$idx")
        }

        val deadline = System.currentTimeMillis() + 10_000L
        while (coordinator.state.value.autoBackupStatus != AutoBackupStatus.VALIDATED && System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(50L)
        }

        val afterBurst = coordinator.state.value
        assertEquals(AutoBackupStatus.VALIDATED, afterBurst.autoBackupStatus)
        assertTrue("Burst writes must coalesce into fewer auto copies than mutations", afterBurst.autoCopies.size in 1..2)
        assertEquals(afterBurst.currentRevision, afterBurst.lastAutoBackupRevision)
        assertTrue("Manual pending MUST stay true after automatic debounced backup", afterBurst.manualBackupPending)
    }
}
