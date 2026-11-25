package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocalGasStation
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Pets
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Toll
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Work
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.AuditLogEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.TransactionEntity
import com.example.domain.model.AuditLogFormatter
import com.example.domain.model.CategoryVisualCatalog
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.TransactionType
import com.example.domain.model.labelPt
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle

fun resolveCategoryIcon(iconKey: String): ImageVector = when (iconKey.trim()) {
    "work" -> Icons.Default.Work
    "payments" -> Icons.Default.Payments
    "trending_up" -> Icons.AutoMirrored.Filled.TrendingUp
    "home" -> Icons.Default.Home
    "restaurant" -> Icons.Default.Restaurant
    "shopping_bag" -> Icons.Default.ShoppingBag
    "local_gas_station" -> Icons.Default.LocalGasStation
    "build" -> Icons.Default.Build
    "directions_car" -> Icons.Default.DirectionsCar
    "favorite" -> Icons.Default.Favorite
    "school" -> Icons.Default.School
    "devices" -> Icons.Default.Devices
    "flight" -> Icons.Default.Flight
    "pets" -> Icons.Default.Pets
    "more_horiz" -> Icons.Default.MoreHoriz
    "receipt" -> Icons.AutoMirrored.Filled.ReceiptLong
    "toll" -> Icons.Default.Toll
    "swap_horiz" -> Icons.Default.SwapHoriz
    else -> Icons.Default.Category
}

@Composable
private fun dialogTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = LocalVexFinColors.current.telemetryCyan,
    unfocusedBorderColor = LocalVexFinColors.current.steelLight,
    focusedTextColor = LocalVexFinColors.current.textPrimary,
    unfocusedTextColor = LocalVexFinColors.current.textPrimary,
    focusedLabelColor = LocalVexFinColors.current.telemetryCyan,
    unfocusedLabelColor = LocalVexFinColors.current.textSecondary,
    cursorColor = LocalVexFinColors.current.telemetryCyan
)

