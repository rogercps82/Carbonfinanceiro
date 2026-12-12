package com.example.ui.viewmodel

import android.app.Application
import android.util.Log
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
import androidx.room.InvalidationTracker
import com.example.data.backup.VexFinAutoBackupJobService
import com.example.data.backup.VexFinBackupCoordinator
import com.example.data.backup.VexFinBackupManager
import com.example.data.local.RoomSqliteRevisionSource
import com.example.data.local.VexFinDatabase
import com.example.data.local.VexFinRevisionSqliteBridge
import com.example.data.repository.FinanceRepository
import com.example.data.repository.OperationResult
import com.example.domain.backup.AutoBackupCopyMetadata
import com.example.domain.backup.VexFinBackupControlState
import com.example.ui.backup.VexFinBackupUiController
import com.example.ui.backup.VexFinBackupUiState
import com.example.ui.backup.VexFinSafReadSource
import com.example.ui.backup.VexFinSafWriteTarget
import com.example.domain.model.AccountType
import com.example.domain.model.AdvancedFinancialReport
import com.example.domain.model.AdvancedReportFilter
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.DashboardSummary
import com.example.domain.model.FinancialHealthAnalysis
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.GeneralAccumulatedSummary
import com.example.domain.model.MonthOverMonthComparison
import com.example.domain.model.MonthlyControlSnapshot
import com.example.domain.model.PeriodClosingSnapshot
import com.example.domain.model.PeriodDivergenceReport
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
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
    val pendingConflict: PendingPeriodConflict? = null,
    val monthlySnapshot: MonthlyControlSnapshot = MonthlyControlSnapshot(),
    val generalAccumulated: GeneralAccumulatedSummary = GeneralAccumulatedSummary(),
    val momComparison: MonthOverMonthComparison = MonthOverMonthComparison(),
    val selectedPeriodClosingSnapshot: PeriodClosingSnapshot? = null,
    val selectedPeriodDivergence: PeriodDivergenceReport? = null,
    val selectedPeriodAuditLogs: List<AuditLogEntity> = emptyList()
)

class FinanceViewModel(application: Application) : AndroidViewModel(application) {
    private val database = VexFinDatabase.getInstance(application)
    private val trustStore = AndroidKeystoreAdxTrustStore(application)
    private val revisionSource = RoomSqliteRevisionSource(database)

    private val backupManager: VexFinBackupManager = VexFinBackupManager.create(
        context = application,
        database = database,
        adxTrustStore = trustStore
    )

    val backupCoordinator: VexFinBackupCoordinator = VexFinBackupCoordinator(
        filesDir = application.filesDir,
        backupManager = backupManager,
        revisionSource = revisionSource,
        scope = guardedViewModelScope,
        systemJobSchedulerHook = { delayMs ->
            VexFinAutoBackupJobService.schedule(application, minimumLatencyMs = delayMs)
        }
    )

    val backupControlState: StateFlow<VexFinBackupControlState> = backupCoordinator.state

    val repository = FinanceRepository(
        db = database,
        adxTrustStore = trustStore,
        onDataCommitted = { reason ->
            syncBackupAfterDatabaseCommit(reason)
        }
    )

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

    private val backupController = VexFinBackupUiController(
        backupManager = backupManager,
        backupCoordinator = backupCoordinator,
        onRestoreSucceeded = {
            // Room Flows automatically refresh all financial screens without recreating the DB.
            // Refresh only non-Room public ADX pairing fingerprint cached in memory.
            _adxReceiverState.value = _adxReceiverState.value.copy(
                trustedAutovexFingerprint = repository.getTrustedAutovexKeyFingerprint()
            )
            _feedback.value = "Backup restaurado com sucesso. Interface atualizada automaticamente."
        }
    )
    val backupUiState: StateFlow<VexFinBackupUiState> = backupController.uiState

    private val _periodFilter = MutableStateFlow(FinancialPeriodFilter())
    private val _reportFilter = MutableStateFlow(AdvancedReportFilter())
    private val _feedback = MutableStateFlow<String?>(null)

    // A failed screen operation must be reported instead of escaping as an uncaught
    // exception and terminating the process. Cancellation is not reported as an error.
    private val operationExceptionHandler = CoroutineExceptionHandler { _, error ->
        if (error !is CancellationException) {
            Log.e("VexFinOperation", "Falha inesperada em uma operação do VexFin.", error)
            _feedback.value =
                "Ocorreu uma falha inesperada. Confira se a operação foi salva antes de tentar novamente."
        }
    }
    private val guardedViewModelScope = viewModelScope + operationExceptionHandler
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

