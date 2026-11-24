package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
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
import com.example.data.repository.FinanceRepository
import com.example.data.repository.OperationResult
import com.example.domain.model.AccountType
import com.example.domain.model.AdvancedFinancialReport
import com.example.domain.model.AdvancedReportFilter
import com.example.domain.model.DashboardSummary
import com.example.domain.model.FinancialHealthAnalysis
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.PeriodStatus
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.AdvancedReportsCalculator
import com.example.domain.rules.FinancialRulesEngine
import com.example.data.local.AdxConflictEntity
import com.example.data.local.AdxPackageHistoryEntity
import com.example.integration.adx.AdxDiagnosticPreview
import com.example.integration.adx.AdxReceipt
import com.example.integration.adx.AdxReceiptV1
import com.example.integration.adx.AndroidKeystoreAdxTrustStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar

data class AdxReceiverUiState(
    val isBusy: Boolean = false,
    val showImportDialog: Boolean = false,
    val preview: AdxDiagnosticPreview? = null,
    val committedReceipt: AdxReceiptV1? = null,
    val statusMessage: String? = null,
    val isError: Boolean = false,
    val trustedAutovexFingerprint: String? = null,
    val vexFinKeyFingerprint: String = "",
    val vexFinPublicKeyBase64: String = "",
    val vexFinFullFingerprintSha256: String = "",
    val vexFinPublicKeyPem: String = "",
    val vexFinIdentityShareText: String = ""
)

data class PendingPeriodConflict(
    val periodKey: String,
    val periodStatus: PeriodStatus,
    val reason: String,
    val onApproveOverride: () -> Unit
)

data class FinanceUiState(
    val periodFilter: FinancialPeriodFilter = FinancialPeriodFilter(),
    val reportFilter: AdvancedReportFilter = AdvancedReportFilter(),
    val summary: DashboardSummary = DashboardSummary(),
    val advancedReport: AdvancedFinancialReport = AdvancedFinancialReport(),
    val healthAnalysis: FinancialHealthAnalysis = FinancialHealthAnalysis(),
    val accounts: List<AccountEntity> = emptyList(),
    val accountBalances: Map<String, Long> = emptyMap(),
    val categories: List<CategoryEntity> = emptyList(),
    val transactions: List<TransactionEntity> = emptyList(),
    val vehicles: List<VehicleEntity> = emptyList(),
    val vehicleEvents: List<VehicleEventEntity> = emptyList(),
    val reimbursements: List<ReimbursementEntity> = emptyList(),
    val periods: List<FinancialPeriodEntity> = emptyList(),
    val auditLogs: List<AuditLogEntity> = emptyList(),
    val adxImportLogs: List<AdxImportLogEntity> = emptyList(),
    val adxPackageHistory: List<AdxPackageHistoryEntity> = emptyList(),
    val adxConflicts: List<AdxConflictEntity> = emptyList(),
    val lastAdxDiagnosticReceipt: AdxReceipt? = null,
    val feedbackMessage: String? = null,
    val pendingConflict: PendingPeriodConflict? = null
)

class FinanceViewModel(application: Application) : AndroidViewModel(application) {
    private val database = VexFinDatabase.getInstance(application)
    private val trustStore = AndroidKeystoreAdxTrustStore(application)
    val repository = FinanceRepository(database, trustStore)

    private val _adxReceiverState = MutableStateFlow(
        AdxReceiverUiState(
            trustedAutovexFingerprint = repository.getTrustedAutovexKeyFingerprint(),
            vexFinKeyFingerprint = try { repository.getVexFinReceiverKeyFingerprint() } catch (_: Exception) { "KEYSTORE" },
            vexFinPublicKeyBase64 = try { repository.getVexFinReceiverPublicKeyBase64() } catch (_: Exception) { "" },
            vexFinFullFingerprintSha256 = try { repository.getVexFinReceiverFullFingerprintSha256() } catch (_: Exception) { "" },
            vexFinPublicKeyPem = try { repository.getVexFinReceiverPublicKeyPem() } catch (_: Exception) { "" },
            vexFinIdentityShareText = try { repository.getVexFinIdentityShareText() } catch (_: Exception) { "" }
        )
    )
    val adxReceiverState: StateFlow<AdxReceiverUiState> = _adxReceiverState.asStateFlow()