@Composable
fun CategoryEditorDialog(
    initialType: TransactionType,
    editingCategory: CategoryEntity? = null,
    existingCategories: List<CategoryEntity> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: (name: String, type: TransactionType, iconKey: String, colorHex: Long) -> Unit
) {
    val colors = LocalVexFinColors.current
    val resolvedInitialType = editingCategory?.type
        ?: if (initialType == TransactionType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE

    var type by remember(editingCategory?.id, resolvedInitialType) { mutableStateOf(resolvedInitialType) }
    var name by remember(editingCategory?.id) { mutableStateOf(editingCategory?.name.orEmpty()) }
    var iconKey by remember(editingCategory?.id, type) {
        mutableStateOf(editingCategory?.iconKey ?: CategoryVisualCatalog.defaultIconFor(type))
    }
    var colorHex by remember(editingCategory?.id, type) {
        mutableLongStateOf(editingCategory?.colorHex ?: CategoryVisualCatalog.defaultColorFor(type))
    }
    var validationError by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .testTag("category_editor_dialog"),
            contentAlignment = Alignment.Center
        ) {
            MetallicSteelCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 22.dp,
                accent = if (type == TransactionType.INCOME) SteelAccent.EMERALD else SteelAccent.CRIMSON,
                contentPadding = PaddingValues(18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        EngravedLabel(
                            text = if (editingCategory == null) "NOVA CATEGORIA PERSONALIZADA" else "EDITAR CATEGORIA",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan
                        )
                        EngravedText(
                            text = if (editingCategory == null) "Cadastrar Categoria" else editingCategory.name,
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
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (editingCategory == null) {
                        EngravedLabel(text = "TIPO DE LANÇAMENTO", style = MaterialTheme.typography.labelSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MetallicFilterChip(
                                label = "Despesa",
                                selected = type == TransactionType.EXPENSE,
                                accentColor = colors.expenseRed,
                                onClick = {
                                    type = TransactionType.EXPENSE
                                    validationError = null
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("cat_type_expense")
                            )
                            MetallicFilterChip(
                                label = "Receita",
                                selected = type == TransactionType.INCOME,
                                accentColor = colors.incomeGreen,
                                onClick = {
                                    type = TransactionType.INCOME
                                    validationError = null
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("cat_type_income")
                            )
                        }
                    } else {
                        DebossedWellBox(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 10.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            JustifiedKeyValueRow(
                                label = "Tipo fixo",
                                value = type.labelPt(),
                                valueTone = if (type == TransactionType.INCOME) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
                            )
                        }
                    }

                    OutlinedTextField(
                        value = name,
                        onValueChange = {
                            name = it.take(48)
                            validationError = null
                        },
                        label = { Text("Nome da Categoria") },
                        singleLine = true,
                        colors = dialogTextFieldColors(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("category_name_input")
                    )

                    EngravedLabel(text = "ÍCONE CONTROLADO", style = MaterialTheme.typography.labelSmall)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CategoryVisualCatalog.selectableIcons.forEach { option ->
                            val selected = iconKey == option.key
                            val activeColor = Color(colorHex)
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 64.dp, minHeight = 56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) activeColor.copy(alpha = 0.18f) else colors.carbonBase)
                                    .border(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) activeColor else colors.steelLight,
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .clickable { iconKey = option.key }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = resolveCategoryIcon(option.key),
                                    contentDescription = option.labelPt,
                                    tint = if (selected) activeColor else colors.textSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                EngravedLabel(
                                    text = option.labelPt,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) colors.textPrimary else colors.textMuted
                                )
                            }
                        }
                    }

                    EngravedLabel(text = "COR IDENTIFICADORA", style = MaterialTheme.typography.labelSmall)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CategoryVisualCatalog.selectableColors.forEach { candidateHex ->
                            val selected = colorHex == candidateHex
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable { colorHex = candidateHex }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(if (selected) 32.dp else 26.dp)
                                        .clip(CircleShape)
                                        .background(Color(candidateHex))
                                        .border(
                                            width = if (selected) 2.5.dp else 1.dp,
                                            color = if (selected) colors.textPrimary else colors.steelLight,
                                            shape = CircleShape
                                        )
                                )
                            }
                        }
                    }

                    if (!validationError.isNullOrBlank()) {
                        EngravedLabel(
                            text = validationError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.expenseRedBright,
                            maxLines = 3
                        )
                    }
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
                        text = if (editingCategory == null) "Criar" else "Salvar",
                        tone = if (type == TransactionType.INCOME) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                        onClick = {
                            val trimmed = name.trim()
                            if (trimmed.isBlank()) {
                                validationError = "Informe um nome válido para a categoria."
                                return@MetallicButton
                            }
                            val duplicate = existingCategories.firstOrNull {
                                it.id != editingCategory?.id &&
                                    it.type == type &&
                                    it.name.trim().equals(trimmed, ignoreCase = true)
                            }
                            if (duplicate != null) {
                                validationError = if (duplicate.isArchived) {
                                    "Já existe uma categoria arquivada '$trimmed' para ${type.labelPt()}. Reative-a em Gerenciar Categorias."
                                } else {
                                    "Já existe uma categoria '$trimmed' para ${type.labelPt()}."
                                }
                                return@MetallicButton
                            }
                            onConfirm(trimmed, type, iconKey, colorHex)
                        },
                        modifier = Modifier
                            .weight(1.2f)
                            .testTag("category_save_button")
                    )
                }
            }
        }
    }
}

