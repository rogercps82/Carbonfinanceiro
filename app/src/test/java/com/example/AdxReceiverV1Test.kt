package com.example

import com.example.data.local.AccountDao
import com.example.data.local.AccountEntity
import com.example.data.local.AdxAttachmentEntity
import com.example.data.local.AdxConflictEntity
import com.example.data.local.AdxEntityMappingEntity
import com.example.data.local.AdxImportDao
import com.example.data.local.AdxImportLogEntity
import com.example.data.local.AdxPackageHistoryEntity
import com.example.data.local.AdxReceiptHistoryEntity
import com.example.data.local.AdxReceiverDao
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.DatabaseBackupGuard
import com.example.data.local.FinancialPeriodEntity
import com.example.data.local.PeriodDao
import com.example.data.local.ReimbursementDao
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionDao
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleDao
import com.example.data.local.VehicleEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.model.AccountType
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.PeriodStatus
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.FinancialRulesEngine
import com.example.integration.adx.AdxAuthenticityStatus
import com.example.integration.adx.AdxCanonicalJson
import com.example.integration.adx.AdxCryptoSecurity
import com.example.integration.adx.AdxJsonValue
import com.example.integration.adx.AdxManifestV1
import com.example.integration.adx.AdxPackageReader
import com.example.integration.adx.AdxProtocolConstants
import com.example.integration.adx.AdxReceiptItemOutcomeV1
import com.example.integration.adx.AdxReceiptShareManager
import com.example.integration.adx.AdxReceiptStatusV1
import com.example.integration.adx.AdxReceiverEngine
import com.example.integration.adx.AdxSyncType
import com.example.integration.adx.InMemoryAdxKeyTrustStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.util.Base64
import java.util.Calendar
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Comprehensive verification suite for VexFin ADX 1.0 Receiver (AUTOVEX 2.0 -> VexFin).
 * Covers all 26 mandatory protocol, security, anti-duplication, financial mapping,
 * period protection, PARTIAL_ACK, cursor continuity, signed receipt, and pre-migration backup checks.
 */
class AdxReceiverV1Test {

    // ---- Deterministic RFC 4122 lowercase UUIDs for tests ----
    private val uuidVeh1 = "11111111-1111-4111-8111-111111111101"
    private val uuidKmRate1 = "11111111-1111-4111-8111-111111111102"
    private val uuidMaintPlan1 = "11111111-1111-4111-8111-111111111103"
    private val uuidTollBatch1 = "11111111-1111-4111-8111-111111111104"
    private val uuidFuel1 = "11111111-1111-4111-8111-111111111105"
    private val uuidMaint1 = "11111111-1111-4111-8111-111111111106"
    private val uuidToll1 = "11111111-1111-4111-8111-111111111107"
    private val uuidToll2 = "11111111-1111-4111-8111-111111111108"
    private val uuidTripWork = "11111111-1111-4111-8111-111111111109"
    private val uuidTripPersonal = "11111111-1111-4111-8111-111111111110"
    private val uuidRev1 = "11111111-1111-4111-8111-111111111111"
    private val uuidRevPay1 = "11111111-1111-4111-8111-111111111112"
    private val uuidRevPay2 = "11111111-1111-4111-8111-111111111113"
    private val uuidFinIndep = "11111111-1111-4111-8111-111111111114"
    private val uuidFinMirrorFuel = "11111111-1111-4111-8111-111111111115"
    private val uuidFinMirrorMaint = "11111111-1111-4111-8111-111111111116"
    private val uuidFinMirrorToll = "11111111-1111-4111-8111-111111111117"
    private val uuidFinAggregateToll = "11111111-1111-4111-8111-111111111118"
    private val uuidReimb1 = "11111111-1111-4111-8111-111111111119"
    private val uuidLink1 = "22222222-2222-4222-8222-222222222201"
    private val uuidLink2 = "22222222-2222-4222-8222-222222222202"
    private val uuidLink3 = "22222222-2222-4222-8222-222222222203"
    private val uuidAttach1 = "33333333-3333-4333-8333-333333333301"
    private val uuidDangling = "99999999-9999-4999-8999-999999999999"

