package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.TransactionEntity
import com.example.domain.model.AdvancedReportFilter
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import com.example.ui.theme.NumericKpiStyle
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Custom Start Date & End Date dialog for Advanced Reports (preserves historical dates without mutating them).
 */
@Composable
fun ReportDateRangeDialog(
    initialStartMillis: Long,
    initialEndMillis: Long,
    onDismiss: () -> Unit,
    onApply: (startMillis: Long, endMillis: Long) -> Unit
) {
    val colors = LocalVexFinColors.current
    val sdf = remember {
        SimpleDateFormat("dd/MM/yyyy", Locale("pt", "BR")).apply { isLenient = false }
    }
    var startText by remember { mutableStateOf(CurrencyFormatter.formatShortDate(initialStartMillis)) }
    var endText by remember { mutableStateOf(CurrencyFormatter.formatShortDate(initialEndMillis)) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun applyQuickPresetDays(daysBack: Int) {
        val now = System.currentTimeMillis()
        val start = now - (daysBack.toLong() * 24L * 60L * 60L * 1000L)
        startText = CurrencyFormatter.formatShortDate(start)
        endText = CurrencyFormatter.formatShortDate(now)
        errorMessage = null
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .testTag("report_date_range_dialog"),
            contentAlignment = Alignment.Center
        ) {
            MetallicSteelCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 22.dp,
                accent = SteelAccent.CYAN,
                contentPadding = PaddingValues(18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.CalendarMonth,
                            contentDescription = null,
                            tint = colors.telemetryCyan,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        EngravedText(
                            text = "Período Personalizado",
                            style = MaterialTheme.typography.titleLarge
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Fechar", tint = colors.textSecondary)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("30d" to 30, "90d" to 90, "180d" to 180, "365d" to 365).forEach { (label, days) ->
                        MetallicFilterChip(
                            label = label,
                            selected = false,
                            accentColor = colors.telemetryCyan,
                            onClick = { applyQuickPresetDays(days) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                val fieldColors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.telemetryCyan,
                    unfocusedBorderColor = colors.steelHighlight.copy(alpha = 0.4f),
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    focusedLabelColor = colors.telemetryCyan,
                    unfocusedLabelColor = colors.textMuted
                )

                OutlinedTextField(
                    value = startText,
                    onValueChange = { startText = it; errorMessage = null },
                    label = { Text("Data Inicial (dd/MM/aaaa)") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("report_start_date_input")
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = endText,
                    onValueChange = { endText = it; errorMessage = null },
                    label = { Text("Data Final (dd/MM/aaaa)") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("report_end_date_input")
                )

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    EngravedLabel(
                        text = errorMessage!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.expenseRedBright
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetallicButton(
                        text = "Cancelar",
                        tone = FinancialTone.NEUTRAL,
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    )
                    MetallicButton(
                        text = "Aplicar",
                        tone = FinancialTone.TELEMETRY,
                        onClick = {
                            val parsedStart = runCatching { sdf.parse(startText.trim()) }.getOrNull()
                            val parsedEnd = runCatching { sdf.parse(endText.trim()) }.getOrNull()
                            if (parsedStart == null || parsedEnd == null) {
                                errorMessage = "Use o formato válido dd/MM/aaaa (ex.: 01/03/2026)."
                            } else {
                                val startCal = Calendar.getInstance().apply {
                                    time = parsedStart
                                    set(Calendar.HOUR_OF_DAY, 0)
                                    set(Calendar.MINUTE, 0)
                                    set(Calendar.SECOND, 0)
                                    set(Calendar.MILLISECOND, 0)
                                }
                                val endCal = Calendar.getInstance().apply {
                                    time = parsedEnd
                                    set(Calendar.HOUR_OF_DAY, 23)
                                    set(Calendar.MINUTE, 59)
                                    set(Calendar.SECOND, 59)
                                    set(Calendar.MILLISECOND, 999)
                                }
                                if (startCal.timeInMillis > endCal.timeInMillis) {
                                    errorMessage = "A data inicial não pode ser posterior à data final."
                                } else {
                                    onApply(startCal.timeInMillis, endCal.timeInMillis)
                                }
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("report_apply_date_range_button")
                    )
                }
            }
        }
    }
}

/**
 * Advanced multi-dimension filter modal (Account, Category, Transaction Status, Source).
 */
@Composable
fun AdvancedFiltersModal(
    currentFilter: AdvancedReportFilter,
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onApply: (AdvancedReportFilter) -> Unit,
    onReset: () -> Unit
) {
    val colors = LocalVexFinColors.current
    var draft by remember(currentFilter) { mutableStateOf(currentFilter) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp)
                .testTag("advanced_filters_dialog"),
            contentAlignment = Alignment.Center
        ) {
            MetallicSteelCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 22.dp,
                accent = SteelAccent.CYAN,
                contentPadding = PaddingValues(18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.FilterAlt,
                            contentDescription = null,
                            tint = colors.telemetryCyan,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        EngravedText(
                            text = "Filtros Avançados",
                            style = MaterialTheme.typography.titleLarge
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Fechar", tint = colors.textSecondary)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(370.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Account filter
                    EngravedLabel(text = "CONTA", style = MaterialTheme.typography.labelSmall, color = colors.telemetryCyan)
                    ChipFlowWrap(
                        items = listOf(null to "Todas") + accounts.map { it.id to it.name },
                        selectedKey = draft.accountId,
                        onSelect = { draft = draft.copy(accountId = it) }
                    )

                    EngravedDivider()

                    // Category filter
                    EngravedLabel(text = "CATEGORIA", style = MaterialTheme.typography.labelSmall, color = colors.telemetryCyan)
                    ChipFlowWrap(
                        items = listOf(null to "Todas") + categories.filter { it.type != TransactionType.TRANSFER }.map {
                            it.id to if (it.isArchived) "${it.name} (Arq.)" else it.name
                        },
                        selectedKey = draft.categoryId,
                        onSelect = { draft = draft.copy(categoryId = it) }
                    )

                    EngravedDivider()

                    // Status filter
                    EngravedLabel(text = "SITUAÇÃO DO LANÇAMENTO", style = MaterialTheme.typography.labelSmall, color = colors.telemetryCyan)
                    val statusItems = listOf(
                        null to "Todas",
                        TransactionStatus.SETTLED to "Efetivado",
                        TransactionStatus.PARTIALLY_SETTLED to "Parcial",
                        TransactionStatus.DUE to "A Vencer",
                        TransactionStatus.PLANNED to "Previsto"
                    )
                    ChipFlowWrap(
                        items = statusItems,
                        selectedKey = draft.status,
                        onSelect = { draft = draft.copy(status = it) }
                    )

                    EngravedDivider()

                    // Source filter
                    EngravedLabel(text = "ORIGEM", style = MaterialTheme.typography.labelSmall, color = colors.telemetryCyan)
                    val sourceItems = listOf(
                        null to "Todas",
                        ExternalSourceSystem.MANUAL to "Manual",
                        ExternalSourceSystem.AUTOVEX_ADX to "AUTOVEX ADX",
                        ExternalSourceSystem.FUTURE_SYNC to "Sync"
                    )
                    ChipFlowWrap(
                        items = sourceItems,
                        selectedKey = draft.source,
                        onSelect = { draft = draft.copy(source = it) }
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetallicButton(
                        text = "Limpar",
                        tone = FinancialTone.NEUTRAL,
                        onClick = {
                            onReset()
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    MetallicButton(
                        text = "Aplicar Filtros",
                        tone = FinancialTone.TELEMETRY,
                        onClick = {
                            onApply(draft)
                            onDismiss()
                        },
                        modifier = Modifier
                            .weight(1.3f)
                            .testTag("apply_advanced_filters_button")
                    )
                }
            }
        }
    }
}

@Composable
private fun <T> ChipFlowWrap(
    items: List<Pair<T, String>>,
    selectedKey: T,
    onSelect: (T) -> Unit
) {
    val colors = LocalVexFinColors.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.chunked(3).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                rowItems.forEach { (key, label) ->
                    MetallicFilterChip(
                        label = label,
                        selected = selectedKey == key,
                        accentColor = colors.telemetryCyan,
                        onClick = { onSelect(key) },
                        modifier = Modifier.weight(1f)
                    )
                }
                repeat(3 - rowItems.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * Full transaction inspection modal opened when tapping any expense in Top Expenses,
 * Recurring list, or Category Drill-Down. Preserves Competency, Due, and Settlement dates separately.
 */
@Composable
fun ReportTransactionInspectDialog(
    transaction: TransactionEntity,
    categoryName: String,
    accountName: String,
    atypicalReason: String? = null,
    onDismiss: () -> Unit,
    onSettleRemaining: ((TransactionEntity) -> Unit)? = null,
    onEditClick: ((TransactionEntity) -> Unit)? = null,
    onDeleteClick: ((TransactionEntity) -> Unit)? = null,
    onHistoryClick: ((TransactionEntity) -> Unit)? = null
) {
    val colors = LocalVexFinColors.current
    val tone = when (transaction.type) {
        TransactionType.INCOME -> FinancialTone.POSITIVE
        TransactionType.EXPENSE -> FinancialTone.NEGATIVE
        TransactionType.TRANSFER -> FinancialTone.TELEMETRY
    }
    val remaining = (transaction.plannedAmountCents - transaction.effectiveAmountCents).coerceAtLeast(0L)
    val canSettle = remaining > 0L && transaction.status != TransactionStatus.CANCELLED && onSettleRemaining != null

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .testTag("report_tx_inspect_dialog"),
            contentAlignment = Alignment.Center
        ) {
            MetallicSteelCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 22.dp,
                accent = if (transaction.type == TransactionType.INCOME) SteelAccent.EMERALD else SteelAccent.CRIMSON,
                contentPadding = PaddingValues(18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ReceiptLong,
                            contentDescription = null,
                            tint = colors.steelHighlight,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            EngravedLabel(
                                text = "DETALHAMENTO DO LANÇAMENTO",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.telemetryCyan
                            )
                            EngravedText(
                                text = transaction.title,
                                style = MaterialTheme.typography.titleLarge
                            )
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Fechar", tint = colors.textSecondary)
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                DebossedWellBox(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 13.dp,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    JustifiedKeyValueRow(
                        label = "Valor Efetivado",
                        value = CurrencyFormatter.formatCents(transaction.effectiveAmountCents),
                        valueStyle = NumericKpiStyle,
                        valueTone = tone,
                        glowValue = true
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    JustifiedKeyValueRow(
                        label = "Valor Previsto",
                        value = CurrencyFormatter.formatCents(transaction.plannedAmountCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.NEUTRAL
                    )
                }

                if (!atypicalReason.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 12.dp,
                        accent = SteelAccent.AMBER,
                        contentPadding = PaddingValues(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.Top) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = colors.warningAmber,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            EngravedLabel(
                                text = "Gasto Atípico (referência histórica): $atypicalReason",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.warningAmber,
                                maxLines = 3
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                DebossedWellBox(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 13.dp,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    JustifiedKeyValueRow(label = "Categoria", value = categoryName)
                    Spacer(modifier = Modifier.height(4.dp))
                    JustifiedKeyValueRow(label = "Conta", value = accountName)
                    Spacer(modifier = Modifier.height(4.dp))
                    JustifiedKeyValueRow(label = "Situação", value = statusLabelPt(transaction.status))
                    Spacer(modifier = Modifier.height(4.dp))
                    JustifiedKeyValueRow(label = "Competência", value = CurrencyFormatter.formatShortDate(transaction.competencyDateMillis))
                    transaction.dueDateMillis?.let {
                        Spacer(modifier = Modifier.height(4.dp))
                        JustifiedKeyValueRow(label = "Vencimento", value = CurrencyFormatter.formatShortDate(it))
                    }
                    transaction.settlementDateMillis?.let {
                        Spacer(modifier = Modifier.height(4.dp))
                        JustifiedKeyValueRow(label = "Liquidação", value = CurrencyFormatter.formatShortDate(it))
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    JustifiedKeyValueRow(
                        label = "Recorrência",
                        value = when (transaction.recurrence) {
                            RecurrenceFrequency.NONE -> "Não recorrente (Variável)"
                            RecurrenceFrequency.WEEKLY -> "Semanal"
                            RecurrenceFrequency.MONTHLY -> "Mensal"
                            RecurrenceFrequency.ANNUAL -> "Anual"
                        }
                    )
                    if (transaction.installmentTotal > 1) {
                        Spacer(modifier = Modifier.height(4.dp))
                        JustifiedKeyValueRow(
                            label = "Parcela",
                            value = "${transaction.installmentIndex}/${transaction.installmentTotal}"
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    JustifiedKeyValueRow(label = "Origem", value = transaction.externalSource.name)
                    if (transaction.notes.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        EngravedLabel(
                            text = "Obs.: ${transaction.notes}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 3
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onEditClick != null || onHistoryClick != null || onDeleteClick != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (onEditClick != null && transaction.status != TransactionStatus.CANCELLED) {
                                MetallicButton(
                                    text = "Editar",
                                    icon = Icons.Default.Edit,
                                    tone = FinancialTone.TELEMETRY,
                                    onClick = {
                                        onDismiss()
                                        onEditClick(transaction)
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (onHistoryClick != null) {
                                MetallicButton(
                                    text = "Histórico",
                                    icon = Icons.Default.History,
                                    tone = FinancialTone.NEUTRAL,
                                    onClick = {
                                        onDismiss()
                                        onHistoryClick(transaction)
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (onDeleteClick != null && transaction.status != TransactionStatus.CANCELLED) {
                                MetallicButton(
                                    text = "Excluir",
                                    icon = Icons.Default.DeleteOutline,
                                    tone = FinancialTone.NEGATIVE,
                                    onClick = {
                                        onDismiss()
                                        onDeleteClick(transaction)
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (canSettle) {
                            MetallicButton(
                                text = "Efetivar Restante",
                                icon = Icons.Default.CheckCircle,
                                tone = tone,
                                onClick = {
                                    onSettleRemaining?.invoke(transaction)
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1.2f)
                            )
                        }
                        MetallicButton(
                            text = "Fechar",
                            tone = FinancialTone.NEUTRAL,
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

fun statusLabelPt(status: TransactionStatus): String = when (status) {
    TransactionStatus.SETTLED -> "Efetivado"
    TransactionStatus.PARTIALLY_SETTLED -> "Parcial"
    TransactionStatus.DUE -> "A Vencer"
    TransactionStatus.PLANNED -> "Previsto"
    TransactionStatus.CANCELLED -> "Cancelado"
}