    private val _periodFilter = MutableStateFlow(FinancialPeriodFilter())
    private val _reportFilter = MutableStateFlow(AdvancedReportFilter())
    private val _feedback = MutableStateFlow<String?>(null)
    private val _pendingConflict = MutableStateFlow<PendingPeriodConflict?>(null)
    private val _lastAdxReceipt = MutableStateFlow<AdxReceipt?>(null)

    private val coreDataFlow = combine(
        repository.accounts,
        repository.categories,
        repository.transactions,
        repository.vehicleEvents,
        repository.reimbursements
    ) { accounts, categories, transactions, vehicleEvents, reimbursements ->
        CoreBundle(accounts, categories, transactions, vehicleEvents, reimbursements)
    }

    private val metaDataFlow = combine(
        repository.vehicles,
        repository.periods,
        repository.auditLogs,
        repository.adxImportLogs,
        repository.adxPackageHistory
    ) { vehicles, periods, auditLogs, adxLogs, pkgHistory ->
        MetaBundle(vehicles, periods, auditLogs, adxLogs, pkgHistory)
    }

    private val uiControlsFlow = combine(
        _periodFilter,
        _reportFilter,
        _feedback,
        _pendingConflict,
        _lastAdxReceipt
    ) { filter, reportFilter, feedback, conflict, receipt ->
        ControlBundle(filter, reportFilter.copy(period = filter), feedback, conflict, receipt)
    }

