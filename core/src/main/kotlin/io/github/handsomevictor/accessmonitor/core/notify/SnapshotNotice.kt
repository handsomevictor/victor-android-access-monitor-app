package io.github.handsomevictor.accessmonitor.core.notify

import io.github.handsomevictor.accessmonitor.core.feed.FeedChange
import io.github.handsomevictor.accessmonitor.core.feed.PermissionShift
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.rules.Trust
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets

/**
 * 定时快照发现哪几种情况时发通知（docs/SPEC.md 的"通知"）。按要紧的程度排，最要紧的在前。
 *
 * 用户可以在设置里逐种关掉。不在这里的情况（包括规则 R21）一律不通知，只在界面上看得到。
 */
enum class NoticeKind {
    /** 权限关着，系统却记到了访问（规则 R19）。 */
    DENIED_ACCESS,

    /** 不是默认短信应用，却发了短信（规则 R20）。 */
    SMS_SENT,

    /** 签名整个换了（规则 R04）。只是多了或少了签名者、有一次没读到的不算。 */
    SIGNATURE_REPLACED,

    /** 新启用了特殊权限（只算 [SnapshotNotice.NOTIFIED_SPECIAL] 里的那几种）。 */
    SPECIAL_ACCESS,

    /** 新授予了危险权限。 */
    PERMISSION_GRANTED,

    /** 第一次看到在后台访问某类敏感数据。 */
    BACKGROUND_ACCESS,
}

/** 通知里要说的一件事。界面负责把它写成一句话。 */
sealed interface NoticeItem {
    val packageName: String
    val kind: NoticeKind

    /** 新出现的一条提示。界面写这条规则的标题。 */
    data class Alert(override val packageName: String, override val kind: NoticeKind, val rule: RuleId) : NoticeItem

    /** 一条变化。和动态页的一行是同一种东西，界面用同一套写法。 */
    data class Change(override val packageName: String, override val kind: NoticeKind, val change: FeedChange) : NoticeItem
}

/**
 * 一次定时快照之后，决定要不要发通知所需要的全部事实。
 */
data class NoticeInput(
    /** 这次快照新记下的变化。 */
    val changes: List<ChangeEvent> = emptyList(),

    /** 这次快照新出现的提示（快照之前不存在的）。 */
    val newFindings: List<Finding> = emptyList(),

    /** 用户标了"我信任"的。 */
    val trusted: Set<Trust> = emptySet(),

    /** 用户开着的通知类型。 */
    val enabled: Set<NoticeKind> = NoticeKind.entries.toSet(),

    /** 系统核心组件的包名。它们的变化不通知（它们命中规则时也只算"信息"）。 */
    val corePackages: Set<String> = emptySet(),

    /** 已经通知过的事（[Notice.keys] 攒下来的）。 */
    val notified: Set<String> = emptySet(),
)

/**
 * 一条汇总通知的内容。
 *
 * @param items 要说的事，最要紧的在前，至少一件。
 * @param keys 这次通知了哪几件"会重复出现的事"。发出去以后要记下来，下次传进 [NoticeInput.notified]。
 */
data class Notice(val items: List<NoticeItem>, val keys: Set<String>)

/**
 * 一次定时快照之后该不该发通知、发什么。纯函数，结果和输入的顺序无关。
 *
 * 宁可不发，不可误报:
 * - 只认 [NoticeKind] 里的六种情况。
 * - 提示只认"这次快照新出现的"；被降级的（系统核心组件）、用户信任的都不算。
 * - 同一件事只通知一次。提示可能因为某次数据读不到而消失、下次又出现: 靠 [Notice.keys] 认出它是同一件事。
 *   变化记录本身只会记一次，不用另外去重。
 */
object SnapshotNotice {

    /** 新启用时会通知的特殊权限: 能看到或控制别的应用和输入内容的那几种。别的种类只记在动态页里。 */
    val NOTIFIED_SPECIAL: Set<SpecialAccessType> = setOf(
        SpecialAccessType.ACCESSIBILITY,
        SpecialAccessType.NOTIFICATION_LISTENER,
        SpecialAccessType.DEVICE_ADMIN,
        SpecialAccessType.INPUT_METHOD,
    )

    /** 记下来的"已经通知过"保留多少天。比规则里最长的窗口（R04 的 30 天）长一点就够。 */
    const val KEEP_DAYS: Int = 31

    /** 最多记这么多条。正常情况下远远到不了。 */
    const val MAX_KEYS: Int = 500

    private val ALERT_KINDS: Map<RuleId, NoticeKind> = mapOf(
        RuleId.R19 to NoticeKind.DENIED_ACCESS,
        RuleId.R20 to NoticeKind.SMS_SENT,
        RuleId.R04 to NoticeKind.SIGNATURE_REPLACED,
    )

    /** 用户信任了哪条规则，就不再通知对应的那种特殊权限。 */
    private val SPECIAL_RULES: Map<SpecialAccessType, RuleId> = mapOf(
        SpecialAccessType.ACCESSIBILITY to RuleId.R05,
        SpecialAccessType.NOTIFICATION_LISTENER to RuleId.R06,
        SpecialAccessType.DEVICE_ADMIN to RuleId.R07,
        SpecialAccessType.INPUT_METHOD to RuleId.R10,
    )

    private val BACKGROUND_RULES: Map<DataCategory, RuleId> = mapOf(
        DataCategory.LOCATION to RuleId.R03,
        DataCategory.CAMERA to RuleId.R03,
        DataCategory.MICROPHONE to RuleId.R03,
        DataCategory.CLIPBOARD to RuleId.R13,
    )

    private const val SEPARATOR = '|'

