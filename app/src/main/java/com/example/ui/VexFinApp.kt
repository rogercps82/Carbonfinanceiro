package com.example.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.local.TransactionEntity
import com.example.data.repository.OperationResult
import com.example.domain.model.AccountType
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.SyncState
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.ui.components.CarbonFiberBackground
import com.example.ui.components.CustomPeriodDialog
import com.example.ui.components.DeleteTransactionConfirmDialog
import com.example.ui.components.EngravedLabel
import com.example.ui.components.ManageCategoriesDialog
import com.example.ui.components.NewAccountDialog
import com.example.ui.components.NewTransactionDialog
import com.example.ui.components.NewVehicleDialog
import com.example.ui.components.NewVehicleEventDialog
import com.example.ui.components.PeriodConflictResolutionDialog
import com.example.ui.components.ProtectedTransactionDialog
import com.example.ui.components.TransactionHistoryDialog
import com.example.ui.components.TransferDialog
import com.example.ui.screens.AccountsScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.FinancialHealthHomeScreen
import com.example.ui.screens.ReportsAdxScreen
import com.example.ui.screens.TransactionsScreen
import com.example.ui.screens.VehiclesScreen
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.viewmodel.FinanceViewModel

object VexFinRoutes {
    const val HEALTH_HOME = "health_home"
    const val DASHBOARD = "dashboard"
    const val TRANSACTIONS = "transactions"
    const val ACCOUNTS = "accounts"
    const val VEHICLES = "vehicles"
    const val REPORTS = "reports"
}

