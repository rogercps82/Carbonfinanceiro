package com.example.data.repository

import com.example.data.local.AccountEntity
import com.example.data.local.AdxImportLogEntity
import com.example.data.local.AuditLogEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.FinancialPeriodEntity
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEntity
import com.example.data.local.VehicleEventEntity
import com.example.data.local.VexFinDatabase
import com.example.domain.model.AccountType
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.PeriodStatus
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.DeduplicationResult
import com.example.domain.rules.FinancialRulesEngine
import com.example.domain.rules.PeriodGuardResult
import com.example.domain.rules.ValidationResult
import androidx.room.withTransaction
import com.example.data.local.AdxAttachmentEntity
import com.example.data.local.AdxConflictEntity
import com.example.data.local.AdxPackageHistoryEntity
import com.example.data.local.AdxReceiptHistoryEntity
import com.example.integration.adx.AdxCryptoSecurity
import com.example.integration.adx.AdxDiagnosticPreview
import com.example.integration.adx.AdxEnvelope
import com.example.integration.adx.AdxIntegrationGateway
import com.example.integration.adx.AdxKeyTrustStore
import com.example.integration.adx.AdxParsedPackageV1
import com.example.integration.adx.AdxPayloadItem
import com.example.integration.adx.AdxProtocolConstants
import com.example.integration.adx.AdxReceipt
import com.example.integration.adx.AdxReceiptV1
import com.example.integration.adx.AdxReceiverEngine
import com.example.integration.adx.AndroidKeystoreAdxTrustStore
import com.example.integration.adx.InMemoryAdxKeyTrustStore
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.util.Calendar
import java.util.UUID

sealed class OperationResult<out T> {
    data class Success<T>(val data: T, val message: String = "") : OperationResult<T>()
    data class PeriodConflict(
        val periodKey: String,
        val periodStatus: PeriodStatus,
        val reason: String
    ) : OperationResult<Nothing>()
    data class Error(val message: String) : OperationResult<Nothing>()
}

