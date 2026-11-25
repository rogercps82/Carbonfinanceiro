package com.example

import com.example.data.local.AdxImportDao
import com.example.data.local.AdxImportLogEntity
import com.example.data.local.AuditLogDao
import com.example.data.local.AuditLogEntity
import com.example.data.local.FinancialPeriodEntity
import com.example.data.local.PeriodDao
import com.example.data.local.VehicleDao
import com.example.data.local.VehicleEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.PeriodStatus
import com.example.integration.adx.AdxConflictType
import com.example.integration.adx.AdxEnvelope
import com.example.integration.adx.AdxIntegrationGateway
import com.example.integration.adx.AdxItemOutcome
import com.example.integration.adx.AdxPayloadItem
import com.example.integration.adx.AdxReceiptStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdxIntegrationGatewayTest {

    private class FakeAdxImportDao : AdxImportDao {
        private val items = mutableListOf<AdxImportLogEntity>()
        override fun observeImportLogs(): Flow<List<AdxImportLogEntity>> = MutableStateFlow(items)
        override suspend fun findByExternalId(externalId: String): AdxImportLogEntity? =
            items.firstOrNull { it.recordExternalId == externalId }
        override suspend fun insert(log: AdxImportLogEntity): Long {
            if (items.any { it.recordExternalId == log.recordExternalId }) return -1L
            items.add(log)
            return items.size.toLong()
        }
    }

    private class FakeVehicleDao : VehicleDao {
        val vehicles = mutableListOf<VehicleEntity>()
        val events = mutableListOf<VehicleEventEntity>()
        override fun observeVehicles(): Flow<List<VehicleEntity>> = MutableStateFlow(vehicles)
        override suspend fun getVehiclesOnce(): List<VehicleEntity> = vehicles.toList()
        override suspend fun upsertVehicle(vehicle: VehicleEntity) { vehicles.add(vehicle) }
        override fun observeVehicleEvents(): Flow<List<VehicleEventEntity>> = MutableStateFlow(events)
        override suspend fun getVehicleEventsOnce(): List<VehicleEventEntity> = events.toList()
        override suspend fun getEventById(id: String): VehicleEventEntity? = events.firstOrNull { it.id == id }
        override suspend fun findByLinkedTransactionId(transactionId: String): VehicleEventEntity? =
            events.firstOrNull { it.linkedTransactionId == transactionId }
        override suspend fun upsertEvent(event: VehicleEventEntity) { events.add(event) }
        override suspend fun deleteDemoVehicleEvents() { events.removeAll { it.isDemoData } }
        override suspend fun deleteDemoVehicles() { vehicles.removeAll { it.isDemoData } }
    }

    private class FakePeriodDao : PeriodDao {
        val periods = mutableListOf<FinancialPeriodEntity>()
        override fun observePeriods(): Flow<List<FinancialPeriodEntity>> = MutableStateFlow(periods)
        override suspend fun getPeriodsOnce(): List<FinancialPeriodEntity> = periods.toList()
        override suspend fun upsert(period: FinancialPeriodEntity) {
            periods.removeAll { it.periodKey == period.periodKey }
            periods.add(period)
        }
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

    @Test
    fun `adx gateway enforces unidirectional origin, idempotency, partial import, and closed period conflicts`() = runTest {
        val importDao = FakeAdxImportDao()
        val vehicleDao = FakeVehicleDao()
        val periodDao = FakePeriodDao()
        val auditDao = FakeAuditLogDao()
        val gateway = AdxIntegrationGateway(
            adxImportDao = importDao,
            vehicleDao = vehicleDao,
            periodDao = periodDao,
            auditLogDao = auditDao
        )
        val now = System.currentTimeMillis()

        // 1. Rejects non-AUTOVEX source (strictly unidirectional AUTOVEX_2_0 -> VexFin)
        val invalidSource = AdxEnvelope(
            packageId = "PKG-BAD",
            sourceApp = "UNKNOWN_APP",
            exportedAtMillis = now,
            checksum = "CHK",
            items = listOf(
                AdxPayloadItem.FuelRecord("R1", "V1", now, 10_000L, 20.0, 1000.0)
            )
        )
        assertEquals(AdxReceiptStatus.REJECTED, gateway.processEnvelope(invalidSource, dryRun = false).status)

        // 2. Accepts valid toll record with original source and produces ADX Receipt
        val validEnvelope = AdxEnvelope(
            packageId = "PKG-001",
            exportedAtMillis = now,
            checksum = "SHA256-001",
            items = listOf(
                AdxPayloadItem.TollRecord(
                    externalRecordId = "AVX-TOLL-01",
                    externalVehicleId = "V1",
                    eventDateMillis = now,
                    amountCents = 1480L,
                    originalTollSource = "Sem Parar"
                )
            )
        )
        val firstReceipt = gateway.processEnvelope(validEnvelope, dryRun = false)
        assertEquals(AdxReceiptStatus.ACCEPTED, firstReceipt.status)
        assertEquals(1, firstReceipt.acceptedCount)
        assertEquals(1, vehicleDao.events.size)

        // 3. Reprocessing same package is idempotent (0 duplicates created)
        val repeatReceipt = gateway.processEnvelope(validEnvelope, dryRun = false)
        assertEquals(0, repeatReceipt.acceptedCount)
        assertEquals(1, repeatReceipt.skippedDuplicateCount)
        assertEquals(AdxItemOutcome.SKIPPED_DUPLICATE, repeatReceipt.itemReceipts.first().outcome)
        assertEquals(1, vehicleDao.events.size)

        // 4. Closed period produces conflict requiring manual resolution
        val currentKey = CurrencyFormatter.formatMonthKey(now)
        periodDao.upsert(FinancialPeriodEntity(periodKey = currentKey, status = PeriodStatus.CLOSED))
        val lockedEnvelope = AdxEnvelope(
            packageId = "PKG-002",
            exportedAtMillis = now,
            checksum = "SHA256-002",
            items = listOf(
                AdxPayloadItem.MaintenanceRecord(
                    externalRecordId = "AVX-MNT-02",
                    externalVehicleId = "V1",
                    eventDateMillis = now,
                    amountCents = 42_000L,
                    serviceSummary = "Troca de pastilhas"
                )
            )
        )
        val conflictReceipt = gateway.processEnvelope(lockedEnvelope, dryRun = false)
        assertEquals(AdxReceiptStatus.CONFLICT_PENDING, conflictReceipt.status)
        assertEquals(1, conflictReceipt.conflictCount)
        assertEquals(AdxConflictType.CLOSED_PERIOD_CONFLICT, conflictReceipt.conflicts.first().type)
        assertTrue(auditDao.logs.isNotEmpty())
    }

    @Test
    fun `adx gateway persists zero items when allowPartialImport is false and any item conflicts`() = runTest {
        val importDao = FakeAdxImportDao()
        val vehicleDao = FakeVehicleDao()
        val periodDao = FakePeriodDao()
        val auditDao = FakeAuditLogDao()
        val gateway = AdxIntegrationGateway(
            adxImportDao = importDao,
            vehicleDao = vehicleDao,
            periodDao = periodDao,
            auditLogDao = auditDao
        )

        val cal = java.util.Calendar.getInstance()
        cal.set(2026, java.util.Calendar.FEBRUARY, 10, 10, 0, 0)
        val openDate = cal.timeInMillis
        cal.set(2026, java.util.Calendar.JANUARY, 10, 10, 0, 0)
        val closedDate = cal.timeInMillis

        periodDao.upsert(
            FinancialPeriodEntity(
                periodKey = CurrencyFormatter.formatMonthKey(closedDate),
                status = PeriodStatus.CLOSED
            )
        )

        val atomicEnvelope = AdxEnvelope(
            packageId = "PKG-ATOMIC-01",
            exportedAtMillis = openDate,
            checksum = "SHA256-ATOMIC",
            allowPartialImport = false,
            items = listOf(
                // Valid item comes FIRST
                AdxPayloadItem.FuelRecord("AVX-ATOM-1", "V1", openDate, 20_000L, 35.0, 12000.0),
                // Conflicting closed-period item comes SECOND
                AdxPayloadItem.MaintenanceRecord("AVX-ATOM-2", "V1", closedDate, 50_000L, "Revisão")
            )
        )

        val receipt = gateway.processEnvelope(atomicEnvelope, dryRun = false)
        assertEquals(AdxReceiptStatus.CONFLICT_PENDING, receipt.status)
        assertEquals(0, receipt.acceptedCount)
        assertEquals(1, receipt.conflictCount)
        // Strict atomicity: first valid item must NOT have been persisted
        assertEquals(0, vehicleDao.events.size)
        assertEquals(null, importDao.findByExternalId("AVX-ATOM-1"))
    }
}
