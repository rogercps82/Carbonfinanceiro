package com.example.domain.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CategoryIconOption(
    val key: String,
    val labelPt: String
)

/**
 * Controlled visual identity catalog for VexFin categories.
 * Prevents arbitrary icon keys from breaking UI rendering while preserving compatibility
 * with charts, CSV exports, and PDF vector rendering.
 */
object CategoryVisualCatalog {
    const val OTHER_INCOME_ID = "cat_inc_other"
    const val OTHER_EXPENSE_ID = "cat_exp_other"

    val selectableIcons: List<CategoryIconOption> = listOf(
        CategoryIconOption("category", "Geral"),
        CategoryIconOption("work", "Trabalho"),
        CategoryIconOption("payments", "Pagamentos"),
        CategoryIconOption("trending_up", "Rendimentos"),
        CategoryIconOption("home", "Moradia"),
        CategoryIconOption("restaurant", "Alimentação"),
        CategoryIconOption("shopping_bag", "Compras"),
        CategoryIconOption("local_gas_station", "Combustível"),
        CategoryIconOption("build", "Manutenção"),
        CategoryIconOption("directions_car", "Veículo"),
        CategoryIconOption("favorite", "Saúde"),
        CategoryIconOption("school", "Educação"),
        CategoryIconOption("devices", "Tecnologia"),
        CategoryIconOption("flight", "Viagens"),
        CategoryIconOption("pets", "Pets"),
        CategoryIconOption("more_horiz", "Outro")
    )

    private val structuralOnlyIcons: Set<String> = setOf(
        "receipt",
        "toll",
        "swap_horiz"
    )

    private val allSupportedKeys: Set<String> =
        selectableIcons.map { it.key }.toSet() + structuralOnlyIcons

    val selectableColors: List<Long> = listOf(
        0xFF00E676L, // Income green
        0xFF2EE59DL, // Mint emerald
        0xFF10B981L, // Teal green
        0xFF38BDF8L, // Telemetry cyan
        0xFFA78BFAL, // Violet
        0xFFEC4899L, // Magenta
        0xFFFF4557L, // Expense red
        0xFFFF6B6BL, // Coral red
        0xFFF59E0BL, // Amber
        0xFFFB923CL, // Orange
        0xFFEAB308L, // Gold
        0xFF94A3B8L  // Slate neutral
    )

    fun isSupportedIconKey(key: String): Boolean = key.trim() in allSupportedKeys

    fun isSelectableIconKey(key: String): Boolean = selectableIcons.any { it.key == key.trim() }

    fun normalizeColorHex(colorHex: Long, type: TransactionType): Long =
        if (colorHex in selectableColors) {
            colorHex
        } else if (type == TransactionType.INCOME) {
            0xFF2EE59DL
        } else {
            0xFFFF4557L
        }

    fun defaultIconFor(type: TransactionType): String =
        if (type == TransactionType.INCOME) "payments" else "category"

    fun defaultColorFor(type: TransactionType): Long =
        if (type == TransactionType.INCOME) 0xFF2EE59DL else 0xFFFF6B6BL
}

fun TransactionType.labelPt(): String = when (this) {
    TransactionType.INCOME -> "Receita"
    TransactionType.EXPENSE -> "Despesa"
    TransactionType.TRANSFER -> "Transferência"
}

fun TransactionStatus.labelPt(): String = when (this) {
    TransactionStatus.PLANNED -> "Previsto"
    TransactionStatus.DUE -> "A Vencer"
    TransactionStatus.PARTIALLY_SETTLED -> "Parcial"
    TransactionStatus.SETTLED -> "Efetivado"
    TransactionStatus.CANCELLED -> "Cancelado"
}

fun RecurrenceFrequency.labelPt(): String = when (this) {
    RecurrenceFrequency.NONE -> "Único"
    RecurrenceFrequency.WEEKLY -> "Semanal"
    RecurrenceFrequency.MONTHLY -> "Mensal"
    RecurrenceFrequency.ANNUAL -> "Anual"
}

