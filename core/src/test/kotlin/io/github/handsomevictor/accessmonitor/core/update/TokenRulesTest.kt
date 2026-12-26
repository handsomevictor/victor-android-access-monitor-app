package io.github.handsomevictor.accessmonitor.core.update

import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.string
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 更新用的 token 的规则。测试里的 token 只写 `example` 这个词。 */
class TokenRulesTest {

    private val api = "https://api.github.com/repos/example/example/releases/latest"

    @Test
    fun `粘贴时两头带的空白和换行去掉`() {
        for (input in listOf("example", " example ", "example\n", "\texample\r\n")) {
            assertEquals("example", TokenRules.clean(input))
        }
    }

    @Test
    fun `空的、中间有空白或换行的、有别的字符的、太长的都不认`() {
        val inputs = listOf(
            "",
            "   ",
            "exa mple",
            "example\nX-Injected: 1",
            "example\r\nHost: evil.example",
            "exam\tple",
            "例子",
            "example\u0000",
            "example\u007f",
            "x".repeat(TokenRules.MAX_LENGTH + 1),
        )
        for (input in inputs) {
            assertNull(TokenRules.clean(input), input.take(20))
        }
        assertEquals(TokenRules.MAX_LENGTH, TokenRules.clean("x".repeat(TokenRules.MAX_LENGTH))?.length)
    }

    @Test
    fun `不合规矩的 token 不会被放进请求头`() {
        for (token in listOf("example\nX-Injected: 1", "exa mple", "", "例子")) {
            assertNull(Redirects.authorization(api, token), token)
        }
        assertEquals("Bearer example", Redirects.authorization(api, "example"))
    }

    @Test
    fun `PT-43 任意的输入，整理出来的 token 一定合规矩，放进请求头的内容里没有空白和控制字符`() {
        PropTest.forAll(Arb.string(0..40)) { input ->
            val cleaned = TokenRules.clean(input)
            if (cleaned != null) {
                assertTrue(TokenRules.isValid(cleaned))
                assertEquals(cleaned, TokenRules.clean(cleaned))
                assertEquals(input.trim(), cleaned)
            }
            val header = Redirects.authorization(api, input)
            if (header != null) {
                assertTrue(header.startsWith("Bearer "))
                assertFalse(header.removePrefix("Bearer ").any { it <= ' ' || it > '~' })
                assertTrue(TokenRules.isValid(input))
            }
        }
    }
}
