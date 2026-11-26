package com.example

import com.example.data.backup.VexFinBackupManager
import com.example.data.backup.VexFinTransactionRunner
import com.example.data.local.AccountEntity
import com.example.data.local.AdxAttachmentEntity
import com.example.data.local.AdxConflictEntity
import com.example.data.local.AdxEntityMappingEntity
import com.example.data.local.AdxImportLogEntity
import com.example.data.local.AdxPackageHistoryEntity
import com.example.data.local.AdxReceiptHistoryEntity
import com.example.data.local.AuditLogEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.FinancialPeriodEntity
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEntity
import com.example.data.local.VehicleEventEntity
import com.example.data.local.VexFinBackupDao
import com.example.data.local.VexFinDatabase
import com.example.domain.backup.VexFinBackupCodec
import com.example.domain.backup.VexFinBackupContract
import com.example.domain.backup.VexFinBackupPayload
import com.example.domain.backup.VexFinBackupValidationResult
import com.example.domain.model.AccountType
import com.example.domain.model.PeriodStatus
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.integration.adx.AdxCryptoSecurity
import com.example.ui.backup.VexFinBackupOperationKind
import com.example.ui.backup.VexFinBackupUiController
import com.example.ui.backup.VexFinBackupUiState
import com.example.ui.backup.VexFinSafReadSource
import com.example.ui.backup.VexFinSafWriteTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * Pure-JVM targeted integration tests exclusively for Stage 3:
 * Android SAF flows, 9-state UI machine ([VexFinBackupUiController]),
 * fail-closed occupancy gating, non-confirmed overwrite protection,
 * double-tap/concurrency blocking, I/O error sanitization, and reactive UI refresh.
 */
class VexFinBackupStage3IntegrationTest {

    private lateinit var tempRoot: File
    private lateinit var sourceFilesDir: File
    private lateinit var targetFilesDir: File

    private val fixedClock = 1_776_300_000_000L // 2026-04-16T00:40:00Z

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("vexfin_stage3_test_").toFile()
        sourceFilesDir = File(tempRoot, "source_device").apply { mkdirs() }
        targetFilesDir = File(tempRoot, "target_device").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    // =========================================================================
    // Observable Transactional In-Memory DB (Mirrors Room Reactive Flow Refresh)
    // =========================================================================

    private class ObservableBackupDb : VexFinBackupDao, VexFinTransactionRunner {
        var accounts = mutableListOf<AccountEntity>()
        var categories = mutableListOf<CategoryEntity>()
        var transactions = mutableListOf<TransactionEntity>()
        var vehicles = mutableListOf<VehicleEntity>()
        var vehicleEvents = mutableListOf<VehicleEventEntity>()
        var reimbursements = mutableListOf<ReimbursementEntity>()
        var financialPeriods = mutableListOf<FinancialPeriodEntity>()
        var auditLogs = mutableListOf<AuditLogEntity>()
        var adxImportLogs = mutableListOf<AdxImportLogEntity>()
        var adxPackageHistory = mutableListOf<AdxPackageHistoryEntity>()
        var adxEntityMappings = mutableListOf<AdxEntityMappingEntity>()
        var adxConflicts = mutableListOf<AdxConflictEntity>()
        var adxReceiptHistory = mutableListOf<AdxReceiptHistoryEntity>()
        var adxAttachments = mutableListOf<AdxAttachmentEntity>()

        // Mirrors Room's InvalidationTracker emitting updated table flows on commit
        val observedAccounts = MutableStateFlow<List<AccountEntity>>(emptyList())
        val observedTransactions = MutableStateFlow<List<TransactionEntity>>(emptyList())

        var deleteCallCount = 0
        var failOccupancyQuery = false
        var readBarrierStart: CompletableDeferred<Unit>? = null
        var readBarrierRelease: CompletableDeferred<Unit>? = null

        private fun publishFlows() {
            observedAccounts.value = accounts.toList()
            observedTransactions.value = transactions.toList()
        }

        fun seed(payload: VexFinBackupPayload) {
            accounts = payload.accounts.toMutableList()
            categories = payload.categories.toMutableList()
            transactions = payload.transactions.toMutableList()
            vehicles = payload.vehicles.toMutableList()
            vehicleEvents = payload.vehicleEvents.toMutableList()
            reimbursements = payload.reimbursements.toMutableList()
            financialPeriods = payload.financialPeriods.toMutableList()
            auditLogs = payload.auditLogs.toMutableList()
            adxImportLogs = payload.adxImportLogs.toMutableList()
            adxPackageHistory = payload.adxPackageHistory.toMutableList()
            adxEntityMappings = payload.adxEntityMappings.toMutableList()
            adxConflicts = payload.adxConflicts.toMutableList()
            adxReceiptHistory = payload.adxReceiptHistory.toMutableList()
            adxAttachments = payload.adxAttachments.toMutableList()
            publishFlows()
        }

