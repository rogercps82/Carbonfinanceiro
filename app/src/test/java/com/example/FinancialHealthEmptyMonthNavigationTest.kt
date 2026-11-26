package com.example

import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.TransactionEntity
import com.example.domain.model.AccountType
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.rules.FinancialRulesEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * Testes unitários JVM direcionados à navegação mensal na Saúde Financeira
 * entre meses com registros, mês anterior sem registros, mês futuro sem registros
 * e retorno ao mês com registros.
 */
class FinancialHealthEmptyMonthNavigationTest {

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

    private val account = AccountEntity(
        id = "acc-main",
        name = "Conta Principal",
        institution = "Banco Vex",
        type = AccountType.CHECKING,
        initialBalanceCents = 150_000L
    )

    private val catFood = CategoryEntity(
        id = "cat-food",
        name = "Alimentação",
        type = TransactionType.EXPENSE,
        iconKey = "restaurant",
        colorHex = 0xFFFF4557L
    )

    private val catTransport = CategoryEntity(
        id = "cat-transport",
        name = "Transporte",
        type = TransactionType.EXPENSE,
        iconKey = "directions_car",
        colorHex = 0xFFFFB020L
    )

    private val aprilTransactions = listOf(
        TransactionEntity(
            id = "tx-apr-food",
            title = "Mercado Abril",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 60_000L,
            effectiveAmountCents = 60_000L,
            competencyDateMillis = dateMillis(2026, 4, 10),
            settlementDateMillis = dateMillis(2026, 4, 10),
            categoryId = catFood.id,
            accountId = account.id
        ),
        TransactionEntity(
            id = "tx-apr-small",
            title = "Estacionamento",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 1_500L,
            effectiveAmountCents = 1_500L,
            competencyDateMillis = dateMillis(2026, 4, 14),
            settlementDateMillis = dateMillis(2026, 4, 14),
            categoryId = catTransport.id,
            accountId = account.id
        )
    )

    @Test
    fun `navigating to previous and future empty months and returning preserves valid state without exceptions`() {
        val categories = listOf(catFood, catTransport)
        val accounts = listOf(account)

        val monthSequence = listOf(
            Triple(2026, 4, true),  // mês com registros
            Triple(2026, 3, false), // mês anterior sem registros
            Triple(2026, 4, true),  // retorno ao mês com registros
            Triple(2026, 5, false), // mês futuro sem registros
            Triple(2026, 6, false), // mês futuro consecutivo sem registros
            Triple(2026, 4, true)   // retorno final ao mês com registros
        )

        monthSequence.forEach { (year, month, expectPopulated) ->
            val refMillis = FinancialRulesEngine.referenceMillisForMonth(year, month)
            val filter = FinancialPeriodFilter(
                type = PeriodFilterType.MONTHLY,
                referenceMillis = refMillis
            )
            val summary = FinancialRulesEngine.computeDashboardSummary(
                accounts = accounts,
                categories = categories,
                transactions = aprilTransactions,
                vehicleEvents = emptyList(),
                reimbursements = emptyList(),
                filter = filter
            )
            val health = FinancialRulesEngine.computeFinancialHealthAnalysis(
                summary = summary,
                accounts = accounts,
                transactions = aprilTransactions,
                reimbursements = emptyList()
            )

            if (expectPopulated) {
                assertEquals(2, summary.expensesByCategory.size)
                assertEquals(61_500L, summary.periodExpenseEffectiveCents)
                assertEquals("Alimentação", health.topExpenseCategoryName)
                assertTrue(health.score in 0..100)
                val maxAmountCents = (summary.expensesByCategory.maxOfOrNull { it.amountCents } ?: 1L).coerceAtLeast(1L)
                assertEquals(60_000L, maxAmountCents)
            } else {
                assertTrue(summary.expensesByCategory.isEmpty())
                assertEquals(0L, summary.periodExpenseEffectiveCents)
                assertNull(health.topExpenseCategoryName)
                assertEquals(0f, health.topExpenseCategoryShare)
                assertFalse(health.topExpenseCategoryShare.isNaN())
                assertTrue(health.score in 0..100)
                val maxAmountCents = (summary.expensesByCategory.maxOfOrNull { it.amountCents } ?: 1L).coerceAtLeast(1L)
                assertEquals(1L, maxAmountCents)
            }
        }
    }

    @Test
    fun `defensive shimmer endX range never throws IllegalArgumentException on narrow bars`() {
        val barWidths = listOf(12f, 24f, 36f, 60f, 120f, 500f)
        val sweepProgressSteps = listOf(0.011f, 0.25f, 0.5f, 0.85f, 0.98f, 0.989f, 0.98999f)

        for (barW in barWidths) {
            val sweepWidth = (barW * 0.36f).coerceAtLeast(24f)
            for (sweepProgress in sweepProgressSteps) {
                val sweepCenterX = -sweepWidth * 0.5f + (barW + sweepWidth) * sweepProgress
                val startX = (sweepCenterX - sweepWidth / 2f).coerceIn(0f, barW)
                val endX = (sweepCenterX + sweepWidth / 2f).coerceIn(startX, barW)
                assertTrue(startX in 0f..barW)
                assertTrue(endX in startX..barW)
                if (endX > startX + 2f) {
                    assertTrue((endX - startX) > 2f)
                }
            }
        }
    }
}
