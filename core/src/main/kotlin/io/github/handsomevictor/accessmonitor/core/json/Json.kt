package io.github.handsomevictor.accessmonitor.core.json

/** JSON 里的一个值。 */
sealed interface JsonValue {
    data object Null : JsonValue
    data class Bool(val value: Boolean) : JsonValue

    /** 整数。 */
    data class Num(val value: Long) : JsonValue

    /** 带小数、带指数、或者超出 Long 范围的数字。原样保留文本，不换算。 */
    data class Decimal(val text: String) : JsonValue
    data class Str(val value: String) : JsonValue
    data class Arr(val items: List<JsonValue>) : JsonValue

    /** 字段保持写入时的顺序。 */
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue
}

/** JSON 文本不合法，或者内容不是预期的形状。 */
class JsonException(message: String) : Exception(message)

/**
 * 一个很小的 JSON 读写器。本 App 用它把变化记录和提示的依据存进数据库。
 *
 * 自己写而不引入库的原因: 需要的功能很少，少一个依赖。
 * - 读: 严格按标准。不接受多余的逗号、重复的字段名、结尾的多余内容。任何不合法的输入都抛 [JsonException]，不抛别的异常。
 * - 写: 输出里的控制字符和代理字符（表情符号用的那一类）都写成转义，所以输出经过任何文本存储都不会走样。
 */
object Json {

    /** 嵌套最多这么多层。更深的输入直接拒绝，避免栈溢出。 */
    const val MAX_DEPTH: Int = 64

    fun encode(value: JsonValue): String = StringBuilder().also { write(value, it) }.toString()

    /**
     * 把 [value] 直接写到 [out] 里，不先拼成一整个字符串。内容很多时（导出数据）一段一段地写，不占内存。
     * 写出来的和 [encode] 一字不差。[out] 写不进去时抛它自己的异常（比如 `IOException`）。
     */
    fun write(value: JsonValue, out: Appendable) {
        when (value) {
            JsonValue.Null -> out.append("null")
            is JsonValue.Bool -> out.append(if (value.value) "true" else "false")
            is JsonValue.Num -> out.append(value.value.toString())
            is JsonValue.Decimal -> out.append(value.text)
            is JsonValue.Str -> writeString(value.value, out)
            is JsonValue.Arr -> {
                out.append('[')
                value.items.forEachIndexed { index, item ->
                    if (index > 0) out.append(',')
                    write(item, out)
                }
                out.append(']')
            }
            is JsonValue.Obj -> {
                out.append('{')
                var first = true
                for ((name, field) in value.fields) {
                    if (!first) out.append(',')
                    first = false
                    writeString(name, out)
                    out.append(':')
                    write(field, out)
                }
                out.append('}')
            }
        }
    }

    fun parse(text: String): JsonValue {
        val parser = Parser(text)
        parser.skipSpace()
        val value = parser.value(0)
        parser.skipSpace()
        if (!parser.atEnd()) parser.fail("结尾有多余的内容")
        return value
    }

    private fun writeString(text: String, out: Appendable) {
        out.append('"')
        for (c in text) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c.code < 0x20 || c.isSurrogate() -> {
                    out.append("\\u")
                    val hex = c.code.toString(16)
                    repeat(4 - hex.length) { out.append('0') }
                    out.append(hex)
                }
                else -> out.append(c)
            }
        }
        out.append('"')
    }

    private class Parser(private val text: String) {
        private var pos = 0

        fun atEnd(): Boolean = pos >= text.length

        fun fail(message: String): Nothing = throw JsonException("$message（位置 $pos）")

        fun skipSpace() {
            while (pos < text.length && (text[pos] == ' ' || text[pos] == '\t' || text[pos] == '\n' || text[pos] == '\r')) pos++
        }

        fun value(depth: Int): JsonValue {
            if (depth > MAX_DEPTH) fail("嵌套太深")
            if (atEnd()) fail("内容不完整")
            return when (val c = text[pos]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> JsonValue.Str(string())
                't' -> word("true", JsonValue.Bool(true))
                'f' -> word("false", JsonValue.Bool(false))
                'n' -> word("null", JsonValue.Null)
                else -> if (c == '-' || c in '0'..'9') number() else fail("不认识的内容")
            }
        }

        private fun word(word: String, value: JsonValue): JsonValue {
            if (!text.startsWith(word, pos)) fail("不认识的内容")
            pos += word.length
            return value
        }

        private fun obj(depth: Int): JsonValue {
            pos++
            val fields = LinkedHashMap<String, JsonValue>()
            skipSpace()
            if (peek() == '}') {
                pos++
                return JsonValue.Obj(fields)
            }
            while (!atEnd()) {
                skipSpace()
                if (peek() != '"') fail("这里应该是字段名")
                val name = string()
                skipSpace()
                if (peek() != ':') fail("字段名后面应该是冒号")
                pos++
                skipSpace()
                if (fields.put(name, value(depth + 1)) != null) fail("字段名重复")
                skipSpace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonValue.Obj(fields)
                    }
                    else -> fail("这里应该是逗号或右花括号")
                }
            }
            fail("内容不完整")
        }

        private fun arr(depth: Int): JsonValue {
            pos++
            val items = ArrayList<JsonValue>()
            skipSpace()
            if (peek() == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (!atEnd()) {
                skipSpace()
                items += value(depth + 1)
                skipSpace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonValue.Arr(items)
                    }
                    else -> fail("这里应该是逗号或右方括号")
                }
            }
            fail("内容不完整")
        }

        /** 当前位置的字符；到头了返回一个不会和任何符号相等的字符。 */
        private fun peek(): Char = if (atEnd()) '\u0000' else text[pos]

        private fun string(): String {
            pos++
            val out = StringBuilder()
            while (!atEnd()) {
                val c = text[pos++]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> out.append(escape())
                    c.code < 0x20 -> fail("字符串里有没转义的控制字符")
                    else -> out.append(c)
                }
            }
            fail("字符串没有结束")
        }

        private fun escape(): Char {
            if (atEnd()) fail("字符串没有结束")
            return when (text[pos++]) {
                '"' -> '"'
                '\\' -> '\\'
                '/' -> '/'
                'b' -> '\b'
                'f' -> '\u000C'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> {
                    if (pos + 4 > text.length) fail("\\u 后面应该有 4 位十六进制数")
                    var code = 0
                    repeat(4) {
                        val digit = Character.digit(text[pos++], 16)
                        if (digit < 0) fail("\\u 后面应该有 4 位十六进制数")
                        code = code * 16 + digit
                    }
                    code.toChar()
                }
                else -> fail("不认识的转义")
            }
        }

        private fun number(): JsonValue {
            val start = pos
            if (peek() == '-') pos++
            when (peek()) {
                '0' -> pos++
                in '1'..'9' -> digits()
                else -> fail("数字不合法")
            }
            var integer = true
            if (peek() == '.') {
                integer = false
                pos++
                if (peek() !in '0'..'9') fail("小数点后面应该有数字")
                digits()
            }
            if (peek() == 'e' || peek() == 'E') {
                integer = false
                pos++
                if (peek() == '+' || peek() == '-') pos++
                if (peek() !in '0'..'9') fail("指数应该有数字")
                digits()
            }
            val raw = text.substring(start, pos)
            val whole = if (integer) raw.toLongOrNull() else null
            return if (whole != null) JsonValue.Num(whole) else JsonValue.Decimal(raw)
        }

        private fun digits() {
            while (peek() in '0'..'9') pos++
        }
    }
}
