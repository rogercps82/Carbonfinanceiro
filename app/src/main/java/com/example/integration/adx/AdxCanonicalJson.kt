package com.example.integration.adx

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Pure-Kotlin JSON AST, deterministic canonical serializer (sorted object keys, UTF-8 safe),
 * exact BigDecimal BRL monetary conversion (never Double), and strict lowercase RFC 4122 UUID validation.
 */
sealed class AdxJsonValue {
    data class Obj(val entries: Map<String, AdxJsonValue>) : AdxJsonValue() {
        fun stringOrNull(key: String): String? = (entries[key] as? Str)?.value
        fun longOrNull(key: String): Long? = when (val v = entries[key]) {
            is Num -> v.raw.toLongOrNull() ?: try {
                BigDecimal(v.raw).longValueExact()
            } catch (_: Exception) {
                null
            }
            is Str -> v.value.toLongOrNull()
            else -> null
        }
        fun intOrNull(key: String): Int? = longOrNull(key)?.toInt()
        fun boolOrNull(key: String): Boolean? = (entries[key] as? Bool)?.value
        fun decimalOrNull(key: String): BigDecimal? = when (val v = entries[key]) {
            is Num -> try { BigDecimal(v.raw) } catch (_: Exception) { null }
            is Str -> try { BigDecimal(v.value.trim().replace(",", ".")) } catch (_: Exception) { null }
            else -> null
        }
        fun objOrNull(key: String): Obj? = entries[key] as? Obj
        fun arrOrNull(key: String): Arr? = entries[key] as? Arr
    }
    data class Arr(val items: List<AdxJsonValue>) : AdxJsonValue()
    data class Str(val value: String) : AdxJsonValue()
    data class Num(val raw: String) : AdxJsonValue()
    data class Bool(val value: Boolean) : AdxJsonValue()
    data object Null : AdxJsonValue()
}

object AdxCanonicalJson {

    private val RFC4122_LOWERCASE_UUID =
        Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")

    fun isValidSyncUuid(value: String?): Boolean =
        value != null && RFC4122_LOWERCASE_UUID.matches(value)

    /**
     * Exact BRL monetary conversion into integer cents without Double precision loss.
     * Supports:
     * - Integer cent fields (e.g. amountCents = 12345)
     * - Exact decimal BRL fields (e.g. amountBrl = "123.45" or 123.456 -> HALF_UP to 12346 cents)
     */
    fun parseMoneyToCents(obj: AdxJsonValue.Obj, centsKeys: List<String>, decimalKeys: List<String>): Long? {
        for (k in centsKeys) {
            obj.longOrNull(k)?.let { return it }
        }
        for (k in decimalKeys) {
            obj.decimalOrNull(k)?.let { dec ->
                return decimalBrlToCents(dec)
            }
        }
        return null
    }

    fun decimalBrlToCents(amountBrl: BigDecimal): Long =
        amountBrl.multiply(BigDecimal(100))
            .setScale(0, RoundingMode.HALF_UP)
            .longValueExact()

    fun decimalBrlToCents(amountBrlString: String): Long =
        decimalBrlToCents(BigDecimal(amountBrlString.trim().replace(",", ".")))

    fun parse(jsonText: String): AdxJsonValue {
        val parser = Parser(jsonText)
        val value = parser.parseValue()
        parser.skipWhitespace()
        if (!parser.isEof()) {
            throw IllegalArgumentException("JSON inválido: conteúdo excedente após o valor raiz na posição ${parser.pos}.")
        }
        return value
    }

    fun parseObject(jsonText: String): AdxJsonValue.Obj =
        parse(jsonText) as? AdxJsonValue.Obj
            ?: throw IllegalArgumentException("JSON inválido: objeto raiz esperado.")

    /**
     * Canonicalizes any [AdxJsonValue] deterministically:
     * - Object keys sorted lexicographically (UTF-16 / Unicode code point order)
     * - No extraneous whitespace
     * - Stable JSON string escaping
     */
    fun canonicalize(value: AdxJsonValue): String {
        val sb = StringBuilder()
        writeCanonical(value, sb)
        return sb.toString()
    }

    fun canonicalizeRawJson(jsonText: String): String = canonicalize(parse(jsonText))

