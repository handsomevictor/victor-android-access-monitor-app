package io.github.handsomevictor.accessmonitor.core.update

import java.net.URI
import java.net.URISyntaxException

/**
 * 更新器怎么跟跳转（docs/RELEASE.md 的"规则"）。
 *
 * 网络层不让系统自动跟跳转: 每一跳都先过这里，确认新地址在白名单里，并且重新决定这一跳能不能带 token。
 * 下载安装包时 GitHub 会把请求从 `api.github.com` 跳到存文件的主机，token 不能跟着过去。
 */
object Redirects {

    /** 一次请求最多跟这么多跳。 */
    const val MAX_HOPS: Int = 5

    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    fun isRedirect(status: Int): Boolean = status in REDIRECT_CODES

    /**
     * 从 [current] 跳到响应头 `Location` 给的 [location]，返回下一跳的完整地址。
     *
     * @throws HostNotAllowedException 没有 `Location`、地址解析不了，或者下一跳不在白名单里。
     */
    fun next(current: String, location: String?): String {
        if (location.isNullOrBlank()) throw HostNotAllowedException("跳转没有给出地址")
        val target = try {
            URI(current).resolve(URI(location.trim()))
        } catch (e: URISyntaxException) {
            throw HostNotAllowedException("跳转的地址无法解析: ${e.reason}")
        } catch (e: IllegalArgumentException) {
            throw HostNotAllowedException("跳转的地址无法解析: ${e.message}")
        }
        return HostAllowlist.requireAllowed(target.toString()).toString()
    }

    /** 发给 [url] 的请求要不要带 token: 只有 `api.github.com` 可以，并且得有一个合规矩的 token（[TokenRules]）。 */
    fun authorization(url: String, token: String?): String? =
        if (token != null && TokenRules.isValid(token) && HostAllowlist.mayCarryToken(url)) "Bearer $token" else null
}
