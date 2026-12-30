package io.github.handsomevictor.accessmonitor.core.feed

import io.github.handsomevictor.accessmonitor.core.catalog.PackageCatalog
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType

/**
 * 动态页的一条变化对应哪条提示规则、标什么级别。
 *
 * 只收"这件事一发生，那条规则就一定命中"的对应关系，这样行上的标记和详情页里那条提示的级别对得上:
 * - 签名整个换了 → R04。
 * - 新开启一项特殊权限 → 只看"开着"这一个条件的那几条规则（见 [SPECIAL_RULES]）。
 *
 * 还要看别的条件的规则不在这里: 输入法（还要是第三方、能联网）、新授予的权限（还要看是不是仍然授予着、过了几天）、
 * 后台访问（只看最近 24 小时）。光凭一条变化记录定不了它们命不命中，标了会和详情页对不上。
 */
object FeedLevels {

    /** 新开启时一定命中一条规则的特殊权限，和那条规则。 */
    val SPECIAL_RULES: Map<SpecialAccessType, RuleId> = mapOf(
        SpecialAccessType.ACCESSIBILITY to RuleId.R05,
        SpecialAccessType.NOTIFICATION_LISTENER to RuleId.R06,
        SpecialAccessType.DEVICE_ADMIN to RuleId.R07,
        SpecialAccessType.ALL_FILES to RuleId.R09,
        SpecialAccessType.OVERLAY to RuleId.R14,
        SpecialAccessType.USAGE_ACCESS to RuleId.R16,
    )

    /** 这条变化对应的规则。没有对应的是 null。 */
    fun ruleOf(change: FeedChange): RuleId? = when (change) {
        is FeedChange.Signature -> RuleId.R04.takeIf { change.shift == SignatureShift.REPLACED }
        // 关掉一项特殊权限不对应任何提示。
        is FeedChange.Special -> SPECIAL_RULES[change.type].takeIf { change.enabled }
        else -> null
    }

    /**
     * 这条变化的行上标什么级别。没有对应规则的不标（null）。
     *
     * 和规则引擎标的一样: 系统核心组件一律是"信息"，别的是那条规则本来的级别。
     *
     * @param isSystem 这个 App 是不是系统预装的。不知道时（已经卸载、查不到记录）按不是算。
     */
    fun severityOf(change: FeedChange, packageName: String, isSystem: Boolean): Severity? {
        val rule = ruleOf(change) ?: return null
        return if (PackageCatalog.isCoreComponent(packageName, isSystem)) Severity.INFO else rule.severity
    }
}
