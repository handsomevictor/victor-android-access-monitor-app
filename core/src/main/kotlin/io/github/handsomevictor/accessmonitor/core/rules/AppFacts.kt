package io.github.handsomevictor.accessmonitor.core.rules

import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.UsageDay

/**
 * 规则引擎的输入: 关于一个 App 的全部事实。
 *
 * 读不到的数据用 null 表示（没授权或出错），不能用空表代替。
 * 规则遇到 null 就不下结论: "不知道"不等于"没有"。
 */
data class AppFacts(
    val state: AppState,

    /** 计算规则的时刻。规则里所有"最近 N 天"都从它往回算。 */
    val now: Long,

    /**
     * 这个 App 最近的变化记录（动态页的数据）。至少要包含最近 30 天的。
     * 必须包含这一次刷新刚发现的变化: R20 靠它知道"刚被换掉的默认短信应用"。
     */
    val recentChanges: List<TimedChange> = emptyList(),

    /** 各个敏感操作的最近情况，键是操作名。null: 没有读访问记录的授权。 */
    val ops: Map<String, OpAccess>? = null,

    /**
     * 这个 App 的访问时间线，至少包含最近 7 天的。
     * [ops] 里出现过的每一次访问，刷新流程都会记进时间线。
     */
    val opEvents: List<OpEvent> = emptyList(),

    /**
     * 权限名 → 我们最早看到它"未授予"的时间（从那以后每次看都是未授予）。
     * 权限一旦被看到已授予，这一项就清掉，下次再未授予时重新记。
     */
    val deniedSince: Map<String, Long> = emptyMap(),

    /** 使用情况和流量。null: 没有"使用情况访问"的授权。 */
    val usage: UsageFacts? = null,

    /**
     * 这次有没有读到特殊权限和默认应用。没读到时，[state] 里的是上一次的值。
     * R20 要的是 [RuleThresholds.SMS_SENDING_DEFAULTS] 里的每一项这次都读到了。
     */
    val specialAccessKnown: Boolean = true,

    /**
     * 最近这一段"每次刷新都读到了这个 App 的特殊权限和默认应用"是从什么时候开始的。
     * 中间有一次没读到，就在下一次读到时重新记（和 [deniedSince] 同一个道理）。
     * null: 不知道。R20 用它当"从这以后每次看它都不是默认短信应用、也不是默认电话应用"的起点。
     */
    val specialAccessSince: Long? = null,
)

/** 一条变化记录和我们发现它的时间。 */
data class TimedChange(val time: Long, val event: ChangeEvent)

/** 一个 App 的使用情况和流量。 */
data class UsageFacts(
    /**
     * 从什么时候起，下面的记录是完整的。
     * 早于它的时间段我们不知道 App 有没有被用过，规则不能当成"没用过"。
     */
    val knownSince: Long,

    /** 用户最后一次打开这个 App 的时间。在已知的时间段里从没打开过时是 null。 */
    val lastUsed: Long?,

    /** 按天的使用情况。 */
    val days: List<UsageDay>,

    /** 这个 App 所在 UID 的流量。 */
    val net: List<NetUsage>,

    /**
     * 这个 UID 是否由多个 App 共用。
     * 共用时流量分不清是谁的，和流量有关的规则都不下结论。
     */
    val uidShared: Boolean,
)