        override suspend fun <R> runInTransaction(block: suspend () -> R): R {
            val savedAcc = accounts.toList()
            val savedCat = categories.toList()
            val savedTx = transactions.toList()
            val savedVeh = vehicles.toList()
            val savedVev = vehicleEvents.toList()
            val savedReimb = reimbursements.toList()
            val savedPer = financialPeriods.toList()
            val savedAud = auditLogs.toList()
            val savedImp = adxImportLogs.toList()
            val savedPkg = adxPackageHistory.toList()
            val savedMap = adxEntityMappings.toList()
            val savedConf = adxConflicts.toList()
            val savedRcpt = adxReceiptHistory.toList()
            val savedAtt = adxAttachments.toList()

            return try {
                val res = block()
                publishFlows()
                res
            } catch (t: Throwable) {
                accounts = savedAcc.toMutableList()
                categories = savedCat.toMutableList()
                transactions = savedTx.toMutableList()
                vehicles = savedVeh.toMutableList()
                vehicleEvents = savedVev.toMutableList()
                reimbursements = savedReimb.toMutableList()
                financialPeriods = savedPer.toMutableList()
                auditLogs = savedAud.toMutableList()
                adxImportLogs = savedImp.toMutableList()
                adxPackageHistory = savedPkg.toMutableList()
                adxEntityMappings = savedMap.toMutableList()
                adxConflicts = savedConf.toMutableList()
                adxReceiptHistory = savedRcpt.toMutableList()
                adxAttachments = savedAtt.toMutableList()
                publishFlows()
                throw t
            }
        }

        override suspend fun getAllAccounts(): List<AccountEntity> {
            readBarrierStart?.complete(Unit)
            readBarrierRelease?.await()
            return accounts.sortedBy { it.id }
        }
        override suspend fun getAllCategories(): List<CategoryEntity> = categories.sortedBy { it.id }
        override suspend fun getAllTransactions(): List<TransactionEntity> = transactions.sortedBy { it.id }
        override suspend fun getAllVehicles(): List<VehicleEntity> = vehicles.sortedBy { it.id }
        override suspend fun getAllVehicleEvents(): List<VehicleEventEntity> = vehicleEvents.sortedBy { it.id }
        override suspend fun getAllReimbursements(): List<ReimbursementEntity> = reimbursements.sortedBy { it.id }
        override suspend fun getAllFinancialPeriods(): List<FinancialPeriodEntity> = financialPeriods.sortedBy { it.periodKey }
        override suspend fun getAllAuditLogs(): List<AuditLogEntity> = auditLogs.sortedBy { it.id }
        override suspend fun getAllAdxImportLogs(): List<AdxImportLogEntity> = adxImportLogs.sortedBy { it.id }
        override suspend fun getAllAdxPackageHistory(): List<AdxPackageHistoryEntity> = adxPackageHistory.sortedBy { it.packageId }
        override suspend fun getAllAdxEntityMappings(): List<AdxEntityMappingEntity> = adxEntityMappings.sortedBy { it.syncUuid }
        override suspend fun getAllAdxConflicts(): List<AdxConflictEntity> = adxConflicts.sortedBy { it.id }
        override suspend fun getAllAdxReceiptHistory(): List<AdxReceiptHistoryEntity> = adxReceiptHistory.sortedBy { it.receiptId }
        override suspend fun getAllAdxAttachments(): List<AdxAttachmentEntity> = adxAttachments.sortedBy { it.attachmentId }

        override suspend fun insertAccounts(items: List<AccountEntity>) { accounts.addAll(items) }
        override suspend fun insertCategories(items: List<CategoryEntity>) { categories.addAll(items) }
        override suspend fun insertTransactions(items: List<TransactionEntity>) { transactions.addAll(items) }
        override suspend fun insertVehicles(items: List<VehicleEntity>) { vehicles.addAll(items) }
        override suspend fun insertVehicleEvents(items: List<VehicleEventEntity>) { vehicleEvents.addAll(items) }
        override suspend fun insertReimbursements(items: List<ReimbursementEntity>) { reimbursements.addAll(items) }
        override suspend fun insertFinancialPeriods(items: List<FinancialPeriodEntity>) { financialPeriods.addAll(items) }
        override suspend fun insertAuditLogs(items: List<AuditLogEntity>) { auditLogs.addAll(items) }
        override suspend fun insertAdxImportLogs(items: List<AdxImportLogEntity>) { adxImportLogs.addAll(items) }
        override suspend fun insertAdxPackageHistory(items: List<AdxPackageHistoryEntity>) { adxPackageHistory.addAll(items) }
        override suspend fun insertAdxEntityMappings(items: List<AdxEntityMappingEntity>) { adxEntityMappings.addAll(items) }
        override suspend fun insertAdxConflicts(items: List<AdxConflictEntity>) { adxConflicts.addAll(items) }
        override suspend fun insertAdxReceiptHistory(items: List<AdxReceiptHistoryEntity>) { adxReceiptHistory.addAll(items) }
        override suspend fun insertAdxAttachments(items: List<AdxAttachmentEntity>) { adxAttachments.addAll(items) }

