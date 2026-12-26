package io.github.handsomevictor.accessmonitor.core.feed

import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.rules.signerReplaced
import java.time.Instant
import java.time.ZoneId

/** 动态页按类型筛选时的类型。一条记录正好属于一种。 */
enum class FeedKind { INSTALL, UPDATE, PERMISSION, SIGNATURE, BACKGROUND_ACCESS, INFO }

/** 一个版本: 名字（App 可以不写）和版本号。 */
data class FeedVersion(val name: String?, val code: Long)

/** 一批权限是怎么变的。 */
enum class PermissionShift {
    /** 新申请，而且已经授予。 */
    REQUESTED_GRANTED,

    /** 新申请，还没授予。 */
    REQUESTED,

    /** 原来没授予，现在授予了。 */
    GRANTED,

    /** 原来授予了，现在没有了。 */
    REVOKED,

    /** 不再申请。 */
    DROPPED,

    /** 授予情况没变，变的是别的（比如权限的保护级别）。 */
    OTHER,
}

/** 签名是怎么变的。只有 [REPLACED] 是规则 R04 说的"换了签名"。 */
enum class SignatureShift {
    /** 两次都读到了，没有一个共同的签名者。 */
    REPLACED,

    /** 多了或少了签名者，至少有一个没变。 */
    PARTIAL,

    /** 上一次没读到，这一次读到了。 */
    FIRST_READ,

    /** 上一次读到了，这一次没读到。 */
    UNREAD,
}

/** 基本信息里变了的一项。 */
sealed interface InfoDetail {
    data class Renamed(val from: String, val to: String) : InfoDetail

    /** 桌面图标有了（true）或者没有了。 */
    data class Launcher(val present: Boolean) : InfoDetail

    /** 安装来源变了。null 是系统不再有记录。 */
    data class Installer(val packageName: String?) : InfoDetail

    /** 别的技术信息变了（界面上不逐项列）。 */
    data object Other : InfoDetail
}

/** 动态页一行要说的事。界面按它写成一句话。 */
sealed interface FeedChange {
    val kind: FeedKind

    data class Installed(val version: FeedVersion) : FeedChange {
        override val kind: FeedKind get() = FeedKind.INSTALL
    }

    data object Removed : FeedChange {
        override val kind: FeedKind get() = FeedKind.INSTALL
    }

    /** 已更新。[from] 和 [to] 相同是重装了同一个版本。 */
    data class Updated(val from: FeedVersion, val to: FeedVersion) : FeedChange {
        override val kind: FeedKind get() = FeedKind.UPDATE
    }

    data class Info(val details: List<InfoDetail>) : FeedChange {
        override val kind: FeedKind get() = FeedKind.INFO
    }

    data class Signature(val shift: SignatureShift, val old: Set<String>, val new: Set<String>) : FeedChange {
        override val kind: FeedKind get() = FeedKind.SIGNATURE
    }

    /** 同一次检查里、同一个 App、同一种变法的权限合成一行。[permissions] 按名字排序。 */
    data class Permissions(val shift: PermissionShift, val permissions: List<String>) : FeedChange {
        override val kind: FeedKind get() = FeedKind.PERMISSION
    }

    data class Special(val type: SpecialAccessType, val enabled: Boolean) : FeedChange {
        override val kind: FeedKind get() = FeedKind.PERMISSION
    }

    data class BackgroundAccess(val category: DataCategory, val op: String, val time: Long) : FeedChange {
        override val kind: FeedKind get() = FeedKind.BACKGROUND_ACCESS
    }
}

/** 数据库里的一条变化: 编号、记下它的时间、内容。 */
data class RecordedChange(val id: Long, val time: Long, val event: ChangeEvent)

/** 动态页的一行。[id] 是它包含的变化里编号最大的那个，所以后来再有新的变化时它不会变。 */
data class FeedEntry(val id: Long, val time: Long, val packageName: String, val change: FeedChange)

/**
 * 把变化记录整理成动态页的行。纯函数，结果和输入的顺序无关。
 *
 * 一个 App 更新一次可能一下多出十几项权限: 逐条列会把别的变化挤出屏幕，
 * 所以同一次检查里、同一个 App、同一种变法的权限合成一行。别的变化一条一行。
 */
object FeedEntries {

    /** 新的在前（时间相同时编号大的在前）。 */
    fun of(changes: List<RecordedChange>): List<FeedEntry> {
        val sorted = changes.sortedWith(compareByDescending<RecordedChange> { it.time }.thenByDescending { it.id })
        val batches = HashMap<Batch, MutableList<String>>()
        val entries = sorted.mapNotNull { recorded ->
            changeOf(recorded, batches)?.let { FeedEntry(recorded.id, recorded.time, recorded.event.packageName, it) }
        }
        // 一批权限的名字到这里才收齐。
        return entries.map { entry ->
            val change = entry.change
            if (change is FeedChange.Permissions) {
                val names = batches.getValue(Batch(entry.time, entry.packageName, change.shift))
                entry.copy(change = change.copy(permissions = names.sorted()))
            } else {
                entry
            }
        }
    }

