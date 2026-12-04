package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.MonthlyControlSnapshot
import com.example.domain.model.PeriodDivergenceReport
import com.example.domain.model.PeriodStatus
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import java.util.Calendar

private val fullMonthNamesPt = listOf(
    "", "Janeiro", "Fevereiro", "Março", "Abril", "Maio", "Junho",
    "Julho", "Agosto", "Setembro", "Outubro", "Novembro", "Dezembro"
)

private val shortMonthNamesPt = listOf(
    "", "Jan", "Fev", "Mar", "Abr", "Mai", "Jun",
    "Jul", "Ago", "Set", "Out", "Nov", "Dez"
)

@Composable
fun CompetenceSelectorPlate(
    year: Int,
    monthOneBased: Int,
    periodStatus: PeriodStatus,
    isPartialCurrentMonth: Boolean,
    onPrevMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onSelectMonthYear: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
    titlePrefix: String = "COMPETÊNCIA MENSAL"
) {
    val colors = LocalVexFinColors.current
    val haptic = LocalHapticFeedback.current
    var showPicker by remember { mutableStateOf(false) }

    val monthName = fullMonthNamesPt.getOrElse(monthOneBased.coerceIn(1, 12)) { monthOneBased.toString() }
    val statusBadge = when (periodStatus) {
        PeriodStatus.OPEN -> Triple("ABERTO", colors.incomeGreenDim, colors.incomeGreen)
        PeriodStatus.RECONCILED -> Triple("CONCILIADO", colors.telemetryCyan.copy(alpha = 0.22f), colors.telemetryCyan)
        PeriodStatus.CLOSED -> Triple("FECHADO", colors.warningAmberDim, colors.warningAmber)
    }
    val animatedBadgeBg by animateColorAsState(
        targetValue = statusBadge.second,
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "competence_badge_bg"
    )
    val animatedBadgeText by animateColorAsState(
        targetValue = statusBadge.third,
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "competence_badge_fg"
    )

    val badgeShape = symmetricalChamferShape(5.dp)
    val pickerBtnShape = symmetricalChamferShape(7.dp)

    val plateContent: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            EngravedLabel(
                text = titlePrefix,
                style = MaterialTheme.typography.labelSmall,
                color = colors.telemetryCyan
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isPartialCurrentMonth) {
                    Box(
                        modifier = Modifier
                            .clip(badgeShape)
                            .background(colors.warningAmberDim)
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                            .testTag("ongoing_month_badge")
                    ) {
                        EngravedLabel(
                            text = "EM ANDAMENTO",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.warningAmber,
                            autoSize = true
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(badgeShape)
                        .background(animatedBadgeBg)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                        .testTag("competence_status_badge")
                ) {
                    EngravedLabel(
                        text = statusBadge.first,
                        style = MaterialTheme.typography.labelSmall,
                        color = animatedBadgeText,
                        autoSize = true
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        val stepperContent: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onPrevMonth()
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("competence_prev_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = "Mês anterior",
                        tint = colors.steelHighlight
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(pickerBtnShape)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showPicker = true
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .testTag("competence_picker_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.CalendarMonth,
                        contentDescription = "Selecionar mês e ano",
                        tint = colors.telemetryCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    val targetPeriodKey = year * 12 + monthOneBased
                    AnimatedContent(
                        targetState = targetPeriodKey to "$monthName / $year",
                        transitionSpec = {
                            val forward = targetState.first >= initialState.first
                            val enter = slideInHorizontally(
                                animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing)
                            ) { fullWidth -> if (forward) fullWidth / 2 else -fullWidth / 2 } +
                                fadeIn(tween(durationMillis = 360, easing = FastOutSlowInEasing))
                            val exit = slideOutHorizontally(
                                animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing)
                            ) { fullWidth -> if (forward) -fullWidth / 2 else fullWidth / 2 } +
                                fadeOut(tween(durationMillis = 300, easing = FastOutSlowInEasing))
                            enter togetherWith exit
                        },
                        label = "competence_month_slide"
                    ) { (_, labelText) ->
                        EngravedText(
                            text = labelText,
                            style = MaterialTheme.typography.titleMedium,
                            tone = FinancialTone.TELEMETRY,
                            glowEnabled = true
                        )
                    }
                }

                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onNextMonth()
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("competence_next_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Próximo mês",
                        tint = colors.steelHighlight
                    )
                }
            }
        }

        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 7.dp,
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
            content = stepperContent
        )
    }

    MetallicSteelCard(
        modifier = modifier.testTag("competence_selector_plate"),
        cornerRadius = 10.dp,
        specularTriggerKey = year * 12 + monthOneBased,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        content = plateContent
    )

    if (showPicker) {
        MonthYearPickerDialog(
            initialYear = year,
            initialMonthOneBased = monthOneBased,
            onDismiss = { showPicker = false },
            onSelect = { selectedYear, selectedMonth ->
                showPicker = false
                onSelectMonthYear(selectedYear, selectedMonth)
            }
        )
    }
}

