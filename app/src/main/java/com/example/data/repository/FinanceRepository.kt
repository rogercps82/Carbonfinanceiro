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
import com.example.data.local.VexFinRevisionSqliteBridge
import com.example.domain.model.AccountType
import com.example.domain.model.AuditFieldChange
import com.example.domain.model.AuditLogFormatter
import com.example.domain.model.CategoryVisualCatalog
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.PeriodStatus
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.SyncState
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.model.labelPt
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
import com.example.domain.model.PeriodClosingSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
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
    val adxTrustStore: AdxKeyTrustStore = InMemoryAdxKeyTrustStore(),
    private val onDataCommitted: (String) -> Unit = {}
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
    ): AdxReceiptV1 = adxGateway.commitAdxPackage(parsedPackage, attachmentsPrivateDir).also {
        onDataCommitted("ADX_PACKAGE_COMMIT")
    }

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
            VexFinRevisionSqliteBridge.bumpNonRoomRevision(
                db = db.openHelper.writableDatabase,
                reason = "ADX_TRUST_KEY_REGISTERED"
            )
            onDataCommitted("ADX_TRUST_KEY_REGISTERED")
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
     * Initializes structural default categories idempotently (even on existing databases)
     * without introducing fictitious accounts or transactions.
     */
    suspend fun ensureStructuralDefaults() {
        categoryDao.insertAll(VexFinDatabase.defaultStructuralCategories())
    }

    private suspend fun ensureStructuralCategoryPresent(categoryId: String) {
        if (categoryDao.getById(categoryId) != null) return
        val structural = VexFinDatabase.defaultStructuralCategories().firstOrNull { it.id == categoryId }
        if (structural != null) {
            categoryDao.insertAll(listOf(structural))
        }
    }

    fun observeTransactionAuditLogs(transactionId: String): Flow<List<AuditLogEntity>> =
        auditLogDao.observeLogsForEntity("TRANSACTION", transactionId)

    suspend fun getTransactionAuditLogsOnce(transactionId: String): List<AuditLogEntity> =
        auditLogDao.getLogsForEntityOnce("TRANSACTION", transactionId)

    suspend fun createCategory(
        name: String,
        type: TransactionType,
        iconKey: String = CategoryVisualCatalog.defaultIconFor(type),
        colorHex: Long = CategoryVisualCatalog.defaultColorFor(type)
    ): OperationResult<CategoryEntity> {
        if (type == TransactionType.TRANSFER) {
            return OperationResult.Error("Categorias personalizadas estão disponíveis apenas para Receitas e Despesas.")
        }
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) {
            return OperationResult.Error("Informe o nome da categoria.")
        }
        if (trimmedName.length > 48) {
            return OperationResult.Error("O nome da categoria deve ter no máximo 48 caracteres.")
        }
        val resolvedIcon = iconKey.trim().takeIf { CategoryVisualCatalog.isSelectableIconKey(it) }
            ?: CategoryVisualCatalog.defaultIconFor(type)
        val resolvedColor = CategoryVisualCatalog.normalizeColorHex(colorHex, type)

        val result = db.withTransaction {
            val existingCategories = categoryDao.getAllOnce()
            val duplicate = existingCategories.firstOrNull {
                it.type == type && it.name.trim().equals(trimmedName, ignoreCase = true)
            }
            if (duplicate != null) {
                val typeLabel = type.labelPt()
                val archiveNote = if (duplicate.isArchived) " (arquivada — você pode reativá-la)" else ""
                return@withTransaction OperationResult.Error(
                    "Já existe uma categoria '$trimmedName' para $typeLabel$archiveNote."
                )
            }

            val created = CategoryEntity(
                name = trimmedName,
                type = type,
                iconKey = resolvedIcon,
                colorHex = resolvedColor,
                isVehicleCategory = false,
                isCustom = true,
                isArchived = false
            )
            categoryDao.upsert(created)
            logAudit(
                entityType = "CATEGORY",
                entityId = created.id,
                action = "CREATE",
                summary = AuditLogFormatter.encode(
                    headline = "Categoria '${created.name}' (${created.type.labelPt()}) criada.",
                    changes = listOf(
                        AuditFieldChange("Nome", "-", created.name),
                        AuditFieldChange("Tipo", "-", created.type.labelPt())
                    )
                )
            )
            OperationResult.Success(created, "Categoria '${created.name}' criada com sucesso.")
        }
        return notifyIfCommitted("CATEGORY_CREATE", result)
    }

    suspend fun renameCategory(
        categoryId: String,
        newName: String,
        iconKey: String? = null,
        colorHex: Long? = null
    ): OperationResult<CategoryEntity> {
        val trimmedName = newName.trim()
        if (trimmedName.isBlank()) {
            return OperationResult.Error("Informe o nome da categoria.")
        }
        if (trimmedName.length > 48) {
            return OperationResult.Error("O nome da categoria deve ter no máximo 48 caracteres.")
        }

        val result = db.withTransaction {
            val existing = categoryDao.getById(categoryId)
                ?: return@withTransaction OperationResult.Error("Categoria não encontrada.")
            if (!existing.isCustom) {
                return@withTransaction OperationResult.Error("Categorias estruturais do sistema não podem ser renomeadas.")
            }

            val allCategories = categoryDao.getAllOnce()
            val duplicate = allCategories.firstOrNull {
                it.id != existing.id &&
                    it.type == existing.type &&
                    it.name.trim().equals(trimmedName, ignoreCase = true)
            }
            if (duplicate != null) {
                return@withTransaction OperationResult.Error(
                    "Já existe outra categoria '$trimmedName' para ${existing.type.labelPt()}."
                )
            }

            val resolvedIcon = iconKey?.trim()?.takeIf { CategoryVisualCatalog.isSelectableIconKey(it) }
                ?: existing.iconKey
            val resolvedColor = colorHex?.let { CategoryVisualCatalog.normalizeColorHex(it, existing.type) }
                ?: existing.colorHex

            val updated = existing.copy(
                name = trimmedName,
                iconKey = resolvedIcon,
                colorHex = resolvedColor
            )
            categoryDao.upsert(updated)

            val changes = buildList {
                if (existing.name != updated.name) {
                    add(AuditFieldChange("Nome", existing.name, updated.name))
                }
                if (existing.iconKey != updated.iconKey) {
                    add(AuditFieldChange("Ícone", existing.iconKey, updated.iconKey))
                }
                if (existing.colorHex != updated.colorHex) {
                    add(
                        AuditFieldChange(
                            "Cor",
                            "#${existing.colorHex.toString(16).uppercase()}",
                            "#${updated.colorHex.toString(16).uppercase()}"
                        )
                    )
                }
            }
            logAudit(
                entityType = "CATEGORY",
                entityId = updated.id,
                action = "UPDATE",
                summary = AuditLogFormatter.encode(
                    headline = "Categoria '${updated.name}' atualizada.",
                    changes = changes
                )
            )
            OperationResult.Success(updated, "Categoria atualizada.")
        }
        return notifyIfCommitted("CATEGORY_UPDATE", result)
    }

    suspend fun setCategoryArchived(
        categoryId: String,
        archived: Boolean
    ): OperationResult<CategoryEntity> {
        var didMutate = false
        val result = db.withTransaction {
        val existing = categoryDao.getById(categoryId)
            ?: return@withTransaction OperationResult.Error("Categoria não encontrada.")
        if (!existing.isCustom) {
            return@withTransaction OperationResult.Error("Categorias estruturais do sistema não podem ser arquivadas.")
        }
        if (existing.isArchived == archived) {
            return@withTransaction OperationResult.Success(existing)
        }
        val updated = existing.copy(isArchived = archived)
        categoryDao.upsert(updated)
        didMutate = true
        logAudit(
            entityType = "CATEGORY",
            entityId = updated.id,
            action = if (archived) "ARCHIVE" else "RESTORE",
            summary = AuditLogFormatter.encode(
                headline = if (archived) {
                    "Categoria '${updated.name}' arquivada (histórico preservado)."
                } else {
                    "Categoria '${updated.name}' reativada."
                },
                changes = listOf(
                    AuditFieldChange(
                        "Status",
                        if (existing.isArchived) "Arquivada" else "Ativa",
                        if (updated.isArchived) "Arquivada" else "Ativa"
                    )
                )
            )
        )
        OperationResult.Success(
            updated,
            if (archived) "Categoria arquivada. Lançamentos históricos preservados." else "Categoria reativada."
        )
        }
        if (didMutate && result is OperationResult.Success) {
            onDataCommitted("CATEGORY_ARCHIVE")
        }
        return result
    }

    suspend fun deleteCustomCategoryIfUnused(categoryId: String): OperationResult<Unit> {
        val result = db.withTransaction {
            val existing = categoryDao.getById(categoryId)
                ?: return@withTransaction OperationResult.Error("Categoria não encontrada.")
            if (!existing.isCustom) {
                return@withTransaction OperationResult.Error("Categorias estruturais do sistema não podem ser excluídas.")
            }
            val usageCount = transactionDao.countByCategoryId(categoryId)
            if (usageCount > 0) {
                return@withTransaction OperationResult.Error(
                    "Esta categoria possui $usageCount lançamento(s) vinculado(s). Arquive-a para preservar os relatórios."
                )
            }
            categoryDao.deleteById(categoryId)
            logAudit(
                entityType = "CATEGORY",
                entityId = existing.id,
                action = "DELETE",
                summary = AuditLogFormatter.encode(
                    headline = "Categoria personalizada '${existing.name}' excluída (sem uso).",
                    changes = listOf(AuditFieldChange("Nome", existing.name, "Excluída"))
                )
            )
            OperationResult.Success(Unit, "Categoria excluída.")
        }
        return notifyIfCommitted("CATEGORY_DELETE", result)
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
        val result = db.withTransaction {
            accountDao.upsert(entity)
            logAudit("ACCOUNT", entity.id, "CREATE", "Conta '${entity.name}' (${entity.type.name}) cadastrada.")
            OperationResult.Success(entity, "Conta cadastrada com sucesso.")
        }
        return notifyIfCommitted("ACCOUNT_CREATE", result)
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
        if (type == TransactionType.TRANSFER) {
            return OperationResult.Error("Use a transferência entre contas para movimentações internas.")
        }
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

        val result = db.withTransaction {
            ensureStructuralCategoryPresent(categoryId)
            val category = categoryDao.getById(categoryId)
                ?: return@withTransaction OperationResult.Error("Categoria selecionada não encontrada.")
            if (category.type != type) {
                return@withTransaction OperationResult.Error("A categoria '${category.name}' não pertence a ${type.labelPt()}.")
            }
            if (category.isArchived) {
                return@withTransaction OperationResult.Error("A categoria '${category.name}' está arquivada. Selecione ou reative a categoria.")
            }
            val account = accountDao.getActiveAccountsOnce().firstOrNull { it.id == accountId }
                ?: return@withTransaction OperationResult.Error("Conta selecionada não encontrada.")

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

            val periods = periodDao.getPeriodsOnce()
            for (txItem in created) {
                val guard = FinancialRulesEngine.checkPeriodProtection(
                    targetDateMillis = txItem.competencyDateMillis,
                    periods = periods,
                    manualOverrideApproved = manualPeriodOverride
                )
                if (guard is PeriodGuardResult.RequiresManualResolution) {
                    return@withTransaction OperationResult.PeriodConflict(guard.periodKey, guard.periodStatus, guard.reason)
                }
            }

            val existingTransactions = transactionDao.getAllOnce()
            val firstDupCheck = FinancialRulesEngine.checkTransactionDuplicate(
                candidate = created.first(),
                existingTransactions = existingTransactions
            )
            if (firstDupCheck is DeduplicationResult.DuplicateDetected) {
                return@withTransaction OperationResult.Error(firstDupCheck.reason)
            }

            transactionDao.upsertAll(created)
            val overrideTag = if (manualPeriodOverride) " [Resolução manual em período fechado]" else ""
            created.forEach { tx ->
                logAudit(
                    entityType = "TRANSACTION",
                    entityId = tx.id,
                    action = "CREATE",
                    summary = AuditLogFormatter.encode(
                        headline = "${type.labelPt()}: '${tx.title}' (${CurrencyFormatter.formatCents(tx.plannedAmountCents)})$overrideTag",
                        changes = listOf(
                            AuditFieldChange("Descrição", "-", tx.title),
                            AuditFieldChange("Tipo", "-", tx.type.labelPt()),
                            AuditFieldChange("Valor Previsto", "-", CurrencyFormatter.formatCents(tx.plannedAmountCents)),
                            AuditFieldChange("Valor Efetivado", "-", CurrencyFormatter.formatCents(tx.effectiveAmountCents)),
                            AuditFieldChange("Situação", "-", tx.status.labelPt()),
                            AuditFieldChange("Data", "-", CurrencyFormatter.formatShortDate(tx.competencyDateMillis)),
                            AuditFieldChange("Categoria", "-", category.name),
                            AuditFieldChange("Conta / Cartão", "-", account.name)
                        )
                    )
                )
            }
            OperationResult.Success(created, "Lançamento salvo com sucesso.")
        }
        return notifyIfCommitted("TRANSACTION_CREATE_${type.name}", result)
    }

    suspend fun settleTransaction(
        transactionId: String,
        additionalAmountCents: Long,
        manualPeriodOverride: Boolean = false
    ): OperationResult<TransactionEntity> {
        val result = db.withTransaction {
        val existing = transactionDao.getById(transactionId)
            ?: return@withTransaction OperationResult.Error("Lançamento não encontrado.")
        val protectionError = checkTransactionProtection(existing, allowTransfer = true)
        if (protectionError != null) {
            return@withTransaction OperationResult.Error(protectionError)
        }
        if (additionalAmountCents <= 0L) {
            return@withTransaction OperationResult.Error("Informe um valor positivo para liquidação.")
        }

        val now = System.currentTimeMillis()
        val periods = periodDao.getPeriodsOnce()
        val competencyGuard = FinancialRulesEngine.checkPeriodProtection(
            targetDateMillis = existing.competencyDateMillis,
            periods = periods,
            manualOverrideApproved = manualPeriodOverride
        )
        if (competencyGuard is PeriodGuardResult.RequiresManualResolution) {
            return@withTransaction OperationResult.PeriodConflict(competencyGuard.periodKey, competencyGuard.periodStatus, competencyGuard.reason)
        }
        val settlementGuard = FinancialRulesEngine.checkPeriodProtection(
            targetDateMillis = now,
            periods = periods,
            manualOverrideApproved = manualPeriodOverride
        )
        if (settlementGuard is PeriodGuardResult.RequiresManualResolution) {
            return@withTransaction OperationResult.PeriodConflict(settlementGuard.periodKey, settlementGuard.periodStatus, settlementGuard.reason)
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
            summary = AuditLogFormatter.encode(
                headline = "Baixa de ${CurrencyFormatter.formatCents(additionalAmountCents)} em '${updated.title}' (${newStatus.labelPt()}).",
                changes = listOf(
                    AuditFieldChange("Situação", existing.status.labelPt(), newStatus.labelPt()),
                    AuditFieldChange(
                        "Valor Efetivado",
                        CurrencyFormatter.formatCents(existing.effectiveAmountCents),
                        CurrencyFormatter.formatCents(newEffective)
                    ),
                    AuditFieldChange(
                        "Data de Liquidação",
                        existing.settlementDateMillis?.let { CurrencyFormatter.formatShortDate(it) } ?: "-",
                        CurrencyFormatter.formatShortDate(now)
                    )
                )
            )
        )
        OperationResult.Success(updated, "Movimentação efetivada.")
        }
        return notifyIfCommitted("TRANSACTION_SETTLE", result)
    }

    suspend fun checkTransactionProtectionMessage(transactionId: String): OperationResult<TransactionEntity> {
        val existing = transactionDao.getById(transactionId)
            ?: return OperationResult.Error("Lançamento não encontrado.")
        val blockReason = checkTransactionProtection(existing, allowTransfer = false)
        return if (blockReason != null) {
            OperationResult.Error(blockReason)
        } else {
            OperationResult.Success(existing)
        }
    }

    suspend fun updateTransaction(
        transactionId: String,
        title: String,
        notes: String,
        type: TransactionType,
        status: TransactionStatus,
        plannedAmountCents: Long,
        effectiveAmountCents: Long,
        competencyDateMillis: Long,
        settlementDateMillis: Long? = null,
        categoryId: String,
        accountId: String,
        recurrence: RecurrenceFrequency = RecurrenceFrequency.NONE,
        manualPeriodOverride: Boolean = false
    ): OperationResult<TransactionEntity> {
        if (type == TransactionType.TRANSFER) {
            return OperationResult.Error("Use a transferência entre contas para movimentações internas.")
        }
        if (status == TransactionStatus.CANCELLED) {
            return OperationResult.Error("Para cancelar um lançamento, utilize a ação Excluir.")
        }
        val normalizedInputEffective = when (status) {
            TransactionStatus.PLANNED, TransactionStatus.DUE -> 0L
            TransactionStatus.SETTLED -> plannedAmountCents
            TransactionStatus.PARTIALLY_SETTLED -> effectiveAmountCents
            TransactionStatus.CANCELLED -> 0L
        }
        val validation = FinancialRulesEngine.validateTransaction(
            title = title,
            plannedAmountCents = plannedAmountCents,
            effectiveAmountCents = normalizedInputEffective,
            installments = 1,
            status = status
        )
        if (validation is ValidationResult.Invalid) {
            return OperationResult.Error(validation.reasons.first())
        }
        if (status == TransactionStatus.PARTIALLY_SETTLED && normalizedInputEffective <= 0L) {
            return OperationResult.Error("Informe um valor efetivado maior que zero para liquidação parcial.")
        }

        val result = db.withTransaction {
            val existing = transactionDao.getById(transactionId)
                ?: return@withTransaction OperationResult.Error("Lançamento não encontrado.")
            val blockReason = checkTransactionProtection(existing, allowTransfer = false)
            if (blockReason != null) {
                return@withTransaction OperationResult.Error(blockReason)
            }

            val accounts = accountDao.getActiveAccountsOnce()
            val newAccount = accounts.firstOrNull { it.id == accountId }
                ?: return@withTransaction OperationResult.Error("Conta selecionada não encontrada.")
            val oldAccountName = accounts.firstOrNull { it.id == existing.accountId }?.name ?: existing.accountId

            ensureStructuralCategoryPresent(categoryId)
            val categories = categoryDao.getAllOnce()
            val newCategory = categories.firstOrNull { it.id == categoryId }
                ?: return@withTransaction OperationResult.Error("Categoria selecionada não encontrada.")
            if (newCategory.type != type) {
                return@withTransaction OperationResult.Error(
                    "A categoria '${newCategory.name}' pertence a ${newCategory.type.labelPt()}, incompatível com ${type.labelPt()}."
                )
            }
            if (newCategory.isArchived && newCategory.id != existing.categoryId) {
                return@withTransaction OperationResult.Error(
                    "A categoria '${newCategory.name}' está arquivada. Escolha uma categoria ativa ou reative-a."
                )
            }
            val oldCategoryName = categories.firstOrNull { it.id == existing.categoryId }?.name ?: existing.categoryId

            val finalStatus = if (status == TransactionStatus.PARTIALLY_SETTLED && normalizedInputEffective >= plannedAmountCents) {
                TransactionStatus.SETTLED
            } else {
                status
            }
            val finalEffective = when (finalStatus) {
                TransactionStatus.PLANNED, TransactionStatus.DUE -> 0L
                TransactionStatus.SETTLED -> plannedAmountCents
                TransactionStatus.PARTIALLY_SETTLED -> normalizedInputEffective.coerceIn(1L, plannedAmountCents)
                TransactionStatus.CANCELLED -> 0L
            }
            val finalSettlementDate = when (finalStatus) {
                TransactionStatus.SETTLED, TransactionStatus.PARTIALLY_SETTLED ->
                    settlementDateMillis ?: existing.settlementDateMillis ?: competencyDateMillis
                TransactionStatus.PLANNED, TransactionStatus.DUE, TransactionStatus.CANCELLED -> null
            }

            val periods = periodDao.getPeriodsOnce()
            val touchedDates = listOfNotNull(
                existing.competencyDateMillis,
                existing.settlementDateMillis,
                competencyDateMillis,
                finalSettlementDate
            )
            for (dateMs in touchedDates) {
                val guard = FinancialRulesEngine.checkPeriodProtection(
                    targetDateMillis = dateMs,
                    periods = periods,
                    manualOverrideApproved = manualPeriodOverride
                )
                if (guard is PeriodGuardResult.RequiresManualResolution) {
                    return@withTransaction OperationResult.PeriodConflict(guard.periodKey, guard.periodStatus, guard.reason)
                }
            }

            val now = System.currentTimeMillis()
            val updated = existing.copy(
                title = title.trim(),
                notes = notes.trim(),
                type = type,
                status = finalStatus,
                plannedAmountCents = plannedAmountCents,
                effectiveAmountCents = finalEffective,
                competencyDateMillis = competencyDateMillis,
                dueDateMillis = competencyDateMillis,
                settlementDateMillis = finalSettlementDate,
                categoryId = categoryId,
                accountId = accountId,
                recurrence = recurrence,
                syncVersion = existing.syncVersion + 1,
                updatedAtMillis = now
            )

            val allTransactions = transactionDao.getAllOnce()
            val dupCheck = FinancialRulesEngine.checkTransactionDuplicate(
                candidate = updated,
                existingTransactions = allTransactions,
                excludeTransactionId = existing.id
            )
            if (dupCheck is DeduplicationResult.DuplicateDetected) {
                return@withTransaction OperationResult.Error(dupCheck.reason)
            }

            transactionDao.update(updated)

            val changes = buildList {
                if (existing.title != updated.title) {
                    add(AuditFieldChange("Descrição", existing.title, updated.title))
                }
                if (existing.type != updated.type) {
                    add(AuditFieldChange("Tipo", existing.type.labelPt(), updated.type.labelPt()))
                }
                if (existing.plannedAmountCents != updated.plannedAmountCents) {
                    add(
                        AuditFieldChange(
                            "Valor Previsto",
                            CurrencyFormatter.formatCents(existing.plannedAmountCents),
                            CurrencyFormatter.formatCents(updated.plannedAmountCents)
                        )
                    )
                }
                if (existing.effectiveAmountCents != updated.effectiveAmountCents) {
                    add(
                        AuditFieldChange(
                            "Valor Efetivado",
                            CurrencyFormatter.formatCents(existing.effectiveAmountCents),
                            CurrencyFormatter.formatCents(updated.effectiveAmountCents)
                        )
                    )
                }
                if (existing.status != updated.status) {
                    add(AuditFieldChange("Situação", existing.status.labelPt(), updated.status.labelPt()))
                }
                if (CurrencyFormatter.formatShortDate(existing.competencyDateMillis) !=
                    CurrencyFormatter.formatShortDate(updated.competencyDateMillis)
                ) {
                    add(
                        AuditFieldChange(
                            "Data",
                            CurrencyFormatter.formatShortDate(existing.competencyDateMillis),
                            CurrencyFormatter.formatShortDate(updated.competencyDateMillis)
                        )
                    )
                }
                val oldSettleStr = existing.settlementDateMillis?.let { CurrencyFormatter.formatShortDate(it) } ?: "-"
                val newSettleStr = updated.settlementDateMillis?.let { CurrencyFormatter.formatShortDate(it) } ?: "-"
                if (oldSettleStr != newSettleStr) {
                    add(AuditFieldChange("Liquidação", oldSettleStr, newSettleStr))
                }
                if (existing.categoryId != updated.categoryId) {
                    add(AuditFieldChange("Categoria", oldCategoryName, newCategory.name))
                }
                if (existing.accountId != updated.accountId) {
                    add(AuditFieldChange("Conta / Cartão", oldAccountName, newAccount.name))
                }
                if (existing.recurrence != updated.recurrence) {
                    add(AuditFieldChange("Recorrência", existing.recurrence.labelPt(), updated.recurrence.labelPt()))
                }
                if (existing.notes != updated.notes) {
                    add(AuditFieldChange("Observações", existing.notes.ifBlank { "-" }, updated.notes.ifBlank { "-" }))
                }
            }

            val overrideTag = if (manualPeriodOverride) " [Resolução manual em período fechado]" else ""
            val headline = if (changes.isEmpty()) {
                "Lançamento '${updated.title}' revisado sem alterações.$overrideTag"
            } else {
                "Lançamento '${updated.title}' editado (${changes.size} alteração(ões)).$overrideTag"
            }
            logAudit(
                entityType = "TRANSACTION",
                entityId = updated.id,
                action = "UPDATE",
                summary = AuditLogFormatter.encode(headline = headline, changes = changes)
            )
            OperationResult.Success(updated, "Lançamento atualizado com sucesso.")
        }
        return notifyIfCommitted("TRANSACTION_UPDATE", result)
    }

    suspend fun cancelTransaction(
        transactionId: String,
        reason: String = "",
        manualPeriodOverride: Boolean = false
    ): OperationResult<TransactionEntity> {
        val result = db.withTransaction {
        val existing = transactionDao.getById(transactionId)
            ?: return@withTransaction OperationResult.Error("Lançamento não encontrado.")
        val blockReason = checkTransactionProtection(existing, allowTransfer = true)
        if (blockReason != null) {
            return@withTransaction OperationResult.Error(blockReason)
        }

        val periods = periodDao.getPeriodsOnce()
        val touchedDates = listOfNotNull(existing.competencyDateMillis, existing.settlementDateMillis)
        for (dateMs in touchedDates) {
            val guard = FinancialRulesEngine.checkPeriodProtection(
                targetDateMillis = dateMs,
                periods = periods,
                manualOverrideApproved = manualPeriodOverride
            )
            if (guard is PeriodGuardResult.RequiresManualResolution) {
                return@withTransaction OperationResult.PeriodConflict(guard.periodKey, guard.periodStatus, guard.reason)
            }
        }

        val now = System.currentTimeMillis()
        val updated = existing.copy(
            status = TransactionStatus.CANCELLED,
            syncVersion = existing.syncVersion + 1,
            updatedAtMillis = now
        )
        transactionDao.update(updated)

        val reversedAmount = if (existing.effectiveAmountCents > 0L) {
            existing.effectiveAmountCents
        } else {
            existing.plannedAmountCents
        }
        val cleanReason = reason.trim()
        val changes = buildList {
            add(AuditFieldChange("Situação", existing.status.labelPt(), TransactionStatus.CANCELLED.labelPt()))
            add(AuditFieldChange("Valor Cancelado", CurrencyFormatter.formatCents(reversedAmount), "R$ 0,00"))
            if (cleanReason.isNotBlank()) {
                add(AuditFieldChange("Motivo", "-", cleanReason))
            }
        }
        val overrideTag = if (manualPeriodOverride) " [Resolução manual em período fechado]" else ""
        logAudit(
            entityType = "TRANSACTION",
            entityId = updated.id,
            action = "CANCEL",
            summary = AuditLogFormatter.encode(
                headline = "Lançamento '${updated.title}' cancelado (${CurrencyFormatter.formatCents(reversedAmount)}).$overrideTag",
                changes = changes
            )
        )
        OperationResult.Success(updated, "Lançamento cancelado e saldo recalculado.")
        }
        return notifyIfCommitted("TRANSACTION_CANCEL", result)
    }

    private suspend fun checkTransactionProtection(
        tx: TransactionEntity,
        allowTransfer: Boolean
    ): String? {
        if (tx.status == TransactionStatus.CANCELLED) {
            return "Este lançamento já está cancelado e permanece apenas no histórico."
        }
        if (tx.externalSource == ExternalSourceSystem.AUTOVEX_ADX ||
            tx.externalSource == ExternalSourceSystem.FUTURE_SYNC ||
            tx.syncState != SyncState.LOCAL_ONLY
        ) {
            return "Lançamento importado via integração (${tx.externalSource.name}) é protegido contra edição e exclusão manual. Gerencie a origem no AUTOVEX ou na aba Veículos / Reembolsos."
        }
        if (tx.reimbursementId != null || reimbursementDao.findByLinkedTransactionId(tx.id) != null) {
            return "Lançamento vinculado a um reembolso. Utilize a aba Veículos / Reembolsos para manter a conciliação financeira íntegra."
        }
        if (tx.vehicleId != null || vehicleDao.findByLinkedTransactionId(tx.id) != null) {
            return "Lançamento vinculado a evento veicular. Gerencie pela aba Veículos para preservar histórico e quilometragem."
        }
        if (!allowTransfer && tx.type == TransactionType.TRANSFER) {
            return "Transferências entre contas não são editáveis pelo formulário de receitas e despesas."
        }
        return null
    }

    suspend fun createTransfer(
        fromAccountId: String,
        toAccountId: String,
        amountCents: Long,
        description: String,
        transferDateMillis: Long = System.currentTimeMillis(),
        manualPeriodOverride: Boolean = false
    ): OperationResult<TransactionEntity> {
        if (fromAccountId.isBlank() || toAccountId.isBlank()) {
            return OperationResult.Error("Selecione contas de origem e destino válidas.")
        }
        if (fromAccountId == toAccountId) {
            return OperationResult.Error("Selecione contas de origem e destino diferentes.")
        }
        if (amountCents <= 0L) {
            return OperationResult.Error("O valor da transferência deve ser maior que zero.")
        }
        val result = db.withTransaction {
            val periods = periodDao.getPeriodsOnce()
            val guard = FinancialRulesEngine.checkPeriodProtection(
                targetDateMillis = transferDateMillis,
                periods = periods,
                manualOverrideApproved = manualPeriodOverride
            )
            if (guard is PeriodGuardResult.RequiresManualResolution) {
                return@withTransaction OperationResult.PeriodConflict(
                    periodKey = guard.periodKey,
                    periodStatus = guard.periodStatus,
                    reason = guard.reason
                )
            }
            val activeAccounts = accountDao.getActiveAccountsOnce()
            if (activeAccounts.none { it.id == fromAccountId }) {
                return@withTransaction OperationResult.Error("Conta de origem não encontrada.")
            }
            if (activeAccounts.none { it.id == toAccountId }) {
                return@withTransaction OperationResult.Error("Conta de destino não encontrada.")
            }
            ensureStructuralCategoryPresent("cat_trf_internal")

            val now = System.currentTimeMillis()
            val tx = TransactionEntity(
                title = description.ifBlank { "Transferência entre Contas" },
                type = TransactionType.TRANSFER,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = amountCents,
                effectiveAmountCents = amountCents,
                competencyDateMillis = transferDateMillis,
                dueDateMillis = transferDateMillis,
                settlementDateMillis = transferDateMillis,
                categoryId = "cat_trf_internal",
                accountId = fromAccountId,
                destinationAccountId = toAccountId,
                createdAtMillis = now,
                updatedAtMillis = now
            )
            val existingTransactions = transactionDao.getAllOnce()
            val dupCheck = FinancialRulesEngine.checkTransactionDuplicate(tx, existingTransactions)
            if (dupCheck is DeduplicationResult.DuplicateDetected) {
                return@withTransaction OperationResult.Error(dupCheck.reason)
            }
            transactionDao.upsert(tx)
            val overrideTag = if (manualPeriodOverride && FinancialRulesEngine.checkPeriodProtection(
                    targetDateMillis = transferDateMillis,
                    periods = periods,
                    manualOverrideApproved = false
                ) is PeriodGuardResult.RequiresManualResolution
            ) {
                " [Resolução manual em período fechado]"
            } else {
                ""
            }
            logAudit(
                entityType = "TRANSFER",
                entityId = tx.id,
                action = "CREATE",
                summary = "Transferência de ${CurrencyFormatter.formatCents(amountCents)}.$overrideTag"
            )
            OperationResult.Success(tx, "Transferência realizada.")
        }
        return notifyIfCommitted("TRANSFER_CREATE", result)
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
        val result = db.withTransaction {
            vehicleDao.upsertVehicle(entity)
            logAudit("VEHICLE", entity.id, "CREATE", "Veículo '${entity.name}' (${entity.plate}) cadastrado.")
            OperationResult.Success(entity, "Veículo cadastrado.")
        }
        return notifyIfCommitted("VEHICLE_CREATE", result)
    }

    /**
     * Registers a vehicle event (Fuel, Maintenance, Toll, Operational, Trip).
     * Enforces period protection, atomic multi-table persistence, anti-duplication,
     * original toll source preservation, and WORK vs PERSONAL reimbursement rules.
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
        eventDateMillis: Long = System.currentTimeMillis(),
        manualPeriodOverride: Boolean = false
    ): OperationResult<VehicleEventEntity> {
        if (vehicleId.isBlank()) return OperationResult.Error("Selecione um veículo válido para registrar o evento.")
        if (description.isBlank()) return OperationResult.Error("Informe a descrição do evento veicular.")
        if (costType == VehicleCostType.TOLL && tollSource.isNullOrBlank()) {
            return OperationResult.Error("Informe a fonte original do pedágio (ex.: Sem Parar, Veloe, Manual).")
        }

        val result = db.withTransaction {
            val periods = periodDao.getPeriodsOnce()
            val guard = FinancialRulesEngine.checkPeriodProtection(
                targetDateMillis = eventDateMillis,
                periods = periods,
                manualOverrideApproved = manualPeriodOverride
            )
            if (guard is PeriodGuardResult.RequiresManualResolution) {
                return@withTransaction OperationResult.PeriodConflict(
                    periodKey = guard.periodKey,
                    periodStatus = guard.periodStatus,
                    reason = guard.reason
                )
            }

            val vehicle = vehicleDao.getVehiclesOnce().firstOrNull { it.id == vehicleId }
                ?: return@withTransaction OperationResult.Error("Veículo selecionado não encontrado.")
            if (amountCents > 0L && !accountId.isNullOrBlank() &&
                accountDao.getActiveAccountsOnce().none { it.id == accountId }
            ) {
                return@withTransaction OperationResult.Error("Conta de débito selecionada não encontrada.")
            }

            val existingEvents = vehicleDao.getVehicleEventsOnce()
            val candidate = VehicleEventEntity(
                vehicleId = vehicle.id,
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
                return@withTransaction OperationResult.Error(dupCheck.reason)
            }

            val overrideTag = if (manualPeriodOverride && FinancialRulesEngine.checkPeriodProtection(
                    targetDateMillis = eventDateMillis,
                    periods = periods,
                    manualOverrideApproved = false
                ) is PeriodGuardResult.RequiresManualResolution
            ) {
                " [Resolução manual em período fechado]"
            } else {
                ""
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
                ensureStructuralCategoryPresent(catId)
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
                    vehicleId = vehicle.id,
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
                        "Reembolso de trabalho gerado: ${CurrencyFormatter.formatCents(due)} (${distanceKm} km).$overrideTag"
                    )
                }
            }

            logAudit("VEHICLE_EVENT", savedEvent.id, "CREATE", "${costType.name}: '${savedEvent.description}'.$overrideTag")
            OperationResult.Success(savedEvent, "Evento veicular registrado.")
        }
        return notifyIfCommitted("VEHICLE_EVENT_CREATE", result)
    }

    suspend fun requestReimbursement(
        reimbursementId: String,
        requestDateMillis: Long = System.currentTimeMillis(),
        manualPeriodOverride: Boolean = false
    ): OperationResult<ReimbursementEntity> {
        val result = db.withTransaction {
            val item = reimbursementDao.getById(reimbursementId)
                ?: return@withTransaction OperationResult.Error("Reembolso não encontrado.")
            val periods = periodDao.getPeriodsOnce()
            val guard = FinancialRulesEngine.checkPeriodProtection(
                targetDateMillis = requestDateMillis,
                periods = periods,
                manualOverrideApproved = manualPeriodOverride
            )
            if (guard is PeriodGuardResult.RequiresManualResolution) {
                return@withTransaction OperationResult.PeriodConflict(
                    periodKey = guard.periodKey,
                    periodStatus = guard.periodStatus,
                    reason = guard.reason
                )
            }
            val now = System.currentTimeMillis()
            val updated = item.copy(
                amountRequestedCents = item.amountDueCents,
                status = FinancialRulesEngine.resolveReimbursementStatus(
                    item.amountDueCents,
                    item.amountDueCents,
                    item.amountReceivedCents
                ),
                updatedAtMillis = now
            )
            reimbursementDao.upsert(updated)
            val overrideTag = if (manualPeriodOverride && FinancialRulesEngine.checkPeriodProtection(
                    targetDateMillis = requestDateMillis,
                    periods = periods,
                    manualOverrideApproved = false
                ) is PeriodGuardResult.RequiresManualResolution
            ) {
                " [Resolução manual em período fechado]"
            } else {
                ""
            }
            logAudit(
                entityType = "REIMBURSEMENT",
                entityId = updated.id,
                action = "REQUEST",
                summary = "Reembolso solicitado: ${CurrencyFormatter.formatCents(updated.amountRequestedCents)}.$overrideTag",
                timestampMillis = requestDateMillis
            )
            OperationResult.Success(updated, "Reembolso marcado como solicitado.")
        }
        return notifyIfCommitted("REIMBURSEMENT_REQUEST", result)
    }

    /**
     * Records an actual cash receipt event for a reimbursement as an individual INCOME
     * [TransactionEntity] tagged with [reimbursementId], preserving the exact effective receipt
     * date/competency of every partial receipt without ever overwriting earlier receipts.
     * Enforces period protection strictly on [receiptDateMillis] (the affected cash competency),
     * allowing legitimate receipts in an open period for events from a previous closed period.
     */
    suspend fun receiveReimbursement(
        reimbursementId: String,
        receivedAmountCents: Long,
        targetAccountId: String,
        receiptDateMillis: Long = System.currentTimeMillis(),
        manualPeriodOverride: Boolean = false
    ): OperationResult<ReimbursementEntity> {
        if (receivedAmountCents <= 0L) return OperationResult.Error("Informe um valor recebido positivo.")
        if (targetAccountId.isBlank()) return OperationResult.Error("Selecione a conta de recebimento.")

        val result = db.withTransaction {
            val item = reimbursementDao.getById(reimbursementId)
                ?: return@withTransaction OperationResult.Error("Reembolso não encontrado.")
            val remainingDue = (item.amountDueCents - item.amountReceivedCents).coerceAtLeast(0L)
            if (remainingDue <= 0L) {
                return@withTransaction OperationResult.Error("Este reembolso já foi integralmente recebido.")
            }

            val periods = periodDao.getPeriodsOnce()
            val guard = FinancialRulesEngine.checkPeriodProtection(
                targetDateMillis = receiptDateMillis,
                periods = periods,
                manualOverrideApproved = manualPeriodOverride
            )
            if (guard is PeriodGuardResult.RequiresManualResolution) {
                return@withTransaction OperationResult.PeriodConflict(
                    periodKey = guard.periodKey,
                    periodStatus = guard.periodStatus,
                    reason = guard.reason
                )
            }
            if (accountDao.getActiveAccountsOnce().none { it.id == targetAccountId }) {
                return@withTransaction OperationResult.Error("Conta de recebimento não encontrada.")
            }
            if (vehicleDao.getVehiclesOnce().none { it.id == item.vehicleId }) {
                return@withTransaction OperationResult.Error("Veículo vinculado ao reembolso não encontrado.")
            }
            ensureStructuralCategoryPresent("cat_inc_reimb")

            val now = System.currentTimeMillis()
            val appliedAmountCents = receivedAmountCents.coerceAtMost(remainingDue)
            val newReceived = item.amountReceivedCents + appliedAmountCents
            val newRequested = maxOf(item.amountRequestedCents, newReceived)
            val newStatus = FinancialRulesEngine.resolveReimbursementStatus(
                item.amountDueCents,
                newRequested,
                newReceived
            )

            // Preserve every partial receipt as its own immutable cash-flow TransactionEntity
            val existingReceiptTxs = transactionDao.getByReimbursementId(item.id)
                .filter { it.status != TransactionStatus.CANCELLED && it.type == TransactionType.INCOME }
            val receiptSeq = existingReceiptTxs.size + 1
            val isPartialOrMultiple = newReceived < item.amountDueCents || receiptSeq > 1
            val txTitle = if (isPartialOrMultiple) {
                "${item.description} (Recebimento #$receiptSeq)"
            } else {
                item.description
            }
            val cashFlowTx = TransactionEntity(
                title = txTitle,
                notes = "Entrada de fluxo de caixa vinculada ao reembolso ${item.id.take(8)} • Recebimento #$receiptSeq",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = appliedAmountCents,
                effectiveAmountCents = appliedAmountCents,
                competencyDateMillis = receiptDateMillis,
                dueDateMillis = receiptDateMillis,
                settlementDateMillis = receiptDateMillis,
                categoryId = "cat_inc_reimb",
                accountId = targetAccountId,
                vehicleId = item.vehicleId,
                reimbursementId = item.id,
                createdAtMillis = now,
                updatedAtMillis = now
            )
            transactionDao.upsert(cashFlowTx)

            val updated = item.copy(
                amountRequestedCents = newRequested,
                amountReceivedCents = newReceived,
                status = newStatus,
                linkedCashFlowTransactionId = cashFlowTx.id,
                updatedAtMillis = now
            )
            reimbursementDao.upsert(updated)
            val overrideTag = if (manualPeriodOverride && FinancialRulesEngine.checkPeriodProtection(
                    targetDateMillis = receiptDateMillis,
                    periods = periods,
                    manualOverrideApproved = false
                ) is PeriodGuardResult.RequiresManualResolution
            ) {
                " [Resolução manual em período fechado]"
            } else {
                ""
            }
            logAudit(
                "REIMBURSEMENT",
                updated.id,
                "RECEIVE",
                "Recebimento #$receiptSeq de reembolso ${CurrencyFormatter.formatCents(appliedAmountCents)} (tx ${cashFlowTx.id.take(8)}) na competência ${CurrencyFormatter.formatMonthKey(receiptDateMillis)}.$overrideTag"
            )
            OperationResult.Success(updated, "Reembolso recebido e lançado no fluxo de caixa.")
        }
        return notifyIfCommitted("REIMBURSEMENT_RECEIVE", result)
    }

    fun observePeriodAuditLogs(periodKey: String): Flow<List<AuditLogEntity>> =
        auditLogDao.observeLogsForEntity("PERIOD", periodKey)

    suspend fun getPeriodAuditLogsOnce(periodKey: String): List<AuditLogEntity> =
        auditLogDao.getLogsForEntityOnce("PERIOD", periodKey)

    suspend fun closeOrReconcilePeriod(
        periodKey: String,
        targetStatus: PeriodStatus,
        note: String = "",
        nowMillis: Long = System.currentTimeMillis()
    ): OperationResult<FinancialPeriodEntity> {
        if (targetStatus != PeriodStatus.RECONCILED && targetStatus != PeriodStatus.CLOSED) {
            return OperationResult.Error("Transição inválida: utilize a reabertura auditada para retornar para Aberto.")
        }
        if (FinancialRulesEngine.parsePeriodKey(periodKey) == null) {
            return OperationResult.Error("Competência inválida: $periodKey.")
        }
        val result = db.withTransaction {
            val existingPeriods = periodDao.getPeriodsOnce()
            val previousStatus = existingPeriods.firstOrNull { it.periodKey == periodKey }?.status ?: PeriodStatus.OPEN
            if (previousStatus == targetStatus) {
                val label = if (targetStatus == PeriodStatus.CLOSED) "Fechado" else "Conciliado"
                return@withTransaction OperationResult.Error("O período ${CurrencyFormatter.formatMonthLabel(periodKey)} já está $label.")
            }

            val snapshotStats = FinancialRulesEngine.computeMonthlyControlSnapshotForKey(
                periodKey = periodKey,
                transactions = transactionDao.getAllOnce(),
                vehicleEvents = vehicleDao.getVehicleEventsOnce(),
                reimbursements = reimbursementDao.getAllOnce(),
                periods = existingPeriods,
                nowMillis = nowMillis
            )
            val closingSnapshot = PeriodClosingSnapshot(
                periodKey = periodKey,
                previousStatus = previousStatus,
                newStatus = targetStatus,
                snapshotTimestampMillis = nowMillis,
                effectiveIncomeCents = snapshotStats.incomeEffectiveCents,
                plannedIncomeCents = snapshotStats.incomePlannedCents,
                effectiveExpenseCents = snapshotStats.expenseEffectiveCents,
                plannedExpenseCents = snapshotStats.expensePlannedCents,
                netEffectiveCents = snapshotStats.netEffectiveCents,
                netProjectedCents = snapshotStats.netProjectedCents,
                payableInMonthCents = snapshotStats.payableInMonthCents,
                receivableInMonthCents = snapshotStats.receivableInMonthCents,
                pendingReimbursementsInMonthCents = snapshotStats.pendingReimbursementsInMonthCents,
                openItemsCount = snapshotStats.openItemsCount,
                cancelledItemsCount = snapshotStats.cancelledItemsCount,
                note = note.trim()
            )
            val period = FinancialPeriodEntity(
                periodKey = periodKey,
                status = targetStatus,
                closedAtMillis = nowMillis,
                notes = when {
                    note.isNotBlank() -> note.trim()
                    targetStatus == PeriodStatus.CLOSED -> "Período fechado após conferência"
                    else -> "Período conciliado para conferência"
                }
            )
            periodDao.upsert(period)
            logAudit(
                entityType = "PERIOD",
                entityId = periodKey,
                action = targetStatus.name,
                summary = AuditLogFormatter.encodePeriodSnapshot(closingSnapshot),
                timestampMillis = nowMillis
            )
            val msg = if (targetStatus == PeriodStatus.CLOSED) {
                "Período ${CurrencyFormatter.formatMonthLabel(periodKey)} fechado com snapshot auditável."
            } else {
                "Período ${CurrencyFormatter.formatMonthLabel(periodKey)} marcado como conciliado."
            }
            OperationResult.Success(period, msg)
        }
        return notifyIfCommitted("PERIOD_STATUS_CHANGE", result)
    }

    suspend fun reopenPeriod(
        periodKey: String,
        reason: String,
        nowMillis: Long = System.currentTimeMillis()
    ): OperationResult<FinancialPeriodEntity> {
        val cleanReason = reason.trim()
        if (cleanReason.isEmpty()) {
            return OperationResult.Error("Informe a justificativa obrigatória para reabrir o período.")
        }
        if (FinancialRulesEngine.parsePeriodKey(periodKey) == null) {
            return OperationResult.Error("Competência inválida: $periodKey.")
        }
        val result = db.withTransaction {
            val existingPeriods = periodDao.getPeriodsOnce()
            val previousStatus = existingPeriods.firstOrNull { it.periodKey == periodKey }?.status ?: PeriodStatus.OPEN
            if (previousStatus == PeriodStatus.OPEN) {
                return@withTransaction OperationResult.Error("O período ${CurrencyFormatter.formatMonthLabel(periodKey)} já está Aberto.")
            }
            val period = FinancialPeriodEntity(
                periodKey = periodKey,
                status = PeriodStatus.OPEN,
                closedAtMillis = null,
                notes = "Reaberto (${previousStatus.name} -> OPEN): $cleanReason"
            )
            periodDao.upsert(period)
            logAudit(
                entityType = "PERIOD",
                entityId = periodKey,
                action = "REOPEN",
                summary = AuditLogFormatter.encodePeriodReopen(
                    periodKey = periodKey,
                    previousStatus = previousStatus,
                    reason = cleanReason,
                    timestampMillis = nowMillis
                ),
                timestampMillis = nowMillis
            )
            OperationResult.Success(
                period,
                "Período ${CurrencyFormatter.formatMonthLabel(periodKey)} reaberto e registrado na auditoria."
            )
        }
        return notifyIfCommitted("PERIOD_REOPEN", result)
    }

    suspend fun updatePeriodStatus(
        periodKey: String,
        newStatus: PeriodStatus,
        reason: String = "",
        nowMillis: Long = System.currentTimeMillis()
    ): OperationResult<FinancialPeriodEntity> {
        return when (newStatus) {
            PeriodStatus.RECONCILED, PeriodStatus.CLOSED ->
                closeOrReconcilePeriod(periodKey, newStatus, note = reason, nowMillis = nowMillis)
            PeriodStatus.OPEN ->
                reopenPeriod(periodKey, reason = reason, nowMillis = nowMillis)
        }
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
        db.withTransaction {
        clearDemoDatasetInternal()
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
        onDataCommitted("DEMO_DATASET_LOADED")
    }

    suspend fun clearDemoDataset() {
        db.withTransaction {
            clearDemoDatasetInternal()
        }
        onDataCommitted("DEMO_DATASET_CLEARED")
    }

    private suspend fun clearDemoDatasetInternal() {
        val now = System.currentTimeMillis()
        val allAccounts = accountDao.getAllOnce()
        val allVehicles = vehicleDao.getVehiclesOnce()
        val allEvents = vehicleDao.getVehicleEventsOnce()
        val allReimbursements = reimbursementDao.getAllOnce()
        val allTransactions = transactionDao.getAllOnce()

        val demoAccountsById = allAccounts.filter { it.isDemoData }.associateBy { it.id }
        val demoVehiclesById = allVehicles.filter { it.isDemoData }.associateBy { it.id }
        val demoEventsById = allEvents.filter { it.isDemoData }.associateBy { it.id }
        val demoReimbsById = allReimbursements.filter { it.isDemoData }.associateBy { it.id }
        val demoTxIds = allTransactions.filter { it.isDemoData }.mapTo(HashSet()) { it.id }

        val realTransactions = allTransactions.filter { !it.isDemoData }
        val realEvents = allEvents.filter { !it.isDemoData }
        val realReimbursements = allReimbursements.filter { !it.isDemoData }
        val realTxIds = realTransactions.mapTo(HashSet()) { it.id }

        // Preserve referential integrity if any user-created real record references a Demo parent
        // (e.g., an income registered into demo_acc_checking, a vehicle event on demo_veh_01,
        // or a receipt registered against demo_reimb_01).
        val neededDemoAccountIds = realTransactions
            .flatMap { listOfNotNull(it.accountId, it.destinationAccountId) }
            .filter { it in demoAccountsById }
            .toSet()

        val neededDemoReimbIds = realTransactions
            .mapNotNull { it.reimbursementId }
            .filter { it in demoReimbsById }
            .toSet()

        val neededDemoEventIds = (
            realReimbursements.map { it.vehicleEventId } +
                neededDemoReimbIds.mapNotNull { demoReimbsById[it]?.vehicleEventId }
            )
            .filter { it in demoEventsById }
            .toSet()

        val neededDemoVehicleIds = (
            realTransactions.mapNotNull { it.vehicleId } +
                realEvents.map { it.vehicleId } +
                realReimbursements.map { it.vehicleId } +
                neededDemoEventIds.mapNotNull { demoEventsById[it]?.vehicleId } +
                neededDemoReimbIds.mapNotNull { demoReimbsById[it]?.vehicleId }
            )
            .filter { it in demoVehiclesById }
            .toSet()

        val accountIdRemap = linkedMapOf<String, String>()
        neededDemoAccountIds.forEach { demoId ->
            val demoAcc = demoAccountsById[demoId] ?: return@forEach
            val cleanName = demoAcc.name.removeSuffix(" [DEMO]").trim().ifBlank { demoAcc.name }
            val preserved = demoAcc.copy(
                id = UUID.randomUUID().toString(),
                name = cleanName,
                initialBalanceCents = 0L,
                isDemoData = false,
                updatedAtMillis = now
            )
            accountDao.upsert(preserved)
            accountIdRemap[demoId] = preserved.id
        }

        val vehicleIdRemap = linkedMapOf<String, String>()
        neededDemoVehicleIds.forEach { demoId ->
            val demoVeh = demoVehiclesById[demoId] ?: return@forEach
            val cleanName = demoVeh.name.removeSuffix(" [DEMO]").trim().ifBlank { demoVeh.name }
            val preserved = demoVeh.copy(
                id = UUID.randomUUID().toString(),
                name = cleanName,
                externalVehicleId = null,
                isDemoData = false,
                updatedAtMillis = now
            )
            vehicleDao.upsertVehicle(preserved)
            vehicleIdRemap[demoId] = preserved.id
        }

        val eventIdRemap = linkedMapOf<String, String>()
        neededDemoEventIds.forEach { demoId ->
            val demoEv = demoEventsById[demoId] ?: return@forEach
            val mappedVehId = vehicleIdRemap[demoEv.vehicleId] ?: demoEv.vehicleId
            val safeLinkedTxId = demoEv.linkedTransactionId?.takeIf { it in realTxIds }
            val preserved = demoEv.copy(
                id = UUID.randomUUID().toString(),
                vehicleId = mappedVehId,
                linkedTransactionId = safeLinkedTxId,
                isDemoData = false
            )
            vehicleDao.upsertEvent(preserved)
            eventIdRemap[demoId] = preserved.id
        }

        val reimbIdRemap = linkedMapOf<String, String>()
        neededDemoReimbIds.forEach { demoId ->
            val demoReimb = demoReimbsById[demoId] ?: return@forEach
            val mappedVehId = vehicleIdRemap[demoReimb.vehicleId] ?: demoReimb.vehicleId
            val mappedEvId = eventIdRemap[demoReimb.vehicleEventId] ?: demoReimb.vehicleEventId
            val safeLinkedTxId = demoReimb.linkedCashFlowTransactionId?.takeIf { it in realTxIds }
            val preserved = demoReimb.copy(
                id = UUID.randomUUID().toString(),
                vehicleId = mappedVehId,
                vehicleEventId = mappedEvId,
                linkedCashFlowTransactionId = safeLinkedTxId,
                isDemoData = false,
                updatedAtMillis = now
            )
            reimbursementDao.upsert(preserved)
            reimbIdRemap[demoId] = preserved.id
        }

        realTransactions.forEach { tx ->
            val newAcc = accountIdRemap[tx.accountId] ?: tx.accountId
            val newDest = tx.destinationAccountId?.let { accountIdRemap[it] ?: it }
            val newVeh = tx.vehicleId?.let { vehicleIdRemap[it] ?: it }
            val newReimb = tx.reimbursementId?.let { reimbIdRemap[it] ?: it }
            if (newAcc != tx.accountId ||
                newDest != tx.destinationAccountId ||
                newVeh != tx.vehicleId ||
                newReimb != tx.reimbursementId
            ) {
                transactionDao.upsert(
                    tx.copy(
                        accountId = newAcc,
                        destinationAccountId = newDest,
                        vehicleId = newVeh,
                        reimbursementId = newReimb,
                        updatedAtMillis = now
                    )
                )
            }
        }

        realEvents.forEach { ev ->
            val newVeh = vehicleIdRemap[ev.vehicleId] ?: ev.vehicleId
            val newLinkedTx = if (ev.linkedTransactionId in demoTxIds) null else ev.linkedTransactionId
            if (newVeh != ev.vehicleId || newLinkedTx != ev.linkedTransactionId) {
                vehicleDao.upsertEvent(
                    ev.copy(
                        vehicleId = newVeh,
                        linkedTransactionId = newLinkedTx
                    )
                )
            }
        }

        realReimbursements.forEach { reimb ->
            val newVeh = vehicleIdRemap[reimb.vehicleId] ?: reimb.vehicleId
            val newEv = eventIdRemap[reimb.vehicleEventId] ?: reimb.vehicleEventId
            val newLinkedTx = if (reimb.linkedCashFlowTransactionId in demoTxIds) null else reimb.linkedCashFlowTransactionId
            if (newVeh != reimb.vehicleId ||
                newEv != reimb.vehicleEventId ||
                newLinkedTx != reimb.linkedCashFlowTransactionId
            ) {
                reimbursementDao.upsert(
                    reimb.copy(
                        vehicleId = newVeh,
                        vehicleEventId = newEv,
                        linkedCashFlowTransactionId = newLinkedTx,
                        updatedAtMillis = now
                    )
                )
            }
        }

        reimbursementDao.deleteDemoReimbursements()
        vehicleDao.deleteDemoVehicleEvents()
        vehicleDao.deleteDemoVehicles()
        transactionDao.deleteDemoTransactions()
        accountDao.deleteDemoAccounts()
        logAudit("DEMO", "DATASET", "CLEAR", "Todos os dados demonstrativos foram removidos.")
    }

    private fun <T> notifyIfCommitted(
        reason: String,
        result: OperationResult<T>
    ): OperationResult<T> {
        if (result is OperationResult.Success) {
            onDataCommitted(reason)
        }
        return result
    }

    private suspend fun logAudit(
        entityType: String,
        entityId: String,
        action: String,
        summary: String,
        timestampMillis: Long = System.currentTimeMillis()
    ) {
        auditLogDao.insert(
            AuditLogEntity(
                entityType = entityType,
                entityId = entityId,
                action = action,
                summary = summary,
                timestampMillis = timestampMillis
            )
        )
    }
}
