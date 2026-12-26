package io.github.handsomevictor.accessmonitor.core.update

import java.net.URI
import java.net.URISyntaxException

/**
 * App 允许连接的全部主机。只用于检查和下载更新。
 *
 * 这是 App 里唯一定义"可以连哪里"的地方。网络层在发出任何请求之前，
 * 以及在跟随任何跳转之前，都必须先调用 [requireAllowed]。
 *
 * 这张表是 App 能联网的全部范围，不随便加。（检查 T-HOSTS）
 */
object HostAllowlist {

    /** 允许连接的主机，全部小写。 */
    val HOSTS: Set<String> = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    /** 唯一可以收到更新 token 的主机。跳转到别的主机时必须去掉 token。 */
    const val TOKEN_HOST: String = "api.github.com"

    private const val HTTPS_PORT = 443

    /** [url] 是否可以连接。任何解析不了的地址都算不允许。 */
    fun isAllowed(url: String): Boolean = check(url) == null

    /**
     * 确认 [url] 可以连接并返回解析后的地址。
     *
     * @throws HostNotAllowedException 地址不在白名单里，或者不是普通的 https 地址。
     */
    fun requireAllowed(url: String): URI {
        val reason = check(url)
        if (reason != null) throw HostNotAllowedException(reason)
        return URI(url)
    }

    /** [url] 是否可以带上更新 token。只有发给 [TOKEN_HOST] 的请求可以。 */
    fun mayCarryToken(url: String): Boolean {
        if (!isAllowed(url)) return false
        return URI(url).host.lowercase() == TOKEN_HOST
    }

    /** 返回 null 表示允许，否则返回不允许的原因。 */
    private fun check(url: String): String? {
        val uri = try {
            URI(url)
        } catch (e: URISyntaxException) {
            return "地址无法解析: ${e.reason}"
        }
        val host = uri.host?.lowercase()
        return when {
            uri.scheme?.lowercase() != "https" -> "只允许 https"
            host == null -> "地址里没有主机名"
            uri.rawUserInfo != null -> "地址里不能带用户信息"
            uri.port != -1 && uri.port != HTTPS_PORT -> "只允许默认端口"
            host !in HOSTS -> "主机不在白名单里: $host"
            else -> null
        }
    }
}

/** 试图连接白名单之外的地址。 */
class HostNotAllowedException(reason: String) : SecurityException(reason)
