package com.example.domain.export

import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.model.AdvancedFinancialReport
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.PeriodStatus
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ExportFormat(val extension: String, val mimeType: String, val labelPt: String) {
    PDF("pdf", "application/pdf", "PDF"),
    CSV("csv", "text/csv", "CSV")
}

enum class PdfReportSection(
    val titlePt: String,
    val shortLabelPt: String,
    val fileSlug: String
) {
    DRE(
        titlePt = "DRE Gerencial Simplificada",
        shortLabelPt = "DRE Gerencial",
        fileSlug = "dre"
    ),
    CATEGORIES(
        titlePt = "Receitas e Despesas por Categoria",
        shortLabelPt = "Categorias",
        fileSlug = "categorias"
    ),
    EVOLUTION(
        titlePt = "Evolução Mensal e Anual",
        shortLabelPt = "Evolução",
        fileSlug = "evolucao"
    ),
    BALANCE_HISTORY(
        titlePt = "Evolução Histórica do Saldo",
        shortLabelPt = "Saldo Histórico",
        fileSlug = "saldo_historico"
    ),
    PROJECTED_CASH_FLOW(
        titlePt = "Fluxo de Caixa Projetado",
        shortLabelPt = "Fluxo Projetado",
        fileSlug = "fluxo_projetado"
    ),
    RECURRING(
        titlePt = "Despesas Recorrentes e Fixas/Variáveis",
        shortLabelPt = "Recorrentes",
        fileSlug = "recorrentes"
    ),
    TOP_EXPENSES(
        titlePt = "Maiores Despesas e Gastos Atípicos",
        shortLabelPt = "Maiores Despesas",
        fileSlug = "maiores_despesas"
    ),
    HISTORICAL_INDICATORS(
        titlePt = "Indicadores Financeiros Históricos",
        shortLabelPt = "Indicadores",
        fileSlug = "indicadores"
    ),
    ANNUAL_CONSOLIDATED(
        titlePt = "Relatório Anual Consolidado (Jan–Dez)",
        shortLabelPt = "Anual Consolidado",
        fileSlug = "anual_consolidado"
    ),
    YEAR_COMPARISON(
        titlePt = "Comparativo Flexível entre Anos",
        shortLabelPt = "Comparativo Anos",
        fileSlug = "comparativo_anos"
    ),
    REIMBURSEMENTS_VEHICLES(
        titlePt = "Veículos (WORK/PERSONAL) & Reembolsos",
        shortLabelPt = "Veículos & Reemb.",
        fileSlug = "veiculos_reembolsos"
    )
}

enum class CsvExportDataset(
    val titlePt: String,
    val subtitlePt: String,
    val fileSlug: String
) {
    INCOMES(
        titlePt = "Receitas",
        subtitlePt = "Lançamentos de receita no período e regime ativos",
        fileSlug = "receitas"
    ),
    EXPENSES(
        titlePt = "Despesas",
        subtitlePt = "Lançamentos de despesa no período e regime ativos",
        fileSlug = "despesas"
    ),
    DRE(
        titlePt = "DRE Gerencial",
        subtitlePt = "Demonstrativo separado em Efetivado e Previsto",
        fileSlug = "dre"
    ),
    TRANSACTIONS(
        titlePt = "Movimentações Financeiras",
        subtitlePt = "Receitas, despesas e transferências com rastreio completo",
        fileSlug = "movimentacoes"
    ),
    CATEGORIES(
        titlePt = "Receitas e Despesas por Categoria",
        subtitlePt = "Totais, participação percentual e quantidade por categoria",
        fileSlug = "categorias"
    ),
    MONTHLY_EVOLUTION(
        titlePt = "Evolução Mensal",
        subtitlePt = "Série de 6 ou 12 meses com efetivado, previsto e resultado",
        fileSlug = "evolucao_mensal"
    ),
    CASH_FLOW(
        titlePt = "Fluxo de Caixa",
        subtitlePt = "Evolução histórica do saldo e projeção 30/60/90 dias",
        fileSlug = "fluxo_caixa"
    ),
    RECURRING(
        titlePt = "Despesas Recorrentes",
        subtitlePt = "Resumo fixas vs variáveis e lista de lançamentos recorrentes",
        fileSlug = "recorrentes"
    ),
    TOP_EXPENSES(
        titlePt = "Maiores Despesas",
        subtitlePt = "Ranking individual com marcação transparente de atípicos",
        fileSlug = "maiores_despesas"
    ),
    HISTORICAL_INDICATORS(
        titlePt = "Indicadores Históricos",
        subtitlePt = "Poupança, comprometimento da renda e peso recorrente mês a mês",
        fileSlug = "indicadores_historicos"
    ),
    REIMBURSEMENTS_VEHICLES(
        titlePt = "Veículos, WORK/PERSONAL & Reembolsos",
        subtitlePt = "Custos veiculares, direitos a receber KM/Pedágio e ciclos semanais conciliados",
        fileSlug = "veiculos_reembolsos"
    ),
    ANNUAL_CONSOLIDATED(
        titlePt = "Anual Consolidado (Jan–Dez)",
        subtitlePt = "Grade fixa de 12 meses (janeiro a dezembro), totais, melhor/pior mês e média real",
        fileSlug = "anual_consolidado"
    ),
    YEAR_COMPARISON(
        titlePt = "Comparativo entre Anos",
        subtitlePt = "Comparação flexível entre Ano A e Ano B, mesmo mês e modo YTD",
        fileSlug = "comparativo_anos"
    )
}