/**
 * Single-row compact brushed-steel competence strip (~62dp tall) saving vertical space
 * while keeping month stepping, animated label transitions, status badge, and picker dialog.
 */
@Composable
fun CompactCompetenceStrip(
    year: Int,
    monthOneBased: Int,
    periodStatus: PeriodStatus,
    isPartialCurrentMonth: Boolean,
    onPrevMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onSelectMonthYear: (Int, Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    val haptic = LocalHapticFeedback.current
    var showPicker by remember { mutableStateOf(false) }

    val shortMonth = shortMonthNamesPt.getOrElse(monthOneBased.coerceIn(1, 12)) { monthOneBased.toString() }
    val statusBadge = when (periodStatus) {
        PeriodStatus.OPEN -> Triple("ABERTO", colors.incomeGreenDim, colors.incomeGreen)
        PeriodStatus.RECONCILED -> Triple("CONCILIADO", colors.telemetryCyan.copy(alpha = 0.22f), colors.telemetryCyan)
        PeriodStatus.CLOSED -> Triple("FECHADO", colors.warningAmberDim, colors.warningAmber)
    }
    val animatedBadgeBg by animateColorAsState(
        targetValue = statusBadge.second,
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "compact_competence_badge_bg"
    )
    val animatedBadgeText by animateColorAsState(
        targetValue = statusBadge.third,
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "compact_competence_badge_fg"
    )

    val badgeShape = symmetricalChamferShape(5.dp)
    val pickerBtnShape = symmetricalChamferShape(7.dp)

    MetallicSteelCard(
        modifier = modifier.testTag("competence_selector_plate"),
        cornerRadius = 10.dp,
        specularTriggerKey = year * 12 + monthOneBased,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
    ) {
        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 7.dp,
            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onPrevMonth()
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("competence_prev_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = "Mês anterior",
                        tint = colors.steelHighlight
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(pickerBtnShape)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showPicker = true
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                        .testTag("competence_picker_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.CalendarMonth,
                        contentDescription = "Selecionar mês e ano",
                        tint = colors.telemetryCyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    val targetPeriodKey = year * 12 + monthOneBased
                    AnimatedContent(
                        targetState = targetPeriodKey to "$shortMonth/$year",
                        transitionSpec = {
                            val forward = targetState.first >= initialState.first
                            val enter = slideInHorizontally(
                                animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing)
                            ) { fullWidth -> if (forward) fullWidth / 2 else -fullWidth / 2 } +
                                fadeIn(tween(durationMillis = 320, easing = FastOutSlowInEasing))
                            val exit = slideOutHorizontally(
                                animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing)
                            ) { fullWidth -> if (forward) -fullWidth / 2 else fullWidth / 2 } +
                                fadeOut(tween(durationMillis = 260, easing = FastOutSlowInEasing))
                            enter togetherWith exit
                        },
                        label = "compact_competence_month_slide"
                    ) { (_, labelText) ->
                        EngravedText(
                            text = labelText,
                            style = MaterialTheme.typography.titleSmall,
                            tone = FinancialTone.TELEMETRY,
                            glowEnabled = true
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isPartialCurrentMonth) {
                            Box(
                                modifier = Modifier
                                    .clip(badgeShape)
                                    .background(colors.warningAmberDim)
                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                                    .testTag("ongoing_month_badge")
                            ) {
                                EngravedLabel(
                                    text = "HOJE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.warningAmber,
                                    autoSize = true
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clip(badgeShape)
                                .background(animatedBadgeBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                .testTag("competence_status_badge")
                        ) {
                            EngravedLabel(
                                text = statusBadge.first,
                                style = MaterialTheme.typography.labelSmall,
                                color = animatedBadgeText,
                                autoSize = true
                            )
                        }
                    }
                }

                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onNextMonth()
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("competence_next_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Próximo mês",
                        tint = colors.steelHighlight
                    )
                }
            }
        }
    }

    if (showPicker) {
        MonthYearPickerDialog(
            initialYear = year,
            initialMonthOneBased = monthOneBased,
            onDismiss = { showPicker = false },
            onSelect = { selectedYear, selectedMonth ->
                showPicker = false
                onSelectMonthYear(selectedYear, selectedMonth)
            }
        )
    }
}

