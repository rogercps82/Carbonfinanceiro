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
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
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
import com.example.ui.components.CustomPeriodDialog
import com.example.ui.components.DeleteTransactionConfirmDialog
import com.example.ui.components.EngravedLabel
import com.example.ui.components.ManageCategoriesDialog
import com.example.ui.components.SilkFabricBackground
import com.example.ui.components.NewAccountDialog
import com.example.ui.components.NewTransactionDialog
import com.example.ui.components.NewVehicleDialog
import com.example.ui.components.NewVehicleEventDialog
import com.example.ui.components.PeriodConflictResolutionDialog
import com.example.ui.components.ProtectedTransactionDialog
import com.example.ui.components.SteelAccent
import com.example.ui.components.TransactionHistoryDialog
import com.example.ui.components.TransferDialog
import com.example.ui.components.VexFinGlobalManualBackupPendingBanner
import com.example.ui.components.asymmetricChamferShape
import com.example.ui.components.buildSymmetricalChamferPath
import com.example.ui.components.buildTopLeftHighlightPath
import com.example.ui.components.drawCenteredChamferExtrusionAndShadow
import com.example.ui.components.drawMachinedCornerScrew
import com.example.ui.components.drawSmokyLayeredShadow
import com.example.ui.components.rememberDarkBrushedSteelShader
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
    val backupControlState by viewModel.backupControlState.collectAsStateWithLifecycle()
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
    var openBackupTabSignal by remember { mutableStateOf(0) }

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
        if (route == currentRoute) return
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
        if (currentRoute == VexFinRoutes.HEALTH_HOME) return
        val popped = navController.popBackStack(VexFinRoutes.HEALTH_HOME, inclusive = false)
        if (!popped) {
            navController.navigate(VexFinRoutes.HEALTH_HOME) {
                popUpTo(navController.graph.findStartDestination().id) {
                    inclusive = false
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    SilkFabricBackground {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useNavigationRail = maxWidth >= 680.dp

            Scaffold(
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                topBar = {
                    AnimatedVisibility(
                        visible = backupControlState.manualBackupPending,
                        enter = fadeIn(tween(220)) + slideInVertically(tween(240, easing = FastOutSlowInEasing)) { -it },
                        exit = fadeOut(tween(180)) + slideOutVertically(tween(200)) { -it }
                    ) {
                        VexFinGlobalManualBackupPendingBanner(
                            controlState = backupControlState,
                            onOpenBackupSection = {
                                openBackupTabSignal += 1
                                navigateToModule(VexFinRoutes.REPORTS)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 0.dp)
                        )
                    }
                },
                snackbarHost = {
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.padding(bottom = if (useNavigationRail || isHealthHome) 16.dp else 8.dp)
                    ) { data ->
                        Snackbar(
                            snackbarData = data,
                            containerColor = colors.steelMid,
                            contentColor = colors.textPrimary,
                            shape = asymmetricChamferShape(10.dp)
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
                            manualBackupPending = backupControlState.manualBackupPending,
                            onSelect = ::navigateToModule
                        )
                    }
                }
            ) { innerPadding ->
                val layoutDirection = LocalLayoutDirection.current
                val sculptedBottomBarVisible = !isHealthHome && !useNavigationRail
                val navContentPadding = if (sculptedBottomBarVisible) {
                    PaddingValues(
                        start = innerPadding.calculateStartPadding(layoutDirection),
                        top = innerPadding.calculateTopPadding(),
                        end = innerPadding.calculateEndPadding(layoutDirection),
                        bottom = (innerPadding.calculateBottomPadding() - 13.dp).coerceAtLeast(0.dp)
                    )
                } else {
                    innerPadding
                }
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(navContentPadding)
                ) {
                    AnimatedVisibility(
                        visible = !isHealthHome && useNavigationRail,
                        enter = fadeIn(tween(260)) + slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { -it },
                        exit = fadeOut(tween(180)) + slideOutHorizontally(tween(200)) { -it }
                    ) {
                        MetallicSideRail(
                            currentRoute = currentRoute,
                            manualBackupPending = backupControlState.manualBackupPending,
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
                                    fadeIn(tween(280, easing = FastOutSlowInEasing)) +
                                        slideIntoContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Left,
                                            tween(300, easing = FastOutSlowInEasing)
                                        ) { it / 3 }
                                }
                                toIdx == -1 -> {
                                    fadeIn(tween(280, easing = FastOutSlowInEasing)) +
                                        slideIntoContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Right,
                                            tween(300, easing = FastOutSlowInEasing)
                                        ) { it / 3 }
                                }
                                toIdx > fromIdx -> {
                                    fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                                        slideIntoContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Left,
                                            tween(280, easing = FastOutSlowInEasing)
                                        ) { it / 3 }
                                }
                                toIdx < fromIdx -> {
                                    fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                                        slideIntoContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Right,
                                            tween(280, easing = FastOutSlowInEasing)
                                        ) { it / 3 }
                                }
                                else -> fadeIn(tween(200))
                            }
                        },
                        exitTransition = {
                            val fromIdx = navRouteOrder(initialState.destination.route)
                            val toIdx = navRouteOrder(targetState.destination.route)
                            when {
                                fromIdx == -1 && toIdx >= 0 -> {
                                    fadeOut(tween(200, easing = FastOutSlowInEasing)) +
                                        slideOutOfContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Left,
                                            tween(260, easing = FastOutSlowInEasing)
                                        ) { it / 4 }
                                }
                                toIdx == -1 -> {
                                    fadeOut(tween(200, easing = FastOutSlowInEasing)) +
                                        slideOutOfContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Right,
                                            tween(260, easing = FastOutSlowInEasing)
                                        ) { it / 4 }
                                }
                                toIdx > fromIdx -> {
                                    fadeOut(tween(180, easing = FastOutSlowInEasing)) +
                                        slideOutOfContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Left,
                                            tween(250, easing = FastOutSlowInEasing)
                                        ) { it / 4 }
                                }
                                toIdx < fromIdx -> {
                                    fadeOut(tween(180, easing = FastOutSlowInEasing)) +
                                        slideOutOfContainer(
                                            AnimatedContentTransitionScope.SlideDirection.Right,
                                            tween(250, easing = FastOutSlowInEasing)
                                        ) { it / 4 }
                                }
                                else -> fadeOut(tween(160))
                            }
                        },
                        popEnterTransition = {
                            fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                                slideIntoContainer(
                                    AnimatedContentTransitionScope.SlideDirection.Right,
                                    tween(280, easing = FastOutSlowInEasing)
                                ) { it / 3 }
                        },
                        popExitTransition = {
                            fadeOut(tween(180, easing = FastOutSlowInEasing)) +
                                slideOutOfContainer(
                                    AnimatedContentTransitionScope.SlideDirection.Right,
                                    tween(240, easing = FastOutSlowInEasing)
                                ) { it / 4 }
                        }
                    ) {
                        composable(VexFinRoutes.HEALTH_HOME) {
                            FinancialHealthHomeScreen(
                                state = state,
                                onEnterDashboard = { navigateToModule(VexFinRoutes.DASHBOARD) },
                                onShiftMonth = viewModel::shiftReferenceMonth,
                                onLoadDemo = viewModel::loadDemoData,
                                onClearDemo = viewModel::clearDemoData,
                                showOwnBackground = false,
                                applyStatusBarsPadding = !backupControlState.manualBackupPending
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
                                onSelectMonthYear = viewModel::selectMonthYear,
                                applyStatusBarsPadding = !backupControlState.manualBackupPending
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
                                modifier = if (backupControlState.manualBackupPending) Modifier else Modifier.statusBarsPadding()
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
                                modifier = if (backupControlState.manualBackupPending) Modifier else Modifier.statusBarsPadding()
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
                                modifier = if (backupControlState.manualBackupPending) Modifier else Modifier.statusBarsPadding()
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
                                backupControlState = backupControlState,
                                onTriggerAutoBackupNow = viewModel::triggerAutoBackupNow,
                                onRestoreAutoCopy = viewModel::restoreFromInternalAutoBackupCopy,
                                openBackupTabSignal = openBackupTabSignal,
                                modifier = if (backupControlState.manualBackupPending) Modifier else Modifier.statusBarsPadding()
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
 * Sculpted 3D Dark Brushed Steel bottom navigation bar:
 * - Raised outer corner wings (13.dp taller on left & right corners) stepping symmetrically down via
 *   45-degree CNC chamfers into a recessed lower center deck.
 * - Precision 3D titanium corner screws mounted on both raised wings.
 * - Recessed Baixo-Relevo horizontal track with a smooth spring-animated 3D metallic carriage
 *   that physically glides across intermediate tabs (e.g., Painel -> ADX) when switching sections.
 */
@Composable
/** Bottom navigation with animated steel carriage and tactile selection feedback. */
private fun MetallicBottomBar(
    currentRoute: String,
    manualBackupPending: Boolean,
    onSelect: (String) -> Unit
) {
    val colors = LocalVexFinColors.current
    val hapticFeedback = LocalHapticFeedback.current
    val brushedShader = rememberDarkBrushedSteelShader()

    val selectedIndex = mainNavItems.indexOfFirst { it.route == currentRoute }.coerceAtLeast(0)
    val animatedIndex by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = spring(
            dampingRatio = 0.80f,
            stiffness = 280f
        ),
        label = "bottom_nav_sliding_index"
    )

    val wingRise = 13.dp

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                val w = size.width
                val h = size.height
                val risePx = wingRise.toPx()
                val outerCornerChamfer = 7.dp.toPx()
                val wingFlatWidth = (w * 0.19f).coerceIn(58.dp.toPx(), 108.dp.toPx())
                val slopeRun = risePx * 1.35f
                val leftSlopeStart = wingFlatWidth
                val leftValleyStart = leftSlopeStart + slopeRun
                val rightSlopeEnd = w - wingFlatWidth
                val rightValleyEnd = rightSlopeEnd - slopeRun

                fun buildSculptedBodyPath(yOffset: Float = 0f): Path = Path().apply {
                    moveTo(0f, outerCornerChamfer + yOffset)
                    lineTo(outerCornerChamfer, yOffset)
                    lineTo(leftSlopeStart, yOffset)
                    lineTo(leftValleyStart, risePx + yOffset)
                    lineTo(rightValleyEnd, risePx + yOffset)
                    lineTo(rightSlopeEnd, yOffset)
                    lineTo(w - outerCornerChamfer, yOffset)
                    lineTo(w, outerCornerChamfer + yOffset)
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }

                fun buildSculptedTopRidgePath(yInset: Float = 0f): Path = Path().apply {
                    moveTo(0f, outerCornerChamfer + yInset)
                    lineTo(outerCornerChamfer, yInset)
                    lineTo(leftSlopeStart, yInset)
                    lineTo(leftValleyStart, risePx + yInset)
                    lineTo(rightValleyEnd, risePx + yInset)
                    lineTo(rightSlopeEnd, yInset)
                    lineTo(w - outerCornerChamfer, yInset)
                    lineTo(w, outerCornerChamfer + yInset)
                }

                // 1. Extended smoky upward cast shadow lifting the sculpted steel console off the carbon weave
                drawSmokyLayeredShadow(
                    steps = 8,
                    peakLayerAlpha = 0.14f
                ) { t ->
                    val riseOffset = -(1.4.dp.toPx() + 9.5.dp.toPx() * (t * 0.65f + t * t * 0.35f))
                    buildSculptedBodyPath(yOffset = riseOffset)
                }

                // 2. Dark Brushed Steel sculpted body fill
                val bodyPath = buildSculptedBodyPath()
                drawPath(
                    path = bodyPath,
                    brush = Brush.verticalGradient(
                        0.00f to Color(0xFF353F50),
                        0.26f to Color(0xFF28303E),
                        0.72f to Color(0xFF1E2430),
                        1.00f to Color(0xFF151922)
                    )
                )
                drawPath(path = bodyPath, brush = brushedShader, alpha = 0.65f)

                // Subtle top-left studio sheen across the sculpted deck
                drawPath(
                    path = bodyPath,
                    brush = Brush.linearGradient(
                        0.00f to Color(0x20EDF4FF),
                        0.40f to Color.Transparent,
                        1.00f to Color(0x2804060A),
                        start = Offset(0f, 0f),
                        end = Offset(w, h)
                    )
                )

                // 3. Crisp machined specular bevel rim following raised wings -> angled slopes -> lower center
                drawPath(
                    path = buildSculptedTopRidgePath(yInset = 0.9.dp.toPx()),
                    brush = Brush.horizontalGradient(
                        0.00f to Color(0xBCEAF2FF),
                        0.22f to Color(0x98D2DFEF),
                        0.50f to Color(0x6CB4C3D9),
                        0.78f to Color(0x98D2DFEF),
                        1.00f to Color(0x88BFD0E6)
                    ),
                    style = Stroke(width = 1.4.dp.toPx(), join = StrokeJoin.Miter)
                )
                // Dark machined undercut right below the specular top bevel for physical thickness
                drawPath(
                    path = buildSculptedTopRidgePath(yInset = 2.4.dp.toPx()),
                    color = Color(0x8806080D),
                    style = Stroke(width = 1.0.dp.toPx(), join = StrokeJoin.Miter)
                )

                // 4. Precision 3D titanium screws seated in the higher left & right raised corner wings
                val screwRadius = 2.15.dp.toPx()
                val screwY = 7.8.dp.toPx()
                val screwInsetX = 16.dp.toPx()
                drawMachinedCornerScrew(Offset(screwInsetX, screwY), screwRadius)
                drawMachinedCornerScrew(Offset(w - screwInsetX, screwY), screwRadius)
            }
            .navigationBarsPadding()
            .padding(start = 10.dp, end = 10.dp, top = wingRise + 5.dp, bottom = 7.dp)
    ) {
        // Recessed horizontal milled rail + smoothly sliding 3D metallic selection carriage
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    val railChamfer = 7.dp.toPx()
                    val railPath = buildSymmetricalChamferPath(size.width, size.height, railChamfer)

                    // Recessed Baixo-Relevo milled channel floor
                    drawPath(
                        path = railPath,
                        brush = Brush.verticalGradient(
                            0.00f to Color(0xFF0A0D13),
                            0.35f to Color(0xFF111620),
                            1.00f to Color(0xFF171E2A)
                        )
                    )
                    // Recessed top overhanging shadow clipped cleanly inside the chamfered channel
                    clipPath(railPath) {
                        drawRect(
                            brush = Brush.verticalGradient(
                                0.00f to Color(0xCC030508),
                                0.45f to Color.Transparent,
                                startY = 0f,
                                endY = 14.dp.toPx()
                            ),
                            size = Size(size.width, 14.dp.toPx())
                        )
                    }
                    // Thin dark recessed rim + crisp lower illuminated lip
                    drawPath(
                        path = railPath,
                        brush = Brush.verticalGradient(
                            0.00f to Color(0xC805070B),
                            0.60f to Color(0x66121721),
                            1.00f to Color(0x787B8CA8)
                        ),
                        style = Stroke(width = 1.0.dp.toPx(), join = StrokeJoin.Miter)
                    )

                    // Smoothly sliding 3D Alto-Relevo brushed-steel carriage
                    val tabCount = mainNavItems.size
                    val gapPx = 4.dp.toPx()
                    val slotWidth = (size.width - gapPx * (tabCount - 1)) / tabCount.toFloat()
                    val carriageX = animatedIndex * (slotWidth + gapPx)
                    val insetPad = 2.5.dp.toPx()
                    val cW = (slotWidth - insetPad * 2f).coerceAtLeast(1f)
                    val cH = (size.height - insetPad * 2f).coerceAtLeast(1f)
                    val cChamfer = 6.dp.toPx()

                    withTransform({
                        translate(left = carriageX + insetPad, top = insetPad)
                    }) {
                        // Extended smoky drop shadow + physical skirt under the sliding carriage
                        drawCenteredChamferExtrusionAndShadow(
                            width = cW,
                            height = cH,
                            chamferPx = cChamfer,
                            skirtOffsetXPx = 1.0.dp.toPx(),
                            skirtHeightPx = 1.6.dp.toPx(),
                            skirtColorLeftRight = Color(0xFF0A0E14),
                            skirtColorCenter = Color(0xFF0E131B),
                            shadowOffsetXPx = 2.4.dp.toPx(),
                            shadowDepthPx = 3.2.dp.toPx(),
                            ambientAlpha = 0.52f,
                            contactAlpha = 0.14f
                        )

                        // Raised brushed-steel carriage cap
                        val capPath = buildSymmetricalChamferPath(cW, cH, cChamfer)
                        drawPath(
                            path = capPath,
                            brush = Brush.linearGradient(
                                0.00f to Color(0xFF3E4A5E),
                                0.35f to Color(0xFF2D3646),
                                0.78f to Color(0xFF222936),
                                1.00f to Color(0xFF1A202B),
                                start = Offset(0f, 0f),
                                end = Offset(cW, cH)
                            )
                        )
                        drawPath(path = capPath, brush = brushedShader, alpha = 0.58f)

                        // Top-left specular catch-light along the sliding carriage chamfer
                        drawPath(
                            path = buildTopLeftHighlightPath(cW, cH, cChamfer, insetPx = 0.8.dp.toPx()),
                            brush = Brush.linearGradient(
                                0.00f to Color(0xB8F0F6FF),
                                0.60f to Color(0x52D6E4F7),
                                1.00f to Color(0x16DCE7F7),
                                start = Offset(0f, 0f),
                                end = Offset(cW, cH)
                            ),
                            style = Stroke(width = 1.1.dp.toPx(), join = StrokeJoin.Miter)
                        )
                        // Machined outer perimeter rim
                        drawPath(
                            path = buildSymmetricalChamferPath(cW, cH, cChamfer, insetPx = 0.45.dp.toPx()),
                            brush = Brush.linearGradient(
                                0.00f to Color(0x88CFDDF0),
                                0.55f to Color(0x38586882),
                                1.00f to Color(0x9007090E),
                                start = Offset(0f, 0f),
                                end = Offset(cW, cH)
                            ),
                            style = Stroke(width = 0.9.dp.toPx(), join = StrokeJoin.Miter)
                        )

                        // Crisp emerald precision accent bar riding along the top of the sliding carriage
                        val barWidth = cW * 0.46f
                        val barStart = (cW - barWidth) / 2f
                        drawLine(
                            color = Color(0xFF2EE88D),
                            start = Offset(barStart, 4.dp.toPx()),
                            end = Offset(barStart + barWidth, 4.dp.toPx()),
                            strokeWidth = 2.4.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                mainNavItems.forEachIndexed { index, item ->
                    val selected = currentRoute == item.route
                    val navInteractionSource = remember(item.route) { MutableInteractionSource() }
                    val isNavPressed by navInteractionSource.collectIsPressedAsState()
                    // Smooth proximity interpolation so tabs light up fluidly as the carriage glides across.
                    // A tiny press response complements the sliding steel carriage without adding heavy effects.
                    val proximity = (1f - kotlin.math.abs(animatedIndex - index.toFloat())).coerceIn(0f, 1f)
                    val tabTint = lerp(colors.textMuted, Color(0xFF33E890), proximity)
                    val iconScale = (1f + 0.08f * proximity) * if (isNavPressed) 0.92f else 1f
                    val liftPxOffset = -1.2f * proximity + if (isNavPressed) 1.2f else 0f

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 54.dp)
                            .graphicsLayer {
                                scaleX = if (isNavPressed) 0.98f else 1f
                                scaleY = if (isNavPressed) 0.98f else 1f
                            }
                            .clickable(
                                interactionSource = navInteractionSource,
                                indication = null
                            ) {
                                if (item.route != currentRoute) {
                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(item.route)
                                }
                            }
                            .padding(horizontal = 4.dp, vertical = 7.dp)
                            .testTag("nav_${item.route}")
                    ) {
                        Spacer(modifier = Modifier.height(3.dp))
                        Box {
                            Icon(
                                imageVector = if (selected || proximity > 0.55f) item.selectedIcon else item.unselectedIcon,
                                contentDescription = item.label,
                                tint = tabTint,
                                modifier = Modifier
                                    .size(21.dp)
                                    .graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                        translationY = liftPxOffset.dp.toPx()
                                    }
                            )
                            if (manualBackupPending && item.route == VexFinRoutes.REPORTS) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(7.dp)
                                        .background(colors.warningAmber, asymmetricChamferShape(4.dp))
                                        .testTag("nav_adx_backup_pending_dot")
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        EngravedLabel(
                            text = item.label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (proximity > 0.5f) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = tabTint,
                            autoSize = true
                        )
                    }
                }
            }
        }
    }
}