data class AuditFieldChange(
    val field: String,
    val oldValue: String,
    val newValue: String
)

data class AuditLogDetail(
    val headline: String,
    val changes: List<AuditFieldChange> = emptyList(),
    val isStructuredJson: Boolean = false
)

/**
 * Deterministic, dependency-free JSON encoder/decoder for [com.example.data.local.AuditLogEntity.summary].
 * Preserves 100% backward compatibility with legacy plain-text summary strings.
 */
object AuditLogFormatter {

    private val ptBrDateTime = Locale("pt", "BR")

    fun formatTimestampPtBr(millis: Long): String =
        SimpleDateFormat("dd/MM/yyyy HH:mm", ptBrDateTime).format(Date(millis))

    fun encode(headline: String, changes: List<AuditFieldChange> = emptyList()): String {
        val sb = StringBuilder()
        sb.append("{\"v\":1,\"message\":")
        appendJsonString(sb, headline)
        sb.append(",\"changes\":[")
        changes.forEachIndexed { index, ch ->
            if (index > 0) sb.append(',')
            sb.append("{\"field\":")
            appendJsonString(sb, ch.field)
            sb.append(",\"old\":")
            appendJsonString(sb, ch.oldValue)
            sb.append(",\"new\":")
            appendJsonString(sb, ch.newValue)
            sb.append('}')
        }
        sb.append("]}")
        return sb.toString()
    }

    fun encodePeriodSnapshot(snapshot: PeriodClosingSnapshot): String {
        val statusLabel = when (snapshot.newStatus) {
            PeriodStatus.OPEN -> "Aberto"
            PeriodStatus.RECONCILED -> "Conciliado"
            PeriodStatus.CLOSED -> "Fechado"
        }
        val headline = buildString {
            append("Conferência ${CurrencyFormatter.formatMonthLabel(snapshot.periodKey)} -> $statusLabel | ")
            append("Rec Efet: ${CurrencyFormatter.formatCents(snapshot.effectiveIncomeCents)} | ")
            append("Desp Efet: ${CurrencyFormatter.formatCents(snapshot.effectiveExpenseCents)} | ")
            append("Res Líq: ${CurrencyFormatter.formatCents(snapshot.netEffectiveCents, true)}")
            if (snapshot.openItemsCount > 0) {
                append(" | Pendências: ${snapshot.openItemsCount}")
            }
            if (snapshot.note.isNotBlank()) {
                append(" | Obs: ${snapshot.note.trim()}")
            }
        }
        val changes = listOf(
            AuditFieldChange("Status do Período", snapshot.previousStatus.name, snapshot.newStatus.name),
            AuditFieldChange("Receita Efetiva", "-", CurrencyFormatter.formatCents(snapshot.effectiveIncomeCents)),
            AuditFieldChange("Receita Prevista", "-", CurrencyFormatter.formatCents(snapshot.plannedIncomeCents)),
            AuditFieldChange("Despesa Efetiva", "-", CurrencyFormatter.formatCents(snapshot.effectiveExpenseCents)),
            AuditFieldChange("Despesa Prevista", "-", CurrencyFormatter.formatCents(snapshot.plannedExpenseCents)),
            AuditFieldChange("Resultado Efetivo", "-", CurrencyFormatter.formatCents(snapshot.netEffectiveCents, true)),
            AuditFieldChange("Resultado Projetado", "-", CurrencyFormatter.formatCents(snapshot.netProjectedCents, true)),
            AuditFieldChange("A Pagar no Mês", "-", CurrencyFormatter.formatCents(snapshot.payableInMonthCents)),
            AuditFieldChange("A Receber no Mês", "-", CurrencyFormatter.formatCents(snapshot.receivableInMonthCents)),
            AuditFieldChange("Reemb. Pendentes", "-", CurrencyFormatter.formatCents(snapshot.pendingReimbursementsInMonthCents)),
            AuditFieldChange("Pendências Abertas", "-", snapshot.openItemsCount.toString())
        )
        val sb = StringBuilder()
        sb.append("{\"v\":1,\"message\":")
        appendJsonString(sb, headline)
        sb.append(",\"changes\":[")
        changes.forEachIndexed { index, ch ->
            if (index > 0) sb.append(',')
            sb.append("{\"field\":")
            appendJsonString(sb, ch.field)
            sb.append(",\"old\":")
            appendJsonString(sb, ch.oldValue)
            sb.append(",\"new\":")
            appendJsonString(sb, ch.newValue)
            sb.append('}')
        }
        sb.append("],\"periodSnapshot\":{")
        sb.append("\"periodKey\":"); appendJsonString(sb, snapshot.periodKey)
        sb.append(",\"previousStatus\":"); appendJsonString(sb, snapshot.previousStatus.name)
        sb.append(",\"newStatus\":"); appendJsonString(sb, snapshot.newStatus.name)
        sb.append(",\"snapshotTimestampMillis\":${snapshot.snapshotTimestampMillis}")
        sb.append(",\"effectiveIncomeCents\":${snapshot.effectiveIncomeCents}")
        sb.append(",\"plannedIncomeCents\":${snapshot.plannedIncomeCents}")
        sb.append(",\"effectiveExpenseCents\":${snapshot.effectiveExpenseCents}")
        sb.append(",\"plannedExpenseCents\":${snapshot.plannedExpenseCents}")
        sb.append(",\"netEffectiveCents\":${snapshot.netEffectiveCents}")
        sb.append(",\"netProjectedCents\":${snapshot.netProjectedCents}")
        sb.append(",\"payableInMonthCents\":${snapshot.payableInMonthCents}")
        sb.append(",\"receivableInMonthCents\":${snapshot.receivableInMonthCents}")
        sb.append(",\"pendingReimbursementsInMonthCents\":${snapshot.pendingReimbursementsInMonthCents}")
        sb.append(",\"openItemsCount\":${snapshot.openItemsCount}")
        sb.append(",\"cancelledItemsCount\":${snapshot.cancelledItemsCount}")
        sb.append(",\"note\":"); appendJsonString(sb, snapshot.note)
        sb.append("}}")
        return sb.toString()
    }