private data class NavItem(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val mainNavItems = listOf(
    NavItem(VexFinRoutes.DASHBOARD, "Painel", Icons.Filled.Dashboard, Icons.Outlined.Dashboard),
    NavItem(VexFinRoutes.TRANSACTIONS, "Fluxo", Icons.AutoMirrored.Filled.ReceiptLong, Icons.AutoMirrored.Outlined.ReceiptLong),
    NavItem(VexFinRoutes.ACCOUNTS, "Contas", Icons.Filled.AccountBalance, Icons.Outlined.AccountBalance),
    NavItem(VexFinRoutes.VEHICLES, "Veículos", Icons.Filled.DirectionsCar, Icons.Outlined.DirectionsCar),
    NavItem(VexFinRoutes.REPORTS, "ADX", Icons.Filled.Analytics, Icons.Outlined.Analytics)
)

private fun navRouteOrder(route: String?): Int = when (route) {
    VexFinRoutes.HEALTH_HOME -> -1
    VexFinRoutes.DASHBOARD -> 0
    VexFinRoutes.TRANSACTIONS -> 1
    VexFinRoutes.ACCOUNTS -> 2
    VexFinRoutes.VEHICLES -> 3
    VexFinRoutes.REPORTS -> 4
    else -> 0
}

@Composable
fun VexFinApp(
    viewModel: FinanceViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val adxReceiverState by viewModel.adxReceiverState.collectAsStateWithLifecycle()
    val backupUiState by viewModel.backupUiState.collectAsStateWithLifecycle()
    val colors = LocalVexFinColors.current
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: VexFinRoutes.HEALTH_HOME
    val isHealthHome = currentRoute == VexFinRoutes.HEALTH_HOME
    val snackbarHostState = remember { SnackbarHostState() }

    // Modal visibility states
    var newTxType by remember { mutableStateOf<TransactionType?>(null) }
    var editingTransaction by remember { mutableStateOf<TransactionEntity?>(null) }
    var deletingTransaction by remember { mutableStateOf<TransactionEntity?>(null) }
    var historyTransaction by remember { mutableStateOf<TransactionEntity?>(null) }
    var protectedTxInfo by remember { mutableStateOf<Pair<TransactionEntity, String>?>(null) }
    var manageCategoriesInitialType by remember { mutableStateOf<TransactionType?>(null) }
    var showNewAccount by remember { mutableStateOf(false) }
    var showTransfer by remember { mutableStateOf(false) }
    var showNewVehicle by remember { mutableStateOf(false) }
    var showNewVehicleEvent by remember { mutableStateOf(false) }
    var showCustomPeriod by remember { mutableStateOf(false) }

    fun resolveProtectionReason(tx: TransactionEntity, allowTransfer: Boolean): String? {
        if (tx.status == TransactionStatus.CANCELLED) {
            return "Este lançamento já está cancelado e permanece apenas na trilha de auditoria."
        }
        if (tx.externalSource == ExternalSourceSystem.AUTOVEX_ADX ||
            tx.externalSource == ExternalSourceSystem.FUTURE_SYNC ||
            tx.syncState != SyncState.LOCAL_ONLY
        ) {
            return "Lançamento sincronizado via integração (${tx.externalSource.name}). Para preservar a integridade e idempotência da conciliação ADX, alterações devem ser feitas no AUTOVEX ou consultadas em Veículos / Reembolsos."
        }
        if (tx.reimbursementId != null || state.reimbursements.any { it.linkedCashFlowTransactionId == tx.id }) {
            return "Lançamento vinculado a um reembolso. Utilize a aba Veículos / Reembolsos para manter a conciliação financeira íntegra."
        }
        if (tx.vehicleId != null || state.vehicleEvents.any { it.linkedTransactionId == tx.id }) {
            return "Lançamento vinculado a evento veicular. Gerencie pela aba Veículos para preservar histórico e quilometragem."
        }
        if (!allowTransfer && tx.type == TransactionType.TRANSFER) {
            return "Transferências entre contas não são editáveis pelo formulário de receitas e despesas."
        }
        return null
    }

    fun requestEditTransaction(tx: TransactionEntity) {
        val reason = resolveProtectionReason(tx, allowTransfer = false)
        if (reason != null) {
            protectedTxInfo = tx to reason
        } else {
            editingTransaction = tx
        }
    }

    fun requestDeleteTransaction(tx: TransactionEntity) {
        val reason = resolveProtectionReason(tx, allowTransfer = true)
        if (reason != null) {
            protectedTxInfo = tx to reason
        } else {
            deletingTransaction = tx
        }
    }

    LaunchedEffect(state.feedbackMessage) {
        val msg = state.feedbackMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearFeedback()
        }
    }

    fun navigateToModule(route: String) {
        navController.navigate(route) {
            popUpTo(VexFinRoutes.HEALTH_HOME) {
                inclusive = false
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun returnToHealthHome() {
        navController.navigate(VexFinRoutes.HEALTH_HOME) {
            popUpTo(navController.graph.findStartDestination().id) {
                inclusive = true
            }
            launchSingleTop = true
        }
    }

    CarbonFiberBackground {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useNavigationRail = maxWidth >= 680.dp

            Scaffold(
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = {
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.padding(bottom = if (useNavigationRail || isHealthHome) 16.dp else 8.dp)
                    ) { data ->
                        Snackbar(
                            snackbarData = data,
                            containerColor = colors.steelMid,
                            contentColor = colors.textPrimary,
                            shape = RoundedCornerShape(14.dp)
                        )
                    }
                },
                bottomBar = {
                    AnimatedVisibility(
                        visible = !isHealthHome && !useNavigationRail,
                        enter = fadeIn(tween(260)) + slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it },
                        exit = fadeOut(tween(180)) + slideOutVertically(tween(200)) { it }
                    ) {
                        MetallicBottomBar(
                            currentRoute = currentRoute,
                            onSelect = ::navigateToModule
                        )
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    AnimatedVisibility(
                        visible = !isHealthHome && useNavigationRail,
                        enter = fadeIn(tween(260)) + slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { -it },
                        exit = fadeOut(tween(180)) + slideOutHorizontally(tween(200)) { -it }
                    ) {
                        MetallicSideRail(
                            currentRoute = currentRoute,
                            onSelect = ::navigateToModule
                        )
                    }

                    NavHost(
                        navController = navController,
                        startDestination = VexFinRoutes.HEALTH_HOME,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        enterTransition = {
                            val fromIdx = navRouteOrder(initialState.destination.route)
                            val toIdx = navRouteOrder(targetState.destination.route)
                            when {
                                fromIdx == -1 && toIdx >= 0 -> {
                                    fadeIn(tween(300, easing = FastOutSlowInEasing)) +
                                        slideIntoContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Up,
                                            tween(300, easing = FastOutSlowInEasing)
                                        ) { it / 14 } +
                                        scaleIn(tween(300, easing = FastOutSlowInEasing), initialScale = 0.97f)
                                }
                                toIdx == -1 -> {
                                    fadeIn(tween(300, easing = FastOutSlowInEasing)) +
                                        slideIntoContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Down,
                                            tween(300, easing = FastOutSlowInEasing)
                                        ) { it / 14 } +
                                        scaleIn(tween(300, easing = FastOutSlowInEasing), initialScale = 0.97f)
                                }
                                toIdx > fromIdx -> {
                                    fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                                        slideIntoContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Left,
                                            tween(280, easing = FastOutSlowInEasing)
                                        ) { it / 9 }
                                }
                                toIdx < fromIdx -> {
                                    fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                                        slideIntoContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Right,
                                            tween(280, easing = FastOutSlowInEasing)
                                        ) { it / 9 }
                                }
                                else -> fadeIn(tween(220))
                            }
                        },
                        exitTransition = {
                            val fromIdx = navRouteOrder(initialState.destination.route)
                            val toIdx = navRouteOrder(targetState.destination.route)
                            when {
                                fromIdx == -1 || toIdx == -1 -> {
                                    fadeOut(tween(200, easing = FastOutSlowInEasing)) +
                                        scaleOut(tween(240, easing = FastOutSlowInEasing), targetScale = 0.97f)
                                }
                                toIdx > fromIdx -> {
                                    fadeOut(tween(180, easing = FastOutSlowInEasing)) +
                                        slideOutOfContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Left,
                                            tween(240, easing = FastOutSlowInEasing)
                                        ) { it / 12 }
                                }
                                toIdx < fromIdx -> {
                                    fadeOut(tween(180, easing = FastOutSlowInEasing)) +
                                        slideOutOfContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Right,
                                            tween(240, easing = FastOutSlowInEasing)
                                        ) { it / 12 }
                                }
                                else -> fadeOut(tween(180))
                            }
                        },
                        popEnterTransition = {
                            fadeIn(tween(260, easing = FastOutSlowInEasing)) +
                                slideIntoContainer(
                                    AnimatedContentTransitionScope.SlideDirection.Right,
                                    tween(260, easing = FastOutSlowInEasing)
                                ) { it / 10 }
                        },
                        popExitTransition = {
                            fadeOut(tween(180, easing = FastOutSlowInEasing)) +
                                slideOutOfContainer(
                                    AnimatedContentTransitionScope.SlideDirection.Right,
                                    tween(220, easing = FastOutSlowInEasing)
                                ) { it / 12 }
                        }
                    ) {
                        composable(VexFinRoutes.HEALTH_HOME) {
                            FinancialHealthHomeScreen(
                                state = state,
                                onEnterDashboard = { navigateToModule(VexFinRoutes.DASHBOARD) },
                                onShiftMonth = viewModel::shiftReferenceMonth,
                                onLoadDemo = viewModel::loadDemoData,
                                onClearDemo = viewModel::clearDemoData
                            )
                        }
                        composable(VexFinRoutes.DASHBOARD) {
                            DashboardScreen(
                                state = state,
                                onBackToHealthHome = ::returnToHealthHome,
                                onSelectPeriod = viewModel::selectPeriodFilter,
                                onOpenCustomPeriod = { showCustomPeriod = true },
                                onOpenNewTransaction = { newTxType = it },
                                onOpenTransfer = { showTransfer = true },
                                onLoadDemo = viewModel::loadDemoData,
                                onClearDemo = viewModel::clearDemoData,
                                onNavigateToVehicles = { navigateToModule(VexFinRoutes.VEHICLES) },
                                onShiftMonth = viewModel::shiftReferenceMonth,
                                onSelectMonthYear = viewModel::selectMonthYear
                            )
                        }
                        composable(VexFinRoutes.TRANSACTIONS) {
                            TransactionsScreen(
                                state = state,
                                onOpenNewTransaction = { newTxType = it },
                                onSettleRemaining = { tx ->
                                    val rem = (tx.plannedAmountCents - tx.effectiveAmountCents).coerceAtLeast(0L)
                                    viewModel.settleTransaction(tx.id, rem)
                                },
                                onEditTransaction = ::requestEditTransaction,
                                onDeleteTransaction = ::requestDeleteTransaction,
                                onOpenHistory = { tx -> historyTransaction = tx },
                                onOpenManageCategories = { catType -> manageCategoriesInitialType = catType },
                                onShiftMonth = viewModel::shiftReferenceMonth,
                                onSelectMonthYear = viewModel::selectMonthYear,
                                modifier = Modifier.statusBarsPadding()
                            )
                        }
                        composable(VexFinRoutes.ACCOUNTS) {
                            AccountsScreen(
                                state = state,
                                onOpenNewAccount = { showNewAccount = true },
                                onOpenTransfer = { showTransfer = true },
                                onUpdatePeriodStatus = viewModel::updatePeriodStatus,
                                onShiftMonth = viewModel::shiftReferenceMonth,
                                onSelectMonthYear = viewModel::selectMonthYear,
                                onCloseOrReconcilePeriod = viewModel::closeOrReconcilePeriod,
                                onReopenPeriod = viewModel::reopenPeriod,
                                modifier = Modifier.statusBarsPadding()
                            )
                        }
                        composable(VexFinRoutes.VEHICLES) {
                            VehiclesScreen(
                                state = state,
                                onOpenAddVehicle = { showNewVehicle = true },
                                onOpenAddVehicleEvent = { showNewVehicleEvent = true },
                                onRequestReimbursement = viewModel::requestReimbursement,
                                onReceiveReimbursement = { reimb ->
                                    val targetAcc = state.accounts
                                        .firstOrNull { it.type != AccountType.CREDIT_CARD }?.id
                                        ?: state.accounts.firstOrNull()?.id
                                    if (targetAcc != null) {
                                        val rem = (reimb.amountDueCents - reimb.amountReceivedCents).coerceAtLeast(0L)
                                        viewModel.receiveReimbursement(reimb.id, rem, targetAcc)
                                    }
                                },
                                modifier = Modifier.statusBarsPadding()
                            )
                        }
                        composable(VexFinRoutes.REPORTS) {
                            ReportsAdxScreen(
                                state = state,
                                onSelectPeriodType = viewModel::selectPeriodFilter,
                                onShiftPeriod = viewModel::shiftReferencePeriod,
                                onSetCustomDateRange = viewModel::setCustomPeriodRange,
                                onUpdateReportFilter = viewModel::updateReportFilter,
                                onResetReportFilters = viewModel::resetReportFilters,
                                onSettleRemaining = { tx ->
                                    val rem = (tx.plannedAmountCents - tx.effectiveAmountCents).coerceAtLeast(0L)
                                    viewModel.settleTransaction(tx.id, rem)
                                },
                                onRunAdxDiagnostic = viewModel::runAdxDiagnostic,
                                adxReceiverState = adxReceiverState,
                                onInspectAdxFile = viewModel::inspectAdxPackageFile,
                                onConfirmAdxImport = viewModel::confirmAndCommitAdxImport,
                                onDismissAdxDialog = viewModel::dismissAdxImportDialog,
                                onRegisterAutovexPublicKey = viewModel::registerTrustedAutovexPublicKey,
                                onEditTransaction = ::requestEditTransaction,
                                onDeleteTransaction = ::requestDeleteTransaction,
                                onOpenHistory = { tx -> historyTransaction = tx },
                                onSelectMonthYear = viewModel::selectMonthYear,
                                backupUiState = backupUiState,
                                onStartBackupExport = viewModel::startVexFinBackupExport,
                                onCompleteBackupExport = viewModel::completeVexFinBackupExport,
                                onCancelBackupExport = viewModel::onVexFinBackupExportCancelled,
                                onStartBackupRestoreSelect = viewModel::startVexFinBackupRestoreSelection,
                                onInspectBackupSource = viewModel::inspectVexFinBackupSource,
                                onCancelBackupRestoreSelect = viewModel::onVexFinBackupRestoreSelectionCancelled,
                                onConfirmBackupRestore = viewModel::confirmVexFinBackupRestore,
                                onCancelBackupRestorePreview = viewModel::cancelVexFinBackupRestorePreview,
                                onDismissBackupStatus = viewModel::dismissVexFinBackupStatus,
                                modifier = Modifier.statusBarsPadding()
                            )
                        }
                    }
                }
            }
        }

        // Functional Dialogs
        newTxType?.let { initialType ->
            NewTransactionDialog(
                initialType = initialType,
                accounts = state.accounts,
                categories = state.categories,
                onDismiss = { newTxType = null },
                onCreateAccountQuick = { showNewAccount = true },
                onCreateCategoryInline = { catName, catType, iconKey, colorHex, onCreated ->
                    viewModel.createCategory(catName, catType, iconKey, colorHex) { res ->
                        if (res is OperationResult.Success) {
                            onCreated(res.data)
                        }
                    }
                },
                onOpenManageCategories = { catType -> manageCategoriesInitialType = catType },
                onSave = { title, notes, type, status, planned, effective, dateMillis, catId, accId, rec, inst ->
                    viewModel.addTransaction(
                        title = title,
                        notes = notes,
                        type = type,
                        status = status,
                        plannedAmountCents = planned,
                        effectiveAmountCents = effective,
                        dateMillis = dateMillis,
                        categoryId = catId,
                        accountId = accId,
                        recurrence = rec,
                        installments = inst
                    )
                    newTxType = null
                }
            )
        }

        editingTransaction?.let { txToEdit ->
            NewTransactionDialog(
                initialType = txToEdit.type,
                accounts = state.accounts,
                categories = state.categories,
                editingTransaction = txToEdit,
                onDismiss = { editingTransaction = null },
                onCreateAccountQuick = { showNewAccount = true },
                onCreateCategoryInline = { catName, catType, iconKey, colorHex, onCreated ->
                    viewModel.createCategory(catName, catType, iconKey, colorHex) { res ->
                        if (res is OperationResult.Success) {
                            onCreated(res.data)
                        }
                    }
                },
                onOpenManageCategories = { catType -> manageCategoriesInitialType = catType },
                onSave = { title, notes, type, status, planned, effective, dateMillis, catId, accId, rec, _ ->
                    viewModel.updateTransaction(
                        transactionId = txToEdit.id,
                        title = title,
                        notes = notes,
                        type = type,
                        status = status,
                        plannedAmountCents = planned,
                        effectiveAmountCents = effective,
                        competencyDateMillis = dateMillis,
                        categoryId = catId,
                        accountId = accId,
                        recurrence = rec,
                        onSuccess = { editingTransaction = null }
                    )
                }
            )
        }

        deletingTransaction?.let { txToDelete ->
            val catName = state.categories.firstOrNull { it.id == txToDelete.categoryId }?.name ?: "Categoria"
            val accName = state.accounts.firstOrNull { it.id == txToDelete.accountId }?.name ?: "Conta"
            DeleteTransactionConfirmDialog(
                transaction = txToDelete,
                categoryName = catName,
                accountName = accName,
                onDismiss = { deletingTransaction = null },
                onConfirmCancel = { reason ->
                    viewModel.cancelTransaction(
                        transactionId = txToDelete.id,
                        reason = reason,
                        onSuccess = { deletingTransaction = null }
                    )
                }
            )
        }

        protectedTxInfo?.let { (tx, reason) ->
            val canGoVehicles = tx.externalSource == ExternalSourceSystem.AUTOVEX_ADX ||
                tx.reimbursementId != null ||
                tx.vehicleId != null ||
                state.reimbursements.any { it.linkedCashFlowTransactionId == tx.id } ||
                state.vehicleEvents.any { it.linkedTransactionId == tx.id }
            ProtectedTransactionDialog(
                transaction = tx,
                reason = reason,
                onDismiss = { protectedTxInfo = null },
                onOpenHistory = { historyTransaction = tx },
                onNavigateToVehicles = if (canGoVehicles) {
                    { navigateToModule(VexFinRoutes.VEHICLES) }
                } else null
            )
        }

        historyTransaction?.let { tx ->
            val logs by viewModel.observeTransactionHistory(tx.id).collectAsStateWithLifecycle(initialValue = emptyList())
            TransactionHistoryDialog(
                transaction = tx,
                logs = logs,
                onDismiss = { historyTransaction = null }
            )
        }

        manageCategoriesInitialType?.let { initialCatType ->
            ManageCategoriesDialog(
                categories = state.categories,
                transactions = state.transactions,
                initialType = initialCatType,
                onDismiss = { manageCategoriesInitialType = null },
                onCreateCategory = { name, type, iconKey, colorHex ->
                    viewModel.createCategory(name, type, iconKey, colorHex)
                },
                onRenameCategory = { id, newName, iconKey, colorHex ->
                    viewModel.renameCategory(id, newName, iconKey, colorHex)
                },
                onSetArchived = viewModel::setCategoryArchived,
                onDeleteUnused = viewModel::deleteCustomCategoryIfUnused
            )
        }

        if (showNewAccount) {
            NewAccountDialog(
                onDismiss = { showNewAccount = false },
                onSave = { name, inst, type, bal, limit, close, due, digits ->
                    viewModel.addAccount(name, inst, type, bal, limit, close, due, digits)
                    showNewAccount = false
                }
            )
        }

        if (showTransfer) {
            TransferDialog(
                accounts = state.accounts,
                onDismiss = { showTransfer = false },
                onTransfer = { from, to, cents, desc ->
                    viewModel.transferBetweenAccounts(from, to, cents, desc)
                    showTransfer = false
                }
            )
        }

        if (showNewVehicle) {
            NewVehicleDialog(
                onDismiss = { showNewVehicle = false },
                onSave = { name, plate, odo, rate ->
                    viewModel.addVehicle(name, plate, odo, rate)
                    showNewVehicle = false
                }
            )
        }

        if (showNewVehicleEvent) {
            NewVehicleEventDialog(
                vehicles = state.vehicles,
                accounts = state.accounts,
                onDismiss = { showNewVehicleEvent = false },
                onSave = { vehId, costType, mode, desc, cents, km, liters, tollSrc, accId ->
                    viewModel.addVehicleEvent(vehId, costType, mode, desc, cents, km, liters, tollSrc, accId)
                    showNewVehicleEvent = false
                }
            )
        }

        if (showCustomPeriod) {
            CustomPeriodDialog(
                onDismiss = { showCustomPeriod = false },
                onApplyDays = { days ->
                    val end = System.currentTimeMillis()
                    val start = end - (days.toLong() * 24L * 60L * 60L * 1000L)
                    viewModel.setCustomPeriodRange(start, end)
                    showCustomPeriod = false
                }
            )
        }

        state.pendingConflict?.let { conflict ->
            PeriodConflictResolutionDialog(
                conflict = conflict,
                onDismiss = viewModel::dismissConflict
            )
        }
    }
}

