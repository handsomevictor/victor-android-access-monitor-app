package io.github.handsomevictor.accessmonitor.core.list

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.catalog.PermissionCatalog
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.rules.FindingSummary
import io.github.handsomevictor.accessmonitor.core.rules.Findings
import java.util.EnumMap
import java.util.EnumSet
import java.util.Locale

/** 应用列表里的一行。只放筛选、排序和显示一行摘要用得到的东西。 */
data class AppListItem(
    val packageName: String,
    val uid: Int,
    val label: String,

    /** 只用来区分图标的缓存。 */
    val versionCode: Long,
    val isSystem: Boolean,
    val hasLauncher: Boolean,
    val firstInstall: Long,

    /** 要提示的那些提示的概况（不含用户标了"我信任"的）。 */
    val findings: FindingSummary,

    /** 它拿到了哪几类数据的权限（含特殊权限）。 */
    val granted: Set<DataCategory>,

    /** 各类数据最近一次访问的时间。没访问过的类别不在里面。 */
    val lastAccess: Map<DataCategory, Long>,

    /** 统计窗口里的后台流量（字节）。没有记录时是 null；读不到流量时每一行都是 null，原因由界面另外说明。 */
    val backgroundBytes: Long?,

    /** 和别的 App 共用一个 UID。这时流量是几个 App 加在一起的，分不开。 */
    val sharedUid: Boolean,
) {
    /** 显示用的名称。App 没有名称时用包名。 */
    val displayName: String get() = label.ifBlank { packageName }

    /** 最近一次访问任何一类数据的时间。 */
    val latestAccess: Long? get() = lastAccess.values.maxOrNull()
}

enum class AppKind { USER, SYSTEM }

enum class AppSort {
    /** 提示严重程度（默认）: 先比最高的严重程度，再比条数。 */
    SEVERITY,
    NAME,

    /** 后台流量，多的在前。 */
    BACKGROUND_TRAFFIC,

    /** 最近访问时间，新的在前。 */
    LAST_ACCESS,

    /** 安装时间，新装的在前。 */
    INSTALLED,
}

/**
 * 应用列表的筛选条件。
 *
 * 不同的条件要同时满足。[kinds]、[granted]、[accessed] 各自是一组多选: 一组里选了几项，符合其中一项就算；一项都没选等于不筛。
 */
data class AppFilter(
    /** 搜索的文字，按名称和包名找，不分大小写。 */
    val query: String = "",
    val kinds: Set<AppKind> = emptySet(),

    /** 只看有提示的。 */
    val withFindings: Boolean = false,

    /** 只看没有桌面图标的。 */
    val noLauncher: Boolean = false,

    /** 只看有这几类权限的。 */
    val granted: Set<DataCategory> = emptySet(),

    /** 只看最近访问过这几类数据的。 */
    val accessed: Set<DataCategory> = emptySet(),
) {
    /** 开着几组筛选（不算搜索）。 */
    val activeCount: Int
        get() = listOf(kinds.isNotEmpty(), withFindings, noLauncher, granted.isNotEmpty(), accessed.isNotEmpty()).count { it }

    /** 有没有开着的筛选（不算搜索）。 */
    val isActive: Boolean get() = activeCount > 0
}

/** 应用列表的筛选和排序。纯计算，同样的输入一定得到同样的结果。 */
object AppList {

    /** "最近访问"指多久以内。 */
    const val RECENT_ACCESS_WINDOW_MS: Long = 24L * 60 * 60 * 1000

    /** 一行摘要里的后台流量统计几天。 */
    const val TRAFFIC_WINDOW_DAYS: Int = 7

    /**
     * 筛选再排序。
     *
     * @param recentSince "最近访问"从什么时间算起（含）。
     * @param names 名称怎么比。界面传按当前语言排序的比较器；默认不分大小写按字符比。
     */
    fun apply(
        items: List<AppListItem>,
        filter: AppFilter,
        sort: AppSort,
        recentSince: Long,
        names: Comparator<String> = String.CASE_INSENSITIVE_ORDER,
    ): List<AppListItem> = items.filter { matches(it, filter, recentSince) }.sortedWith(order(sort, names))

    /** [item] 符不符合 [filter]。 */
    fun matches(item: AppListItem, filter: AppFilter, recentSince: Long): Boolean {
        val query = filter.query.trim().lowercase(Locale.ROOT)
        if (query.isNotEmpty() &&
            !item.label.lowercase(Locale.ROOT).contains(query) &&
            !item.packageName.lowercase(Locale.ROOT).contains(query)
        ) {
            return false
        }
        if (filter.kinds.isNotEmpty() && (if (item.isSystem) AppKind.SYSTEM else AppKind.USER) !in filter.kinds) return false
        if (filter.withFindings && item.findings.count == 0) return false
        if (filter.noLauncher && item.hasLauncher) return false
        if (filter.granted.isNotEmpty() && filter.granted.none { it in item.granted }) return false
        if (filter.accessed.isNotEmpty() && filter.accessed.none { (item.lastAccess[it] ?: Long.MIN_VALUE) >= recentSince }) return false
        return true
    }

    /** 排序用的比较器。分不出先后时按名称，再按包名，所以结果和输入的顺序无关。 */
    fun order(sort: AppSort, names: Comparator<String> = String.CASE_INSENSITIVE_ORDER): Comparator<AppListItem> {
        val byName = compareBy<AppListItem, String>(names) { it.displayName }.thenBy { it.packageName }
        val first: Comparator<AppListItem>? = when (sort) {
            AppSort.SEVERITY -> compareByDescending { it.findings }
            AppSort.NAME -> null
            AppSort.BACKGROUND_TRAFFIC -> compareByDescending { it.backgroundBytes ?: -1L }
            AppSort.LAST_ACCESS -> compareByDescending { it.latestAccess ?: Long.MIN_VALUE }
            AppSort.INSTALLED -> compareByDescending { it.firstInstall }
        }
        return first?.then(byName) ?: byName
    }

    /**
     * 从各项数据拼出一行。
     *
     * @param alerts 这个 App 要提示的提示（已经去掉了用户信任的）。
     * @param grantedPermissions 它已授予的权限名。不在 [PermissionCatalog] 里的不算。
     * @param ops 它各个敏感操作的最近访问情况，键是操作名。
     */
    fun item(
        app: AppRecord,
        alerts: List<Finding>,
        grantedPermissions: Collection<String>,
        specialAccess: Set<SpecialAccessType>,
        ops: Map<String, OpAccess>,
        backgroundBytes: Long?,
        sharedUid: Boolean,
    ): AppListItem {
        val granted = EnumSet.noneOf(DataCategory::class.java)
        for (permission in grantedPermissions) PermissionCatalog.categoryOf(permission)?.let(granted::add)
        for (access in specialAccess) PermissionCatalog.categoryOf(access)?.let(granted::add)
        val lastAccess = EnumMap<DataCategory, Long>(DataCategory::class.java)
        for ((op, access) in ops) {
            val category = OpCatalog.categoryOf(op) ?: continue
            val time = access.lastAccess ?: continue
            val known = lastAccess[category]
            if (known == null || time > known) lastAccess[category] = time
        }
        return AppListItem(
            packageName = app.packageName,
            uid = app.uid,
            label = app.label,
            versionCode = app.versionCode,
            isSystem = app.isSystem,
            hasLauncher = app.hasLauncher,
            firstInstall = app.firstInstall,
            findings = Findings.summary(alerts),
            granted = granted,
            lastAccess = lastAccess,
            backgroundBytes = backgroundBytes,
            sharedUid = sharedUid,
        )
    }
}
