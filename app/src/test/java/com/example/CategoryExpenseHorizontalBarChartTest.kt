package com.example

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.TransactionEntity
import com.example.domain.model.AccountType
import com.example.domain.model.CategoryBreakdownItem
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.rules.FinancialRulesEngine
import com.example.ui.components.CategoryExpenseHorizontalBarChart
import com.example.ui.theme.VexFinTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CategoryExpenseHorizontalBarChartTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val emptyMessage = "Nenhuma classe de despesa registrada no período."

    private val sampleItems = listOf(
        CategoryBreakdownItem(
            categoryId = "cat-food",
            categoryName = "Alimentação",
            amountCents = 85_000L,
            sharePercent = 70.8f,
            colorHex = 0xFFFF4557L,
            transactionCount = 4
        ),
        CategoryBreakdownItem(
            categoryId = "cat-fuel",
            categoryName = "Combustível",
            amountCents = 30_000L,
            sharePercent = 25.0f,
            colorHex = 0xFFFFB020L,
            transactionCount = 2
        ),
        CategoryBreakdownItem(
            categoryId = "cat-small",
            categoryName = "Outros",
            amountCents = 5_000L,
            sharePercent = 4.2f,
            colorHex = 0xFF38BDF8L,
            transactionCount = 1
        )
    )

    private fun dateMillis(year: Int, monthOneBased: Int, day: Int): Long =
        Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthOneBased - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun `renders populated expense category bars`() {
        composeTestRule.setContent {
            VexFinTheme {
                CategoryExpenseHorizontalBarChart(
                    items = sampleItems,
                    periodKey = "MONTHLY:2026-04",
                    onBarClick = {}
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("expense_bar_cat-food").assertIsDisplayed()
        composeTestRule.onNodeWithTag("expense_bar_cat-fuel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("expense_bar_cat-small").assertIsDisplayed()
    }

    @Test
    fun `populated to empty transition advances animation clock without NoSuchElementException`() {
        var currentItems by mutableStateOf(sampleItems)
        var currentPeriodKey by mutableStateOf("MONTHLY:2026-04")

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            VexFinTheme {
                CategoryExpenseHorizontalBarChart(
                    items = currentItems,
                    periodKey = currentPeriodKey,
                    onBarClick = {}
                )
            }
        }

        composeTestRule.mainClock.advanceTimeBy(400L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("expense_bar_cat-food").assertIsDisplayed()

        // Transition populated -> empty and step directly through the 200ms fadeOut frames
        composeTestRule.runOnIdle {
            currentItems = emptyList()
            currentPeriodKey = "MONTHLY:2026-03"
        }

        for (step in 1..10) {
            composeTestRule.mainClock.advanceTimeBy(40L)
            composeTestRule.waitForIdle()
        }

        composeTestRule.onNodeWithText(emptyMessage, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `empty to populated transition displays bars cleanly`() {
        var currentItems by mutableStateOf<List<CategoryBreakdownItem>>(emptyList())
        var currentPeriodKey by mutableStateOf("MONTHLY:2026-03")

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            VexFinTheme {
                CategoryExpenseHorizontalBarChart(
                    items = currentItems,
                    periodKey = currentPeriodKey,
                    onBarClick = {}
                )
            }
        }

        composeTestRule.mainClock.advanceTimeBy(350L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(emptyMessage, useUnmergedTree = true).assertIsDisplayed()

        composeTestRule.runOnIdle {
            currentItems = sampleItems
            currentPeriodKey = "MONTHLY:2026-04"
        }

        for (step in 1..15) {
            composeTestRule.mainClock.advanceTimeBy(50L)
            composeTestRule.waitForIdle()
        }

        composeTestRule.onNodeWithTag("expense_bar_cat-food").assertIsDisplayed()
        composeTestRule.onNodeWithTag("expense_bar_cat-small").assertIsDisplayed()
    }

    @Test
    fun `rapid alternation between populated and empty lists does not crash`() {
        var currentItems by mutableStateOf(sampleItems)
        var currentPeriodKey by mutableStateOf("MONTHLY:2026-04")

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            VexFinTheme {
                CategoryExpenseHorizontalBarChart(
                    items = currentItems,
                    periodKey = currentPeriodKey,
                    onBarClick = {}
                )
            }
        }

        composeTestRule.mainClock.advanceTimeBy(200L)
        composeTestRule.waitForIdle()

        val sequence = listOf(
            emptyList<CategoryBreakdownItem>() to "MONTHLY:2026-03",
            sampleItems to "MONTHLY:2026-04",
            emptyList<CategoryBreakdownItem>() to "MONTHLY:2026-05",
            sampleItems.take(1) to "MONTHLY:2026-04",
            emptyList<CategoryBreakdownItem>() to "MONTHLY:2026-02",
            sampleItems to "MONTHLY:2026-04",
            emptyList<CategoryBreakdownItem>() to "MONTHLY:2026-06"
        )

        sequence.forEach { (nextItems, nextKey) ->
            composeTestRule.runOnIdle {
                currentItems = nextItems
                currentPeriodKey = nextKey
            }
            // Advance mid-transition (inside 200ms fadeOut) and across shimmer frames
            composeTestRule.mainClock.advanceTimeBy(64L)
            composeTestRule.waitForIdle()
            composeTestRule.mainClock.advanceTimeBy(64L)
            composeTestRule.waitForIdle()
        }

        composeTestRule.mainClock.advanceTimeBy(500L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(emptyMessage, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `monthly navigation across previous empty month future empty month and return to populated month`() {
        val account = AccountEntity(
            id = "acc-1",
            name = "Conta Principal",
            institution = "VexBank",
            type = AccountType.CHECKING,
            initialBalanceCents = 200_000L
        )
        val foodCat = CategoryEntity(
            id = "cat-food",
            name = "Alimentação",
            type = TransactionType.EXPENSE,
            iconKey = "restaurant",
            colorHex = 0xFFFF4557L
        )
        val aprilTx = TransactionEntity(
            id = "tx-apr-1",
            title = "Supermercado Abril",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 42_000L,
            effectiveAmountCents = 42_000L,
            competencyDateMillis = dateMillis(2026, 4, 12),
            settlementDateMillis = dateMillis(2026, 4, 12),
            categoryId = foodCat.id,
            accountId = account.id
        )

        fun summaryForMonth(year: Int, monthOneBased: Int): Pair<List<CategoryBreakdownItem>, String> {
            val refMillis = FinancialRulesEngine.referenceMillisForMonth(year, monthOneBased)
            val filter = FinancialPeriodFilter(type = PeriodFilterType.MONTHLY, referenceMillis = refMillis)
            val summary = FinancialRulesEngine.computeDashboardSummary(
                accounts = listOf(account),
                categories = listOf(foodCat),
                transactions = listOf(aprilTx),
                vehicleEvents = emptyList(),
                reimbursements = emptyList(),
                filter = filter
            )
            return summary.expensesByCategory to "${filter.type.name}:${CurrencyFormatter.formatMonthKey(refMillis)}"
        }

        val (aprItems, aprKey) = summaryForMonth(2026, 4)
        val (marItems, marKey) = summaryForMonth(2026, 3)
        val (mayItems, mayKey) = summaryForMonth(2026, 5)

        var activeItems by mutableStateOf(aprItems)
        var activeKey by mutableStateOf(aprKey)

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            VexFinTheme {
                CategoryExpenseHorizontalBarChart(
                    items = activeItems,
                    periodKey = activeKey,
                    onBarClick = {}
                )
            }
        }

        // 1. Current month with records (April)
        composeTestRule.mainClock.advanceTimeBy(400L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("expense_bar_cat-food").assertIsDisplayed()

        // 2. Navigate to previous month without records (March)
        composeTestRule.runOnIdle {
            activeItems = marItems
            activeKey = marKey
        }
        composeTestRule.mainClock.advanceTimeBy(100L)
        composeTestRule.waitForIdle()
        composeTestRule.mainClock.advanceTimeBy(350L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(emptyMessage, useUnmergedTree = true).assertIsDisplayed()

        // 3. Return to current month with records (April)
        composeTestRule.runOnIdle {
            activeItems = aprItems
            activeKey = aprKey
        }
        composeTestRule.mainClock.advanceTimeBy(100L)
        composeTestRule.waitForIdle()
        composeTestRule.mainClock.advanceTimeBy(350L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("expense_bar_cat-food").assertIsDisplayed()

        // 4. Navigate to future month without records (May)
        composeTestRule.runOnIdle {
            activeItems = mayItems
            activeKey = mayKey
        }
        composeTestRule.mainClock.advanceTimeBy(100L)
        composeTestRule.waitForIdle()
        composeTestRule.mainClock.advanceTimeBy(350L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(emptyMessage, useUnmergedTree = true).assertIsDisplayed()

        // 5. Return again to month with records (April)
        composeTestRule.runOnIdle {
            activeItems = aprItems
            activeKey = aprKey
        }
        composeTestRule.mainClock.advanceTimeBy(100L)
        composeTestRule.waitForIdle()
        composeTestRule.mainClock.advanceTimeBy(350L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("expense_bar_cat-food").assertIsDisplayed()
    }
}
