package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoGraph
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Science
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.CategoryBreakdownItem
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.HealthLevel
import com.example.domain.model.HealthPillarInsight
import com.example.domain.rules.FinancialRulesEngine
import com.example.ui.components.AnimatedEngravedValue
import com.example.ui.components.CategoryExpenseHorizontalBarChart
import com.example.ui.components.CategoryExpensesDetailDialog
import com.example.ui.components.DebossedWellBox
import com.example.ui.components.EngravedDivider
import com.example.ui.components.EngravedLabel
import com.example.ui.components.EngravedText
import com.example.ui.components.FinancialTone
import com.example.ui.components.MetallicButton
import com.example.ui.components.MetallicFilterChip
import com.example.ui.components.MetallicGaugeBar3D
import com.example.ui.components.MetallicSteelCard
import com.example.ui.components.NaturalSteelPlateBackground
import com.example.ui.components.SteelAccent
import com.example.ui.components.asymmetricChamferShape
import com.example.ui.components.rememberViewportEntry
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import com.example.ui.theme.NumericHeroStyle
import com.example.ui.viewmodel.FinanceUiState

/**
 * Initial landing screen ("SAÚDE FINANCEIRA") presented BEFORE entering the tabbed Painel.
 *
 * Distinct from the Painel (which holds raw totals, ledgers, and detailed charts), this screen
 * presents a clean atmospheric opening with a single signature brushed-steel 3D Analysis Card
 * containing an executive Financial Health Score, 4 diagnostic pillars, and actionable insights
 * carved inside recessed baixo-relevo boxes.
 */
