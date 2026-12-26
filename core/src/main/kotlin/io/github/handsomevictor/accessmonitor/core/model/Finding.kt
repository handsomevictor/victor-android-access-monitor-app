package io.github.handsomevictor.accessmonitor.core.model

/** 提示的严重程度，从轻到重。 */
enum class Severity { INFO, LOW, MEDIUM, HIGH }

/**
 * 提示规则的编号和它本来的严重程度。条件见 docs/SPEC.md 的"提示规则"。
 *
 * 规则的标题和说明文字在界面的资源文件里，按编号取，不放在这里。
 */
enum class RuleId(val severity: Severity) {
    R01(Severity.HIGH),
    R02(Severity.HIGH),
    R03(Severity.HIGH),
    R04(Severity.HIGH),
    R05(Severity.MEDIUM),
    R06(Severity.MEDIUM),
    R07(Severity.MEDIUM),
    R08(Severity.MEDIUM),
    R09(Severity.MEDIUM),
    R10(Severity.MEDIUM),
    R11(Severity.MEDIUM),
    R12(Severity.MEDIUM),
    R13(Severity.MEDIUM),
    R14(Severity.LOW),
    R15(Severity.LOW),
    R16(Severity.LOW),
    R17(Severity.INFO),
    R18(Severity.INFO),
    R19(Severity.HIGH),
    R20(Severity.HIGH),
    R21(Severity.MEDIUM),
}

/**
 * 一个 App 命中了一条规则。
 *
 * [severity] 是实际的严重程度: 系统核心组件命中时会降为"信息"，这时它低于 [rule] 本来的严重程度。
 * [evidence] 是依据，界面上点开提示就能看到。每条提示至少有一条依据。
 */
data class Finding(
    val packageName: String,
    val rule: RuleId,
    val severity: Severity,
    val evidence: List<Evidence>,
) {
    /** 是否被降级了: 系统核心组件一律降为"信息"；预装的系统 App 命中 R02 降为"中"。 */
    val downgraded: Boolean get() = severity < rule.severity
}

/** 一条依据: 一个可以核对的事实。界面负责把它写成文字。 */
sealed interface Evidence {

    /** 在已知数据收集组件清单里。 */
    data class KnownCollector(val what: String, val basis: String) : Evidence

    /** 没有桌面图标。 */
    data object NoLauncherIcon : Evidence

    /** 已授予的权限。[grantedSeenAt] 是我们发现它被新授予的时间（只有"新授予"的规则才填）。 */
    data class GrantedPermission(val permission: String, val grantedSeenAt: Long? = null) : Evidence

    /** 权限未授予，以及我们最早看到它未授予的时间。 */
    data class DeniedPermission(val permission: String, val deniedSince: Long) : Evidence

    /** 系统记录的一次访问。 */
    data class Access(val op: String, val time: Long, val background: Boolean) : Evidence

    /** 已启用的特殊权限。 */
    data class Special(val type: SpecialAccessType) : Evidence

    /** 最近 [windowDays] 天的流量。[backgroundOnly] 为真时只算后台的。 */
    data class Traffic(val bytes: Long, val windowDays: Int, val backgroundOnly: Boolean) : Evidence

    /** 最近 [windowDays] 天里，有 [daysWithUpload] 天在后台上传过数据，一共 [bytes] 字节。 */
    data class RegularUpload(val daysWithUpload: Int, val windowDays: Int, val bytes: Long) : Evidence

    /** 最近 [windowDays] 天没有被用户打开过。[lastUsed] 是更早的最后一次打开时间，不知道时是 null。 */
    data class NotUsed(val windowDays: Int, val lastUsed: Long?) : Evidence

    /** 签名变了。[seenAt] 是我们发现的时间。 */
    data class SignatureChange(val old: Set<String>, val new: Set<String>, val seenAt: Long) : Evidence

    /** 安装来源。null 表示系统没有记录（通常是用电脑或文件管理器装的）。 */
    data class Installer(val packageName: String?) : Evidence

    /** 使用系统的共用 UID，并且常驻。 */
    data class PersistentSystemUid(val sharedUserId: String) : Evidence
}