    fun encodePeriodReopen(
        periodKey: String,
        previousStatus: PeriodStatus,
        reason: String,
        timestampMillis: Long
    ): String {
        val headline = "Período ${CurrencyFormatter.formatMonthLabel(periodKey)} reaberto de ${previousStatus.name} para OPEN em ${formatTimestampPtBr(timestampMillis)} — Motivo: $reason"
        return encode(
            headline = headline,
            changes = listOf(
                AuditFieldChange("Status do Período", previousStatus.name, PeriodStatus.OPEN.name),
                AuditFieldChange("Motivo da Reabertura", "-", reason)
            )
        )
    }

    fun parsePeriodSnapshot(summary: String): PeriodClosingSnapshot? {
        val trimmed = summary.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching {
            val root = JsonReader(trimmed).parseObject()
            val snap = root["periodSnapshot"] as? Map<*, *> ?: return null
            val periodKey = snap["periodKey"] as? String ?: return null
            val prevStatus = PeriodStatus.valueOf(snap["previousStatus"] as? String ?: PeriodStatus.OPEN.name)
            val newStatus = PeriodStatus.valueOf(snap["newStatus"] as? String ?: PeriodStatus.CLOSED.name)
            PeriodClosingSnapshot(
                periodKey = periodKey,
                previousStatus = prevStatus,
                newStatus = newStatus,
                snapshotTimestampMillis = (snap["snapshotTimestampMillis"] as? Number)?.toLong() ?: 0L,
                effectiveIncomeCents = (snap["effectiveIncomeCents"] as? Number)?.toLong() ?: 0L,
                plannedIncomeCents = (snap["plannedIncomeCents"] as? Number)?.toLong() ?: 0L,
                effectiveExpenseCents = (snap["effectiveExpenseCents"] as? Number)?.toLong() ?: 0L,
                plannedExpenseCents = (snap["plannedExpenseCents"] as? Number)?.toLong() ?: 0L,
                netEffectiveCents = (snap["netEffectiveCents"] as? Number)?.toLong() ?: 0L,
                netProjectedCents = (snap["netProjectedCents"] as? Number)?.toLong() ?: 0L,
                payableInMonthCents = (snap["payableInMonthCents"] as? Number)?.toLong() ?: 0L,
                receivableInMonthCents = (snap["receivableInMonthCents"] as? Number)?.toLong() ?: 0L,
                pendingReimbursementsInMonthCents = (snap["pendingReimbursementsInMonthCents"] as? Number)?.toLong() ?: 0L,
                openItemsCount = (snap["openItemsCount"] as? Number)?.toInt() ?: 0,
                cancelledItemsCount = (snap["cancelledItemsCount"] as? Number)?.toInt() ?: 0,
                note = snap["note"] as? String ?: ""
            )
        }.getOrNull()
    }

