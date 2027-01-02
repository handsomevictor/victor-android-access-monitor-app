package io.github.handsomevictor.accessmonitor.core.detail

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.RuleId

/**
 * 一项权限关着，手机却记着它对应的数据被用过: 这一行下面补哪一句。
 *
 * 两行事实摆在一起看着矛盾，不补一句的话，用户要么白担心，要么对不上页面上面的提示。
 */
enum class DeniedAccessNote {
    /** 这次访问已经列进"权限关着，却有访问记录"那条提示: 指过去，不重复解释。 */
    SEE_ALERT,

    /**
     * 这类数据没有权限就用不了，记着的访问都不晚于我们最早看到权限关着的时间（或者没记过那个时间）:
     * 说它可能是权限还开着时用的。
     */
    MAYBE_EARLIER,

    /**
     * 这类数据没有权限就用不了，有访问晚于我们最早看到权限关着的时间，规则却没有为它出提示:
     * 不能再说"可能是关掉之前用的"。只说规则没有把握，所以没列进提示。
     */
    LATER_UNSURE,

    /** 这类数据不靠这项权限也有正当的办法用到: 这样的记录不说明什么，规则也不会为它出提示。 */
    NOT_REQUIRED,
}

/** 详情页上"要不要多补一句说明"的判断。纯计算。 */
object DetailNotes {

    /**
     * [line] 下面要不要补一句，补哪一句。只有"未授予，并且有访问时间（或者正在使用）"的行才补。
     * 只有"被系统拒绝"的时间不算: 它没有用成，和权限关着不矛盾。
     *
     * @param alerted 已经列进"权限关着，却有访问记录"那条提示的操作（见 [deniedAccessAlerted]）。
     */
    fun deniedAccess(line: PermissionLine, alerted: Set<String>): DeniedAccessNote? {
        if (line.granted) return null
        val op = line.op ?: return null
        val access = line.access ?: return null
        if (access.lastAccess == null && !access.running) return null
        return when (op) {
            in alerted -> DeniedAccessNote.SEE_ALERT
            in OpCatalog.GATING_PERMISSIONS ->
                if (usedAfterSeenOff(access, line.deniedSince)) DeniedAccessNote.LATER_UNSURE else DeniedAccessNote.MAYBE_EARLIER
            else -> DeniedAccessNote.NOT_REQUIRED
        }
    }

    /**
     * 有没有访问晚于 [seenOff]（我们最早看到权限关着的时间）。没记过那个时间时分不出先后，算没有。
     *
     * 和规则的比法一样: 同一刻不算之后。"正在使用"说的是最近一次检查时的情况，不早于 [seenOff]，算之后。
     */
    private fun usedAfterSeenOff(access: OpAccess, seenOff: Long?): Boolean {
        if (seenOff == null) return false
        if (access.running) return true
        val foreground = access.lastAccessForeground
        val background = access.lastAccessBackground
        return (foreground != null && foreground > seenOff) || (background != null && background > seenOff)
    }

    /**
     * "权限关着，却有访问记录"那条提示点到了哪些操作。没有这条提示时是空的。
     *
     * 别的规则也拿访问当依据（比如"在后台用过位置"），那些不是"关着却用了"，不算在内。
     */
    fun deniedAccessAlerted(findings: List<Finding>): Set<String> =
        findings.asSequence()
            .filter { it.rule == RuleId.R19 }
            .flatMap { it.evidence }
            .filterIsInstance<Evidence.Access>()
            .map { it.op }
            .toSet()
}
