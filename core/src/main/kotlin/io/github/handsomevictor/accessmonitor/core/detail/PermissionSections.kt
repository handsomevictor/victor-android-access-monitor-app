package io.github.handsomevictor.accessmonitor.core.detail

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.catalog.PermissionCatalog
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import java.util.EnumMap

/** 详情页里的一项权限。 */
data class PermissionLine(
    val permission: String,
    val granted: Boolean,
    val protection: Protection,

    /** 我们最早看到它"未授予"的时间。已授予、或者没记过时是 null。 */
    val deniedSince: Long?,

    /** 它对应的敏感操作。没有对应的是 null。 */
    val op: String?,

    /** 那个操作的最近访问情况。没有记录、或者读不到访问记录时是 null（这两种由界面按数据源的状态区分）。 */
    val access: OpAccess?,
) {
    /** 系统只在 App 位于前台时放行（"仅使用期间"）。 */
    val foregroundOnly: Boolean get() = granted && access?.mode == OpMode.FOREGROUND
}

/** 一条访问记录，它对应的权限这个 App 没有申请（或者这类访问本来就不需要权限，比如读剪贴板）。 */
data class AccessLine(val op: String, val access: OpAccess)

/** 一类数据: 这个 App 申请的权限，和不挂在任何权限上的访问记录。 */
data class CategorySection(
    val category: DataCategory,
    val permissions: List<PermissionLine>,
    val accesses: List<AccessLine>,
)

/**
 * 详情页"权限"分区的内容。
 *
 * - [categories]: 归得了类的权限和访问记录，按类别的固定顺序。
 * - [otherDangerous]: 归不了类、但要用户同意的权限（比如发通知）。
 * - [rest]: 其余的权限（普通的、只有系统才拿得到的）。界面上默认折叠。
 */
data class PermissionSections(
    val categories: List<CategorySection>,
    val otherDangerous: List<PermissionLine>,
    val rest: List<PermissionLine>,
) {
    /** 一共多少项权限。 */
    val permissionCount: Int get() = categories.sumOf { it.permissions.size } + otherDangerous.size + rest.size

    companion object {
        private const val ANDROID_PREFIX = "android.permission."

        /**
         * 把一个 App 的权限和访问记录整理成分区。纯计算: 每项权限正好出现一次，每条有内容的访问记录正好出现一次。
         *
         * @param permissions 它申请的全部权限。
         * @param ops 各个敏感操作的最近情况，键是操作名。读不到访问记录时传 null。
         * @param deniedSince 权限名 → 最早看到它未授予的时间。
         */
        fun build(
            permissions: Map<String, PermissionState>,
            ops: Map<String, OpAccess>?,
            deniedSince: Map<String, Long>,
        ): PermissionSections {
            val byCategory = EnumMap<DataCategory, MutableList<PermissionLine>>(DataCategory::class.java)
            val otherDangerous = ArrayList<PermissionLine>()
            val rest = ArrayList<PermissionLine>()
            val attachedOps = HashSet<String>()
            for ((name, state) in permissions.entries.sortedBy { it.key }) {
                val op = PermissionCatalog.opOf(name)
                val access = op?.let { ops?.get(it) }
                if (access != null) attachedOps += op
                val line = PermissionLine(name, state.granted, state.protection, if (state.granted) null else deniedSince[name], op, access)
                val category = PermissionCatalog.categoryOf(name)
                when {
                    category != null -> byCategory.getOrPut(category) { ArrayList() } += line
                    state.protection == Protection.DANGEROUS -> otherDangerous += line
                    else -> rest += line
                }
            }
            val accesses = EnumMap<DataCategory, MutableList<AccessLine>>(DataCategory::class.java)
            for ((op, access) in ops.orEmpty().entries.sortedBy { it.key }) {
                if (op in attachedOps) continue
                val category = OpCatalog.categoryOf(op) ?: continue
                // 只有模式、没有任何时间的记录不说明什么，不列。
                if (access.lastAccess == null && access.lastReject == null && !access.running) continue
                accesses.getOrPut(category) { ArrayList() } += AccessLine(op, access)
            }
            val categories = DataCategory.entries.mapNotNull { category ->
                val lines = byCategory[category].orEmpty()
                val records = accesses[category].orEmpty()
                if (lines.isEmpty() && records.isEmpty()) null else CategorySection(category, lines, records)
            }
            return PermissionSections(categories, otherDangerous, rest)
        }

        /** 权限的短名字: 系统自带的权限去掉 `android.permission.` 前缀，别的原样。 */
        fun shortName(permission: String): String = permission.removePrefix(ANDROID_PREFIX)
    }
}
