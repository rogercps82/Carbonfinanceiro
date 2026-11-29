package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEntity
import com.example.domain.model.AccountType
import com.example.domain.model.CategoryBreakdownItem
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import com.example.ui.theme.NumericKpiStyle
import com.example.ui.viewmodel.PendingPeriodConflict
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToLong

private fun parseAmountToCents(raw: String): Long {
    val clean = raw.trim().replace("R$", "").replace(" ", "")
        .replace(".", "").replace(",", ".")
    val value = clean.toDoubleOrNull() ?: return 0L
    return (value * 100.0).roundToLong()
}

private fun formatCentsForInput(cents: Long): String {
    if (cents <= 0L) return ""
    val whole = cents / 100L
    val dec = (cents % 100L).toInt()
    return "$whole,${dec.toString().padStart(2, '0')}"
}

private fun parsePtBrDateToMillis(raw: String, fallbackTimeSourceMillis: Long): Long? {
    val sdf = SimpleDateFormat("dd/MM/yyyy", Locale("pt", "BR")).apply { isLenient = false }
    val parsed = runCatching { sdf.parse(raw.trim()) }.getOrNull() ?: return null
    val srcCal = Calendar.getInstance().apply { timeInMillis = fallbackTimeSourceMillis }
    return Calendar.getInstance().apply {
        time = parsed
        set(Calendar.HOUR_OF_DAY, srcCal.get(Calendar.HOUR_OF_DAY))
        set(Calendar.MINUTE, srcCal.get(Calendar.MINUTE))
        set(Calendar.SECOND, srcCal.get(Calendar.SECOND))
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}

@Composable
private fun metallicFieldColors() = vexFinMetallicTextFieldColors()

private val justifiedNumericInputStyle
    get() = NumericCompactStyle.copy(textAlign = TextAlign.End)

@Composable
private fun VexFinMetallicDialogShell(
    title: String,
    titleTone: FinancialTone = FinancialTone.NEUTRAL,
    accent: SteelAccent = SteelAccent.NONE,
    onDismiss: () -> Unit,
    dismissLabel: String = "Cancelar",
    confirmContent: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val colors = LocalVexFinColors.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            MetallicSteelCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp),
                cornerRadius = 18.dp,
                accent = accent,
                contentPadding = PaddingValues(18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    EngravedText(
                        text = title,
                        style = MaterialTheme.typography.headlineMedium,
                        tone = titleTone,
                        autoSize = true,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Fechar diálogo",
                            tint = colors.textSecondary
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                EngravedDivider()
                Spacer(modifier = Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 480.dp)
                ) {
                    content()
                }
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MetallicButton(
                        text = dismissLabel,
                        tone = FinancialTone.NEUTRAL,
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    )
                    if (confirmContent != null) {
                        Box(modifier = Modifier.weight(1f)) {
                            confirmContent()
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NewTransactionDialog(
    initialType: TransactionType,
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onCreateAccountQuick: () -> Unit,
    editingTransaction: TransactionEntity? = null,
    onCreateCategoryInline: ((
        name: String,
        type: TransactionType,
        iconKey: String,
        colorHex: Long,
        onCreated: (CategoryEntity) -> Unit
    ) -> Unit)? = null,
    onOpenManageCategories: ((TransactionType) -> Unit)? = null,
    onSave: (
        title: String,
        notes: String,
        type: TransactionType,
        status: TransactionStatus,
        plannedCents: Long,
        effectiveCents: Long,
        dateMillis: Long,
        categoryId: String,
        accountId: String,
        recurrence: RecurrenceFrequency,
        installments: Int
    ) -> Unit
) {
    val colors = LocalVexFinColors.current
    val isEditing = editingTransaction != null
    val initialDialogType = editingTransaction?.type
        ?.takeIf { it == TransactionType.INCOME || it == TransactionType.EXPENSE }
        ?: if (initialType == TransactionType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE

    var type by remember(editingTransaction?.id) { mutableStateOf(initialDialogType) }
    var title by remember(editingTransaction?.id) { mutableStateOf(editingTransaction?.title.orEmpty()) }
    var amountText by remember(editingTransaction?.id) {
        mutableStateOf(editingTransaction?.let { formatCentsForInput(it.plannedAmountCents) }.orEmpty())
    }
    var partialText by remember(editingTransaction?.id) {
        mutableStateOf(
            if (editingTransaction?.status == TransactionStatus.PARTIALLY_SETTLED) {
                formatCentsForInput(editingTransaction.effectiveAmountCents)
            } else {
                ""
            }
        )
    }
    var dateText by remember(editingTransaction?.id) {
        mutableStateOf(
            CurrencyFormatter.formatShortDate(editingTransaction?.competencyDateMillis ?: System.currentTimeMillis())
        )
    }
    var installmentsText by remember(editingTransaction?.id) {
        mutableStateOf((editingTransaction?.installmentTotal ?: 1).toString())
    }
    var notes by remember(editingTransaction?.id) { mutableStateOf(editingTransaction?.notes.orEmpty()) }
    var status by remember(editingTransaction?.id) {
        mutableStateOf(
            editingTransaction?.status?.takeIf { it != TransactionStatus.CANCELLED }
                ?: TransactionStatus.SETTLED
        )
    }
    var recurrence by remember(editingTransaction?.id) {
        mutableStateOf(editingTransaction?.recurrence ?: RecurrenceFrequency.NONE)
    }
    var formError by remember(editingTransaction?.id) { mutableStateOf<String?>(null) }
    var showQuickCategoryEditor by remember { mutableStateOf(false) }

    val matchingCategories = remember(categories, type, editingTransaction?.id, editingTransaction?.categoryId) {
        categories.filter { cat ->
            cat.type == type && (!cat.isArchived || cat.id == editingTransaction?.categoryId)
        }
    }
    var selectedCategoryId by remember(editingTransaction?.id) {
        mutableStateOf(editingTransaction?.categoryId.orEmpty())
    }
    LaunchedEffect(type, matchingCategories) {
        if (matchingCategories.none { it.id == selectedCategoryId }) {
            selectedCategoryId = matchingCategories.firstOrNull { !it.isArchived }?.id
                ?: matchingCategories.firstOrNull()?.id
                ?: ""
        }
    }

    var selectedAccountId by remember(editingTransaction?.id) {
        mutableStateOf(editingTransaction?.accountId ?: accounts.firstOrNull()?.id.orEmpty())
    }
    LaunchedEffect(accounts) {
        if (accounts.none { it.id == selectedAccountId }) {
            selectedAccountId = accounts.firstOrNull()?.id.orEmpty()
        }
    }

    val titlePrefix = if (isEditing) "Editar" else "Nova"
    val typeLabel = if (type == TransactionType.INCOME) "Receita" else "Despesa"
    val dialogTone = if (type == TransactionType.INCOME) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
    val dialogAccent = if (type == TransactionType.INCOME) SteelAccent.EMERALD else SteelAccent.CRIMSON

    VexFinMetallicDialogShell(
        title = "$titlePrefix $typeLabel",
        titleTone = dialogTone,
        accent = dialogAccent,
        onDismiss = onDismiss,
        confirmContent = if (accounts.isNotEmpty()) {
            {
                MetallicButton(
                    text = if (isEditing) "Atualizar" else "Salvar",
                    tone = dialogTone,
                    onClick = {
                        val fallbackClock = editingTransaction?.competencyDateMillis ?: System.currentTimeMillis()
                        val resolvedDateMillis = parsePtBrDateToMillis(dateText, fallbackClock)
                        if (resolvedDateMillis == null) {
                            formError = "Data inválida. Informe no formato dd/MM/aaaa."
                            return@MetallicButton
                        }
                        val planned = parseAmountToCents(amountText)
                        val effective = when (status) {
                            TransactionStatus.SETTLED -> planned
                            TransactionStatus.PARTIALLY_SETTLED -> parseAmountToCents(partialText)
                            else -> 0L
                        }
                        val inst = if (isEditing) 1 else (installmentsText.toIntOrNull()?.coerceIn(1, 120) ?: 1)
                        onSave(
                            title, notes, type, status, planned, effective, resolvedDateMillis,
                            selectedCategoryId, selectedAccountId, recurrence, inst
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tx_save_button")
                )
            }
        } else null
    ) {
        if (accounts.isEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Para registrar lançamentos com saldo consistente, cadastre primeiro uma conta bancária ou cartão.",
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodyMedium
                )
                MetallicButton(
                    text = "Cadastrar Primeira Conta",
                    tone = FinancialTone.POSITIVE,
                    onClick = {
                        onDismiss()
                        onCreateAccountQuick()
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetallicFilterChip(
                        label = "Receita",
                        selected = type == TransactionType.INCOME,
                        accentColor = colors.incomeGreen,
                        onClick = { type = TransactionType.INCOME },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tx_type_income_chip")
                    )
                    MetallicFilterChip(
                        label = "Despesa",
                        selected = type == TransactionType.EXPENSE,
                        accentColor = colors.expenseRed,
                        onClick = { type = TransactionType.EXPENSE },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tx_type_expense_chip")
                    )
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = {
                        title = it
                        formError = null
                    },
                    label = { Text("Descrição") },
                    singleLine = true,
                    shape = asymmetricChamferShape(8.dp),
                    colors = metallicFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tx_title_input")
                )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = amountText,
                            onValueChange = {
                                amountText = it
                                formError = null
                            },
                            label = { Text("Valor Previsto (R$)") },
                            singleLine = true,
                            textStyle = justifiedNumericInputStyle,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            shape = asymmetricChamferShape(8.dp),
                            colors = metallicFieldColors(),
                            modifier = Modifier
                                .weight(1.1f)
                                .testTag("tx_amount_input")
                        )
                        OutlinedTextField(
                            value = dateText,
                            onValueChange = {
                                dateText = it.take(10)
                                formError = null
                            },
                            label = { Text("Data (dd/MM/aaaa)") },
                            singleLine = true,
                            shape = asymmetricChamferShape(8.dp),
                            colors = metallicFieldColors(),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("tx_date_input")
                        )
                    }

                    EngravedLabel(text = "SITUAÇÃO", style = MaterialTheme.typography.labelSmall)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            TransactionStatus.SETTLED to "Efetivado",
                            TransactionStatus.PLANNED to "Previsto",
                            TransactionStatus.DUE to "A Vencer",
                            TransactionStatus.PARTIALLY_SETTLED to "Parcial"
                        ).forEach { (st, lbl) ->
                            MetallicFilterChip(
                                label = lbl,
                                selected = status == st,
                                onClick = {
                                    status = st
                                    formError = null
                                },
                                modifier = Modifier.testTag("tx_status_${st.name.lowercase()}")
                            )
                        }
                    }

                    if (status == TransactionStatus.PARTIALLY_SETTLED) {
                        OutlinedTextField(
                            value = partialText,
                            onValueChange = {
                                partialText = it
                                formError = null
                            },
                            label = { Text("Valor Já Efetivado (R$)") },
                            singleLine = true,
                            textStyle = justifiedNumericInputStyle,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            shape = asymmetricChamferShape(8.dp),
                            colors = metallicFieldColors(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("tx_partial_amount_input")
                        )
                    }

                    EngravedLabel(text = "CONTA / CARTÃO", style = MaterialTheme.typography.labelSmall)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        accounts.forEach { acc ->
                            MetallicFilterChip(
                                label = acc.name,
                                selected = selectedAccountId == acc.id,
                                accentColor = colors.telemetryCyan,
                                onClick = { selectedAccountId = acc.id }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        EngravedLabel(text = "CATEGORIA", style = MaterialTheme.typography.labelSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (onCreateCategoryInline != null) {
                                MetallicFilterChip(
                                    label = "+ Nova",
                                    selected = false,
                                    accentColor = colors.incomeGreen,
                                    onClick = { showQuickCategoryEditor = true },
                                    modifier = Modifier.testTag("tx_quick_new_category_button")
                                )
                            }
                            if (onOpenManageCategories != null) {
                                MetallicFilterChip(
                                    label = "Gerenciar",
                                    selected = false,
                                    accentColor = colors.telemetryCyan,
                                    onClick = { onOpenManageCategories(type) },
                                    modifier = Modifier.testTag("tx_manage_categories_button")
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        matchingCategories.forEach { cat ->
                            val label = if (cat.isArchived) "${cat.name} (Arq.)" else cat.name
                            MetallicFilterChip(
                                label = label,
                                selected = selectedCategoryId == cat.id,
                                accentColor = Color(cat.colorHex),
                                onClick = { selectedCategoryId = cat.id },
                                modifier = Modifier.testTag("tx_cat_chip_${cat.id.take(14)}")
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!isEditing) {
                            OutlinedTextField(
                                value = installmentsText,
                                onValueChange = { installmentsText = it.filter { ch -> ch.isDigit() }.take(3) },
                                label = { Text("Parcelas") },
                                singleLine = true,
                                textStyle = justifiedNumericInputStyle,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                shape = asymmetricChamferShape(8.dp),
                                colors = metallicFieldColors(),
                                modifier = Modifier.weight(1f)
                            )
                        } else if ((editingTransaction?.installmentTotal ?: 1) > 1) {
                            DebossedWellBox(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(top = 8.dp),
                                cornerRadius = 10.dp,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                            ) {
                                EngravedLabel(
                                    text = "Parcela ${editingTransaction!!.installmentIndex}/${editingTransaction.installmentTotal}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.telemetryCyan
                                )
                            }
                        }
                        MetallicFilterChip(
                            label = if (recurrence == RecurrenceFrequency.MONTHLY) "Recorrente: Mensal" else "Único",
                            selected = recurrence == RecurrenceFrequency.MONTHLY,
                            accentColor = colors.telemetryCyan,
                            onClick = {
                                recurrence = if (recurrence == RecurrenceFrequency.NONE) {
                                    RecurrenceFrequency.MONTHLY
                                } else {
                                    RecurrenceFrequency.NONE
                                }
                            },
                            modifier = Modifier
                                .weight(1.4f)
                                .padding(top = 8.dp)
                        )
                    }

                    OutlinedTextField(
                        value = notes,
                        onValueChange = { notes = it },
                        label = { Text("Observações (opcional)") },
                        singleLine = true,
                        shape = asymmetricChamferShape(8.dp),
                        colors = metallicFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (!formError.isNullOrBlank()) {
                        EngravedLabel(
                            text = formError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.expenseRedBright,
                            maxLines = 3
                        )
                    }
                }
            }
        }

    if (showQuickCategoryEditor && onCreateCategoryInline != null) {
        CategoryEditorDialog(
            initialType = type,
            editingCategory = null,
            existingCategories = categories,
            onDismiss = { showQuickCategoryEditor = false },
            onConfirm = { catName, catType, iconKey, colorHex ->
                onCreateCategoryInline(catName, catType, iconKey, colorHex) { created ->
                    type = created.type
                    selectedCategoryId = created.id
                }
                showQuickCategoryEditor = false
            }
        )
    }
}

@Composable
fun NewAccountDialog(
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        institution: String,
        type: AccountType,
        initialBalanceCents: Long,
        creditLimitCents: Long,
        closingDay: Int?,
        dueDay: Int?,
        lastFourDigits: String
    ) -> Unit
) {
    val colors = LocalVexFinColors.current
    var name by remember { mutableStateOf("") }
    var institution by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(AccountType.CHECKING) }
    var balanceText by remember { mutableStateOf("0,00") }
    var limitText by remember { mutableStateOf("5000,00") }
    var closingText by remember { mutableStateOf("25") }
    var dueText by remember { mutableStateOf("5") }
    var digits by remember { mutableStateOf("") }

    VexFinMetallicDialogShell(
        title = "Nova Conta / Cartão",
        accent = SteelAccent.CYAN,
        onDismiss = onDismiss,
        confirmContent = {
            MetallicButton(
                text = "Cadastrar",
                tone = FinancialTone.POSITIVE,
                onClick = {
                    onSave(
                        name,
                        institution,
                        type,
                        parseAmountToCents(balanceText),
                        parseAmountToCents(limitText),
                        closingText.toIntOrNull()?.coerceIn(1, 31),
                        dueText.toIntOrNull()?.coerceIn(1, 31),
                        digits
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("account_save_button")
            )
        }
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    AccountType.CHECKING to "Conta Corrente",
                    AccountType.SAVINGS to "Poupança",
                    AccountType.INVESTMENT to "Investimento",
                    AccountType.CREDIT_CARD to "Cartão Crédito",
                    AccountType.CASH to "Carteira"
                ).forEach { (accType, label) ->
                    MetallicFilterChip(
                        label = label,
                        selected = type == accType,
                        accentColor = colors.telemetryCyan,
                        onClick = { type = accType }
                    )
                }
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Nome da Conta ou Cartão") },
                singleLine = true,
                shape = asymmetricChamferShape(8.dp),
                colors = metallicFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("account_name_input")
            )
            OutlinedTextField(
                value = institution,
                onValueChange = { institution = it },
                label = { Text("Instituição") },
                singleLine = true,
                shape = asymmetricChamferShape(8.dp),
                colors = metallicFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            if (type == AccountType.CREDIT_CARD) {
                OutlinedTextField(
                    value = limitText,
                    onValueChange = { limitText = it },
                    label = { Text("Limite Total (R$)") },
                    textStyle = justifiedNumericInputStyle,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    shape = asymmetricChamferShape(8.dp),
                    colors = metallicFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = closingText,
                        onValueChange = { closingText = it.filter { c -> c.isDigit() }.take(2) },
                        label = { Text("Fechamento") },
                        textStyle = justifiedNumericInputStyle,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        shape = asymmetricChamferShape(8.dp),
                        colors = metallicFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = dueText,
                        onValueChange = { dueText = it.filter { c -> c.isDigit() }.take(2) },
                        label = { Text("Vencimento") },
                        textStyle = justifiedNumericInputStyle,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        shape = asymmetricChamferShape(8.dp),
                        colors = metallicFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                OutlinedTextField(
                    value = balanceText,
                    onValueChange = { balanceText = it },
                    label = { Text("Saldo Inicial (R$)") },
                    textStyle = justifiedNumericInputStyle,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    shape = asymmetricChamferShape(8.dp),
                    colors = metallicFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            OutlinedTextField(
                value = digits,
                onValueChange = { digits = it.filter { c -> c.isDigit() }.take(4) },
                label = { Text("Últimos 4 dígitos (opcional)") },
                textStyle = justifiedNumericInputStyle,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                shape = asymmetricChamferShape(8.dp),
                colors = metallicFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun TransferDialog(
    accounts: List<AccountEntity>,
    onDismiss: () -> Unit,
    onTransfer: (fromId: String, toId: String, amountCents: Long, description: String) -> Unit
) {
    val colors = LocalVexFinColors.current
    val bankAccounts = remember(accounts) { accounts.filter { it.type != AccountType.CREDIT_CARD } }
    var fromId by remember { mutableStateOf(bankAccounts.firstOrNull()?.id.orEmpty()) }
    var toId by remember { mutableStateOf(bankAccounts.getOrNull(1)?.id ?: bankAccounts.firstOrNull()?.id.orEmpty()) }
    LaunchedEffect(bankAccounts) {
        if (bankAccounts.none { it.id == fromId }) {
            fromId = bankAccounts.firstOrNull()?.id.orEmpty()
        }
        if (bankAccounts.none { it.id == toId } || (bankAccounts.size >= 2 && toId == fromId)) {
            toId = bankAccounts.firstOrNull { it.id != fromId }?.id
                ?: bankAccounts.firstOrNull()?.id.orEmpty()
        }
    }
    var amountText by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("Transferência entre contas") }

    VexFinMetallicDialogShell(
        title = "Transferência Interna",
        accent = SteelAccent.CYAN,
        onDismiss = onDismiss,
        confirmContent = if (bankAccounts.size >= 2) {
            {
                MetallicButton(
                    text = "Transferir",
                    tone = FinancialTone.TELEMETRY,
                    onClick = { onTransfer(fromId, toId, parseAmountToCents(amountText), description) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        } else null
    ) {
        if (bankAccounts.size < 2) {
            Text(
                "Cadastre pelo menos duas contas bancárias para realizar transferências.",
                color = colors.textSecondary,
                style = MaterialTheme.typography.bodyMedium
            )
        } else {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                EngravedLabel(text = "CONTA DE ORIGEM", style = MaterialTheme.typography.labelSmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    bankAccounts.forEach { acc ->
                        MetallicFilterChip(
                            label = acc.name,
                            selected = fromId == acc.id,
                            accentColor = colors.expenseRed,
                            onClick = { fromId = acc.id }
                        )
                    }
                }
                EngravedLabel(text = "CONTA DE DESTINO", style = MaterialTheme.typography.labelSmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    bankAccounts.forEach { acc ->
                        MetallicFilterChip(
                            label = acc.name,
                            selected = toId == acc.id,
                            accentColor = colors.incomeGreen,
                            onClick = { toId = acc.id }
                        )
                    }
                }
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("Valor (R$)") },
                    textStyle = justifiedNumericInputStyle,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    shape = asymmetricChamferShape(8.dp),
                    colors = metallicFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Descrição") },
                    singleLine = true,
                    shape = asymmetricChamferShape(8.dp),
                    colors = metallicFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
fun NewVehicleDialog(
    onDismiss: () -> Unit,
    onSave: (name: String, plate: String, odometerKm: Double, ratePerKmCents: Long) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var plate by remember { mutableStateOf("") }
    var odoText by remember { mutableStateOf("0") }
    var rateText by remember { mutableStateOf("1,60") }

    VexFinMetallicDialogShell(
        title = "Cadastrar Veículo",
        accent = SteelAccent.CYAN,
        onDismiss = onDismiss,
        confirmContent = {
            MetallicButton(
                text = "Salvar Veículo",
                tone = FinancialTone.TELEMETRY,
                onClick = {
                    onSave(
                        name,
                        plate,
                        odoText.replace(",", ".").toDoubleOrNull() ?: 0.0,
                        parseAmountToCents(rateText)
                    )
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Modelo / Apelido") },
                singleLine = true,
                shape = asymmetricChamferShape(8.dp),
                colors = metallicFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = plate,
                onValueChange = { plate = it.uppercase().take(8) },
                label = { Text("Placa") },
                singleLine = true,
                shape = asymmetricChamferShape(8.dp),
                colors = metallicFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = odoText,
                onValueChange = { odoText = it },
                label = { Text("Hodômetro Atual (km)") },
                textStyle = justifiedNumericInputStyle,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                shape = asymmetricChamferShape(8.dp),
                colors = metallicFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = rateText,
                onValueChange = { rateText = it },
                label = { Text("Taxa Reembolso Trabalho (R$/km)") },
                textStyle = justifiedNumericInputStyle,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                shape = asymmetricChamferShape(8.dp),
                colors = metallicFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun NewVehicleEventDialog(
    vehicles: List<VehicleEntity>,
    accounts: List<AccountEntity>,
    onDismiss: () -> Unit,
    onSave: (
        vehicleId: String,
        costType: VehicleCostType,
        tripMode: TripMode,
        description: String,
        amountCents: Long,
        distanceKm: Double,
        liters: Double,
        tollSource: String?,
        accountId: String?
    ) -> Unit
) {
    val colors = LocalVexFinColors.current
    var vehicleId by remember { mutableStateOf(vehicles.firstOrNull()?.id.orEmpty()) }
    var costType by remember { mutableStateOf(VehicleCostType.FUEL) }
    var tripMode by remember { mutableStateOf(TripMode.PERSONAL) }
    var description by remember { mutableStateOf("") }
    var amountText by remember { mutableStateOf("") }
    var kmText by remember { mutableStateOf("") }
    var litersText by remember { mutableStateOf("") }
    var tollSource by remember { mutableStateOf("Sem Parar") }
    var accountId by remember { mutableStateOf(accounts.firstOrNull()?.id) }

    LaunchedEffect(vehicles) {
        if (vehicles.none { it.id == vehicleId }) {
            vehicleId = vehicles.firstOrNull()?.id.orEmpty()
        }
    }
    LaunchedEffect(accounts) {
        if (accountId != null && accounts.none { it.id == accountId }) {
            accountId = accounts.firstOrNull()?.id
        } else if (accountId == null && accounts.isNotEmpty()) {
            accountId = accounts.firstOrNull()?.id
        }
    }

    VexFinMetallicDialogShell(
        title = "Novo Evento Veicular",
        accent = SteelAccent.CYAN,
        onDismiss = onDismiss,
        confirmContent = if (vehicles.isNotEmpty()) {
            {
                MetallicButton(
                    text = "Registrar",
                    tone = FinancialTone.TELEMETRY,
                    onClick = {
                        onSave(
                            vehicleId,
                            costType,
                            tripMode,
                            description,
                            parseAmountToCents(amountText),
                            kmText.replace(",", ".").toDoubleOrNull() ?: 0.0,
                            litersText.replace(",", ".").toDoubleOrNull() ?: 0.0,
                            if (costType == VehicleCostType.TOLL) tollSource else null,
                            accountId
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        } else null
    ) {
        if (vehicles.isEmpty()) {
            Text(
                "Cadastre primeiro um veículo para registrar eventos e custos veiculares.",
                color = colors.textSecondary,
                style = MaterialTheme.typography.bodyMedium
            )
        } else {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (vehicles.size > 1) {
                EngravedLabel(text = "VEÍCULO", style = MaterialTheme.typography.labelSmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    vehicles.forEach { veh ->
                        MetallicFilterChip(
                            label = veh.name,
                            selected = vehicleId == veh.id,
                            accentColor = colors.telemetryCyan,
                            onClick = { vehicleId = veh.id }
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    VehicleCostType.FUEL to "Abastecimento",
                    VehicleCostType.MAINTENANCE to "Manutenção",
                    VehicleCostType.TOLL to "Pedágio",
                    VehicleCostType.TRIP to "Viagem",
                    VehicleCostType.OPERATIONAL to "Operacional"
                ).forEach { (ct, lbl) ->
                    MetallicFilterChip(
                        label = lbl,
                        selected = costType == ct,
                        accentColor = colors.telemetryCyan,
                        onClick = { costType = ct }
                    )
                }
            }

            EngravedLabel(text = "MODO DE DESLOCAMENTO", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetallicFilterChip(
                    label = "Pessoal",
                    selected = tripMode == TripMode.PERSONAL,
                    accentColor = colors.steelHighlight,
                    onClick = { tripMode = TripMode.PERSONAL },
                    modifier = Modifier.weight(1f)
                )
                MetallicFilterChip(
                    label = "Trabalho (Reemb.)",
                    selected = tripMode == TripMode.WORK,
                    accentColor = colors.warningAmber,
                    onClick = { tripMode = TripMode.WORK },
                    modifier = Modifier.weight(1f)
                )
            }

            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("Descrição") },
                singleLine = true,
                shape = asymmetricChamferShape(8.dp),
                colors = metallicFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )

            if (costType != VehicleCostType.TRIP) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("Valor (R$)") },
                    textStyle = justifiedNumericInputStyle,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    shape = asymmetricChamferShape(8.dp),
                    colors = metallicFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (costType == VehicleCostType.TRIP || costType == VehicleCostType.FUEL) {
                OutlinedTextField(
                    value = kmText,
                    onValueChange = { kmText = it },
                    label = { Text("Distância (km)") },
                    textStyle = justifiedNumericInputStyle,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    shape = asymmetricChamferShape(8.dp),
                    colors = metallicFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (costType == VehicleCostType.FUEL) {
                OutlinedTextField(
                    value = litersText,
                    onValueChange = { litersText = it },
                    label = { Text("Litros") },
                    textStyle = justifiedNumericInputStyle,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    shape = asymmetricChamferShape(8.dp),
                    colors = metallicFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (costType == VehicleCostType.TOLL) {
                OutlinedTextField(
                    value = tollSource,
                    onValueChange = { tollSource = it },
                    label = { Text("Fonte Original do Pedágio") },
                    singleLine = true,
                    shape = asymmetricChamferShape(8.dp),
                    colors = metallicFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (accounts.isNotEmpty() && costType != VehicleCostType.TRIP) {
                EngravedLabel(text = "CONTA DE DÉBITO", style = MaterialTheme.typography.labelSmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    accounts.forEach { acc ->
                        MetallicFilterChip(
                            label = acc.name,
                            selected = accountId == acc.id,
                            onClick = { accountId = acc.id }
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
fun CustomPeriodDialog(
    onDismiss: () -> Unit,
    onApplyDays: (Int) -> Unit
) {
    val colors = LocalVexFinColors.current
    var daysText by remember { mutableStateOf("45") }

    VexFinMetallicDialogShell(
        title = "Período Personalizado",
        accent = SteelAccent.EMERALD,
        onDismiss = onDismiss,
        confirmContent = {
            MetallicButton(
                text = "Aplicar",
                tone = FinancialTone.POSITIVE,
                onClick = {
                    val days = daysText.toIntOrNull()?.coerceIn(1, 3650) ?: 30
                    onApplyDays(days)
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Defina a janela em dias retroativos para análise consolidada do painel.",
                color = colors.textSecondary,
                style = MaterialTheme.typography.bodyMedium
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(15, 45, 90, 180).forEach { d ->
                    MetallicFilterChip(
                        label = "${d}d",
                        selected = daysText == d.toString(),
                        onClick = { daysText = d.toString() }
                    )
                }
            }
            OutlinedTextField(
                value = daysText,
                onValueChange = { daysText = it.filter { ch -> ch.isDigit() }.take(4) },
                label = { Text("Dias retroativos") },
                textStyle = justifiedNumericInputStyle,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                shape = asymmetricChamferShape(8.dp),
                colors = metallicFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun PeriodConflictResolutionDialog(
    conflict: PendingPeriodConflict,
    onDismiss: () -> Unit
) {
    val colors = LocalVexFinColors.current
    VexFinMetallicDialogShell(
        title = "Conflito em Período Protegido",
        titleTone = FinancialTone.WARNING,
        accent = SteelAccent.AMBER,
        onDismiss = onDismiss,
        dismissLabel = "Manter Protegido",
        confirmContent = {
            MetallicButton(
                text = "Autorizar",
                tone = FinancialTone.WARNING,
                onClick = conflict.onApproveOverride,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("approve_period_override_button")
            )
        }
    ) {
        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 12.dp,
            accent = SteelAccent.AMBER,
            contentPadding = PaddingValues(12.dp)
        ) {
            Text(
                text = conflict.reason,
                color = colors.textPrimary,
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "O VexFin bloqueia sobrescritas silenciosas em períodos fechados ou conciliados. Deseja autorizar manualmente esta alteração e registrar no histórico de auditoria?",
                color = colors.textSecondary,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

/**
 * Floating high-relief darker brushed-steel inspection box opened when tapping any bar
 * in the Expense Classes horizontal bar chart. Shows executive totals and every detailed
 * expense transaction for that category inside recessed premium carbon-fiber cavities.
 */
@Composable
fun CategoryExpensesDetailDialog(
    category: CategoryBreakdownItem,
    periodLabel: String,
    expenses: List<TransactionEntity>,
    accounts: List<AccountEntity>,
    onDismiss: () -> Unit,
    categoryTypeLabel: String = "CLASSE DE DESPESA",
    valueTone: FinancialTone = FinancialTone.NEGATIVE,
    accent: SteelAccent = SteelAccent.CRIMSON,
    usePlannedAmounts: Boolean = false,
    onTransactionClick: ((TransactionEntity) -> Unit)? = null
) {
    val colors = LocalVexFinColors.current
    val accountMap = remember(accounts) { accounts.associateBy { it.id } }
    val categoryColor = Color(category.colorHex)
    val headerAccentColor = if (valueTone == FinancialTone.POSITIVE) colors.incomeGreen else colors.expenseRedBright

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .testTag("category_detail_dialog"),
            contentAlignment = Alignment.Center
        ) {
            MetallicSteelCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 22.dp,
                accent = accent,
                contentPadding = PaddingValues(18.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(categoryColor)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            EngravedLabel(
                                text = "$categoryTypeLabel • ${periodLabel.uppercase()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = headerAccentColor
                            )
                            EngravedText(
                                text = category.categoryName,
                                style = MaterialTheme.typography.headlineMedium,
                                modifier = Modifier.testTag("category_detail_title")
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("category_detail_close_icon")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Fechar detalhes da classe",
                            tint = colors.textSecondary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Executive Category KPIs inside recessed carbon-fiber DebossedWellBoxes
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DebossedWellBox(
                        modifier = Modifier.weight(1.25f),
                        cornerRadius = 13.dp,
                        accent = accent,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                    ) {
                        EngravedLabel(
                            text = "TOTAL DA CLASSE",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                            autoSize = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        JustifiedEngravedCurrency(
                            amountCents = category.amountCents,
                            style = NumericKpiStyle,
                            tone = valueTone,
                            glowEnabled = true
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        JustifiedKeyValueRow(
                            label = "Participação",
                            value = String.format("%.1f%%", category.sharePercent),
                            labelColor = colors.textMuted,
                            valueTone = FinancialTone.NEUTRAL
                        )
                    }

                    DebossedWellBox(
                        modifier = Modifier.weight(1f),
                        cornerRadius = 13.dp,
                        accent = SteelAccent.NONE,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                    ) {
                        EngravedLabel(
                            text = "LANÇAMENTOS",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                            autoSize = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        EngravedText(
                            text = "${expenses.size}",
                            style = NumericKpiStyle,
                            tone = FinancialTone.NEUTRAL,
                            textAlign = TextAlign.End,
                            autoSize = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        JustifiedKeyValueRow(
                            label = if (category.plannedAmountCents != category.effectiveAmountCents) "Prev." else "Efet.",
                            value = CurrencyFormatter.formatCents(
                                if (category.plannedAmountCents != category.effectiveAmountCents) {
                                    category.plannedAmountCents
                                } else {
                                    category.effectiveAmountCents
                                }
                            ),
                            labelColor = colors.textMuted,
                            valueTone = FinancialTone.NEUTRAL
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                EngravedDivider()
                Spacer(modifier = Modifier.height(12.dp))

                EngravedLabel(
                    text = "DESPESAS DETALHADAS",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.steelHighlight
                )
                Spacer(modifier = Modifier.height(8.dp))

                // Scrollable list of detailed expense records inside recessed carbon-fiber wells
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (expenses.isEmpty()) {
                        DebossedWellBox(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 12.dp,
                            contentPadding = PaddingValues(12.dp)
                        ) {
                            EngravedLabel(
                                text = "Nenhuma despesa detalhada encontrada neste período.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                        }
                    } else {
                        expenses.forEach { tx ->
                            val accName = accountMap[tx.accountId]?.name ?: "Conta"
                            val dateMillis = tx.settlementDateMillis ?: tx.dueDateMillis ?: tx.competencyDateMillis
                            val displayAmount = if (usePlannedAmounts) tx.plannedAmountCents else tx.effectiveAmountCents
                            val (statusLabel, statusTone) = when (tx.status) {
                                TransactionStatus.SETTLED -> "Efetivado" to FinancialTone.POSITIVE
                                TransactionStatus.PARTIALLY_SETTLED -> "Parcial" to FinancialTone.WARNING
                                TransactionStatus.DUE -> "A Vencer" to FinancialTone.NEGATIVE
                                TransactionStatus.PLANNED -> "Previsto" to FinancialTone.TELEMETRY
                                TransactionStatus.CANCELLED -> "Cancelado" to FinancialTone.NEUTRAL
                            }

                            val itemModifier = if (onTransactionClick != null) {
                                Modifier
                                    .fillMaxWidth()
                                    .clip(asymmetricChamferShape(10.dp))
                                    .clickable { onTransactionClick(tx) }
                                    .testTag("category_detail_tx_${tx.id}")
                            } else {
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("category_detail_tx_${tx.id}")
                            }

                            DebossedWellBox(
                                modifier = itemModifier,
                                cornerRadius = 12.dp,
                                accent = SteelAccent.NONE,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        val installmentSuffix = if (tx.installmentTotal > 1) {
                                            " (${tx.installmentIndex}/${tx.installmentTotal})"
                                        } else ""
                                        EngravedText(
                                            text = tx.title + installmentSuffix,
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        Spacer(modifier = Modifier.height(3.dp))
                                        EngravedLabel(
                                            text = "$accName • ${CurrencyFormatter.formatShortDate(dateMillis)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textMuted,
                                            autoSize = true
                                        )
                                        if (tx.notes.isNotBlank()) {
                                            Spacer(modifier = Modifier.height(2.dp))
                                            EngravedLabel(
                                                text = tx.notes,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textSecondary,
                                                maxLines = 2
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column(
                                        modifier = Modifier.widthIn(min = 108.dp, max = 148.dp),
                                        horizontalAlignment = Alignment.End
                                    ) {
                                        JustifiedEngravedCurrency(
                                            amountCents = displayAmount,
                                            style = NumericCompactStyle,
                                            tone = valueTone,
                                            glowEnabled = true
                                        )
                                        Spacer(modifier = Modifier.height(3.dp))
                                        EngravedText(
                                            text = statusLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            tone = statusTone,
                                            textAlign = TextAlign.End,
                                            autoSize = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        if (tx.status == TransactionStatus.PARTIALLY_SETTLED) {
                                            EngravedLabel(
                                                text = "Prev.: ${CurrencyFormatter.formatCents(tx.plannedAmountCents)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.textMuted,
                                                textAlign = TextAlign.End,
                                                autoSize = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                MetallicButton(
                    text = "Fechar Detalhes",
                    tone = FinancialTone.NEUTRAL,
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("category_detail_close_button")
                )
            }
        }
    }
}
