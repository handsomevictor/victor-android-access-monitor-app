package io.github.handsomevictor.accessmonitor.data.gateway

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import io.github.handsomevictor.accessmonitor.core.capture.WebLinkHandlers
import io.github.handsomevictor.accessmonitor.core.model.Reading

/**
 * 谁能打开任意网页链接的真实实现。只读，公开接口，不需要额外授权（看得到别的应用靠的是已经有的"查询全部应用"）。
 *
 * 问的是"打开一个没有网站名的链接"，`http` 和 `https` 各问一次。系统判断谁能当浏览器用的是同一个意图:
 * 只声明了自己那几个网站的应用带着网站名，对不上没有网站名的链接，所以不会被算进来。
 *
 * - 要全部能接的应用，不只是用户设成默认的那一个: 别的应用可以指名用某一个浏览器显示网页。
 * - 只要别的应用能直接叫起来的（声明了默认类别的）: 叫不起来的入口不会被别的应用拿来显示网页。
 *
 * 链接用"协议 + 空的内容"拼出来，不写成一个网址: 它不指向任何主机，也不会被拿去联网。
 */
class SystemWebLinkGateway(context: Context) : WebLinkGateway {

    private val pm: PackageManager = context.applicationContext.packageManager

    override fun handlers(): Reading<WebLinkHandlers> = readSafely {
        WebLinkHandlers(http = handlersOf(SCHEME_HTTP), https = handlersOf(SCHEME_HTTPS))
    }

    private fun handlersOf(scheme: String): Set<String> {
        val intent = Intent(Intent.ACTION_VIEW, Uri.fromParts(scheme, "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
        val flags = PackageManager.ResolveInfoFlags.of((PackageManager.MATCH_ALL or PackageManager.MATCH_DEFAULT_ONLY).toLong())
        return pm.queryIntentActivities(intent, flags).mapNotNullTo(LinkedHashSet()) { it.activityInfo?.packageName }
    }

    private companion object {
        const val SCHEME_HTTP = "http"
        const val SCHEME_HTTPS = "https"
    }
}