    val uiState: StateFlow<FinanceUiState> = combine(
        coreDataFlow,
        metaDataFlow,
        uiControlsFlow
    ) { core, meta, controls ->
        val summary = FinancialRulesEngine.computeDashboardSummary(
            accounts = core.accounts,
            categories = core.categories,
            transactions = core.transactions,
            vehicleEvents = core.vehicleEvents,
            reimbursements = core.reimbursements,
            filter = controls.filter
        )
        val advancedReport = AdvancedReportsCalculator.compute(
            accounts = core.accounts,
            categories = core.categories,
            transactions = core.transactions,
            filter = controls.reportFilter,
            vehicleEvents = core.vehicleEvents,
            reimbursements = core.reimbursements,
            weeklyReimbursementCycles = summary.weeklyReimbursementCycles
        )
        val analysis = FinancialRulesEngine.computeFinancialHealthAnalysis(
            summary = summary,
            accounts = core.accounts,
            transactions = core.transactions,
            reimbursements = core.reimbursements
        )
        val balances = core.accounts.associate { acc ->
            acc.id to FinancialRulesEngine.computeAccountBalanceCents(acc, core.transactions)
        }
        FinanceUiState(
            periodFilter = controls.filter,
            reportFilter = controls.reportFilter,
            summary = summary,
            advancedReport = advancedReport,
            healthAnalysis = analysis,
            accounts = core.accounts,
            accountBalances = balances,
            categories = core.categories,
            transactions = core.transactions,
            vehicles = meta.vehicles,
            vehicleEvents = core.vehicleEvents,
            reimbursements = core.reimbursements,
            periods = meta.periods,
            auditLogs = meta.auditLogs,
            adxImportLogs = meta.adxLogs,
            adxPackageHistory = meta.pkgHistory,
            lastAdxDiagnosticReceipt = controls.receipt,
            feedbackMessage = controls.feedback,
            pendingConflict = controls.conflict
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FinanceUiState()
    )

    init {
        viewModelScope.launch {
            repository.ensureStructuralDefaults()
        }
    }

    fun selectPeriodFilter(type: PeriodFilterType) {
        val updated = _periodFilter.value.copy(type = type)
        _periodFilter.value = updated
        _reportFilter.value = _reportFilter.value.copy(period = updated)
    }

    /**
     * Shifts the global reference month forward or backward, immediately recalculating
     * monthly spending summaries, category bars, reports, and health analysis across all screens.
     */
    fun shiftReferenceMonth(deltaMonths: Int) {
        val current = _periodFilter.value
        val cal = Calendar.getInstance().apply {
            timeInMillis = current.referenceMillis
            add(Calendar.MONTH, deltaMonths)
        }
        val updated = current.copy(
            type = PeriodFilterType.MONTHLY,
            referenceMillis = cal.timeInMillis
        )
        _periodFilter.value = updated
        _reportFilter.value = _reportFilter.value.copy(period = updated)
    }

    fun shiftReferencePeriod(delta: Int) {
        val current = _periodFilter.value
        val cal = Calendar.getInstance().apply { timeInMillis = current.referenceMillis }
        when (current.type) {
            PeriodFilterType.DAILY -> cal.add(Calendar.DAY_OF_MONTH, delta)
            PeriodFilterType.WEEKLY -> cal.add(Calendar.WEEK_OF_YEAR, delta)
            PeriodFilterType.MONTHLY -> cal.add(Calendar.MONTH, delta)
            PeriodFilterType.ANNUAL -> cal.add(Calendar.YEAR, delta)
            PeriodFilterType.CUSTOM -> {
                val (start, end) = current.resolveRange()
                val span = (end - start).coerceAtLeast(24L * 60L * 60L * 1000L)
                val shift = delta * (span + 1L)
                setCustomPeriodRange(start + shift, end + shift)
                return
            }
        }
        val updated = current.copy(referenceMillis = cal.timeInMillis)
        _periodFilter.value = updated
        _reportFilter.value = _reportFilter.value.copy(period = updated)
    }

    fun setCustomPeriodRange(startMillis: Long, endMillis: Long) {
        val normalizedStart = minOf(startMillis, endMillis)
        val normalizedEnd = maxOf(startMillis, endMillis)
        val updated = FinancialPeriodFilter(
            type = PeriodFilterType.CUSTOM,
            customStartMillis = normalizedStart,
            customEndMillis = normalizedEnd,
            referenceMillis = normalizedEnd
        )
        _periodFilter.value = updated
        _reportFilter.value = _reportFilter.value.copy(period = updated)
    }

    fun updateReportFilter(transform: (AdvancedReportFilter) -> AdvancedReportFilter) {
        val next = transform(_reportFilter.value.copy(period = _periodFilter.value))
        _reportFilter.value = next
        if (next.period != _periodFilter.value) {
            _periodFilter.value = next.period
        }
    }

    fun resetReportFilters() {
        val defaultPeriod = FinancialPeriodFilter()
        _periodFilter.value = defaultPeriod
        _reportFilter.value = AdvancedReportFilter(period = defaultPeriod)
    }

    fun clearFeedback() {
        _feedback.value = null
    }

    fun dismissConflict() {
        _pendingConflict.value = null
    }

    fun addAccount(
        name: String,
        institution: String,
        type: AccountType,
        initialBalanceCents: Long,
        creditLimitCents: Long,
        closingDay: Int?,
        dueDay: Int?,
        lastFourDigits: String
    ) {
        viewModelScope.launch {
            handleResult(
                repository.createAccount(
                    name = name,
                    institution = institution,
                    type = type,
                    initialBalanceCents = initialBalanceCents,
                    creditLimitCents = creditLimitCents,
                    closingDay = closingDay,
                    dueDay = dueDay,
                    lastFourDigits = lastFourDigits
                )
            )
        }
    }

    fun addTransaction(
        title: String,
        notes: String,
        type: TransactionType,
        status: TransactionStatus,
        plannedAmountCents: Long,
        effectiveAmountCents: Long,
        dateMillis: Long,
        categoryId: String,
        accountId: String,
        recurrence: RecurrenceFrequency,
        installments: Int,
        manualPeriodOverride: Boolean = false
    ) {
        viewModelScope.launch {
            val res = repository.createTransaction(
                title = title,
                notes = notes,
                type = type,
                status = status,
                plannedAmountCents = plannedAmountCents,
                effectiveAmountCents = effectiveAmountCents,
                dateMillis = dateMillis,
                categoryId = categoryId,
                accountId = accountId,
                recurrence = recurrence,
                installments = installments,
                manualPeriodOverride = manualPeriodOverride
            )
            if (res is OperationResult.PeriodConflict) {
                _pendingConflict.value = PendingPeriodConflict(
                    periodKey = res.periodKey,
                    periodStatus = res.periodStatus,
                    reason = res.reason,
                    onApproveOverride = {
                        _pendingConflict.value = null
                        addTransaction(
                            title, notes, type, status, plannedAmountCents, effectiveAmountCents,
                            dateMillis, categoryId, accountId, recurrence, installments,
                            manualPeriodOverride = true
                        )
                    }
                )
            } else {
                handleResult(res)
            }
        }
    }

    fun settleTransaction(transactionId: String, amountCents: Long, manualPeriodOverride: Boolean = false) {
        viewModelScope.launch {
            val res = repository.settleTransaction(transactionId, amountCents, manualPeriodOverride)
            if (res is OperationResult.PeriodConflict) {
                _pendingConflict.value = PendingPeriodConflict(
                    periodKey = res.periodKey,
                    periodStatus = res.periodStatus,
                    reason = res.reason,
                    onApproveOverride = {
                        _pendingConflict.value = null
                        settleTransaction(transactionId, amountCents, manualPeriodOverride = true)
                    }
                )
            } else {
                handleResult(res)
            }
        }
    }

    fun transferBetweenAccounts(fromId: String, toId: String, amountCents: Long, description: String) {
        viewModelScope.launch {
            handleResult(repository.createTransfer(fromId, toId, amountCents, description))
        }
    }

    fun addVehicle(name: String, plate: String, odometerKm: Double, ratePerKmCents: Long) {
        viewModelScope.launch {
            handleResult(repository.createVehicle(name, plate, odometerKm, ratePerKmCents))
        }
    }

    fun addVehicleEvent(
        vehicleId: String,
        costType: VehicleCostType,
        tripMode: TripMode,
        description: String,
        amountCents: Long,
        distanceKm: Double,
        liters: Double,
        tollSource: String?,
        accountId: String?
    ) {
        viewModelScope.launch {
            handleResult(
                repository.registerVehicleEvent(
                    vehicleId = vehicleId,
                    costType = costType,
                    tripMode = tripMode,
                    description = description,
                    amountCents = amountCents,
                    distanceKm = distanceKm,
                    liters = liters,
                    tollSource = tollSource,
                    accountId = accountId
                )
            )
        }
    }

    fun requestReimbursement(id: String) {
        viewModelScope.launch {
            handleResult(repository.requestReimbursement(id))
        }
    }

    fun receiveReimbursement(id: String, amountCents: Long, targetAccountId: String) {
        viewModelScope.launch {
            handleResult(repository.receiveReimbursement(id, amountCents, targetAccountId))
        }
    }

    fun updatePeriodStatus(periodKey: String, status: PeriodStatus) {
        viewModelScope.launch {
            handleResult(repository.updatePeriodStatus(periodKey, status))
        }
    }

    fun runAdxDiagnostic() {
        viewModelScope.launch {
            val receipt = repository.runAdxContractDiagnostic()
            _lastAdxReceipt.value = receipt
            _feedback.value = "ADX Receipt ${receipt.receiptId}: ${receipt.status.name} (simulação de contrato)."
        }
    }

    fun inspectAdxPackageFile(fileName: String, packageBytes: ByteArray) {
        if (_adxReceiverState.value.isBusy) return
        _adxReceiverState.value = _adxReceiverState.value.copy(
            isBusy = true,
            showImportDialog = true,
            preview = null,
            committedReceipt = null,
            statusMessage = null,
            isError = false
        )
        viewModelScope.launch {
            try {
                val preview = withContext(Dispatchers.IO) {
                    repository.inspectAdxPackage(fileName, packageBytes)
                }
                _adxReceiverState.value = _adxReceiverState.value.copy(
                    isBusy = false,
                    preview = preview,
                    statusMessage = if (preview.canConfirmImport) {
                        "Dry-Run validado. Revise o resumo e confirme para importar."
                    } else null,
                    isError = !preview.canConfirmImport
                )
            } catch (e: Exception) {
                _adxReceiverState.value = _adxReceiverState.value.copy(
                    isBusy = false,
                    statusMessage = "Falha ao ler pacote ADX: ${e.message ?: "arquivo inválido"}.",
                    isError = true
                )
            }
        }
    }

    fun confirmAndCommitAdxImport() {
        val current = _adxReceiverState.value
        val parsed = current.preview?.parsedPackage ?: return
        if (current.isBusy || !current.preview.canConfirmImport) return
        _adxReceiverState.value = current.copy(isBusy = true, statusMessage = null, isError = false)
        viewModelScope.launch {
            try {
                val attachmentsDir = File(getApplication<Application>().filesDir, "adx_attachments")
                val receipt = withContext(Dispatchers.IO) {
                    repository.commitAdxPackage(parsed, attachmentsDir)
                }
                _adxReceiverState.value = _adxReceiverState.value.copy(
                    isBusy = false,
                    committedReceipt = receipt,
                    statusMessage = "Pacote processado (${receipt.overallStatus.name}). Recibo assinado pronto para envio ao AUTOVEX.",
                    isError = false
                )
                _feedback.value = "ADX ${receipt.packageId}: ${receipt.overallStatus.name} (${receipt.importedCount} novos, ${receipt.updatedCount} atualizados)."
            } catch (e: Exception) {
                _adxReceiverState.value = _adxReceiverState.value.copy(
                    isBusy = false,
                    statusMessage = "Erro durante a importação ADX: ${e.message ?: "falha inesperada"}.",
                    isError = true
                )
            }
        }
    }

    fun dismissAdxImportDialog() {
        if (_adxReceiverState.value.isBusy) return
        _adxReceiverState.value = _adxReceiverState.value.copy(
            showImportDialog = false,
            statusMessage = null,
            isError = false
        )
    }

    fun registerTrustedAutovexPublicKey(publicKeyBase64OrPem: String) {
        val result = repository.registerTrustedAutovexPublicKey(publicKeyBase64OrPem)
        when (result) {
            is OperationResult.Success -> {
                _adxReceiverState.value = _adxReceiverState.value.copy(
                    trustedAutovexFingerprint = result.data
                )
                _feedback.value = result.message
            }
            is OperationResult.Error -> _feedback.value = result.message
            is OperationResult.PeriodConflict -> _feedback.value = result.reason
        }
    }

    fun loadDemoData() {
        viewModelScope.launch {
            repository.loadExplicitDemoDataset()
            _feedback.value = "Dados demonstrativos carregados (identificados como DEMO)."
        }
    }

    fun clearDemoData() {
        viewModelScope.launch {
            repository.clearDemoDataset()
            _feedback.value = "Dados demonstrativos removidos."
        }
    }

    private fun <T> handleResult(result: OperationResult<T>) {
        when (result) {
            is OperationResult.Success -> if (result.message.isNotBlank()) _feedback.value = result.message
            is OperationResult.Error -> _feedback.value = result.message
            is OperationResult.PeriodConflict -> _feedback.value = result.reason
        }
    }

    private data class CoreBundle(
        val accounts: List<AccountEntity>,
        val categories: List<CategoryEntity>,
        val transactions: List<TransactionEntity>,
        val vehicleEvents: List<VehicleEventEntity>,
        val reimbursements: List<ReimbursementEntity>
    )

    private data class MetaBundle(
        val vehicles: List<VehicleEntity>,
        val periods: List<FinancialPeriodEntity>,
        val auditLogs: List<AuditLogEntity>,
        val adxLogs: List<AdxImportLogEntity>,
        val pkgHistory: List<AdxPackageHistoryEntity>
    )

    private data class ControlBundle(
        val filter: FinancialPeriodFilter,
        val reportFilter: AdvancedReportFilter,
        val feedback: String?,
        val conflict: PendingPeriodConflict?,
        val receipt: AdxReceipt?
    )
}
