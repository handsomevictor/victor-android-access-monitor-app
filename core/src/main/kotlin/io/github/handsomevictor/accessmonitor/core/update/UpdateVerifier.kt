package io.github.handsomevictor.accessmonitor.core.update

/** 一个安装包（或者已经装着的本 App）的三样东西。[signers] 是签名证书的 SHA-256，十六进制。 */
data class ApkFacts(val packageName: String, val versionCode: Long, val signers: Set<String>)

/**
 * 下载下来的安装包能不能装（docs/RELEASE.md"应用内更新"的第 5 步）。全部通过才交给系统安装。
 *
 * SHA-256 在这之前由 [Checksum] 校验。这里查的是安装包自己声明的东西。
 */
object UpdateVerifier {

    /**
     * @param candidate 从下载的文件里读出来的；读不出来就是 null。
     * @param installed 现在装着的本 App。
     * @param announced 发布信息里写的版本。
     * @return 不能装的原因；能装就是 null。
     */
    fun problem(candidate: ApkFacts?, installed: ApkFacts, announced: AppVersion): UpdateFailure? = when {
        candidate == null -> UpdateFailure.UNREADABLE_APK
        candidate.packageName != installed.packageName -> UpdateFailure.WRONG_PACKAGE
        // 必须比现在装的新，并且就是发布信息里说的那个版本: 不让"说是 0.3.1、实际是别的"的文件过去。
        candidate.versionCode <= installed.versionCode -> UpdateFailure.NOT_NEWER
        candidate.versionCode != announced.versionCode -> UpdateFailure.NOT_NEWER
        // 签名证书必须和现在装的一模一样。两边都读不到证书也不放行。
        candidate.signers.isEmpty() || installed.signers.isEmpty() -> UpdateFailure.SIGNER_MISMATCH
        normalized(candidate.signers) != normalized(installed.signers) -> UpdateFailure.SIGNER_MISMATCH
        else -> null
    }

    private fun normalized(signers: Set<String>): Set<String> = signers.map { it.lowercase() }.toSet()
}
