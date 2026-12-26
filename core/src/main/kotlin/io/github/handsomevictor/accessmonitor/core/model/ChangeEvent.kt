package io.github.handsomevictor.accessmonitor.core.model

/**
 * 两次快照之间发生的一件事。动态页显示的就是它。
 *
 * 快照比对产生的事件合起来是无损的: 把它们应用到旧快照上，能得到新快照
 * （[FirstBackgroundAccess] 和 [SignatureChanged] 除外，见各自的说明）。
 */
sealed interface ChangeEvent {
    val packageName: String

    /** 新安装。带着它当时的全部状态，所以它的权限不再单独出事件。 */
    data class Installed(val app: AppState) : ChangeEvent {
        override val packageName: String get() = app.packageName
    }

    /** 已卸载。 */
    data class Removed(val app: AppRecord) : ChangeEvent {
        override val packageName: String get() = app.packageName
    }

    /** 已更新: 版本号或最近更新时间变了。[new] 是更新后的全部基本信息。 */
    data class Updated(val old: AppRecord, val new: AppRecord) : ChangeEvent {
        override val packageName: String get() = new.packageName
    }

    /** 版本没变，但其他基本信息变了（比如名称、桌面图标、安装来源）。 */
    data class InfoChanged(val old: AppRecord, val new: AppRecord) : ChangeEvent {
        override val packageName: String get() = new.packageName
    }

    /**
     * 两次快照里的签名不一样。任何差异都出这个事件，包括有一次没读到、多了或少了一个签名者:
     * 变化记录要保留全部事实。算不算"换了签名"（严重）由规则 R04 判断，不由这个事件决定。
     *
     * 它是额外的提醒: 新的签名已经包含在同时出现的 [Updated] 或 [InfoChanged] 里。
     */
    data class SignatureChanged(
        override val packageName: String,
        val old: Set<String>,
        val new: Set<String>,
    ) : ChangeEvent

    /**
     * 一项权限的状态变了。
     *
     * [old] 为 null: 新申请的权限。[new] 为 null: 不再申请。
     */
    data class PermissionChanged(
        override val packageName: String,
        val permission: String,
        val old: PermissionState?,
        val new: PermissionState?,
    ) : ChangeEvent {
        init {
            require(old != null || new != null) { "old 和 new 不能都是 null" }
            require(old != new) { "old 和 new 相同，不是变化" }
        }

        /** 清单里新申请的。 */
        val newlyRequested: Boolean get() = old == null

        /** 之前没有授予，现在授予了（包括新申请时就已授予）。 */
        val newlyGranted: Boolean get() = new?.granted == true && old?.granted != true

        /** 之前授予了，现在没有了（被撤销，或者不再申请）。 */
        val revoked: Boolean get() = old?.granted == true && new?.granted != true
    }

    /** 一项特殊权限被启用或关闭。 */
    data class SpecialAccessChanged(
        override val packageName: String,
        val type: SpecialAccessType,
        val enabled: Boolean,
    ) : ChangeEvent

    /**
     * 第一次看到这个 App 在后台访问某类敏感数据。
     *
     * 它来自访问记录的比对，不是状态的一部分，应用事件时跳过。
     */
    data class FirstBackgroundAccess(
        override val packageName: String,
        val category: DataCategory,
        val op: String,
        val time: Long,
    ) : ChangeEvent
}