    /**
     * 每个包名最近一次记下的基本信息。已经卸载的 App 在"已装的 App"里查不到，名称从这里找。
     * 只有权限这类变化、没有带基本信息的记录时，这里没有它。
     */
    fun records(changes: List<RecordedChange>): Map<String, AppRecord> {
        val newest = changes.sortedWith(compareByDescending<RecordedChange> { it.time }.thenByDescending { it.id })
        val records = HashMap<String, AppRecord>()
        for (recorded in newest) {
            val record = when (val event = recorded.event) {
                is ChangeEvent.Installed -> event.app.app
                is ChangeEvent.Removed -> event.app
                is ChangeEvent.Updated -> event.new
                is ChangeEvent.InfoChanged -> event.new
                else -> null
            }
            if (record != null) records.putIfAbsent(record.packageName, record)
        }
        return records
    }

    /** [time] 在 [zone] 时区是哪一天（从 1970-01-01 起的第几天）。动态页按它分组。 */
    fun dayOf(time: Long, zone: ZoneId): Long = Instant.ofEpochMilli(time).atZone(zone).toLocalDate().toEpochDay()

    fun shiftOf(event: ChangeEvent.PermissionChanged): PermissionShift = when {
        event.old == null && event.new?.granted == true -> PermissionShift.REQUESTED_GRANTED
        event.old == null -> PermissionShift.REQUESTED
        event.new == null -> PermissionShift.DROPPED
        event.newlyGranted -> PermissionShift.GRANTED
        event.revoked -> PermissionShift.REVOKED
        else -> PermissionShift.OTHER
    }

    fun shiftOf(old: Set<String>, new: Set<String>): SignatureShift = when {
        signerReplaced(old, new) -> SignatureShift.REPLACED
        old.isEmpty() -> SignatureShift.FIRST_READ
        new.isEmpty() -> SignatureShift.UNREAD
        else -> SignatureShift.PARTIAL
    }

    private data class Batch(val time: Long, val packageName: String, val shift: PermissionShift)

    private fun versionOf(app: AppRecord) = FeedVersion(app.versionName?.takeIf { it.isNotBlank() }, app.versionCode)

    /**
     * 这条变化在动态页上是什么。不单独占一行时是 null:
     * 并进了前面那一批权限里（名字记在 [batches] 里），或者没有可说的（见 [infoDetails]）。
     */
    private fun changeOf(recorded: RecordedChange, batches: MutableMap<Batch, MutableList<String>>): FeedChange? =
        when (val event = recorded.event) {
            is ChangeEvent.Installed -> FeedChange.Installed(versionOf(event.app.app))
            is ChangeEvent.Removed -> FeedChange.Removed
            is ChangeEvent.Updated -> FeedChange.Updated(versionOf(event.old), versionOf(event.new))
            is ChangeEvent.InfoChanged -> infoDetails(event.old, event.new).takeIf { it.isNotEmpty() }?.let(FeedChange::Info)
            is ChangeEvent.SignatureChanged -> FeedChange.Signature(shiftOf(event.old, event.new), event.old, event.new)
            is ChangeEvent.SpecialAccessChanged -> FeedChange.Special(event.type, event.enabled)
            is ChangeEvent.FirstBackgroundAccess -> FeedChange.BackgroundAccess(event.category, event.op, event.time)
            is ChangeEvent.PermissionChanged -> {
                val batch = Batch(recorded.time, event.packageName, shiftOf(event))
                val names = batches[batch]
                if (names == null) {
                    batches[batch] = mutableListOf(event.permission)
                    FeedChange.Permissions(batch.shift, emptyList())
                } else {
                    names += event.permission
                    null
                }
            }
        }

    /**
     * 基本信息里变了哪几项。
     *
     * 只有签名变了时是空的: 签名的变化另有一条记录写明新旧签名，这里不再重复一行"信息变了"。
     */
    private fun infoDetails(old: AppRecord, new: AppRecord): List<InfoDetail> = buildList {
        val before = old.label.ifBlank { old.packageName }
        val after = new.label.ifBlank { new.packageName }
        if (before != after) add(InfoDetail.Renamed(before, after))
        if (old.hasLauncher != new.hasLauncher) add(InfoDetail.Launcher(new.hasLauncher))
        if (old.installer != new.installer) add(InfoDetail.Installer(new.installer))
        val rest = old.copy(label = new.label, hasLauncher = new.hasLauncher, installer = new.installer, signingSha256 = new.signingSha256)
        if (rest != new) add(InfoDetail.Other)
    }
}
