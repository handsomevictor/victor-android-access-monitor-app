package io.github.handsomevictor.accessmonitor.core.json

import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JsonTest {

    private fun obj(vararg fields: Pair<String, JsonValue>) = JsonValue.Obj(linkedMapOf(*fields))
    private fun arr(vararg items: JsonValue) = JsonValue.Arr(items.toList())
    private fun str(value: String) = JsonValue.Str(value)
    private fun num(value: Long) = JsonValue.Num(value)

    @Test
    fun `读 - 各种值`() {
        assertEquals(JsonValue.Null, Json.parse("null"))
        assertEquals(JsonValue.Bool(true), Json.parse("true"))
        assertEquals(JsonValue.Bool(false), Json.parse(" false\n"))
        assertEquals(num(0), Json.parse("0"))
        assertEquals(num(-0), Json.parse("-0"))
        assertEquals(num(Long.MAX_VALUE), Json.parse("9223372036854775807"))
        assertEquals(num(Long.MIN_VALUE), Json.parse("-9223372036854775808"))
        assertEquals(JsonValue.Decimal("9223372036854775808"), Json.parse("9223372036854775808"))
        assertEquals(JsonValue.Decimal("1.50"), Json.parse("1.50"))
        assertEquals(JsonValue.Decimal("-2e+10"), Json.parse("-2e+10"))
        assertEquals(JsonValue.Decimal("3E5"), Json.parse("3E5"))
        assertEquals(str(""), Json.parse("\"\""))
        assertEquals(arr(), Json.parse("[ ]"))
        assertEquals(obj(), Json.parse("{\t}"))
        assertEquals(
            obj("a" to arr(num(1), str("x"), JsonValue.Null), "b" to obj("c" to JsonValue.Bool(true))),
            Json.parse(""" { "a" : [ 1 , "x" , null ] , "b" : { "c" : true } } """),
        )
    }

    @Test
    fun `读 - 字符串里的转义`() {
        assertEquals(str("\"\\/\b\u000C\n\r\t"), Json.parse("\"\\\"\\\\\\/\\b\\f\\n\\r\\t\""))
        assertEquals(str("A中\u0000"), Json.parse("\"\\u0041\\u4e2D\\u0000\""))
        assertEquals(str("\uD83D\uDE00"), Json.parse("\"\\ud83d\\ude00\""))
        assertEquals(str("中文 / ok"), Json.parse("\"中文 / ok\""))
    }

    @Test
    fun `读 - 不合法的输入都抛 JsonException`() {
        val bad = listOf(
            "", " ", "nul", "tru", "True", "nulll", "1 2", "[1,]", "[,1]", "[1 2]", "[", "]", "{", "}",
            "{\"a\"}", "{\"a\":}", "{\"a\":1,}", "{a:1}", "{\"a\":1 \"b\":2}", "{\"a\":1,\"a\":2}",
            "\"abc", "\"a\nb\"", "\"\\x\"", "\"\\u12\"", "\"\\u12G4\"", "\"\\", "'a'",
            "01", "-", "-a", "1.", ".5", "1e", "1e+", "+1", "0x10", "1,", "[1]]", "{}{}", "// x",
        )
        for (text in bad) {
            assertThrows(JsonException::class.java, { Json.parse(text) }, "应该拒绝: $text")
        }
    }

    @Test
    fun `读 - 嵌套刚好到上限可以，再深一层拒绝`() {
        fun nested(depth: Int) = "[".repeat(depth) + "]".repeat(depth)
        var value = Json.parse(nested(Json.MAX_DEPTH + 1))
        var levels = 0
        while (value is JsonValue.Arr && value.items.isNotEmpty()) {
            value = value.items.single()
            levels++
        }
        assertEquals(Json.MAX_DEPTH, levels)
        assertThrows(JsonException::class.java) { Json.parse(nested(Json.MAX_DEPTH + 2)) }
        assertThrows(JsonException::class.java) { Json.parse("[".repeat(100_000)) }
    }

    @Test
    fun `写 - 紧凑、字段保持顺序、控制字符和代理字符写成转义`() {
        assertEquals(
            """{"b":[1,"x",null,true,false],"a":{},"c":[],"d":-5,"e":1.50}""",
            Json.encode(obj("b" to arr(num(1), str("x"), JsonValue.Null, JsonValue.Bool(true), JsonValue.Bool(false)), "a" to obj(), "c" to arr(), "d" to num(-5), "e" to JsonValue.Decimal("1.50"))),
        )
        assertEquals("\"\\\"\\\\\\n\\r\\t\\u0000\\u001f/中\"", Json.encode(str("\"\\\n\r\t\u0000\u001f/中")))
        assertEquals("\"\\ud83d\\ude00\\udc00\"", Json.encode(str("\uD83D\uDE00\uDC00")))
        assertEquals("{\"\\n\":1}", Json.encode(obj("\n" to num(1))))
    }

    // ---------------------------------------------------------------- property test

    private val trickyChar: Arb<Char> = Arb.element(
        'a', 'Z', '0', ' ', '"', '\\', '/', '\n', '\r', '\t', '\b', '\u000C', '\u0000', '\u001f', '\u007f',
        '中', 'é', '\u2028', '\uD83D', '\uDE00', '\uFFFF', '{', '}', '[', ']', ',', ':', 'u',
    )
    private val trickyString: Arb<String> = Arb.list(trickyChar, 0..8).map { it.joinToString("") }
    private val decimal: Arb<String> = Arb.element("1.5", "-0.0", "1e5", "2E-3", "-7.25e+2", "9223372036854775808", "-9223372036854775809")

    private fun jsonValue(depth: Int): Arb<JsonValue> = arbitrary {
        if (depth <= 0 || Arb.int(0..2).bind() == 0) {
            when (Arb.int(0..4).bind()) {
                0 -> JsonValue.Null
                1 -> JsonValue.Bool(Arb.boolean().bind())
                2 -> JsonValue.Num(Arb.long().bind())
                3 -> JsonValue.Decimal(decimal.bind())
                else -> JsonValue.Str(trickyString.bind())
            }
        } else if (Arb.boolean().bind()) {
            JsonValue.Arr(Arb.list(jsonValue(depth - 1), 0..3).bind())
        } else {
            JsonValue.Obj(Arb.map(trickyString, jsonValue(depth - 1), 0, 3).bind())
        }
    }

    @Test
    fun `PT-27 任意的值写出去再读回来完全一样，输出里没有控制字符和代理字符`() {
        PropTest.forAll(jsonValue(4)) { value ->
            val text = Json.encode(value)
            assertEquals(value, Json.parse(text))
            assertTrue(text.none { it.code < 0x20 || it.isSurrogate() }, text)
            // 经过 UTF-8 存储再取回来也不走样。
            assertEquals(value, Json.parse(String(text.toByteArray(Charsets.UTF_8), Charsets.UTF_8)))
        }
    }

    @Test
    fun `PT-27 任意的文本要么读成功，要么抛 JsonException，不抛别的`() {
        val jsonish: Arb<String> = Arb.list(
            Arb.element("{", "}", "[", "]", ",", ":", "\"", "\\", "\\u", "12", "-", ".", "e", "true", "null", "a", " ", "\n", "0", "\uD83D"),
            0..12,
        ).map { it.joinToString("") }
        PropTest.forAll(jsonish) { text ->
            try {
                val value = Json.parse(text)
                assertEquals(value, Json.parse(Json.encode(value)))
            } catch (expected: JsonException) {
                assertTrue(expected.message!!.isNotEmpty())
            }
        }
    }
}
