package com.example

import com.example.data.backup.DefaultVexFinAttachmentPromoter
import com.example.data.backup.PendingRestoreRecoveryResult
import com.example.data.backup.SafetyBackupResult
import com.example.data.backup.VexFinAttachmentPromoter
import com.example.data.backup.VexFinBackupManager
import com.example.data.backup.VexFinPreparedExport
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
import com.example.domain.backup.DatabaseOccupancyResult
import com.example.domain.backup.VexFinBackupCodec
import com.example.domain.backup.VexFinBackupExportOutcome
import com.example.domain.backup.VexFinBackupPayload
import com.example.domain.backup.VexFinBackupRestoreOutcome
import com.example.domain.backup.VexFinBackupValidationResult
import com.example.domain.model.AccountType
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.PeriodStatus
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.SyncState
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.integration.adx.AdxCryptoSecurity
import com.example.integration.adx.AdxProtocolConstants
import com.example.integration.adx.InMemoryAdxKeyTrustStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Properties

/**
 * Pure-JVM targeted unit tests for Stage 2 ([VexFinBackupManager] + [VexFinBackupDao] contract).
 * Uses a real transactional in-memory SQLite-semantics database store (strict ABORT PK/UNIQUE
 * checks + full snapshot rollback on any exception inside a transaction) and real temporary
 * filesystem directories to validate every safety guarantee without emulator flakiness.
 */
class VexFinBackupManagerTest {

    private lateinit var tempRoot: File
    private lateinit var sourceFilesDir: File
    private lateinit var targetFilesDir: File

    private val fixedClockMillis = 1_776_211_200_000L // 2026-04-15T00:00:00Z

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("vexfin_stage2_test_").toFile()
        sourceFilesDir = File(tempRoot, "device_source").apply { mkdirs() }
        targetFilesDir = File(tempRoot, "device_target").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    // =========================================================================
    // Transactional In-Memory Room v3 Double (Strict ABORT + Full Rollback)
    // =========================================================================

    private data class TableSnapshot(
        val accounts: List<AccountEntity>,
        val categories: List<CategoryEntity>,
        val transactions: List<TransactionEntity>,
        val vehicles: List<VehicleEntity>,
        val vehicleEvents: List<VehicleEventEntity>,
        val reimbursements: List<ReimbursementEntity>,
        val financialPeriods: List<FinancialPeriodEntity>,
        val auditLogs: List<AuditLogEntity>,
        val adxImportLogs: List<AdxImportLogEntity>,
        val adxPackageHistory: List<AdxPackageHistoryEntity>,
        val adxEntityMappings: List<AdxEntityMappingEntity>,
        val adxConflicts: List<AdxConflictEntity>,
        val adxReceiptHistory: List<AdxReceiptHistoryEntity>,
        val adxAttachments: List<AdxAttachmentEntity>
    )

    private class TransactionalInMemoryBackupDb : VexFinBackupDao, VexFinTransactionRunner {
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

        var deleteCallCount = 0
        var failOccupancyQuery: Boolean = false
        var failOnInsertTransactions: Boolean = false
        var readBarrierStart: CompletableDeferred<Unit>? = null
        var readBarrierRelease: CompletableDeferred<Unit>? = null

        private fun captureSnapshot(): TableSnapshot = TableSnapshot(
            accounts = accounts.toList(),
            categories = categories.toList(),
            transactions = transactions.toList(),
            vehicles = vehicles.toList(),
            vehicleEvents = vehicleEvents.toList(),
            reimbursements = reimbursements.toList(),
            financialPeriods = financialPeriods.toList(),
            auditLogs = auditLogs.toList(),
            adxImportLogs = adxImportLogs.toList(),
            adxPackageHistory = adxPackageHistory.toList(),
            adxEntityMappings = adxEntityMappings.toList(),
            adxConflicts = adxConflicts.toList(),
            adxReceiptHistory = adxReceiptHistory.toList(),
            adxAttachments = adxAttachments.toList()
        )

        private fun restoreSnapshot(s: TableSnapshot) {
            accounts = s.accounts.toMutableList()
            categories = s.categories.toMutableList()
            transactions = s.transactions.toMutableList()
            vehicles = s.vehicles.toMutableList()
            vehicleEvents = s.vehicleEvents.toMutableList()
            reimbursements = s.reimbursements.toMutableList()
            financialPeriods = s.financialPeriods.toMutableList()
            auditLogs = s.auditLogs.toMutableList()
            adxImportLogs = s.adxImportLogs.toMutableList()
            adxPackageHistory = s.adxPackageHistory.toMutableList()
            adxEntityMappings = s.adxEntityMappings.toMutableList()
            adxConflicts = s.adxConflicts.toMutableList()
            adxReceiptHistory = s.adxReceiptHistory.toMutableList()
            adxAttachments = s.adxAttachments.toMutableList()
        }

        override suspend fun <R> runInTransaction(block: suspend () -> R): R {
            val preTxSnapshot = captureSnapshot()
            return try {
                block()
            } catch (t: Throwable) {
                restoreSnapshot(preTxSnapshot)
                throw t
            }
        }

