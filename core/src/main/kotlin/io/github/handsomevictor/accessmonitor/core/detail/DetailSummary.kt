package io.github.handsomevictor.accessmonitor.core.detail

import io.github.handsomevictor.accessmonitor.core.catalog.PermissionCatalog
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import java.util.EnumSet

/**
 * 详情页最上面的摘要: 一眼能看完的结论。细节在下面的各个分区里，这里不重复。
 *
 * 只数事实，不下"安全"或"危险"的结论: 没有提示不等于安全。
 */
data class DetailSummary(
    /** 没被标成"我信任"的提示有几条。 */
    val open: Int,

    /** 标了"我信任"的提示有几条。 */
    val trusted: Int,

    /** 没信任的提示里最严重的那一条。没有时是 null。 */
    val top: Alert?,

    /** 已经拿到权限的数据类别（含"所有文件"这类特殊权限），按类别的固定顺序。和应用列表那一行摘要的算法一样。 */
    val granted: List<DataCategory>,
) {
    /** 一条提示里摘要要用的部分。 */
    data class Alert(val rule: RuleId, val severity: Severity, val trusted: Boolean)

    companion object {
        /** 什么都没有时的摘要。 */
        val EMPTY = DetailSummary(open = 0, trusted = 0, top = null, granted = emptyList())

        /**
         * @param alerts 这个 App 的全部提示。
         * @param sections 详情页"权限"分区的内容。
         * @param special 开着的特殊权限。
         */
        fun build(alerts: List<Alert>, sections: PermissionSections, special: Collection<SpecialAccessType>): DetailSummary {
            val open = alerts.filterNot { it.trusted }
            val granted = EnumSet.noneOf(DataCategory::class.java)
            for (section in sections.categories) {
                if (section.permissions.any { it.granted }) granted += section.category
            }
            for (access in special) PermissionCatalog.categoryOf(access)?.let(granted::add)
            return DetailSummary(
                open = open.size,
                trusted = alerts.size - open.size,
                // 一样严重时取规则编号小的，和下面"提示"分区的顺序一致。
                top = open.sortedWith(compareByDescending<Alert> { it.severity }.thenBy { it.rule }).firstOrNull(),
                granted = granted.toList(),
            )
        }
    }
}
