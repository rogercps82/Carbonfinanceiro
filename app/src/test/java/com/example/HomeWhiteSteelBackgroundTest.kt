package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.TransactionEntity
import com.example.domain.model.AccountType
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.rules.FinancialRulesEngine
import com.example.ui.components.NaturalSteelPlateBackground
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.FinancialHealthHomeScreen
import com.example.ui.theme.VexFinTheme
import com.example.ui.viewmodel.FinanceUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HomeWhiteSteelBackgroundTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleDateMillis(year: Int, monthOneBased: Int, day: Int): Long =
        Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthOneBased - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun populatedHomeUiState(isDemo: Boolean = false): FinanceUiState {
        val refMillis = FinancialRulesEngine.referenceMillisForMonth(2026, 4)
        val filter = FinancialPeriodFilter(
            type = PeriodFilterType.MONTHLY,
            referenceMillis = refMillis
        )
        val account = AccountEntity(
            id = "acc-main",
            name = "Conta Principal",
            institution = "Vex Bank",
            type = AccountType.CHECKING,
            initialBalanceCents = 250_000L,
            isDemoData = isDemo
        )
        val incomeCat = CategoryEntity(
            id = "cat-salary",
            name = "Salário",
            type = TransactionType.INCOME,
            iconKey = "work",
            colorHex = 0xFF34C77BL
        )
        val expenseCat = CategoryEntity(
            id = "cat-housing",
            name = "Moradia",
            type = TransactionType.EXPENSE,
            iconKey = "home",
            colorHex = 0xFFDF5768L
        )
        val transactions = listOf(
            TransactionEntity(
                id = "tx-inc",
                title = "Salário Mensal",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 800_000L,
                effectiveAmountCents = 800_000L,
                competencyDateMillis = sampleDateMillis(2026, 4, 5),
                settlementDateMillis = sampleDateMillis(2026, 4, 5),
                categoryId = incomeCat.id,
                accountId = account.id,
                isDemoData = isDemo
            ),
            TransactionEntity(
                id = "tx-exp",
                title = "Aluguel",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 240_000L,
                effectiveAmountCents = 240_000L,
                competencyDateMillis = sampleDateMillis(2026, 4, 10),
                settlementDateMillis = sampleDateMillis(2026, 4, 10),
                categoryId = expenseCat.id,
                accountId = account.id,
                isDemoData = isDemo
            )
        )
        val accounts = listOf(account)
        val categories = listOf(incomeCat, expenseCat)
        val summary = FinancialRulesEngine.computeDashboardSummary(
            accounts = accounts,
            categories = categories,
            transactions = transactions,
            vehicleEvents = emptyList(),
            reimbursements = emptyList(),
            filter = filter
        )
        val health = FinancialRulesEngine.computeFinancialHealthAnalysis(
            summary = summary,
            accounts = accounts,
            transactions = transactions,
            reimbursements = emptyList()
        )
        return FinanceUiState(
            periodFilter = filter,
            summary = summary,
            healthAnalysis = health,
            accounts = accounts,
            categories = categories,
            transactions = transactions
        )
    }

    @Test
    fun homeScreen_rendersWhiteSteelPlatesBackground_andPreservesAllInteractiveElements() {
        var enteredDashboard = false
        var shiftedDelta = 0
        var clearedDemo = false
        val uiState = populatedHomeUiState(isDemo = true)

        composeTestRule.setContent {
            VexFinTheme {
                FinancialHealthHomeScreen(
                    state = uiState,
                    onEnterDashboard = { enteredDashboard = true },
                    onShiftMonth = { shiftedDelta = it },
                    onLoadDemo = {},
                    onClearDemo = { clearedDemo = true }
                )
            }
        }

        // 1. Exclusive split white steel plates background is rendered on Home
        composeTestRule.onNodeWithTag("home_natural_steel_background").assertExists()

        // 2. Exposed header typography & Demo chip remain present and interactive
        composeTestRule.onNodeWithText("VEXFIN • DIAGNÓSTICO EXECUTIVO").assertIsDisplayed()
        composeTestRule.onNodeWithTag("health_home_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_clear_demo_button").assertIsDisplayed()

        // 3. Signature Home cards, score well, expense bar chart & navigation CTA remain intact
        composeTestRule.onNodeWithTag("home_analysis_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_score_well").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_score_value").assertIsDisplayed()

        composeTestRule.onNodeWithTag("home_expense_bars_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_prev_month_button").performClick()
        assertTrue(shiftedDelta == -1)

        composeTestRule.onNodeWithTag("enter_dashboard_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("enter_dashboard_button").performClick()
        assertTrue(enteredDashboard)

        composeTestRule.onNodeWithTag("home_clear_demo_button").performScrollTo().performClick()
        assertTrue(clearedDemo)
    }

    @Test
    fun homeScreen_emptyState_rendersLoadDemoButtonOverWhiteSteelPlates() {
        var loadDemoClicked = false

        composeTestRule.setContent {
            VexFinTheme {
                FinancialHealthHomeScreen(
                    state = FinanceUiState(),
                    onEnterDashboard = {},
                    onShiftMonth = {},
                    onLoadDemo = { loadDemoClicked = true },
                    onClearDemo = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("home_natural_steel_background").assertExists()
        composeTestRule.onNodeWithTag("health_home_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_load_demo_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_load_demo_button").performClick()
        assertTrue(loadDemoClicked)
    }

    @Test
    fun dashboardScreen_rendersNaturalSteelPlateBackground_globally() {
        val uiState = populatedHomeUiState(isDemo = false)

        composeTestRule.setContent {
            VexFinTheme {
                NaturalSteelPlateBackground {
                    DashboardScreen(
                        state = uiState,
                        onBackToHealthHome = {},
                        onSelectPeriod = {},
                        onOpenCustomPeriod = {},
                        onOpenNewTransaction = {},
                        onOpenTransfer = {},
                        onLoadDemo = {},
                        onClearDemo = {},
                        onNavigateToVehicles = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("home_natural_steel_background").assertExists()
        composeTestRule.onNodeWithTag("dashboard_list").assertIsDisplayed()
    }
}