        fun seedPayload(payload: VexFinBackupPayload) {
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

        private fun <T> insertStrict(target: MutableList<T>, items: List<T>, keyFn: (T) -> String, table: String) {
            val keys = target.mapTo(HashSet(), keyFn)
            for (item in items) {
                val k = keyFn(item)
                if (!keys.add(k)) {
                    throw IllegalStateException("UNIQUE/PK constraint failed on $table.$k (ABORT)")
                }
                target.add(item)
            }
        }

        override suspend fun insertAccounts(items: List<AccountEntity>) = insertStrict(accounts, items, { it.id }, "accounts")
        override suspend fun insertCategories(items: List<CategoryEntity>) = insertStrict(categories, items, { it.id }, "categories")
        override suspend fun insertTransactions(items: List<TransactionEntity>) {
            if (failOnInsertTransactions) {
                throw IllegalStateException("Falha simulada durante inserção em lote na tabela transactions.")
            }
            insertStrict(transactions, items, { it.id }, "transactions")
        }
        override suspend fun insertVehicles(items: List<VehicleEntity>) = insertStrict(vehicles, items, { it.id }, "vehicles")
        override suspend fun insertVehicleEvents(items: List<VehicleEventEntity>) = insertStrict(vehicleEvents, items, { it.id }, "vehicle_events")
        override suspend fun insertReimbursements(items: List<ReimbursementEntity>) = insertStrict(reimbursements, items, { it.id }, "reimbursements")
        override suspend fun insertFinancialPeriods(items: List<FinancialPeriodEntity>) = insertStrict(financialPeriods, items, { it.periodKey }, "financial_periods")
        override suspend fun insertAuditLogs(items: List<AuditLogEntity>) = insertStrict(auditLogs, items, { it.id }, "audit_logs")
        override suspend fun insertAdxImportLogs(items: List<AdxImportLogEntity>) {
            val extIds = adxImportLogs.mapTo(HashSet()) { it.recordExternalId }
            items.forEach {
                if (!extIds.add(it.recordExternalId)) {
                    throw IllegalStateException("UNIQUE constraint failed on adx_import_logs.recordExternalId=${it.recordExternalId}")
                }
            }
            insertStrict(adxImportLogs, items, { it.id }, "adx_import_logs")
        }
        override suspend fun insertAdxPackageHistory(items: List<AdxPackageHistoryEntity>) = insertStrict(adxPackageHistory, items, { it.packageId }, "adx_package_history")
        override suspend fun insertAdxEntityMappings(items: List<AdxEntityMappingEntity>) = insertStrict(adxEntityMappings, items, { it.syncUuid }, "adx_entity_mappings")
        override suspend fun insertAdxConflicts(items: List<AdxConflictEntity>) = insertStrict(adxConflicts, items, { it.id }, "adx_conflicts")
        override suspend fun insertAdxReceiptHistory(items: List<AdxReceiptHistoryEntity>) = insertStrict(adxReceiptHistory, items, { it.receiptId }, "adx_receipt_history")
        override suspend fun insertAdxAttachments(items: List<AdxAttachmentEntity>) = insertStrict(adxAttachments, items, { it.attachmentId }, "adx_attachments")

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
            if (failOccupancyQuery) throw IllegalStateException("SQLite disk I/O error simulado na consulta de ocupação")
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
    // Rich 14-Table Fixture Builder (With Real Physical Attachment On Disk)
    // =========================================================================

    private fun writePhysicalAttachment(
        filesDir: File,
        syncUuid: String,
        attachmentId: String,
        originalName: String,
        content: ByteArray
    ): File {
        val dir = File(File(filesDir, VexFinBackupManager.ATTACHMENTS_DIR_NAME), syncUuid)
        dir.mkdirs()
        val safeName = "${attachmentId}_${originalName.replace(Regex("[^a-zA-Z0-9._-]"), "_")}"
        val file = File(dir, safeName)
        FileOutputStream(file).use {
            it.write(content)
            it.flush()
            it.fd.sync()
        }
        return file
    }

    private fun createRich14TableFixture(
        filesDir: File,
        prefix: String = "src",
        attachmentContent: ByteArray = "PDF-RECIBO-VEXFIN-$prefix".toByteArray(StandardCharsets.UTF_8)
    ): VexFinBackupPayload {
        val syncUuid = "11111111-2222-4333-8444-555555555555"
        val attId = "${prefix}_att_01"
        val attFile = writePhysicalAttachment(
            filesDir = filesDir,
            syncUuid = syncUuid,
            attachmentId = attId,
            originalName = "comprovante_pedagio.pdf",
            content = attachmentContent
        )
        val attSha = AdxCryptoSecurity.sha256Hex(attachmentContent)

        val accActive = AccountEntity(
            id = "${prefix}_acc_active",
            name = "Conta Principal $prefix",
            institution = "Banco Real",
            type = AccountType.CHECKING,
            initialBalanceCents = 250_000L,
            isActive = true,
            isDemoData = false,
            updatedAtMillis = fixedClockMillis
        )
        val accInactive = AccountEntity(
            id = "${prefix}_acc_inactive",
            name = "Conta Encerrada $prefix",
            institution = "Banco Antigo",
            type = AccountType.CREDIT_CARD,
            creditLimitCents = 400_000L,
            closingDay = 10,
            dueDay = 20,
            lastFourDigits = "8899",
            isActive = false,
            isDemoData = false,
            updatedAtMillis = fixedClockMillis
        )
        val accDemo = AccountEntity(
            id = "${prefix}_acc_demo",
            name = "Conta Demo $prefix",
            institution = "Demo Bank",
            type = AccountType.SAVINGS,
            isActive = true,
            isDemoData = true,
            updatedAtMillis = fixedClockMillis
        )

        // Include only a subset of structural defaults plus a custom active and custom archived category
        // so restore also proves missing structural defaults are reconstructed without duplicates.
        val catDefaultSalary = VexFinDatabase.defaultStructuralCategories().first { it.id == "cat_inc_salary" }
        val catDefaultFuel = VexFinDatabase.defaultStructuralCategories().first { it.id == "cat_exp_fuel" }
        val catCustomActive = CategoryEntity(
            id = "${prefix}_cat_custom_active",
            name = "Consultoria $prefix",
            type = TransactionType.INCOME,
            iconKey = "work",
            colorHex = 0xFF00E676,
            isCustom = true,
            isArchived = false
        )
        val catCustomArchived = CategoryEntity(
            id = "${prefix}_cat_custom_archived",
            name = "Despesa Legada Arquivada $prefix",
            type = TransactionType.EXPENSE,
            iconKey = "receipt",
            colorHex = 0xFFFF6B6B,
            isCustom = true,
            isArchived = true
        )

        val vehicle = VehicleEntity(
            id = "${prefix}_veh_01",
            name = "SUV Executivo $prefix",
            plate = "VEX2026",
            odometerKm = 32_500.5,
            reimbursementRatePerKmCents = 165L,
            externalVehicleId = "autovex_veh_1",
            isDemoData = false,
            updatedAtMillis = fixedClockMillis
        )

        val txReal1 = TransactionEntity(
            id = "${prefix}_tx_installment_1",
            title = "Equipamento (1/2)",
            notes = "Parcela 1 preservada",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 50_000L,
            effectiveAmountCents = 50_000L,
            competencyDateMillis = fixedClockMillis,
            settlementDateMillis = fixedClockMillis,
            categoryId = catCustomArchived.id,
            accountId = accInactive.id,
            recurrence = RecurrenceFrequency.NONE,
            installmentIndex = 1,
            installmentTotal = 2,
            installmentGroupId = "${prefix}_grp_equip",
            vehicleId = vehicle.id,
            vehicleCostType = VehicleCostType.FUEL,
            isDemoData = false,
            createdAtMillis = fixedClockMillis,
            updatedAtMillis = fixedClockMillis
        )
        val txCancelled = TransactionEntity(
            id = "${prefix}_tx_cancelled",
            title = "Lançamento Cancelado $prefix",
            notes = "Cancelamento lógico obrigatório",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.CANCELLED,
            plannedAmountCents = 12_345L,
            effectiveAmountCents = 0L,
            competencyDateMillis = fixedClockMillis,
            categoryId = catDefaultFuel.id,
            accountId = accActive.id,
            isDemoData = false,
            createdAtMillis = fixedClockMillis,
            updatedAtMillis = fixedClockMillis
        )
        val txDemo = TransactionEntity(
            id = "${prefix}_tx_demo",
            title = "Receita Demonstrativa $prefix",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 99_900L,
            effectiveAmountCents = 99_900L,
            competencyDateMillis = fixedClockMillis,
            settlementDateMillis = fixedClockMillis,
            categoryId = catDefaultSalary.id,
            accountId = accDemo.id,
            isDemoData = true,
            createdAtMillis = fixedClockMillis,
            updatedAtMillis = fixedClockMillis
        )

        val vehEvent = VehicleEventEntity(
            id = "${prefix}_vev_01",
            vehicleId = vehicle.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem Corporativa $prefix",
            distanceKm = 180.0,
            totalAmountCents = 0L,
            eventDateMillis = fixedClockMillis,
            linkedTransactionId = txReal1.id,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX,
            externalRecordId = "${prefix}_ext_vev_01",
            isDemoData = false,
            createdAtMillis = fixedClockMillis
        )

        val reimb = ReimbursementEntity(
            id = "${prefix}_reimb_01",
            vehicleId = vehicle.id,
            vehicleEventId = vehEvent.id,
            description = "Reembolso Viagem $prefix",
            distanceKm = 180.0,
            ratePerKmCents = 165L,
            amountDueCents = 29_700L,
            amountRequestedCents = 29_700L,
            amountReceivedCents = 0L,
            status = ReimbursementStatus.REQUESTED,
            linkedCashFlowTransactionId = txReal1.id,
            isDemoData = false,
            createdAtMillis = fixedClockMillis,
            updatedAtMillis = fixedClockMillis
        )

        val period = FinancialPeriodEntity(
            periodKey = "2026-04",
            status = PeriodStatus.CLOSED,
            closedAtMillis = fixedClockMillis,
            notes = "Fechado $prefix"
        )

        val auditLog = AuditLogEntity(
            id = "${prefix}_audit_01",
            entityType = "TRANSACTION",
            entityId = txCancelled.id,
            action = "CANCEL",
            summary = "Cancelamento auditado $prefix",
            actor = "USUARIO_LOCAL",
            timestampMillis = fixedClockMillis
        )

        val pkgHistory = AdxPackageHistoryEntity(
            packageId = "${prefix}_pkg_01",
            sourceApp = AdxProtocolConstants.EXPECTED_SOURCE_APP,
            protocolVersion = "1.0",
            syncType = "FULL",
            profile = "FINANCIAL_CORE",
            packageDigest = AdxCryptoSecurity.sha256Hex("pkg_$prefix"),
            overallStatus = "ACCEPTED",
            confirmedCursor = "cursor_001",
            acceptedCount = 1,
            processedAtMillis = fixedClockMillis
        )

        val importLog = AdxImportLogEntity(
            id = "${prefix}_imp_01",
            packageId = pkgHistory.packageId,
            recordExternalId = "${prefix}_ext_rec_01",
            recordType = "VEHICLE_EVENT",
            checksum = AdxCryptoSecurity.sha256Hex("rec_$prefix"),
            importStatus = "ACCEPTED",
            localEntityId = vehEvent.id,
            importedAtMillis = fixedClockMillis
        )

        val mapping = AdxEntityMappingEntity(
            syncUuid = syncUuid,
            sourceApp = AdxProtocolConstants.EXPECTED_SOURCE_APP,
            entityType = "TRIP",
            localTable = "vehicle_events",
            localEntityId = vehEvent.id,
            secondaryLocalId = reimb.id,
            contentDigest = AdxCryptoSecurity.sha256Hex("map_$prefix"),
            recordVersion = 2L,
            lastChangeId = "${prefix}_chg_01",
            lastPackageId = pkgHistory.packageId,
            isDeleted = false,
            metadataJson = "{\"origin\":\"autovex\"}",
            updatedAtMillis = fixedClockMillis
        )

        val conflict = AdxConflictEntity(
            id = "${prefix}_conf_01",
            packageId = pkgHistory.packageId,
            changeId = "${prefix}_chg_01",
            syncUuid = syncUuid,
            entityType = "TRIP",
            conflictCode = "PERIOD_CLOSED",
            reason = "Período fechado",
            resolutionStatus = "RESOLVED",
            createdAtMillis = fixedClockMillis
        )

        val receipt = AdxReceiptHistoryEntity(
            receiptId = "${prefix}_rcpt_01",
            packageId = pkgHistory.packageId,
            sourceApp = AdxProtocolConstants.EXPECTED_SOURCE_APP,
            destinationApp = "VEXFIN",
            protocolVersion = "1.0",
            syncType = "FULL",
            overallStatus = "ACCEPTED",
            confirmedCursor = "cursor_001",
            packageDigest = pkgHistory.packageDigest,
            receiptJson = "{\"receiptId\":\"${prefix}_rcpt_01\"}",
            signatureBase64 = "MEUCIQDummyPublicSignature==",
            createdAtMillis = fixedClockMillis
        )

        val attachment = AdxAttachmentEntity(
            attachmentId = attId,
            relatedSyncUuid = syncUuid,
            originalName = "comprovante_pedagio.pdf",
            mimeType = "application/pdf",
            sizeBytes = attachmentContent.size.toLong(),
            sha256 = attSha,
            localPrivatePath = attFile.absolutePath,
            packageId = pkgHistory.packageId,
            importedAtMillis = fixedClockMillis
        )

        return VexFinBackupPayload(
            accounts = listOf(accActive, accInactive, accDemo),
            categories = listOf(catDefaultSalary, catDefaultFuel, catCustomActive, catCustomArchived),
            transactions = listOf(txReal1, txCancelled, txDemo),
            vehicles = listOf(vehicle),
            vehicleEvents = listOf(vehEvent),
            reimbursements = listOf(reimb),
            financialPeriods = listOf(period),
            auditLogs = listOf(auditLog),
            adxImportLogs = listOf(importLog),
            adxPackageHistory = listOf(pkgHistory),
            adxEntityMappings = listOf(mapping),
            adxConflicts = listOf(conflict),
            adxReceiptHistory = listOf(receipt),
            adxAttachments = listOf(attachment)
        )
    }

    private fun buildManager(
        db: TransactionalInMemoryBackupDb,
        filesDir: File,
        trustStore: InMemoryAdxKeyTrustStore? = null,
        promoter: VexFinAttachmentPromoter = DefaultVexFinAttachmentPromoter,
        safetyBackupOverride: (suspend () -> SafetyBackupResult)? = null
    ): VexFinBackupManager = VexFinBackupManager(
        backupDao = db,
        transactionRunner = db,
        filesDir = filesDir,
        appVersion = "1.0",
        adxTrustStore = trustStore,
        ioDispatcher = Dispatchers.IO,
        clock = { fixedClockMillis },
        attachmentPromoter = promoter,
        safetyBackupOverride = safetyBackupOverride
    )

    // =========================================================================
    // TEST 1: Exportação preserva as 14 tabelas (read-only + caminho relativo)
    // =========================================================================
    @Test
    fun `01 export preserves all 14 Room tables with portable attachment paths and does not mutate DB`() = runBlocking {
        val db = TransactionalInMemoryBackupDb()
        val fixture = createRich14TableFixture(sourceFilesDir, prefix = "exp")
        db.seedPayload(fixture)

        val trustStore = InMemoryAdxKeyTrustStore().apply {
            val senderKp = AdxCryptoSecurity.generateEphemeralP256KeyPair()
            trustSender(AdxProtocolConstants.EXPECTED_SOURCE_APP, senderKp.public)
        }
        val manager = buildManager(db, sourceFilesDir, trustStore = trustStore)

        val destFile = File(tempRoot, "exported_full.vexfin")
        val outcome = manager.exportToFile(destFile)

        assertTrue("Exportação deveria concluir com sucesso: $outcome", outcome is VexFinBackupExportOutcome.Success)
        val success = outcome as VexFinBackupExportOutcome.Success
        assertTrue(destFile.exists())
        assertEquals(0, db.deleteCallCount)

        val validated = VexFinBackupCodec.decodeAndValidate(destFile.readBytes())
        assertTrue(validated is VexFinBackupValidationResult.Valid)
        val parsed = (validated as VexFinBackupValidationResult.Valid).backup

        assertEquals(success.archiveSha256, parsed.archiveSha256)
        assertEquals(3, parsed.payload.accounts.size)
        assertEquals(4, parsed.payload.categories.size)
        assertEquals(3, parsed.payload.transactions.size)
        assertEquals(1, parsed.payload.vehicles.size)
        assertEquals(1, parsed.payload.vehicleEvents.size)
        assertEquals(1, parsed.payload.reimbursements.size)
        assertEquals(1, parsed.payload.financialPeriods.size)
        assertEquals(1, parsed.payload.auditLogs.size)
        assertEquals(1, parsed.payload.adxImportLogs.size)
        assertEquals(1, parsed.payload.adxPackageHistory.size)
        assertEquals(1, parsed.payload.adxEntityMappings.size)
        assertEquals(1, parsed.payload.adxConflicts.size)
        assertEquals(1, parsed.payload.adxReceiptHistory.size)
        assertEquals(1, parsed.payload.adxAttachments.size)
        assertNotNull(parsed.payload.publicAdxPairing)

        // Portable relative path (must NOT leak source device absolute path)
        val exportedPath = parsed.payload.adxAttachments.single().localPrivatePath
        assertFalse("Caminho exportado não deve ser absoluto: $exportedPath", File(exportedPath).isAbsolute)
        assertTrue("Caminho exportado deve ser relativo a adx_attachments/: $exportedPath", exportedPath.startsWith("adx_attachments/"))
    }

    // =========================================================================
    // TEST 2: Contas inativas e categorias arquivadas são preservadas
    // =========================================================================
    @Test
    fun `02 inactive accounts and archived categories are preserved across export and restore`() = runBlocking {
        val srcDb = TransactionalInMemoryBackupDb()
        srcDb.seedPayload(createRich14TableFixture(sourceFilesDir, prefix = "arch"))
        val srcManager = buildManager(srcDb, sourceFilesDir)

        val prepared = srcManager.prepareFullExport() as VexFinPreparedExport.Ready
        val targetDb = TransactionalInMemoryBackupDb()
        val targetManager = buildManager(targetDb, targetFilesDir)

        val restoreOutcome = targetManager.restoreFromBytes(prepared.archiveBytes, confirmedOverwrite = false)
        assertTrue(restoreOutcome is VexFinBackupRestoreOutcome.Restored)

        val inactiveAcc = targetDb.accounts.firstOrNull { it.id == "arch_acc_inactive" }
        assertNotNull(inactiveAcc)
        assertFalse(inactiveAcc!!.isActive)
        assertEquals("8899", inactiveAcc.lastFourDigits)

        val archivedCat = targetDb.categories.firstOrNull { it.id == "arch_cat_custom_archived" }
        assertNotNull(archivedCat)
        assertTrue(archivedCat!!.isArchived)
        assertTrue(archivedCat.isCustom)
    }

    // =========================================================================
    // TEST 3: Lançamentos cancelados e demonstração são preservados
    // =========================================================================
    @Test
    fun `03 cancelled transactions and demo records are preserved across export and restore`() = runBlocking {
        val srcDb = TransactionalInMemoryBackupDb()
        srcDb.seedPayload(createRich14TableFixture(sourceFilesDir, prefix = "cd"))
        val srcManager = buildManager(srcDb, sourceFilesDir)

        val prepared = srcManager.prepareFullExport() as VexFinPreparedExport.Ready
        val targetDb = TransactionalInMemoryBackupDb()
        val targetManager = buildManager(targetDb, targetFilesDir)

        val outcome = targetManager.restoreFromBytes(prepared.archiveBytes, confirmedOverwrite = false)
        assertTrue(outcome is VexFinBackupRestoreOutcome.Restored)

        val cancelledTx = targetDb.transactions.firstOrNull { it.id == "cd_tx_cancelled" }
        assertNotNull(cancelledTx)
        assertEquals(TransactionStatus.CANCELLED, cancelledTx!!.status)
        assertEquals(12_345L, cancelledTx.plannedAmountCents)

        val demoTx = targetDb.transactions.firstOrNull { it.id == "cd_tx_demo" }
        assertNotNull(demoTx)
        assertTrue(demoTx!!.isDemoData)

        val demoAcc = targetDb.accounts.firstOrNull { it.id == "cd_acc_demo" }
        assertNotNull(demoAcc)
        assertTrue(demoAcc!!.isDemoData)
    }

    // =========================================================================
    // TEST 4: Banco vazio permite importação sem confirmação
    // =========================================================================
    @Test
    fun `04 empty database with structural default categories and demo audit log allows restore without confirmation`() = runBlocking {
        val srcDb = TransactionalInMemoryBackupDb()
        srcDb.seedPayload(createRich14TableFixture(sourceFilesDir, prefix = "emptycase"))
        val prepared = buildManager(srcDb, sourceFilesDir).prepareFullExport() as VexFinPreparedExport.Ready

        // Target DB has only the 15 structural default categories + a DEMO audit log (must count as EMPTY)
        val targetDb = TransactionalInMemoryBackupDb().apply {
            categories.addAll(VexFinDatabase.defaultStructuralCategories())
            auditLogs.add(
                AuditLogEntity(
                    id = "demo_clear_log",
                    entityType = "DEMO",
                    entityId = "DATASET",
                    action = "CLEAR",
                    summary = "Demo limpo",
                    timestampMillis = fixedClockMillis
                )
            )
        }
        val targetManager = buildManager(targetDb, targetFilesDir)

        val occupancy = targetManager.inspectDatabaseOccupancy()
        assertTrue("Banco só com 15 categorias padrão + log DEMO deve ser Empty: $occupancy", occupancy is DatabaseOccupancyResult.Empty)
        assertEquals(15, (occupancy as DatabaseOccupancyResult.Empty).structuralDefaultCategoriesCount)

        val outcome = targetManager.restoreFromBytes(prepared.archiveBytes, confirmedOverwrite = false)
        assertTrue("Banco vazio deve restaurar sem confirmação: $outcome", outcome is VexFinBackupRestoreOutcome.Restored)
        val restored = outcome as VexFinBackupRestoreOutcome.Restored
        assertEquals(null, restored.safetyBackupPath)
        assertEquals(3, targetDb.accounts.size)

        // All 15 structural default categories exist without duplication + 2 custom categories from backup = 17
        assertEquals(17, targetDb.categories.size)
        assertEquals(17, targetDb.categories.map { it.id }.toSet().size)
    }

    // =========================================================================
    // TEST 5: Banco ocupado exige confirmação (e cria backup de segurança validado ao confirmar)
    // =========================================================================
    @Test
    fun `05 occupied database requires explicit confirmation and creates validated safety backup before overwrite`() = runBlocking {
        val srcDb = TransactionalInMemoryBackupDb()
        srcDb.seedPayload(createRich14TableFixture(sourceFilesDir, prefix = "incoming"))
        val prepared = buildManager(srcDb, sourceFilesDir).prepareFullExport() as VexFinPreparedExport.Ready

        // Case 5a: Target occupied ONLY by demo data (isDemoData = 1) MUST also require confirmation!
        val targetDb = TransactionalInMemoryBackupDb().apply {
            categories.addAll(VexFinDatabase.defaultStructuralCategories())
            accounts.add(
                AccountEntity(
                    id = "existing_demo_acc",
                    name = "Conta Demo Atual",
                    institution = "Demo",
                    type = AccountType.CHECKING,
                    isDemoData = true,
                    updatedAtMillis = fixedClockMillis
                )
            )
        }
        val targetManager = buildManager(targetDb, targetFilesDir)

        val unconfirmed = targetManager.restoreFromBytes(prepared.archiveBytes, confirmedOverwrite = false)
        assertTrue(unconfirmed is VexFinBackupRestoreOutcome.RequiresConfirmation)
        assertEquals(0, targetDb.deleteCallCount)
        assertEquals(listOf("existing_demo_acc"), targetDb.accounts.map { it.id })

        // Case 5b: Now confirm overwrite -> safety backup must be created & verified before replacement
        val confirmed = targetManager.restoreFromBytes(prepared.archiveBytes, confirmedOverwrite = true)
        assertTrue("Restauração confirmada deveria concluir: $confirmed", confirmed is VexFinBackupRestoreOutcome.Restored)
        val restored = confirmed as VexFinBackupRestoreOutcome.Restored
        assertNotNull(restored.safetyBackupPath)
        assertNotNull(restored.safetyBackupSha256)

        val safetyFile = File(restored.safetyBackupPath!!)
        assertTrue(safetyFile.exists())
        assertTrue(safetyFile.parentFile!!.name == VexFinBackupManager.SAFETY_BACKUPS_DIR_NAME)

        val validatedSafety = VexFinBackupCodec.decodeAndValidate(safetyFile.readBytes())
        assertTrue(validatedSafety is VexFinBackupValidationResult.Valid)
        val safetyParsed = (validatedSafety as VexFinBackupValidationResult.Valid).backup
        assertEquals(restored.safetyBackupSha256, safetyParsed.archiveSha256)
        assertEquals(listOf("existing_demo_acc"), safetyParsed.payload.accounts.map { it.id })
    }

    // =========================================================================
    // TEST 6: Falha na consulta de ocupação aborta (fail-closed)
    // =========================================================================
    @Test
    fun `06 occupancy query failure aborts restore fail-closed without deleting any data`() = runBlocking {
        val srcDb = TransactionalInMemoryBackupDb()
        srcDb.seedPayload(createRich14TableFixture(sourceFilesDir, prefix = "failocc"))
        val prepared = buildManager(srcDb, sourceFilesDir).prepareFullExport() as VexFinPreparedExport.Ready

        val targetDb = TransactionalInMemoryBackupDb().apply {
            accounts.add(
                AccountEntity(
                    id = "keep_me_safe",
                    name = "Conta Intocada",
                    institution = "Banco",
                    type = AccountType.CHECKING,
                    updatedAtMillis = fixedClockMillis
                )
            )
            failOccupancyQuery = true
        }
        val targetManager = buildManager(targetDb, targetFilesDir)

        val occ = targetManager.inspectDatabaseOccupancy()
        assertTrue(occ is DatabaseOccupancyResult.QueryFailure)

        val outcome = targetManager.restoreFromBytes(prepared.archiveBytes, confirmedOverwrite = true)
        assertTrue(outcome is VexFinBackupRestoreOutcome.Error)
        assertEquals(0, targetDb.deleteCallCount)
        assertEquals(listOf("keep_me_safe"), targetDb.accounts.map { it.id })
    }

    // =========================================================================
    // TEST 7: Falha na geração do backup de segurança aborta antes de qualquer DELETE
    // =========================================================================
    @Test
    fun `07 safety backup failure aborts restore before any DELETE executes`() = runBlocking {
        val srcDb = TransactionalInMemoryBackupDb()
        srcDb.seedPayload(createRich14TableFixture(sourceFilesDir, prefix = "nosafety"))
        val prepared = buildManager(srcDb, sourceFilesDir).prepareFullExport() as VexFinPreparedExport.Ready

        val targetDb = TransactionalInMemoryBackupDb()
        targetDb.seedPayload(createRich14TableFixture(targetFilesDir, prefix = "orig"))

        val targetManager = buildManager(
            db = targetDb,
            filesDir = targetFilesDir,
            safetyBackupOverride = {
                SafetyBackupResult.Failed("Disco cheio simulado durante gravação do backup de segurança.")
            }
        )

        val outcome = targetManager.restoreFromBytes(prepared.archiveBytes, confirmedOverwrite = true)
        assertTrue(outcome is VexFinBackupRestoreOutcome.Error)
        assertEquals("Nenhum DELETE pode ser executado se o backup de segurança falhar", 0, targetDb.deleteCallCount)
        assertTrue(targetDb.accounts.any { it.id == "orig_acc_active" })
        assertFalse(targetDb.accounts.any { it.id == "nosafety_acc_active" })
    }

    // =========================================================================
    // TEST 8: Restauração preserva IDs e relacionamentos integralmente
    // =========================================================================
    @Test
    fun `08 restore preserves all primary keys installments reimbursements and ADX relationships`() = runBlocking {
        val srcDb = TransactionalInMemoryBackupDb()
        val srcFixture = createRich14TableFixture(sourceFilesDir, prefix = "rel")
        srcDb.seedPayload(srcFixture)
        val prepared = buildManager(srcDb, sourceFilesDir).prepareFullExport() as VexFinPreparedExport.Ready

        val targetDb = TransactionalInMemoryBackupDb()
        val targetManager = buildManager(targetDb, targetFilesDir)

        val outcome = targetManager.restoreFromBytes(prepared.archiveBytes, confirmedOverwrite = false)
        assertTrue(outcome is VexFinBackupRestoreOutcome.Restored)

        assertEquals(srcFixture.accounts.map { it.id }.sorted(), targetDb.accounts.map { it.id }.sorted())
        assertEquals(srcFixture.transactions.map { it.id }.sorted(), targetDb.transactions.map { it.id }.sorted())
        assertEquals("rel_grp_equip", targetDb.transactions.first { it.id == "rel_tx_installment_1" }.installmentGroupId)
        assertEquals(1, targetDb.transactions.first { it.id == "rel_tx_installment_1" }.installmentIndex)
        assertEquals(2, targetDb.transactions.first { it.id == "rel_tx_installment_1" }.installmentTotal)
        assertEquals("rel_vev_01", targetDb.reimbursements.single().vehicleEventId)
        assertEquals("rel_tx_installment_1", targetDb.reimbursements.single().linkedCashFlowTransactionId)
        assertEquals("rel_ext_rec_01", targetDb.adxImportLogs.single().recordExternalId)
        assertEquals("rel_pkg_01", targetDb.adxPackageHistory.single().packageId)
        assertEquals("11111111-2222-4333-8444-555555555555", targetDb.adxEntityMappings.single().syncUuid)
        assertEquals("rel_conf_01", targetDb.adxConflicts.single().id)
        assertEquals("rel_rcpt_01", targetDb.adxReceiptHistory.single().receiptId)
        assertEquals("rel_att_01", targetDb.adxAttachments.single().attachmentId)
        assertEquals("2026-04", targetDb.financialPeriods.single().periodKey)
        assertEquals(PeriodStatus.CLOSED, targetDb.financialPeriods.single().status)
    }

    // =========================================================================
    // TEST 9: Falha durante inserção provoca rollback integral
    // =========================================================================
    @Test
    fun `09 failure during batch insert rolls back entire SQLite transaction leaving original data intact`() = runBlocking {
        val srcDb = TransactionalInMemoryBackupDb()
        srcDb.seedPayload(createRich14TableFixture(sourceFilesDir, prefix = "new"))
        val prepared = buildManager(srcDb, sourceFilesDir).prepareFullExport() as VexFinPreparedExport.Ready

        val targetDb = TransactionalInMemoryBackupDb()
        val origAttachmentBytes = "ORIGINAL-PDF-BYTES".toByteArray(StandardCharsets.UTF_8)
        targetDb.seedPayload(createRich14TableFixture(targetFilesDir, prefix = "keep", attachmentContent = origAttachmentBytes))
        targetDb.failOnInsertTransactions = true

        val targetManager = buildManager(targetDb, targetFilesDir)
        val outcome = targetManager.restoreFromBytes(prepared.archiveBytes, confirmedOverwrite = true)

        assertTrue(outcome is VexFinBackupRestoreOutcome.Error)
        // Entire DB rolled back to pre-transaction state!
        assertTrue(targetDb.accounts.any { it.id == "keep_acc_active" })
        assertFalse(targetDb.accounts.any { it.id == "new_acc_active" })
        assertEquals(3, targetDb.transactions.size)
        assertEquals("keep_tx_cancelled", targetDb.transactions.first { it.status == TransactionStatus.CANCELLED }.id)

        // Live attachment file was never overwritten
        val origAttFile = File(targetDb.adxAttachments.single().localPrivatePath)
        assertTrue(origAttFile.exists())
        assertArrayEquals(origAttachmentBytes, origAttFile.readBytes())

        // Safety backup remains preserved on disk
        assertEquals(1, targetManager.listSafetyBackups().size)
    }

    // =========================================================================
    // TEST 10: Anexos são restaurados com hashes válidos e caminho reconstruído
    // =========================================================================
    @Test
    fun `10 physical attachments are restored on target device with valid SHA-256 and rebuilt localPrivatePath`() = runBlocking {
        val expectedBytes = "COMPROVANTE-REAL-DE-ABASTECIMENTO-2026".toByteArray(StandardCharsets.UTF_8)
        val expectedSha = AdxCryptoSecurity.sha256Hex(expectedBytes)

        val srcDb = TransactionalInMemoryBackupDb()
        srcDb.seedPayload(createRich14TableFixture(sourceFilesDir, prefix = "att", attachmentContent = expectedBytes))
        val prepared = buildManager(srcDb, sourceFilesDir).prepareFullExport() as VexFinPreparedExport.Ready

        val targetDb = TransactionalInMemoryBackupDb()
        val targetManager = buildManager(targetDb, targetFilesDir)

        val outcome = targetManager.restoreFromBytes(prepared.archiveBytes, confirmedOverwrite = false)
        assertTrue(outcome is VexFinBackupRestoreOutcome.Restored)

        val restoredAtt = targetDb.adxAttachments.single()
        val restoredFile = File(restoredAtt.localPrivatePath)

        assertTrue("Anexo restaurado deve estar dentro do filesDir do dispositivo destino", restoredFile.canonicalPath.startsWith(targetFilesDir.canonicalPath + File.separator))
        assertFalse("Não deve apontar para o filesDir do dispositivo de origem", restoredFile.canonicalPath.startsWith(sourceFilesDir.canonicalPath + File.separator))
        assertTrue(restoredFile.exists())
        assertEquals(expectedBytes.size.toLong(), restoredFile.length())
        assertEquals(expectedSha, AdxCryptoSecurity.sha256Hex(restoredFile.readBytes()))
    }

    // =========================================================================
    // TEST 11: Falha na promoção dos anexos aciona recuperação coordenada + journal de crash
    // =========================================================================
    @Test
    fun `11 attachment promotion failure triggers coordinated recovery preserving previous attachments and coherent DB`() = runBlocking {
        val incomingBytes = "INCOMING-ATTACHMENT-DATA".toByteArray(StandardCharsets.UTF_8)
        val srcDb = TransactionalInMemoryBackupDb()
        srcDb.seedPayload(createRich14TableFixture(sourceFilesDir, prefix = "inc", attachmentContent = incomingBytes))
        val prepared = buildManager(srcDb, sourceFilesDir).prepareFullExport() as VexFinPreparedExport.Ready

        val originalBytes = "PREVIOUS-DEVICE-ATTACHMENT-DATA".toByteArray(StandardCharsets.UTF_8)
        val targetDb = TransactionalInMemoryBackupDb()
        targetDb.seedPayload(createRich14TableFixture(targetFilesDir, prefix = "prev", attachmentContent = originalBytes))

        // Simulate filesystem failure AFTER moving live attachments to backupPrevDir
        val failingPromoter = object : VexFinAttachmentPromoter {
            override fun promote(
                stagingDir: File,
                liveAttachmentsDir: File,
                backupPrevDir: File,
                expectedAttachments: List<AdxAttachmentEntity>
            ) {
                if (liveAttachmentsDir.exists()) {
                    DefaultVexFinAttachmentPromoter.moveDirectorySafely(liveAttachmentsDir, backupPrevDir)
                }
                throw IOException("Falha simulada de I/O ao mover staging para diretório final de anexos.")
            }
        }

        val targetManager = buildManager(targetDb, targetFilesDir, promoter = failingPromoter)
        val outcome = targetManager.restoreFromBytes(prepared.archiveBytes, confirmedOverwrite = true)

        assertTrue("Falha na promoção deve retornar Error: $outcome", outcome is VexFinBackupRestoreOutcome.Error)

        // 1. Database was coherently reverted to the pre-restore safety backup state!
        assertTrue(targetDb.accounts.any { it.id == "prev_acc_active" })
        assertFalse(targetDb.accounts.any { it.id == "inc_acc_active" })

        // 2. Previous physical attachment was preserved & restored, and DB record points to an existing valid file!
        val recoveredAtt = targetDb.adxAttachments.single()
        assertEquals("prev_att_01", recoveredAtt.attachmentId)
        val recoveredFile = File(recoveredAtt.localPrivatePath)
        assertTrue("Nenhum registro pode apontar para arquivo inexistente", recoveredFile.exists())
        assertArrayEquals(originalBytes, recoveredFile.readBytes())
        assertEquals(AdxCryptoSecurity.sha256Hex(originalBytes), recoveredAtt.sha256)

        // 3. Also verify unexpected crash recovery between Room commit and promotion via recovery journal
        val crashDir = File(tempRoot, "crash_recovery_device").apply { mkdirs() }
        val crashDb = TransactionalInMemoryBackupDb()
        val stagedAttachmentBytes = "STAGED-PENDING-PROMOTION".toByteArray(StandardCharsets.UTF_8)
        val stagedSha = AdxCryptoSecurity.sha256Hex(stagedAttachmentBytes)
        val syncUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        val attId = "crash_att_01"
        val safeName = "${attId}_nota.pdf"
        val stagingTokenDir = File(crashDir, "vexfin_restore_staging/tok_crash")
        val stagedFile = File(File(stagingTokenDir, syncUuid), safeName).apply {
            parentFile?.mkdirs()
            writeBytes(stagedAttachmentBytes)
        }
        assertTrue(stagedFile.exists())

        val finalExpectedPath = File(File(File(crashDir, "adx_attachments"), syncUuid), safeName).canonicalFile
        crashDb.adxAttachments.add(
            AdxAttachmentEntity(
                attachmentId = attId,
                relatedSyncUuid = syncUuid,
                originalName = "nota.pdf",
                mimeType = "application/pdf",
                sizeBytes = stagedAttachmentBytes.size.toLong(),
                sha256 = stagedSha,
                localPrivatePath = finalExpectedPath.absolutePath,
                packageId = "pkg_crash",
                importedAtMillis = fixedClockMillis
            )
        )
        val journalFile = File(crashDir, "vexfin_restore_journal.properties")
        val props = Properties().apply {
            setProperty("state", "COMMITTED_PENDING_PROMOTION")
            setProperty("txToken", "tok_crash")
            setProperty("stagingPath", stagingTokenDir.absolutePath)
            setProperty("prevAttachmentsPath", File(crashDir, "vexfin_restore_prev_attachments/tok_crash").absolutePath)
            setProperty("safetyBackupPath", "")
        }
        FileOutputStream(journalFile).use { props.store(it, "simulated crash") }

        val crashManager = buildManager(crashDb, crashDir)
        val recoveryRes = crashManager.recoverPendingAttachmentPromotionIfNeeded()
        assertTrue("Deveria concluir promoção pendente após crash: $recoveryRes", recoveryRes is PendingRestoreRecoveryResult.PromotedPendingAttachments)
        assertTrue(finalExpectedPath.exists())
        assertArrayEquals(stagedAttachmentBytes, finalExpectedPath.readBytes())
        assertFalse(journalFile.exists())
    }

    // =========================================================================
    // TEST 12: Operações concorrentes são bloqueadas corretamente pelo Mutex
    // =========================================================================
    @Test
    fun `12 concurrent backup and restore operations are blocked by Mutex`() = runBlocking {
        val db = TransactionalInMemoryBackupDb()
        db.seedPayload(createRich14TableFixture(sourceFilesDir, prefix = "conc"))

        val barrierStarted = CompletableDeferred<Unit>()
        val barrierRelease = CompletableDeferred<Unit>()
        db.readBarrierStart = barrierStarted
        db.readBarrierRelease = barrierRelease

        val manager = buildManager(db, sourceFilesDir)

        // Start an export that pauses inside the Mutex while reading Room
        val runningExport = async(Dispatchers.IO) {
            manager.prepareFullExport()
        }

        // Wait until first operation definitely holds the Mutex
        barrierStarted.await()
        assertTrue("Mutex deveria estar ocupado durante exportação em andamento", manager.isOperationInProgress())

        // Attempt concurrent export -> must be blocked immediately
        val blockedExport = manager.prepareFullExport()
        assertTrue("Exportação concorrente deveria ser bloqueada: $blockedExport", blockedExport is VexFinPreparedExport.Error)
        assertTrue((blockedExport as VexFinPreparedExport.Error).message.contains("andamento"))

        // Attempt concurrent restore -> must be blocked immediately
        val blockedRestore = manager.restoreFromBytes(ByteArray(16), confirmedOverwrite = true)
        assertTrue("Restauração concorrente deveria ser bloqueada: $blockedRestore", blockedRestore is VexFinBackupRestoreOutcome.Error)
        assertTrue((blockedRestore as VexFinBackupRestoreOutcome.Error).message.contains("andamento"))

        // Release first operation and verify clean completion + unlock
        barrierRelease.complete(Unit)
        val firstResult = runningExport.await()
        assertTrue("Primeira operação deveria concluir normalmente: $firstResult", firstResult is VexFinPreparedExport.Ready)
        assertFalse("Mutex deveria ser liberado após conclusão", manager.isOperationInProgress())
    }
}
