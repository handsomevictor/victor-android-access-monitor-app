package io.github.handsomevictor.accessmonitor.core.diff

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.OpEventSource

/**
 * 靠快照搭时间线（docs/DATA_SOURCES.md 的方案 H2）。
 *
 * 系统只告诉我们每个操作"最近一次"访问的时间。每次刷新时和上一次读到的比一下，
 * 时间变新了，就说明这期间至少发生过一次访问，记成时间线上的一个点。
 * 两次刷新之间的多次访问只能看到最后一次，所以时间线的精度取决于刷新的频率。
 */
object OpTimeline {

    /**
     * 比较一个 App 前后两次的访问记录，返回新发现的访问，按时间排序。
     *
     * 前台和后台分开比。时间没变、变旧或者消失了，都不产生事件。
     * 第一次读到（[old] 是空的）时，已有的每个时间各算一次访问。
     */
    fun infer(packageName: String, old: Map<String, OpAccess>, new: Map<String, OpAccess>): List<OpEvent> {
        val events = ArrayList<OpEvent>()
        for ((op, access) in new) {
            val before = old[op]
            for (background in listOf(false, true)) {
                val time = if (background) access.lastAccessBackground else access.lastAccessForeground
                val previous = if (background) before?.lastAccessBackground else before?.lastAccessForeground
                if (time == null || (previous != null && time <= previous)) continue
                // 时长是"最近一次访问"的，只有这个点就是最近一次访问时才能用。
                val duration = access.lastDurationMs?.takeIf { it >= 0 && access.lastAccess == time }
                events += OpEvent(packageName, op, time, background, OpEventSource.SNAPSHOT, duration)
            }
        }
        return events.sortedWith(compareBy({ it.time }, { it.op }, { it.background }))
    }

    /**
     * 找出"第一次在后台访问某类敏感数据"。
     *
     * [seenBefore] 是这个 App 以前已经出现过后台访问的类别（来自数据库里的时间线）。
     * [events] 是这次新发现的访问（[infer] 的结果）。每个新类别只报一次，取最早的那次访问。
     *
     * 调用方注意: 第一次读到访问记录时（刚授权，没有可比的旧数据）不要调用它，
     * 否则已有的全部后台访问都会被报成"第一次"。
     */
    fun firstBackgroundAccesses(seenBefore: Set<DataCategory>, events: List<OpEvent>): List<ChangeEvent.FirstBackgroundAccess> {
        val first = LinkedHashMap<Pair<String, DataCategory>, OpEvent>()
        for (event in events.sortedWith(compareBy({ it.time }, { it.op }))) {
            if (!event.background) continue
            val category = OpCatalog.categoryOf(event.op) ?: continue
            if (category in seenBefore) continue
            first.putIfAbsent(event.packageName to category, event)
        }
        return first.map { (key, event) -> ChangeEvent.FirstBackgroundAccess(key.first, key.second, event.op, event.time) }
    }
}