/**
 * Brushed-steel bottom navigation console with explicit safe-area navigationBarsPadding().
 */
@Composable
private fun MetallicBottomBar(
    currentRoute: String,
    onSelect: (String) -> Unit
) {
    val colors = LocalVexFinColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(colors.steelMid, colors.steelDark, colors.obsidianVoid)
                )
            )
            .drawBehind {
                // Machined top chrome bevel line
                drawLine(
                    brush = Brush.horizontalGradient(
                        listOf(Color.Transparent, colors.steelHighlight.copy(alpha = 0.50f), Color.Transparent)
                    ),
                    start = Offset(0f, 0f),
                    end = Offset(size.width, 0f),
                    strokeWidth = 1.2.dp.toPx()
                )
            }
            .navigationBarsPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            mainNavItems.forEach { item ->
                val selected = currentRoute == item.route
                val tabBg by animateColorAsState(
                    targetValue = if (selected) colors.steelLight else Color.Transparent,
                    animationSpec = tween(240, easing = FastOutSlowInEasing),
                    label = "bottom_tab_bg_${item.route}"
                )
                val tabTint by animateColorAsState(
                    targetValue = if (selected) colors.incomeGreen else colors.textMuted,
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                    label = "bottom_tab_tint_${item.route}"
                )
                val iconScale by animateFloatAsState(
                    targetValue = if (selected) 1.10f else 1f,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.72f),
                    label = "bottom_tab_scale_${item.route}"
                )
                val indicatorFraction by animateFloatAsState(
                    targetValue = if (selected) 0.56f else 0f,
                    animationSpec = tween(260, easing = FastOutSlowInEasing),
                    label = "bottom_tab_bar_${item.route}"
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(tabBg)
                        .clickable { onSelect(item.route) }
                        .padding(vertical = 5.dp)
                        .testTag("nav_${item.route}")
                ) {
                    // Animated precision active indicator pill
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(indicatorFraction)
                            .height(2.5.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(colors.incomeGreen.copy(alpha = if (selected) 0.9f else 0f))
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Icon(
                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                        contentDescription = item.label,
                        tint = tabTint,
                        modifier = Modifier
                            .size(22.dp)
                            .graphicsLayer {
                                scaleX = iconScale
                                scaleY = iconScale
                            }
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    EngravedLabel(
                        text = item.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = tabTint
                    )
                }
            }
        }
    }
}

