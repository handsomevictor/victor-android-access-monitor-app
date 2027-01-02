package io.github.handsomevictor.accessmonitor.core.capture

/**
 * 系统回答的"谁能打开任意网页链接"。
 *
 * 问的是不带网站名的链接，所以只声明了自己那几个网站的应用不在里面: 它们的声明带着网站名，对不上。
 *
 * @property http 能打开任意 `http` 链接的应用（包名）。null 是没问到。
 * @property https 能打开任意 `https` 链接的应用（包名）。null 是没问到。
 */
data class WebLinkHandlers(val http: Set<String>?, val https: Set<String>?) {
    companion object {
        /** 两样都没问到。 */
        val UNKNOWN = WebLinkHandlers(null, null)
    }
}

/** 哪些应用算浏览器。只用来决定结果页上要不要加一句说明，所以拿不准的一律不算。 */
object WebBrowsers {

    /**
     * 两种链接都能打开的才算浏览器。
     *
     * - 只接其中一种的不算: 别的应用交给浏览器显示的网页两种都有，只接一种的应用接不住它们。
     * - 有一样没问到就一个都不算: 少说一句没有害处，说错了会让人把别的应用的连接算到不相干的应用头上。
     */
    fun of(handlers: WebLinkHandlers): Set<String> {
        val http = handlers.http ?: return emptySet()
        val https = handlers.https ?: return emptySet()
        return http intersect https
    }
}
