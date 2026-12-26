package io.github.handsomevictor.accessmonitor.core.rules

import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity

/** 用户对"某个 App 的某条规则"的信任标记。 */
data class Trust(val packageName: String, val rule: RuleId)

/** 一个 App 的提示概况，用来给列表排序: 先比最高严重程度，再比条数。 */
data class FindingSummary(val highest: Severity?, val count: Int) : Comparable<FindingSummary> {
    override fun compareTo(other: FindingSummary): Int =
        compareValuesBy(this, other, { it.highest?.ordinal ?: -1 }, { it.count })
}

/** 对规则引擎结果的后处理。都不改变规则的计算结果。 */
object Findings {

    /**
     * 要提示给用户的那一部分: 去掉用户标了"我信任"的。
     * 被去掉的提示在详情页仍然可见，所以调用方要同时保留完整的结果。
     */
    fun toAlert(findings: List<Finding>, trusted: Set<Trust>): List<Finding> =
        findings.filterNot { Trust(it.packageName, it.rule) in trusted }

    /** 概况。不合成总分（见 docs/SPEC.md）。 */
    fun summary(findings: List<Finding>): FindingSummary =
        FindingSummary(findings.maxOfOrNull { it.severity }, findings.size)
}