class FinanceRepository(
    private val db: VexFinDatabase,
    val adxTrustStore: AdxKeyTrustStore = InMemoryAdxKeyTrustStore()
) {
    private val accountDao = db.accountDao()
    private val categoryDao = db.categoryDao()
    private val transactionDao = db.transactionDao()
    private val vehicleDao = db.vehicleDao()
    private val reimbursementDao = db.reimbursementDao()
    private val periodDao = db.periodDao()
    private val auditLogDao = db.auditLogDao()
    private val adxImportDao = db.adxImportDao()
    private val adxReceiverDao = db.adxReceiverDao()

    private val adxReceiverEngine = AdxReceiverEngine(
        accountDao = accountDao,
        transactionDao = transactionDao,
        vehicleDao = vehicleDao,
        reimbursementDao = reimbursementDao,
        periodDao = periodDao,
        auditLogDao = auditLogDao,
        adxImportDao = adxImportDao,
        adxReceiverDao = adxReceiverDao,
        trustStore = adxTrustStore,
        runInTransaction = { block -> db.withTransaction { block() } }
    )

    val adxGateway = AdxIntegrationGateway(
        adxImportDao = adxImportDao,
        vehicleDao = vehicleDao,
        periodDao = periodDao,
        auditLogDao = auditLogDao,
        receiverEngine = adxReceiverEngine
    )

    val accounts: Flow<List<AccountEntity>> = accountDao.observeActiveAccounts()
    val categories: Flow<List<CategoryEntity>> = categoryDao.observeAll()
    val transactions: Flow<List<TransactionEntity>> = transactionDao.observeAll()
    val vehicles: Flow<List<VehicleEntity>> = vehicleDao.observeVehicles()
    val vehicleEvents: Flow<List<VehicleEventEntity>> = vehicleDao.observeVehicleEvents()
    val reimbursements: Flow<List<ReimbursementEntity>> = reimbursementDao.observeAll()
    val periods: Flow<List<FinancialPeriodEntity>> = periodDao.observePeriods()
    val auditLogs: Flow<List<AuditLogEntity>> = auditLogDao.observeRecentLogs()
    val adxImportLogs: Flow<List<AdxImportLogEntity>> = adxImportDao.observeImportLogs()
    val adxPackageHistory: Flow<List<AdxPackageHistoryEntity>> = adxReceiverDao.observePackageHistory()
    val adxConflicts: Flow<List<AdxConflictEntity>> = adxReceiverDao.observeConflicts()
    val adxReceipts: Flow<List<AdxReceiptHistoryEntity>> = adxReceiverDao.observeReceipts()
    val adxAttachments: Flow<List<AdxAttachmentEntity>> = adxReceiverDao.observeAttachments()

    suspend fun inspectAdxPackage(sourceFileName: String, packageBytes: ByteArray): AdxDiagnosticPreview =
        adxGateway.inspectAdxPackage(sourceFileName, packageBytes)

    suspend fun commitAdxPackage(
        parsedPackage: AdxParsedPackageV1,
        attachmentsPrivateDir: File
    ): AdxReceiptV1 = adxGateway.commitAdxPackage(parsedPackage, attachmentsPrivateDir)

    fun registerTrustedAutovexPublicKey(publicKeyBase64OrPem: String): OperationResult<String> {
        return try {
            val fp = when (adxTrustStore) {
                is AndroidKeystoreAdxTrustStore -> adxTrustStore.registerTrustedSenderPublicKey(
                    AdxProtocolConstants.EXPECTED_SOURCE_APP,
                    publicKeyBase64OrPem
                )
                is InMemoryAdxKeyTrustStore -> {
                    val pub = AdxCryptoSecurity.decodePublicKeyFromBase64OrPem(publicKeyBase64OrPem)
                    adxTrustStore.trustSender(AdxProtocolConstants.EXPECTED_SOURCE_APP, pub)
                    AdxCryptoSecurity.publicKeyFingerprint(pub)
                }
                else -> return OperationResult.Error("TrustStore atual não permite registro manual de chave.")
            }
            OperationResult.Success(fp, "Chave pública do AUTOVEX pareada (fingerprint: $fp).")
        } catch (e: Exception) {
            OperationResult.Error("Chave pública ECDSA P-256 inválida: ${e.message ?: "verifique formato Base64/PEM"}.")
        }
    }

    fun getTrustedAutovexKeyFingerprint(): String? =
        adxTrustStore.getTrustedSenderPublicKey(AdxProtocolConstants.EXPECTED_SOURCE_APP)
            ?.let { AdxCryptoSecurity.publicKeyFingerprint(it) }

    fun getVexFinReceiverPublicKeyBase64(): String =
        AdxCryptoSecurity.encodePublicKeyBase64(adxTrustStore.getReceiverPublicKey())

    fun getVexFinReceiverKeyFingerprint(): String =
        AdxCryptoSecurity.publicKeyFingerprint(adxTrustStore.getReceiverPublicKey())

    fun getVexFinReceiverFullFingerprintSha256(): String =
        AdxCryptoSecurity.formattedPublicKeyFingerprintSha256(adxTrustStore.getReceiverPublicKey())

    fun getVexFinReceiverPublicKeyPem(): String =
        AdxCryptoSecurity.encodePublicKeyPem(adxTrustStore.getReceiverPublicKey())

    fun getVexFinIdentityShareText(): String =
        AdxCryptoSecurity.formatIdentityShareText("VexFin", adxTrustStore.getReceiverPublicKey())

    /**
     * Initializes only structural categories (no fictitious accounts or fake transactions).
     */
    suspend fun ensureStructuralDefaults() {
        if (categoryDao.count() == 0) {
            categoryDao.insertAll(VexFinDatabase.defaultStructuralCategories())
        }
    }

    suspend fun createAccount(
        name: String,
        institution: String,
        type: AccountType,
        initialBalanceCents: Long,
        creditLimitCents: Long = 0L,
        closingDay: Int? = null,
        dueDay: Int? = null,
        lastFourDigits: String = ""
    ): OperationResult<AccountEntity> {
        if (name.isBlank()) return OperationResult.Error("Nome da conta/cartão é obrigatório.")
        val entity = AccountEntity(
            name = name.trim(),
            institution = institution.trim().ifBlank { "Instituição" },
            type = type,
            initialBalanceCents = if (type == AccountType.CREDIT_CARD) 0L else initialBalanceCents,
            creditLimitCents = if (type == AccountType.CREDIT_CARD) creditLimitCents.coerceAtLeast(0L) else 0L,
            closingDay = closingDay,
            dueDay = dueDay,
            lastFourDigits = lastFourDigits.take(4)
        )
        accountDao.upsert(entity)
        logAudit("ACCOUNT", entity.id, "CREATE", "Conta '${entity.name}' (${entity.type.name}) cadastrada.")
        return OperationResult.Success(entity, "Conta cadastrada com sucesso.")
    }

    suspend fun createTransaction(
        title: String,
        notes: String,
        type: TransactionType,
        status: TransactionStatus,
        plannedAmountCents: Long,
        effectiveAmountCents: Long,
        dateMillis: Long,
        categoryId: String,
        accountId: String,
        recurrence: RecurrenceFrequency = RecurrenceFrequency.NONE,
        installments: Int = 1,
        manualPeriodOverride: Boolean = false
    ): OperationResult<List<TransactionEntity>> {
        val validation = FinancialRulesEngine.validateTransaction(
            title = title,
            plannedAmountCents = plannedAmountCents,
            effectiveAmountCents = effectiveAmountCents,
            installments = installments,
            status = status
        )
        if (validation is ValidationResult.Invalid) {
            return OperationResult.Error(validation.reasons.first())
        }

        val periods = periodDao.getPeriodsOnce()
        val guard = FinancialRulesEngine.checkPeriodProtection(
            targetDateMillis = dateMillis,
            periods = periods,
            manualOverrideApproved = manualPeriodOverride
        )
        if (guard is PeriodGuardResult.RequiresManualResolution) {
            return OperationResult.PeriodConflict(guard.periodKey, guard.periodStatus, guard.reason)
        }

        val groupId = if (installments > 1) UUID.randomUUID().toString() else null
        val perInstallmentPlanned = plannedAmountCents / installments
        val remainder = plannedAmountCents - (perInstallmentPlanned * installments)

        val created = (1..installments).map { idx ->
            val cal = Calendar.getInstance().apply {
                timeInMillis = dateMillis
                add(Calendar.MONTH, idx - 1)
            }
            val instDate = cal.timeInMillis
            val instPlanned = if (idx == 1) perInstallmentPlanned + remainder else perInstallmentPlanned
            val instStatus = if (idx == 1) status else TransactionStatus.PLANNED
            val instEffective = when {
                idx > 1 -> 0L
                status == TransactionStatus.SETTLED -> instPlanned
                status == TransactionStatus.PARTIALLY_SETTLED -> effectiveAmountCents.coerceAtMost(instPlanned)
                else -> 0L
            }

            TransactionEntity(
                title = if (installments > 1) "${title.trim()} ($idx/$installments)" else title.trim(),
                notes = notes.trim(),
                type = type,
                status = instStatus,
                plannedAmountCents = instPlanned,
                effectiveAmountCents = instEffective,
                competencyDateMillis = instDate,
                dueDateMillis = instDate,
                settlementDateMillis = if (instEffective > 0L) instDate else null,
                categoryId = categoryId,
                accountId = accountId,
                recurrence = recurrence,
                installmentIndex = idx,
                installmentTotal = installments,
                installmentGroupId = groupId
            )
        }

        val existingTransactions = transactionDao.getAllOnce()
        val firstDupCheck = FinancialRulesEngine.checkTransactionDuplicate(
            candidate = created.first(),
            existingTransactions = existingTransactions
        )
        if (firstDupCheck is DeduplicationResult.DuplicateDetected) {
            return OperationResult.Error(firstDupCheck.reason)
        }

        transactionDao.upsertAll(created)
        val overrideTag = if (manualPeriodOverride) " [Resolução manual em período fechado]" else ""
        logAudit(
            entityType = "TRANSACTION",
            entityId = created.first().id,
            action = "CREATE",
            summary = "${type.name}: '${title.trim()}' (${CurrencyFormatter.formatCents(plannedAmountCents)})$overrideTag"
        )
        return OperationResult.Success(created, "Lançamento salvo com sucesso.")
    }

    suspend fun settleTransaction(
        transactionId: String,
        additionalAmountCents: Long,
        manualPeriodOverride: Boolean = false
    ): OperationResult<TransactionEntity> {
        val existing = transactionDao.getById(transactionId)
            ?: return OperationResult.Error("Lançamento não encontrado.")
        if (additionalAmountCents <= 0L) {
            return OperationResult.Error("Informe um valor positivo para liquidação.")
        }

        val now = System.currentTimeMillis()
        val periods = periodDao.getPeriodsOnce()
        val competencyGuard = FinancialRulesEngine.checkPeriodProtection(
            targetDateMillis = existing.competencyDateMillis,
            periods = periods,
            manualOverrideApproved = manualPeriodOverride
        )
        if (competencyGuard is PeriodGuardResult.RequiresManualResolution) {
            return OperationResult.PeriodConflict(competencyGuard.periodKey, competencyGuard.periodStatus, competencyGuard.reason)
        }
        val settlementGuard = FinancialRulesEngine.checkPeriodProtection(
            targetDateMillis = now,
            periods = periods,
            manualOverrideApproved = manualPeriodOverride
        )
        if (settlementGuard is PeriodGuardResult.RequiresManualResolution) {
            return OperationResult.PeriodConflict(settlementGuard.periodKey, settlementGuard.periodStatus, settlementGuard.reason)
        }

        val newEffective = (existing.effectiveAmountCents + additionalAmountCents)
            .coerceAtMost(existing.plannedAmountCents)
        val newStatus = if (newEffective >= existing.plannedAmountCents) {
            TransactionStatus.SETTLED
        } else {
            TransactionStatus.PARTIALLY_SETTLED
        }

        val updated = existing.copy(
            effectiveAmountCents = newEffective,
            status = newStatus,
            settlementDateMillis = now,
            syncVersion = existing.syncVersion + 1,
            updatedAtMillis = now
        )
        transactionDao.update(updated)
        logAudit(
            entityType = "TRANSACTION",
            entityId = updated.id,
            action = if (newStatus == TransactionStatus.SETTLED) "SETTLE" else "PARTIAL_SETTLE",
            summary = "Baixa de ${CurrencyFormatter.formatCents(additionalAmountCents)} em '${updated.title}' (Status: ${newStatus.name})."
        )
        return OperationResult.Success(updated, "Movimentação efetivada.")
    }

    suspend fun createTransfer(
        fromAccountId: String,
        toAccountId: String,
        amountCents: Long,
        description: String
    ): OperationResult<TransactionEntity> {
        if (fromAccountId == toAccountId) {
            return OperationResult.Error("Selecione contas de origem e destino diferentes.")
        }
        if (amountCents <= 0L) {
            return OperationResult.Error("O valor da transferência deve ser maior que zero.")
        }
        val now = System.currentTimeMillis()
        val tx = TransactionEntity(
            title = description.ifBlank { "Transferência entre Contas" },
            type = TransactionType.TRANSFER,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = amountCents,
            effectiveAmountCents = amountCents,
            competencyDateMillis = now,
            dueDateMillis = now,
            settlementDateMillis = now,
            categoryId = "cat_trf_internal",
            accountId = fromAccountId,
            destinationAccountId = toAccountId
        )
        val existingTransactions = transactionDao.getAllOnce()
        val dupCheck = FinancialRulesEngine.checkTransactionDuplicate(tx, existingTransactions)
        if (dupCheck is DeduplicationResult.DuplicateDetected) {
            return OperationResult.Error(dupCheck.reason)
        }
        transactionDao.upsert(tx)
        logAudit("TRANSFER", tx.id, "CREATE", "Transferência de ${CurrencyFormatter.formatCents(amountCents)}.")
        return OperationResult.Success(tx, "Transferência realizada.")
    }

    suspend fun createVehicle(
        name: String,
        plate: String,
        odometerKm: Double,
        reimbursementRatePerKmCents: Long
    ): OperationResult<VehicleEntity> {
        if (name.isBlank()) return OperationResult.Error("Informe o modelo/nome do veículo.")
        val entity = VehicleEntity(
            name = name.trim(),
            plate = plate.trim().uppercase(),
            odometerKm = odometerKm.coerceAtLeast(0.0),
            reimbursementRatePerKmCents = reimbursementRatePerKmCents.coerceAtLeast(0L)
        )
        vehicleDao.upsertVehicle(entity)
        logAudit("VEHICLE", entity.id, "CREATE", "Veículo '${entity.name}' (${entity.plate}) cadastrado.")
        return OperationResult.Success(entity, "Veículo cadastrado.")
    }

    /**
     * Registers a vehicle event (Fuel, Maintenance, Toll, Operational, Trip).
     * Enforces anti-duplication, original toll source preservation, and WORK vs PERSONAL
     * reimbursement rules.
     */
    suspend fun registerVehicleEvent(
        vehicleId: String,
        costType: VehicleCostType,
        tripMode: TripMode,
        description: String,
        amountCents: Long,
        distanceKm: Double,
        liters: Double,
        tollSource: String?,
        accountId: String?,
        eventDateMillis: Long = System.currentTimeMillis()
    ): OperationResult<VehicleEventEntity> {
        if (description.isBlank()) return OperationResult.Error("Informe a descrição do evento veicular.")
        if (costType == VehicleCostType.TOLL && tollSource.isNullOrBlank()) {
            return OperationResult.Error("Informe a fonte original do pedágio (ex.: Sem Parar, Veloe, Manual).")
        }

        val existingEvents = vehicleDao.getVehicleEventsOnce()
        val candidate = VehicleEventEntity(
            vehicleId = vehicleId,
            costType = costType,
            tripMode = tripMode,
            description = description.trim(),
            distanceKm = distanceKm.coerceAtLeast(0.0),
            liters = liters.coerceAtLeast(0.0),
            totalAmountCents = amountCents.coerceAtLeast(0L),
            tollSource = tollSource?.trim()?.ifBlank { null },
            eventDateMillis = eventDateMillis
        )

        val dupCheck = FinancialRulesEngine.checkVehicleEventDuplicate(candidate, existingEvents)
        if (dupCheck is DeduplicationResult.DuplicateDetected) {
            return OperationResult.Error(dupCheck.reason)
        }

        // Link expense transaction if amount > 0 and account selected
        var linkedTxId: String? = null
        if (amountCents > 0L && !accountId.isNullOrBlank()) {
            val catId = when (costType) {
                VehicleCostType.FUEL -> "cat_exp_fuel"
                VehicleCostType.MAINTENANCE -> "cat_exp_maint"
                VehicleCostType.TOLL -> "cat_exp_toll"
                else -> "cat_exp_vehicle_op"
            }
            val tx = TransactionEntity(
                title = description.trim(),
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = amountCents,
                effectiveAmountCents = amountCents,
                competencyDateMillis = eventDateMillis,
                dueDateMillis = eventDateMillis,
                settlementDateMillis = eventDateMillis,
                categoryId = catId,
                accountId = accountId,
                vehicleId = vehicleId,
                vehicleCostType = costType
            )
            transactionDao.upsert(tx)
            linkedTxId = tx.id
        }

        val savedEvent = candidate.copy(linkedTransactionId = linkedTxId)
        vehicleDao.upsertEvent(savedEvent)

        // Reimbursement Rule: WORK trips generate dedicated ReimbursementEntity; PERSONAL never does
        if (costType == VehicleCostType.TRIP && tripMode == TripMode.WORK && distanceKm > 0.0) {
            val vehicle = vehicleDao.getVehiclesOnce().firstOrNull { it.id == vehicleId }
            val rate = vehicle?.reimbursementRatePerKmCents ?: 145L
            val due = FinancialRulesEngine.calculateReimbursementDueCents(tripMode, distanceKm, rate)
            if (due > 0L) {
                val reimb = ReimbursementEntity(
                    vehicleId = vehicleId,
                    vehicleEventId = savedEvent.id,
                    description = "Reembolso: ${description.trim()} (${String.format("%.1f", distanceKm)} km)",
                    distanceKm = distanceKm,
                    ratePerKmCents = rate,
                    amountDueCents = due,
                    status = ReimbursementStatus.PENDING_DUE
                )
                reimbursementDao.upsert(reimb)
                logAudit(
                    "REIMBURSEMENT",
                    reimb.id,
                    "AUTO_GENERATE",
                    "Reembolso de trabalho gerado: ${CurrencyFormatter.formatCents(due)} (${distanceKm} km)."
                )
            }
        }

        logAudit("VEHICLE_EVENT", savedEvent.id, "CREATE", "${costType.name}: '${savedEvent.description}'.")
        return OperationResult.Success(savedEvent, "Evento veicular registrado.")
    }

    suspend fun requestReimbursement(reimbursementId: String): OperationResult<ReimbursementEntity> {
        val item = reimbursementDao.getById(reimbursementId)
            ?: return OperationResult.Error("Reembolso não encontrado.")
        val updated = item.copy(
            amountRequestedCents = item.amountDueCents,
            status = FinancialRulesEngine.resolveReimbursementStatus(
                item.amountDueCents,
                item.amountDueCents,
                item.amountReceivedCents
            ),
            updatedAtMillis = System.currentTimeMillis()
        )
        reimbursementDao.upsert(updated)
        logAudit("REIMBURSEMENT", updated.id, "REQUEST", "Reembolso solicitado: ${CurrencyFormatter.formatCents(updated.amountRequestedCents)}.")
        return OperationResult.Success(updated, "Reembolso marcado como solicitado.")
    }

    /**
     * Records actual receipt of a reimbursement and creates a single linked cash-flow inflow
     * tagged with [reimbursementId] so Dashboard & Cash Flow NEVER double-count it.
     */
    suspend fun receiveReimbursement(
        reimbursementId: String,
        receivedAmountCents: Long,
        targetAccountId: String
    ): OperationResult<ReimbursementEntity> {
        val item = reimbursementDao.getById(reimbursementId)
            ?: return OperationResult.Error("Reembolso não encontrado.")
        if (receivedAmountCents <= 0L) return OperationResult.Error("Informe um valor recebido positivo.")

        val now = System.currentTimeMillis()
        val newReceived = (item.amountReceivedCents + receivedAmountCents).coerceAtMost(item.amountDueCents)
        val newRequested = maxOf(item.amountRequestedCents, newReceived)
        val newStatus = FinancialRulesEngine.resolveReimbursementStatus(
            item.amountDueCents,
            newRequested,
            newReceived
        )

        // Update or create the SINGLE linked cash-flow inflow (prevents duplicate revenue + reimbursement)
        val existingTxId = item.linkedCashFlowTransactionId
        val txId = if (!existingTxId.isNullOrBlank()) {
            val existingTx = transactionDao.getById(existingTxId)
            if (existingTx != null) {
                transactionDao.update(
                    existingTx.copy(
                        plannedAmountCents = item.amountDueCents,
                        effectiveAmountCents = newReceived,
                        status = if (newReceived >= item.amountDueCents) TransactionStatus.SETTLED else TransactionStatus.PARTIALLY_SETTLED,
                        settlementDateMillis = now,
                        updatedAtMillis = now
                    )
                )
                existingTx.id
            } else null
        } else null

        val finalTxId = txId ?: run {
            val cashFlowTx = TransactionEntity(
                title = item.description,
                notes = "Entrada de fluxo de caixa vinculada ao reembolso ${item.id.take(8)}",
                type = TransactionType.INCOME,
                status = if (newReceived >= item.amountDueCents) TransactionStatus.SETTLED else TransactionStatus.PARTIALLY_SETTLED,
                plannedAmountCents = item.amountDueCents,
                effectiveAmountCents = newReceived,
                competencyDateMillis = now,
                dueDateMillis = now,
                settlementDateMillis = now,
                categoryId = "cat_inc_reimb",
                accountId = targetAccountId,
                vehicleId = item.vehicleId,
                reimbursementId = item.id
            )
            transactionDao.upsert(cashFlowTx)
            cashFlowTx.id
        }

        val updated = item.copy(
            amountRequestedCents = newRequested,
            amountReceivedCents = newReceived,
            status = newStatus,
            linkedCashFlowTransactionId = finalTxId,
            updatedAtMillis = now
        )
        reimbursementDao.upsert(updated)
        logAudit(
            "REIMBURSEMENT",
            updated.id,
            "RECEIVE",
            "Recebimento de reembolso ${CurrencyFormatter.formatCents(receivedAmountCents)} vinculado ao fluxo de caixa."
        )
        return OperationResult.Success(updated, "Reembolso recebido e lançado no fluxo de caixa.")
    }

    suspend fun updatePeriodStatus(periodKey: String, newStatus: PeriodStatus): OperationResult<FinancialPeriodEntity> {
        val period = FinancialPeriodEntity(
            periodKey = periodKey,
            status = newStatus,
            closedAtMillis = if (newStatus == PeriodStatus.OPEN) null else System.currentTimeMillis(),
            notes = when (newStatus) {
                PeriodStatus.CLOSED -> "Período fechado pelo usuário"
                PeriodStatus.RECONCILED -> "Período conciliado"
                PeriodStatus.OPEN -> "Período reaberto"
            }
        )
        periodDao.upsert(period)
        logAudit("PERIOD", periodKey, newStatus.name, "Período $periodKey alterado para ${newStatus.name}.")
        return OperationResult.Success(period, "Status do período atualizado.")
    }

    /**
     * Runs a safe dry-run contract verification through [AdxIntegrationGateway] without
     * persisting fictitious records into the database.
     */
    suspend fun runAdxContractDiagnostic(): AdxReceipt {
        val now = System.currentTimeMillis()
        val sampleEnvelope = AdxEnvelope(
            packageId = "ADX-DIAG-${UUID.randomUUID().toString().take(6).uppercase()}",
            schemaVersion = "1.0",
            sourceApp = "AUTOVEX_2_0",
            exportedAtMillis = now,
            checksum = "SHA256-CONTRACT-DRYRUN-OK",
            allowPartialImport = true,
            items = listOf(
                AdxPayloadItem.FuelRecord(
                    externalRecordId = "AVX-FUEL-DIAG-001",
                    externalVehicleId = "AVX-VEH-01",
                    eventDateMillis = now,
                    amountCents = 24500L,
                    liters = 42.5,
                    odometerKm = 48320.0,
                    fuelStation = "Posto Rodovia (Contrato)"
                ),
                AdxPayloadItem.TollRecord(
                    externalRecordId = "AVX-TOLL-DIAG-002",
                    externalVehicleId = "AVX-VEH-01",
                    eventDateMillis = now,
                    amountCents = 1480L,
                    originalTollSource = "SEM_PARAR_TAG",
                    plazaName = "Praça Km 64"
                ),
                AdxPayloadItem.TripRecord(
                    externalRecordId = "AVX-TRIP-DIAG-003",
                    externalVehicleId = "AVX-VEH-01",
                    eventDateMillis = now,
                    amountCents = 0L,
                    tripMode = TripMode.WORK,
                    distanceKm = 86.0,
                    routeLabel = "Visita Técnica Cliente (Trabalho)"
                )
            )
        )
        return adxGateway.processEnvelope(sampleEnvelope, dryRun = true)
    }

    /**
     * Explicit, opt-in demonstration dataset (clearly tagged with isDemoData = true) so users
     * can evaluate charts, 3D metallic cards, vehicle costs, and reimbursements immediately
     * and remove all demo data in one tap.
     */
    suspend fun loadExplicitDemoDataset() {
        clearDemoDataset()
        val now = System.currentTimeMillis()
        val day = 24L * 60L * 60L * 1000L

        val accChecking = AccountEntity(
            id = "demo_acc_checking",
            name = "Conta Principal [DEMO]",
            institution = "Banco Digital",
            type = AccountType.CHECKING,
            initialBalanceCents = 845000L,
            lastFourDigits = "4821",
            isDemoData = true
        )
        val accReserve = AccountEntity(
            id = "demo_acc_reserve",
            name = "Reserva Liquidez [DEMO]",
            institution = "Corretora",
            type = AccountType.INVESTMENT,
            initialBalanceCents = 1620000L,
            lastFourDigits = "9014",
            isDemoData = true
        )
        val accCard = AccountEntity(
            id = "demo_acc_card",
            name = "Titanium Black [DEMO]",
            institution = "Cartão Corporativo",
            type = AccountType.CREDIT_CARD,
            initialBalanceCents = 0L,
            creditLimitCents = 1500000L,
            closingDay = 25,
            dueDay = 5,
            lastFourDigits = "7739",
            isDemoData = true
        )
        accountDao.upsert(accChecking)
        accountDao.upsert(accReserve)
        accountDao.upsert(accCard)

        val veh = VehicleEntity(
            id = "demo_veh_01",
            name = "SUV Executivo [DEMO]",
            plate = "VEX-2026",
            odometerKm = 34820.0,
            reimbursementRatePerKmCents = 160L,
            externalVehicleId = "AVX-VEH-01",
            isDemoData = true
        )
        vehicleDao.upsertVehicle(veh)

        val cal = Calendar.getInstance().apply { timeInMillis = now }
        fun monthsAgo(m: Int, dayOffset: Int = 0): Long {
            val c = (cal.clone() as Calendar).apply {
                add(Calendar.MONTH, -m)
                add(Calendar.DAY_OF_MONTH, dayOffset)
            }
            return c.timeInMillis
        }

        val demoTx = listOf(
            // Current month incomes (effective + planned/partial)
            TransactionEntity(
                title = "Pró-Labore Mensal",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 1150000L,
                effectiveAmountCents = 1150000L,
                competencyDateMillis = now - 5 * day,
                dueDateMillis = now - 5 * day,
                settlementDateMillis = now - 5 * day,
                categoryId = "cat_inc_salary",
                accountId = accChecking.id,
                recurrence = RecurrenceFrequency.MONTHLY,
                isDemoData = true
            ),
            TransactionEntity(
                title = "Consultoria Técnica (Parcial)",
                type = TransactionType.INCOME,
                status = TransactionStatus.PARTIALLY_SETTLED,
                plannedAmountCents = 320000L,
                effectiveAmountCents = 180000L,
                competencyDateMillis = now - 2 * day,
                dueDateMillis = now + 4 * day,
                settlementDateMillis = now - 2 * day,
                categoryId = "cat_inc_services",
                accountId = accChecking.id,
                isDemoData = true
            ),
            // Current month expenses
            TransactionEntity(
                title = "Condomínio & Energia",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 248000L,
                effectiveAmountCents = 248000L,
                competencyDateMillis = now - 6 * day,
                dueDateMillis = now - 6 * day,
                settlementDateMillis = now - 6 * day,
                categoryId = "cat_exp_housing",
                accountId = accChecking.id,
                recurrence = RecurrenceFrequency.MONTHLY,
                isDemoData = true
            ),
            TransactionEntity(
                title = "Supermercado & Restaurantes",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 142000L,
                effectiveAmountCents = 142000L,
                competencyDateMillis = now - 3 * day,
                dueDateMillis = now - 3 * day,
                settlementDateMillis = now - 3 * day,
                categoryId = "cat_exp_food",
                accountId = accCard.id,
                isDemoData = true
            ),
            TransactionEntity(
                id = "demo_tx_fuel_01",
                title = "Abastecimento Posto Shell",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 36500L,
                effectiveAmountCents = 36500L,
                competencyDateMillis = now - 2 * day,
                dueDateMillis = now - 2 * day,
                settlementDateMillis = now - 2 * day,
                categoryId = "cat_exp_fuel",
                accountId = accCard.id,
                vehicleId = veh.id,
                vehicleCostType = VehicleCostType.FUEL,
                isDemoData = true
            ),
            TransactionEntity(
                id = "demo_tx_maint_01",
                title = "Revisão Freios (1/3)",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 48000L,
                effectiveAmountCents = 48000L,
                competencyDateMillis = now - 4 * day,
                dueDateMillis = now - 4 * day,
                settlementDateMillis = now - 4 * day,
                categoryId = "cat_exp_maint",
                accountId = accCard.id,
                installmentIndex = 1,
                installmentTotal = 3,
                installmentGroupId = "demo_inst_maint_01",
                vehicleId = veh.id,
                vehicleCostType = VehicleCostType.MAINTENANCE,
                isDemoData = true
            ),
            TransactionEntity(
                title = "Plano de Saúde",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.DUE,
                plannedAmountCents = 89000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = now + 3 * day,
                dueDateMillis = now + 3 * day,
                categoryId = "cat_exp_health",
                accountId = accChecking.id,
                recurrence = RecurrenceFrequency.MONTHLY,
                isDemoData = true
            ),
            TransactionEntity(
                title = "Cloud & Assinaturas Dev",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 31500L,
                effectiveAmountCents = 31500L,
                competencyDateMillis = now - 1 * day,
                dueDateMillis = now - 1 * day,
                settlementDateMillis = now - 1 * day,
                categoryId = "cat_exp_tech",
                accountId = accCard.id,
                recurrence = RecurrenceFrequency.MONTHLY,
                isDemoData = true
            ),
            // Historical months for 3D monthly evolution chart
            TransactionEntity(
                title = "Receitas Mês -1",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 1240000L,
                effectiveAmountCents = 1240000L,
                competencyDateMillis = monthsAgo(1),
                settlementDateMillis = monthsAgo(1),
                categoryId = "cat_inc_salary",
                accountId = accChecking.id,
                isDemoData = true
            ),
            TransactionEntity(
                title = "Despesas Mês -1",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 760000L,
                effectiveAmountCents = 760000L,
                competencyDateMillis = monthsAgo(1),
                settlementDateMillis = monthsAgo(1),
                categoryId = "cat_exp_housing",
                accountId = accChecking.id,
                isDemoData = true
            ),
            TransactionEntity(
                title = "Receitas Mês -2",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 1090000L,
                effectiveAmountCents = 1090000L,
                competencyDateMillis = monthsAgo(2),
                settlementDateMillis = monthsAgo(2),
                categoryId = "cat_inc_salary",
                accountId = accChecking.id,
                isDemoData = true
            ),
            TransactionEntity(
                title = "Despesas Mês -2",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 820000L,
                effectiveAmountCents = 820000L,
                competencyDateMillis = monthsAgo(2),
                settlementDateMillis = monthsAgo(2),
                categoryId = "cat_exp_food",
                accountId = accChecking.id,
                isDemoData = true
            ),
            TransactionEntity(
                title = "Receitas Mês -3",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 1180000L,
                effectiveAmountCents = 1180000L,
                competencyDateMillis = monthsAgo(3),
                settlementDateMillis = monthsAgo(3),
                categoryId = "cat_inc_salary",
                accountId = accChecking.id,
                isDemoData = true
            ),
            TransactionEntity(
                title = "Despesas Mês -3",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 690000L,
                effectiveAmountCents = 690000L,
                competencyDateMillis = monthsAgo(3),
                settlementDateMillis = monthsAgo(3),
                categoryId = "cat_exp_housing",
                accountId = accChecking.id,
                isDemoData = true
            )
        )
        transactionDao.upsertAll(demoTx)

        // Demo vehicle events & work trip reimbursement
        val fuelEv = VehicleEventEntity(
            vehicleId = veh.id,
            costType = VehicleCostType.FUEL,
            tripMode = TripMode.PERSONAL,
            description = "Abastecimento Gasolina Aditivada",
            distanceKm = 420.0,
            liters = 54.0,
            totalAmountCents = 36500L,
            eventDateMillis = now - 2 * day,
            linkedTransactionId = "demo_tx_fuel_01",
            isDemoData = true
        )
        val maintEv = VehicleEventEntity(
            vehicleId = veh.id,
            costType = VehicleCostType.MAINTENANCE,
            tripMode = TripMode.PERSONAL,
            description = "Revisão Pastilhas & Fluido de Freio",
            totalAmountCents = 48000L,
            eventDateMillis = now - 4 * day,
            linkedTransactionId = "demo_tx_maint_01",
            isDemoData = true
        )
        val tollEv = VehicleEventEntity(
            vehicleId = veh.id,
            costType = VehicleCostType.TOLL,
            tripMode = TripMode.WORK,
            description = "Pedágio Bandeirantes Km 77",
            totalAmountCents = 2840L,
            tollSource = "Sem Parar",
            eventDateMillis = now - 1 * day,
            isDemoData = true
        )
        val workTripEv = VehicleEventEntity(
            id = "demo_trip_work_01",
            vehicleId = veh.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Deslocamento Corporativo Campinas -> SP",
            distanceKm = 215.0,
            totalAmountCents = 0L,
            eventDateMillis = now - 1 * day,
            isDemoData = true
        )
        vehicleDao.upsertEvent(fuelEv)
        vehicleDao.upsertEvent(maintEv)
        vehicleDao.upsertEvent(tollEv)
        vehicleDao.upsertEvent(workTripEv)

        val dueReimb = FinancialRulesEngine.calculateReimbursementDueCents(
            TripMode.WORK,
            215.0,
            veh.reimbursementRatePerKmCents
        )
        reimbursementDao.upsert(
            ReimbursementEntity(
                id = "demo_reimb_01",
                vehicleId = veh.id,
                vehicleEventId = workTripEv.id,
                description = "Reembolso: Campinas -> SP (215,0 km)",
                distanceKm = 215.0,
                ratePerKmCents = veh.reimbursementRatePerKmCents,
                amountDueCents = dueReimb,
                amountRequestedCents = dueReimb,
                amountReceivedCents = 0L,
                status = ReimbursementStatus.REQUESTED,
                isDemoData = true
            )
        )

        logAudit("DEMO", "DATASET", "LOAD", "Conjunto demonstrativo carregado explicitamente pelo usuário.")
    }

    suspend fun clearDemoDataset() {
        reimbursementDao.deleteDemoReimbursements()
        vehicleDao.deleteDemoVehicleEvents()
        vehicleDao.deleteDemoVehicles()
        transactionDao.deleteDemoTransactions()
        accountDao.deleteDemoAccounts()
        logAudit("DEMO", "DATASET", "CLEAR", "Todos os dados demonstrativos foram removidos.")
    }

    private suspend fun logAudit(entityType: String, entityId: String, action: String, summary: String) {
        auditLogDao.insert(
            AuditLogEntity(
                entityType = entityType,
                entityId = entityId,
                action = action,
                summary = summary
            )
        )
    }
}
