package io.github.handsomevictor.accessmonitor.probe

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection

/**
 * "只当客户端"的探针: 不建 VPN，只像一个普通的应用那样解析一次测试主机的域名，再对它发一个 HTTPS 的 HEAD。
 *
 * 用处: 正式 App 的抓包在模拟器上做端到端检查时，要有另一个 UID 的应用产生一条已知的连接
 * （哪个包、连的哪个域名），再去核对抓包记下来的是不是这一条。
 *
 * 往外连的只有 [VpnProbeService.TEST_HOST] 一个主机，和 VPN 探针用的是同一个。结果写成 `files/probe-<名字>.json`。
 */
internal object ClientProbe {

    private const val CONNECT_MS = 8_000
    private const val READ_MS = 8_000
    private const val IPV4_BYTES = 4

    /** 跑一遍，把结果写成文件，返回结果的文字。在后台线程上调。 */
    fun run(context: Context, label: String): String {
        val root = JSONObject()
            .put("probe", "client")
            .put("label", label)
            .put("package", context.packageName)
            .put("uid", context.applicationInfo.uid)
            .put("host", VpnProbeService.TEST_HOST)
            .put("dns", resolve())
            .put("https", head())
        return save(context, label, root.toString(2))
    }

    /** 把结果写成 `files/probe-<名字>.json`，返回结果的文字（写不了时前面加上原因）。 */
    fun save(context: Context, label: String, text: String): String {
        // 先写临时文件再改名，取文件的一方不会读到写了一半的内容。
        val target = File(context.filesDir, "probe-$label.json")
        val temp = File(context.filesDir, "probe-$label.json.tmp")
        return try {
            temp.writeText(text)
            if (!temp.renameTo(target)) target.writeText(text)
            text
        } catch (e: IOException) {
            "${e.javaClass.name}: ${e.message}\n$text"
        }
    }

    private fun resolve(): JSONObject {
        val detail = JSONObject()
        try {
            val addresses = InetAddress.getAllByName(VpnProbeService.TEST_HOST)
            detail.put("ok", true)
                .put("ipv4Addresses", addresses.count { it.address.size == IPV4_BYTES })
                .put("ipv6Addresses", addresses.count { it.address.size != IPV4_BYTES })
        } catch (e: UnknownHostException) {
            detail.put("ok", false).put("error", "${e.javaClass.name}: ${e.message}")
        }
        return detail
    }

    private fun head(): JSONObject {
        val detail = JSONObject()
        var status = -1
        try {
            val connection = URI(VpnProbeService.TEST_URL).toURL().openConnection() as HttpsURLConnection
            try {
                connection.requestMethod = "HEAD"
                connection.connectTimeout = CONNECT_MS
                connection.readTimeout = READ_MS
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                // 不留着连接复用: 请求一做完这条连接就关，抓包那一头马上能把它记完。
                connection.setRequestProperty("Connection", "close")
                status = connection.responseCode
            } finally {
                connection.disconnect()
            }
        } catch (e: IOException) {
            detail.put("error", "${e.javaClass.name}: ${e.message}")
        }
        return detail.put("statusCode", status).put("ok", status > 0)
    }
}