/**
 * Brushed-steel side navigation rail for expanded screens (tablets / foldables).
 */
@Composable
private fun MetallicSideRail(
    currentRoute: String,
    onSelect: (String) -> Unit
) {
    val colors = LocalVexFinColors.current
    Column(
        modifier = Modifier
            .width(86.dp)
            .fillMaxHeight()
            .background(
                Brush.horizontalGradient(
                    colors = listOf(colors.steelMid, colors.steelDark)
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(vertical = 16.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        EngravedLabel(
            text = "VEXFIN",
            style = MaterialTheme.typography.labelSmall,
            color = colors.incomeGreen
        )
        Spacer(modifier = Modifier.height(8.dp))
        mainNavItems.forEach { item ->
            val selected = currentRoute == item.route
            val tabBg by animateColorAsState(
                targetValue = if (selected) colors.steelLight else Color.Transparent,
                animationSpec = tween(240, easing = FastOutSlowInEasing),
                label = "rail_tab_bg_${item.route}"
            )
            val tabTint by animateColorAsState(
                targetValue = if (selected) colors.incomeGreen else colors.textMuted,
                animationSpec = tween(220, easing = FastOutSlowInEasing),
                label = "rail_tab_tint_${item.route}"
            )
            val iconScale by animateFloatAsState(
                targetValue = if (selected) 1.10f else 1f,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.72f),
                label = "rail_tab_scale_${item.route}"
            )

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(tabBg)
                    .clickable { onSelect(item.route) }
                    .padding(vertical = 8.dp)
                    .testTag("rail_${item.route}")
            ) {
                Icon(
                    imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                    contentDescription = item.label,
                    tint = tabTint,
                    modifier = Modifier
                        .size(22.dp)
                        .graphicsLayer {
                            scaleX = iconScale
                            scaleY = iconScale
                        }
                )
                Spacer(modifier = Modifier.height(3.dp))
                EngravedLabel(
                    text = item.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = tabTint
                )
            }
        }
    }
}