    private fun dateMillis(year: Int, monthZeroBased: Int, day: Int): Long {
        return Calendar.getInstance().apply {
            set(year, monthZeroBased, day, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    // ---- In-memory Fake DAOs for deterministic, fast pure-JVM verification ----

    private class FakeAccountDao : AccountDao {
        val items = linkedMapOf<String, AccountEntity>()
        override fun observeActiveAccounts(): Flow<List<AccountEntity>> = MutableStateFlow(items.values.toList())
        override suspend fun getActiveAccountsOnce(): List<AccountEntity> = items.values.filter { it.isActive }
        override suspend fun getAllOnce(): List<AccountEntity> = items.values.toList()
        override suspend fun upsert(account: AccountEntity) { items[account.id] = account }
        override suspend fun deleteDemoAccounts() { items.values.removeIf { it.isDemoData } }
    }

    private class FakeTransactionDao : TransactionDao {
        val items = linkedMapOf<String, TransactionEntity>()
        var failOnExternalRecordId: String? = null
        override fun observeAll(): Flow<List<TransactionEntity>> = MutableStateFlow(items.values.toList())
        override suspend fun getAllOnce(): List<TransactionEntity> = items.values.toList()
        override suspend fun getById(id: String): TransactionEntity? = items[id]
        override suspend fun getByExternalRecordId(externalId: String): TransactionEntity? =
            items.values.firstOrNull { it.externalRecordId == externalId }
        override suspend fun getByReimbursementId(reimbursementId: String): List<TransactionEntity> =
            items.values.filter { it.reimbursementId == reimbursementId }.sortedBy { it.competencyDateMillis }
        override suspend fun countByCategoryId(categoryId: String): Int =
            items.values.count { it.categoryId == categoryId }
        override suspend fun upsert(transaction: TransactionEntity) {
            if (failOnExternalRecordId != null && transaction.externalRecordId == failOnExternalRecordId) {
                throw IllegalStateException("Simulated storage fault for ${transaction.externalRecordId}")
            }
            items[transaction.id] = transaction
        }
        override suspend fun upsertAll(transactions: List<TransactionEntity>) { transactions.forEach { upsert(it) } }
        override suspend fun update(transaction: TransactionEntity) { upsert(transaction) }
        override suspend fun deleteById(id: String) { items.remove(id) }
        override suspend fun deleteDemoTransactions() { items.values.removeIf { it.isDemoData } }
    }

    private class FakeVehicleDao : VehicleDao {
        val vehicles = linkedMapOf<String, VehicleEntity>()
        val events = linkedMapOf<String, VehicleEventEntity>()
        override fun observeVehicles(): Flow<List<VehicleEntity>> = MutableStateFlow(vehicles.values.toList())
        override suspend fun getVehiclesOnce(): List<VehicleEntity> = vehicles.values.toList()
        override suspend fun upsertVehicle(vehicle: VehicleEntity) { vehicles[vehicle.id] = vehicle }
        override fun observeVehicleEvents(): Flow<List<VehicleEventEntity>> = MutableStateFlow(events.values.toList())
        override suspend fun getVehicleEventsOnce(): List<VehicleEventEntity> = events.values.toList()
        override suspend fun getEventById(id: String): VehicleEventEntity? = events[id]
        override suspend fun findByLinkedTransactionId(transactionId: String): VehicleEventEntity? =
            events.values.firstOrNull { it.linkedTransactionId == transactionId }
        override suspend fun upsertEvent(event: VehicleEventEntity) { events[event.id] = event }
        override suspend fun deleteDemoVehicleEvents() { events.values.removeIf { it.isDemoData } }
        override suspend fun deleteDemoVehicles() { vehicles.values.removeIf { it.isDemoData } }
    }

    private class FakeReimbursementDao : ReimbursementDao {
        val items = linkedMapOf<String, ReimbursementEntity>()
        override fun observeAll(): Flow<List<ReimbursementEntity>> = MutableStateFlow(items.values.toList())
        override suspend fun getAllOnce(): List<ReimbursementEntity> = items.values.toList()
        override suspend fun getById(id: String): ReimbursementEntity? = items[id]
        override suspend fun findByLinkedTransactionId(transactionId: String): ReimbursementEntity? =
            items.values.firstOrNull { it.linkedCashFlowTransactionId == transactionId }
        override suspend fun upsert(reimbursement: ReimbursementEntity) { items[reimbursement.id] = reimbursement }
        override suspend fun deleteDemoReimbursements() { items.values.removeIf { it.isDemoData } }
    }

    private class FakePeriodDao : PeriodDao {
        val items = linkedMapOf<String, FinancialPeriodEntity>()
        override fun observePeriods(): Flow<List<FinancialPeriodEntity>> = MutableStateFlow(items.values.toList())
        override suspend fun getPeriodsOnce(): List<FinancialPeriodEntity> = items.values.toList()
        override suspend fun upsert(period: FinancialPeriodEntity) { items[period.periodKey] = period }
    }

    private class FakeAuditLogDao : AuditLogDao {
        val logs = mutableListOf<AuditLogEntity>()
        override fun observeRecentLogs(): Flow<List<AuditLogEntity>> = MutableStateFlow(logs)
        override fun observeLogsForEntity(entityType: String, entityId: String): Flow<List<AuditLogEntity>> =
            MutableStateFlow(logs.filter { it.entityType == entityType && it.entityId == entityId }.sortedBy { it.timestampMillis })
        override suspend fun getLogsForEntityOnce(entityType: String, entityId: String): List<AuditLogEntity> =
            logs.filter { it.entityType == entityType && it.entityId == entityId }.sortedBy { it.timestampMillis }
        override suspend fun insert(log: AuditLogEntity) { logs.add(log) }
    }

    private class FakeAdxImportDao : AdxImportDao {
        val items = mutableListOf<AdxImportLogEntity>()
        override fun observeImportLogs(): Flow<List<AdxImportLogEntity>> = MutableStateFlow(items)
        override suspend fun findByExternalId(externalId: String): AdxImportLogEntity? =
            items.firstOrNull { it.recordExternalId == externalId }
        override suspend fun insert(log: AdxImportLogEntity): Long {
            if (items.any { it.recordExternalId == log.recordExternalId }) return -1L
            items.add(log)
            return items.size.toLong()
        }
    }

    private class FakeAdxReceiverDao : AdxReceiverDao {
        val packages = linkedMapOf<String, AdxPackageHistoryEntity>()
        val mappings = linkedMapOf<String, AdxEntityMappingEntity>()
        val conflicts = linkedMapOf<String, AdxConflictEntity>()
        val receipts = linkedMapOf<String, AdxReceiptHistoryEntity>()
        val attachments = linkedMapOf<String, AdxAttachmentEntity>()

        override fun observePackageHistory(): Flow<List<AdxPackageHistoryEntity>> = MutableStateFlow(packages.values.toList())
        override suspend fun findPackageById(packageId: String): AdxPackageHistoryEntity? = packages[packageId]
        override suspend fun upsertPackageHistory(entry: AdxPackageHistoryEntity) { packages[entry.packageId] = entry }

        override suspend fun getAllMappingsOnce(): List<AdxEntityMappingEntity> = mappings.values.toList()
        override suspend fun findMappingBySyncUuid(syncUuid: String): AdxEntityMappingEntity? = mappings[syncUuid]
        override suspend fun findMappingByChangeId(changeId: String): AdxEntityMappingEntity? =
            mappings.values.firstOrNull { it.lastChangeId == changeId }
        override suspend fun upsertMapping(mapping: AdxEntityMappingEntity) { mappings[mapping.syncUuid] = mapping }

        override fun observeConflicts(): Flow<List<AdxConflictEntity>> = MutableStateFlow(conflicts.values.toList())
        override suspend fun getConflictsForPackage(packageId: String): List<AdxConflictEntity> =
            conflicts.values.filter { it.packageId == packageId }
        override suspend fun getUnresolvedConflictsForSyncUuid(syncUuid: String): List<AdxConflictEntity> =
            conflicts.values.filter { it.syncUuid == syncUuid && it.resolutionStatus != "RESOLVED" }
        override suspend fun getAllUnresolvedConflictsOnce(): List<AdxConflictEntity> =
            conflicts.values.filter { it.resolutionStatus != "RESOLVED" }.sortedByDescending { it.createdAtMillis }
        override suspend fun upsertConflict(conflict: AdxConflictEntity) { conflicts[conflict.id] = conflict }

        override fun observeReceipts(): Flow<List<AdxReceiptHistoryEntity>> = MutableStateFlow(receipts.values.toList())
        override suspend fun findLatestReceiptForPackage(packageId: String): AdxReceiptHistoryEntity? =
            receipts.values.filter { it.packageId == packageId }.maxByOrNull { it.createdAtMillis }
        override suspend fun upsertReceipt(receipt: AdxReceiptHistoryEntity) { receipts[receipt.receiptId] = receipt }

        override fun observeAttachments(): Flow<List<AdxAttachmentEntity>> = MutableStateFlow(attachments.values.toList())
        override suspend fun getAttachmentsForEntity(syncUuid: String): List<AdxAttachmentEntity> =
            attachments.values.filter { it.relatedSyncUuid == syncUuid }
        override suspend fun upsertAttachment(attachment: AdxAttachmentEntity) { attachments[attachment.attachmentId] = attachment }
    }

    private class TestHarness {
        val senderKeyPair: KeyPair = AdxCryptoSecurity.generateEphemeralP256KeyPair()
        val trustStore = InMemoryAdxKeyTrustStore().apply {
            trustSender(AdxProtocolConstants.EXPECTED_SOURCE_APP, senderKeyPair.public)
        }
        val accountDao = FakeAccountDao()
        val txDao = FakeTransactionDao()
        val vehicleDao = FakeVehicleDao()
        val reimbDao = FakeReimbursementDao()
        val periodDao = FakePeriodDao()
        val auditDao = FakeAuditLogDao()
        val legacyImportDao = FakeAdxImportDao()
        val receiverDao = FakeAdxReceiverDao()

        val engine = AdxReceiverEngine(
            accountDao = accountDao,
            transactionDao = txDao,
            vehicleDao = vehicleDao,
            reimbursementDao = reimbDao,
            periodDao = periodDao,
            auditLogDao = auditDao,
            adxImportDao = legacyImportDao,
            adxReceiverDao = receiverDao,
            trustStore = trustStore
        )
    }

    // ---- Builder that generates authentic, signed ADX 1.0 (.adx ZIP UTF-8) packages ----

    private fun buildAdxPackageBytes(
        packageId: String = "ADX-PKG-001",
        protocolVersion: String = AdxProtocolConstants.SUPPORTED_PROTOCOL_VERSION,
        sourceApp: String = AdxProtocolConstants.EXPECTED_SOURCE_APP,
        destinationApp: String = AdxProtocolConstants.DESTINATION_APP,
        profile: String = AdxProtocolConstants.PROFILE_FINANCIAL_CORE,
        syncType: AdxSyncType = AdxSyncType.FULL,
        sourceCursorStart: String? = "0",
        sourceCursorEnd: String? = "10",
        activeUuids: List<String> = emptyList(),
        entitiesByType: Map<String, List<AdxJsonValue.Obj>>,
        links: List<AdxJsonValue.Obj> = emptyList(),
        tombstones: List<AdxJsonValue.Obj> = emptyList(),
        attachments: List<Pair<AdxJsonValue.Obj, Pair<String, ByteArray>>> = emptyList(),
        signerKeyPair: KeyPair?,
        tamperSignature: Boolean = false,
        tamperFilePathAfterIntegrity: String? = null,
        extraRawEntries: Map<String, ByteArray> = emptyMap()
    ): ByteArray {
        val files = linkedMapOf<String, ByteArray>()

        val entityCountsMap = linkedMapOf<String, AdxJsonValue>()
        entitiesByType.forEach { (entityType, records) ->
            entityCountsMap[entityType] = AdxJsonValue.Num(records.size.toString())
            val json = AdxCanonicalJson.canonicalize(AdxJsonValue.Obj(linkedMapOf("records" to AdxJsonValue.Arr(records))))
            files["entities/$entityType.json"] = json.toByteArray(StandardCharsets.UTF_8)
        }

        val manifestFields = linkedMapOf<String, AdxJsonValue>(
            "protocol_version" to AdxJsonValue.Str(protocolVersion),
            "package_id" to AdxJsonValue.Str(packageId),
            "source_app" to AdxJsonValue.Str(sourceApp),
            "destination_app" to AdxJsonValue.Str(destinationApp),
            "profile" to AdxJsonValue.Str(profile),
            "sync_type" to AdxJsonValue.Str(syncType.name),
            "exported_at_millis" to AdxJsonValue.Num("1770000000000"),
            "active_uuids" to AdxJsonValue.Arr(activeUuids.map { AdxJsonValue.Str(it) }),
            "entity_counts" to AdxJsonValue.Obj(entityCountsMap)
        )
        sourceCursorStart?.let { manifestFields["source_cursor_start"] = AdxJsonValue.Str(it) }
        sourceCursorEnd?.let { manifestFields["source_cursor_end"] = AdxJsonValue.Str(it) }
        files["manifest.json"] = AdxCanonicalJson.canonicalize(AdxJsonValue.Obj(manifestFields)).toByteArray(StandardCharsets.UTF_8)

        files["relationships/links.json"] = AdxCanonicalJson.canonicalize(
            AdxJsonValue.Obj(linkedMapOf("links" to AdxJsonValue.Arr(links)))
        ).toByteArray(StandardCharsets.UTF_8)

        files["deletions/tombstones.json"] = AdxCanonicalJson.canonicalize(
            AdxJsonValue.Obj(linkedMapOf("tombstones" to AdxJsonValue.Arr(tombstones)))
        ).toByteArray(StandardCharsets.UTF_8)

        val attachmentMetas = mutableListOf<AdxJsonValue>()
        attachments.forEach { (metaObj, pathAndBytes) ->
            attachmentMetas.add(metaObj)
            files[pathAndBytes.first] = pathAndBytes.second
        }
        files["attachments/index.json"] = AdxCanonicalJson.canonicalize(
            AdxJsonValue.Obj(linkedMapOf("attachments" to AdxJsonValue.Arr(attachmentMetas)))
        ).toByteArray(StandardCharsets.UTF_8)

        extraRawEntries.forEach { (path, bytes) -> files[path] = bytes }

        // Compute SHA-256 of every file + ADX_ROOT_V1 framed digest
        val fileHashes = linkedMapOf<String, String>()
        files.forEach { (path, bytes) ->
            fileHashes[path] = AdxCryptoSecurity.sha256Hex(bytes)
        }
        val rootDigest = AdxCryptoSecurity.computeFramedRootDigest(fileHashes)

        val manifestForSig = AdxManifestV1(
            protocolVersion = protocolVersion,
            packageId = packageId,
            sourceApp = sourceApp,
            destinationApp = destinationApp,
            profile = profile,
            syncType = syncType,
            exportedAtMillis = 1770000000000L
        )
        val sigPayload = AdxPackageReader.buildSignaturePayload(manifestForSig, rootDigest)
        val signatureBase64 = if (signerKeyPair == null) {
            ""
        } else {
            val rawSig = AdxCryptoSecurity.signBytes(signerKeyPair.private, sigPayload)
            if (tamperSignature) {
                rawSig[rawSig.size - 1] = (rawSig[rawSig.size - 1].toInt() xor 0xFF).toByte()
            }
            Base64.getEncoder().encodeToString(rawSig)
        }

        val integrityObj = AdxJsonValue.Obj(
            linkedMapOf(
                "framing" to AdxJsonValue.Str(AdxCryptoSecurity.ROOT_FRAMING_V1),
                "hash_algorithm" to AdxJsonValue.Str("SHA-256"),
                "root_digest" to AdxJsonValue.Str(rootDigest),
                "signature_algorithm" to AdxJsonValue.Str(AdxCryptoSecurity.SIGNATURE_ALGORITHM_LABEL),
                "signature_base64" to AdxJsonValue.Str(signatureBase64),
                "files" to AdxJsonValue.Obj(
                    fileHashes.entries.associate { (k, v) -> k to AdxJsonValue.Str(v) }
                        .let { LinkedHashMap(it) }
                )
            )
        )
        files["integrity.json"] = AdxCanonicalJson.canonicalize(integrityObj).toByteArray(StandardCharsets.UTF_8)

        // Optional post-signing tampering (to verify SHA-256 detection)
        if (tamperFilePathAfterIntegrity != null && files.containsKey(tamperFilePathAfterIntegrity)) {
            files[tamperFilePathAfterIntegrity] = (String(files.getValue(tamperFilePathAfterIntegrity), StandardCharsets.UTF_8) + " ")
                .toByteArray(StandardCharsets.UTF_8)
        }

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

    private fun recordObj(
        syncUuid: String,
        changeSequence: Long,
        recordVersion: Long = 1L,
        changeId: String = "chg-$changeSequence",
        dataFields: Map<String, AdxJsonValue>
    ): AdxJsonValue.Obj {
        val dataObj = AdxJsonValue.Obj(LinkedHashMap(dataFields))
        val digest = AdxCryptoSecurity.computeCanonicalDigest(dataObj)
        return AdxJsonValue.Obj(
            linkedMapOf(
                "syncUuid" to AdxJsonValue.Str(syncUuid),
                "changeId" to AdxJsonValue.Str(changeId),
                "changeSequence" to AdxJsonValue.Num(changeSequence.toString()),
                "recordVersion" to AdxJsonValue.Num(recordVersion.toString()),
                "contentDigest" to AdxJsonValue.Str(digest),
                "data" to dataObj
            )
        )
    }

    // ============================================================================================
    // 1. Valid ADX 1.0 package reading, SHA-256 + ECDSA P-256 verification & non-mutating Dry-Run
    // ============================================================================================
    @Test
    fun test01_validPackageReadingAndNonMutatingDryRun() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.MARCH, 15)
        val pkgBytes = buildAdxPackageBytes(
            packageId = "PKG-VALID-01",
            entitiesByType = mapOf(
                "vehicles" to listOf(
                    recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Civic Touring"), "plate" to AdxJsonValue.Str("ABC1D23")))
                ),
                "fuel_entries" to listOf(
                    recordObj(uuidFuel1, 2, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "amountCents" to AdxJsonValue.Num("24590"),
                        "liters" to AdxJsonValue.Num("41.2"),
                        "fuelStation" to AdxJsonValue.Str("Posto Shell"),
                        "eventDateMillis" to AdxJsonValue.Num(dt.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )

        val preview = h.engine.inspectAndDryRun("autovex_01.adx", pkgBytes)
        assertTrue(preview.canConfirmImport)
        val parsedPkg = preview.parsedPackage!!
        assertTrue(parsedPkg.sha256Valid)
        assertEquals(AdxAuthenticityStatus.VERIFIED, parsedPkg.authenticityStatus)
        val dryReceipt = preview.dryRunReceipt!!
        assertEquals(AdxReceiptStatusV1.ACCEPTED, dryReceipt.overallStatus)
        assertEquals(2, dryReceipt.importedCount)

        // Dry-Run MUST NOT mutate any table
        assertTrue(h.vehicleDao.vehicles.isEmpty())
        assertTrue(h.vehicleDao.events.isEmpty())
        assertTrue(h.txDao.items.isEmpty())
        assertTrue(h.receiverDao.packages.isEmpty())

        // Explicit confirmation commits atomically
        val receipt = h.engine.processPackage(parsedPkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, receipt.overallStatus)
        assertEquals(1, h.vehicleDao.vehicles.size)
        assertEquals(1, h.vehicleDao.events.size)
        assertEquals(1, h.txDao.items.size)
        assertEquals(24590L, h.txDao.items.values.first().effectiveAmountCents)
    }

    // ============================================================================================
    // 2. Incompatible protocol version (2.0) & excluded entities (measurement_entries, alert_records)
    // ============================================================================================
    @Test
    fun test02_incompatibleProtocolVersionAndExcludedEntitiesRejected() = runTest {
        val h = TestHarness()
        val v2Bytes = buildAdxPackageBytes(
            packageId = "PKG-V2",
            protocolVersion = "2.0",
            entitiesByType = mapOf("vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("V"))))),
            signerKeyPair = h.senderKeyPair
        )
        val v2Preview = h.engine.inspectAndDryRun("v2.adx", v2Bytes)
        assertFalse(v2Preview.canConfirmImport)
        assertTrue(v2Preview.fatalErrors.any { it.contains("incompatível") })

        val excludedBytes = buildAdxPackageBytes(
            packageId = "PKG-EXCL",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("V")))),
                "measurement_entries" to listOf(recordObj(uuidFuel1, 2, dataFields = mapOf("value" to AdxJsonValue.Num("32")))),
                "alert_records" to listOf(recordObj(uuidMaint1, 3, dataFields = mapOf("msg" to AdxJsonValue.Str("Oil"))))
            ),
            signerKeyPair = h.senderKeyPair
        )
        val exclPreview = h.engine.inspectAndDryRun("excl.adx", excludedBytes)
        assertFalse(exclPreview.canConfirmImport)
        assertTrue(exclPreview.fatalErrors.any { it.contains("measurement_entries") })
        assertTrue(exclPreview.fatalErrors.any { it.contains("alert_records") })
    }

    // ============================================================================================
    // 3. SHA-256 / ADX_ROOT_V1 tampering & ZIP Slip path traversal rejection
    // ============================================================================================
    @Test
    fun test03_sha256TamperingAndZipSlipRejected() = runTest {
        val h = TestHarness()
        val tamperedBytes = buildAdxPackageBytes(
            packageId = "PKG-TAMPER",
            entitiesByType = mapOf("vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("V"))))),
            signerKeyPair = h.senderKeyPair,
            tamperFilePathAfterIntegrity = "entities/vehicles.json"
        )
        val tamperPreview = h.engine.inspectAndDryRun("tampered.adx", tamperedBytes)
        assertFalse(tamperPreview.canConfirmImport)
        assertFalse(tamperPreview.parsedPackage!!.sha256Valid)

        // Direct ZIP Slip archive
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos, StandardCharsets.UTF_8).use { zos ->
            zos.putNextEntry(ZipEntry("../../etc/passwd"))
            zos.write("malicious".toByteArray())
            zos.closeEntry()
        }
        val zipSlipOutcome = AdxPackageReader.readAndValidateBytes(baos.toByteArray(), h.trustStore)
        assertTrue(zipSlipOutcome is AdxPackageReader.ReadOutcome.FatalRejection)
        val errs = (zipSlipOutcome as AdxPackageReader.ReadOutcome.FatalRejection).errors
        assertTrue(errs.any { it.contains("ZIP Slip") || it.contains("path traversal") })
    }

    // ============================================================================================
    // 4. ECDSA P-256 Authenticity strictly independent of SHA-256
    // ============================================================================================
    @Test
    fun test04_ecdsaP256SignatureStrictlyEnforcedEvenWhenSha256IsValid() = runTest {
        val h = TestHarness()
        val rogueKeyPair = AdxCryptoSecurity.generateEphemeralP256KeyPair()
        val entities = mapOf("vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("V")))))

        // (a) Missing signature -> SHA-256 valid, but MUST be rejected
        val unsignedBytes = buildAdxPackageBytes(packageId = "PKG-NOSIG", entitiesByType = entities, signerKeyPair = null)
        val unsignedPrev = h.engine.inspectAndDryRun("nosig.adx", unsignedBytes)
        val unsignedPkg = unsignedPrev.parsedPackage!!
        assertTrue(unsignedPkg.sha256Valid)
        assertEquals(AdxAuthenticityStatus.MISSING_SIGNATURE, unsignedPkg.authenticityStatus)
        assertFalse(unsignedPrev.canConfirmImport)

        // (b) Signed by rogue/wrong key -> SHA-256 valid, but MUST be rejected
        val rogueBytes = buildAdxPackageBytes(packageId = "PKG-ROGUE", entitiesByType = entities, signerKeyPair = rogueKeyPair)
        val roguePrev = h.engine.inspectAndDryRun("rogue.adx", rogueBytes)
        val roguePkg = roguePrev.parsedPackage!!
        assertTrue(roguePkg.sha256Valid)
        assertEquals(AdxAuthenticityStatus.INVALID_SIGNATURE, roguePkg.authenticityStatus)
        assertFalse(roguePrev.canConfirmImport)

        // (c) Tampered signature bytes -> rejected
        val badSigBytes = buildAdxPackageBytes(packageId = "PKG-BADSIG", entitiesByType = entities, signerKeyPair = h.senderKeyPair, tamperSignature = true)
        val badSigPrev = h.engine.inspectAndDryRun("badsig.adx", badSigBytes)
        assertEquals(AdxAuthenticityStatus.INVALID_SIGNATURE, badSigPrev.parsedPackage!!.authenticityStatus)
        assertFalse(badSigPrev.canConfirmImport)

        // (d) Unpaired trust store (no trusted AUTOVEX public key) -> UNTRUSTED_KEY
        val unpairedStore = InMemoryAdxKeyTrustStore()
        val validSignedBytes = buildAdxPackageBytes(packageId = "PKG-UNPAIRED", entitiesByType = entities, signerKeyPair = h.senderKeyPair)
        val outcome = AdxPackageReader.readAndValidateBytes(validSignedBytes, unpairedStore) as AdxPackageReader.ReadOutcome.Parsed
        assertEquals(AdxAuthenticityStatus.UNTRUSTED_KEY, outcome.pkg.authenticityStatus)
        assertFalse(outcome.pkg.isCryptographicallyValid)
    }

    // ============================================================================================
    // 5, 8, 9. Replay protection, package-level idempotency & record-level idempotency
    // ============================================================================================
    @Test
    fun test05_replayProtectionAndPackageAndRecordIdempotency() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.APRIL, 5)
        val entities = mapOf(
            "vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Corolla")))),
            "fuel_entries" to listOf(
                recordObj(uuidFuel1, 2, dataFields = mapOf(
                    "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                    "amountCents" to AdxJsonValue.Num("18000"),
                    "eventDateMillis" to AdxJsonValue.Num(dt.toString())
                ))
            )
        )
        val pkg1 = buildAdxPackageBytes(packageId = "PKG-IDEM-1", entitiesByType = entities, signerKeyPair = h.senderKeyPair)
        val parsed1 = (AdxPackageReader.readAndValidateBytes(pkg1, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg

        // First import
        val r1 = h.engine.processPackage(parsed1, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, r1.overallStatus)
        assertEquals(2, r1.importedCount)
        assertEquals(1, h.txDao.items.size)

        // Exact package replay -> idempotent DUPLICATE, zero extra rows
        val rReplay = h.engine.processPackage(parsed1, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, rReplay.overallStatus)
        assertEquals(0, rReplay.importedCount)
        assertEquals(2, rReplay.duplicateCount)
        assertTrue(rReplay.itemConfirmations.all { it.outcome == AdxReceiptItemOutcomeV1.DUPLICATE })
        assertEquals(1, h.txDao.items.size)

        // New packageId containing the exact same record UUID + digest -> record-level idempotency
        val pkg2 = buildAdxPackageBytes(packageId = "PKG-IDEM-2", syncType = AdxSyncType.INCREMENTAL, entitiesByType = entities, signerKeyPair = h.senderKeyPair)
        val parsed2 = (AdxPackageReader.readAndValidateBytes(pkg2, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg
        val r2 = h.engine.processPackage(parsed2, dryRun = false)
        assertEquals(0, r2.importedCount)
        assertEquals(2, r2.duplicateCount)
        assertEquals(1, h.txDao.items.size)
    }

    // ============================================================================================
    // 6. FULL sync with active_uuids NEVER deletes absent local records
    // ============================================================================================
    @Test
    fun test06_fullSyncSnapshotAndActiveUuidsNeverDeleteAbsentRecords() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.APRIL, 10)
        val pkg1 = buildAdxPackageBytes(
            packageId = "PKG-FULL-1",
            syncType = AdxSyncType.FULL,
            activeUuids = listOf(uuidVeh1, uuidFuel1, uuidMaint1),
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("HR-V")))),
                "fuel_entries" to listOf(recordObj(uuidFuel1, 2, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("15000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))),
                "maintenance_entries" to listOf(recordObj(uuidMaint1, 3, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("32000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))))
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg1, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(2, h.txDao.items.size)

        // Second FULL package omits uuidMaint1 from active_uuids — VexFin MUST NOT delete uuidMaint1!
        val pkg2 = buildAdxPackageBytes(
            packageId = "PKG-FULL-2",
            syncType = AdxSyncType.FULL,
            activeUuids = listOf(uuidVeh1, uuidFuel1),
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 4, dataFields = mapOf("name" to AdxJsonValue.Str("HR-V")))),
                "fuel_entries" to listOf(recordObj(uuidFuel1, 5, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("15000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))))
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg2, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(2, h.txDao.items.size)
        assertFalse(h.receiverDao.mappings[uuidMaint1]!!.isDeleted)
    }

    // ============================================================================================
    // 7. INCREMENTAL sync ordering, legitimate version updates & SUPERSEDED stale version
    // ============================================================================================
    @Test
    fun test07_incrementalSyncOrderingVersionUpdateAndSuperseded() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.MAY, 2)
        val pkg1 = buildAdxPackageBytes(
            packageId = "PKG-INC-1",
            syncType = AdxSyncType.INCREMENTAL,
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 10, recordVersion = 2L, dataFields = mapOf("name" to AdxJsonValue.Str("Compass v2"), "odometerKm" to AdxJsonValue.Num("25000")))),
                "fuel_entries" to listOf(recordObj(uuidFuel1, 11, recordVersion = 2L, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("20000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))))
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg1, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(20000L, h.txDao.items.values.first().effectiveAmountCents)

        // Incremental package with v3 update for fuel (accepted) + stale v1 for vehicle (SUPERSEDED)
        val pkg2 = buildAdxPackageBytes(
            packageId = "PKG-INC-2",
            syncType = AdxSyncType.INCREMENTAL,
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 12, recordVersion = 1L, dataFields = mapOf("name" to AdxJsonValue.Str("Compass OLD v1")))),
                "fuel_entries" to listOf(recordObj(uuidFuel1, 13, recordVersion = 3L, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("22500"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))))
            ),
            signerKeyPair = h.senderKeyPair
        )
        val r2 = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg2, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, r2.overallStatus)
        assertEquals(1, r2.itemConfirmations.count { it.outcome == AdxReceiptItemOutcomeV1.SUPERSEDED })
        assertEquals(1, r2.updatedCount)
        assertEquals("Compass v2", h.vehicleDao.vehicles[uuidVeh1]!!.name)
        assertEquals(22500L, h.txDao.items.values.first().effectiveAmountCents)
    }

    // ============================================================================================
    // 10 & 11. UUID relationship resolution (no Long IDs) & dangling UUID reference rejection
    // ============================================================================================
    @Test
    fun test08_uuidRelationshipResolutionAndDanglingUuidRejection() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.MAY, 8)
        val pkg = buildAdxPackageBytes(
            packageId = "PKG-UUID-REL",
            syncType = AdxSyncType.INCREMENTAL,
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("id" to AdxJsonValue.Num("999"), "name" to AdxJsonValue.Str("Nivus")))),
                "fuel_entries" to listOf(
                    // Valid vehicleUuid reference
                    recordObj(uuidFuel1, 2, dataFields = mapOf("vehicleId" to AdxJsonValue.Num("999"), "vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("19000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))),
                    // Dangling non-existent vehicleUuid -> MUST be REJECTED
                    recordObj(uuidMaint1, 3, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidDangling), "amountCents" to AdxJsonValue.Num("11000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        val parsed = (AdxPackageReader.readAndValidateBytes(pkg, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg
        val receipt = h.engine.processPackage(parsed, dryRun = false)

        assertEquals(AdxReceiptStatusV1.PARTIAL_ACK, receipt.overallStatus)
        assertEquals(2, receipt.importedCount)
        assertEquals(1, receipt.rejectedCount)
        val rejected = receipt.itemConfirmations.first { it.syncUuid == uuidMaint1 }
        assertEquals(AdxReceiptItemOutcomeV1.REJECTED, rejected.outcome)
        assertEquals(uuidVeh1, h.vehicleDao.events.values.first().vehicleId)
    }

    // ============================================================================================
    // 12. All 12 FINANCIAL_CORE entities mapped cleanly
    // ============================================================================================
    @Test
    fun test09_all12FinancialCoreEntitiesMappedCleanly() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.MAY, 12)
        val pkg = buildAdxPackageBytes(
            packageId = "PKG-ALL-12",
            syncType = AdxSyncType.FULL,
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Pulse"), "plate" to AdxJsonValue.Str("XYZ9K88")))),
                "km_rate_configs" to listOf(recordObj(uuidKmRate1, 2, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "ratePerKmBrl" to AdxJsonValue.Str("1.80")))),
                "maintenance_plans" to listOf(recordObj(uuidMaintPlan1, 3, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "title" to AdxJsonValue.Str("Revisão 30.000 km")))),
                "toll_import_batches" to listOf(recordObj(uuidTollBatch1, 4, dataFields = mapOf("provider" to AdxJsonValue.Str("Sem Parar"), "tollCost" to AdxJsonValue.Str("15.40")))),
                "fuel_entries" to listOf(recordObj(uuidFuel1, 5, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountBrl" to AdxJsonValue.Str("210.00"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))),
                "maintenance_entries" to listOf(recordObj(uuidMaint1, 6, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountBrl" to AdxJsonValue.Str("450.00"), "description" to AdxJsonValue.Str("Troca de óleo"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))),
                "toll_entries" to listOf(recordObj(uuidToll1, 7, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "tollBatchUuid" to AdxJsonValue.Str(uuidTollBatch1), "amountBrl" to AdxJsonValue.Str("15.40"), "plazaName" to AdxJsonValue.Str("Castelo Branco"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))),
                "trip_entries" to listOf(recordObj(uuidTripWork, 8, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "tripMode" to AdxJsonValue.Str("WORK"), "distanceKm" to AdxJsonValue.Num("100"), "routeLabel" to AdxJsonValue.Str("SP -> Campinas"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))),
                "revenue_entries" to listOf(recordObj(uuidRev1, 9, dataFields = mapOf("description" to AdxJsonValue.Str("Frete Corporativo"), "amountBrl" to AdxJsonValue.Str("1200.00"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))),
                "revenue_payments" to listOf(recordObj(uuidRevPay1, 10, dataFields = mapOf("revenueEntryUuid" to AdxJsonValue.Str(uuidRev1), "amountBrl" to AdxJsonValue.Str("500.00"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))),
                "financial_entries" to listOf(recordObj(uuidFinIndep, 11, dataFields = mapOf("description" to AdxJsonValue.Str("Lavagem Completa"), "type" to AdxJsonValue.Str("EXPENSE"), "amountBrl" to AdxJsonValue.Str("80.00"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))),
                "toll_reimbursement_history" to listOf(recordObj(uuidReimb1, 12, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "tollEntryUuid" to AdxJsonValue.Str(uuidToll1), "amountBrl" to AdxJsonValue.Str("15.40"), "status" to AdxJsonValue.Str("RECEIVED"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))))
            ),
            signerKeyPair = h.senderKeyPair
        )
        val parsed = (AdxPackageReader.readAndValidateBytes(pkg, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg
        val receipt = h.engine.processPackage(parsed, dryRun = false)

        assertEquals(AdxReceiptStatusV1.ACCEPTED, receipt.overallStatus)
        assertEquals(12, receipt.importedCount)
        assertEquals(12, h.receiverDao.mappings.size)
        // Verify km_rate_configs updated vehicle rate to 180 cents/km
        assertEquals(180L, h.vehicleDao.vehicles[uuidVeh1]!!.reimbursementRatePerKmCents)
        // Verify total expenses = fuel (21000) + maint (45000) + toll (1540) + wash (8000) = 75540 (NO maintenance_plans or toll_import_batches double count!)
        val totalExpenses = h.txDao.items.values.filter { it.type == TransactionType.EXPENSE }.sumOf { it.effectiveAmountCents }
        assertEquals(75_540L, totalExpenses)
    }

    // ============================================================================================
    // 13, 14, 15. Anti-duplication for fuel/maintenance/toll vs financial_entries & aggregate tollCost
    // ============================================================================================
    @Test
    fun test10_antiDuplicationFuelMaintenanceTollAndBatchAggregateTollCost() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.MAY, 15)
        val pkg = buildAdxPackageBytes(
            packageId = "PKG-ANTIDUP",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("T-Cross")))),
                "toll_import_batches" to listOf(recordObj(uuidTollBatch1, 2, dataFields = mapOf("tollCost" to AdxJsonValue.Str("30.00")))),
                "fuel_entries" to listOf(recordObj(uuidFuel1, 3, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("25000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))),
                "maintenance_entries" to listOf(recordObj(uuidMaint1, 4, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("60000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))),
                "toll_entries" to listOf(
                    recordObj(uuidToll1, 5, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "tollBatchUuid" to AdxJsonValue.Str(uuidTollBatch1), "amountCents" to AdxJsonValue.Num("1200"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(uuidToll2, 6, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "tollBatchUuid" to AdxJsonValue.Str(uuidTollBatch1), "amountCents" to AdxJsonValue.Num("1800"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))
                ),
                "financial_entries" to listOf(
                    // Mirrored fuel entry (via links.json)
                    recordObj(uuidFinMirrorFuel, 7, dataFields = mapOf("description" to AdxJsonValue.Str("Espelho Abastecimento"), "amountCents" to AdxJsonValue.Num("25000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))),
                    // Mirrored maintenance entry (via payload linkedMaintenanceUuid)
                    recordObj(uuidFinMirrorMaint, 8, dataFields = mapOf("linkedMaintenanceUuid" to AdxJsonValue.Str(uuidMaint1), "amountCents" to AdxJsonValue.Num("60000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))),
                    // Mirrored toll entry (via links.json)
                    recordObj(uuidFinMirrorToll, 9, dataFields = mapOf("description" to AdxJsonValue.Str("Espelho Pedágio"), "amountCents" to AdxJsonValue.Num("1200"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))),
                    // Legacy aggregate tollCost entry for the same batch
                    recordObj(uuidFinAggregateToll, 10, dataFields = mapOf("isAggregateTollCost" to AdxJsonValue.Bool(true), "tollBatchUuid" to AdxJsonValue.Str(uuidTollBatch1), "amountCents" to AdxJsonValue.Num("3000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))
                )
            ),
            links = listOf(
                AdxJsonValue.Obj(linkedMapOf(
                    "linkUuid" to AdxJsonValue.Str(uuidLink1),
                    "sourceEntityType" to AdxJsonValue.Str("financial_entries"),
                    "sourceSyncUuid" to AdxJsonValue.Str(uuidFinMirrorFuel),
                    "targetEntityType" to AdxJsonValue.Str("fuel_entries"),
                    "targetSyncUuid" to AdxJsonValue.Str(uuidFuel1),
                    "relationType" to AdxJsonValue.Str("MIRRORS")
                )),
                AdxJsonValue.Obj(linkedMapOf(
                    "linkUuid" to AdxJsonValue.Str(uuidLink2),
                    "sourceEntityType" to AdxJsonValue.Str("financial_entries"),
                    "sourceSyncUuid" to AdxJsonValue.Str(uuidFinMirrorToll),
                    "targetEntityType" to AdxJsonValue.Str("toll_entries"),
                    "targetSyncUuid" to AdxJsonValue.Str(uuidToll1),
                    "relationType" to AdxJsonValue.Str("MIRRORS")
                ))
            ),
            signerKeyPair = h.senderKeyPair
        )

        val parsed = (AdxPackageReader.readAndValidateBytes(pkg, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg
        val receipt = h.engine.processPackage(parsed, dryRun = false)

        assertEquals(AdxReceiptStatusV1.ACCEPTED, receipt.overallStatus)
        // All 4 duplicate mirrors / aggregate tollCost must be marked DUPLICATE and blocked from creating extra transactions
        assertEquals(4, receipt.duplicateCount)
        assertEquals(4, h.txDao.items.size) // ONLY fuel1 + maint1 + toll1 + toll2
        val totalCents = h.txDao.items.values.sumOf { it.effectiveAmountCents }
        assertEquals(25_000L + 60_000L + 1_200L + 1_800L, totalCents)
    }

    // ============================================================================================
    // 16. revenue_entries + partial revenue_payments without double counting
    // ============================================================================================
    @Test
    fun test11_revenueEntriesAndPartialPaymentsSettleWithoutDoubleCounting() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.MAY, 18)

        // Package 1: Expected revenue R$ 1.000,00 + first partial payment R$ 400,00
        val pkg1 = buildAdxPackageBytes(
            packageId = "PKG-REV-1",
            syncType = AdxSyncType.INCREMENTAL,
            entitiesByType = mapOf(
                "revenue_entries" to listOf(recordObj(uuidRev1, 1, dataFields = mapOf("description" to AdxJsonValue.Str("Contrato Mensal"), "amountCents" to AdxJsonValue.Num("100000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))),
                "revenue_payments" to listOf(recordObj(uuidRevPay1, 2, dataFields = mapOf("revenueEntryUuid" to AdxJsonValue.Str(uuidRev1), "amountCents" to AdxJsonValue.Num("40000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))))
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg1, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(1, h.txDao.items.size)
        val afterPay1 = h.txDao.items.values.first()
        assertEquals(TransactionStatus.PARTIALLY_SETTLED, afterPay1.status)
        assertEquals(100_000L, afterPay1.plannedAmountCents)
        assertEquals(40_000L, afterPay1.effectiveAmountCents)

        // Package 2: Second payment R$ 600,00 completes settlement on the SAME TransactionEntity
        val pkg2 = buildAdxPackageBytes(
            packageId = "PKG-REV-2",
            syncType = AdxSyncType.INCREMENTAL,
            entitiesByType = mapOf(
                "revenue_payments" to listOf(recordObj(uuidRevPay2, 3, dataFields = mapOf("revenueEntryUuid" to AdxJsonValue.Str(uuidRev1), "amountCents" to AdxJsonValue.Num("60000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))))
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg2, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(1, h.txDao.items.size)
        val afterPay2 = h.txDao.items.values.first()
        assertEquals(TransactionStatus.SETTLED, afterPay2.status)
        assertEquals(100_000L, afterPay2.effectiveAmountCents)
    }

    // ============================================================================================
    // 17 & 18. toll_reimbursement_history states & trip_entries WORK vs PERSONAL
    // ============================================================================================
    @Test
    fun test12_reimbursementStatesAndTripWorkVsPersonalRules() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.MAY, 20)

        // Step 1: WORK trip + PERSONAL trip + ESTIMATED reimbursement -> ZERO cash flow income transactions!
        val pkg1 = buildAdxPackageBytes(
            packageId = "PKG-REIMB-1",
            syncType = AdxSyncType.INCREMENTAL,
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Onix"), "ratePerKmCents" to AdxJsonValue.Num("150")))),
                "trip_entries" to listOf(
                    recordObj(uuidTripWork, 2, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "tripMode" to AdxJsonValue.Str("WORK"), "distanceKm" to AdxJsonValue.Num("80"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(uuidTripPersonal, 3, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "tripMode" to AdxJsonValue.Str("PERSONAL"), "distanceKm" to AdxJsonValue.Num("50"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))
                ),
                "toll_reimbursement_history" to listOf(
                    recordObj(uuidReimb1, 4, recordVersion = 1L, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("4500"), "status" to AdxJsonValue.Str("ESTIMATED"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg1, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)

        // Personal trip generates NO reimbursement; Work trip generates PENDING_DUE (80 km * 150 = 12000 cents)
        assertEquals(2, h.reimbDao.items.size)
        val tripReimb = h.reimbDao.items["reimb_adx_$uuidTripWork"]!!
        assertEquals(12_000L, tripReimb.amountDueCents)
        assertEquals(ReimbursementStatus.PENDING_DUE, tripReimb.status)
        assertNull(h.reimbDao.items["reimb_adx_$uuidTripPersonal"])
        assertEquals(TripMode.PERSONAL, h.vehicleDao.events["ev_adx_$uuidTripPersonal"]!!.tripMode)
        // ZERO income transactions created while ESTIMATED / PENDING_DUE
        assertEquals(0, h.txDao.items.values.count { it.type == TransactionType.INCOME })

        // Step 2: Update reimbursement to REQUESTED -> still ZERO cash flow income
        val pkg2 = buildAdxPackageBytes(
            packageId = "PKG-REIMB-2",
            syncType = AdxSyncType.INCREMENTAL,
            entitiesByType = mapOf(
                "toll_reimbursement_history" to listOf(
                    recordObj(uuidReimb1, 5, recordVersion = 2L, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("4500"), "status" to AdxJsonValue.Str("REQUESTED"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg2, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(ReimbursementStatus.REQUESTED, h.reimbDao.items["reimb_adx_$uuidReimb1"]!!.status)
        assertEquals(0, h.txDao.items.values.count { it.type == TransactionType.INCOME })

        // Step 3: Update reimbursement to RECEIVED -> creates EXACTLY ONE linked cash flow income
        val pkg3 = buildAdxPackageBytes(
            packageId = "PKG-REIMB-3",
            syncType = AdxSyncType.INCREMENTAL,
            entitiesByType = mapOf(
                "toll_reimbursement_history" to listOf(
                    recordObj(uuidReimb1, 6, recordVersion = 3L, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("4500"), "status" to AdxJsonValue.Str("RECEIVED"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg3, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        val receivedReimb = h.reimbDao.items["reimb_adx_$uuidReimb1"]!!
        assertEquals(ReimbursementStatus.RECEIVED, receivedReimb.status)
        assertNotNull(receivedReimb.linkedCashFlowTransactionId)
        assertEquals(1, h.txDao.items.values.count { it.type == TransactionType.INCOME })
        assertEquals(4500L, h.txDao.items.values.first { it.type == TransactionType.INCOME }.effectiveAmountCents)
    }

    // ============================================================================================
    // 19. Exact monetary values in cents via BigDecimal HALF_UP (no Double drift)
    // ============================================================================================
    @Test
    fun test13_exactBigDecimalMoneyConversionHalfUp() {
        assertEquals(12346L, AdxCanonicalJson.decimalBrlToCents("123.455"))
        assertEquals(12345L, AdxCanonicalJson.decimalBrlToCents("123.454"))
        assertEquals(1999L, AdxCanonicalJson.decimalBrlToCents("19.99"))
        assertEquals(1L, AdxCanonicalJson.decimalBrlToCents("0.005"))
        assertEquals(100050L, AdxCanonicalJson.decimalBrlToCents("1000.5"))
        val badObj = AdxJsonValue.Obj(mapOf("amountBrl" to AdxJsonValue.Str("not-a-number")))
        assertNull(AdxCanonicalJson.parseMoneyToCents(badObj, emptyList(), listOf("amountBrl")))
    }

    // ============================================================================================
    // 20. Tombstones on open period cancel transaction preserving local history
    // ============================================================================================
    @Test
    fun test14_tombstoneOnOpenPeriodCancelsPreservingHistory() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.JUNE, 4)

        val pkg1 = buildAdxPackageBytes(
            packageId = "PKG-TOMB-1",
            entitiesByType = mapOf(
                "financial_entries" to listOf(recordObj(uuidFinIndep, 1, dataFields = mapOf("description" to AdxJsonValue.Str("Estacionamento"), "amountCents" to AdxJsonValue.Num("3500"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))))
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg1, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(TransactionStatus.SETTLED, h.txDao.items["tx_adx_$uuidFinIndep"]!!.status)

        // Incremental tombstone cancels transaction without physically erasing audit/history
        val pkg2 = buildAdxPackageBytes(
            packageId = "PKG-TOMB-2",
            syncType = AdxSyncType.INCREMENTAL,
            entitiesByType = mapOf("financial_entries" to emptyList()),
            tombstones = listOf(
                AdxJsonValue.Obj(linkedMapOf(
                    "syncUuid" to AdxJsonValue.Str(uuidFinIndep),
                    "entityType" to AdxJsonValue.Str("financial_entries"),
                    "changeSequence" to AdxJsonValue.Num("2"),
                    "deletedAtMillis" to AdxJsonValue.Num((dt + 60_000L).toString()),
                    "reason" to AdxJsonValue.Str("Lançamento removido na origem")
                ))
            ),
            signerKeyPair = h.senderKeyPair
        )
        val r2 = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg2, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, r2.overallStatus)
        assertEquals(1, r2.deletedCount)
        assertEquals(TransactionStatus.CANCELLED, h.txDao.items["tx_adx_$uuidFinIndep"]!!.status)
        assertTrue(h.receiverDao.mappings[uuidFinIndep]!!.isDeleted)
    }

    // ============================================================================================
    // 21. Closed and Reconciled periods block updates AND tombstones, preserving local data
    // ============================================================================================
    @Test
    fun test15_closedAndReconciledPeriodsBlockUpdatesAndTombstones() = runTest {
        val h = TestHarness()
        val janDate = dateMillis(2026, Calendar.JANUARY, 10)
        val febDate = dateMillis(2026, Calendar.FEBRUARY, 10)

        // First import both records while periods are open
        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-PER-INIT",
            entitiesByType = mapOf(
                "financial_entries" to listOf(
                    recordObj(uuidFinIndep, 1, recordVersion = 1L, dataFields = mapOf("description" to AdxJsonValue.Str("Despesa Jan"), "amountCents" to AdxJsonValue.Num("5000"), "eventDateMillis" to AdxJsonValue.Num(janDate.toString()))),
                    recordObj(uuidRev1, 2, recordVersion = 1L, dataFields = mapOf("description" to AdxJsonValue.Str("Despesa Fev"), "amountCents" to AdxJsonValue.Num("8000"), "eventDateMillis" to AdxJsonValue.Num(febDate.toString())))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgInit, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)

        // Close January and Reconcile February
        h.periodDao.upsert(FinancialPeriodEntity(CurrencyFormatter.formatMonthKey(janDate), PeriodStatus.CLOSED))
        h.periodDao.upsert(FinancialPeriodEntity(CurrencyFormatter.formatMonthKey(febDate), PeriodStatus.RECONCILED))

        // Attempt to update Jan record + tombstone Feb record
        val pkgProtected = buildAdxPackageBytes(
            packageId = "PKG-PER-LOCKED",
            syncType = AdxSyncType.INCREMENTAL,
            entitiesByType = mapOf(
                "financial_entries" to listOf(
                    recordObj(uuidFinIndep, 3, recordVersion = 2L, dataFields = mapOf("description" to AdxJsonValue.Str("Despesa Jan ALTERADA"), "amountCents" to AdxJsonValue.Num("9999"), "eventDateMillis" to AdxJsonValue.Num(janDate.toString())))
                )
            ),
            tombstones = listOf(
                AdxJsonValue.Obj(linkedMapOf(
                    "syncUuid" to AdxJsonValue.Str(uuidRev1),
                    "entityType" to AdxJsonValue.Str("financial_entries"),
                    "changeSequence" to AdxJsonValue.Num("4"),
                    "deletedAtMillis" to AdxJsonValue.Num((febDate + 60_000L).toString()),
                    "reason" to AdxJsonValue.Str("Exclusão em período conciliado")
                ))
            ),
            signerKeyPair = h.senderKeyPair
        )
        val rLocked = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgProtected, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)

        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, rLocked.overallStatus)
        assertEquals(2, rLocked.conflictCount)
        assertEquals(2, h.receiverDao.conflicts.size)
        // Original values MUST remain untouched!
        assertEquals(5000L, h.txDao.items["tx_adx_$uuidFinIndep"]!!.effectiveAmountCents)
        assertEquals(TransactionStatus.SETTLED, h.txDao.items["tx_adx_$uuidRev1"]!!.status)
    }

    // ============================================================================================
    // 22 & 24. PARTIAL_ACK and Continuous Cursor Rule (stops before first gap!)
    // ============================================================================================
    @Test
    fun test16_partialAckAndContinuousCursorNeverSkipsGap() = runTest {
        val h = TestHarness()
        val openDate = dateMillis(2026, Calendar.JUNE, 12)
        val closedDate = dateMillis(2026, Calendar.JANUARY, 12)
        h.periodDao.upsert(FinancialPeriodEntity(CurrencyFormatter.formatMonthKey(closedDate), PeriodStatus.CLOSED))

        // Seq 101 (OK), Seq 102 (OK), Seq 103 (CONFLICT closed period), Seq 104 (OK)
        val pkg = buildAdxPackageBytes(
            packageId = "PKG-CURSOR-GAP",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "101",
            sourceCursorEnd = "104",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 101, dataFields = mapOf("name" to AdxJsonValue.Str("Polo")))),
                "fuel_entries" to listOf(
                    recordObj(uuidFuel1, 102, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("10000"), "eventDateMillis" to AdxJsonValue.Num(openDate.toString()))),
                    recordObj(uuidMaint1, 103, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("20000"), "eventDateMillis" to AdxJsonValue.Num(closedDate.toString()))),
                    recordObj(uuidToll1, 104, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("1500"), "eventDateMillis" to AdxJsonValue.Num(openDate.toString())))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        val parsed = (AdxPackageReader.readAndValidateBytes(pkg, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg
        val receipt = h.engine.processPackage(parsed, dryRun = false)

        assertEquals(AdxReceiptStatusV1.PARTIAL_ACK, receipt.overallStatus)
        assertEquals(3, receipt.importedCount)
        assertEquals(1, receipt.conflictCount)
        // CRITICAL: Even though seq 104 succeeded, cursor MUST stop at chg-102 (right before the 103 gap)!
        assertEquals("chg-102", receipt.confirmedCursor)
    }

    // ============================================================================================
    // 23. Signed ADX Receipt verification (ECDSA P-256) & .adxreceipt.json file export
    // ============================================================================================
    @Test
    fun test17_signedReceiptVerificationAndFileExport() = runTest {
        val h = TestHarness()
        val pkg = buildAdxPackageBytes(
            packageId = "PKG-RCPT-SIG",
            entitiesByType = mapOf("vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Fastback"))))),
            signerKeyPair = h.senderKeyPair
        )
        val parsed = (AdxPackageReader.readAndValidateBytes(pkg, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg
        val receipt = h.engine.processPackage(parsed, dryRun = false)

        assertTrue(receipt.signatureBase64.isNotBlank())
        assertEquals(AdxCryptoSecurity.SIGNATURE_ALGORITHM_LABEL, receipt.signatureAlgorithm)
        assertEquals(h.trustStore.getReceiverKeyId(), receipt.signerKeyId)

        // Verify signature using VexFin receiver's public key
        val unsignedPayload = receipt.toCanonicalJson(includeSignature = false).toByteArray(StandardCharsets.UTF_8)
        assertTrue(
            AdxCryptoSecurity.verifyEcdsaP256(
                publicKey = h.trustStore.getReceiverPublicKey(),
                payload = unsignedPayload,
                signatureBase64 = receipt.signatureBase64
            )
        )

        // Tampering with receipt breaks verification
        val tamperedPayload = receipt.copy(confirmedCursor = "99999").toCanonicalJson(includeSignature = false).toByteArray(StandardCharsets.UTF_8)
        assertFalse(
            AdxCryptoSecurity.verifyEcdsaP256(
                publicKey = h.trustStore.getReceiverPublicKey(),
                payload = tamperedPayload,
                signatureBase64 = receipt.signatureBase64
            )
        )

        // Export .adxreceipt.json file via AdxReceiptShareManager
        val tempDir = File(System.getProperty("java.io.tmpdir"), "vexfin_rcpt_test_${System.currentTimeMillis()}")
        try {
            val exported = AdxReceiptShareManager.writeReceiptFile(receipt, tempDir)
            assertTrue(exported.file.exists())
            assertTrue(exported.fileName.endsWith(".adxreceipt.json"))
            val text = exported.file.readText(StandardCharsets.UTF_8)
            assertTrue(text.contains("PKG-RCPT-SIG"))
            assertTrue(text.contains(receipt.signatureBase64))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // ============================================================================================
    // 25 & 26. Failure isolation, recovery after retry, local user data preservation & attachments
    // ============================================================================================
    @Test
    fun test18_failureIsolationRecoveryLocalDataPreservationAndPrivateAttachments() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.JUNE, 18)

        // Pre-existing VexFin user transaction (MUST NEVER be modified or lost by ADX import)
        val userTx = TransactionEntity(
            id = "tx_user_local_01",
            title = "Aluguel Pessoal",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 250_000L,
            effectiveAmountCents = 250_000L,
            competencyDateMillis = dt,
            dueDateMillis = dt,
            settlementDateMillis = dt,
            categoryId = "cat_exp_housing",
            accountId = "acc_personal",
            externalSource = ExternalSourceSystem.MANUAL
        )
        h.accountDao.upsert(AccountEntity(id = "acc_personal", name = "Conta Pessoal", institution = "Banco Local", type = AccountType.CHECKING))
        h.txDao.upsert(userTx)

        val receiptPdfBytes = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF".toByteArray(StandardCharsets.UTF_8)
        val attSha = AdxCryptoSecurity.sha256Hex(receiptPdfBytes)
        val attMeta = AdxJsonValue.Obj(
            linkedMapOf(
                "attachmentId" to AdxJsonValue.Str(uuidAttach1),
                "relatedSyncUuid" to AdxJsonValue.Str(uuidFuel1),
                "originalName" to AdxJsonValue.Str("cupom_fiscal.pdf"),
                "mimeType" to AdxJsonValue.Str("application/pdf"),
                "sizeBytes" to AdxJsonValue.Num(receiptPdfBytes.size.toString()),
                "sha256" to AdxJsonValue.Str(attSha),
                "blobPath" to AdxJsonValue.Str("attachments/blobs/cupom_fiscal.pdf")
            )
        )

        val pkgBytes = buildAdxPackageBytes(
            packageId = "PKG-ISOLATION-1",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-1",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Kicks")))),
                "fuel_entries" to listOf(recordObj(uuidFuel1, 2, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("17500"), "eventDateMillis" to AdxJsonValue.Num(dt.toString())))),
                "maintenance_entries" to listOf(recordObj(uuidMaint1, 3, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "amountCents" to AdxJsonValue.Num("40000"), "eventDateMillis" to AdxJsonValue.Num(dt.toString()))))
            ),
            attachments = listOf(attMeta to ("attachments/blobs/cupom_fiscal.pdf" to receiptPdfBytes)),
            signerKeyPair = h.senderKeyPair
        )

        // Inject transient storage fault ONLY on uuidMaint1
        h.txDao.failOnExternalRecordId = uuidMaint1
        val attachDir = File(System.getProperty("java.io.tmpdir"), "vexfin_att_test_${System.currentTimeMillis()}")
        try {
            val parsed = (AdxPackageReader.readAndValidateBytes(pkgBytes, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg
            val rFail = h.engine.processPackage(parsed, dryRun = false, attachmentsPrivateDir = attachDir)

            // Prior valid records preserved; failing record isolated as REJECTED; cursor stops at 2
            assertEquals(AdxReceiptStatusV1.PARTIAL_ACK, rFail.overallStatus)
            assertEquals(2, rFail.importedCount)
            assertEquals(1, rFail.rejectedCount)
            assertEquals("chg-2", rFail.confirmedCursor)

            // Attachment saved in private directory without creating any extra expense transaction
            assertEquals(1, h.receiverDao.attachments.size)
            val savedAtt = h.receiverDao.attachments.values.first()
            assertTrue(File(savedAtt.localPrivatePath).exists())
            assertEquals(attSha, savedAtt.sha256)

            // Clear fault and retry: previously imported records are idempotent DUPLICATE, failed record succeeds!
            h.txDao.failOnExternalRecordId = null
            val rRetry = h.engine.processPackage(parsed, dryRun = false, attachmentsPrivateDir = attachDir)
            assertEquals(AdxReceiptStatusV1.ACCEPTED, rRetry.overallStatus)
            assertEquals(1, rRetry.importedCount)
            assertEquals(2, rRetry.duplicateCount)
            assertEquals("chg-3", rRetry.confirmedCursor)

            // Pre-existing local VexFin user transaction is 100% intact
            assertEquals(userTx, h.txDao.items["tx_user_local_01"])
            // Total transactions = userTx + fuel1 + maint1 = 3 (attachment NEVER generated an expense!)
            assertEquals(3, h.txDao.items.size)
        } finally {
            attachDir.deleteRecursively()
        }
    }

    // ============================================================================================
    // 26 (Migration Safety). Pre-migration SQLite binary backup, SHA-256 check & restore
    // ============================================================================================
    @Test
    fun test19_preMigrationSqliteBackupVerificationAndRestore() {
        val tempRoot = File(System.getProperty("java.io.tmpdir"), "vexfin_bkp_test_${System.currentTimeMillis()}")
        tempRoot.mkdirs()
        try {
            val fakeDbFile = File(tempRoot, "vexfin_finance.db")
            // Valid SQLite format 3 header (bytes 0..15) + user_version = 1 at bytes 60..63
            val dbBytes = ByteArray(128)
            val magic = "SQLite format 3\u0000".toByteArray(Charsets.ISO_8859_1)
            System.arraycopy(magic, 0, dbBytes, 0, magic.size)
            dbBytes[60] = 0; dbBytes[61] = 0; dbBytes[62] = 0; dbBytes[63] = 1
            fakeDbFile.writeBytes(dbBytes)

            val backupDir = File(tempRoot, "backups")
            val bkpResult = DatabaseBackupGuard.createVerifiedBackup(fakeDbFile, backupDir, targetVersion = 2)
            assertTrue(bkpResult.created)
            val backupFile = bkpResult.backupFile!!
            assertNotNull(bkpResult.sha256Hex)
            assertTrue(backupFile.exists())

            // Simulate corruption of live DB and restore from verified backup
            fakeDbFile.writeBytes("CORRUPTED".toByteArray())
            assertTrue(DatabaseBackupGuard.restoreBackup(backupFile, fakeDbFile))
            assertEquals(1, DatabaseBackupGuard.readSqliteUserVersion(fakeDbFile))

            // If DB is already version 2, pre-migration backup is skipped cleanly
            dbBytes[63] = 2
            fakeDbFile.writeBytes(dbBytes)
            val skipResult = DatabaseBackupGuard.createVerifiedBackup(fakeDbFile, backupDir, targetVersion = 2)
            assertFalse(skipResult.created)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    // ============================================================================================
    // KM REIMBURSEMENT COMPLEMENT (trip_entries + km_rate_configs — strictly 12 FINANCIAL_CORE)
    // Covers all 10 mandatory KM reimbursement validation scenarios
    // ============================================================================================

    @Test
    fun test20_kmReimbursementLifecycle_estimatedDueRequestedAndFullReceiptWithoutDuplication() = runTest {
        val h = TestHarness()
        val tripDate = dateMillis(2026, Calendar.JULY, 5)
        val reqDate = dateMillis(2026, Calendar.JULY, 6)
        val recDate = dateMillis(2026, Calendar.JULY, 10)
        val linkedFinUuid = "44444444-4444-4444-8444-444444444401"

        // 1) WORK trip with ESTIMATED reimbursement -> ZERO INCOME transaction, ZERO trip expense
        val pkg1 = buildAdxPackageBytes(
            packageId = "PKG-KM-1",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-1",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Corolla Cross")))),
                "km_rate_configs" to listOf(recordObj(uuidKmRate1, 2, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "ratePerKmCents" to AdxJsonValue.Num("150")))),
                "trip_entries" to listOf(
                    recordObj(uuidTripWork, 3, recordVersion = 1L, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("WORK"),
                        "distanceKm" to AdxJsonValue.Num("120"),
                        "routeLabel" to AdxJsonValue.Str("SP -> Sorocaba"),
                        "eventDateMillis" to AdxJsonValue.Num(tripDate.toString()),
                        "kmReimbursement" to AdxJsonValue.Obj(linkedMapOf(
                            "kmRateConfigUuid" to AdxJsonValue.Str(uuidKmRate1),
                            "reimbursableDistanceKm" to AdxJsonValue.Num("100"),
                            "appliedRatePerKmCents" to AdxJsonValue.Num("150"),
                            "estimatedAmountCents" to AdxJsonValue.Num("15000"),
                            "amountDueCents" to AdxJsonValue.Num("15000"),
                            "status" to AdxJsonValue.Str("ESTIMATED")
                        ))
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        val r1 = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg1, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, r1.overallStatus)
        val reimb1 = h.reimbDao.items["reimb_adx_$uuidTripWork"]!!
        assertEquals(ReimbursementStatus.PENDING_DUE, reimb1.status)
        assertEquals(100.0, reimb1.distanceKm, 0.001)
        assertEquals(150L, reimb1.ratePerKmCents)
        assertEquals(15_000L, reimb1.amountDueCents)
        assertEquals(0L, reimb1.amountRequestedCents)
        assertEquals(0L, reimb1.amountReceivedCents)
        assertNull(reimb1.linkedCashFlowTransactionId)
        assertEquals(0, h.txDao.items.size)
        // Trip event NEVER adds reimbursement to trip expenses
        assertEquals(0L, h.vehicleDao.events["ev_adx_$uuidTripWork"]!!.totalAmountCents)

        // 2) Update to PENDING_DUE (explicit due status) -> still ZERO INCOME
        val pkg2 = buildAdxPackageBytes(
            packageId = "PKG-KM-2",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-4",
            sourceCursorEnd = "chg-4",
            entitiesByType = mapOf(
                "trip_entries" to listOf(
                    recordObj(uuidTripWork, 4, recordVersion = 2L, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("WORK"),
                        "distanceKm" to AdxJsonValue.Num("120"),
                        "routeLabel" to AdxJsonValue.Str("SP -> Sorocaba"),
                        "eventDateMillis" to AdxJsonValue.Num(tripDate.toString()),
                        "kmReimbursement" to AdxJsonValue.Obj(linkedMapOf(
                            "kmRateConfigUuid" to AdxJsonValue.Str(uuidKmRate1),
                            "reimbursableDistanceKm" to AdxJsonValue.Num("100"),
                            "appliedRatePerKmCents" to AdxJsonValue.Num("150"),
                            "estimatedAmountCents" to AdxJsonValue.Num("15000"),
                            "amountDueCents" to AdxJsonValue.Num("15000"),
                            "status" to AdxJsonValue.Str("DUE")
                        ))
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg2, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(ReimbursementStatus.PENDING_DUE, h.reimbDao.items["reimb_adx_$uuidTripWork"]!!.status)
        assertEquals(0, h.txDao.items.size)

        // 3) Update to REQUESTED with requestedAmountCents + requestedAtMillis -> still ZERO INCOME
        val pkg3 = buildAdxPackageBytes(
            packageId = "PKG-KM-3",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-5",
            sourceCursorEnd = "chg-5",
            entitiesByType = mapOf(
                "trip_entries" to listOf(
                    recordObj(uuidTripWork, 5, recordVersion = 3L, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("WORK"),
                        "distanceKm" to AdxJsonValue.Num("120"),
                        "routeLabel" to AdxJsonValue.Str("SP -> Sorocaba"),
                        "eventDateMillis" to AdxJsonValue.Num(tripDate.toString()),
                        "kmReimbursement" to AdxJsonValue.Obj(linkedMapOf(
                            "kmRateConfigUuid" to AdxJsonValue.Str(uuidKmRate1),
                            "reimbursableDistanceKm" to AdxJsonValue.Num("100"),
                            "appliedRatePerKmCents" to AdxJsonValue.Num("150"),
                            "estimatedAmountCents" to AdxJsonValue.Num("15000"),
                            "amountDueCents" to AdxJsonValue.Num("15000"),
                            "status" to AdxJsonValue.Str("REQUESTED"),
                            "amountRequestedCents" to AdxJsonValue.Num("15000"),
                            "requestedAtMillis" to AdxJsonValue.Num(reqDate.toString())
                        ))
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg3, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        val reimbReq = h.reimbDao.items["reimb_adx_$uuidTripWork"]!!
        assertEquals(ReimbursementStatus.REQUESTED, reimbReq.status)
        assertEquals(15_000L, reimbReq.amountRequestedCents)
        assertEquals(0L, reimbReq.amountReceivedCents)
        assertEquals(0, h.txDao.items.size)

        // 4) Full receipt (RECEIVED) + mirrored financial_entries -> EXACTLY ONE INCOME linked by syncUuid!
        val pkg4 = buildAdxPackageBytes(
            packageId = "PKG-KM-4",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-6",
            sourceCursorEnd = "chg-7",
            entitiesByType = mapOf(
                "trip_entries" to listOf(
                    recordObj(uuidTripWork, 6, recordVersion = 4L, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("WORK"),
                        "distanceKm" to AdxJsonValue.Num("120"),
                        "routeLabel" to AdxJsonValue.Str("SP -> Sorocaba"),
                        "eventDateMillis" to AdxJsonValue.Num(tripDate.toString()),
                        "kmReimbursement" to AdxJsonValue.Obj(linkedMapOf(
                            "kmRateConfigUuid" to AdxJsonValue.Str(uuidKmRate1),
                            "reimbursableDistanceKm" to AdxJsonValue.Num("100"),
                            "appliedRatePerKmCents" to AdxJsonValue.Num("150"),
                            "estimatedAmountCents" to AdxJsonValue.Num("15000"),
                            "amountDueCents" to AdxJsonValue.Num("15000"),
                            "status" to AdxJsonValue.Str("RECEIVED"),
                            "amountRequestedCents" to AdxJsonValue.Num("15000"),
                            "requestedAtMillis" to AdxJsonValue.Num(reqDate.toString()),
                            "amountReceivedCents" to AdxJsonValue.Num("15000"),
                            "receivedAtMillis" to AdxJsonValue.Num(recDate.toString()),
                            "linkedFinancialEntryUuid" to AdxJsonValue.Str(linkedFinUuid)
                        ))
                    ))
                ),
                // Even if AUTOVEX exports the linked financial_entries mirror, anti-duplication MUST block a 2nd INCOME!
                "financial_entries" to listOf(
                    recordObj(linkedFinUuid, 7, recordVersion = 1L, dataFields = mapOf(
                        "description" to AdxJsonValue.Str("Espelho Reembolso KM"),
                        "type" to AdxJsonValue.Str("INCOME"),
                        "amountCents" to AdxJsonValue.Num("15000"),
                        "eventDateMillis" to AdxJsonValue.Num(recDate.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        val r4 = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg4, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, r4.overallStatus)
        assertEquals(1, r4.duplicateCount) // financial_entries mirror safely marked DUPLICATE

        val reimbRec = h.reimbDao.items["reimb_adx_$uuidTripWork"]!!
        assertEquals(ReimbursementStatus.RECEIVED, reimbRec.status)
        assertEquals(15_000L, reimbRec.amountReceivedCents)
        assertEquals("tx_km_reimb_$uuidTripWork", reimbRec.linkedCashFlowTransactionId)

        assertEquals(1, h.txDao.items.size)
        val tx = h.txDao.items["tx_km_reimb_$uuidTripWork"]!!
        assertEquals(TransactionType.INCOME, tx.type)
        assertEquals(TransactionStatus.SETTLED, tx.status)
        assertEquals(15_000L, tx.effectiveAmountCents)
        assertEquals(15_000L, tx.plannedAmountCents)
        assertEquals(recDate, tx.settlementDateMillis)
        assertEquals(reimbRec.id, tx.reimbursementId)
        assertEquals("$uuidTripWork:km_reimbursement", tx.externalRecordId)

        // Verify full metadata snapshot (requestedAtMillis, receivedAtMillis, linkedFinancialEntryUuid, kmRateConfigUuid) preserved in mapping
        val metaObj = AdxCanonicalJson.parseObject(h.receiverDao.mappings[uuidTripWork]!!.metadataJson)
        val snap = metaObj.objOrNull("_vexfin_km_reimbursement_snapshot")!!
        assertEquals(reqDate, snap.longOrNull("requested_at_millis"))
        assertEquals(recDate, snap.longOrNull("received_at_millis"))
        assertEquals(linkedFinUuid, snap.stringOrNull("linked_financial_entry_uuid"))
        assertEquals(uuidKmRate1, snap.stringOrNull("km_rate_config_uuid"))
        assertEquals(15_000L, snap.longOrNull("estimated_amount_cents"))
    }

    @Test
    fun test21_kmReimbursementPartialReceiptAndUpdateCorrectionWithoutDuplication() = runTest {
        val h = TestHarness()
        val tripDate = dateMillis(2026, Calendar.JULY, 12)
        val partialDate = dateMillis(2026, Calendar.JULY, 15)
        val correctedDate = dateMillis(2026, Calendar.JULY, 18)

        // 5) Partial receipt: R$ 60,00 received out of R$ 150,00 due
        val pkgPartial = buildAdxPackageBytes(
            packageId = "PKG-KM-PART-1",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-1",
            sourceCursorEnd = "chg-2",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Taos")))),
                "trip_entries" to listOf(
                    recordObj(uuidTripWork, 2, recordVersion = 1L, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("WORK"),
                        "distanceKm" to AdxJsonValue.Num("100"),
                        "eventDateMillis" to AdxJsonValue.Num(tripDate.toString()),
                        "kmReimbursement" to AdxJsonValue.Obj(linkedMapOf(
                            "appliedRatePerKmCents" to AdxJsonValue.Num("150"),
                            "estimatedAmountCents" to AdxJsonValue.Num("15000"),
                            "amountDueCents" to AdxJsonValue.Num("15000"),
                            "status" to AdxJsonValue.Str("PARTIALLY_RECEIVED"),
                            "amountRequestedCents" to AdxJsonValue.Num("15000"),
                            "amountReceivedCents" to AdxJsonValue.Num("6000"),
                            "receivedAtMillis" to AdxJsonValue.Num(partialDate.toString())
                        ))
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgPartial, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)

        val reimbPart = h.reimbDao.items["reimb_adx_$uuidTripWork"]!!
        assertEquals(ReimbursementStatus.PARTIALLY_RECEIVED, reimbPart.status)
        assertEquals(15_000L, reimbPart.amountDueCents)
        assertEquals(6_000L, reimbPart.amountReceivedCents)
        assertEquals(1, h.txDao.items.size)
        val txPart = h.txDao.items["tx_km_reimb_$uuidTripWork"]!!
        assertEquals(TransactionType.INCOME, txPart.type)
        assertEquals(TransactionStatus.PARTIALLY_SETTLED, txPart.status)
        assertEquals(15_000L, txPart.plannedAmountCents)
        assertEquals(6_000L, txPart.effectiveAmountCents) // ONLY the received partial value!

        // 6) Update/correction on SAME reimbursement (e.g. corrected to R$ 135,00 partial, then full R$ 150,00) -> STILL ONLY 1 TransactionEntity!
        val pkgCorrected = buildAdxPackageBytes(
            packageId = "PKG-KM-PART-2",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-3",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "trip_entries" to listOf(
                    recordObj(uuidTripWork, 3, recordVersion = 2L, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("WORK"),
                        "distanceKm" to AdxJsonValue.Num("100"),
                        "eventDateMillis" to AdxJsonValue.Num(tripDate.toString()),
                        "kmReimbursement" to AdxJsonValue.Obj(linkedMapOf(
                            "appliedRatePerKmCents" to AdxJsonValue.Num("150"),
                            "amountDueCents" to AdxJsonValue.Num("15000"),
                            "status" to AdxJsonValue.Str("PARTIALLY_RECEIVED"),
                            "amountRequestedCents" to AdxJsonValue.Num("15000"),
                            "amountReceivedCents" to AdxJsonValue.Num("13500"),
                            "receivedAtMillis" to AdxJsonValue.Num(correctedDate.toString())
                        ))
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgCorrected, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(1, h.txDao.items.size)
        assertEquals(13_500L, h.txDao.items["tx_km_reimb_$uuidTripWork"]!!.effectiveAmountCents)
        assertEquals(TransactionStatus.PARTIALLY_SETTLED, h.txDao.items["tx_km_reimb_$uuidTripWork"]!!.status)

        val pkgFinalFull = buildAdxPackageBytes(
            packageId = "PKG-KM-PART-3",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-4",
            sourceCursorEnd = "chg-4",
            entitiesByType = mapOf(
                "trip_entries" to listOf(
                    recordObj(uuidTripWork, 4, recordVersion = 3L, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("WORK"),
                        "distanceKm" to AdxJsonValue.Num("100"),
                        "eventDateMillis" to AdxJsonValue.Num(tripDate.toString()),
                        "kmReimbursement" to AdxJsonValue.Obj(linkedMapOf(
                            "appliedRatePerKmCents" to AdxJsonValue.Num("150"),
                            "amountDueCents" to AdxJsonValue.Num("15000"),
                            "status" to AdxJsonValue.Str("RECEIVED"),
                            "amountRequestedCents" to AdxJsonValue.Num("15000"),
                            "amountReceivedCents" to AdxJsonValue.Num("15000"),
                            "receivedAtMillis" to AdxJsonValue.Num(correctedDate.toString())
                        ))
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgFinalFull, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(1, h.txDao.items.size)
        assertEquals(15_000L, h.txDao.items["tx_km_reimb_$uuidTripWork"]!!.effectiveAmountCents)
        assertEquals(TransactionStatus.SETTLED, h.txDao.items["tx_km_reimb_$uuidTripWork"]!!.status)
        assertEquals(ReimbursementStatus.RECEIVED, h.reimbDao.items["reimb_adx_$uuidTripWork"]!!.status)
    }

    @Test
    fun test22_personalTripNeverGeneratesReimbursementEvenIfPayloadContainsReimbursementBlock() = runTest {
        val h = TestHarness()
        val tripDate = dateMillis(2026, Calendar.JULY, 20)

        // 7) PERSONAL trip MUST NEVER generate ReimbursementEntity or INCOME even if payload carries kmReimbursement
        val pkg = buildAdxPackageBytes(
            packageId = "PKG-KM-PERSONAL",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-1",
            sourceCursorEnd = "chg-2",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Argo")))),
                "trip_entries" to listOf(
                    recordObj(uuidTripPersonal, 2, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("PERSONAL"),
                        "distanceKm" to AdxJsonValue.Num("90"),
                        "eventDateMillis" to AdxJsonValue.Num(tripDate.toString()),
                        "kmReimbursement" to AdxJsonValue.Obj(linkedMapOf(
                            "appliedRatePerKmCents" to AdxJsonValue.Num("150"),
                            "amountDueCents" to AdxJsonValue.Num("13500"),
                            "status" to AdxJsonValue.Str("RECEIVED"),
                            "amountReceivedCents" to AdxJsonValue.Num("13500")
                        ))
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        val r = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, r.overallStatus)
        assertEquals(TripMode.PERSONAL, h.vehicleDao.events["ev_adx_$uuidTripPersonal"]!!.tripMode)
        assertTrue(h.reimbDao.items.isEmpty())
        assertTrue(h.txDao.items.isEmpty())
    }

    @Test
    fun test23_historicalKmRatePreservedAfterKmRateConfigChangesAndSeparatedFromTollReimbursement() = runTest {
        val h = TestHarness()
        val oldTripDate = dateMillis(2026, Calendar.JULY, 1)
        val newTripDate = dateMillis(2026, Calendar.JULY, 25)
        val uuidTripWorkNew = "55555555-5555-4555-8555-555555555501"
        val uuidKmRate2 = "55555555-5555-4555-8555-555555555502"

        // 8) Initial km_rate_configs = R$ 1,50/km -> old WORK trip uses 150c/km
        val pkg1 = buildAdxPackageBytes(
            packageId = "PKG-HIST-1",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-1",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Virtus")))),
                "km_rate_configs" to listOf(recordObj(uuidKmRate1, 2, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "ratePerKmCents" to AdxJsonValue.Num("150")))),
                "trip_entries" to listOf(
                    recordObj(uuidTripWork, 3, recordVersion = 1L, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("WORK"),
                        "distanceKm" to AdxJsonValue.Num("100"),
                        "kmRateConfigUuid" to AdxJsonValue.Str(uuidKmRate1),
                        "eventDateMillis" to AdxJsonValue.Num(oldTripDate.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg1, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(150L, h.reimbDao.items["reimb_adx_$uuidTripWork"]!!.ratePerKmCents)
        assertEquals(15_000L, h.reimbDao.items["reimb_adx_$uuidTripWork"]!!.amountDueCents)

        // Later km_rate_configs changes to R$ 2,20/km, old trip is updated to RECEIVED (without repeating rate),
        // AND a new WORK trip + a separate toll_reimbursement_history arrive
        val pkg2 = buildAdxPackageBytes(
            packageId = "PKG-HIST-2",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-4",
            sourceCursorEnd = "chg-7",
            entitiesByType = mapOf(
                "km_rate_configs" to listOf(recordObj(uuidKmRate2, 4, dataFields = mapOf("vehicleUuid" to AdxJsonValue.Str(uuidVeh1), "ratePerKmCents" to AdxJsonValue.Num("220")))),
                "trip_entries" to listOf(
                    // Old trip updated to RECEIVED without re-specifying rate -> MUST preserve historical 150c/km!
                    recordObj(uuidTripWork, 5, recordVersion = 2L, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("WORK"),
                        "distanceKm" to AdxJsonValue.Num("100"),
                        "eventDateMillis" to AdxJsonValue.Num(oldTripDate.toString()),
                        "kmReimbursement" to AdxJsonValue.Obj(linkedMapOf(
                            "status" to AdxJsonValue.Str("RECEIVED"),
                            "receivedAtMillis" to AdxJsonValue.Num(newTripDate.toString())
                        ))
                    )),
                    // Brand-new trip picks up new 220c/km rate from km_rate_configs
                    recordObj(uuidTripWorkNew, 6, recordVersion = 1L, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("WORK"),
                        "distanceKm" to AdxJsonValue.Num("50"),
                        "kmRateConfigUuid" to AdxJsonValue.Str(uuidKmRate2),
                        "eventDateMillis" to AdxJsonValue.Num(newTripDate.toString())
                    ))
                ),
                // Separate toll_reimbursement_history remains cleanly isolated from KM reimbursement
                "toll_reimbursement_history" to listOf(
                    recordObj(uuidReimb1, 7, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "amountCents" to AdxJsonValue.Num("1850"),
                        "status" to AdxJsonValue.Str("RECEIVED"),
                        "eventDateMillis" to AdxJsonValue.Num(newTripDate.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg2, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)

        // Old trip kept historical 150c/km and R$ 150,00 received!
        val oldReimb = h.reimbDao.items["reimb_adx_$uuidTripWork"]!!
        assertEquals(150L, oldReimb.ratePerKmCents)
        assertEquals(15_000L, oldReimb.amountDueCents)
        assertEquals(15_000L, oldReimb.amountReceivedCents)
        assertEquals(ReimbursementStatus.RECEIVED, oldReimb.status)

        // New trip got 220c/km (50 km * 220c = 11000c) in PENDING_DUE
        val newReimb = h.reimbDao.items["reimb_adx_$uuidTripWorkNew"]!!
        assertEquals(220L, newReimb.ratePerKmCents)
        assertEquals(11_000L, newReimb.amountDueCents)
        assertEquals(ReimbursementStatus.PENDING_DUE, newReimb.status)

        // KM reimbursement income and toll reimbursement income are strictly separate transactions
        assertEquals(2, h.txDao.items.size)
        assertEquals(15_000L, h.txDao.items["tx_km_reimb_$uuidTripWork"]!!.effectiveAmountCents)
        assertEquals(1_850L, h.txDao.items["tx_reimb_$uuidReimb1"]!!.effectiveAmountCents)
    }

    @Test
    fun test24_kmReimbursementClosedAndReconciledPeriodProtection() = runTest {
        val h = TestHarness()
        val openTripDate = dateMillis(2026, Calendar.AUGUST, 10)
        val closedRecDate = dateMillis(2026, Calendar.JANUARY, 15)

        // 10) Import initial WORK trip in open month August
        val pkg1 = buildAdxPackageBytes(
            packageId = "PKG-KM-LOCK-1",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-1",
            sourceCursorEnd = "chg-2",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(uuidVeh1, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Tracker")))),
                "trip_entries" to listOf(
                    recordObj(uuidTripWork, 2, recordVersion = 1L, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("WORK"),
                        "distanceKm" to AdxJsonValue.Num("100"),
                        "appliedRatePerKmCents" to AdxJsonValue.Num("150"),
                        "eventDateMillis" to AdxJsonValue.Num(openTripDate.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg1, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)

        // Close January (and keep August open) -> attempt to post receipt dated in CLOSED January MUST conflict!
        h.periodDao.upsert(FinancialPeriodEntity(CurrencyFormatter.formatMonthKey(closedRecDate), PeriodStatus.CLOSED))
        val pkgClosedReceipt = buildAdxPackageBytes(
            packageId = "PKG-KM-LOCK-2",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-3",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "trip_entries" to listOf(
                    recordObj(uuidTripWork, 3, recordVersion = 2L, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("WORK"),
                        "distanceKm" to AdxJsonValue.Num("100"),
                        "eventDateMillis" to AdxJsonValue.Num(openTripDate.toString()),
                        "kmReimbursement" to AdxJsonValue.Obj(linkedMapOf(
                            "status" to AdxJsonValue.Str("RECEIVED"),
                            "amountReceivedCents" to AdxJsonValue.Num("15000"),
                            "receivedAtMillis" to AdxJsonValue.Num(closedRecDate.toString())
                        ))
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        val rClosedRec = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgClosedReceipt, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, rClosedRec.overallStatus)
        assertEquals(1, rClosedRec.conflictCount)
        assertTrue(h.txDao.items.isEmpty())
        assertEquals(ReimbursementStatus.PENDING_DUE, h.reimbDao.items["reimb_adx_$uuidTripWork"]!!.status)

        // Now reconcile August itself -> updating the August trip MUST also conflict and preserve local state!
        h.periodDao.upsert(FinancialPeriodEntity(CurrencyFormatter.formatMonthKey(openTripDate), PeriodStatus.RECONCILED))
        val pkgReconciledTrip = buildAdxPackageBytes(
            packageId = "PKG-KM-LOCK-3",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-4",
            sourceCursorEnd = "chg-4",
            entitiesByType = mapOf(
                "trip_entries" to listOf(
                    recordObj(uuidTripWork, 4, recordVersion = 3L, dataFields = mapOf(
                        "vehicleUuid" to AdxJsonValue.Str(uuidVeh1),
                        "tripMode" to AdxJsonValue.Str("WORK"),
                        "distanceKm" to AdxJsonValue.Num("100"),
                        "eventDateMillis" to AdxJsonValue.Num(openTripDate.toString()),
                        "kmReimbursement" to AdxJsonValue.Obj(linkedMapOf(
                            "status" to AdxJsonValue.Str("RECEIVED"),
                            "amountReceivedCents" to AdxJsonValue.Num("15000"),
                            "receivedAtMillis" to AdxJsonValue.Num(openTripDate.toString())
                        ))
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        val rReconciled = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgReconciledTrip, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, rReconciled.overallStatus)
        assertEquals(1, rReconciled.conflictCount)
        assertEquals(2, h.receiverDao.conflicts.size)
        assertTrue(h.txDao.items.isEmpty())
    }

    // ============================================================================================
    // 27. AUTOVEX 2.0 Reimbursements: 8 KM + 6 Tolls recognized as Contas a Receber, zero cash flow impact,
    //     13 individual tolls preserved without duplication, and idempotent replay
    // ============================================================================================
    @Test
    fun test27_autovexReimbursements_8KmAnd6Tolls_rightsToReceiveWithZeroCashInflowAndIdempotency() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.APRIL, 10)

        fun uuid(prefix: Int, idx: Int): String =
            String.format(java.util.Locale.US, "%08d-0000-4000-8000-%012d", prefix, idx)

        val vehicleUuid = uuid(1, 1)

        // 8 WORK trips
        val tripUuids = (1..8).map { uuid(10, it) }
        val tripRecords = tripUuids.mapIndexed { i, tripUuid ->
            recordObj(tripUuid, (10 + i).toLong(), dataFields = mapOf(
                "vehicleUuid" to AdxJsonValue.Str(vehicleUuid),
                "tripMode" to AdxJsonValue.Str("WORK"),
                "distanceKm" to AdxJsonValue.Num("100.0"),
                "routeLabel" to AdxJsonValue.Str("Viagem Trabalho ${i + 1}"),
                "eventDateMillis" to AdxJsonValue.Num(dt.toString())
            ))
        }

        // 13 Tolls distributed across the first 6 trips: [2, 4, 2, 3, 1, 1]
        val tollsPerTrip = listOf(2, 4, 2, 3, 1, 1)
        val tollAmounts = listOf(1500L, 1200L, 1000L, 1000L, 1000L, 1000L, 2000L, 1500L, 800L, 900L, 1000L, 1300L, 2200L)
        val tollUuids = (1..13).map { uuid(20, it) }
        val tollRecords = tollUuids.mapIndexed { i, tollUuid ->
            recordObj(tollUuid, (20 + i).toLong(), dataFields = mapOf(
                "vehicleUuid" to AdxJsonValue.Str(vehicleUuid),
                "amountCents" to AdxJsonValue.Num(tollAmounts[i].toString()),
                "plazaName" to AdxJsonValue.Str("Pedágio ${i + 1}"),
                "eventDateMillis" to AdxJsonValue.Num(dt.toString())
            ))
        }

        // 8 KM Revenue Entries
        val revKmUuids = (1..8).map { uuid(30, it) }
        val revKmRecords = revKmUuids.mapIndexed { i, revUuid ->
            recordObj(revUuid, (40 + i).toLong(), dataFields = mapOf(
                "vehicleUuid" to AdxJsonValue.Str(vehicleUuid),
                "amountCents" to AdxJsonValue.Num("14500"),
                "description" to AdxJsonValue.Str("Reembolso KM Viagem ${i + 1}"),
                "status" to AdxJsonValue.Str("PENDING"),
                "eventDateMillis" to AdxJsonValue.Num(dt.toString())
            ))
        }

        // 6 Toll Revenue Entries (one per trip with tolls)
        var tollOffset = 0
        val revTollUuids = (1..6).map { uuid(50, it) }
        val revTollAmounts = mutableListOf<Long>()
        val revTollRecords = revTollUuids.mapIndexed { i, revUuid ->
            val count = tollsPerTrip[i]
            val tripTollSum = (tollOffset until tollOffset + count).sumOf { tollAmounts[it] }
            tollOffset += count
            revTollAmounts.add(tripTollSum)
            recordObj(revUuid, (50 + i).toLong(), dataFields = mapOf(
                "vehicleUuid" to AdxJsonValue.Str(vehicleUuid),
                "amountCents" to AdxJsonValue.Num(tripTollSum.toString()),
                "description" to AdxJsonValue.Str("Reembolso Pedágios Viagem ${i + 1}"),
                "status" to AdxJsonValue.Str("PENDING"),
                "eventDateMillis" to AdxJsonValue.Num(dt.toString())
            ))
        }

        // Build links
        val links = mutableListOf<AdxJsonValue.Obj>()
        var linkCounter = 1

        fun addLink(srcType: String, srcUuid: String, tgtType: String, tgtUuid: String, rel: String) {
            links.add(AdxJsonValue.Obj(linkedMapOf(
                "linkUuid" to AdxJsonValue.Str(uuid(90, linkCounter++)),
                "sourceEntityType" to AdxJsonValue.Str(srcType),
                "sourceSyncUuid" to AdxJsonValue.Str(srcUuid),
                "targetEntityType" to AdxJsonValue.Str(tgtType),
                "targetSyncUuid" to AdxJsonValue.Str(tgtUuid),
                "relationType" to AdxJsonValue.Str(rel)
            )))
        }

        // 8 KM links: trip -> rev (km_reimbursement_revenue) & rev -> trip (derived_from_trip)
        tripUuids.forEachIndexed { i, tripUuid ->
            addLink("trip_entries", tripUuid, "revenue_entries", revKmUuids[i], "KM_REIMBURSEMENT_REVENUE")
            addLink("revenue_entries", revKmUuids[i], "trip_entries", tripUuid, "DERIVED_FROM_TRIP")
            addLink("trip_entries", tripUuid, "vehicles", vehicleUuid, "BELONGS_TO_VEHICLE")
            addLink("revenue_entries", revKmUuids[i], "vehicles", vehicleUuid, "BELONGS_TO_VEHICLE")
        }

        // 13 Toll links: toll -> trip (associated_with_trip)
        var tollIdx = 0
        tollsPerTrip.forEachIndexed { tripIdx, count ->
            val tripUuid = tripUuids[tripIdx]
            repeat(count) {
                val tollUuid = tollUuids[tollIdx++]
                addLink("toll_entries", tollUuid, "trip_entries", tripUuid, "ASSOCIATED_WITH_TRIP")
                addLink("toll_entries", tollUuid, "vehicles", vehicleUuid, "BELONGS_TO_VEHICLE")
            }
        }

        // 6 Toll Revenue links: rev -> trip (derived_from_trip)
        revTollUuids.forEachIndexed { i, revUuid ->
            val tripUuid = tripUuids[i]
            addLink("revenue_entries", revUuid, "trip_entries", tripUuid, "DERIVED_FROM_TRIP")
            addLink("revenue_entries", revUuid, "vehicles", vehicleUuid, "BELONGS_TO_VEHICLE")
        }

        val pkgBytes = buildAdxPackageBytes(
            packageId = "PKG-AUTOVEX-FULL-REIMB",
            syncType = AdxSyncType.FULL,
            entitiesByType = mapOf(
                "vehicles" to listOf(
                    recordObj(vehicleUuid, 1, dataFields = mapOf(
                        "name" to AdxJsonValue.Str("Tracker Premier"),
                        "plate" to AdxJsonValue.Str("ABC1D23"),
                        "ratePerKmCents" to AdxJsonValue.Num("145")
                    ))
                ),
                "toll_entries" to tollRecords,
                "trip_entries" to tripRecords,
                "revenue_entries" to revKmRecords + revTollRecords
            ),
            links = links,
            signerKeyPair = h.senderKeyPair
        )

        val parsed = (AdxPackageReader.readAndValidateBytes(pkgBytes, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg
        val receipt = h.engine.processPackage(parsed, dryRun = false)

        assertEquals(AdxReceiptStatusV1.ACCEPTED, receipt.overallStatus)

        // 1. All 14 revenue entries are accepted
        val revConfirmations = receipt.itemConfirmations.filter { it.entityType == "revenue_entries" }
        assertEquals(14, revConfirmations.size)
        assertTrue(revConfirmations.all { it.outcome == AdxReceiptItemOutcomeV1.ACCEPTED })

        // 2. Exactly 14 reimbursements exist in database (8 KM + 6 Tolls)
        assertEquals(14, h.reimbDao.items.size)
        val kmReimbs = h.reimbDao.items.values.filter { it.distanceKm > 0.0 }
        val tollReimbs = h.reimbDao.items.values.filter { it.distanceKm == 0.0 }
        assertEquals("Devem existir exatamente 8 reembolsos de KM", 8, kmReimbs.size)
        assertEquals("Devem existir exatamente 6 reembolsos de Pedágio", 6, tollReimbs.size)

        // 3. All 14 reimbursements are rights to receive without received amount
        kmReimbs.forEach { reimb ->
            assertEquals(ReimbursementStatus.PENDING_DUE, reimb.status)
            assertEquals(14500L, reimb.amountDueCents)
            assertEquals(0L, reimb.amountReceivedCents)
            assertNull(reimb.linkedCashFlowTransactionId)
        }
        tollReimbs.forEachIndexed { i, reimb ->
            assertEquals(ReimbursementStatus.PENDING_DUE, reimb.status)
            assertEquals(revTollAmounts[i], reimb.amountDueCents)
            assertEquals(0L, reimb.amountReceivedCents)
            assertNull(reimb.linkedCashFlowTransactionId)
        }

        // 4. 13 individual tolls are preserved without duplication
        val tollEvents = h.vehicleDao.events.values.filter { it.costType == VehicleCostType.TOLL }
        assertEquals(13, tollEvents.size)

        // 5. Zero cash flow income created (no effective amount on unpaid receivables)
        val incomeTxs = h.txDao.items.values.filter { it.type == TransactionType.INCOME }
        assertEquals(0, incomeTxs.size)
        val expenseTxs = h.txDao.items.values.filter { it.type == TransactionType.EXPENSE }
        assertEquals(13, expenseTxs.size) // Only original toll expenses at plazas

        // 6. Idempotency on package replay
        val receipt2 = h.engine.processPackage(parsed, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, receipt2.overallStatus)
        assertEquals(14, h.reimbDao.items.size)
        assertEquals(13, h.txDao.items.size)
    }

    // ============================================================================================
    // 28. Revenue Payments lifecycle: Partial & full settlement via revenue_payments updates
    //     ReimbursementEntity and maintains single linked TransactionEntity (CAT_INC_REIMB)
    // ============================================================================================
    @Test
    fun test28_revenuePayments_partialAndFullLifecycle_singleLinkedTransaction() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.APRIL, 15)

        fun uuid(prefix: Int, idx: Int): String =
            String.format(java.util.Locale.US, "%08d-0000-4000-8000-%012d", prefix, idx)

        val vehUuid = uuid(1, 1)
        val tripUuid = uuid(10, 1)
        val revKmUuid = uuid(30, 1)
        val pay1Uuid = uuid(60, 1)
        val pay2Uuid = uuid(60, 2)

        // Step 1: Ingest KM Revenue Entry (due = 10000c)
        val initialPkg = buildAdxPackageBytes(
            packageId = "PKG-PAY-TEST-01",
            syncType = AdxSyncType.FULL,
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Onix"), "plate" to AdxJsonValue.Str("XYZ1234")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, dataFields = mapOf(
                    "vehicleUuid" to AdxJsonValue.Str(vehUuid),
                    "tripMode" to AdxJsonValue.Str("WORK"),
                    "distanceKm" to AdxJsonValue.Num("100.0"),
                    "routeLabel" to AdxJsonValue.Str("Viagem SP-Campinas"),
                    "eventDateMillis" to AdxJsonValue.Num(dt.toString())
                ))),
                "revenue_entries" to listOf(recordObj(revKmUuid, 3, dataFields = mapOf(
                    "vehicleUuid" to AdxJsonValue.Str(vehUuid),
                    "amountCents" to AdxJsonValue.Num("10000"),
                    "description" to AdxJsonValue.Str("Reembolso KM SP-Campinas"),
                    "status" to AdxJsonValue.Str("PENDING"),
                    "eventDateMillis" to AdxJsonValue.Num(dt.toString())
                )))
            ),
            links = listOf(
                AdxJsonValue.Obj(linkedMapOf(
                    "linkUuid" to AdxJsonValue.Str(uuid(90, 1)),
                    "sourceEntityType" to AdxJsonValue.Str("trip_entries"),
                    "sourceSyncUuid" to AdxJsonValue.Str(tripUuid),
                    "targetEntityType" to AdxJsonValue.Str("revenue_entries"),
                    "targetSyncUuid" to AdxJsonValue.Str(revKmUuid),
                    "relationType" to AdxJsonValue.Str("KM_REIMBURSEMENT_REVENUE")
                )),
                AdxJsonValue.Obj(linkedMapOf(
                    "linkUuid" to AdxJsonValue.Str(uuid(90, 2)),
                    "sourceEntityType" to AdxJsonValue.Str("revenue_entries"),
                    "sourceSyncUuid" to AdxJsonValue.Str(revKmUuid),
                    "targetEntityType" to AdxJsonValue.Str("trip_entries"),
                    "targetSyncUuid" to AdxJsonValue.Str(tripUuid),
                    "relationType" to AdxJsonValue.Str("DERIVED_FROM_TRIP")
                ))
            ),
            signerKeyPair = h.senderKeyPair
        )

        val rInit = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(initialPkg, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, rInit.overallStatus)
        val reimbInit = h.reimbDao.items.values.first()
        assertEquals(ReimbursementStatus.PENDING_DUE, reimbInit.status)
        assertEquals(0L, reimbInit.amountReceivedCents)
        assertEquals(10000L, reimbInit.amountDueCents)
        assertNull(reimbInit.linkedCashFlowTransactionId)
        assertTrue(h.txDao.items.isEmpty())

        // Step 2: Incremental package with partial payment (4000c)
        val partialPkg = buildAdxPackageBytes(
            packageId = "PKG-PAY-TEST-02",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-3",
            sourceCursorEnd = "chg-4",
            entitiesByType = mapOf(
                "revenue_payments" to listOf(recordObj(pay1Uuid, 4, dataFields = mapOf(
                    "revenueEntryUuid" to AdxJsonValue.Str(revKmUuid),
                    "amountCents" to AdxJsonValue.Num("4000"),
                    "eventDateMillis" to AdxJsonValue.Num(dt.toString())
                )))
            ),
            signerKeyPair = h.senderKeyPair
        )
        val rPartial = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(partialPkg, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, rPartial.overallStatus)

        val reimbPartial = h.reimbDao.items[reimbInit.id]!!
        assertEquals(ReimbursementStatus.PARTIALLY_RECEIVED, reimbPartial.status)
        assertEquals(4000L, reimbPartial.amountReceivedCents)
        assertEquals(10000L, reimbPartial.amountDueCents)
        assertNotNull(reimbPartial.linkedCashFlowTransactionId)

        assertEquals(1, h.txDao.items.size)
        val txPartial = h.txDao.items[reimbPartial.linkedCashFlowTransactionId!!]!!
        assertEquals(TransactionType.INCOME, txPartial.type)
        assertEquals("cat_inc_reimb", txPartial.categoryId)
        assertEquals(4000L, txPartial.effectiveAmountCents)
        assertEquals(4000L, txPartial.plannedAmountCents)
        assertEquals(TransactionStatus.SETTLED, txPartial.status)
        assertEquals(reimbInit.id, txPartial.reimbursementId)

        // Step 3: Incremental package with second payment completing settlement (6000c)
        val fullPkg = buildAdxPackageBytes(
            packageId = "PKG-PAY-TEST-03",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-4",
            sourceCursorEnd = "chg-5",
            entitiesByType = mapOf(
                "revenue_payments" to listOf(recordObj(pay2Uuid, 5, dataFields = mapOf(
                    "revenueEntryUuid" to AdxJsonValue.Str(revKmUuid),
                    "amountCents" to AdxJsonValue.Num("6000"),
                    "eventDateMillis" to AdxJsonValue.Num(dt.toString())
                )))
            ),
            signerKeyPair = h.senderKeyPair
        )
        val rFull = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(fullPkg, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, rFull.overallStatus)

        val reimbFull = h.reimbDao.items[reimbInit.id]!!
        assertEquals(ReimbursementStatus.RECEIVED, reimbFull.status)
        assertEquals(10000L, reimbFull.amountReceivedCents)
        assertEquals(10000L, reimbFull.amountDueCents)

        // Verify each partial payment is preserved as its own individual receipt transaction (4000c + 6000c = 10000c)
        assertEquals(2, h.txDao.items.size)
        val tx1Preserved = h.txDao.items[txPartial.id]!!
        val tx2Full = h.txDao.items[reimbFull.linkedCashFlowTransactionId!!]!!
        assertEquals(4000L, tx1Preserved.effectiveAmountCents)
        assertEquals(6000L, tx2Full.effectiveAmountCents)
        assertEquals(10000L, h.txDao.items.values.sumOf { it.effectiveAmountCents })
        assertEquals(TransactionStatus.SETTLED, tx2Full.status)
    }

    // ============================================================================================
    // 29. Closed Period Protection: Revenue entries dated in closed period yield CONFLICT
    // ============================================================================================
    @Test
    fun test29_closedPeriodProtection_blocksRevenueEntriesInClosedPeriod() = runTest {
        val h = TestHarness()
        val closedDt = dateMillis(2026, Calendar.MAY, 10)
        h.periodDao.upsert(FinancialPeriodEntity(CurrencyFormatter.formatMonthKey(closedDt), PeriodStatus.CLOSED))

        fun uuid(prefix: Int, idx: Int): String =
            String.format(java.util.Locale.US, "%08d-0000-4000-8000-%012d", prefix, idx)

        val vehUuid = uuid(1, 1)
        val revUuid = uuid(30, 1)

        val pkgBytes = buildAdxPackageBytes(
            packageId = "PKG-CLOSED-REV-01",
            syncType = AdxSyncType.FULL,
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Gol"), "plate" to AdxJsonValue.Str("ABC1234")))),
                "revenue_entries" to listOf(recordObj(revUuid, 2, dataFields = mapOf(
                    "vehicleUuid" to AdxJsonValue.Str(vehUuid),
                    "amountCents" to AdxJsonValue.Num("8500"),
                    "status" to AdxJsonValue.Str("PENDING"),
                    "eventDateMillis" to AdxJsonValue.Num(closedDt.toString())
                )))
            ),
            signerKeyPair = h.senderKeyPair
        )

        val parsed = (AdxPackageReader.readAndValidateBytes(pkgBytes, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg
        val receipt = h.engine.processPackage(parsed, dryRun = false)

        assertEquals(AdxReceiptStatusV1.PARTIAL_ACK, receipt.overallStatus)
        assertEquals(1, receipt.conflictCount)
        assertEquals(1, h.receiverDao.conflicts.size)
        assertTrue(h.reimbDao.items.isEmpty())
        assertTrue(h.txDao.items.isEmpty())
    }

    // ============================================================================================
    // 30. AUTOVEX Pattern: Omitted header monetary values on KM (USES_KM_RATE_CONFIG = R$ 0,99/km)
    //     and Toll (13 tolls grouped [2,4,2,3,1,1]) revenue_entries; Dry-Run non-mutating + Commit
    //     creates 14 receivables with zero cash inflow / zero bank balance increase + idempotency
    // ============================================================================================
    @Test
    fun test30_autovexPattern_omittedRevenueAmounts_kmRateConfig099AndTolls_zeroCashInflowAndIdempotent() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.MAY, 12)
        val initialBankBalance = 500_000L
        h.accountDao.upsert(
            AccountEntity(
                id = "acc_checking_main",
                name = "Conta Principal",
                institution = "Banco Teste",
                type = AccountType.CHECKING,
                initialBalanceCents = initialBankBalance
            )
        )

        fun uuid(prefix: Int, idx: Int): String =
            String.format(java.util.Locale.US, "%08d-1111-4111-8111-%012d", prefix, idx)

        val vehicleUuid = uuid(1, 1)
        val kmRateConfigUuid = uuid(2, 1)

        // 8 WORK trips + 5 PERSONAL trips (13 trips total matching real AUTOVEX pattern)
        val workTripUuids = (1..8).map { uuid(10, it) }
        val workDistancesKm = listOf(100.0, 50.0, 80.0, 120.0, 40.0, 60.0, 25.5, 10.0)
        // Historical rate is R$ 0,99/km (99 cents) — rounded per FinancialRulesEngine (25.5 * 99 = 2524.5 -> 2525c)
        val expectedKmDueCents = workDistancesKm.map {
            FinancialRulesEngine.calculateReimbursementDueCents(TripMode.WORK, it, 99L)
        }

        val personalTripUuids = (9..13).map { uuid(10, it) }

        val tripRecords = workTripUuids.mapIndexed { i, tripUuid ->
            // Omit kmRateConfigUuid and rate inside trip payload so resolution MUST follow USES_KM_RATE_CONFIG link
            recordObj(tripUuid, (10 + i).toLong(), dataFields = mapOf(
                "vehicle_uuid" to AdxJsonValue.Str(vehicleUuid),
                "trip_mode" to AdxJsonValue.Str("WORK"),
                "distance_km" to AdxJsonValue.Num(workDistancesKm[i].toString()),
                "route_label" to AdxJsonValue.Str("Viagem Trabalho #${i + 1}"),
                "event_date_millis" to AdxJsonValue.Num(dt.toString())
            ))
        } + personalTripUuids.mapIndexed { i, tripUuid ->
            recordObj(tripUuid, (18 + i).toLong(), dataFields = mapOf(
                "vehicle_uuid" to AdxJsonValue.Str(vehicleUuid),
                "trip_mode" to AdxJsonValue.Str("PERSONAL"),
                "distance_km" to AdxJsonValue.Num("35.0"),
                "route_label" to AdxJsonValue.Str("Deslocamento Pessoal #${i + 1}"),
                "event_date_millis" to AdxJsonValue.Num(dt.toString())
            ))
        }

        // 13 individual toll_entries distributed across first 6 WORK trips: [2, 4, 2, 3, 1, 1]
        val tollsPerTrip = listOf(2, 4, 2, 3, 1, 1)
        val tollAmounts = listOf(1450L, 1200L, 950L, 1100L, 850L, 1000L, 2100L, 1500L, 790L, 910L, 1050L, 1300L, 2400L)
        val tollUuids = (1..13).map { uuid(20, it) }
        val tollRecords = tollUuids.mapIndexed { i, tollUuid ->
            recordObj(tollUuid, (30 + i).toLong(), dataFields = mapOf(
                "vehicle_uuid" to AdxJsonValue.Str(vehicleUuid),
                "toll_cost" to AdxJsonValue.Num(String.format(java.util.Locale.US, "%.2f", tollAmounts[i] / 100.0)),
                "plazaName" to AdxJsonValue.Str("Praça Pedágio ${i + 1}"),
                "event_date_millis" to AdxJsonValue.Num(dt.toString())
            ))
        }

        // 8 KM revenue_entries with OMITTED header monetary amounts
        val revKmUuids = (1..8).map { uuid(30, it) }
        val revKmRecords = revKmUuids.mapIndexed { i, revUuid ->
            recordObj(revUuid, (50 + i).toLong(), dataFields = mapOf(
                "vehicle_uuid" to AdxJsonValue.Str(vehicleUuid),
                "description" to AdxJsonValue.Str("Reembolso KM Viagem #${i + 1}"),
                "status" to AdxJsonValue.Str("PENDING_DUE"),
                "event_date_millis" to AdxJsonValue.Num(dt.toString())
            ))
        }

        // 6 Toll revenue_entries with OMITTED header monetary amounts
        var tollOffset = 0
        val revTollUuids = (1..6).map { uuid(50, it) }
        val expectedTollDueCents = mutableListOf<Long>()
        val revTollRecords = revTollUuids.mapIndexed { i, revUuid ->
            val count = tollsPerTrip[i]
            val sumCents = (tollOffset until tollOffset + count).sumOf { tollAmounts[it] }
            tollOffset += count
            expectedTollDueCents.add(sumCents)
            recordObj(revUuid, (60 + i).toLong(), dataFields = mapOf(
                "vehicle_uuid" to AdxJsonValue.Str(vehicleUuid),
                "description" to AdxJsonValue.Str("Reembolso Pedágios Viagem #${i + 1}"),
                "status" to AdxJsonValue.Str("PENDING_DUE"),
                "event_date_millis" to AdxJsonValue.Num(dt.toString())
            ))
        }

        // Build relationships using AUTOVEX format (fromEntityType / fromSyncUuid / relation / toEntityType / toSyncUuid)
        val links = mutableListOf<AdxJsonValue.Obj>()
        var linkSeq = 1
        fun addLink(fromType: String, fromUuid: String, relation: String, toType: String, toUuid: String) {
            links.add(
                AdxJsonValue.Obj(
                    linkedMapOf(
                        "linkUuid" to AdxJsonValue.Str(uuid(90, linkSeq++)),
                        "fromEntityType" to AdxJsonValue.Str(fromType),
                        "fromSyncUuid" to AdxJsonValue.Str(fromUuid),
                        "relation" to AdxJsonValue.Str(relation),
                        "toEntityType" to AdxJsonValue.Str(toType),
                        "toSyncUuid" to AdxJsonValue.Str(toUuid)
                    )
                )
            )
        }

        (workTripUuids + personalTripUuids).forEach { tripUuid ->
            addLink("trip_entries", tripUuid, "uses_km_rate_config", "km_rate_configs", kmRateConfigUuid)
            addLink("trip_entries", tripUuid, "belongs_to_vehicle", "vehicles", vehicleUuid)
        }
        workTripUuids.forEachIndexed { i, tripUuid ->
            addLink("trip_entries", tripUuid, "km_reimbursement_revenue", "revenue_entries", revKmUuids[i])
            addLink("revenue_entries", revKmUuids[i], "derived_from_trip", "trip_entries", tripUuid)
            addLink("revenue_entries", revKmUuids[i], "belongs_to_vehicle", "vehicles", vehicleUuid)
        }
        var tollIdx = 0
        tollsPerTrip.forEachIndexed { tripIdx, count ->
            val tripUuid = workTripUuids[tripIdx]
            repeat(count) {
                val tollUuid = tollUuids[tollIdx++]
                addLink("toll_entries", tollUuid, "associated_with_trip", "trip_entries", tripUuid)
                addLink("toll_entries", tollUuid, "belongs_to_vehicle", "vehicles", vehicleUuid)
            }
        }
        revTollUuids.forEachIndexed { i, revUuid ->
            addLink("revenue_entries", revUuid, "derived_from_trip", "trip_entries", workTripUuids[i])
            addLink("revenue_entries", revUuid, "belongs_to_vehicle", "vehicles", vehicleUuid)
        }

        val pkgBytes = buildAdxPackageBytes(
            packageId = "PKG-AUTOVEX-REAL-PATTERN-01",
            syncType = AdxSyncType.FULL,
            entitiesByType = mapOf(
                "vehicles" to listOf(
                    recordObj(vehicleUuid, 1, dataFields = mapOf(
                        "name" to AdxJsonValue.Str("Onix LTZ"),
                        "plate" to AdxJsonValue.Str("BRA2E19"),
                        // Intentionally different vehicle default rate (1.45) to verify historical 0.99 config wins
                        "ratePerKmCents" to AdxJsonValue.Num("145")
                    ))
                ),
                "km_rate_configs" to listOf(
                    recordObj(kmRateConfigUuid, 2, dataFields = mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehicleUuid),
                        "rate_per_km" to AdxJsonValue.Num("0.99"),
                        "event_date_millis" to AdxJsonValue.Num(dt.toString())
                    ))
                ),
                "trip_entries" to tripRecords,
                "toll_entries" to tollRecords,
                "revenue_entries" to revKmRecords + revTollRecords
            ),
            links = links,
            signerKeyPair = h.senderKeyPair
        )

        // 1. Dry-Run MUST pass with 0 rejections and ZERO mutations
        val preview = h.engine.inspectAndDryRun("autovex_full_omitted.adx", pkgBytes)
        assertTrue(preview.fatalErrors.isEmpty())
        assertTrue(preview.canConfirmImport)
        val dryReceipt = preview.dryRunReceipt!!
        assertEquals(AdxReceiptStatusV1.ACCEPTED, dryReceipt.overallStatus)
        assertEquals(0, dryReceipt.rejectedCount)
        assertEquals(0, dryReceipt.conflictCount)
        assertTrue(h.reimbDao.items.isEmpty())
        assertTrue(h.txDao.items.isEmpty())
        assertTrue(h.vehicleDao.events.isEmpty())

        // 2. Explicit commit
        val commitReceipt = h.engine.processPackage(preview.parsedPackage!!, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, commitReceipt.overallStatus)
        assertEquals(0, commitReceipt.rejectedCount)
        assertEquals(0, commitReceipt.conflictCount)

        val revConfirmations = commitReceipt.itemConfirmations.filter { it.entityType == "revenue_entries" }
        assertEquals(14, revConfirmations.size)
        assertTrue(revConfirmations.all { it.outcome == AdxReceiptItemOutcomeV1.ACCEPTED })

        // Exactly 14 receivables created (8 KM + 6 Tolls), 0 for PERSONAL trips
        assertEquals(14, h.reimbDao.items.size)
        revKmUuids.forEachIndexed { i, revUuid ->
            val mapped = h.receiverDao.mappings[revUuid]!!
            assertEquals("reimbursements", mapped.localTable)
            val reimb = h.reimbDao.items[mapped.localEntityId]!!
            assertEquals(99L, reimb.ratePerKmCents)
            assertEquals(workDistancesKm[i], reimb.distanceKm, 0.001)
            assertEquals(expectedKmDueCents[i], reimb.amountDueCents)
            assertEquals(0L, reimb.amountReceivedCents)
            assertEquals(ReimbursementStatus.PENDING_DUE, reimb.status)
            assertNull(reimb.linkedCashFlowTransactionId)
        }
        revTollUuids.forEachIndexed { i, revUuid ->
            val mapped = h.receiverDao.mappings[revUuid]!!
            assertEquals("reimbursements", mapped.localTable)
            val reimb = h.reimbDao.items[mapped.localEntityId]!!
            assertEquals(0.0, reimb.distanceKm, 0.0)
            assertEquals(expectedTollDueCents[i], reimb.amountDueCents)
            assertEquals(0L, reimb.amountReceivedCents)
            assertEquals(ReimbursementStatus.PENDING_DUE, reimb.status)
            assertNull(reimb.linkedCashFlowTransactionId)
        }

        // 13 individual toll events preserved without duplication; ZERO income transactions
        assertEquals(13, h.vehicleDao.events.values.count { it.costType == VehicleCostType.TOLL })
        assertEquals(13, h.vehicleDao.events.values.count { it.costType == VehicleCostType.TRIP })
        assertEquals(0, h.txDao.items.values.count { it.type == TransactionType.INCOME })
        assertEquals(13, h.txDao.items.values.count { it.type == TransactionType.EXPENSE })

        // Bank balance reflects ONLY actual settled toll expenses (ZERO income from unpaid receivables)
        val summary = FinancialRulesEngine.computeDashboardSummary(
            accounts = h.accountDao.items.values.toList(),
            categories = emptyList(),
            transactions = h.txDao.items.values.toList(),
            vehicleEvents = h.vehicleDao.events.values.toList(),
            reimbursements = h.reimbDao.items.values.toList(),
            filter = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = dt)
        )
        assertEquals(0L, summary.periodIncomeEffectiveCents)
        assertEquals(0L, summary.reimbursementInflowsEffectiveCents)
        assertEquals(initialBankBalance - tollAmounts.sum(), summary.totalAvailableBalanceCents)
        assertEquals(expectedKmDueCents.sum() + expectedTollDueCents.sum(), summary.reimbursementsPendingDueCents)

        // 3. Replay idempotency
        val replayReceipt = h.engine.processPackage(preview.parsedPackage, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, replayReceipt.overallStatus)
        assertEquals(14, h.reimbDao.items.size)
        assertEquals(13, h.txDao.items.size)
    }

    // ============================================================================================
    // 31. Validation Matrix: snake_case monetary aliases, generic empty/negative rejections,
    //     and blank optional UUIDs accepted vs invalid non-blank UUIDs rejected
    // ============================================================================================
    @Test
    fun test31_monetaryAliases_emptyGenericRejection_negativeValues_andBlankOptionalUuids() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.MAY, 15)

        fun uuid(prefix: Int, idx: Int): String =
            String.format(java.util.Locale.US, "%08d-2222-4222-8222-%012d", prefix, idx)

        val vehUuid = uuid(1, 1)
        val revSnakeCentsUuid = uuid(30, 1)
        val revSnakeBrlUuid = uuid(30, 2)
        val revEmptyGenericUuid = uuid(30, 3)
        val revNegativeUuid = uuid(30, 4)
        val revBadFkUuid = uuid(30, 5)
        val kmConfigNegUuid = uuid(2, 9)
        val tripBlankOptionalFkUuid = uuid(10, 1)

        val pkgBytes = buildAdxPackageBytes(
            packageId = "PKG-VALIDATION-MATRIX-01",
            syncType = AdxSyncType.FULL,
            entitiesByType = mapOf(
                "vehicles" to listOf(
                    recordObj(vehUuid, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Polo"), "plate" to AdxJsonValue.Str("VAL1234")))
                ),
                "km_rate_configs" to listOf(
                    recordObj(kmConfigNegUuid, 2, dataFields = mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "rate_per_km_cents" to AdxJsonValue.Num("-50"),
                        "event_date_millis" to AdxJsonValue.Num(dt.toString())
                    ))
                ),
                "trip_entries" to listOf(
                    recordObj(tripBlankOptionalFkUuid, 3, dataFields = mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_mode" to AdxJsonValue.Str("WORK"),
                        "distance_km" to AdxJsonValue.Num("20.0"),
                        "km_rate_config_uuid" to AdxJsonValue.Str(""),
                        "linked_financial_entry_uuid" to AdxJsonValue.Str(""),
                        "event_date_millis" to AdxJsonValue.Num(dt.toString())
                    ))
                ),
                "revenue_entries" to listOf(
                    recordObj(revSnakeCentsUuid, 4, dataFields = mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "expected_amount_cents" to AdxJsonValue.Num("7500"),
                        "description" to AdxJsonValue.Str("Frete Extra Snake Cents"),
                        "event_date_millis" to AdxJsonValue.Num(dt.toString())
                    )),
                    recordObj(revSnakeBrlUuid, 5, dataFields = mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "total_amount_brl" to AdxJsonValue.Str("42.50"),
                        "description" to AdxJsonValue.Str("Frete Extra Snake BRL"),
                        "event_date_millis" to AdxJsonValue.Num(dt.toString())
                    )),
                    recordObj(revEmptyGenericUuid, 6, dataFields = mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "description" to AdxJsonValue.Str("Receita Genérica Sem Valor"),
                        "event_date_millis" to AdxJsonValue.Num(dt.toString())
                    )),
                    recordObj(revNegativeUuid, 7, dataFields = mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "amount_due_cents" to AdxJsonValue.Num("-100"),
                        "description" to AdxJsonValue.Str("Receita Negativa"),
                        "event_date_millis" to AdxJsonValue.Num(dt.toString())
                    )),
                    recordObj(revBadFkUuid, 8, dataFields = mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_entry_uuid" to AdxJsonValue.Str("not-a-valid-uuid"),
                        "amount_cents" to AdxJsonValue.Num("1000"),
                        "event_date_millis" to AdxJsonValue.Num(dt.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )

        val parsed = (AdxPackageReader.readAndValidateBytes(pkgBytes, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg
        val receipt = h.engine.processPackage(parsed, dryRun = false)
        assertEquals(AdxReceiptStatusV1.PARTIAL_ACK, receipt.overallStatus)

        val byUuid = receipt.itemConfirmations.associateBy { it.syncUuid }
        assertEquals(AdxReceiptItemOutcomeV1.ACCEPTED, byUuid[tripBlankOptionalFkUuid]?.outcome)
        assertEquals(AdxReceiptItemOutcomeV1.ACCEPTED, byUuid[revSnakeCentsUuid]?.outcome)
        assertEquals(AdxReceiptItemOutcomeV1.ACCEPTED, byUuid[revSnakeBrlUuid]?.outcome)
        assertEquals(AdxReceiptItemOutcomeV1.REJECTED, byUuid[kmConfigNegUuid]?.outcome)
        assertEquals(AdxReceiptItemOutcomeV1.REJECTED, byUuid[revEmptyGenericUuid]?.outcome)
        assertEquals(AdxReceiptItemOutcomeV1.REJECTED, byUuid[revNegativeUuid]?.outcome)
        assertEquals(AdxReceiptItemOutcomeV1.REJECTED, byUuid[revBadFkUuid]?.outcome)

        val txSnakeCents = h.txDao.items[byUuid[revSnakeCentsUuid]!!.localEntityId!!]!!
        assertEquals(7500L, txSnakeCents.plannedAmountCents)
        assertEquals(0L, txSnakeCents.effectiveAmountCents)
        assertEquals(TransactionStatus.PLANNED, txSnakeCents.status)

        val txSnakeBrl = h.txDao.items[byUuid[revSnakeBrlUuid]!!.localEntityId!!]!!
        assertEquals(4250L, txSnakeBrl.plannedAmountCents)
    }

    // ============================================================================================
    // 32. Permanent Future Lifecycle Rule: Fresh UUIDs across INCREMENTAL packages (without
    //     resending links.json) transition PENDING_DUE -> REQUESTED -> PARTIALLY_RECEIVED ->
    //     RECEIVED without duplication + CLOSED period protection blocks changes
    // ============================================================================================
    @Test
    fun test32_futureRecordsPermanentLifecycle_incrementalStateTransitionsAndClosedPeriodGuard() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.JUNE, 10)
        val closedDt = dateMillis(2026, Calendar.MARCH, 5)
        h.periodDao.upsert(FinancialPeriodEntity(CurrencyFormatter.formatMonthKey(closedDt), PeriodStatus.CLOSED))
        h.accountDao.upsert(
            AccountEntity(
                id = "acc_checking_main",
                name = "Conta Principal",
                institution = "Banco Teste",
                type = AccountType.CHECKING,
                initialBalanceCents = 200_000L
            )
        )

        fun uuid(prefix: Int, idx: Int): String =
            String.format(java.util.Locale.US, "%08d-3333-4333-8333-%012d", prefix, idx)

        val vehUuid = uuid(1, 1)
        val cfgUuid = uuid(2, 1)
        val tripUuid = uuid(10, 1)
        val toll1Uuid = uuid(20, 1)
        val toll2Uuid = uuid(20, 2)
        val revKmUuid = uuid(30, 1)
        val revTollUuid = uuid(50, 1)
        val payKm1Uuid = uuid(60, 1)
        val payKm2Uuid = uuid(60, 2)
        val revClosedUuid = uuid(70, 1)

        // Step 1: FULL package creates 1 KM (80km * 1.15 = 9200c) + 1 Toll (1250 + 1750 = 3000c) in PENDING_DUE
        val pkg1 = buildAdxPackageBytes(
            packageId = "PKG-LIFE-01",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "6",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Kicks"), "plate" to AdxJsonValue.Str("FUT9999")))),
                "km_rate_configs" to listOf(recordObj(cfgUuid, 2, dataFields = mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "rate_per_km" to AdxJsonValue.Num("1.15"),
                    "event_date_millis" to AdxJsonValue.Num(dt.toString())
                ))),
                "trip_entries" to listOf(recordObj(tripUuid, 3, dataFields = mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("80.0"),
                    "event_date_millis" to AdxJsonValue.Num(dt.toString())
                ))),
                "toll_entries" to listOf(
                    recordObj(toll1Uuid, 4, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("1250"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(toll2Uuid, 5, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("1750"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                ),
                "revenue_entries" to listOf(
                    recordObj(revKmUuid, 6, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "status" to AdxJsonValue.Str("PENDING_DUE"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(revTollUuid, 7, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "status" to AdxJsonValue.Str("PENDING_DUE"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                )
            ),
            links = listOf(
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(uuid(90, 1)), "fromEntityType" to AdxJsonValue.Str("trip_entries"), "fromSyncUuid" to AdxJsonValue.Str(tripUuid), "relation" to AdxJsonValue.Str("uses_km_rate_config"), "toEntityType" to AdxJsonValue.Str("km_rate_configs"), "toSyncUuid" to AdxJsonValue.Str(cfgUuid))),
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(uuid(90, 2)), "fromEntityType" to AdxJsonValue.Str("trip_entries"), "fromSyncUuid" to AdxJsonValue.Str(tripUuid), "relation" to AdxJsonValue.Str("km_reimbursement_revenue"), "toEntityType" to AdxJsonValue.Str("revenue_entries"), "toSyncUuid" to AdxJsonValue.Str(revKmUuid))),
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(uuid(90, 3)), "fromEntityType" to AdxJsonValue.Str("toll_entries"), "fromSyncUuid" to AdxJsonValue.Str(toll1Uuid), "relation" to AdxJsonValue.Str("associated_with_trip"), "toEntityType" to AdxJsonValue.Str("trip_entries"), "toSyncUuid" to AdxJsonValue.Str(tripUuid))),
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(uuid(90, 4)), "fromEntityType" to AdxJsonValue.Str("toll_entries"), "fromSyncUuid" to AdxJsonValue.Str(toll2Uuid), "relation" to AdxJsonValue.Str("associated_with_trip"), "toEntityType" to AdxJsonValue.Str("trip_entries"), "toSyncUuid" to AdxJsonValue.Str(tripUuid))),
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(uuid(90, 5)), "fromEntityType" to AdxJsonValue.Str("revenue_entries"), "fromSyncUuid" to AdxJsonValue.Str(revTollUuid), "relation" to AdxJsonValue.Str("derived_from_trip"), "toEntityType" to AdxJsonValue.Str("trip_entries"), "toSyncUuid" to AdxJsonValue.Str(tripUuid)))
            ),
            signerKeyPair = h.senderKeyPair
        )
        val r1 = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg1, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, r1.overallStatus)
        assertEquals(2, h.reimbDao.items.size)
        val kmId = h.receiverDao.mappings[revKmUuid]!!.localEntityId
        val tollId = h.receiverDao.mappings[revTollUuid]!!.localEntityId
        assertEquals(9200L, h.reimbDao.items[kmId]!!.amountDueCents)
        assertEquals(3000L, h.reimbDao.items[tollId]!!.amountDueCents)
        assertEquals(ReimbursementStatus.PENDING_DUE, h.reimbDao.items[kmId]!!.status)
        assertEquals(ReimbursementStatus.PENDING_DUE, h.reimbDao.items[tollId]!!.status)
        assertEquals(0, h.txDao.items.values.count { it.type == TransactionType.INCOME })

        // Step 2: INCREMENTAL without links -> both transition to REQUESTED (still 0 cash inflow)
        val pkg2 = buildAdxPackageBytes(
            packageId = "PKG-LIFE-02",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "6",
            sourceCursorEnd = "8",
            entitiesByType = mapOf(
                "revenue_entries" to listOf(
                    recordObj(revKmUuid, 8, recordVersion = 2, dataFields = mapOf("status" to AdxJsonValue.Str("REQUESTED"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(revTollUuid, 9, recordVersion = 2, dataFields = mapOf("status" to AdxJsonValue.Str("REQUESTED"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        val r2 = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg2, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, r2.overallStatus)
        assertEquals(2, h.reimbDao.items.size)
        assertEquals(ReimbursementStatus.REQUESTED, h.reimbDao.items[kmId]!!.status)
        assertEquals(ReimbursementStatus.REQUESTED, h.reimbDao.items[tollId]!!.status)
        assertEquals(9200L, h.reimbDao.items[kmId]!!.amountRequestedCents)
        assertEquals(3000L, h.reimbDao.items[tollId]!!.amountRequestedCents)
        assertEquals(0, h.txDao.items.values.count { it.type == TransactionType.INCOME })

        // Step 3: INCREMENTAL partial receipt -> KM via revenue_payments (3200c), Toll via PARTIALLY_RECEIVED (1000c)
        val pkg3 = buildAdxPackageBytes(
            packageId = "PKG-LIFE-03",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "8",
            sourceCursorEnd = "10",
            entitiesByType = mapOf(
                "revenue_payments" to listOf(
                    recordObj(payKm1Uuid, 10, dataFields = mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revKmUuid),
                        "amount_cents" to AdxJsonValue.Num("3200"),
                        "event_date_millis" to AdxJsonValue.Num(dt.toString())
                    ))
                ),
                "revenue_entries" to listOf(
                    recordObj(revTollUuid, 11, recordVersion = 3, dataFields = mapOf(
                        "status" to AdxJsonValue.Str("PARTIALLY_RECEIVED"),
                        "amount_received_cents" to AdxJsonValue.Num("1000"),
                        "event_date_millis" to AdxJsonValue.Num(dt.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        val r3 = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg3, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, r3.overallStatus)
        assertEquals(ReimbursementStatus.PARTIALLY_RECEIVED, h.reimbDao.items[kmId]!!.status)
        assertEquals(3200L, h.reimbDao.items[kmId]!!.amountReceivedCents)
        assertEquals(ReimbursementStatus.PARTIALLY_RECEIVED, h.reimbDao.items[tollId]!!.status)
        assertEquals(1000L, h.reimbDao.items[tollId]!!.amountReceivedCents)
        val incomeTxsStep3 = h.txDao.items.values.filter { it.type == TransactionType.INCOME }
        assertEquals(2, incomeTxsStep3.size)
        assertEquals(4200L, incomeTxsStep3.sumOf { it.effectiveAmountCents })

        // Step 4: INCREMENTAL full settlement -> updates SAME 2 linked transactions without duplication
        val pkg4 = buildAdxPackageBytes(
            packageId = "PKG-LIFE-04",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "10",
            sourceCursorEnd = "12",
            entitiesByType = mapOf(
                "revenue_payments" to listOf(
                    recordObj(payKm2Uuid, 12, dataFields = mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revKmUuid),
                        "amount_cents" to AdxJsonValue.Num("6000"),
                        "event_date_millis" to AdxJsonValue.Num(dt.toString())
                    ))
                ),
                "revenue_entries" to listOf(
                    recordObj(revTollUuid, 13, recordVersion = 4, dataFields = mapOf(
                        "status" to AdxJsonValue.Str("RECEIVED"),
                        "event_date_millis" to AdxJsonValue.Num(dt.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        val r4 = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg4, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, r4.overallStatus)
        assertEquals(ReimbursementStatus.RECEIVED, h.reimbDao.items[kmId]!!.status)
        assertEquals(9200L, h.reimbDao.items[kmId]!!.amountReceivedCents)
        assertEquals(ReimbursementStatus.RECEIVED, h.reimbDao.items[tollId]!!.status)
        assertEquals(3000L, h.reimbDao.items[tollId]!!.amountReceivedCents)
        val incomeTxsStep4 = h.txDao.items.values.filter { it.type == TransactionType.INCOME && it.status != TransactionStatus.CANCELLED }
        assertEquals(3, incomeTxsStep4.size)
        assertEquals(12200L, incomeTxsStep4.sumOf { it.effectiveAmountCents })

        // Step 5: Closed period protection blocks mutation in closed month
        val pkg5 = buildAdxPackageBytes(
            packageId = "PKG-LIFE-05",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "12",
            sourceCursorEnd = "13",
            entitiesByType = mapOf(
                "revenue_entries" to listOf(
                    recordObj(revClosedUuid, 14, dataFields = mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "amount_cents" to AdxJsonValue.Num("5000"),
                        "event_date_millis" to AdxJsonValue.Num(closedDt.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        val r5 = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg5, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, r5.overallStatus)
        assertEquals(1, r5.conflictCount)
        assertEquals(2, h.reimbDao.items.size)
        assertEquals(3, h.txDao.items.values.count { it.type == TransactionType.INCOME && it.status != TransactionStatus.CANCELLED })
    }

    // ============================================================================================
    // 33. Maintenance mirror variants (links & aliases), independent unpaid financial_entries
    //     (isPaid=false + dueDate), and AMBIGUOUS_MIRROR_CONFLICT
    // ============================================================================================
    @Test
    fun test33_maintenanceMirrorVariantsUnpaidFinancialEntryAndAmbiguousMirrorConflict() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.JULY, 10)
        val futureDueDt = dateMillis(2026, Calendar.AUGUST, 5)
        fun u(prefix: Int, idx: Int) = String.format(java.util.Locale.US, "%08d-4444-4444-8444-%012d", prefix, idx)

        val vehUuid = u(1, 1)
        val fuelUuid = u(2, 1)
        val maint1Uuid = u(3, 1)
        val maint2Uuid = u(3, 2)
        val maint3Uuid = u(3, 3)
        val finMirrorLinkUuid = u(4, 1)
        val finMirrorAliasUuid = u(4, 2)
        val finMirrorSnakeUuid = u(4, 3)
        val finUnpaidMultaUuid = u(4, 4)
        val finAmbiguousUuid = u(4, 5)

        val pkgBytes = buildAdxPackageBytes(
            packageId = "PKG-MIRROR-VARIANTS",
            syncType = AdxSyncType.FULL,
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Onix"), "plate" to AdxJsonValue.Str("MIR1020")))),
                "fuel_entries" to listOf(recordObj(fuelUuid, 2, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("22000"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))),
                "maintenance_entries" to listOf(
                    recordObj(maint1Uuid, 3, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("50000"), "description" to AdxJsonValue.Str("Troca de óleo"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(maint2Uuid, 4, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("75000"), "description" to AdxJsonValue.Str("Freios"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(maint3Uuid, 5, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("40000"), "description" to AdxJsonValue.Str("Alinhamento"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                ),
                "financial_entries" to listOf(
                    // 1) Mirror via MIRRORS_MAINTENANCE link in links.json
                    recordObj(finMirrorLinkUuid, 6, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("50000"), "type" to AdxJsonValue.Str("EXPENSE"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    // 2) Mirror via payload alias mirrors_maintenance_uuid
                    recordObj(finMirrorAliasUuid, 7, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "mirrors_maintenance_uuid" to AdxJsonValue.Str(maint2Uuid), "amount_cents" to AdxJsonValue.Num("75000"), "type" to AdxJsonValue.Str("EXPENSE"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    // 3) Mirror via payload alias maintenance_entry_uuid
                    recordObj(finMirrorSnakeUuid, 8, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "maintenance_entry_uuid" to AdxJsonValue.Str(maint3Uuid), "amount_cents" to AdxJsonValue.Num("40000"), "type" to AdxJsonValue.Str("EXPENSE"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    // 4) Independent unpaid financial_entry (isPaid=false, dueDate present, no status field)
                    recordObj(finUnpaidMultaUuid, 9, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "description" to AdxJsonValue.Str("Multa de Trânsito"), "amount_cents" to AdxJsonValue.Num("29800"), "type" to AdxJsonValue.Str("EXPENSE"), "is_paid" to AdxJsonValue.Bool(false), "due_date_millis" to AdxJsonValue.Num(futureDueDt.toString()), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    // 5) Ambiguous mirror referencing two distinct targets
                    recordObj(finAmbiguousUuid, 10, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "mirrors_maintenance_uuid" to AdxJsonValue.Str(maint1Uuid), "linked_fuel_uuid" to AdxJsonValue.Str(fuelUuid), "amount_cents" to AdxJsonValue.Num("50000"), "type" to AdxJsonValue.Str("EXPENSE"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                )
            ),
            links = listOf(
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(9, 1)), "fromEntityType" to AdxJsonValue.Str("financial_entries"), "fromSyncUuid" to AdxJsonValue.Str(finMirrorLinkUuid), "relation" to AdxJsonValue.Str("MIRRORS_MAINTENANCE"), "toEntityType" to AdxJsonValue.Str("maintenance_entries"), "toSyncUuid" to AdxJsonValue.Str(maint1Uuid)))
            ),
            signerKeyPair = h.senderKeyPair
        )

        val receipt = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgBytes, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.PARTIAL_ACK, receipt.overallStatus)
        assertEquals(0, receipt.rejectedCount)
        assertEquals(1, receipt.conflictCount)
        val byUuid = receipt.itemConfirmations.associateBy { it.syncUuid }

        assertEquals(AdxReceiptItemOutcomeV1.DUPLICATE, byUuid[finMirrorLinkUuid]?.outcome)
        assertEquals(AdxReceiptItemOutcomeV1.DUPLICATE, byUuid[finMirrorAliasUuid]?.outcome)
        assertEquals(AdxReceiptItemOutcomeV1.DUPLICATE, byUuid[finMirrorSnakeUuid]?.outcome)
        assertEquals(AdxReceiptItemOutcomeV1.ACCEPTED, byUuid[finUnpaidMultaUuid]?.outcome)
        assertEquals(AdxReceiptItemOutcomeV1.CONFLICT, byUuid[finAmbiguousUuid]?.outcome)
        assertTrue(h.receiverDao.conflicts.values.any { it.syncUuid == finAmbiguousUuid && it.conflictCode == "AMBIGUOUS_MIRROR_CONFLICT" })

        // Exactly 5 transactions: 1 fuel + 3 maint + 1 unpaid multa (NO duplicated maintenance expenses!)
        assertEquals(5, h.txDao.items.size)
        val multaTx = h.txDao.items[byUuid[finUnpaidMultaUuid]!!.localEntityId!!]!!
        assertEquals(TransactionStatus.DUE, multaTx.status)
        assertEquals(29800L, multaTx.plannedAmountCents)
        assertEquals(0L, multaTx.effectiveAmountCents)
        assertEquals(futureDueDt, multaTx.dueDateMillis)
        assertNull(multaTx.settlementDateMillis)
    }

    // ============================================================================================
    // 34. WORK vs PERSONAL cost classification & Maintenance strictly NEVER reimbursable
    // ============================================================================================
    @Test
    fun test34_workVsPersonalVehicleCostClassificationAndMaintenanceNeverReimbursable() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.JULY, 15)
        fun u(prefix: Int, idx: Int) = String.format(java.util.Locale.US, "%08d-5555-4555-8555-%012d", prefix, idx)

        val vehUuid = u(1, 1)
        val tripWorkUuid = u(2, 1)
        val fuelWorkUuid = u(3, 1)
        val fuelPersonalUuid = u(3, 2)
        val maintWorkFlaggedUuid = u(4, 1)
        val tollWorkLinkedUuid = u(5, 1)
        val tollPersonalDefaultUuid = u(5, 2)

        val pkgBytes = buildAdxPackageBytes(
            packageId = "PKG-WORK-PERSONAL",
            syncType = AdxSyncType.FULL,
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Polo"), "plate" to AdxJsonValue.Str("WRK2026")))),
                "trip_entries" to listOf(
                    recordObj(tripWorkUuid, 2, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "trip_mode" to AdxJsonValue.Str("TRABALHO"), "distance_km" to AdxJsonValue.Num("0"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                ),
                "fuel_entries" to listOf(
                    recordObj(fuelWorkUuid, 3, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "trip_mode" to AdxJsonValue.Str("WORK"), "amount_cents" to AdxJsonValue.Num("20000"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(fuelPersonalUuid, 4, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("15000"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                ),
                "maintenance_entries" to listOf(
                    recordObj(maintWorkFlaggedUuid, 5, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "trip_mode" to AdxJsonValue.Str("WORK"), "is_reimbursable" to AdxJsonValue.Bool(true), "amount_cents" to AdxJsonValue.Num("90000"), "description" to AdxJsonValue.Str("Suspensão"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                ),
                "toll_entries" to listOf(
                    recordObj(tollWorkLinkedUuid, 6, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "is_reimbursable" to AdxJsonValue.Bool(true), "amount_cents" to AdxJsonValue.Num("1250"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(tollPersonalDefaultUuid, 7, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("890"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                )
            ),
            links = listOf(
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(9, 1)), "fromEntityType" to AdxJsonValue.Str("toll_entries"), "fromSyncUuid" to AdxJsonValue.Str(tollWorkLinkedUuid), "relation" to AdxJsonValue.Str("ASSOCIATED_WITH_TRIP"), "toEntityType" to AdxJsonValue.Str("trip_entries"), "toSyncUuid" to AdxJsonValue.Str(tripWorkUuid)))
            ),
            signerKeyPair = h.senderKeyPair
        )

        val receipt = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgBytes, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, receipt.overallStatus)

        assertEquals(TripMode.WORK, h.vehicleDao.events[h.receiverDao.mappings[fuelWorkUuid]!!.localEntityId]!!.tripMode)
        assertEquals(TripMode.PERSONAL, h.vehicleDao.events[h.receiverDao.mappings[fuelPersonalUuid]!!.localEntityId]!!.tripMode)
        assertEquals(TripMode.WORK, h.vehicleDao.events[h.receiverDao.mappings[maintWorkFlaggedUuid]!!.localEntityId]!!.tripMode)
        assertEquals(TripMode.WORK, h.vehicleDao.events[h.receiverDao.mappings[tollWorkLinkedUuid]!!.localEntityId]!!.tripMode)
        assertEquals(TripMode.PERSONAL, h.vehicleDao.events[h.receiverDao.mappings[tollPersonalDefaultUuid]!!.localEntityId]!!.tripMode)

        // Maintenance MUST NEVER generate reimbursements or receivables even if WORK/is_reimbursable
        assertTrue(h.reimbDao.items.isEmpty())
        assertFalse(FinancialRulesEngine.isReimbursableVehicleCostType(VehicleCostType.MAINTENANCE))

        val summary = FinancialRulesEngine.computeDashboardSummary(
            accounts = h.accountDao.items.values.toList(),
            categories = emptyList(),
            transactions = h.txDao.items.values.toList(),
            vehicleEvents = h.vehicleDao.events.values.toList(),
            reimbursements = h.reimbDao.items.values.toList(),
            filter = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = dt)
        )
        assertEquals(20000L + 90000L + 1250L, summary.workVehicleCostsCents)
        assertEquals(15000L + 890L, summary.personalVehicleCostsCents)
    }

    // ============================================================================================
    // 35. toll_reimbursement_history audit transitions produce ZERO fake receivables/cash inflows
    //     and do not duplicate tolls already covered by revenue_entries
    // ============================================================================================
    @Test
    fun test35_tollReimbursementHistoryAuditTransitionsProduceZeroFakeReceivablesOrCashInflows() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.JULY, 20)
        fun u(prefix: Int, idx: Int) = String.format(java.util.Locale.US, "%08d-6666-4666-8666-%012d", prefix, idx)

        val vehUuid = u(1, 1)
        val tripUuid = u(2, 1)
        val toll1Uuid = u(3, 1)
        val toll2Uuid = u(3, 2)
        val tollOpenUuid = u(3, 3)
        val revTollUuid = u(4, 1)
        val audit1Uuid = u(5, 1)
        val audit2Uuid = u(5, 2)
        val audit3Uuid = u(5, 3)
        val dupHistoryUuid = u(5, 4)

        val pkgBytes = buildAdxPackageBytes(
            packageId = "PKG-AUDIT-TOLL",
            syncType = AdxSyncType.FULL,
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Spin")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "trip_mode" to AdxJsonValue.Str("WORK"), "distance_km" to AdxJsonValue.Num("0"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))),
                "toll_entries" to listOf(
                    recordObj(toll1Uuid, 3, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("1000"), "is_reimbursed" to AdxJsonValue.Bool(true), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(toll2Uuid, 4, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("1500"), "is_reimbursed" to AdxJsonValue.Bool(true), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(tollOpenUuid, 5, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("2200"), "is_reimbursed" to AdxJsonValue.Bool(false), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                ),
                "revenue_entries" to listOf(
                    recordObj(revTollUuid, 6, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "category" to AdxJsonValue.Str("TOLL_REIMBURSEMENT"), "status" to AdxJsonValue.Str("PENDING_DUE"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                ),
                "toll_reimbursement_history" to listOf(
                    recordObj(audit1Uuid, 7, dataFields = mapOf("toll_entry_uuid" to AdxJsonValue.Str(toll1Uuid), "operation_type" to AdxJsonValue.Str("BATCH"), "previous_reimbursed" to AdxJsonValue.Bool(false), "new_reimbursed" to AdxJsonValue.Bool(true), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(audit2Uuid, 8, dataFields = mapOf("toll_entry_uuid" to AdxJsonValue.Str(toll2Uuid), "operation_type" to AdxJsonValue.Str("SINGLE"), "previous_reimbursed" to AdxJsonValue.Bool(false), "new_reimbursed" to AdxJsonValue.Bool(true), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(audit3Uuid, 9, dataFields = mapOf("toll_entry_uuid" to AdxJsonValue.Str(toll2Uuid), "status" to AdxJsonValue.Str("REIMBURSED"), "amount_cents" to AdxJsonValue.Num("1500"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(dupHistoryUuid, 10, dataFields = mapOf("toll_entry_uuid" to AdxJsonValue.Str(tollOpenUuid), "status" to AdxJsonValue.Str("ESTIMATED"), "amount_cents" to AdxJsonValue.Num("2200"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                )
            ),
            links = listOf(
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(9, 1)), "fromEntityType" to AdxJsonValue.Str("toll_entries"), "fromSyncUuid" to AdxJsonValue.Str(tollOpenUuid), "relation" to AdxJsonValue.Str("ASSOCIATED_WITH_TRIP"), "toEntityType" to AdxJsonValue.Str("trip_entries"), "toSyncUuid" to AdxJsonValue.Str(tripUuid))),
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(9, 2)), "fromEntityType" to AdxJsonValue.Str("revenue_entries"), "fromSyncUuid" to AdxJsonValue.Str(revTollUuid), "relation" to AdxJsonValue.Str("TOLL_REIMBURSEMENT_REVENUE"), "toEntityType" to AdxJsonValue.Str("toll_entries"), "toSyncUuid" to AdxJsonValue.Str(tollOpenUuid))),
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(9, 3)), "fromEntityType" to AdxJsonValue.Str("toll_reimbursement_history"), "fromSyncUuid" to AdxJsonValue.Str(audit1Uuid), "relation" to AdxJsonValue.Str("AUDITS_TOLL_ENTRY"), "toEntityType" to AdxJsonValue.Str("toll_entries"), "toSyncUuid" to AdxJsonValue.Str(toll1Uuid)))
            ),
            signerKeyPair = h.senderKeyPair
        )

        val receipt = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgBytes, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, receipt.overallStatus)
        val byUuid = receipt.itemConfirmations.associateBy { it.syncUuid }

        assertEquals(AdxReceiptItemOutcomeV1.ACCEPTED, byUuid[audit1Uuid]?.outcome)
        assertEquals("adx_audit_history", h.receiverDao.mappings[audit1Uuid]?.localTable)
        assertEquals("adx_audit_history", h.receiverDao.mappings[audit2Uuid]?.localTable)
        assertEquals("adx_audit_history", h.receiverDao.mappings[audit3Uuid]?.localTable)
        assertEquals(AdxReceiptItemOutcomeV1.DUPLICATE, byUuid[dupHistoryUuid]?.outcome)

        // Only 1 reimbursement from revTollUuid (2200c) and ZERO cash inflows
        assertEquals(1, h.reimbDao.items.size)
        assertEquals(2200L, h.reimbDao.items.values.first().amountDueCents)
        assertEquals(0, h.txDao.items.values.count { it.type == TransactionType.INCOME })
    }

    // ============================================================================================
    // 36. Consolidated weekly revenue_payments: anti-double-count, explicit vs conflicting
    //     allocations, exact auto-settlement, and closed period protection
    // ============================================================================================
    @Test
    fun test36_consolidatedWeeklyRevenuePayments_noDoubleCount_allocationsConflictAndClosedPeriodGuard() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.AUGUST, 10)
        val payDt = dateMillis(2026, Calendar.AUGUST, 14) // Friday payout
        val closedDt = dateMillis(2026, Calendar.JANUARY, 15)
        h.periodDao.upsert(FinancialPeriodEntity(CurrencyFormatter.formatMonthKey(closedDt), PeriodStatus.CLOSED))
        fun u(prefix: Int, idx: Int) = String.format(java.util.Locale.US, "%08d-7777-4777-8777-%012d", prefix, idx)

        val vehUuid = u(1, 1)
        val tripUuid = u(2, 1)
        val tollUuid = u(3, 1)
        val revKmUuid = u(4, 1)
        val revTollUuid = u(4, 2)
        val payConflictUuid = u(5, 1)
        val payPartialAllocUuid = u(5, 2)
        val payExactRemainderUuid = u(5, 3)
        val payClosedDateUuid = u(5, 4)

        val pkg1 = buildAdxPackageBytes(
            packageId = "PKG-CONSOL-01",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "5",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, dataFields = mapOf("name" to AdxJsonValue.Str("Virtus")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "trip_mode" to AdxJsonValue.Str("WORK"), "distance_km" to AdxJsonValue.Num("400"), "rate_per_km" to AdxJsonValue.Num("1.00"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))),
                "toll_entries" to listOf(recordObj(tollUuid, 3, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("12000"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))),
                "revenue_entries" to listOf(
                    recordObj(revKmUuid, 4, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "status" to AdxJsonValue.Str("PENDING_DUE"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(revTollUuid, 5, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "category" to AdxJsonValue.Str("TOLL_REIMBURSEMENT"), "status" to AdxJsonValue.Str("PENDING_DUE"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                )
            ),
            links = listOf(
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(9, 1)), "fromEntityType" to AdxJsonValue.Str("trip_entries"), "fromSyncUuid" to AdxJsonValue.Str(tripUuid), "relation" to AdxJsonValue.Str("KM_REIMBURSEMENT_REVENUE"), "toEntityType" to AdxJsonValue.Str("revenue_entries"), "toSyncUuid" to AdxJsonValue.Str(revKmUuid))),
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(9, 2)), "fromEntityType" to AdxJsonValue.Str("toll_entries"), "fromSyncUuid" to AdxJsonValue.Str(tollUuid), "relation" to AdxJsonValue.Str("ASSOCIATED_WITH_TRIP"), "toEntityType" to AdxJsonValue.Str("trip_entries"), "toSyncUuid" to AdxJsonValue.Str(tripUuid))),
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(9, 3)), "fromEntityType" to AdxJsonValue.Str("revenue_entries"), "fromSyncUuid" to AdxJsonValue.Str(revTollUuid), "relation" to AdxJsonValue.Str("TOLL_REIMBURSEMENT_REVENUE"), "toEntityType" to AdxJsonValue.Str("toll_entries"), "toSyncUuid" to AdxJsonValue.Str(tollUuid)))
            ),
            signerKeyPair = h.senderKeyPair
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkg1, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false).overallStatus)

        val kmId = h.receiverDao.mappings[revKmUuid]!!.localEntityId
        val tollId = h.receiverDao.mappings[revTollUuid]!!.localEntityId
        assertEquals(40000L, h.reimbDao.items[kmId]!!.amountDueCents)
        assertEquals(12000L, h.reimbDao.items[tollId]!!.amountDueCents)

        // (A) Ambiguous partial consolidated payment (30000c for 52000c total without allocations) -> CONFLICT
        val pkgConflict = buildAdxPackageBytes(
            packageId = "PKG-CONSOL-02",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "5",
            sourceCursorEnd = "6",
            entitiesByType = mapOf(
                "revenue_payments" to listOf(
                    recordObj(payConflictUuid, 6, dataFields = mapOf(
                        "revenue_entry_uuids" to AdxJsonValue.Arr(listOf(AdxJsonValue.Str(revKmUuid), AdxJsonValue.Str(revTollUuid))),
                        "amount_cents" to AdxJsonValue.Num("30000"),
                        "received_at_millis" to AdxJsonValue.Num(payDt.toString()),
                        "event_date_millis" to AdxJsonValue.Num(payDt.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        val rConflict = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgConflict, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, rConflict.overallStatus)
        assertTrue(h.receiverDao.conflicts.values.any { it.syncUuid == payConflictUuid && it.conflictCode == "CONSOLIDATED_PAYMENT_CONFLICT" })
        assertEquals(0L, h.reimbDao.items[kmId]!!.amountReceivedCents)

        // (B) Explicit consolidated partial allocations (20000c KM + 10000c Toll = 30000c) -> ACCEPTED
        val pkgPartial = buildAdxPackageBytes(
            packageId = "PKG-CONSOL-03",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "6",
            sourceCursorEnd = "7",
            entitiesByType = mapOf(
                "revenue_payments" to listOf(
                    recordObj(payPartialAllocUuid, 7, dataFields = mapOf(
                        "allocations" to AdxJsonValue.Arr(listOf(
                            AdxJsonValue.Obj(linkedMapOf("revenue_entry_uuid" to AdxJsonValue.Str(revKmUuid), "amount_cents" to AdxJsonValue.Num("20000"))),
                            AdxJsonValue.Obj(linkedMapOf("revenue_entry_uuid" to AdxJsonValue.Str(revTollUuid), "amount_cents" to AdxJsonValue.Num("10000")))
                        )),
                        "amount_cents" to AdxJsonValue.Num("30000"),
                        "received_at_millis" to AdxJsonValue.Num(payDt.toString()),
                        "event_date_millis" to AdxJsonValue.Num(payDt.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgPartial, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false).overallStatus)
        assertEquals(20000L, h.reimbDao.items[kmId]!!.amountReceivedCents)
        assertEquals(10000L, h.reimbDao.items[tollId]!!.amountReceivedCents)
        assertEquals(30000L, h.txDao.items.values.filter { it.type == TransactionType.INCOME }.sumOf { it.effectiveAmountCents })

        // (C) Parent header re-sync with same 20000c received -> NO double-count!
        val pkgEchoHeader = buildAdxPackageBytes(
            packageId = "PKG-CONSOL-04",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "7",
            sourceCursorEnd = "8",
            entitiesByType = mapOf(
                "revenue_entries" to listOf(
                    recordObj(revKmUuid, 8, recordVersion = 2, dataFields = mapOf(
                        "status" to AdxJsonValue.Str("PARTIALLY_RECEIVED"),
                        "received_amount_cents" to AdxJsonValue.Num("20000"),
                        "event_date_millis" to AdxJsonValue.Num(dt.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgEchoHeader, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false).overallStatus)
        assertEquals(20000L, h.reimbDao.items[kmId]!!.amountReceivedCents)
        assertEquals(30000L, h.txDao.items.values.filter { it.type == TransactionType.INCOME }.sumOf { it.effectiveAmountCents })

        // (D) Remaining exact consolidated settlement (22000c = 20000c KM + 2000c Toll) without allocations -> auto-settled cleanly
        val pkgRemainder = buildAdxPackageBytes(
            packageId = "PKG-CONSOL-05",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "8",
            sourceCursorEnd = "9",
            entitiesByType = mapOf(
                "revenue_payments" to listOf(
                    recordObj(payExactRemainderUuid, 9, dataFields = mapOf(
                        "revenue_entry_uuids" to AdxJsonValue.Arr(listOf(AdxJsonValue.Str(revKmUuid), AdxJsonValue.Str(revTollUuid))),
                        "amount_cents" to AdxJsonValue.Num("22000"),
                        "received_at_millis" to AdxJsonValue.Num(payDt.toString()),
                        "event_date_millis" to AdxJsonValue.Num(payDt.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgRemainder, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false).overallStatus)
        assertEquals(ReimbursementStatus.RECEIVED, h.reimbDao.items[kmId]!!.status)
        assertEquals(40000L, h.reimbDao.items[kmId]!!.amountReceivedCents)
        assertEquals(ReimbursementStatus.RECEIVED, h.reimbDao.items[tollId]!!.status)
        assertEquals(12000L, h.reimbDao.items[tollId]!!.amountReceivedCents)
        val incomeTxs = h.txDao.items.values.filter { it.type == TransactionType.INCOME && it.status != TransactionStatus.CANCELLED }
        assertEquals(4, incomeTxs.size)
        assertEquals(52000L, incomeTxs.sumOf { it.effectiveAmountCents })

        // (E) Payment carrying closed period received_at_millis -> blocked as CONFLICT
        val pkgClosedPay = buildAdxPackageBytes(
            packageId = "PKG-CONSOL-06",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "9",
            sourceCursorEnd = "10",
            entitiesByType = mapOf(
                "revenue_payments" to listOf(
                    recordObj(payClosedDateUuid, 10, dataFields = mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revKmUuid),
                        "amount_cents" to AdxJsonValue.Num("1000"),
                        "received_at_millis" to AdxJsonValue.Num(closedDt.toString()),
                        "event_date_millis" to AdxJsonValue.Num(payDt.toString())
                    ))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        val rClosed = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgClosedPay, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, rClosed.overallStatus)
        assertEquals(40000L, h.reimbDao.items[kmId]!!.amountReceivedCents)
    }

    // ============================================================================================
    // 37. End-to-end AUTOVEX backup reconciliation scenario (mirrors blocked, unpaid multa DUE,
    //     8 WORK KM + 6 Toll = R$ 800,57 pending, 0 fake cash, and unreceived FALLBACK rate upgrade)
    // ============================================================================================
    @Test
    fun test37_autovexBackupRealScenarioReconciliation_andFallbackRateUpgradeForUnreceivedTripsOnly() = runTest {
        val h = TestHarness()
        val dt = dateMillis(2026, Calendar.NOVEMBER, 18) // Wednesday -> Mon..Sun cycle, Friday payout
        val dueDt = dateMillis(2026, Calendar.DECEMBER, 10)
        fun u(prefix: Int, idx: Int) = String.format(java.util.Locale.US, "%08d-8888-4888-8888-%012d", prefix, idx)

        val vehUuid = u(1, 1)
        val cfg099Uuid = u(2, 1)
        val cfg115Uuid = u(2, 2)
        val tripReceivedLockedUuid = u(3, 99)

        val links = mutableListOf<AdxJsonValue.Obj>()
        val fuelList = (1..6).map { i ->
            val amt = if (i < 6) 10_000L else 11_462L // total = 61,462c (R$ 614,62)
            recordObj(u(10, i), i.toLong() + 1L, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num(amt.toString()), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
        }
        val maintAmounts = listOf(45_000L, 50_000L, 40_000L, 50_000L) // total = 185,000c (R$ 1.850,00)
        val maintList = maintAmounts.mapIndexed { idx, amt ->
            recordObj(u(20, idx + 1), 10L + idx, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num(amt.toString()), "description" to AdxJsonValue.Str("Manutenção ${idx + 1}"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
        }
        val finList = maintAmounts.mapIndexed { idx, amt ->
            val finUuid = u(30, idx + 1)
            val maintUuid = u(20, idx + 1)
            links.add(AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(90, idx + 1)), "fromEntityType" to AdxJsonValue.Str("financial_entries"), "fromSyncUuid" to AdxJsonValue.Str(finUuid), "relation" to AdxJsonValue.Str("MIRRORS_MAINTENANCE"), "toEntityType" to AdxJsonValue.Str("maintenance_entries"), "toSyncUuid" to AdxJsonValue.Str(maintUuid))))
            recordObj(finUuid, 20L + idx, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num(amt.toString()), "type" to AdxJsonValue.Str("EXPENSE"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
        } + recordObj(
            u(30, 5), 25L,
            dataFields = mapOf(
                "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                "description" to AdxJsonValue.Str("Multa"),
                "amount_cents" to AdxJsonValue.Num("29800"),
                "type" to AdxJsonValue.Str("EXPENSE"),
                "is_paid" to AdxJsonValue.Bool(false),
                "due_date_millis" to AdxJsonValue.Num(dueDt.toString()),
                "event_date_millis" to AdxJsonValue.Num(dt.toString())
            )
        )

        // 8 WORK trips totaling 688.0 km @ 0.99/km = 68,112c (R$ 681,12) + 5 PERSONAL trips
        val workTripDistances = listOf(100.0, 100.0, 100.0, 100.0, 100.0, 100.0, 50.0, 38.0)
        val workTripList = workTripDistances.mapIndexed { idx, dist ->
            val tUuid = u(40, idx + 1)
            links.add(AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(91, idx + 1)), "fromEntityType" to AdxJsonValue.Str("trip_entries"), "fromSyncUuid" to AdxJsonValue.Str(tUuid), "relation" to AdxJsonValue.Str("USES_KM_RATE_CONFIG"), "toEntityType" to AdxJsonValue.Str("km_rate_configs"), "toSyncUuid" to AdxJsonValue.Str(cfg099Uuid))))
            recordObj(tUuid, 30L + idx, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "trip_mode" to AdxJsonValue.Str("TRABALHO"), "distance_km" to AdxJsonValue.Num(dist.toString()), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
        }
        val personalTripList = (1..5).map { idx ->
            recordObj(u(41, idx), 40L + idx, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "trip_mode" to AdxJsonValue.Str("PESSOAL"), "start_odometer" to AdxJsonValue.Num("10000"), "end_odometer" to AdxJsonValue.Num("10045"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
        }

        // Historical reimbursed toll (170,288c) + 6 work trip tolls (total 11,945c) + audit transition log
        val histTollUuid = u(50, 100)
        val openTollAmounts = listOf(1945L, 2000L, 2000L, 2000L, 2000L, 2000L) // sum = 11,945c
        val openTollList = openTollAmounts.mapIndexed { idx, amt ->
            val tollUuid = u(50, idx + 1)
            val tripUuid = u(40, idx + 1)
            links.add(AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(92, idx + 1)), "fromEntityType" to AdxJsonValue.Str("toll_entries"), "fromSyncUuid" to AdxJsonValue.Str(tollUuid), "relation" to AdxJsonValue.Str("ASSOCIATED_WITH_TRIP"), "toEntityType" to AdxJsonValue.Str("trip_entries"), "toSyncUuid" to AdxJsonValue.Str(tripUuid))))
            recordObj(tollUuid, 50L + idx, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num(amt.toString()), "is_reimbursed" to AdxJsonValue.Bool(false), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
        }
        val allTolls = openTollList + recordObj(histTollUuid, 60L, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "amount_cents" to AdxJsonValue.Num("170288"), "is_reimbursed" to AdxJsonValue.Bool(true), "event_date_millis" to AdxJsonValue.Num(dt.toString())))

        val auditList = listOf(
            recordObj(u(60, 1), 61L, dataFields = mapOf("toll_entry_uuid" to AdxJsonValue.Str(histTollUuid), "operation_type" to AdxJsonValue.Str("BATCH"), "previous_reimbursed" to AdxJsonValue.Bool(false), "new_reimbursed" to AdxJsonValue.Bool(true), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
        )
        links.add(AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(93, 1)), "fromEntityType" to AdxJsonValue.Str("toll_reimbursement_history"), "fromSyncUuid" to AdxJsonValue.Str(u(60, 1)), "relation" to AdxJsonValue.Str("AUDITS_TOLL_ENTRY"), "toEntityType" to AdxJsonValue.Str("toll_entries"), "toSyncUuid" to AdxJsonValue.Str(histTollUuid))))

        // 14 revenue_entries: 8 KM + 6 Toll, all status="PENDENTE", received_amount=0
        val kmRevList = (1..8).map { idx ->
            val revUuid = u(70, idx)
            val tripUuid = u(40, idx)
            links.add(AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(94, idx)), "fromEntityType" to AdxJsonValue.Str("trip_entries"), "fromSyncUuid" to AdxJsonValue.Str(tripUuid), "relation" to AdxJsonValue.Str("KM_REIMBURSEMENT_REVENUE"), "toEntityType" to AdxJsonValue.Str("revenue_entries"), "toSyncUuid" to AdxJsonValue.Str(revUuid))))
            recordObj(revUuid, 70L + idx, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "status" to AdxJsonValue.Str("PENDENTE"), "received_amount_cents" to AdxJsonValue.Num("0"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
        }
        val tollRevList = (1..6).map { idx ->
            val revUuid = u(71, idx)
            val tollUuid = u(50, idx)
            links.add(AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(95, idx)), "fromEntityType" to AdxJsonValue.Str("revenue_entries"), "fromSyncUuid" to AdxJsonValue.Str(revUuid), "relation" to AdxJsonValue.Str("TOLL_REIMBURSEMENT_REVENUE"), "toEntityType" to AdxJsonValue.Str("toll_entries"), "toSyncUuid" to AdxJsonValue.Str(tollUuid))))
            recordObj(revUuid, 80L + idx, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "category" to AdxJsonValue.Str("TOLL_REIMBURSEMENT"), "status" to AdxJsonValue.Str("PENDENTE"), "received_amount_cents" to AdxJsonValue.Num("0"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
        }

        val pkgBytes = buildAdxPackageBytes(
            packageId = "PKG-AUTOVEX-REAL-BACKUP",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "90",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, dataFields = mapOf("name" to AdxJsonValue.Str("HR-V Work"), "plate" to AdxJsonValue.Str("AVX2026")))),
                "km_rate_configs" to listOf(
                    recordObj(cfg099Uuid, 2, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "rate_per_km" to AdxJsonValue.Num("0.99"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(cfg115Uuid, 3, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "rate_per_km" to AdxJsonValue.Num("1.15"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                ),
                "fuel_entries" to fuelList,
                "maintenance_entries" to maintList,
                "financial_entries" to finList,
                "trip_entries" to (workTripList + personalTripList),
                "toll_entries" to allTolls,
                "toll_reimbursement_history" to auditList,
                "revenue_entries" to (kmRevList + tollRevList)
            ),
            links = links,
            signerKeyPair = h.senderKeyPair
        )

        val receipt = h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgBytes, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, receipt.overallStatus)
        assertEquals(0, receipt.rejectedCount)
        assertEquals(4, receipt.duplicateCount) // 4 maintenance mirrors blocked

        assertEquals(14, h.reimbDao.items.size)
        assertTrue(h.reimbDao.items.values.all { it.status == ReimbursementStatus.PENDING_DUE && it.amountReceivedCents == 0L })
        assertEquals(80_057L, h.reimbDao.items.values.sumOf { it.amountDueCents })

        val summary = FinancialRulesEngine.computeDashboardSummary(
            accounts = h.accountDao.items.values.toList(),
            categories = emptyList(),
            transactions = h.txDao.items.values.toList(),
            vehicleEvents = h.vehicleDao.events.values.toList(),
            reimbursements = h.reimbDao.items.values.toList(),
            filter = FinancialPeriodFilter(PeriodFilterType.CUSTOM, customStartMillis = 0L, customEndMillis = Long.MAX_VALUE)
        )
        assertEquals(61_462L + 185_000L + 170_288L + 11_945L, summary.periodExpenseEffectiveCents)
        assertEquals(29_800L, summary.accountsPayableCents)
        assertEquals(0L, summary.periodIncomeEffectiveCents)
        assertEquals(80_057L, summary.accountsReceivableCents)
        assertEquals(80_057L, summary.reimbursementPendingUnrequestedCents)
        assertEquals(1, summary.weeklyReimbursementCycles.size)
        assertEquals(80_057L, summary.weeklyReimbursementCycles.first().totalPendingCents)

        // Step 2: Unreceived VEHICLE_DEFAULT (115c from cfg115Uuid) upgrades to verified USES_KM_RATE_CONFIG (99c),
        // while an already-RECEIVED historical trip keeps its locked 115c rate even when linked to cfg099Uuid!
        val tripFallbackUuid = u(3, 98)
        val pkgStep2a = buildAdxPackageBytes(
            packageId = "PKG-RATE-UPGRADE-A",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "90",
            sourceCursorEnd = "92",
            entitiesByType = mapOf(
                "trip_entries" to listOf(
                    recordObj(tripFallbackUuid, 91, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "trip_mode" to AdxJsonValue.Str("WORK"), "distance_km" to AdxJsonValue.Num("100"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(tripReceivedLockedUuid, 92, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "trip_mode" to AdxJsonValue.Str("WORK"), "distance_km" to AdxJsonValue.Num("100"), "reimbursement_status" to AdxJsonValue.Str("RECEIVED"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                )
            ),
            signerKeyPair = h.senderKeyPair
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgStep2a, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false).overallStatus)
        assertEquals(11500L, h.reimbDao.items["reimb_adx_$tripFallbackUuid"]!!.amountDueCents)
        assertEquals(11500L, h.reimbDao.items["reimb_adx_$tripReceivedLockedUuid"]!!.amountDueCents)

        val pkgStep2b = buildAdxPackageBytes(
            packageId = "PKG-RATE-UPGRADE-B",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "92",
            sourceCursorEnd = "94",
            entitiesByType = mapOf(
                "trip_entries" to listOf(
                    recordObj(tripFallbackUuid, 93, recordVersion = 2, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "trip_mode" to AdxJsonValue.Str("WORK"), "distance_km" to AdxJsonValue.Num("100"), "route_label" to AdxJsonValue.Str("Rota Vinculada v2"), "event_date_millis" to AdxJsonValue.Num(dt.toString()))),
                    recordObj(tripReceivedLockedUuid, 94, recordVersion = 2, dataFields = mapOf("vehicle_uuid" to AdxJsonValue.Str(vehUuid), "trip_mode" to AdxJsonValue.Str("WORK"), "distance_km" to AdxJsonValue.Num("100"), "route_label" to AdxJsonValue.Str("Rota Recebida v2"), "reimbursement_status" to AdxJsonValue.Str("RECEIVED"), "event_date_millis" to AdxJsonValue.Num(dt.toString())))
                )
            ),
            links = listOf(
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(96, 1)), "fromEntityType" to AdxJsonValue.Str("trip_entries"), "fromSyncUuid" to AdxJsonValue.Str(tripFallbackUuid), "relation" to AdxJsonValue.Str("USES_KM_RATE_CONFIG"), "toEntityType" to AdxJsonValue.Str("km_rate_configs"), "toSyncUuid" to AdxJsonValue.Str(cfg099Uuid))),
                AdxJsonValue.Obj(linkedMapOf("linkUuid" to AdxJsonValue.Str(u(96, 2)), "fromEntityType" to AdxJsonValue.Str("trip_entries"), "fromSyncUuid" to AdxJsonValue.Str(tripReceivedLockedUuid), "relation" to AdxJsonValue.Str("USES_KM_RATE_CONFIG"), "toEntityType" to AdxJsonValue.Str("km_rate_configs"), "toSyncUuid" to AdxJsonValue.Str(cfg099Uuid)))
            ),
            signerKeyPair = h.senderKeyPair
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, h.engine.processPackage((AdxPackageReader.readAndValidateBytes(pkgStep2b, h.trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg, dryRun = false).overallStatus)
        // Unreceived VEHICLE_DEFAULT was upgraded from 115c -> 99c (9,900c)
        assertEquals(99L, h.reimbDao.items["reimb_adx_$tripFallbackUuid"]!!.ratePerKmCents)
        assertEquals(9900L, h.reimbDao.items["reimb_adx_$tripFallbackUuid"]!!.amountDueCents)
        // Already-RECEIVED historical trip kept its locked 115c rate (11,500c)
        assertEquals(115L, h.reimbDao.items["reimb_adx_$tripReceivedLockedUuid"]!!.ratePerKmCents)
        assertEquals(11500L, h.reimbDao.items["reimb_adx_$tripReceivedLockedUuid"]!!.amountDueCents)
    }
}