        override suspend fun deleteAllAdxAttachments() { deleteCallCount++; adxAttachments.clear() }
        override suspend fun deleteAllAdxReceiptHistory() { deleteCallCount++; adxReceiptHistory.clear() }
        override suspend fun deleteAllAdxConflicts() { deleteCallCount++; adxConflicts.clear() }
        override suspend fun deleteAllAdxEntityMappings() { deleteCallCount++; adxEntityMappings.clear() }
        override suspend fun deleteAllAdxPackageHistory() { deleteCallCount++; adxPackageHistory.clear() }
        override suspend fun deleteAllAdxImportLogs() { deleteCallCount++; adxImportLogs.clear() }
        override suspend fun deleteAllAuditLogs() { deleteCallCount++; auditLogs.clear() }
        override suspend fun deleteAllFinancialPeriods() { deleteCallCount++; financialPeriods.clear() }
        override suspend fun deleteAllReimbursements() { deleteCallCount++; reimbursements.clear() }
        override suspend fun deleteAllVehicleEvents() { deleteCallCount++; vehicleEvents.clear() }
        override suspend fun deleteAllTransactions() { deleteCallCount++; transactions.clear() }
        override suspend fun deleteAllVehicles() { deleteCallCount++; vehicles.clear() }
        override suspend fun deleteAllCategories() { deleteCallCount++; categories.clear() }
        override suspend fun deleteAllAccounts() { deleteCallCount++; accounts.clear() }

        override suspend fun countRealAccounts(): Int {
            if (failOccupancyQuery) throw IllegalStateException("SQLite error simulado em /data/user/0/com.vexfin/databases/db")
            return accounts.count { !it.isDemoData }
        }
        override suspend fun countDemoAccounts(): Int = accounts.count { it.isDemoData }
        override suspend fun countAllAccounts(): Int = accounts.size
        override suspend fun countCustomCategories(): Int = categories.count { it.isCustom }
        override suspend fun countStructuralDefaultCategories(): Int = categories.count { !it.isCustom }
        override suspend fun countAllCategories(): Int = categories.size
        override suspend fun countRealTransactions(): Int = transactions.count { !it.isDemoData }
        override suspend fun countDemoTransactions(): Int = transactions.count { it.isDemoData }
        override suspend fun countAllTransactions(): Int = transactions.size
        override suspend fun countRealVehicles(): Int = vehicles.count { !it.isDemoData }
        override suspend fun countDemoVehicles(): Int = vehicles.count { it.isDemoData }
        override suspend fun countAllVehicles(): Int = vehicles.size
        override suspend fun countRealVehicleEvents(): Int = vehicleEvents.count { !it.isDemoData }
        override suspend fun countDemoVehicleEvents(): Int = vehicleEvents.count { it.isDemoData }
        override suspend fun countAllVehicleEvents(): Int = vehicleEvents.size
        override suspend fun countRealReimbursements(): Int = reimbursements.count { !it.isDemoData }
        override suspend fun countDemoReimbursements(): Int = reimbursements.count { it.isDemoData }
        override suspend fun countAllReimbursements(): Int = reimbursements.size
        override suspend fun countFinancialPeriods(): Int = financialPeriods.size
        override suspend fun countNonDemoAuditLogs(): Int = auditLogs.count { it.entityType != "DEMO" }
        override suspend fun countAllAuditLogs(): Int = auditLogs.size
        override suspend fun countAdxImportLogs(): Int = adxImportLogs.size
        override suspend fun countAdxPackageHistory(): Int = adxPackageHistory.size
        override suspend fun countAdxEntityMappings(): Int = adxEntityMappings.size
        override suspend fun countAdxConflicts(): Int = adxConflicts.size
        override suspend fun countAdxReceiptHistory(): Int = adxReceiptHistory.size
        override suspend fun countAdxAttachments(): Int = adxAttachments.size
    }

    // =========================================================================
    // In-Memory SAF Helpers (Simulating ContentResolver Streams)
    // =========================================================================