/**
 * Chamfered metallic pager indicator capsules for horizontal steel carousels.
 */
@Composable
fun SteelPagerIndicatorRow(
    pageCount: Int,
    currentPage: Int,
    onSelectPage: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (pageCount <= 1) return
    val colors = LocalVexFinColors.current
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (index in 0 until pageCount) {
            val active = index == currentPage
            val indicatorWidth by animateDpAsState(
                targetValue = if (active) 22.dp else 8.dp,
                animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
                label = "steel_pager_dot_w"
            )
            val indicatorColor by animateColorAsState(
                targetValue = if (active) colors.telemetryCyan else colors.steelMid,
                animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
                label = "steel_pager_dot_color"
            )
            Box(
                modifier = Modifier
                    .height(6.dp)
                    .width(indicatorWidth)
                    .clip(symmetricalChamferShape(3.dp))
                    .background(indicatorColor)
                    .then(
                        if (onSelectPage != null) {
                            Modifier.clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectPage(index)
                            }
                        } else {
                            Modifier
                        }
                    )
            )
        }
    }
}

@Composable
fun MonthYearPickerDialog(
    initialYear: Int,
    initialMonthOneBased: Int,
    onDismiss: () -> Unit,
    onSelect: (Int, Int) -> Unit
) {
    val colors = LocalVexFinColors.current
    var pickerYear by remember(initialYear) { mutableIntStateOf(initialYear) }
    val nowCal = remember { Calendar.getInstance() }
    val currentYear = nowCal.get(Calendar.YEAR)
    val currentMonth = nowCal.get(Calendar.MONTH) + 1

    VexFinUnifiedDialogShell(
        title = "Selecionar Mês e Ano",
        subtitle = "CONTROLE MENSAL & PLANEJAMENTO",
        icon = Icons.Default.CalendarMonth,
        accent = SteelAccent.CYAN,
        onDismiss = onDismiss,
        closeContentDescription = "Fechar seletor",
        modifier = Modifier.testTag("month_picker_dialog"),
        footerContent = {
            MetallicButton(
                text = "Mês Atual",
                tone = FinancialTone.TELEMETRY,
                onClick = { onSelect(currentYear, currentMonth) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("month_picker_current_btn")
            )
            MetallicButton(
                text = "Cancelar",
                tone = FinancialTone.NEUTRAL,
                onClick = onDismiss,
                modifier = Modifier.weight(1f)
            )
        }
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {

            // Year Stepper
            DebossedWellBox(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 12.dp,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { pickerYear = (pickerYear - 1).coerceAtLeast(1990) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("month_picker_prev_year")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            contentDescription = "Ano anterior",
                            tint = colors.steelHighlight
                        )
                    }
                    EngravedText(
                        text = pickerYear.toString(),
                        style = MaterialTheme.typography.headlineSmall,
                        tone = FinancialTone.TELEMETRY,
                        glowEnabled = true
                    )
                    IconButton(
                        onClick = { pickerYear = (pickerYear + 1).coerceAtMost(2100) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("month_picker_next_year")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "Próximo ano",
                            tint = colors.steelHighlight
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Quick year presets (past / current / future planning)
            val quickYears = remember(pickerYear, currentYear) {
                listOf(currentYear - 1, currentYear, currentYear + 1, pickerYear)
                    .distinct()
                    .sorted()
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                quickYears.forEach { y ->
                    MetallicFilterChip(
                        label = y.toString(),
                        selected = pickerYear == y,
                        accentColor = colors.telemetryCyan,
                        onClick = { pickerYear = y },
                        modifier = Modifier.testTag("month_picker_year_chip_$y")
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 12-Month Grid (3 columns x 4 rows)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (rowIdx in 0 until 4) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (colIdx in 0 until 3) {
                            val m = rowIdx * 3 + colIdx + 1
                            val isSelected = pickerYear == initialYear && m == initialMonthOneBased
                            val isNowMonth = pickerYear == currentYear && m == currentMonth
                            val accent = when {
                                isSelected -> colors.incomeGreen
                                isNowMonth -> colors.telemetryCyan
                                else -> colors.steelHighlight
                            }
                            MetallicFilterChip(
                                label = shortMonthNamesPt[m] + if (isNowMonth) " •" else "",
                                selected = isSelected,
                                accentColor = accent,
                                onClick = { onSelect(pickerYear, m) },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("month_picker_month_$m")
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PeriodConferenceDialog(
    snapshot: MonthlyControlSnapshot,
    targetStatus: PeriodStatus,
    currentDivergence: PeriodDivergenceReport?,
    onDismiss: () -> Unit,
    onConfirm: (note: String) -> Unit
) {
    val colors = LocalVexFinColors.current
    var note by remember { mutableStateOf("") }
    val isClosing = targetStatus == PeriodStatus.CLOSED
    val actionTitle = if (isClosing) "Conferência de Fechamento" else "Conferência de Conciliação"
    val confirmLabel = if (isClosing) "Confirmar Fechamento" else "Confirmar Conciliação"

    VexFinUnifiedDialogShell(
        title = actionTitle,
        subtitle = "COMPETÊNCIA ${snapshot.periodKey} • ${snapshot.periodLabel.uppercase()}",
        icon = if (isClosing) Icons.Default.Lock else Icons.Default.VerifiedUser,
        accent = if (isClosing) SteelAccent.AMBER else SteelAccent.CYAN,
        onDismiss = onDismiss,
        closeContentDescription = "Cancelar conferência",
        modifier = Modifier.testTag("period_conference_dialog"),
        footerContent = {
            MetallicButton(
                text = "Cancelar",
                tone = FinancialTone.NEUTRAL,
                onClick = onDismiss,
                modifier = Modifier.weight(1f)
            )
            MetallicButton(
                text = confirmLabel,
                icon = if (isClosing) Icons.Default.Lock else Icons.Default.VerifiedUser,
                tone = if (isClosing) FinancialTone.WARNING else FinancialTone.TELEMETRY,
                onClick = { onConfirm(note.trim()) },
                modifier = Modifier
                    .weight(1.3f)
                    .testTag("period_conference_confirm_btn")
            )
        }
    ) {

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (currentDivergence?.hasDivergence == true) {
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 12.dp,
                        accent = SteelAccent.AMBER,
                        contentPadding = PaddingValues(11.dp)
                    ) {
                        EngravedLabel(
                            text = "Divergência detectada em relação ao último snapshot fechado. Um novo snapshot será gravado sem apagar o histórico anterior.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.warningAmber,
                            maxLines = 3
                        )
                    }
                }

                DebossedWellBox(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 13.dp,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    EngravedLabel(
                        text = "RESUMO DO MÊS PARA CONFERÊNCIA",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.telemetryCyan
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    JustifiedKeyValueRow(
                        label = "Receitas Efetivadas",
                        value = CurrencyFormatter.formatCents(snapshot.incomeEffectiveCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.POSITIVE
                    )
                    JustifiedKeyValueRow(
                        label = "Receitas Previstas",
                        value = CurrencyFormatter.formatCents(snapshot.incomePlannedCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.NEUTRAL
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    JustifiedKeyValueRow(
                        label = "Despesas Efetivadas",
                        value = CurrencyFormatter.formatCents(snapshot.expenseEffectiveCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.NEGATIVE
                    )
                    JustifiedKeyValueRow(
                        label = "Despesas Previstas",
                        value = CurrencyFormatter.formatCents(snapshot.expensePlannedCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.NEUTRAL
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    EngravedDivider()
                    Spacer(modifier = Modifier.height(4.dp))
                    JustifiedKeyValueRow(
                        label = "Resultado Efetivo",
                        value = CurrencyFormatter.formatCents(snapshot.netEffectiveCents, showPositiveSign = true),
                        valueStyle = NumericCompactStyle,
                        valueTone = if (snapshot.netEffectiveCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                        glowValue = true
                    )
                    JustifiedKeyValueRow(
                        label = "Resultado Projetado (Projeção)",
                        value = CurrencyFormatter.formatCents(snapshot.netProjectedCents, showPositiveSign = true),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.NEUTRAL
                    )
                }

                DebossedWellBox(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 13.dp,
                    accent = if (snapshot.hasPendingItems) SteelAccent.AMBER else SteelAccent.EMERALD,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    EngravedLabel(
                        text = "PENDÊNCIAS E CONTROLES DO MÊS",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (snapshot.hasPendingItems) colors.warningAmber else colors.incomeGreen
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    JustifiedKeyValueRow(
                        label = "Contas a receber no mês",
                        value = CurrencyFormatter.formatCents(snapshot.receivableInMonthCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = if (snapshot.receivableInMonthCents > 0L) FinancialTone.WARNING else FinancialTone.NEUTRAL
                    )
                    JustifiedKeyValueRow(
                        label = "Contas a pagar no mês",
                        value = CurrencyFormatter.formatCents(snapshot.payableInMonthCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = if (snapshot.payableInMonthCents > 0L) FinancialTone.NEGATIVE else FinancialTone.NEUTRAL
                    )
                    JustifiedKeyValueRow(
                        label = "Reembolsos pendentes do mês",
                        value = CurrencyFormatter.formatCents(snapshot.pendingReimbursementsInMonthCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = if (snapshot.pendingReimbursementsInMonthCents > 0L) FinancialTone.WARNING else FinancialTone.NEUTRAL
                    )
                    JustifiedKeyValueRow(
                        label = "Itens em aberto • Cancelados",
                        value = "${snapshot.openItemsCount} aberto(s) • ${snapshot.cancelledItemsCount} cancelado(s)",
                        valueTone = if (snapshot.openItemsCount > 0) FinancialTone.WARNING else FinancialTone.POSITIVE
                    )
                    if (snapshot.hasPendingItems) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = colors.warningAmber,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            EngravedLabel(
                                text = "Existem pendências neste mês. Você pode fechar para conferência normalmente; o snapshot imutável registrará os valores atuais.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.warningAmber,
                                maxLines = 3
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Observação da conferência (opcional)") },
                    singleLine = false,
                    maxLines = 3,
                    shape = asymmetricChamferShape(8.dp),
                    colors = vexFinMetallicTextFieldColors(colors.telemetryCyan),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("period_conference_note_input")
                )
            }
    }
}

@Composable
fun ReopenPeriodDialog(
    periodKey: String,
    currentStatus: PeriodStatus,
    onDismiss: () -> Unit,
    onConfirm: (reason: String) -> Unit
) {
    val colors = LocalVexFinColors.current
    var reason by remember { mutableStateOf("") }
    val canConfirm = reason.trim().isNotEmpty()

    VexFinUnifiedDialogShell(
        title = "Reabrir Período ${currentStatus.name}",
        subtitle = "AUDITORIA • ${CurrencyFormatter.formatMonthLabel(periodKey).uppercase()} ($periodKey)",
        icon = Icons.Default.LockOpen,
        iconTint = colors.incomeGreen,
        accent = SteelAccent.AMBER,
        onDismiss = onDismiss,
        closeContentDescription = "Cancelar reabertura",
        modifier = Modifier.testTag("reopen_period_dialog"),
        footerContent = {
            MetallicButton(
                text = "Cancelar",
                tone = FinancialTone.NEUTRAL,
                onClick = onDismiss,
                modifier = Modifier.weight(1f)
            )
            MetallicButton(
                text = "Confirmar Reabertura",
                icon = Icons.Default.LockOpen,
                tone = FinancialTone.WARNING,
                enabled = canConfirm,
                onClick = { if (canConfirm) onConfirm(reason.trim()) },
                modifier = Modifier
                    .weight(1.3f)
                    .testTag("period_reopen_confirm_btn")
            )
        }
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {

            DebossedWellBox(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 12.dp,
                accent = SteelAccent.AMBER,
                contentPadding = PaddingValues(12.dp)
            ) {
                EngravedLabel(
                    text = "Os snapshots anteriores permanecerão preservados no histórico de auditoria. Informe o motivo da reabertura para liberar edições diretas nesta competência.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textPrimary,
                    maxLines = 4,
                    textAlign = TextAlign.Start
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedTextField(
                value = reason,
                onValueChange = { reason = it },
                label = { Text("Motivo obrigatório da reabertura") },
                placeholder = { Text("Ex.: Ajuste de lançamento pendente ou fatura revisada") },
                singleLine = false,
                maxLines = 3,
                shape = asymmetricChamferShape(8.dp),
                colors = vexFinMetallicTextFieldColors(colors.warningAmber),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("period_reopen_reason_input")
            )
        }
    }
}
