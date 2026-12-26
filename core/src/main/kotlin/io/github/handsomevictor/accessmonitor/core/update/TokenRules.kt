package io.github.handsomevictor.accessmonitor.core.update

/**
 * 更新用的 token 长什么样才认（仓库私有时才需要，见 docs/RELEASE.md 的"私有仓库"）。
 *
 * 只认看得见的 ASCII 字符，中间不能有空白和换行。这样它放进请求头里不可能把请求头截断或者多出一行。
 */
object TokenRules {

    const val MAX_LENGTH: Int = 512

    private val VALID = Regex("[\\x21-\\x7e]{1,$MAX_LENGTH}")

    fun isValid(token: String): Boolean = VALID.matches(token)

    /**
     * 把用户粘贴的内容整理成能用的 token: 去掉两头的空白。
     * 整理完还不合规矩的（空的、中间有空白、有别的字符、太长）返回 null。
     */
    fun clean(input: String): String? = input.trim().takeIf(::isValid)
}