/**
 * 3D Brushed Steel side navigation rail for expanded screens (tablets / foldables),
 * featuring the same smooth sliding 3D selection carriage animation vertically.
 */
@Composable
/** Expanded-layout navigation with the same tactile selection feedback. */
private fun MetallicSideRail(
    currentRoute: String,
    manualBackupPending: Boolean,
    onSelect: (String) -> Unit
) {
    val colors = LocalVexFinColors.current
    val hapticFeedback = LocalHapticFeedback.current
    val brushedShader = rememberDarkBrushedSteelShader()
    val selectedIndex = mainNavItems.indexOfFirst { it.route == currentRoute }.coerceAtLeast(0)
    val animatedIndex by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = spring(
            dampingRatio = 0.80f,
            stiffness = 280f
        ),
        label = "rail_nav_sliding_index"
    )

    Column(
        modifier = Modifier
            .width(92.dp)
            .fillMaxHeight()
            .drawBehind {
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.00f to Color(0xFF28303E),
                        0.75f to Color(0xFF1E2430),
                        1.00f to Color(0xFF151922)
                    )
                )
                drawRect(brush = brushedShader, alpha = 0.60f)
                drawLine(
                    color = Color(0x88BFD0E6),
                    start = Offset(size.width - 1.dp.toPx(), 0f),
                    end = Offset(size.width - 1.dp.toPx(), size.height),
                    strokeWidth = 1.2.dp.toPx()
                )
            }
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(vertical = 16.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        EngravedLabel(
            text = "VEXFIN",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = Color(0xFF33E890)
        )
        Spacer(modifier = Modifier.height(14.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    val railChamfer = 7.dp.toPx()
                    val railPath = buildSymmetricalChamferPath(size.width, size.height, railChamfer)
                    drawPath(
                        path = railPath,
                        color = Color(0xFF0E121A)
                    )
                    drawPath(
                        path = railPath,
                        color = Color(0x70586882),
                        style = Stroke(width = 1.dp.toPx(), join = StrokeJoin.Miter)
                    )

                    val tabCount = mainNavItems.size
                    val gapPx = 6.dp.toPx()
                    val slotHeight = (size.height - gapPx * (tabCount - 1)) / tabCount.toFloat()
                    val carriageY = animatedIndex * (slotHeight + gapPx)
                    val insetPad = 2.5.dp.toPx()
                    val cW = (size.width - insetPad * 2f).coerceAtLeast(1f)
                    val cH = (slotHeight - insetPad * 2f).coerceAtLeast(1f)
                    val cChamfer = 6.dp.toPx()

                    withTransform({
                        translate(left = insetPad, top = carriageY + insetPad)
                    }) {
                        drawCenteredChamferExtrusionAndShadow(
                            width = cW,
                            height = cH,
                            chamferPx = cChamfer,
                            skirtOffsetXPx = 0.9.dp.toPx(),
                            skirtHeightPx = 1.4.dp.toPx(),
                            skirtColorLeftRight = Color(0xFF0A0E14),
                            skirtColorCenter = Color(0xFF0E131B),
                            shadowOffsetXPx = 2.2.dp.toPx(),
                            shadowDepthPx = 3.0.dp.toPx(),
                            ambientAlpha = 0.50f,
                            contactAlpha = 0.13f
                        )
                        val capPath = buildSymmetricalChamferPath(cW, cH, cChamfer)
                        drawPath(
                            path = capPath,
                            brush = Brush.linearGradient(
                                0.00f to Color(0xFF3D495D),
                                0.55f to Color(0xFF283141),
                                1.00f to Color(0xFF1A202B),
                                start = Offset(0f, 0f),
                                end = Offset(cW, cH)
                            )
                        )
                        drawPath(path = capPath, brush = brushedShader, alpha = 0.55f)
                        drawPath(
                            path = buildTopLeftHighlightPath(cW, cH, cChamfer, insetPx = 0.8.dp.toPx()),
                            color = Color(0x90EAF2FF),
                            style = Stroke(width = 1.dp.toPx(), join = StrokeJoin.Miter)
                        )
                        val barH = cH * 0.44f
                        val barStart = (cH - barH) / 2f
                        drawLine(
                            color = Color(0xFF2EE88D),
                            start = Offset(4.dp.toPx(), barStart),
                            end = Offset(4.dp.toPx(), barStart + barH),
                            strokeWidth = 2.4.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                mainNavItems.forEachIndexed { index, item ->
                    val selected = currentRoute == item.route
                    val navInteractionSource = remember(item.route) { MutableInteractionSource() }
                    val isNavPressed by navInteractionSource.collectIsPressedAsState()
                    val proximity = (1f - kotlin.math.abs(animatedIndex - index.toFloat())).coerceIn(0f, 1f)
                    val tabTint = lerp(colors.textMuted, Color(0xFF33E890), proximity)

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(58.dp)
                            .graphicsLayer {
                                scaleX = if (isNavPressed) 0.98f else 1f
                                scaleY = if (isNavPressed) 0.98f else 1f
                            }
                            .clickable(
                                interactionSource = navInteractionSource,
                                indication = null
                            ) {
                                if (item.route != currentRoute) {
                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(item.route)
                                }
                            }
                            .padding(vertical = 6.dp, horizontal = 4.dp)
                            .testTag("rail_${item.route}")
                    ) {
                        Box {
                            Icon(
                                imageVector = if (selected || proximity > 0.55f) item.selectedIcon else item.unselectedIcon,
                                contentDescription = item.label,
                                tint = tabTint,
                                modifier = Modifier.size(22.dp)
                            )
                            if (manualBackupPending && item.route == VexFinRoutes.REPORTS) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(7.dp)
                                        .background(colors.warningAmber, asymmetricChamferShape(4.dp))
                                        .testTag("rail_adx_backup_pending_dot")
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        EngravedLabel(
                            text = item.label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (proximity > 0.5f) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = tabTint,
                            autoSize = true
                        )
                    }
                }
            }
        }
    }
}