    /** 没有要通知的事时返回 null。 */
    fun decide(input: NoticeInput): Notice? {
        val alerts = alerts(input)
        // "权限关着却有访问"说的常常就是刚发现的那一次后台访问: 同一个应用不再说第二遍。
        val denied = alerts.filter { it.first.kind == NoticeKind.DENIED_ACCESS }.mapTo(HashSet()) { it.first.packageName }
        val items = alerts.map { it.first } + special(input) + granted(input) + background(input).filter { it.packageName !in denied }
        if (items.isEmpty()) return null
        return Notice(items.sortedWith(ORDER), alerts.mapTo(LinkedHashSet()) { it.second })
    }

    /**
     * 发出一条通知以后，"已经通知过"的清单变成什么: 加上这次的，去掉太旧的和读不懂的，太多时只留最新的。
     */
    fun remembered(notified: Set<String>, added: Set<String>, now: Long): Set<String> {
        val oldest = now - KEEP_DAYS * TimeBuckets.DAY
        return (notified + added)
            .mapNotNull { key -> timeOf(key)?.takeIf { it >= oldest }?.let { key to it } }
            .sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first })
            .take(MAX_KEYS)
            .mapTo(LinkedHashSet()) { it.first }
    }

    // ---------------------------------------------------------------- 提示

    private fun alerts(input: NoticeInput): List<Pair<NoticeItem.Alert, String>> {
        val seen = HashSet<Pair<String, RuleId>>()
        // 先排好序: 同一条提示给了两遍时留下哪一个，不看它们给进来的先后。
        return input.newFindings.sortedBy(::keyOf).mapNotNull { finding ->
            val kind = ALERT_KINDS[finding.rule] ?: return@mapNotNull null
            if (kind !in input.enabled || finding.downgraded) return@mapNotNull null
            if (Trust(finding.packageName, finding.rule) in input.trusted) return@mapNotNull null
            val key = keyOf(finding)
            if (key in input.notified || !seen.add(finding.packageName to finding.rule)) return@mapNotNull null
            NoticeItem.Alert(finding.packageName, kind, finding.rule) to key
        }
    }

    /**
     * 认出"同一件事"用的记号: 规则、依据里最晚的那个时间、包名。
     * 同一条提示消失以后又原样出现，记号不变；又有了新的访问，时间变了，才算新的一件事。
     */
    internal fun keyOf(finding: Finding): String {
        val time = finding.evidence.maxOfOrNull { evidence ->
            when (evidence) {
                is Evidence.Access -> evidence.time
                is Evidence.SignatureChange -> evidence.seenAt
                else -> Long.MIN_VALUE
            }
        } ?: Long.MIN_VALUE
        return finding.rule.name + SEPARATOR + time + SEPARATOR + finding.packageName
    }

    private fun timeOf(key: String): Long? = key.split(SEPARATOR, limit = 3).takeIf { it.size == 3 }?.get(1)?.toLongOrNull()

    // ---------------------------------------------------------------- 变化

    private fun counts(input: NoticeInput, kind: NoticeKind, packageName: String, rule: RuleId?): Boolean =
        kind in input.enabled &&
            packageName !in input.corePackages &&
            (rule == null || Trust(packageName, rule) !in input.trusted)

    private fun special(input: NoticeInput): List<NoticeItem> = input.changes
        .filterIsInstance<ChangeEvent.SpecialAccessChanged>()
        .filter { it.enabled && it.type in NOTIFIED_SPECIAL }
        .filter { counts(input, NoticeKind.SPECIAL_ACCESS, it.packageName, SPECIAL_RULES[it.type]) }
        .distinct()
        .map { NoticeItem.Change(it.packageName, NoticeKind.SPECIAL_ACCESS, FeedChange.Special(it.type, enabled = true)) }

    /** 一个应用一次新授予了几项危险权限: 合成一件事，和动态页一样。 */
    private fun granted(input: NoticeInput): List<NoticeItem> = input.changes
        .filterIsInstance<ChangeEvent.PermissionChanged>()
        .filter { it.newlyGranted && it.new?.protection == Protection.DANGEROUS }
        .filter { counts(input, NoticeKind.PERMISSION_GRANTED, it.packageName, RuleId.R11) }
        .groupBy({ it.packageName }, { it.permission })
        .map { (packageName, permissions) ->
            val change = FeedChange.Permissions(PermissionShift.GRANTED, permissions.distinct().sorted())
            NoticeItem.Change(packageName, NoticeKind.PERMISSION_GRANTED, change)
        }

    /** 一个应用的一类数据只说一次，取最早的那次访问。 */
    private fun background(input: NoticeInput): List<NoticeItem> = input.changes
        .filterIsInstance<ChangeEvent.FirstBackgroundAccess>()
        .filter { counts(input, NoticeKind.BACKGROUND_ACCESS, it.packageName, BACKGROUND_RULES[it.category]) }
        .groupBy { it.packageName to it.category }
        .map { (_, events) ->
            val first = events.minWith(compareBy({ it.time }, { it.op }))
            NoticeItem.Change(first.packageName, NoticeKind.BACKGROUND_ACCESS, FeedChange.BackgroundAccess(first.category, first.op, first.time))
        }

    /** 先按要紧的程度，再按包名；同一个应用同一种里再按内容，所以结果和输入的顺序无关。 */
    private val ORDER: Comparator<NoticeItem> = compareBy<NoticeItem>({ it.kind.ordinal }, { it.packageName }, { detail(it) })

    private fun detail(item: NoticeItem): Int = when (item) {
        is NoticeItem.Alert -> item.rule.ordinal
        is NoticeItem.Change -> when (val change = item.change) {
            is FeedChange.Special -> change.type.ordinal
            is FeedChange.BackgroundAccess -> change.category.ordinal
            else -> 0
        }
    }
}