    private fun writeCanonical(v: AdxJsonValue, sb: StringBuilder) {
        when (v) {
            is AdxJsonValue.Obj -> {
                sb.append('{')
                val sortedKeys = v.entries.keys.sorted()
                sortedKeys.forEachIndexed { idx, key ->
                    if (idx > 0) sb.append(',')
                    writeEscapedString(key, sb)
                    sb.append(':')
                    writeCanonical(v.entries.getValue(key), sb)
                }
                sb.append('}')
            }
            is AdxJsonValue.Arr -> {
                sb.append('[')
                v.items.forEachIndexed { idx, item ->
                    if (idx > 0) sb.append(',')
                    writeCanonical(item, sb)
                }
                sb.append(']')
            }
            is AdxJsonValue.Str -> writeEscapedString(v.value, sb)
            is AdxJsonValue.Num -> {
                val normalized = try {
                    BigDecimal(v.raw).stripTrailingZeros().toPlainString()
                } catch (_: Exception) {
                    v.raw
                }
                sb.append(normalized)
            }
            is AdxJsonValue.Bool -> sb.append(if (v.value) "true" else "false")
            AdxJsonValue.Null -> sb.append("null")
        }
    }

    private fun writeEscapedString(s: String, sb: StringBuilder) {
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append(String.format("\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val src: String) {
        var pos: Int = 0

        fun isEof(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length && src[pos] in charArrayOf(' ', '\t', '\r', '\n')) {
                pos++
            }
        }

        fun parseValue(): AdxJsonValue {
            skipWhitespace()
            if (isEof()) throw IllegalArgumentException("JSON truncado na posição $pos.")
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> AdxJsonValue.Str(parseString())
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Caractere inesperado '${src[pos]}' no JSON na posição $pos.")
            }
        }

        private fun parseObject(): AdxJsonValue.Obj {
            expect('{')
            skipWhitespace()
            val map = LinkedHashMap<String, AdxJsonValue>()
            if (!isEof() && src[pos] == '}') {
                pos++
                return AdxJsonValue.Obj(map)
            }
            while (true) {
                skipWhitespace()
                if (isEof() || src[pos] != '"') {
                    throw IllegalArgumentException("Chave string esperada em objeto JSON na posição $pos.")
                }
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                if (isEof()) throw IllegalArgumentException("Objeto JSON não fechado.")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return AdxJsonValue.Obj(map)
                    }
                    else -> throw IllegalArgumentException("Esperado ',' ou '}' na posição $pos.")
                }
            }
        }

        private fun parseArray(): AdxJsonValue.Arr {
            expect('[')
            skipWhitespace()
            val list = mutableListOf<AdxJsonValue>()
            if (!isEof() && src[pos] == ']') {
                pos++
                return AdxJsonValue.Arr(list)
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                if (isEof()) throw IllegalArgumentException("Array JSON não fechado.")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return AdxJsonValue.Arr(list)
                    }
                    else -> throw IllegalArgumentException("Esperado ',' ou ']' na posição $pos.")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Escape incompleto no JSON.")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Escape unicode inválido.")
                                val hex = src.substring(pos, pos + 4)
                                pos += 4
                                sb.append(hex.toInt(16).toChar())
                            }
                            else -> throw IllegalArgumentException("Escape inválido '\\$esc'.")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("String JSON não fechada.")
        }

        private fun parseNumber(): AdxJsonValue.Num {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && src[pos] in '0'..'9') pos++
            if (pos < src.length && src[pos] == '.') {
                pos++
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            val raw = src.substring(start, pos)
            if (raw.isEmpty() || raw == "-") throw IllegalArgumentException("Número JSON inválido na posição $start.")
            return AdxJsonValue.Num(raw)
        }

        private fun parseBoolean(): AdxJsonValue.Bool = when {
            src.startsWith("true", pos) -> {
                pos += 4
                AdxJsonValue.Bool(true)
            }
            src.startsWith("false", pos) -> {
                pos += 5
                AdxJsonValue.Bool(false)
            }
            else -> throw IllegalArgumentException("Booleano JSON inválido na posição $pos.")
        }

        private fun parseNull(): AdxJsonValue.Null {
            if (!src.startsWith("null", pos)) {
                throw IllegalArgumentException("Null JSON inválido na posição $pos.")
            }
            pos += 4
            return AdxJsonValue.Null
        }

        private fun expect(ch: Char) {
            if (isEof() || src[pos] != ch) {
                throw IllegalArgumentException("Esperado '$ch' na posição $pos.")
            }
            pos++
        }
    }
}