@Composable
fun ManageCategoriesDialog(
    categories: List<CategoryEntity>,
    transactions: List<TransactionEntity>,
    initialType: TransactionType = TransactionType.EXPENSE,
    onDismiss: () -> Unit,
    onCreateCategory: (name: String, type: TransactionType, iconKey: String, colorHex: Long) -> Unit,
    onRenameCategory: (categoryId: String, newName: String, iconKey: String, colorHex: Long) -> Unit,
    onSetArchived: (categoryId: String, archived: Boolean) -> Unit,
    onDeleteUnused: (categoryId: String) -> Unit
) {
    val colors = LocalVexFinColors.current
    var selectedType by remember(initialType) {
        mutableStateOf(if (initialType == TransactionType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE)
    }
    var showCreateEditor by remember { mutableStateOf(false) }
    var editingCategory by remember { mutableStateOf<CategoryEntity?>(null) }

    val usageCounts = remember(transactions) {
        transactions.groupingBy { it.categoryId }.eachCount()
    }
    val filteredCategories = remember(categories, selectedType) {
        categories
            .filter { it.type == selectedType }
            .sortedWith(compareBy<CategoryEntity> { it.isArchived }.thenBy { !it.isCustom }.thenBy { it.name.lowercase() })
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp)
                .testTag("manage_categories_dialog"),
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
                    Column(modifier = Modifier.weight(1f)) {
                        EngravedLabel(
                            text = "ESTRUTURA & PERSONALIZAÇÃO",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan
                        )
                        EngravedText(
                            text = "Categorias",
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MetallicFilterChip(
                        label = "Despesas",
                        selected = selectedType == TransactionType.EXPENSE,
                        accentColor = colors.expenseRed,
                        onClick = { selectedType = TransactionType.EXPENSE },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("manage_cat_tab_expense")
                    )
                    MetallicFilterChip(
                        label = "Receitas",
                        selected = selectedType == TransactionType.INCOME,
                        accentColor = colors.incomeGreen,
                        onClick = { selectedType = TransactionType.INCOME },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("manage_cat_tab_income")
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                MetallicButton(
                    text = "+ Nova Categoria de ${selectedType.labelPt()}",
                    icon = Icons.Default.Add,
                    tone = if (selectedType == TransactionType.INCOME) FinancialTone.POSITIVE else FinancialTone.TELEMETRY,
                    onClick = { showCreateEditor = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manage_cat_new_button")
                )

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredCategories, key = { it.id }) { cat ->
                        val count = usageCounts[cat.id] ?: 0
                        DebossedWellBox(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 12.dp,
                            contentPadding = PaddingValues(12.dp)
                        ) {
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
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(Color(cat.colorHex).copy(alpha = if (cat.isArchived) 0.12f else 0.22f))
                                    ) {
                                        Icon(
                                            imageVector = resolveCategoryIcon(cat.iconKey),
                                            contentDescription = cat.name,
                                            tint = Color(cat.colorHex).copy(alpha = if (cat.isArchived) 0.55f else 1f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column {
                                        Text(
                                            text = cat.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = if (cat.isArchived) colors.textMuted else colors.textPrimary
                                        )
                                        val metaLabel = buildString {
                                            append(if (cat.isCustom) "Personalizada" else "Estrutural do Sistema")
                                            if (cat.isArchived) append(" • Arquivada")
                                            append(" • $count lanç.")
                                        }
                                        EngravedLabel(
                                            text = metaLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textMuted
                                        )
                                    }
                                }

                                if (cat.isCustom) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(
                                            onClick = { editingCategory = cat },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("cat_edit_${cat.id.take(8)}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Edit,
                                                contentDescription = "Renomear ${cat.name}",
                                                tint = colors.telemetryCyan
                                            )
                                        }
                                        IconButton(
                                            onClick = { onSetArchived(cat.id, !cat.isArchived) },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("cat_archive_${cat.id.take(8)}")
                                        ) {
                                            Icon(
                                                imageVector = if (cat.isArchived) Icons.Default.Restore else Icons.Default.Archive,
                                                contentDescription = if (cat.isArchived) "Reativar ${cat.name}" else "Arquivar ${cat.name}",
                                                tint = if (cat.isArchived) colors.incomeGreen else colors.warningAmber
                                            )
                                        }
                                        if (count == 0) {
                                            IconButton(
                                                onClick = { onDeleteUnused(cat.id) },
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .testTag("cat_delete_${cat.id.take(8)}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.DeleteOutline,
                                                    contentDescription = "Excluir ${cat.name}",
                                                    tint = colors.expenseRedBright
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Lock,
                                        contentDescription = "Categoria estrutural protegida",
                                        tint = colors.textMuted,
                                        modifier = Modifier
                                            .padding(end = 8.dp)
                                            .size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                MetallicButton(
                    text = "Concluir",
                    tone = FinancialTone.NEUTRAL,
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    if (showCreateEditor) {
        CategoryEditorDialog(
            initialType = selectedType,
            editingCategory = null,
            existingCategories = categories,
            onDismiss = { showCreateEditor = false },
            onConfirm = { name, type, iconKey, colorHex ->
                onCreateCategory(name, type, iconKey, colorHex)
                selectedType = type
                showCreateEditor = false
            }
        )
    }

    editingCategory?.let { cat ->
        CategoryEditorDialog(
            initialType = cat.type,
            editingCategory = cat,
            existingCategories = categories,
            onDismiss = { editingCategory = null },
            onConfirm = { newName, _, iconKey, colorHex ->
                onRenameCategory(cat.id, newName, iconKey, colorHex)
                editingCategory = null
            }
        )
    }
}

@Composable
fun DeleteTransactionConfirmDialog(
    transaction: TransactionEntity,
    categoryName: String,
    accountName: String,
    onDismiss: () -> Unit,
    onConfirmCancel: (reason: String) -> Unit
) {
    val colors = LocalVexFinColors.current
    var reason by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .testTag("delete_tx_confirm_dialog"),
            contentAlignment = Alignment.Center
        ) {
            MetallicSteelCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 22.dp,
                accent = SteelAccent.CRIMSON,
                contentPadding = PaddingValues(18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = colors.expenseRedBright,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        EngravedText(
                            text = "Confirmar Exclusão",
                            style = MaterialTheme.typography.titleLarge,
                            tone = FinancialTone.NEGATIVE
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Fechar", tint = colors.textSecondary)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                DebossedWellBox(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 12.dp,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    EngravedText(text = transaction.title, style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    JustifiedKeyValueRow(
                        label = "Valor Previsto",
                        value = CurrencyFormatter.formatCents(transaction.plannedAmountCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = if (transaction.type == TransactionType.INCOME) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
                    )
                    if (transaction.effectiveAmountCents > 0L) {
                        Spacer(modifier = Modifier.height(3.dp))
                        JustifiedKeyValueRow(
                            label = "Valor Efetivado (a estornar)",
                            value = CurrencyFormatter.formatCents(transaction.effectiveAmountCents),
                            valueStyle = NumericCompactStyle,
                            valueTone = FinancialTone.WARNING
                        )
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    JustifiedKeyValueRow(label = "Categoria", value = categoryName)
                    Spacer(modifier = Modifier.height(3.dp))
                    JustifiedKeyValueRow(label = "Conta", value = accountName)
                    Spacer(modifier = Modifier.height(3.dp))
                    JustifiedKeyValueRow(
                        label = "Data",
                        value = CurrencyFormatter.formatShortDate(transaction.competencyDateMillis)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = buildString {
                        append("O lançamento será marcado como CANCELADO (exclusão lógica segura), recalculando saldos e relatórios automaticamente e preservando o histórico de auditoria.")
                        if (transaction.installmentTotal > 1) {
                            append(" Apenas a parcela ${transaction.installmentIndex}/${transaction.installmentTotal} será cancelada.")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )

                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it.take(120) },
                    label = { Text("Motivo do cancelamento (opcional)") },
                    singleLine = true,
                    colors = dialogTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetallicButton(
                        text = "Voltar",
                        tone = FinancialTone.NEUTRAL,
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    )
                    MetallicButton(
                        text = "Excluir Lançamento",
                        icon = Icons.Default.DeleteOutline,
                        tone = FinancialTone.NEGATIVE,
                        onClick = { onConfirmCancel(reason) },
                        modifier = Modifier
                            .weight(1.3f)
                            .testTag("delete_tx_confirm_button")
                    )
                }
            }
        }
    }
}

@Composable
fun ProtectedTransactionDialog(
    transaction: TransactionEntity,
    reason: String,
    onDismiss: () -> Unit,
    onOpenHistory: (() -> Unit)? = null,
    onNavigateToVehicles: (() -> Unit)? = null
) {
    val colors = LocalVexFinColors.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .testTag("protected_tx_dialog"),
            contentAlignment = Alignment.Center
        ) {
            MetallicSteelCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 22.dp,
                accent = SteelAccent.AMBER,
                contentPadding = PaddingValues(18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = colors.warningAmber,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        EngravedText(
                            text = "Registro Protegido",
                            style = MaterialTheme.typography.titleLarge,
                            tone = FinancialTone.WARNING
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Fechar", tint = colors.textSecondary)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                DebossedWellBox(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 12.dp,
                    accent = SteelAccent.AMBER,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    EngravedText(text = transaction.title, style = MaterialTheme.typography.titleSmall)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textPrimary
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onNavigateToVehicles != null) {
                        MetallicButton(
                            text = "Ir para Veículos / Reembolsos",
                            icon = Icons.Default.DirectionsCar,
                            tone = FinancialTone.TELEMETRY,
                            onClick = {
                                onDismiss()
                                onNavigateToVehicles()
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (onOpenHistory != null) {
                            MetallicButton(
                                text = "Ver Histórico",
                                icon = Icons.Default.History,
                                tone = FinancialTone.NEUTRAL,
                                onClick = {
                                    onDismiss()
                                    onOpenHistory()
                                },
                                modifier = Modifier.weight(1f)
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

@Composable
fun TransactionHistoryDialog(
    transaction: TransactionEntity,
    logs: List<AuditLogEntity>,
    onDismiss: () -> Unit
) {
    val colors = LocalVexFinColors.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp)
                .testTag("transaction_history_dialog"),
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
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = null,
                            tint = colors.telemetryCyan,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            EngravedLabel(
                                text = "HISTÓRICO DO LANÇAMENTO",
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

                Spacer(modifier = Modifier.height(10.dp))

                if (logs.isEmpty()) {
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 12.dp,
                        contentPadding = PaddingValues(14.dp)
                    ) {
                        EngravedLabel(
                            text = "Nenhum evento de auditoria registrado especificamente para este lançamento (registro criado antes da trilha detalhada).",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 4
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 140.dp, max = 400.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(logs, key = { it.id }) { log ->
                            val parsed = remember(log.summary) { AuditLogFormatter.parse(log.summary) }
                            val actionTone = when (log.action.uppercase()) {
                                "CREATE" -> colors.incomeGreen
                                "CANCEL", "DELETE" -> colors.expenseRedBright
                                "UPDATE", "EDIT" -> colors.telemetryCyan
                                else -> colors.warningAmber
                            }
                            val actionLabel = when (log.action.uppercase()) {
                                "CREATE" -> "CRIAÇÃO"
                                "UPDATE" -> "EDIÇÃO"
                                "SETTLE" -> "LIQUIDAÇÃO"
                                "PARTIAL_SETTLE" -> "PARCIAL"
                                "CANCEL" -> "EXCLUSÃO LÓGICA"
                                else -> log.action
                            }
                            DebossedWellBox(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 12.dp,
                                contentPadding = PaddingValues(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    EngravedLabel(
                                        text = actionLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = actionTone
                                    )
                                    EngravedLabel(
                                        text = AuditLogFormatter.formatTimestampPtBr(log.timestampMillis),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textMuted
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = parsed.headline,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textPrimary
                                )
                                if (parsed.changes.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    EngravedDivider()
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        parsed.changes.forEach { change ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                EngravedLabel(
                                                    text = change.field,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = colors.textMuted,
                                                    modifier = Modifier.weight(0.9f)
                                                )
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.End,
                                                    modifier = Modifier.weight(1.4f)
                                                ) {
                                                    EngravedLabel(
                                                        text = change.oldValue,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = colors.textSecondary
                                                    )
                                                    Icon(
                                                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                                        contentDescription = "para",
                                                        tint = actionTone,
                                                        modifier = Modifier
                                                            .padding(horizontal = 4.dp)
                                                            .size(12.dp)
                                                    )
                                                    EngravedLabel(
                                                        text = change.newValue,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = colors.textPrimary
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                MetallicButton(
                    text = "Fechar",
                    tone = FinancialTone.NEUTRAL,
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
