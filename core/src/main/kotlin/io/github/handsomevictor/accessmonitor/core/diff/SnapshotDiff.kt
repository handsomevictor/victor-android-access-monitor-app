package io.github.handsomevictor.accessmonitor.core.diff

import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.Snapshot

/**
 * 快照比对: 找出两次快照之间变了什么。纯函数。
 *
 * 结果的顺序是确定的: 先按包名，同一个包里按"基本信息 → 签名 → 权限（按名字）→ 特殊权限"。
 * 输入里 App 的顺序不影响结果。
 */
object SnapshotDiff {

    fun diff(old: Snapshot, new: Snapshot): List<ChangeEvent> {
        val before = old.byPackage()
        val after = new.byPackage()
        val events = ArrayList<ChangeEvent>()
        for (name in (before.keys + after.keys).sorted()) {
            val a = before[name]
            val b = after[name]
            when {
                a == null && b != null -> events += ChangeEvent.Installed(b)
                a != null && b == null -> events += ChangeEvent.Removed(a.app)
                a != null && b != null -> diffApp(a, b, events)
            }
        }
        return events
    }

    private fun diffApp(a: AppState, b: AppState, out: MutableList<ChangeEvent>) {
        val name = b.packageName
        if (a.app != b.app) {
            val updated = a.app.versionCode != b.app.versionCode || a.app.lastUpdate != b.app.lastUpdate
            out += if (updated) ChangeEvent.Updated(a.app, b.app) else ChangeEvent.InfoChanged(a.app, b.app)
            if (a.app.signingSha256 != b.app.signingSha256) {
                out += ChangeEvent.SignatureChanged(name, a.app.signingSha256, b.app.signingSha256)
            }
        }
        for (permission in (a.permissions.keys + b.permissions.keys).sorted()) {
            val before = a.permissions[permission]
            val after = b.permissions[permission]
            if (before != after) out += ChangeEvent.PermissionChanged(name, permission, before, after)
        }
        for (type in (a.specialAccess + b.specialAccess).sorted()) {
            val enabled = type in b.specialAccess
            if (enabled != (type in a.specialAccess)) out += ChangeEvent.SpecialAccessChanged(name, type, enabled)
        }
    }

    /**
     * 把 [events] 应用到 [base] 上，得到时间为 [time] 的新快照。
     *
     * 对 [diff] 的结果满足: `apply(a, diff(a, b), b.time)` 和 `b` 的内容相同（App 的顺序按包名排）。
     * 事件和 [base] 对不上时（比如修改一个不存在的 App）抛 [IllegalArgumentException]。
     */
    fun apply(base: Snapshot, events: List<ChangeEvent>, time: Long): Snapshot {
        val apps = HashMap(base.byPackage())
        for (event in events) {
            val name = event.packageName
            when (event) {
                is ChangeEvent.Installed -> {
                    require(name !in apps) { "已经存在: $name" }
                    apps[name] = event.app
                }
                is ChangeEvent.Removed -> requireNotNull(apps.remove(name)) { "不存在: $name" }
                is ChangeEvent.Updated -> apps[name] = existing(apps, name).copy(app = event.new)
                is ChangeEvent.InfoChanged -> apps[name] = existing(apps, name).copy(app = event.new)
                is ChangeEvent.PermissionChanged -> {
                    val app = existing(apps, name)
                    val permissions = if (event.new == null) {
                        app.permissions - event.permission
                    } else {
                        app.permissions + (event.permission to event.new)
                    }
                    apps[name] = app.copy(permissions = permissions)
                }
                is ChangeEvent.SpecialAccessChanged -> {
                    val app = existing(apps, name)
                    val access = if (event.enabled) app.specialAccess + event.type else app.specialAccess - event.type
                    apps[name] = app.copy(specialAccess = access)
                }
                // 这两种不改变状态: 签名已经包含在 Updated / InfoChanged 里；后台访问不属于状态。
                is ChangeEvent.SignatureChanged, is ChangeEvent.FirstBackgroundAccess -> Unit
            }
        }
        return Snapshot(time, apps.values.sortedBy { it.packageName })
    }

    private fun existing(apps: Map<String, AppState>, name: String): AppState =
        requireNotNull(apps[name]) { "不存在: $name" }
}
