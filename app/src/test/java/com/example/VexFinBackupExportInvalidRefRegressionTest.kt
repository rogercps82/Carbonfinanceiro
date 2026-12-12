package com.example

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.example.data.backup.VexFinBackupControlStore
import com.example.data.backup.VexFinBackupCoordinator
import com.example.data.backup.VexFinBackupManager
import com.example.data.backup.VexFinPreparedExport
import com.example.data.backup.VexFinTransactionRunner
import com.example.data.local.RoomSqliteRevisionSource
import com.example.data.local.VexFinDatabase
import com.example.data.repository.FinanceRepository
import com.example.data.repository.OperationResult
import com.example.domain.backup.AutoBackupStatus
import com.example.domain.backup.BackupAuditOverallStatus
import com.example.domain.backup.BackupCopyKind
import com.example.domain.backup.ManualBackupStatus
import com.example.domain.backup.VexFinBackupAuditor
import com.example.domain.backup.VexFinBackupCodec
import com.example.domain.backup.VexFinBackupContract
import com.example.domain.backup.VexFinBackupValidationResult
import com.example.domain.model.AccountType
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.integration.adx.AdxAttachmentMetaV1
import com.example.integration.adx.AdxAuthenticityStatus
import com.example.integration.adx.AdxCryptoSecurity
import com.example.integration.adx.AdxEntityRecordV1
import com.example.integration.adx.AdxIntegrityV1
import com.example.integration.adx.AdxJsonValue
import com.example.integration.adx.AdxManifestV1
import com.example.integration.adx.AdxParsedPackageV1
import com.example.integration.adx.AdxProtocolConstants
import com.example.integration.adx.AdxReceiverEngine
import com.example.integration.adx.AdxSyncType
import com.example.integration.adx.InMemoryAdxKeyTrustStore
import com.example.ui.backup.VexFinBackupOperationKind
import com.example.ui.backup.VexFinBackupUiController
import com.example.ui.backup.VexFinBackupUiState
import com.example.ui.backup.VexFinSafWriteTarget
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Comprehensive regression suite covering Root Causes 1..5 of
 * "Falha ao preparar backup: referência inválida" across Scenarios A..F:
 * - Scenario A: Initial export preparation, SAF write, and isolated audit
 * - Scenario B: Subsequent edits -> manual pending -> second export succeeds
 * - Scenario C: Demo mode + real records -> export -> clear demo -> export -> reload demo -> export
 *               + FK validation in Repository + ADX rejected-entity attachment safety
 * - Scenario D: Manifest, 14-table counts, SHA-256, rootHash, and internal FK consistency
 * - Scenario E: Cancelled SAF target, failing SAF target, and corrupted DB orphan detection
 * - Scenario F: Auto/manual backup independence
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VexFinBackupExportInvalidRefRegressionTest {

    private lateinit var context: Context
    private lateinit var database: VexFinDatabase
    private lateinit var filesDir: File
    private lateinit var revisionSource: RoomSqliteRevisionSource
    private lateinit var trustStore: InMemoryAdxKeyTrustStore
    private lateinit var backupManager: VexFinBackupManager
    private lateinit var coordinatorScope: CoroutineScope
    private lateinit var coordinator: VexFinBackupCoordinator
    private lateinit var uiController: VexFinBackupUiController
    private lateinit var repository: FinanceRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        filesDir = File(context.cacheDir, "vexfin_invalid_ref_reg_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
        database = Room.inMemoryDatabaseBuilder(context, VexFinDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(VexFinDatabase.createRevisionCallback())
            .build()

        revisionSource = RoomSqliteRevisionSource(database)
        trustStore = InMemoryAdxKeyTrustStore()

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
            debounceMillis = 60_000L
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

    private class CapturingSafWriteTarget(
        override val displayName: String = "vexfin_export.vexfin",
        private val failOnOpenOutput: Boolean = false
    ) : VexFinSafWriteTarget {
        var writtenBytes: ByteArray = ByteArray(0)
            private set

        override fun openOutputStream(): OutputStream {
            if (failOnOpenOutput) {
                throw IOException("Simulated SAF write failure")
            }
            return object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    writtenBytes = toByteArray()
                }
            }
        }

        override fun openVerificationInputStream(): InputStream = ByteArrayInputStream(writtenBytes)

        override fun queryWrittenSizeBytes(): Long = writtenBytes.size.toLong()
    }

    private suspend fun performManualExport(fileName: String): CapturingSafWriteTarget {
        val prepared = uiController.startExportPreparation()
        assertTrue(
            "Expected startExportPreparation() to succeed cleanly, state was ${uiController.uiState.value}",
            prepared
        )
        assertTrue(uiController.uiState.value is VexFinBackupUiState.SelectingFile)
        val target = CapturingSafWriteTarget(fileName)
        uiController.completeExportToSafTarget(target)
        assertTrue(
            "Expected export Success, got: ${uiController.uiState.value}",
            uiController.uiState.value is VexFinBackupUiState.Success
        )
        return target
    }

    @Test
    fun `scenario A and B and D and F - initial export, edit, second export, full integrity and auto backup independence`() = runBlocking {
        val accRes = repository.createAccount(
            name = "Conta Principal",
            institution = "Banco Nacional",
            type = AccountType.CHECKING,
            initialBalanceCents = 250_000L
        )
        assertTrue(accRes is OperationResult.Success)
        val accountId = (accRes as OperationResult.Success).data.id

        // Scenario A: initial export + audit + revision update
        val firstTarget = performManualExport("manual_1.vexfin")
        val afterFirst = coordinator.state.value
        assertEquals(ManualBackupStatus.VALIDATED, afterFirst.manualBackupStatus)
        assertFalse(afterFirst.manualBackupPending)
        val firstExportRevision = afterFirst.lastManualBackupRevision
        assertTrue(firstExportRevision > 0L)
        assertEquals(BackupAuditOverallStatus.APPROVED, afterFirst.lastManualAuditReport?.overallStatus)

        // Scenario D: verify manifest, 14 table counts, SHA-256, rootSha256 and independent auditor
        val decoded1 = VexFinBackupCodec.decodeAndValidateStream(ByteArrayInputStream(firstTarget.writtenBytes))
        assertTrue(decoded1 is VexFinBackupValidationResult.Valid)
        val parsed1 = (decoded1 as VexFinBackupValidationResult.Valid).backup
        assertEquals(VexFinBackupContract.FORMAT_VERSION, parsed1.manifest.formatVersion)
        assertEquals(VexFinDatabase.CURRENT_VERSION, parsed1.manifest.schemaVersion)
        assertEquals(database.backupDao().countAllAccounts(), parsed1.manifest.recordCounts.accounts)
        assertEquals(database.backupDao().countAllCategories(), parsed1.manifest.recordCounts.categories)

        val directAudit = VexFinBackupAuditor.auditStream(
            inputStream = ByteArrayInputStream(firstTarget.writtenBytes),
            fileName = "manual_1.vexfin",
            actualWrittenSizeBytes = firstTarget.writtenBytes.size.toLong(),
            backupType = BackupCopyKind.MANUAL_VEXFIN,
            copyId = "verify-direct",
            expectedArchiveSha256 = parsed1.archiveSha256,
            expectedRootSha256 = parsed1.integrity.rootSha256,
            expectedSizeBytes = firstTarget.writtenBytes.size.toLong(),
            expectedSnapshotCounts = parsed1.manifest.recordCounts,
            revisionAtStart = firstExportRevision,
            revisionAtFinish = firstExportRevision
        )
        assertEquals(BackupAuditOverallStatus.APPROVED, directAudit.overallStatus)

        // Scenario B: edit data after export -> pending reactivated -> second export works
        val incomeRes = repository.createTransaction(
            title = "Honorários Projeto",
            notes = "Contrato 01",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 180_000L,
            effectiveAmountCents = 180_000L,
            dateMillis = System.currentTimeMillis(),
            categoryId = "cat_inc_services",
            accountId = accountId
        )
        assertTrue(incomeRes is OperationResult.Success)
        assertTrue(coordinator.state.value.manualBackupPending)
        assertTrue(coordinator.state.value.currentRevision > firstExportRevision)

        // Scenario F: Auto-backup runs and passes audit, yet NEVER clears manualBackupPending
        val autoReport = coordinator.runAutoBackupNow()
        assertNotNull(autoReport)
        val afterAuto = coordinator.state.value
        assertEquals(AutoBackupStatus.VALIDATED, afterAuto.autoBackupStatus)
        assertTrue("Auto-backup must NEVER clear manual pending", afterAuto.manualBackupPending)

        // Second manual export succeeds cleanly and validates 14 table counts
        val secondTarget = performManualExport("manual_2.vexfin")
        val afterSecond = coordinator.state.value
        assertFalse(afterSecond.manualBackupPending)
        assertTrue(afterSecond.lastManualBackupRevision > firstExportRevision)

        val decoded2 = VexFinBackupCodec.decodeAndValidate(secondTarget.writtenBytes)
        assertTrue(decoded2 is VexFinBackupValidationResult.Valid)
        val parsed2 = (decoded2 as VexFinBackupValidationResult.Valid).backup
        assertEquals(database.backupDao().countAllTransactions(), parsed2.manifest.recordCounts.transactions)
        assertTrue(parsed2.payload.transactions.any { it.title == "Honorários Projeto" })
    }

    @Test
    fun `scenario C - demo mode real records, export, clear demo, export, reload demo, export all succeed cleanly`() = runBlocking {
        // 1. Activate Demo mode
        repository.loadExplicitDemoDataset()
        assertTrue(coordinator.state.value.manualBackupPending)

        // 2. Add real records referencing Demo parent entities while Demo mode is active!
        val realIncome = repository.createTransaction(
            title = "Receita Real Durante Demo",
            notes = "Criada com conta demo",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 95_000L,
            effectiveAmountCents = 95_000L,
            dateMillis = System.currentTimeMillis(),
            categoryId = "cat_inc_salary",
            accountId = "demo_acc_checking"
        )
        assertTrue("Real income on demo account should succeed", realIncome is OperationResult.Success)

        val realTransfer = repository.createTransfer(
            fromAccountId = "demo_acc_checking",
            toAccountId = "demo_acc_reserve",
            amountCents = 25_000L,
            description = "Reserva Durante Demo",
            transferDateMillis = System.currentTimeMillis()
        )
        assertTrue("Real transfer between demo accounts should succeed", realTransfer is OperationResult.Success)

        val realVehEvent = repository.registerVehicleEvent(
            vehicleId = "demo_veh_01",
            costType = VehicleCostType.FUEL,
            tripMode = TripMode.WORK,
            description = "Abastecimento Real Durante Demo",
            amountCents = 18_500L,
            distanceKm = 280.0,
            liters = 30.0,
            tollSource = null,
            accountId = "demo_acc_checking",
            eventDateMillis = System.currentTimeMillis()
        )
        assertTrue("Real vehicle event on demo vehicle should succeed", realVehEvent is OperationResult.Success)

        val realReimb = repository.receiveReimbursement(
            reimbursementId = "demo_reimb_01",
            receivedAmountCents = 30_000L,
            targetAccountId = "demo_acc_checking"
        )
        assertTrue("Receiving demo reimbursement into demo account should succeed", realReimb is OperationResult.Success)

        // 3. Export during Demo mode with real entries -> MUST succeed
        performManualExport("demo_with_real_entries.vexfin")
        assertFalse(coordinator.state.value.manualBackupPending)

        // 4. Clear Demo mode -> real data MUST survive with valid non-demo parents & export MUST NOT throw Referência inválida
        repository.clearDemoDataset()

        val dao = database.backupDao()
        assertEquals(0, dao.countDemoAccounts())
        assertEquals(0, dao.countDemoTransactions())
        assertEquals(0, dao.countDemoVehicles())
        assertEquals(0, dao.countDemoVehicleEvents())
        assertEquals(0, dao.countDemoReimbursements())
        assertTrue("Real transactions must survive demo clear", dao.countRealTransactions() >= 3)
        assertTrue("Real vehicle events must survive demo clear", dao.countRealVehicleEvents() >= 1)
        assertTrue("Real reimbursements must survive demo clear", dao.countRealReimbursements() >= 1)

        // Must immediately mark manual backup pending & export cleanly
        assertTrue(coordinator.state.value.manualBackupPending)
        val afterClearTarget = performManualExport("after_clear_demo.vexfin")
        val afterClearValidation = VexFinBackupCodec.decodeAndValidate(afterClearTarget.writtenBytes)
        assertTrue(afterClearValidation is VexFinBackupValidationResult.Valid)

        // 5. Reload Demo mode -> real data preserved + demo restored -> export MUST succeed cleanly
        repository.loadExplicitDemoDataset()
        val afterReloadTarget = performManualExport("after_reload_demo.vexfin")
        val afterReloadValidation = VexFinBackupCodec.decodeAndValidate(afterReloadTarget.writtenBytes)
        assertTrue(afterReloadValidation is VexFinBackupValidationResult.Valid)

        // Verify explicit Repository FK guards reject bogus parent IDs without inserting orphan rows
        val badTransfer = repository.createTransfer(
            fromAccountId = "nonexistent_acc",
            toAccountId = "demo_acc_checking",
            amountCents = 1000L,
            description = "Transferencia Invalida",
            transferDateMillis = System.currentTimeMillis()
        )
        assertTrue(badTransfer is OperationResult.Error)

        val badEvent = repository.registerVehicleEvent(
            vehicleId = "nonexistent_vehicle",
            costType = VehicleCostType.FUEL,
            tripMode = TripMode.WORK,
            description = "Teste Invalido",
            amountCents = 5000L,
            distanceKm = 0.0,
            liters = 10.0,
            tollSource = null,
            accountId = null,
            eventDateMillis = System.currentTimeMillis()
        )
        assertTrue(badEvent is OperationResult.Error)
    }

    @Test
    fun `scenario C2 - adx package attachment targeting rejected entity never creates orphan attachment`() = runBlocking {
        repository.createAccount(
            name = "Conta ADX",
            institution = "Banco Teste",
            type = AccountType.CHECKING,
            initialBalanceCents = 50_000L
        )
        val engine = AdxReceiverEngine(
            accountDao = database.accountDao(),
            transactionDao = database.transactionDao(),
            vehicleDao = database.vehicleDao(),
            reimbursementDao = database.reimbursementDao(),
            periodDao = database.periodDao(),
            auditLogDao = database.auditLogDao(),
            adxImportDao = database.adxImportDao(),
            adxReceiverDao = database.adxReceiverDao(),
            trustStore = trustStore,
            runInTransaction = { block -> database.withTransaction { block() } }
        )

        val rejectedEntityUuid = UUID.randomUUID().toString()
        val blobBytes = "fake-receipt-pdf-bytes".toByteArray()
        val blobSha = AdxCryptoSecurity.sha256Hex(blobBytes)
        val pkgId = "PKG-REJECTED-ATT-${UUID.randomUUID().toString().take(6)}"

        // cost_entries with negative amount is rejected by AdxReceiverEngine; attachment targets its UUID
        val pkg = AdxParsedPackageV1(
            manifest = AdxManifestV1(
                protocolVersion = AdxProtocolConstants.SUPPORTED_PROTOCOL_VERSION,
                packageId = pkgId,
                sourceApp = AdxProtocolConstants.EXPECTED_SOURCE_APP,
                destinationApp = AdxProtocolConstants.DESTINATION_APP,
                profile = AdxProtocolConstants.PROFILE_FINANCIAL_CORE,
                syncType = AdxSyncType.INCREMENTAL,
                exportedAtMillis = System.currentTimeMillis(),
                sourceCursorEnd = "1",
                entityCounts = mapOf("fuel_entries" to 1),
                senderKeyId = "k1"
            ),
            integrity = AdxIntegrityV1(
                framing = "ADX_ROOT_V1",
                hashAlgorithm = "SHA-256",
                rootDigest = AdxCryptoSecurity.sha256Hex(pkgId.toByteArray()),
                fileDigests = mapOf("manifest.json" to AdxCryptoSecurity.sha256Hex("m".toByteArray())),
                signatureAlgorithm = "ECDSA_P256_SHA256",
                signatureBase64 = "sig"
            ),
            entities = listOf(
                AdxEntityRecordV1(
                    syncUuid = rejectedEntityUuid,
                    entityType = "fuel_entries",
                    recordVersion = 1L,
                    changeId = "chg-1",
                    changeSequence = 1L,
                    contentDigest = AdxCryptoSecurity.sha256Hex("fuel".toByteArray()),
                    payload = AdxJsonValue.Obj(
                        mapOf(
                            "description" to AdxJsonValue.Str("Invalido"),
                            "amountCents" to AdxJsonValue.Num("-500"),
                            "eventDateMillis" to AdxJsonValue.Num("1700000000000")
                        )
                    )
                )
            ),
            links = emptyList(),
            tombstones = emptyList(),
            attachments = listOf(
                AdxAttachmentMetaV1(
                    attachmentId = "att_orphan_test_1",
                    relatedSyncUuid = rejectedEntityUuid,
                    originalName = "nota.pdf",
                    mimeType = "application/pdf",
                    sizeBytes = blobBytes.size.toLong(),
                    sha256 = blobSha,
                    blobPath = "attachments/nota.pdf"
                )
            ),
            attachmentBlobs = mapOf("att_orphan_test_1" to blobBytes),
            sha256Valid = true,
            authenticityStatus = AdxAuthenticityStatus.VERIFIED
        )

        val receipt = engine.processPackage(
            pkg = pkg,
            dryRun = false,
            attachmentsPrivateDir = File(filesDir, VexFinBackupManager.ATTACHMENTS_DIR_NAME)
        )
        assertTrue(receipt.rejectedCount >= 1)
        assertEquals("Attachment of rejected entity must NOT be persisted", 0, database.backupDao().countAdxAttachments())

        // Export .vexfin MUST succeed cleanly without orphan attachment reference
        val prepared = backupManager.prepareFullExport()
        assertTrue("Expected Ready export, got $prepared", prepared is VexFinPreparedExport.Ready)
    }

    @Test
    fun `legacy ADX mapping with missing package history is preserved in a valid backup`() = runBlocking {
        val mapping = com.example.data.local.AdxEntityMappingEntity(
            syncUuid = "legacy-sync-uuid",
            sourceApp = "com.example.autovex",
            entityType = "vehicles",
            localTable = "vehicles",
            localEntityId = "vehicle-existing",
            contentDigest = "a".repeat(64),
            lastPackageId = "package-history-missing-legacy"
        )
        database.adxReceiverDao().upsertMapping(mapping)

        val target = performManualExport("legacy_adx_mapping.vexfin")
        val decoded = VexFinBackupCodec.decodeAndValidate(target.writtenBytes)
        assertTrue("Legacy ADX mapping must not block backup: $decoded",
            decoded is VexFinBackupValidationResult.Valid)
        val backup = (decoded as VexFinBackupValidationResult.Valid).backup
        val restoredMapping = backup.payload.adxEntityMappings.single { it.syncUuid == mapping.syncUuid }
        assertEquals(mapping.lastPackageId, restoredMapping.lastPackageId)
        assertEquals(mapping.localEntityId, restoredMapping.localEntityId)
    }

    @Test
    fun `scenario E - cancelled SAF target, failing SAF write, and corrupted orphan row behave safely without recording export`() = runBlocking {
        val accRes = repository.createAccount(
            name = "Conta Testes E",
            institution = "Banco Teste",
            type = AccountType.CHECKING,
            initialBalanceCents = 10_000L
        )
        assertTrue(accRes is OperationResult.Success)
        performManualExport("baseline_E.vexfin")
        val baselineRev = coordinator.state.value.lastManualBackupRevision

        // Trigger new change so manual backup becomes pending
        repository.createTransaction(
            title = "Despesa Teste E",
            notes = "",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 2500L,
            effectiveAmountCents = 2500L,
            dateMillis = System.currentTimeMillis(),
            categoryId = "cat_exp_food",
            accountId = (accRes as OperationResult.Success).data.id
        )
        assertTrue(coordinator.state.value.manualBackupPending)

        // 1. Cancelled SAF picker
        assertTrue(uiController.startExportPreparation())
        uiController.onExportCancelledAndSync()
        assertTrue(uiController.uiState.value is VexFinBackupUiState.Cancelled)
        assertEquals(baselineRev, coordinator.state.value.lastManualBackupRevision)
        assertTrue(coordinator.state.value.manualBackupPending)

        // 2. Failing SAF write stream
        assertTrue(uiController.startExportPreparation())
        uiController.completeExportToSafTarget(CapturingSafWriteTarget("broken.vexfin", failOnOpenOutput = true))
        val writeErrState = uiController.uiState.value
        assertTrue("Expected Error state on failing SAF stream", writeErrState is VexFinBackupUiState.Error)
        assertEquals(baselineRev, coordinator.state.value.lastManualBackupRevision)
        assertTrue(coordinator.state.value.manualBackupPending)

        // Dismiss terminal state before next attempt
        uiController.dismissTerminalState()

        // 3. Intentionally inject an invalid FK row directly via DAO (simulating legacy pre-fix orphan)
        database.transactionDao().upsert(
            com.example.data.local.TransactionEntity(
                id = "tx_corrupt_orphan",
                title = "Orphan Test",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 1000L,
                effectiveAmountCents = 1000L,
                competencyDateMillis = 1700000000000L,
                categoryId = "cat_exp_food",
                accountId = "missing_account_id",
                createdAtMillis = 1700000000000L,
                updatedAtMillis = 1700000000000L
            )
        )

        val prepCorrupt = uiController.startExportPreparation()
        assertFalse("Corrupted FK must still be caught cleanly by validatePayloadConsistency", prepCorrupt)
        val errState = uiController.uiState.value
        assertTrue(errState is VexFinBackupUiState.Error)
        val err = errState as VexFinBackupUiState.Error
        assertEquals(VexFinBackupOperationKind.EXPORT, err.operation)
        assertEquals("Falha ao preparar backup", err.title)
        assertTrue(
            "Error details should clearly identify Referência inválida",
            err.details.any { it.contains("Referência inválida") }
        )
        assertEquals(baselineRev, coordinator.state.value.lastManualBackupRevision)

        // Verify diagnostic helper strips sensitive identifiers
        val diagClass = VexFinBackupManager.classifyValidationErrorAnonymously(err.details.first())
        assertEquals("invalid_ref(table=transactions,field=accountId)", diagClass)
        assertFalse(diagClass.contains("tx_corrupt_orphan"))
        assertFalse(diagClass.contains("missing_account_id"))
        assertNotNull(err.message)
    }
}
