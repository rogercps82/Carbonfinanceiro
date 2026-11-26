package com.example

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
import com.example.domain.backup.DatabaseOccupancyCounts
import com.example.domain.backup.DatabaseOccupancyResult
import com.example.domain.backup.VexFinBackupCodec
import com.example.domain.backup.VexFinBackupContract
import com.example.domain.backup.VexFinBackupEncodeResult
import com.example.domain.backup.VexFinBackupPayload
import com.example.domain.backup.VexFinBackupPublicAdxPairing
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
import com.example.integration.adx.AdxCanonicalJson
import com.example.integration.adx.AdxCryptoSecurity
import com.example.integration.adx.AdxJsonValue
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class VexFinBackupCodecAndRestoreTest {

    private val fixedTimestamp = 1_776_211_200_000L // 2026-04-15T00:00:00Z
    private val sampleAttachmentBytes = "PDF-COMPROVANTE-PEDAGIO-VEXFIN-001".toByteArray(StandardCharsets.UTF_8)
    private val sampleAttachmentSha256 = AdxCryptoSecurity.sha256Hex(sampleAttachmentBytes)

    private fun buildRichFixture(): Pair<VexFinBackupPayload, Map<String, ByteArray>> {
        val accChecking = AccountEntity(
            id = "acc-checking-01",
            name = "Conta Corrente Principal",
            institution = "Banco Vex",
            type = AccountType.CHECKING,
            initialBalanceCents = 250_000L,
            creditLimitCents = 0L,
            closingDay = null,
            dueDay = null,
            lastFourDigits = "1024",
            isActive = true,
            isDemoData = false,
            syncState = SyncState.LOCAL_ONLY,
            syncVersion = 2,
            updatedAtMillis = fixedTimestamp
        )
        val accArchived = AccountEntity(
            id = "acc-old-inactive",
            name = "Cartão Encerrado",
            institution = "Banco Antigo",
            type = AccountType.CREDIT_CARD,
            initialBalanceCents = 0L,
            creditLimitCents = 500_000L,
            closingDay = 20,
            dueDay = 5,
            lastFourDigits = "9988",
            isActive = false,
            isDemoData = false,
            syncState = SyncState.SYNCED,
            syncVersion = 4,
            updatedAtMillis = fixedTimestamp - 86_400_000L
        )

        val catFood = CategoryEntity(
            id = "cat_exp_food",
            name = "Alimentação",
            type = TransactionType.EXPENSE,
            iconKey = "restaurant",
            colorHex = 0xFFFF6B6BL,
            isVehicleCategory = false,
            isCustom = false,
            isArchived = false
        )
        val catReimb = CategoryEntity(
            id = "cat_inc_reimb",
            name = "Reembolso Deslocamento",
            type = TransactionType.INCOME,
            iconKey = "directions_car",
            colorHex = 0xFF10B981L,
            isVehicleCategory = true,
            isCustom = false,
            isArchived = false
        )
        val catTransfer = CategoryEntity(
            id = "cat_trf_internal",
            name = "Transferência Interna",
            type = TransactionType.TRANSFER,
            iconKey = "swap_horiz",
            colorHex = 0xFF94A3B8L,
            isVehicleCategory = false,
            isCustom = false,
            isArchived = false
        )
        val catCustomArchived = CategoryEntity(
            id = "cat-custom-archived-01",
            name = "Projetos Especiais",
            type = TransactionType.EXPENSE,
            iconKey = "star",
            colorHex = 0xFF38BDF8L,
            isVehicleCategory = false,
            isCustom = true,
            isArchived = true
        )

        val vehicle = VehicleEntity(
            id = "veh-corolla-01",
            name = "Corolla Cross",
            plate = "VEX-4A26",
            odometerKm = 41_250.5,
            reimbursementRatePerKmCents = 150L,
            externalVehicleId = "avx-veh-001",
            isDemoData = false,
            updatedAtMillis = fixedTimestamp
        )

        val txInst1 = TransactionEntity(
            id = "tx-inst-1",
            title = "Revisão Geral (1/2)",
            notes = "Parcela 1",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 45_000L,
            effectiveAmountCents = 45_000L,
            competencyDateMillis = fixedTimestamp - 10 * 86_400_000L,
            dueDateMillis = fixedTimestamp - 10 * 86_400_000L,
            settlementDateMillis = fixedTimestamp - 10 * 86_400_000L,
            categoryId = catCustomArchived.id,
            accountId = accArchived.id,
            destinationAccountId = null,
            recurrence = RecurrenceFrequency.NONE,
            installmentIndex = 1,
            installmentTotal = 2,
            installmentGroupId = "grp-rev-2026",
            vehicleId = vehicle.id,
            vehicleCostType = VehicleCostType.MAINTENANCE,
            reimbursementId = null,
            externalSource = ExternalSourceSystem.MANUAL,
            externalRecordId = null,
            isDemoData = false,
            syncState = SyncState.LOCAL_ONLY,
            syncVersion = 1,
            createdAtMillis = fixedTimestamp - 10 * 86_400_000L,
            updatedAtMillis = fixedTimestamp - 10 * 86_400_000L
        )
        val txInst2 = TransactionEntity(
            id = "tx-inst-2",
            title = "Revisão Geral (2/2)",
            notes = "Parcela 2",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.PLANNED,
            plannedAmountCents = 45_000L,
            effectiveAmountCents = 0L,
            competencyDateMillis = fixedTimestamp + 20 * 86_400_000L,
            dueDateMillis = fixedTimestamp + 20 * 86_400_000L,
            settlementDateMillis = null,
            categoryId = catCustomArchived.id,
            accountId = accArchived.id,
            destinationAccountId = null,
            recurrence = RecurrenceFrequency.NONE,
            installmentIndex = 2,
            installmentTotal = 2,
            installmentGroupId = "grp-rev-2026",
            vehicleId = vehicle.id,
            vehicleCostType = VehicleCostType.MAINTENANCE,
            reimbursementId = null,
            externalSource = ExternalSourceSystem.MANUAL,
            externalRecordId = null,
            isDemoData = false,
            syncState = SyncState.LOCAL_ONLY,
            syncVersion = 1,
            createdAtMillis = fixedTimestamp - 10 * 86_400_000L,
            updatedAtMillis = fixedTimestamp - 10 * 86_400_000L
        )
        val txCancelled = TransactionEntity(
            id = "tx-cancelled-01",
            title = "Lançamento Cancelado",
            notes = "Estorno lógico preservado",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.CANCELLED,
            plannedAmountCents = 12_500L,
            effectiveAmountCents = 0L,
            competencyDateMillis = fixedTimestamp - 5 * 86_400_000L,
            dueDateMillis = fixedTimestamp - 5 * 86_400_000L,
            settlementDateMillis = null,
            categoryId = catFood.id,
            accountId = accChecking.id,
            destinationAccountId = null,
            recurrence = RecurrenceFrequency.NONE,
            installmentIndex = 1,
            installmentTotal = 1,
            installmentGroupId = null,
            vehicleId = null,
            vehicleCostType = null,
            reimbursementId = null,
            externalSource = ExternalSourceSystem.MANUAL,
            externalRecordId = null,
            isDemoData = false,
            syncState = SyncState.LOCAL_ONLY,
            syncVersion = 2,
            createdAtMillis = fixedTimestamp - 5 * 86_400_000L,
            updatedAtMillis = fixedTimestamp - 4 * 86_400_000L
        )
        val txTransfer = TransactionEntity(
            id = "tx-transfer-01",
            title = "Pagamento Fatura Cartão",
            notes = "",
            type = TransactionType.TRANSFER,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 45_000L,
            effectiveAmountCents = 45_000L,
            competencyDateMillis = fixedTimestamp - 2 * 86_400_000L,
            dueDateMillis = fixedTimestamp - 2 * 86_400_000L,
            settlementDateMillis = fixedTimestamp - 2 * 86_400_000L,
            categoryId = catTransfer.id,
            accountId = accChecking.id,
            destinationAccountId = accArchived.id,
            recurrence = RecurrenceFrequency.NONE,
            installmentIndex = 1,
            installmentTotal = 1,
            installmentGroupId = null,
            vehicleId = null,
            vehicleCostType = null,
            reimbursementId = null,
            externalSource = ExternalSourceSystem.MANUAL,
            externalRecordId = null,
            isDemoData = false,
            syncState = SyncState.LOCAL_ONLY,
            syncVersion = 1,
            createdAtMillis = fixedTimestamp - 2 * 86_400_000L,
            updatedAtMillis = fixedTimestamp - 2 * 86_400_000L
        )
        val txReimbInflow = TransactionEntity(
            id = "tx-reimb-in-01",
            title = "Reembolso Viagem Cliente",
            notes = "Parcela 1:N ADX",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 15_000L,
            effectiveAmountCents = 15_000L,
            competencyDateMillis = fixedTimestamp - 86_400_000L,
            dueDateMillis = fixedTimestamp - 86_400_000L,
            settlementDateMillis = fixedTimestamp - 86_400_000L,
            categoryId = catReimb.id,
            accountId = accChecking.id,
            destinationAccountId = null,
            recurrence = RecurrenceFrequency.NONE,
            installmentIndex = 1,
            installmentTotal = 1,
            installmentGroupId = null,
            vehicleId = vehicle.id,
            vehicleCostType = VehicleCostType.TRIP,
            reimbursementId = "reimb_km_adx_01",
            externalSource = ExternalSourceSystem.AUTOVEX_ADX,
            externalRecordId = "avx-reimb-in-01",
            isDemoData = false,
            syncState = SyncState.SYNCED,
            syncVersion = 3,
            createdAtMillis = fixedTimestamp - 86_400_000L,
            updatedAtMillis = fixedTimestamp - 86_400_000L
        )

        val vehicleEvent = VehicleEventEntity(
            id = "ev-trip-01",
            vehicleId = vehicle.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Campinas -> São Paulo",
            distanceKm = 100.0,
            liters = 0.0,
            totalAmountCents = 0L,
            tollSource = null,
            eventDateMillis = fixedTimestamp - 3 * 86_400_000L,
            linkedTransactionId = txReimbInflow.id,
            externalSource = ExternalSourceSystem.AUTOVEX_ADX,
            externalRecordId = "avx-trip-001",
            isLegacyAggregated = false,
            isDemoData = false,
            createdAtMillis = fixedTimestamp - 3 * 86_400_000L
        )

        val reimbursement = ReimbursementEntity(
            id = "reimb_km_adx_01",
            vehicleId = vehicle.id,
            vehicleEventId = vehicleEvent.id,
            description = "Reembolso KM 100km",
            distanceKm = 100.0,
            ratePerKmCents = 150L,
            amountDueCents = 15_000L,
            amountRequestedCents = 15_000L,
            amountReceivedCents = 15_000L,
            status = ReimbursementStatus.RECEIVED,
            linkedCashFlowTransactionId = txReimbInflow.id,
            isDemoData = false,
            createdAtMillis = fixedTimestamp - 3 * 86_400_000L,
            updatedAtMillis = fixedTimestamp - 86_400_000L
        )

        val period = FinancialPeriodEntity(
            periodKey = "2026-03",
            status = PeriodStatus.CLOSED,
            closedAtMillis = fixedTimestamp - 15 * 86_400_000L,
            notes = "Fechamento mensal conciliado"
        )

        val auditLog = AuditLogEntity(
            id = "audit-01",
            entityType = "REIMBURSEMENT",
            entityId = reimbursement.id,
            action = "REQUEST",
            summary = "Solicitação registrada em 12/04/2026",
            actor = "USUARIO_LOCAL",
            timestampMillis = fixedTimestamp - 3 * 86_400_000L
        )

        val adxImportLog = AdxImportLogEntity(
            id = "adx-imp-01",
            packageId = "pkg-adx-2026-01",
            recordExternalId = "avx-ext-rec-001",
            recordType = "TRIP",
            checksum = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            importStatus = "ACCEPTED",
            localEntityId = vehicleEvent.id,
            conflictReason = null,
            importedAtMillis = fixedTimestamp - 3 * 86_400_000L
        )

        val adxPkgHistory = AdxPackageHistoryEntity(
            packageId = "pkg-adx-2026-01",
            sourceApp = "AUTOVEX_2_0",
            protocolVersion = "1.0",
            syncType = "INCREMENTAL",
            profile = "FINANCIAL_CORE",
            packageDigest = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            overallStatus = "ACCEPTED",
            confirmedCursor = "cursor-0042",
            acceptedCount = 2,
            updatedCount = 0,
            duplicateCount = 0,
            deletedCount = 0,
            rejectedCount = 0,
            conflictCount = 0,
            processedAtMillis = fixedTimestamp - 3 * 86_400_000L
        )

        val adxMapping = AdxEntityMappingEntity(
            syncUuid = "550e8400-e29b-41d4-a716-446655440000",
            sourceApp = "AUTOVEX_2_0",
            entityType = "trip_records",
            localTable = "vehicle_events",
            localEntityId = vehicleEvent.id,
            secondaryLocalId = reimbursement.id,
            contentDigest = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
            recordVersion = 2L,
            lastChangeId = "chg-001",
            lastPackageId = adxPkgHistory.packageId,
            isDeleted = false,
            metadataJson = "{\"route\":\"Campinas-SP\"}",
            updatedAtMillis = fixedTimestamp - 3 * 86_400_000L
        )

        val adxConflict = AdxConflictEntity(
            id = "adx-conf-01",
            packageId = adxPkgHistory.packageId,
            changeId = "chg-002",
            syncUuid = adxMapping.syncUuid,
            entityType = "trip_records",
            conflictCode = "PERIOD_CLOSED",
            reason = "Período 2026-03 fechado.",
            resolutionStatus = "RESOLVED",
            createdAtMillis = fixedTimestamp - 3 * 86_400_000L
        )

        val adxReceipt = AdxReceiptHistoryEntity(
            receiptId = "rcpt-adx-01",
            packageId = adxPkgHistory.packageId,
            sourceApp = "VEXFIN",
            destinationApp = "AUTOVEX_2_0",
            protocolVersion = "1.0",
            syncType = "INCREMENTAL",
            overallStatus = "ACCEPTED",
            confirmedCursor = "cursor-0042",
            packageDigest = adxPkgHistory.packageDigest,
            receiptJson = "{\"receiptId\":\"rcpt-adx-01\"}",
            signatureBase64 = "MEUCIQCSampleSignatureBase64==",
            createdAtMillis = fixedTimestamp - 3 * 86_400_000L
        )

        val adxAttachment = AdxAttachmentEntity(
            attachmentId = "att-toll-01.pdf",
            relatedSyncUuid = adxMapping.syncUuid,
            originalName = "comprovante_pedagio.pdf",
            mimeType = "application/pdf",
            sizeBytes = sampleAttachmentBytes.size.toLong(),
            sha256 = sampleAttachmentSha256,
            localPrivatePath = "/data/user/0/com.aistudio.vexfin/files/adx_attachments/att-toll-01.pdf",
            packageId = adxPkgHistory.packageId,
            importedAtMillis = fixedTimestamp - 3 * 86_400_000L
        )

        val publicPairing = VexFinBackupPublicAdxPairing(
            trustedSenderSourceApp = "AUTOVEX_2_0",
            trustedSenderPublicKeyBase64 = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEPublicKeySampleOnly==",
            trustedSenderFingerprint = "A1B2C3D4E5F60718"
        )

        val payload = VexFinBackupPayload(
            accounts = listOf(accChecking, accArchived),
            categories = listOf(catFood, catReimb, catTransfer, catCustomArchived),
            transactions = listOf(txInst1, txInst2, txCancelled, txTransfer, txReimbInflow),
            vehicles = listOf(vehicle),
            vehicleEvents = listOf(vehicleEvent),
            reimbursements = listOf(reimbursement),
            financialPeriods = listOf(period),
            auditLogs = listOf(auditLog),
            adxImportLogs = listOf(adxImportLog),
            adxPackageHistory = listOf(adxPkgHistory),
            adxEntityMappings = listOf(adxMapping),
            adxConflicts = listOf(adxConflict),
            adxReceiptHistory = listOf(adxReceipt),
            adxAttachments = listOf(adxAttachment),
            publicAdxPairing = publicPairing
        )
        return payload to mapOf(adxAttachment.attachmentId to sampleAttachmentBytes)
    }

    private fun extractZipEntries(zipBytes: ByteArray): LinkedHashMap<String, ByteArray> {
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                entries[e.name] = zis.readBytes()
                zis.closeEntry()
            }
        }
        return entries
    }

    private fun buildRawZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos, StandardCharsets.UTF_8).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name).apply { time = fixedTimestamp })
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    /**
     * Constrói um arquivo ZIP válido (método STORED) permitindo explicitamente nomes de entrada
     * duplicados, pois `ZipOutputStream` da JDK recusa duplicatas ao gravar.
     */
    private fun buildRawZipAllowingDuplicates(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        val centralDir = ByteArrayOutputStream()
        var localOffset = 0

        fun putLe16(buf: ByteArrayOutputStream, v: Int) {
            val b = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()
            buf.write(b)
        }
        fun putLe32(buf: ByteArrayOutputStream, v: Long) {
            val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v.toInt()).array()
            buf.write(b)
        }

        entries.forEach { (name, data) ->
            val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
            val crc = CRC32().apply { update(data) }.value
            val entryOffset = localOffset

            // Local file header (0x04034b50)
            putLe32(out, 0x04034b50L)
            putLe16(out, 20) // version needed
            putLe16(out, 0x0800) // UTF-8 flag
            putLe16(out, 0) // STORED
            putLe16(out, 0) // mod time
            putLe16(out, 0) // mod date
            putLe32(out, crc)
            putLe32(out, data.size.toLong())
            putLe32(out, data.size.toLong())
            putLe16(out, nameBytes.size)
            putLe16(out, 0) // extra length
            out.write(nameBytes)
            out.write(data)
            localOffset += 30 + nameBytes.size + data.size

            // Central directory header (0x02014b50)
            putLe32(centralDir, 0x02014b50L)
            putLe16(centralDir, 20) // version made by
            putLe16(centralDir, 20) // version needed
            putLe16(centralDir, 0x0800) // UTF-8 flag
            putLe16(centralDir, 0) // STORED
            putLe16(centralDir, 0) // mod time
            putLe16(centralDir, 0) // mod date
            putLe32(centralDir, crc)
            putLe32(centralDir, data.size.toLong())
            putLe32(centralDir, data.size.toLong())
            putLe16(centralDir, nameBytes.size)
            putLe16(centralDir, 0) // extra
            putLe16(centralDir, 0) // comment
            putLe16(centralDir, 0) // disk start
            putLe16(centralDir, 0) // internal attrs
            putLe32(centralDir, 0) // external attrs
            putLe32(centralDir, entryOffset.toLong())
            centralDir.write(nameBytes)
        }

        val cdBytes = centralDir.toByteArray()
        out.write(cdBytes)

        // End of central directory record (0x06054b50)
        putLe32(out, 0x06054b50L)
        putLe16(out, 0)
        putLe16(out, 0)
        putLe16(out, entries.size)
        putLe16(out, entries.size)
        putLe32(out, cdBytes.size.toLong())
        putLe32(out, localOffset.toLong())
        putLe16(out, 0)
        return out.toByteArray()
    }

    private fun repackWithRecomputedIntegrity(entries: Map<String, ByteArray>): ByteArray {
        val hashes = linkedMapOf<String, String>()
        entries.entries
            .filter { it.key != VexFinBackupContract.ENTRY_INTEGRITY }
            .sortedBy { it.key }
            .forEach { (k, v) -> hashes[k] = AdxCryptoSecurity.sha256Hex(v) }
        val root = VexFinBackupCodec.computeRootSha256(hashes)
        val integrityJson = AdxCanonicalJson.canonicalize(
            AdxJsonValue.Obj(
                mapOf(
                    "algorithm" to AdxJsonValue.Str(VexFinBackupContract.HASH_ALGORITHM),
                    "framing" to AdxJsonValue.Str(VexFinBackupContract.ROOT_HASH_FRAMING),
                    "entryHashes" to AdxJsonValue.Obj(hashes.mapValues { AdxJsonValue.Str(it.value) }),
                    "rootSha256" to AdxJsonValue.Str(root)
                )
            )
        ).toByteArray(StandardCharsets.UTF_8)
        val updated = entries.toMutableMap()
        updated[VexFinBackupContract.ENTRY_INTEGRITY] = integrityJson
        return buildRawZip(updated.entries.sortedBy { it.key }.map { it.key to it.value })
    }

    // 1 & 2. Round-trip do arquivo .vexfin + Preservação integral dos dados e IDs
    @Test
    fun `roundTrip preserves all 14 Room tables IDs attachments and public ADX pairing deterministically`() {
        val (payload, attachments) = buildRichFixture()

        val encode1 = VexFinBackupCodec.encode(
            payload = payload,
            appVersion = "1.0",
            createdAtMillis = fixedTimestamp,
            attachmentBinaries = attachments
        )
        val encode2 = VexFinBackupCodec.encode(
            payload = payload.copy(
                accounts = payload.accounts.reversed(),
                transactions = payload.transactions.reversed()
            ),
            appVersion = "1.0",
            createdAtMillis = fixedTimestamp,
            attachmentBinaries = attachments
        )

        assertTrue(encode1 is VexFinBackupEncodeResult.Success)
        assertTrue(encode2 is VexFinBackupEncodeResult.Success)
        val ok1 = encode1 as VexFinBackupEncodeResult.Success
        val ok2 = encode2 as VexFinBackupEncodeResult.Success

        // Determinismo: ordenação canônica gera o mesmo rootSha256 e mesmo arquivo byte-a-byte
        assertEquals(ok1.integrity.rootSha256, ok2.integrity.rootSha256)
        assertEquals(ok1.archiveSha256, ok2.archiveSha256)
        assertArrayEquals(ok1.bytes, ok2.bytes)

        val decoded = VexFinBackupCodec.decodeAndValidate(ok1.bytes)
        assertTrue("Esperado backup válido, mas falhou: $decoded", decoded is VexFinBackupValidationResult.Valid)
        val parsed = (decoded as VexFinBackupValidationResult.Valid).backup

        assertEquals(VexFinBackupContract.FORMAT_IDENTIFIER, parsed.manifest.format)
        assertEquals(VexFinBackupContract.FORMAT_VERSION, parsed.manifest.formatVersion)
        assertEquals(VexFinBackupContract.SUPPORTED_SCHEMA_VERSION, parsed.manifest.schemaVersion)
        assertEquals("1.0", parsed.manifest.appVersion)
        assertEquals(fixedTimestamp, parsed.manifest.createdAtMillis)
        assertEquals(payload.computeTableCounts(), parsed.manifest.recordCounts)
        assertEquals(1, parsed.manifest.attachments.size)

        // Preservação exata de todas as 14 tabelas e IDs originais
        assertEquals(payload.accounts.sortedBy { it.id }, parsed.payload.accounts)
        assertEquals(payload.categories.sortedBy { it.id }, parsed.payload.categories)
        assertEquals(payload.transactions.sortedBy { it.id }, parsed.payload.transactions)
        assertEquals(payload.vehicles.sortedBy { it.id }, parsed.payload.vehicles)
        assertEquals(payload.vehicleEvents.sortedBy { it.id }, parsed.payload.vehicleEvents)
        assertEquals(payload.reimbursements.sortedBy { it.id }, parsed.payload.reimbursements)
        assertEquals(payload.financialPeriods.sortedBy { it.periodKey }, parsed.payload.financialPeriods)
        assertEquals(payload.auditLogs.sortedBy { it.id }, parsed.payload.auditLogs)
        assertEquals(payload.adxImportLogs.sortedBy { it.id }, parsed.payload.adxImportLogs)
        assertEquals(payload.adxPackageHistory.sortedBy { it.packageId }, parsed.payload.adxPackageHistory)
        assertEquals(payload.adxEntityMappings.sortedBy { it.syncUuid }, parsed.payload.adxEntityMappings)
        assertEquals(payload.adxConflicts.sortedBy { it.id }, parsed.payload.adxConflicts)
        assertEquals(payload.adxReceiptHistory.sortedBy { it.receiptId }, parsed.payload.adxReceiptHistory)
        assertEquals(payload.adxAttachments.sortedBy { it.attachmentId }, parsed.payload.adxAttachments)
        assertEquals(payload.publicAdxPairing, parsed.payload.publicAdxPairing)
        assertArrayEquals(sampleAttachmentBytes, parsed.attachmentBinaries["att-toll-01.pdf"])
    }

    // 3. Verificação de SHA-256 individual e root hash determinístico
    @Test
    fun `sha256 entry hashes and deterministic root hash match archive contents`() {
        val (payload, attachments) = buildRichFixture()
        val encoded = VexFinBackupCodec.encode(payload, "1.0", fixedTimestamp, attachments) as VexFinBackupEncodeResult.Success
        val entries = extractZipEntries(encoded.bytes)

        assertTrue(entries.containsKey(VexFinBackupContract.ENTRY_MANIFEST))
        assertTrue(entries.containsKey(VexFinBackupContract.ENTRY_DATA))
        assertTrue(entries.containsKey(VexFinBackupContract.ENTRY_INTEGRITY))
        assertTrue(entries.containsKey("attachments/att-toll-01.pdf"))

        encoded.integrity.entryHashes.forEach { (path, declaredHash) ->
            val actualHash = AdxCryptoSecurity.sha256Hex(entries.getValue(path))
            assertEquals("Hash divergente para $path", actualHash, declaredHash)
        }
        assertEquals(
            VexFinBackupCodec.computeRootSha256(encoded.integrity.entryHashes),
            encoded.integrity.rootSha256
        )
    }

    // 4. Detecção de adulteração (data.json alterado ou rootSha256 alterado)
    @Test
    fun `tampered data or root hash is rejected`() {
        val (payload, attachments) = buildRichFixture()
        val encoded = VexFinBackupCodec.encode(payload, "1.0", fixedTimestamp, attachments) as VexFinBackupEncodeResult.Success
        val entries = extractZipEntries(encoded.bytes)

        // Adulterar 1 caractere em data.json sem atualizar integrity.json
        val tamperedData = String(entries.getValue(VexFinBackupContract.ENTRY_DATA), StandardCharsets.UTF_8)
            .replace("Corolla Cross", "Corolla Fraud")
            .toByteArray(StandardCharsets.UTF_8)
        val tamperedEntries = entries.toMutableMap().apply { put(VexFinBackupContract.ENTRY_DATA, tamperedData) }
        val tamperedZip = buildRawZip(tamperedEntries.map { it.key to it.value })

        val resultData = VexFinBackupCodec.decodeAndValidate(tamperedZip)
        assertTrue(resultData is VexFinBackupValidationResult.Invalid)
        assertTrue((resultData as VexFinBackupValidationResult.Invalid).errors.any { it.contains("SHA-256") })

        // Adulterar apenas rootSha256 em integrity.json
        val badIntegrity = String(entries.getValue(VexFinBackupContract.ENTRY_INTEGRITY), StandardCharsets.UTF_8)
            .replace(encoded.integrity.rootSha256, "0".repeat(64))
            .toByteArray(StandardCharsets.UTF_8)
        val tamperedRootEntries = entries.toMutableMap().apply { put(VexFinBackupContract.ENTRY_INTEGRITY, badIntegrity) }
        val tamperedRootZip = buildRawZip(tamperedRootEntries.map { it.key to it.value })

        val resultRoot = VexFinBackupCodec.decodeAndValidate(tamperedRootZip)
        assertTrue(resultRoot is VexFinBackupValidationResult.Invalid)
        assertTrue((resultRoot as VexFinBackupValidationResult.Invalid).errors.any { it.contains("rootSha256") })
    }

    // 5. JSON corrompido
    @Test
    fun `corrupted json in data or manifest is rejected`() {
        val (payload, attachments) = buildRichFixture()
        val encoded = VexFinBackupCodec.encode(payload, "1.0", fixedTimestamp, attachments) as VexFinBackupEncodeResult.Success
        val entries = extractZipEntries(encoded.bytes)

        val brokenDataEntries = entries.toMutableMap().apply {
            put(VexFinBackupContract.ENTRY_DATA, "{\"accounts\": [corrupted".toByteArray(StandardCharsets.UTF_8))
        }
        val zipWithBrokenData = repackWithRecomputedIntegrity(brokenDataEntries)

        val result = VexFinBackupCodec.decodeAndValidate(zipWithBrokenData)
        assertTrue(result is VexFinBackupValidationResult.Invalid)
        assertTrue((result as VexFinBackupValidationResult.Invalid).errors.any { it.contains("data.json corrompido") })
    }

    // 6. Versão incompatível (formatVersion e schemaVersion)
    @Test
    fun `incompatible formatVersion or schemaVersion is rejected`() {
        val (payload, attachments) = buildRichFixture()
        val encoded = VexFinBackupCodec.encode(payload, "1.0", fixedTimestamp, attachments) as VexFinBackupEncodeResult.Success
        val entries = extractZipEntries(encoded.bytes)

        val manifestStr = String(entries.getValue(VexFinBackupContract.ENTRY_MANIFEST), StandardCharsets.UTF_8)

        val badFormatVerEntries = entries.toMutableMap().apply {
            put(
                VexFinBackupContract.ENTRY_MANIFEST,
                manifestStr.replace("\"formatVersion\":1", "\"formatVersion\":2").toByteArray(StandardCharsets.UTF_8)
            )
        }
        val badFormatRes = VexFinBackupCodec.decodeAndValidate(repackWithRecomputedIntegrity(badFormatVerEntries))
        assertTrue(badFormatRes is VexFinBackupValidationResult.Invalid)
        assertTrue((badFormatRes as VexFinBackupValidationResult.Invalid).errors.any { it.contains("Versão do formato") })

        val badSchemaVerEntries = entries.toMutableMap().apply {
            put(
                VexFinBackupContract.ENTRY_MANIFEST,
                manifestStr.replace("\"schemaVersion\":3", "\"schemaVersion\":99").toByteArray(StandardCharsets.UTF_8)
            )
        }
        val badSchemaRes = VexFinBackupCodec.decodeAndValidate(repackWithRecomputedIntegrity(badSchemaVerEntries))
        assertTrue(badSchemaRes is VexFinBackupValidationResult.Invalid)
        assertTrue((badSchemaRes as VexFinBackupValidationResult.Invalid).errors.any { it.contains("schema Room incompatível") })
    }

    // 7. Entradas ZIP duplicadas
    @Test
    fun `duplicate zip entries are rejected`() {
        val (payload, attachments) = buildRichFixture()
        val encoded = VexFinBackupCodec.encode(payload, "1.0", fixedTimestamp, attachments) as VexFinBackupEncodeResult.Success
        val entries = extractZipEntries(encoded.bytes)

        val dupList = entries.map { it.key to it.value }.toMutableList()
        dupList.add(VexFinBackupContract.ENTRY_DATA to entries.getValue(VexFinBackupContract.ENTRY_DATA))
        val dupZip = buildRawZipAllowingDuplicates(dupList)

        val result = VexFinBackupCodec.decodeAndValidate(dupZip)
        assertTrue(result is VexFinBackupValidationResult.Invalid)
        assertTrue((result as VexFinBackupValidationResult.Invalid).errors.any { it.contains("duplicada") })
    }

    // 8. Tentativa de ZIP Slip
    @Test
    fun `zip slip traversal and absolute paths are rejected`() {
        val maliciousPaths = listOf(
            "../evil.json",
            "attachments/../../evil.bin",
            "/etc/passwd",
            "attachments\\evil.bin"
        )
        maliciousPaths.forEach { badPath ->
            val badZip = buildRawZip(listOf(badPath to "malicious".toByteArray(StandardCharsets.UTF_8)))
            val result = VexFinBackupCodec.decodeAndValidate(badZip)
            assertTrue("Caminho malicioso '$badPath' deveria ser rejeitado", result is VexFinBackupValidationResult.Invalid)
        }
    }

    // 9. Referências lógicas inválidas entre entidades
    @Test
    fun `broken logical foreign keys are rejected`() {
        val (payload, attachments) = buildRichFixture()

        val brokenAccountRef = payload.copy(
            transactions = payload.transactions.map { tx ->
                if (tx.id == "tx-cancelled-01") tx.copy(accountId = "acc-inexistente") else tx
            }
        )
        val enc1 = VexFinBackupCodec.encode(brokenAccountRef, "1.0", fixedTimestamp, attachments)
        assertTrue(enc1 is VexFinBackupEncodeResult.Failure)
        assertTrue((enc1 as VexFinBackupEncodeResult.Failure).errors.any { it.contains("accountId") })

        val brokenEventRef = payload.copy(
            reimbursements = payload.reimbursements.map { r ->
                r.copy(vehicleEventId = "ev-inexistente")
            }
        )
        val enc2 = VexFinBackupCodec.encode(brokenEventRef, "1.0", fixedTimestamp, attachments)
        assertTrue(enc2 is VexFinBackupEncodeResult.Failure)
        assertTrue((enc2 as VexFinBackupEncodeResult.Failure).errors.any { it.contains("vehicleEventId") })
    }

    // 10. Duplicidade de adx_import_logs.recordExternalId (e PK duplicada)
    @Test
    fun `duplicate adx_import_logs recordExternalId and duplicate primary keys are rejected`() {
        val (payload, attachments) = buildRichFixture()
        val existingLog = payload.adxImportLogs.first()

        val dupExternalIdPayload = payload.copy(
            adxImportLogs = listOf(
                existingLog,
                existingLog.copy(id = "adx-imp-02") // mesmo recordExternalId!
            )
        )
        val encDupExt = VexFinBackupCodec.encode(dupExternalIdPayload, "1.0", fixedTimestamp, attachments)
        assertTrue(encDupExt is VexFinBackupEncodeResult.Failure)
        assertTrue((encDupExt as VexFinBackupEncodeResult.Failure).errors.any { it.contains("recordExternalId") })

        val dupPkPayload = payload.copy(
            accounts = listOf(payload.accounts.first(), payload.accounts.first())
        )
        val encDupPk = VexFinBackupCodec.encode(dupPkPayload, "1.0", fixedTimestamp, attachments)
        assertTrue(encDupPk is VexFinBackupEncodeResult.Failure)
        assertTrue((encDupPk as VexFinBackupEncodeResult.Failure).errors.any { it.contains("Chave primária duplicada") })
    }

    // 11. Parcelamentos inconsistentes
    @Test
    fun `inconsistent installment metadata is rejected`() {
        val (payload, attachments) = buildRichFixture()

        // Caso A: installmentIndex > installmentTotal
        val outOfRange = payload.copy(
            transactions = payload.transactions.map { tx ->
                if (tx.id == "tx-inst-2") tx.copy(installmentIndex = 3, installmentTotal = 2) else tx
            }
        )
        val resA = VexFinBackupCodec.encode(outOfRange, "1.0", fixedTimestamp, attachments)
        assertTrue(resA is VexFinBackupEncodeResult.Failure)
        assertTrue((resA as VexFinBackupEncodeResult.Failure).errors.any { it.contains("Parcelamento inconsistente") })

        // Caso B: installmentTotal > 1 sem installmentGroupId
        val missingGroup = payload.copy(
            transactions = payload.transactions.map { tx ->
                if (tx.id == "tx-inst-1") tx.copy(installmentGroupId = null) else tx
            }
        )
        val resB = VexFinBackupCodec.encode(missingGroup, "1.0", fixedTimestamp, attachments)
        assertTrue(resB is VexFinBackupEncodeResult.Failure)
        assertTrue((resB as VexFinBackupEncodeResult.Failure).errors.any { it.contains("installmentGroupId ausente") })

        // Caso C: mesmo installmentGroupId com índices duplicados
        val dupIndex = payload.copy(
            transactions = payload.transactions.map { tx ->
                if (tx.id == "tx-inst-2") tx.copy(installmentIndex = 1) else tx
            }
        )
        val resC = VexFinBackupCodec.encode(dupIndex, "1.0", fixedTimestamp, attachments)
        assertTrue(resC is VexFinBackupEncodeResult.Failure)
        assertTrue((resC as VexFinBackupEncodeResult.Failure).errors.any { it.contains("parcela duplicada") })
    }

    // 12. Anexos ausentes ou com hash SHA-256 incorreto
    @Test
    fun `missing attachment or attachment with wrong sha256 is rejected`() {
        val (payload, attachments) = buildRichFixture()

        // Caso A: binário ausente no encode
        val missingAttRes = VexFinBackupCodec.encode(payload, "1.0", fixedTimestamp, emptyMap())
        assertTrue(missingAttRes is VexFinBackupEncodeResult.Failure)
        assertTrue((missingAttRes as VexFinBackupEncodeResult.Failure).errors.any { it.contains("Anexo ausente") })

        // Caso B: binário com conteúdo alterado (hash incorreto) na decodificação mesmo com integrity.json recalculado
        val encoded = VexFinBackupCodec.encode(payload, "1.0", fixedTimestamp, attachments) as VexFinBackupEncodeResult.Success
        val entries = extractZipEntries(encoded.bytes)
        val fakeBytes = "PDF-COMPROVANTE-ADULTERADO-0000000".toByteArray(StandardCharsets.UTF_8)
        assertEquals(sampleAttachmentBytes.size, fakeBytes.size)
        assertNotEquals(sampleAttachmentSha256, AdxCryptoSecurity.sha256Hex(fakeBytes))

        val alteredEntries = entries.toMutableMap().apply {
            put("attachments/att-toll-01.pdf", fakeBytes)
        }
        val repacked = repackWithRecomputedIntegrity(alteredEntries)
        val decodeRes = VexFinBackupCodec.decodeAndValidate(repacked)
        assertTrue(decodeRes is VexFinBackupValidationResult.Invalid)
        assertTrue((decodeRes as VexFinBackupValidationResult.Invalid).errors.any { it.contains("SHA-256") })
    }

    // Extras: Enum desconhecido, proibição de chave privada e contrato de ocupação (Seção 6)
    @Test
    fun `unknown enum and private key material are rejected`() {
        val (payload, attachments) = buildRichFixture()
        val encoded = VexFinBackupCodec.encode(payload, "1.0", fixedTimestamp, attachments) as VexFinBackupEncodeResult.Success
        val entries = extractZipEntries(encoded.bytes)

        val badEnumData = String(entries.getValue(VexFinBackupContract.ENTRY_DATA), StandardCharsets.UTF_8)
            .replace("\"status\":\"CANCELLED\"", "\"status\":\"UNKNOWN_STATUS\"")
            .toByteArray(StandardCharsets.UTF_8)
        val badEnumEntries = entries.toMutableMap().apply { put(VexFinBackupContract.ENTRY_DATA, badEnumData) }
        val badEnumRes = VexFinBackupCodec.decodeAndValidate(repackWithRecomputedIntegrity(badEnumEntries))
        assertTrue(badEnumRes is VexFinBackupValidationResult.Invalid)
        assertTrue((badEnumRes as VexFinBackupValidationResult.Invalid).errors.any { it.contains("Enum desconhecido") })

        val privateKeyPayload = payload.copy(
            publicAdxPairing = VexFinBackupPublicAdxPairing(
                trustedSenderSourceApp = "AUTOVEX_2_0",
                trustedSenderPublicKeyBase64 = "-----BEGIN PRIVATE KEY-----\nSECRET\n-----END PRIVATE KEY-----"
            )
        )
        val privRes = VexFinBackupCodec.encode(privateKeyPayload, "1.0", fixedTimestamp, attachments)
        assertTrue(privRes is VexFinBackupEncodeResult.Failure)
        assertTrue((privRes as VexFinBackupEncodeResult.Failure).errors.any { it.contains("chave privada") })
    }

    @Test
    fun `occupancy contract treats structural defaults as empty and both real and demo records as occupied`() {
        val onlyStructural = DatabaseOccupancyCounts(structuralDefaultCategoriesCount = 15)
        assertFalse(onlyStructural.hasOccupiedData)
        assertTrue(DatabaseOccupancyResult.fromCounts(onlyStructural) is DatabaseOccupancyResult.Empty)

        val onlyDemo = DatabaseOccupancyCounts(
            demoTransactionsCount = 1,
            structuralDefaultCategoriesCount = 15
        )
        assertTrue(onlyDemo.hasOccupiedData)
        assertTrue(DatabaseOccupancyResult.fromCounts(onlyDemo) is DatabaseOccupancyResult.Occupied)

        val realRecord = DatabaseOccupancyCounts(
            realAccountsCount = 1,
            structuralDefaultCategoriesCount = 15
        )
        assertTrue(realRecord.hasOccupiedData)
        assertTrue(DatabaseOccupancyResult.fromCounts(realRecord) is DatabaseOccupancyResult.Occupied)

        val queryError: DatabaseOccupancyResult = DatabaseOccupancyResult.QueryFailure("SQLite lock")
        assertFalse(queryError is DatabaseOccupancyResult.Empty)
    }
}