data class ReportExportContext(
    val report: AdvancedFinancialReport,
    val accounts: List<AccountEntity>,
    val categories: List<CategoryEntity>,
    val transactions: List<TransactionEntity>,
    val generatedAtMillis: Long = System.currentTimeMillis(),
    val vehicleEvents: List<VehicleEventEntity> = emptyList(),
    val reimbursements: List<ReimbursementEntity> = emptyList(),
    val vehicles: List<VehicleEntity> = emptyList()
) {
    val accountMap: Map<String, AccountEntity> = accounts.associateBy { it.id }
    val categoryMap: Map<String, CategoryEntity> = categories.associateBy { it.id }

    fun formattedPeriodLabel(): String {
        val filter = report.filter
        val (start, end) = filter.period.resolveRange()
        val startStr = CurrencyFormatter.formatShortDate(start)
        val endStr = CurrencyFormatter.formatShortDate(end)
        return when (filter.period.type) {
            PeriodFilterType.MONTHLY -> {
                val monthLabel = CurrencyFormatter.formatMonthLabel(
                    CurrencyFormatter.formatMonthKey(filter.period.referenceMillis)
                )
                "$monthLabel ($startStr a $endStr)"
            }
            PeriodFilterType.ANNUAL -> {
                val year = CurrencyFormatter.formatMonthKey(filter.period.referenceMillis).substringBefore("-")
                "Ano $year ($startStr a $endStr)"
            }
            PeriodFilterType.CUSTOM -> "Personalizado ($startStr a $endStr)"
            else -> "${filter.period.type.labelPt} ($startStr a $endStr)"
        }
    }

    fun formattedFiltersSummary(): String {
        val filter = report.filter
        val parts = buildList {
            filter.accountId?.let { id -> add("Conta: ${accountMap[id]?.name ?: id}") }
            filter.categoryId?.let { id -> add("Categoria: ${categoryMap[id]?.name ?: id}") }
            filter.status?.let { st -> add("Situação: ${ExportFormatting.statusLabelPt(st)}") }
            filter.source?.let { src -> add("Origem: ${ExportFormatting.sourceLabelPt(src)}") }
        }
        return if (parts.isEmpty()) "Sem filtros adicionais (Todas as contas e categorias)" else parts.joinToString(" | ")
    }
}

data class ExportArtifact(
    val file: File,
    val fileName: String,
    val format: ExportFormat,
    val title: String,
    val summaryDetail: String,
    val pageCount: Int = 1,
    val rowCount: Int = 0,
    val sizeBytes: Long = file.length()
)

sealed interface ShareOutcome {
    data object Launched : ShareOutcome
    data class NoCompatibleApp(val message: String) : ShareOutcome
    data class Error(val message: String) : ShareOutcome
}

object ExportFormatting {
    private val ptBrLocale = Locale("pt", "BR")

    fun formatDateTimePtBr(millis: Long): String =
        SimpleDateFormat("dd/MM/yyyy HH:mm", ptBrLocale).format(Date(millis))

