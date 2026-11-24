package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.FinancialPeriodEntity
import com.example.data.local.VexFinDatabase
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.PeriodStatus
import com.example.integration.adx.AdxEnvelope
import com.example.integration.adx.AdxIntegrationGateway
import com.example.integration.adx.AdxItemOutcome
import com.example.integration.adx.AdxPayloadItem
import com.example.integration.adx.AdxReceiptStatus
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    private lateinit var db: VexFinDatabase

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, VexFinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `read app name string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("VexFin", appName)
    }

    @Test
    fun `adx gateway enforces idempotency and detects closed period conflicts`() = runTest {
        val gateway = AdxIntegrationGateway(
            adxImportDao = db.adxImportDao(),
            vehicleDao = db.vehicleDao(),
            periodDao = db.periodDao(),
            auditLogDao = db.auditLogDao()
        )
        val now = System.currentTimeMillis()
        val envelope = AdxEnvelope(
            packageId = "PKG-001",
            exportedAtMillis = now,
            checksum = "SHA256-TEST",
            items = listOf(
                AdxPayloadItem.TollRecord(
                    externalRecordId = "AVX-TOLL-100",
                    externalVehicleId = "V-01",
                    eventDateMillis = now,
                    amountCents = 1250L,
                    originalTollSource = "Sem Parar"
                )
            )
        )

        // First real import -> ACCEPTED
        val firstReceipt = gateway.processEnvelope(envelope, dryRun = false)
        assertEquals(AdxReceiptStatus.ACCEPTED, firstReceipt.status)
        assertEquals(1, firstReceipt.acceptedCount)

        // Second import of same package -> IDEMPOTENT (skipped duplicate, 0 accepted)
        val secondReceipt = gateway.processEnvelope(envelope, dryRun = false)
        assertEquals(0, secondReceipt.acceptedCount)
        assertEquals(1, secondReceipt.skippedDuplicateCount)
        assertEquals(AdxItemOutcome.SKIPPED_DUPLICATE, secondReceipt.itemReceipts.first().outcome)

        // Close current period and attempt a new record -> CONFLICT_PENDING
        val monthKey = CurrencyFormatter.formatMonthKey(now)
        db.periodDao().upsert(FinancialPeriodEntity(periodKey = monthKey, status = PeriodStatus.CLOSED))

        val conflictEnvelope = AdxEnvelope(
            packageId = "PKG-002",
            exportedAtMillis = now,
            checksum = "SHA256-TEST-2",
            items = listOf(
                AdxPayloadItem.MaintenanceRecord(
                    externalRecordId = "AVX-MNT-200",
                    externalVehicleId = "V-01",
                    eventDateMillis = now,
                    amountCents = 35000L,
                    serviceSummary = "Alinhamento"
                )
            )
        )
        val conflictReceipt = gateway.processEnvelope(conflictEnvelope, dryRun = false)
        assertEquals(AdxReceiptStatus.CONFLICT_PENDING, conflictReceipt.status)
        assertEquals(1, conflictReceipt.conflictCount)
    }
}