    private class InMemorySafWriteTarget(
        override val displayName: String,
        private val failOnWrite: Boolean = false,
        private val corruptReadBack: Boolean = false
    ) : VexFinSafWriteTarget {
        private var storedBytes: ByteArray? = null
        val writtenBytes: ByteArray? get() = storedBytes

        override fun openOutputStream(): OutputStream {
            if (failOnWrite) {
                throw IOException("java.io.IOException: EACCES em /storage/emulated/0/Documents/backup.vexfin")
            }
            return object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    storedBytes = toByteArray()
                }
            }
        }

        override fun openVerificationInputStream(): InputStream? {
            val data = storedBytes ?: return null
            return if (corruptReadBack) {
                ByteArrayInputStream("CORRUPTED_BYTES".toByteArray(StandardCharsets.UTF_8))
            } else {
                ByteArrayInputStream(data)
            }
        }

        override fun queryWrittenSizeBytes(): Long? = storedBytes?.size?.toLong()
    }

    private class InMemorySafReadSource(
        override val displayName: String,
        private val bytes: ByteArray,
        private val failOnOpen: Boolean = false
    ) : VexFinSafReadSource {
        override val sizeBytes: Long = bytes.size.toLong()
        override fun openInputStream(): InputStream {
            if (failOnOpen) {
                throw IOException("java.io.IOException: Permissão negada em /data/user/0/app/files/secret.vexfin")
            }
            return ByteArrayInputStream(bytes)
        }
    }

    private fun buildSampleFixture(filesDir: File, prefix: String): VexFinBackupPayload {
        val syncUuid = "22222222-3333-4444-8555-666666666666"
        val attContent = "PDF-STAGE3-$prefix".toByteArray(StandardCharsets.UTF_8)
        val attId = "${prefix}_att_1"
        val attDir = File(File(filesDir, VexFinBackupManager.ATTACHMENTS_DIR_NAME), syncUuid).apply { mkdirs() }
        val attFile = File(attDir, "${attId}_recibo.pdf")
        FileOutputStream(attFile).use { it.write(attContent) }

        val acc = AccountEntity(
            id = "${prefix}_acc_1",
            name = "Conta $prefix",
            institution = "Banco $prefix",
            type = AccountType.CHECKING,
            initialBalanceCents = 100_000L,
            updatedAtMillis = fixedClock
        )
        val catDefault = VexFinDatabase.defaultStructuralCategories().first { it.id == "cat_inc_salary" }
        val catCustom = CategoryEntity(
            id = "${prefix}_cat_custom",
            name = "Honorários $prefix",
            type = TransactionType.INCOME,
            iconKey = "work",
            colorHex = 0xFF00E676,
            isCustom = true
        )
        val tx = TransactionEntity(
            id = "${prefix}_tx_1",
            title = "Recebimento $prefix",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 550_000L,
            effectiveAmountCents = 550_000L,
            competencyDateMillis = fixedClock,
            settlementDateMillis = fixedClock,
            categoryId = catCustom.id,
            accountId = acc.id,
            createdAtMillis = fixedClock,
            updatedAtMillis = fixedClock
        )
        val pkg = AdxPackageHistoryEntity(
            packageId = "${prefix}_pkg_1",
            sourceApp = "AUTOVEX",
            protocolVersion = "1.0",
            syncType = "FULL",
            profile = "FINANCIAL_CORE",
            packageDigest = AdxCryptoSecurity.sha256Hex("pkg_$prefix"),
            overallStatus = "ACCEPTED",
            processedAtMillis = fixedClock
        )
        val mapping = AdxEntityMappingEntity(
            syncUuid = syncUuid,
            sourceApp = "AUTOVEX",
            entityType = "EXPENSE",
            localTable = "transactions",
            localEntityId = tx.id,
            contentDigest = AdxCryptoSecurity.sha256Hex("map_$prefix"),
            lastPackageId = pkg.packageId,
            updatedAtMillis = fixedClock
        )
        val att = AdxAttachmentEntity(
            attachmentId = attId,
            relatedSyncUuid = syncUuid,
            originalName = "recibo.pdf",
            mimeType = "application/pdf",
            sizeBytes = attContent.size.toLong(),
            sha256 = AdxCryptoSecurity.sha256Hex(attContent),
            localPrivatePath = attFile.absolutePath,
            packageId = pkg.packageId,
            importedAtMillis = fixedClock
        )
        val period = FinancialPeriodEntity(
            periodKey = "2026-04",
            status = PeriodStatus.OPEN
        )

        return VexFinBackupPayload(
            accounts = listOf(acc),
            categories = listOf(catDefault, catCustom),
            transactions = listOf(tx),
            financialPeriods = listOf(period),
            adxPackageHistory = listOf(pkg),
            adxEntityMappings = listOf(mapping),
            adxAttachments = listOf(att)
        )
    }

    private fun createController(
        db: ObservableBackupDb,
        filesDir: File,
        onRestoreSucceeded: () -> Unit = {}
    ): VexFinBackupUiController {
        val manager = VexFinBackupManager(
            backupDao = db,
            transactionRunner = db,
            filesDir = filesDir,
            appVersion = "1.0",
            ioDispatcher = Dispatchers.IO,
            clock = { fixedClock }
        )
        return VexFinBackupUiController(
            backupManager = manager,
            currentAppVersion = "1.0",
            ioDispatcher = Dispatchers.IO,
            onRestoreSucceeded = onRestoreSucceeded
        )
    }

    private suspend fun produceValidBackupBytes(prefix: String = "src"): ByteArray {
        val srcDb = ObservableBackupDb().apply { seed(buildSampleFixture(sourceFilesDir, prefix)) }
        val srcCtrl = createController(srcDb, sourceFilesDir)
        assertTrue(srcCtrl.startExportPreparation())
        val selecting = srcCtrl.uiState.value as VexFinBackupUiState.SelectingFile
        val target = InMemorySafWriteTarget(selecting.suggestedFileName!!)
        srcCtrl.completeExportToSafTarget(target)
        assertTrue(srcCtrl.uiState.value is VexFinBackupUiState.Success)
        return target.writtenBytes!!
    }

    // =========================================================================
    // 1. Exportação SAF concluída (com revalidação pelo codec e nome VexFin + data/hora)
    // =========================================================================
    @Test
    fun `01 saf export completes with vexfin filename revalidates output and preserves DB untouched`() = runBlocking {
        val db = ObservableBackupDb().apply { seed(buildSampleFixture(sourceFilesDir, "exp")) }
        val controller = createController(db, sourceFilesDir)

        val started = controller.startExportPreparation()
        assertTrue(started)

        val selectingState = controller.uiState.value
        assertTrue(selectingState is VexFinBackupUiState.SelectingFile)
        val suggested = (selectingState as VexFinBackupUiState.SelectingFile).suggestedFileName!!
        assertTrue("Nome sugerido deve conter vexfin", suggested.startsWith("vexfin_backup_"))
        assertTrue("Nome sugerido deve terminar em .vexfin", suggested.endsWith(VexFinBackupContract.FILE_EXTENSION))

        val safTarget = InMemorySafWriteTarget(suggested)
        controller.completeExportToSafTarget(safTarget)

        val finalState = controller.uiState.value
        assertTrue("Exportação deveria finalizar com Success: $finalState", finalState is VexFinBackupUiState.Success)
        val success = finalState as VexFinBackupUiState.Success
        assertEquals(VexFinBackupOperationKind.EXPORT, success.operation)
        assertEquals(suggested, success.fileName)
        assertNotNull(success.fileSizeBytes)
        assertTrue(success.fileSizeBytes!! > 0L)
        assertEquals(1, success.attachmentCount)
        assertEquals(0, db.deleteCallCount)

        // Verify SAF output bytes pass Stage 1 codec validation independently
        val written = safTarget.writtenBytes!!
        assertTrue(VexFinBackupCodec.decodeAndValidate(written) is VexFinBackupValidationResult.Valid)
    }

    // =========================================================================
    // 2. Cancelamento da exportação
    // =========================================================================
    @Test
    fun `02 cancelling saf export ends in Cancelled state without error or DB modification`() = runBlocking {
        val db = ObservableBackupDb().apply { seed(buildSampleFixture(sourceFilesDir, "cancel_exp")) }
        val controller = createController(db, sourceFilesDir)

        assertTrue(controller.startExportPreparation())
        assertTrue(controller.uiState.value is VexFinBackupUiState.SelectingFile)

        controller.onExportCancelled()

        val state = controller.uiState.value
        assertTrue(state is VexFinBackupUiState.Cancelled)
        assertEquals(VexFinBackupOperationKind.EXPORT, (state as VexFinBackupUiState.Cancelled).operation)
        assertEquals(0, db.deleteCallCount)
        assertFalse(state.isBusy)
    }

    // =========================================================================
    // 3. Seleção de arquivo válido
    // =========================================================================
    @Test
    fun `03 selecting a valid vexfin file displays complete preview metadata and integrity status`() = runBlocking {
        val archiveBytes = produceValidBackupBytes("valid_sel")
        val targetDb = ObservableBackupDb().apply {
            categories.addAll(VexFinDatabase.defaultStructuralCategories())
        }
        val controller = createController(targetDb, targetFilesDir)

        assertTrue(controller.beginRestoreFileSelection())
        assertTrue(controller.uiState.value is VexFinBackupUiState.SelectingFile)

        val readSource = InMemorySafReadSource("vexfin_backup_20260416.vexfin", archiveBytes)
        controller.inspectSelectedRestoreSource(readSource)

        val state = controller.uiState.value
        assertTrue("Deveria aguardar confirmação/início: $state", state is VexFinBackupUiState.AwaitingConfirmation)
        val preview = (state as VexFinBackupUiState.AwaitingConfirmation).preview
        assertEquals(VexFinBackupContract.FORMAT_VERSION, preview.formatVersion)
        assertEquals(VexFinBackupContract.SUPPORTED_SCHEMA_VERSION, preview.schemaVersion)
        assertEquals(fixedClock, preview.createdAtMillis)
        assertEquals(1, preview.recordCounts.accounts)
        assertEquals(1, preview.recordCounts.transactions)
        assertEquals(1, preview.attachmentCount)
        assertTrue(preview.integrityVerified)
        assertTrue(preview.compatibilityWarnings.isNotEmpty()) // Missing default categories notice
    }

    // =========================================================================
    // 4. Arquivo inválido ou corrompido
    // =========================================================================
    @Test
    fun `04 invalid or corrupted backup file transitions to sanitized Error without modifying DB`() = runBlocking {
        val targetDb = ObservableBackupDb().apply {
            accounts.add(
                AccountEntity(id = "untouched", name = "Conta", institution = "Banco", type = AccountType.CHECKING)
            )
        }
        val controller = createController(targetDb, targetFilesDir)

        assertTrue(controller.beginRestoreFileSelection())
        val badSource = InMemorySafReadSource(
            "corrompido.vexfin",
            "NOT-A-VALID-VEXFIN-ZIP".toByteArray(StandardCharsets.UTF_8)
        )
        controller.inspectSelectedRestoreSource(badSource)

        val state = controller.uiState.value
        assertTrue(state is VexFinBackupUiState.Error)
        val err = state as VexFinBackupUiState.Error
        assertEquals(VexFinBackupOperationKind.RESTORE, err.operation)
        assertFalse(err.message.contains("/data/"))
        assertFalse(err.message.contains("Exception"))
        assertEquals(0, targetDb.deleteCallCount)
        assertEquals(listOf("untouched"), targetDb.accounts.map { it.id })
    }

    // =========================================================================
    // 5. Banco ocupado exigindo confirmação
    // =========================================================================
    @Test
    fun `05 occupied database requires explicit confirmation and completes restore with safety backup`() = runBlocking {
        val archiveBytes = produceValidBackupBytes("occ_in")
        val targetDb = ObservableBackupDb().apply {
            seed(buildSampleFixture(targetFilesDir, "existing_real"))
        }
        val controller = createController(targetDb, targetFilesDir)

        assertTrue(controller.beginRestoreFileSelection())
        controller.inspectSelectedRestoreSource(InMemorySafReadSource("backup.vexfin", archiveBytes))

        val awaiting = controller.uiState.value as VexFinBackupUiState.AwaitingConfirmation
        assertTrue(awaiting.requiresOverwriteConfirmation)
        assertNotNull(awaiting.currentOccupancy)
        assertTrue(awaiting.currentOccupancy!!.hasOccupiedData)

        // Confirm explicitly
        val executed = controller.executePendingRestore(explicitOverwriteConfirmation = true)
        assertTrue(executed)

        val finalState = controller.uiState.value as VexFinBackupUiState.Success
        assertEquals(VexFinBackupOperationKind.RESTORE, finalState.operation)
        assertTrue(finalState.safetyBackupCreated)
        assertTrue(targetDb.accounts.any { it.id == "occ_in_acc_1" })
        assertFalse(targetDb.accounts.any { it.id == "existing_real_acc_1" })
    }

    // =========================================================================
    // 6. Banco vazio permitindo restauração sem confirmação
    // =========================================================================
    @Test
    fun `06 empty database allows direct restore without overwrite confirmation`() = runBlocking {
        val archiveBytes = produceValidBackupBytes("empty_in")
        val targetDb = ObservableBackupDb().apply {
            categories.addAll(VexFinDatabase.defaultStructuralCategories())
        }
        val controller = createController(targetDb, targetFilesDir)

        assertTrue(controller.beginRestoreFileSelection())
        controller.inspectSelectedRestoreSource(InMemorySafReadSource("backup.vexfin", archiveBytes))

        val awaiting = controller.uiState.value as VexFinBackupUiState.AwaitingConfirmation
        assertFalse("Banco vazio não deve exigir confirmação de substituição", awaiting.requiresOverwriteConfirmation)
        assertNull(awaiting.currentOccupancy)

        // Execute directly without overwrite confirmation flag
        val executed = controller.executePendingRestore(explicitOverwriteConfirmation = false)
        assertTrue(executed)

        val finalState = controller.uiState.value as VexFinBackupUiState.Success
        assertFalse(finalState.safetyBackupCreated)
        assertEquals(listOf("empty_in_acc_1"), targetDb.accounts.map { it.id })
    }

    // =========================================================================
    // 7. QueryFailure bloqueando restauração
    // =========================================================================
    @Test
    fun `07 QueryFailure blocks restore completely and never treats failure as empty DB`() = runBlocking {
        val archiveBytes = produceValidBackupBytes("qf_in")
        val targetDb = ObservableBackupDb().apply {
            accounts.add(AccountEntity(id = "safe_acc", name = "Seguro", institution = "Banco", type = AccountType.CHECKING))
            failOccupancyQuery = true
        }
        val controller = createController(targetDb, targetFilesDir)

        assertTrue(controller.beginRestoreFileSelection())
        controller.inspectSelectedRestoreSource(InMemorySafReadSource("backup.vexfin", archiveBytes))

        val state = controller.uiState.value
        assertTrue("QueryFailure deve transitar para Error bloqueando restauração: $state", state is VexFinBackupUiState.Error)
        val err = state as VexFinBackupUiState.Error
        assertTrue(err.title.contains("bloqueada", ignoreCase = true))
        assertFalse("Erro não deve vazar caminhos internos", err.message.contains("/data/"))

        // Even attempting to call executePendingRestore afterwards must be rejected
        assertFalse(controller.executePendingRestore(explicitOverwriteConfirmation = true))
        assertEquals(0, targetDb.deleteCallCount)
        assertEquals(listOf("safe_acc"), targetDb.accounts.map { it.id })
    }

    // =========================================================================
    // 8. Cancelamento da seleção (SAF e pré-visualização)
    // =========================================================================
    @Test
    fun `08 cancelling restore selection or preview ends in Cancelled with zero DB changes`() = runBlocking {
        val archiveBytes = produceValidBackupBytes("canc_in")
        val targetDb = ObservableBackupDb().apply {
            seed(buildSampleFixture(targetFilesDir, "keep_cancel"))
        }
        val controller = createController(targetDb, targetFilesDir)

        // 8a. Cancel SAF picker
        assertTrue(controller.beginRestoreFileSelection())
        controller.onRestoreSelectionCancelled()
        val cancelledPicker = controller.uiState.value
        assertTrue(cancelledPicker is VexFinBackupUiState.Cancelled)
        assertEquals(VexFinBackupOperationKind.RESTORE, (cancelledPicker as VexFinBackupUiState.Cancelled).operation)
        assertEquals(0, targetDb.deleteCallCount)

        // 8b. Select valid file, then cancel preview dialog
        assertTrue(controller.beginRestoreFileSelection())
        controller.inspectSelectedRestoreSource(InMemorySafReadSource("backup.vexfin", archiveBytes))
        assertTrue(controller.uiState.value is VexFinBackupUiState.AwaitingConfirmation)
        controller.cancelPendingRestore()
        assertTrue(controller.uiState.value is VexFinBackupUiState.Cancelled)
        assertEquals(0, targetDb.deleteCallCount)
        assertTrue(targetDb.accounts.any { it.id == "keep_cancel_acc_1" })
    }

    // =========================================================================
    // 9. Toques repetidos e operações simultâneas
    // =========================================================================
    @Test
    fun `09 repeated taps and simultaneous export or restore operations are blocked`() = runBlocking {
        val db = ObservableBackupDb().apply { seed(buildSampleFixture(sourceFilesDir, "conc")) }
        val startBarrier = CompletableDeferred<Unit>()
        val releaseBarrier = CompletableDeferred<Unit>()
        db.readBarrierStart = startBarrier
        db.readBarrierRelease = releaseBarrier

        val controller = createController(db, sourceFilesDir)

        // Launch export that pauses mid-read
        val firstExport = async(Dispatchers.IO) {
            controller.startExportPreparation()
        }
        startBarrier.await()
        assertTrue(controller.uiState.value.isBusy)

        // Repeated tap on export AND simultaneous restore tap must BOTH be rejected
        assertFalse(controller.startExportPreparation())
        assertFalse(controller.beginRestoreFileSelection())

        releaseBarrier.complete(Unit)
        assertTrue(firstExport.await())
        assertTrue(controller.uiState.value is VexFinBackupUiState.SelectingFile)

        // While SAF picker is open, another export/restore tap is still blocked
        assertFalse(controller.startExportPreparation())
        assertFalse(controller.beginRestoreFileSelection())

        // After cancelling SAF picker, operations are allowed again
        controller.onExportCancelled()
        assertTrue(controller.beginRestoreFileSelection())
    }

    // =========================================================================
    // 10. Falhas de leitura e gravação (com sanitização de mensagens)
    // =========================================================================
    @Test
    fun `10 saf write read and post-write verification failures return sanitized Error without leaking paths`() = runBlocking {
        val db = ObservableBackupDb().apply { seed(buildSampleFixture(sourceFilesDir, "ioerr")) }
        val controller = createController(db, sourceFilesDir)

        // 10a. SAF write failure
        assertTrue(controller.startExportPreparation())
        controller.completeExportToSafTarget(InMemorySafWriteTarget("out.vexfin", failOnWrite = true))
        val writeErr = controller.uiState.value as VexFinBackupUiState.Error
        assertEquals(VexFinBackupOperationKind.EXPORT, writeErr.operation)
        assertFalse("Mensagem não pode expor caminho interno: ${writeErr.message}", writeErr.message.contains("/storage/emulated/0"))
        assertFalse("Mensagem não pode expor prefixo de exceção: ${writeErr.message}", writeErr.message.contains("java.io.IOException"))

        // 10b. SAF post-write re-validation failure (written file corrupted on disk)
        assertTrue(controller.startExportPreparation())
        controller.completeExportToSafTarget(InMemorySafWriteTarget("corrupt_write.vexfin", corruptReadBack = true))
        val verifyErr = controller.uiState.value as VexFinBackupUiState.Error
        assertEquals(VexFinBackupOperationKind.EXPORT, verifyErr.operation)

        // 10c. SAF read failure during restore inspection
        assertTrue(controller.beginRestoreFileSelection())
        controller.inspectSelectedRestoreSource(InMemorySafReadSource("unreadable.vexfin", ByteArray(0), failOnOpen = true))
        val readErr = controller.uiState.value as VexFinBackupUiState.Error
        assertEquals(VexFinBackupOperationKind.RESTORE, readErr.operation)
        assertFalse("Mensagem não pode expor caminho interno: ${readErr.message}", readErr.message.contains("/data/user/0"))
        assertEquals(0, db.deleteCallCount)
    }

    // =========================================================================
    // 11. Atualização da interface após sucesso (via observação reativa do banco)
    // =========================================================================
    @Test
    fun `11 ui reactive flows and callback refresh automatically after successful restore without recreating DB`() = runBlocking {
        val archiveBytes = produceValidBackupBytes("fresh_ui")
        val targetDb = ObservableBackupDb().apply {
            categories.addAll(VexFinDatabase.defaultStructuralCategories())
        }
        assertTrue(targetDb.observedAccounts.value.isEmpty())
        assertTrue(targetDb.observedTransactions.value.isEmpty())

        var callbackInvocations = 0
        val controller = createController(targetDb, targetFilesDir) {
            callbackInvocations++
        }

        assertTrue(controller.beginRestoreFileSelection())
        controller.inspectSelectedRestoreSource(InMemorySafReadSource("fresh.vexfin", archiveBytes))
        assertTrue(controller.executePendingRestore(explicitOverwriteConfirmation = false))

        assertEquals(1, callbackInvocations)
        assertTrue(controller.uiState.value is VexFinBackupUiState.Success)
        // Observed StateFlows automatically reflect restored entities on the SAME DB instance
        assertEquals(listOf("fresh_ui_acc_1"), targetDb.observedAccounts.value.map { it.id })
        assertEquals(listOf("fresh_ui_tx_1"), targetDb.observedTransactions.value.map { it.id })
    }

    // =========================================================================
    // 12. Garantia de que nenhuma restauração ocorre antes da confirmação quando banco ocupado
    // =========================================================================
    @Test
    fun `12 no restore executes before explicit confirmation when database is occupied`() = runBlocking {
        val archiveBytes = produceValidBackupBytes("blocked_until_confirm")
        val targetDb = ObservableBackupDb().apply {
            seed(buildSampleFixture(targetFilesDir, "protected_existing"))
        }
        val controller = createController(targetDb, targetFilesDir)

        assertTrue(controller.beginRestoreFileSelection())
        controller.inspectSelectedRestoreSource(InMemorySafReadSource("incoming.vexfin", archiveBytes))

        // After inspection, state is AwaitingConfirmation(requiresOverwriteConfirmation = true) and ZERO deletes ran
        val awaiting = controller.uiState.value as VexFinBackupUiState.AwaitingConfirmation
        assertTrue(awaiting.requiresOverwriteConfirmation)
        assertEquals(0, targetDb.deleteCallCount)

        // Calling executePendingRestore with explicitOverwriteConfirmation = false MUST BE REJECTED!
        val rejected = controller.executePendingRestore(explicitOverwriteConfirmation = false)
        assertFalse("Restauração sobre banco ocupado sem confirmação explícita deve ser bloqueada", rejected)
        assertTrue(controller.uiState.value is VexFinBackupUiState.AwaitingConfirmation)
        assertEquals(0, targetDb.deleteCallCount)
        assertEquals(listOf("protected_existing_acc_1"), targetDb.accounts.map { it.id })
        assertEquals(listOf("protected_existing_tx_1"), targetDb.transactions.map { it.id })
    }
}