@Composable
fun FinancialHealthHomeScreen(
    state: FinanceUiState,
    onEnterDashboard: () -> Unit,
    onShiftMonth: (Int) -> Unit,
    onLoadDemo: () -> Unit,
    onClearDemo: () -> Unit,
    modifier: Modifier = Modifier,
    showOwnBackground: Boolean = true,
    applyStatusBarsPadding: Boolean = true
) {
    val colors = LocalVexFinColors.current
    val analysis = state.healthAnalysis
    val summary = state.summary
    var visible by remember { mutableStateOf(false) }
    var selectedCategoryForDetail by remember { mutableStateOf<CategoryBreakdownItem?>(null) }
    var monthSlideDirection by remember { mutableIntStateOf(1) }
    val activeMonthKey = remember(state.periodFilter.referenceMillis) {
        CurrencyFormatter.formatMonthKey(state.periodFilter.referenceMillis)
    }
    val activeMonthLabel = remember(activeMonthKey) {
        CurrencyFormatter.formatMonthLabel(activeMonthKey)
    }

    LaunchedEffect(Unit) {
        visible = true
    }

    val (healthTone, healthAccent) = when (analysis.level) {
        HealthLevel.EXCELLENT -> FinancialTone.POSITIVE to SteelAccent.EMERALD
        HealthLevel.HEALTHY -> FinancialTone.POSITIVE to SteelAccent.EMERALD
        HealthLevel.ATTENTION -> FinancialTone.WARNING to SteelAccent.AMBER
        HealthLevel.CRITICAL -> FinancialTone.NEGATIVE to SteelAccent.CRIMSON
        HealthLevel.NO_DATA -> FinancialTone.TELEMETRY to SteelAccent.CYAN
    }

    val (scoreEnteredViewport, scoreViewportModifier) = rememberViewportEntry()
    val animatedScore by animateIntAsState(
        targetValue = if (visible && scoreEnteredViewport && analysis.hasSufficientData) analysis.score else 0,
        animationSpec = tween(durationMillis = 1050, easing = FastOutSlowInEasing),
        label = "health_score_counter"
    )

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        if (showOwnBackground) {
            NaturalSteelPlateBackground()
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (applyStatusBarsPadding) Modifier.statusBarsPadding() else Modifier)
                .navigationBarsPadding()
                .widthIn(max = 760.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .testTag("financial_health_home"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Compact upper executive header sitting directly on the natural brushed steel plate
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    EngravedLabel(
                        text = "VEXFIN • DIAGNÓSTICO EXECUTIVO",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.incomeGreen
                    )
                    if (summary.hasDemoData) {
                        MetallicFilterChip(
                            label = "DEMO • Limpar",
                            selected = true,
                            accentColor = colors.warningAmber,
                            onClick = onClearDemo,
                            modifier = Modifier.testTag("home_clear_demo_button")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    EngravedText(
                        text = stringResource(R.string.health_home_title),
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("health_home_title")
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val dotColor = when (healthTone) {
                            FinancialTone.POSITIVE -> colors.incomeGreen
                            FinancialTone.NEGATIVE -> colors.expenseRed
                            FinancialTone.WARNING -> colors.warningAmber
                            FinancialTone.TELEMETRY -> colors.telemetryCyan
                            FinancialTone.NEUTRAL -> colors.textSecondary
                        }
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(asymmetricChamferShape(2.dp))
                                .background(dotColor)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        EngravedText(
                            text = analysis.level.labelPt,
                            style = MaterialTheme.typography.labelMedium,
                            tone = healthTone,
                            glowEnabled = true
                        )
                    }
                }
            }

            // SIGNATURE FLOATING 3D BRUSHED-STEEL ANALYSIS CARD (NOT duplicating Painel totals)
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(tween(durationMillis = 420, easing = FastOutSlowInEasing)) +
                    slideInVertically(
                        animationSpec = tween(durationMillis = 460, easing = FastOutSlowInEasing),
                        initialOffsetY = { 36 }
                    )
            ) {
                MetallicSteelCard(
                    modifier = Modifier.testTag("home_analysis_card"),
                    cornerRadius = 22.dp,
                    accent = healthAccent,
                    contentPadding = PaddingValues(20.dp)
                ) {
                    // Card Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoGraph,
                                contentDescription = null,
                                tint = when (healthTone) {
                                    FinancialTone.POSITIVE -> colors.incomeGreen
                                    FinancialTone.NEGATIVE -> colors.expenseRed
                                    FinancialTone.WARNING -> colors.warningAmber
                                    else -> colors.telemetryCyan
                                },
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            EngravedText(
                                text = "ANÁLISE DE SAÚDE FINANCEIRA",
                                style = MaterialTheme.typography.titleSmall,
                                autoSize = true
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        EngravedLabel(
                            text = if (analysis.hasSufficientData) "ÍNDICE ATIVO" else "STANDBY",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // 1. Score & Executive Diagnosis inside deep recessed baixo-relevo cavity
                    DebossedWellBox(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(scoreViewportModifier)
                            .testTag("home_score_well"),
                        cornerRadius = 15.dp,
                        accent = healthAccent,
                        contentPadding = PaddingValues(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Bottom
                        ) {
                            Column {
                                EngravedLabel(
                                    text = "SCORE DE SAÚDE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Row(verticalAlignment = Alignment.Bottom) {
                                    EngravedText(
                                        text = if (analysis.hasSufficientData) "$animatedScore" else "—",
                                        style = NumericHeroStyle,
                                        tone = healthTone,
                                        glowEnabled = true,
                                        modifier = Modifier.testTag("home_score_value")
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    EngravedLabel(
                                        text = "/ 100",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.textMuted,
                                        modifier = Modifier.padding(bottom = 5.dp)
                                    )
                                }
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = Alignment.End
                            ) {
                                EngravedText(
                                    text = analysis.level.labelPt,
                                    style = MaterialTheme.typography.labelMedium,
                                    tone = healthTone,
                                    glowEnabled = true,
                                    textAlign = TextAlign.End,
                                    autoSize = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (!analysis.topExpenseCategoryName.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    EngravedLabel(
                                        text = "Foco: ${analysis.topExpenseCategoryName} (${analysis.topExpenseCategoryShare.toInt()}%)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textMuted,
                                        textAlign = TextAlign.End,
                                        autoSize = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // 3D Machined Brushed-Steel executive health gauge bar
                        val barColor = when (healthTone) {
                            FinancialTone.POSITIVE -> colors.incomeGreen
                            FinancialTone.WARNING -> colors.warningAmber
                            FinancialTone.NEGATIVE -> colors.expenseRed
                            else -> colors.telemetryCyan
                        }
                        MetallicGaugeBar3D(
                            progress = if (visible && analysis.hasSufficientData) {
                                (analysis.score / 100f).coerceAtLeast(0.04f)
                            } else {
                                0f
                            },
                            barColor = barColor,
                            height = 13.dp,
                            shimmerTriggerKey = if (visible && analysis.hasSufficientData) {
                                analysis.score to activeMonthKey
                            } else {
                                null
                            }
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        EngravedLabel(
                            text = analysis.headlineSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textPrimary,
                            maxLines = 3,
                            textAlign = TextAlign.Start,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // 2. Diagnostic Pillars (2x2 grid of recessed baixo-relevo boxes)
                    val firstPair = analysis.pillars.take(2)
                    val secondPair = analysis.pillars.drop(2).take(2)

                    if (firstPair.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            firstPair.forEach { pillar ->
                                DiagnosticPillarBox(
                                    pillar = pillar,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    if (secondPair.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            secondPair.forEach { pillar ->
                                DiagnosticPillarBox(
                                    pillar = pillar,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // 3. Actionable Analytical Insights inside a recessed baixo-relevo cavity
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 14.dp,
                        accent = SteelAccent.NONE,
                        contentPadding = PaddingValues(14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Insights,
                                contentDescription = null,
                                tint = colors.telemetryCyan,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            EngravedLabel(
                                text = "LEITURA & RECOMENDAÇÕES",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.telemetryCyan
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            analysis.recommendations.forEach { tip ->
                                Row(verticalAlignment = Alignment.Top) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = colors.incomeGreen,
                                        modifier = Modifier
                                            .padding(top = 2.dp)
                                            .size(13.dp)
                                    )
                                    Spacer(modifier = Modifier.width(7.dp))
                                    EngravedLabel(
                                        text = tip,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textPrimary,
                                        maxLines = 3,
                                        textAlign = TextAlign.Start,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }

                    // Opt-in demo evaluation CTA ONLY when database is completely empty
                    if (!analysis.hasSufficientData) {
                        Spacer(modifier = Modifier.height(12.dp))
                        EngravedDivider()
                        Spacer(modifier = Modifier.height(12.dp))
                        MetallicButton(
                            text = stringResource(R.string.action_load_demo),
                            icon = Icons.Default.Science,
                            tone = FinancialTone.TELEMETRY,
                            onClick = onLoadDemo,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("home_load_demo_button")
                        )
                    }
                }
            }

            // Interactive Horizontal Bar Chart: Classes de Despesas (global monthly spending updates trigger smooth transitions)
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn() + slideInVertically(initialOffsetY = { 42 })
            ) {
                MetallicSteelCard(
                    modifier = Modifier.testTag("home_expense_bars_card"),
                    cornerRadius = 22.dp,
                    accent = SteelAccent.NONE,
                    contentPadding = PaddingValues(18.dp)
                ) {
                    SectionPlateHeader(
                        title = stringResource(R.string.dashboard_expense_classes_bars),
                        subtitle = stringResource(R.string.dashboard_expense_classes_subtitle),
                        icon = Icons.Default.BarChart
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    // Global monthly reference selector (triggers live animated chart updates across the app)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        EngravedLabel(
                            text = "PERÍODO • ${state.periodFilter.type.labelPt.uppercase()}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                            autoSize = true,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        DebossedWellBox(
                            cornerRadius = 12.dp,
                            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = {
                                        monthSlideDirection = -1
                                        onShiftMonth(-1)
                                    },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("home_prev_month_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                        contentDescription = "Mês anterior",
                                        tint = colors.steelHighlight,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                AnimatedContent(
                                    targetState = activeMonthLabel,
                                    transitionSpec = {
                                        val dir = monthSlideDirection
                                        (fadeIn(tween(240)) + slideInHorizontally(tween(240)) { dir * it / 2 }) togetherWith
                                            (fadeOut(tween(160)) + slideOutHorizontally(tween(200)) { -dir * it / 2 })
                                    },
                                    label = "home_month_label_transition"
                                ) { label ->
                                    EngravedText(
                                        text = label,
                                        style = MaterialTheme.typography.labelMedium,
                                        tone = FinancialTone.NEUTRAL
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        monthSlideDirection = 1
                                        onShiftMonth(1)
                                    },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("home_next_month_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = "Próximo mês",
                                        tint = colors.steelHighlight,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    CategoryExpenseHorizontalBarChart(
                        items = summary.expensesByCategory,
                        periodKey = "${state.periodFilter.type.name}:$activeMonthKey",
                        onBarClick = { category -> selectedCategoryForDetail = category }
                    )
                }
            }

            // Primary Metallic CTA into the Painel Financeiro (Carbon-Fiber Workspace)
            MetallicButton(
                text = "ACESSAR PAINEL FINANCEIRO",
                icon = Icons.AutoMirrored.Filled.ArrowForward,
                tone = FinancialTone.POSITIVE,
                onClick = onEnterDashboard,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("enter_dashboard_button")
            )

            Spacer(modifier = Modifier.height(16.dp))
        }

        // Detailed Expense Class Inspection Box opened upon tapping any horizontal bar
        selectedCategoryForDetail?.let { categoryItem ->
            val categoryExpenses = remember(categoryItem.categoryId, state.transactions, state.periodFilter) {
                FinancialRulesEngine.getExpensesForCategoryInPeriod(
                    transactions = state.transactions,
                    categoryId = categoryItem.categoryId,
                    filter = state.periodFilter
                )
            }
            CategoryExpensesDetailDialog(
                category = categoryItem,
                periodLabel = state.periodFilter.type.labelPt,
                expenses = categoryExpenses,
                accounts = state.accounts,
                onDismiss = { selectedCategoryForDetail = null }
            )
        }
    }
}

@Composable
private fun DiagnosticPillarBox(
    pillar: HealthPillarInsight,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    val (tone, accent) = when {
        pillar.isPositive -> FinancialTone.POSITIVE to SteelAccent.EMERALD
        pillar.isWarning -> FinancialTone.WARNING to SteelAccent.AMBER
        else -> FinancialTone.NEGATIVE to SteelAccent.CRIMSON
    }

    DebossedWellBox(
        modifier = modifier,
        cornerRadius = 13.dp,
        accent = accent,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
    ) {
        EngravedLabel(
            text = pillar.title,
            style = MaterialTheme.typography.labelSmall,
            color = colors.textMuted,
            autoSize = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(5.dp))
        AnimatedEngravedValue(
            text = pillar.metricValue,
            style = NumericCompactStyle,
            tone = tone,
            textAlign = TextAlign.End,
            autoSize = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(3.dp))
        EngravedLabel(
            text = pillar.statusLabel,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            textAlign = TextAlign.End,
            autoSize = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
