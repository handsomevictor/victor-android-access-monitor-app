package io.github.handsomevictor.accessmonitor.data.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import io.github.handsomevictor.accessmonitor.core.update.ApkFacts
import io.github.handsomevictor.accessmonitor.core.update.Checksum
import java.io.File

/**
 * 读出一个安装包的包名、版本和签名证书: 现在装着的本 App，或者下载下来的文件。
 * 两边用同一种读法，`UpdateVerifier` 才能直接比。会读文件，调用方放到后台线程上。
 */
class ApkInspector(context: Context) {

    private val appContext = context.applicationContext
    private val pm: PackageManager = appContext.packageManager
    private val flags get() = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())

    /** 现在装着的本 App。读不到返回 null。 */
    fun installed(): ApkFacts? = try {
        facts(pm.getPackageInfo(appContext.packageName, flags))
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** 一个安装包文件。系统读不懂它（不是安装包、坏了）时返回 null。 */
    fun archive(file: File): ApkFacts? = pm.getPackageArchiveInfo(file.path, flags)?.let(::facts)

    companion object {
        /** 从系统给的安装包信息里取出要比的三样。 */
        fun facts(info: PackageInfo): ApkFacts = ApkFacts(
            packageName = info.packageName,
            versionCode = info.longVersionCode,
            // 只看"现在给安装包签名的证书"，不带密钥轮换的历史。读不到就是空的，校验会因此不通过。
            signers = info.signingInfo?.apkContentsSigners.orEmpty().mapTo(LinkedHashSet()) { Checksum.sha256Hex(it.toByteArray()) },
        )
    }
}