    @OptIn(ExperimentalCoroutinesApi::class)
    private val selectedPeriodLogsFlow = _periodFilter
        .map { CurrencyFormatter.formatMonthKey(it.referenceMillis) }
        .distinctUntilChanged()
        .flatMapLatest { periodKey ->
            repository.observePeriodAuditLogs(periodKey)
        }

    private val uiControlsFlow = combine(
        _periodFilter,
        _reportFilter,
        _feedback,
        _pendingConflict,
        _lastAdxReceipt,
        selectedPeriodLogsFlow
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val filter = values[0] as FinancialPeriodFilter
        val reportFilter = values[1] as AdvancedReportFilter
        val feedback = values[2] as String?
        val conflict = values[3] as PendingPeriodConflict?
        val receipt = values[4] as AdxReceipt?
        val periodLogs = values[5] as List<AuditLogEntity>
        ControlBundle(filter, reportFilter.copy(period = filter), feedback, conflict, receipt, periodLogs)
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
            periods = meta.periods,
            vehicles = meta.vehicles,
            auditLogs = meta.auditLogs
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
        val refCal = Calendar.getInstance().apply { timeInMillis = controls.filter.referenceMillis }
        val selYear = refCal.get(Calendar.YEAR)
        val selMonth = refCal.get(Calendar.MONTH) + 1
        val monthlySnapshot = FinancialRulesEngine.computeMonthlyControlSnapshot(
            transactions = core.transactions,
            vehicleEvents = core.vehicleEvents,
            reimbursements = core.reimbursements,
            periods = meta.periods,
            year = selYear,
            monthOneBased = selMonth
        )
        val generalAccumulated = FinancialRulesEngine.computeGeneralAccumulatedSummary(
            accounts = core.accounts,
            transactions = core.transactions,
            reimbursements = core.reimbursements
        )
        val momComparison = FinancialRulesEngine.computeMonthOverMonthComparison(
            transactions = core.transactions,
            vehicleEvents = core.vehicleEvents,
            reimbursements = core.reimbursements,
            periods = meta.periods,
            year = selYear,
            monthOneBased = selMonth
        )
        val latestClosingSnapshot = FinancialRulesEngine.extractLatestClosingSnapshot(
            periodKey = monthlySnapshot.periodKey,
            periodAuditLogs = controls.periodLogs
        )
        val periodDivergence = FinancialRulesEngine.computePeriodDivergence(
            currentSnapshot = monthlySnapshot,
            latestSnapshot = latestClosingSnapshot
        )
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
            pendingConflict = controls.conflict,
            monthlySnapshot = monthlySnapshot,
            generalAccumulated = generalAccumulated,
            momComparison = momComparison,
            selectedPeriodClosingSnapshot = latestClosingSnapshot,
            selectedPeriodDivergence = periodDivergence,
            selectedPeriodAuditLogs = controls.periodLogs
        )
    }.stateIn(
        scope = guardedViewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FinanceUiState()
    )

    private val roomTableRevisionObserver = object : InvalidationTracker.Observer(
        VexFinRevisionSqliteBridge.TRACKED_TABLES.toTypedArray()
    ) {
        override fun onInvalidated(tables: Set<String>) {
            syncBackupAfterDatabaseCommit(
                tables.firstOrNull()?.let { "ROOM_${it.uppercase()}" }
            )
        }
    }

    init {
        database.invalidationTracker.addObserver(roomTableRevisionObserver)
        guardedViewModelScope.launch {
            backupCoordinator.state
                .map { it.manualBackupPending to it.currentRevision }
                .distinctUntilChanged()
                .collect { (pending, _) ->
                    if (pending) {
                        backupController.clearStaleExportSuccessIfPending()
                    }
                }
        }
        guardedViewModelScope.launch {
            repository.ensureStructuralDefaults()
            backupManager.recoverPendingAttachmentPromotionIfNeeded()
            backupCoordinator.initializeAndSyncWithDatabase()
        }
    }

    /**
     * Backup bookkeeping is secondary to a committed financial operation. A failure while
     * synchronizing revision/pending metadata must never escape a ViewModel coroutine and crash
     * the whole application after the user's financial write has already committed.
     */
    private fun syncBackupAfterDatabaseCommit(reason: String?) {
        guardedViewModelScope.launch {
            try {
                backupCoordinator.onDatabaseCommitted(reasonOverride = reason)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e("VexFinBackup", "Falha ao sincronizar estado do backup após gravação financeira.", error)
                _feedback.value = "Dados salvos. Não foi possível atualizar o estado do backup; seus lançamentos foram preservados."
            }
        }
    }

    override fun onCleared() {
        runCatching { database.invalidationTracker.removeObserver(roomTableRevisionObserver) }
        super.onCleared()
    }

    fun selectPeriodFilter(type: PeriodFilterType) {
        val updated = _periodFilter.value.copy(type = type)
        _periodFilter.value = updated
        _reportFilter.value = _reportFilter.value.copy(period = updated)
    }

    /**
     * Direct month & year competence selector synchronized across Dashboard, Transactions, Reports, and Closing.
     */
    fun selectMonthYear(year: Int, monthOneBased: Int) {
        val targetMillis = FinancialRulesEngine.referenceMillisForMonth(year, monthOneBased)
        val updated = _periodFilter.value.copy(
            type = PeriodFilterType.MONTHLY,
            referenceMillis = targetMillis
        )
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
        guardedViewModelScope.launch {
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
        guardedViewModelScope.launch {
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

    fun updateTransaction(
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
        recurrence: RecurrenceFrequency,
        manualPeriodOverride: Boolean = false,
        onSuccess: () -> Unit = {}
    ) {
        guardedViewModelScope.launch {
            val res = repository.updateTransaction(
                transactionId = transactionId,
                title = title,
                notes = notes,
                type = type,
                status = status,
                plannedAmountCents = plannedAmountCents,
                effectiveAmountCents = effectiveAmountCents,
                competencyDateMillis = competencyDateMillis,
                settlementDateMillis = settlementDateMillis,
                categoryId = categoryId,
                accountId = accountId,
                recurrence = recurrence,
                manualPeriodOverride = manualPeriodOverride
            )
            when (res) {
                is OperationResult.PeriodConflict -> {
                    _pendingConflict.value = PendingPeriodConflict(
                        periodKey = res.periodKey,
                        periodStatus = res.periodStatus,
                        reason = res.reason,
                        onApproveOverride = {
                            _pendingConflict.value = null
                            updateTransaction(
                                transactionId = transactionId,
                                title = title,
                                notes = notes,
                                type = type,
                                status = status,
                                plannedAmountCents = plannedAmountCents,
                                effectiveAmountCents = effectiveAmountCents,
                                competencyDateMillis = competencyDateMillis,
                                settlementDateMillis = settlementDateMillis,
                                categoryId = categoryId,
                                accountId = accountId,
                                recurrence = recurrence,
                                manualPeriodOverride = true,
                                onSuccess = onSuccess
                            )
                        }
                    )
                }
                is OperationResult.Success -> {
                    handleResult(res)
                    onSuccess()
                }
                is OperationResult.Error -> handleResult(res)
            }
        }
    }

    fun cancelTransaction(
        transactionId: String,
        reason: String = "",
        manualPeriodOverride: Boolean = false,
        onSuccess: () -> Unit = {}
    ) {
        guardedViewModelScope.launch {
            val res = repository.cancelTransaction(
                transactionId = transactionId,
                reason = reason,
                manualPeriodOverride = manualPeriodOverride
            )
            when (res) {
                is OperationResult.PeriodConflict -> {
                    _pendingConflict.value = PendingPeriodConflict(
                        periodKey = res.periodKey,
                        periodStatus = res.periodStatus,
                        reason = res.reason,
                        onApproveOverride = {
                            _pendingConflict.value = null
                            cancelTransaction(
                                transactionId = transactionId,
                                reason = reason,
                                manualPeriodOverride = true,
                                onSuccess = onSuccess
                            )
                        }
                    )
                }
                is OperationResult.Success -> {
                    handleResult(res)
                    onSuccess()
                }
                is OperationResult.Error -> handleResult(res)
            }
        }
    }

    fun observeTransactionHistory(transactionId: String): Flow<List<AuditLogEntity>> =
        repository.observeTransactionAuditLogs(transactionId)

    fun createCategory(
        name: String,
        type: TransactionType,
        iconKey: String,
        colorHex: Long,
        onResult: (OperationResult<CategoryEntity>) -> Unit = {}
    ) {
        guardedViewModelScope.launch {
            val res = repository.createCategory(name, type, iconKey, colorHex)
            handleResult(res)
            onResult(res)
        }
    }

    fun renameCategory(
        categoryId: String,
        newName: String,
        iconKey: String? = null,
        colorHex: Long? = null,
        onResult: (OperationResult<CategoryEntity>) -> Unit = {}
    ) {
        guardedViewModelScope.launch {
            val res = repository.renameCategory(categoryId, newName, iconKey, colorHex)
            handleResult(res)
            onResult(res)
        }
    }

    fun setCategoryArchived(categoryId: String, archived: Boolean) {
        guardedViewModelScope.launch {
            handleResult(repository.setCategoryArchived(categoryId, archived))
        }
    }

    fun deleteCustomCategoryIfUnused(categoryId: String) {
        guardedViewModelScope.launch {
            handleResult(repository.deleteCustomCategoryIfUnused(categoryId))
        }
    }

    fun settleTransaction(transactionId: String, amountCents: Long, manualPeriodOverride: Boolean = false) {
        guardedViewModelScope.launch {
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

    fun transferBetweenAccounts(
        fromId: String,
        toId: String,
        amountCents: Long,
        description: String,
        manualPeriodOverride: Boolean = false
    ) {
        guardedViewModelScope.launch {
            val res = repository.createTransfer(
                fromAccountId = fromId,
                toAccountId = toId,
                amountCents = amountCents,
                description = description,
                manualPeriodOverride = manualPeriodOverride
            )
            if (res is OperationResult.PeriodConflict) {
                _pendingConflict.value = PendingPeriodConflict(
                    periodKey = res.periodKey,
                    periodStatus = res.periodStatus,
                    reason = res.reason,
                    onApproveOverride = {
                        _pendingConflict.value = null
                        transferBetweenAccounts(fromId, toId, amountCents, description, manualPeriodOverride = true)
                    }
                )
            } else {
                handleResult(res)
            }
        }
    }

    fun addVehicle(name: String, plate: String, odometerKm: Double, ratePerKmCents: Long) {
        guardedViewModelScope.launch {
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
        accountId: String?,
        manualPeriodOverride: Boolean = false
    ) {
        guardedViewModelScope.launch {
            val res = repository.registerVehicleEvent(
                vehicleId = vehicleId,
                costType = costType,
                tripMode = tripMode,
                description = description,
                amountCents = amountCents,
                distanceKm = distanceKm,
                liters = liters,
                tollSource = tollSource,
                accountId = accountId,
                manualPeriodOverride = manualPeriodOverride
            )
            if (res is OperationResult.PeriodConflict) {
                _pendingConflict.value = PendingPeriodConflict(
                    periodKey = res.periodKey,
                    periodStatus = res.periodStatus,
                    reason = res.reason,
                    onApproveOverride = {
                        _pendingConflict.value = null
                        addVehicleEvent(
                            vehicleId = vehicleId,
                            costType = costType,
                            tripMode = tripMode,
                            description = description,
                            amountCents = amountCents,
                            distanceKm = distanceKm,
                            liters = liters,
                            tollSource = tollSource,
                            accountId = accountId,
                            manualPeriodOverride = true
                        )
                    }
                )
            } else {
                handleResult(res)
            }
        }
    }

    fun requestReimbursement(id: String, manualPeriodOverride: Boolean = false) {
        guardedViewModelScope.launch {
            val res = repository.requestReimbursement(id, manualPeriodOverride = manualPeriodOverride)
            if (res is OperationResult.PeriodConflict) {
                _pendingConflict.value = PendingPeriodConflict(
                    periodKey = res.periodKey,
                    periodStatus = res.periodStatus,
                    reason = res.reason,
                    onApproveOverride = {
                        _pendingConflict.value = null
                        requestReimbursement(id, manualPeriodOverride = true)
                    }
                )
            } else {
                handleResult(res)
            }
        }
    }

    fun receiveReimbursement(
        id: String,
        amountCents: Long,
        targetAccountId: String,
        manualPeriodOverride: Boolean = false
    ) {
        guardedViewModelScope.launch {
            val res = repository.receiveReimbursement(
                reimbursementId = id,
                receivedAmountCents = amountCents,
                targetAccountId = targetAccountId,
                manualPeriodOverride = manualPeriodOverride
            )
            if (res is OperationResult.PeriodConflict) {
                _pendingConflict.value = PendingPeriodConflict(
                    periodKey = res.periodKey,
                    periodStatus = res.periodStatus,
                    reason = res.reason,
                    onApproveOverride = {
                        _pendingConflict.value = null
                        receiveReimbursement(id, amountCents, targetAccountId, manualPeriodOverride = true)
                    }
                )
            } else {
                handleResult(res)
            }
        }
    }

    fun observePeriodAuditLogs(periodKey: String): Flow<List<AuditLogEntity>> =
        repository.observePeriodAuditLogs(periodKey)

    fun updatePeriodStatus(periodKey: String, status: PeriodStatus) {
        guardedViewModelScope.launch {
            handleResult(repository.updatePeriodStatus(periodKey, status))
        }
    }

    fun closeOrReconcilePeriod(periodKey: String, targetStatus: PeriodStatus, note: String = "") {
        guardedViewModelScope.launch {
            handleResult(repository.closeOrReconcilePeriod(periodKey, targetStatus, note))
        }
    }

    fun reopenPeriod(periodKey: String, reason: String) {
        guardedViewModelScope.launch {
            handleResult(repository.reopenPeriod(periodKey, reason))
        }
    }

    fun updateYearComparison(
        yearA: Int? = _reportFilter.value.compareYearA,
        yearB: Int? = _reportFilter.value.compareYearB,
        sameMonthNumber: Int? = _reportFilter.value.compareMonthNumber,
        useYtdComparison: Boolean = _reportFilter.value.useYtdComparison
    ) {
        val currentState = uiState.value.advancedReport.yearComparison
        val resolvedA = yearA ?: currentState.yearA
        val resolvedB = yearB ?: currentState.yearB
        if (resolvedA == resolvedB) {
            _feedback.value = "Selecione dois anos distintos para comparar (Ano A e Ano B não podem ser iguais: $resolvedA)."
            return
        }
        updateReportFilter { current ->
            current.copy(
                compareYearA = yearA,
                compareYearB = yearB,
                compareMonthNumber = sameMonthNumber,
                useYtdComparison = useYtdComparison
            )
        }
    }

    fun runAdxDiagnostic() {
        guardedViewModelScope.launch {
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
        guardedViewModelScope.launch {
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
        guardedViewModelScope.launch {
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
        guardedViewModelScope.launch {
            repository.loadExplicitDemoDataset()
            _feedback.value = "Dados demonstrativos carregados (identificados como DEMO)."
        }
    }

    fun clearDemoData() {
        guardedViewModelScope.launch {
            repository.clearDemoDataset()
            _feedback.value = "Dados demonstrativos removidos."
        }
    }

    // -------------------------------------------------------------------------
    // Stage 3: Full Backup & Restore (.vexfin) SAF UI Actions
    // -------------------------------------------------------------------------

    fun startVexFinBackupExport() {
        guardedViewModelScope.launch {
            backupController.startExportPreparation()
        }
    }

    fun completeVexFinBackupExport(target: VexFinSafWriteTarget) {
        guardedViewModelScope.launch {
            backupController.completeExportToSafTarget(target)
        }
    }

    fun onVexFinBackupExportCancelled() {
        guardedViewModelScope.launch {
            backupController.onExportCancelledAndSync()
        }
    }

    fun triggerAutoBackupNow() {
        guardedViewModelScope.launch {
            backupCoordinator.runAutoBackupNow(triggerSource = "USER_REQUEST")
        }
    }

    fun restoreFromInternalAutoBackupCopy(copy: AutoBackupCopyMetadata) {
        val file = backupCoordinator.resolveAutoBackupFileForCopy(copy)
        if (file == null) {
            _feedback.value = "Cópia automática selecionada não está mais disponível no armazenamento interno."
            return
        }
        guardedViewModelScope.launch {
            backupController.inspectInternalAutoBackupFile(file)
        }
    }

    fun startVexFinBackupRestoreSelection() {
        backupController.beginRestoreFileSelection()
    }

    fun inspectVexFinBackupSource(source: VexFinSafReadSource) {
        guardedViewModelScope.launch {
            backupController.inspectSelectedRestoreSource(source)
        }
    }

    fun onVexFinBackupRestoreSelectionCancelled() {
        backupController.onRestoreSelectionCancelled()
    }

    fun confirmVexFinBackupRestore(explicitOverwriteConfirmation: Boolean) {
        guardedViewModelScope.launch {
            backupController.executePendingRestore(explicitOverwriteConfirmation)
        }
    }

    fun cancelVexFinBackupRestorePreview() {
        backupController.cancelPendingRestore()
    }

    fun dismissVexFinBackupStatus() {
        backupController.dismissTerminalState()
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
        val receipt: AdxReceipt?,
        val periodLogs: List<AuditLogEntity>
    )
}