    fun formatDatePtBr(millis: Long?): String =
        if (millis == null || millis <= 0L) "" else CurrencyFormatter.formatShortDate(millis)

    fun formatFileTimestamp(millis: Long): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(millis))

    /**
     * Numeric decimal representation for Brazilian CSV spreadsheets WITHOUT currency symbols
     * (e.g. 1234,56 or -450,00) so Excel/LibreOffice recognize them natively as numbers.
     */
    fun formatCsvDecimal(cents: Long): String {
        val negative = cents < 0L
        val absCents = kotlin.math.abs(cents)
        val whole = absCents / 100L
        val frac = absCents % 100L
        val sign = if (negative) "-" else ""
        return String.format(Locale.US, "%s%d,%02d", sign, whole, frac)
    }

    fun formatCsvPercent(value: Float?): String {
        if (value == null || !value.isFinite()) return ""
        return String.format(ptBrLocale, "%.2f", value)
    }

    fun formatPercentDisplay(value: Float?): String {
        if (value == null || !value.isFinite()) return "—"
        return String.format(ptBrLocale, "%.1f%%", value)
    }

    fun formatSignedPercentDisplay(value: Float?): String {
        if (value == null || !value.isFinite()) return "—"
        val prefix = if (value > 0f) "+" else ""
        return "$prefix${String.format(ptBrLocale, "%.1f%%", value)}"
    }

    fun formatFileSize(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(ptBrLocale, "%.1f KB", bytes / 1024.0)
        else -> String.format(ptBrLocale, "%.2f MB", bytes / (1024.0 * 1024.0))
    }

    fun statusLabelPt(status: TransactionStatus): String = when (status) {
        TransactionStatus.PLANNED -> "Previsto"
        TransactionStatus.DUE -> "A vencer / Vencido"
        TransactionStatus.PARTIALLY_SETTLED -> "Parcialmente liquidado"
        TransactionStatus.SETTLED -> "Liquidado"
        TransactionStatus.CANCELLED -> "Cancelado"
    }

    fun reimbursementStatusLabelPt(status: ReimbursementStatus): String = when (status) {
        ReimbursementStatus.PENDING_DUE -> "Pendente (A receber)"
        ReimbursementStatus.REQUESTED -> "Solicitado (A receber)"
        ReimbursementStatus.PARTIALLY_RECEIVED -> "Parcialmente recebido"
        ReimbursementStatus.RECEIVED -> "Recebido"
    }

    fun periodStatusLabelPt(status: PeriodStatus): String = when (status) {
        PeriodStatus.OPEN -> "Aberto"
        PeriodStatus.RECONCILED -> "Conciliado"
        PeriodStatus.CLOSED -> "Fechado"
    }

    fun typeLabelPt(type: TransactionType): String = when (type) {
        TransactionType.INCOME -> "Receita"
        TransactionType.EXPENSE -> "Despesa"
        TransactionType.TRANSFER -> "Transferência Interna"
    }

    fun sourceLabelPt(source: ExternalSourceSystem): String = when (source) {
        ExternalSourceSystem.MANUAL -> "Manual"
        ExternalSourceSystem.AUTOVEX_ADX -> "AUTOVEX ADX"
        ExternalSourceSystem.FUTURE_SYNC -> "Sincronização Externa"
    }

    fun recurrenceLabelPt(recurrence: RecurrenceFrequency): String = when (recurrence) {
        RecurrenceFrequency.NONE -> "Única (Variável)"
        RecurrenceFrequency.WEEKLY -> "Semanal"
        RecurrenceFrequency.MONTHLY -> "Mensal"
        RecurrenceFrequency.ANNUAL -> "Anual"
    }

    fun buildSafeFileName(prefix: String, slug: String, regimeSlug: String, extension: String, timestampMillis: Long): String {
        val cleanSlug = slug.lowercase(Locale.US).replace(Regex("[^a-z0-9_]+"), "_")
        val cleanRegime = regimeSlug.lowercase(Locale.US).replace(Regex("[^a-z0-9_]+"), "_")
        return "${prefix}_${cleanSlug}_${cleanRegime}_${formatFileTimestamp(timestampMillis)}.$extension"
    }
}