    fun formatHeadline(summary: String): String = parse(summary).headline

    fun parse(summary: String): AuditLogDetail {
        val trimmed = summary.trim()
        if (!trimmed.startsWith("{")) {
            return AuditLogDetail(headline = summary, changes = emptyList(), isStructuredJson = false)
        }
        return runCatching {
            val parser = JsonReader(trimmed)
            val root = parser.parseObject()
            val message = (root["message"] as? String).orEmpty().ifBlank { summary }
            val rawChanges = (root["changes"] as? List<*>).orEmpty()
            val parsedChanges = rawChanges.mapNotNull { item ->
                val map = item as? Map<*, *> ?: return@mapNotNull null
                val field = map["field"] as? String ?: return@mapNotNull null
                val oldVal = map["old"] as? String ?: ""
                val newVal = map["new"] as? String ?: ""
                AuditFieldChange(field = field, oldValue = oldVal, newValue = newVal)
            }
            AuditLogDetail(
                headline = message,
                changes = parsedChanges,
                isStructuredJson = true
            )
        }.getOrElse {
            AuditLogDetail(headline = summary, changes = emptyList(), isStructuredJson = false)
        }
    }

    private fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u%04x".format(ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private class JsonReader(private val src: String) {
        private var pos = 0

        fun parseObject(): Map<String, Any?> {
            skipWhitespace()
            expect('{')
            val result = linkedMapOf<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return result
            }
            while (pos < src.length) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                val value = parseValue()
                result[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return result
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
            throw IllegalArgumentException("Unterminated JSON object")
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            val list = mutableListOf<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return list
            }
            while (pos < src.length) {
                skipWhitespace()
                list.add(parseValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
            throw IllegalArgumentException("Unterminated JSON array")
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            return when (val c = peek()) {
                '"' -> parseString()
                '{' -> parseObject()
                '[' -> parseArray()
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char '$c' at $pos")
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> {
                                val hex = src.substring(pos, pos + 4)
                                pos += 4
                                sb.append(hex.toInt(16).toChar())
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseBoolean(): Boolean {
            return if (src.startsWith("true", pos)) {
                pos += 4
                true
            } else if (src.startsWith("false", pos)) {
                pos += 5
                false
            } else {
                throw IllegalArgumentException("Invalid boolean at $pos")
            }
        }

        private fun parseNull(): Any? {
            if (src.startsWith("null", pos)) {
                pos += 4
                return null
            }
            throw IllegalArgumentException("Invalid null at $pos")
        }

        private fun parseNumber(): Number {
            val start = pos
            while (pos < src.length && src[pos] in "-0123456789.eE+") {
                pos++
            }
            val raw = src.substring(start, pos)
            return raw.toLongOrNull() ?: raw.toDouble()
        }

        private fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) {
                pos++
            }
        }

        private fun peek(): Char =
            if (pos < src.length) src[pos] else '\u0000'

        private fun expect(expected: Char) {
            if (pos >= src.length || src[pos] != expected) {
                throw IllegalArgumentException("Expected '$expected' at $pos")
            }
            pos++
        }
    }
}
