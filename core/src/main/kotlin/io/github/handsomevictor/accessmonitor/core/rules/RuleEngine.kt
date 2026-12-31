package io.github.handsomevictor.accessmonitor.core.rules

import io.github.handsomevictor.accessmonitor.core.catalog.KnownCollector
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.catalog.PackageCatalog
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets

/**
 * 提示规则（docs/SPEC.md 规则表的 R01 到 R21）。
 *
 * 纯函数: 同样的输入得到同样的输出，输入里各个列表的顺序不影响结果，任何输入都不抛异常。
 *
 * 总的原则是宁可少报，不可误报:
 * - 数据读不到（null）时不下结论。
 * - 时间在"现在"之后的记录不算（手机时钟被改过时会出现）。
 * - 流量按 UID 统计，UID 由多个 App 共用时，和流量有关的规则都不下结论。
 *
 * 信任标记不在这里处理: 它只影响是否提示，不改变规则的计算结果（见 [Findings]）。
 */
class RuleEngine(
    private val knownCollectors: Map<String, KnownCollector> = PackageCatalog.KNOWN_COLLECTORS,
    private val coreComponents: Set<String> = PackageCatalog.CORE_COMPONENTS,
) {

    /** 计算一个 App 命中的全部规则，按规则编号排序。 */
    fun evaluate(facts: AppFacts): List<Finding> {
        val app = facts.state.app
        val core = app.isSystem && app.packageName in coreComponents
        val findings = ArrayList<Finding>()
        for (rule in RuleId.entries) {
            val evidence = evidenceFor(rule, facts)
            if (evidence.isNotEmpty()) {
                findings += Finding(app.packageName, rule, severityOf(rule, app.isSystem, core), evidence)
            }
        }
        return findings
    }

    /**
     * 这条规则命中时显示的严重程度。
     * - 系统核心组件: 一律降为"信息"。
     * - 预装的系统 App 命中 R02: 降为"中"。预装的后台组件大多没有桌面图标、有权限、有流量，
     *   都标成"高"就失去了意义。用户自己装的 App 仍然是"高"。
     */
    private fun severityOf(rule: RuleId, isSystem: Boolean, core: Boolean): Severity = when {
        core -> Severity.INFO
        rule == RuleId.R02 && isSystem -> Severity.MEDIUM
        else -> rule.severity
    }

    /** 规则命中时返回依据；没命中时返回空表。 */
    private fun evidenceFor(rule: RuleId, facts: AppFacts): List<Evidence> = when (rule) {
        RuleId.R01 -> knownCollector(facts)
        RuleId.R02 -> hiddenWithPermissionsAndTraffic(facts)
        RuleId.R03 -> recentBackgroundAccess(facts)
        RuleId.R04 -> signatureChanged(facts)
        RuleId.R05 -> special(facts, SpecialAccessType.ACCESSIBILITY)
        RuleId.R06 -> special(facts, SpecialAccessType.NOTIFICATION_LISTENER)
        RuleId.R07 -> special(facts, SpecialAccessType.DEVICE_ADMIN)
        RuleId.R08 -> granted(facts, BACKGROUND_LOCATION)
        RuleId.R09 -> special(facts, SpecialAccessType.ALL_FILES)
        RuleId.R10 -> thirdPartyKeyboardWithInternet(facts)
        RuleId.R11 -> newlyGrantedDangerous(facts)
        RuleId.R12 -> unusedWithBackgroundTraffic(facts)
        RuleId.R13 -> backgroundClipboardRead(facts)
        RuleId.R14 -> special(facts, SpecialAccessType.OVERLAY)
        RuleId.R15 -> granted(facts, QUERY_ALL_PACKAGES)
        RuleId.R16 -> special(facts, SpecialAccessType.USAGE_ACCESS)
        RuleId.R17 -> installedOutsideStore(facts)
        RuleId.R18 -> persistentSystemUid(facts)
        RuleId.R19 -> accessWhileDenied(facts)
        RuleId.R20 -> smsSentByNonDefaultApp(facts)
        RuleId.R21 -> regularBackgroundUpload(facts)
    }

    // ---------------------------------------------------------------- 各条规则

    private fun knownCollector(facts: AppFacts): List<Evidence> {
        val entry = knownCollectors[facts.state.packageName] ?: return emptyList()
        return listOf(Evidence.KnownCollector(entry.what, entry.evidence))
    }

    /** R02: 没有桌面图标 + 至少一项危险权限已授予 + 近 7 天有流量。 */
    private fun hiddenWithPermissionsAndTraffic(facts: AppFacts): List<Evidence> {
        if (facts.state.app.hasLauncher) return emptyList()
        val dangerous = facts.state.permissions
            .filterValues { it.granted && it.protection == Protection.DANGEROUS }
            .keys.sorted()
        if (dangerous.isEmpty()) return emptyList()
        val usage = attributableUsage(facts) ?: return emptyList()
        val days = RuleThresholds.TRAFFIC_WINDOW_DAYS
        val bytes = traffic(usage.net, facts.now, days) { it.total }
        if (bytes <= 0) return emptyList()
        return listOf(Evidence.NoLauncherIcon) +
            dangerous.map { Evidence.GrantedPermission(it) } +
            Evidence.Traffic(bytes, days, backgroundOnly = false)
    }

    /** R03: 近 24 小时在后台访问了位置、相机或麦克风。 */
    private fun recentBackgroundAccess(facts: AppFacts): List<Evidence> {
        val ops = facts.ops ?: return emptyList()
        return ops.entries
            .filter { OpCatalog.categoryOf(it.key) in BACKGROUND_SENSITIVE }
            .filter { within(it.value.lastAccessBackground, facts.now, RuleThresholds.BACKGROUND_ACCESS_WINDOW) }
            .sortedBy { it.key }
            .map { Evidence.Access(it.key, it.value.lastAccessBackground!!, background = true) }
    }

    /**
     * R04: 签名变了。发现后的 30 天内一直提示。
     *
     * 只在"新旧两次都读到了签名，并且没有一个共同的签名者"时才算:
     * - 有一边是空的，说明那次没读到，不是换了签名。
     * - 还有共同的签名者，是多了或少了一个签名者（比如正常的密钥轮换），不是换了来源。
     */
    private fun signatureChanged(facts: AppFacts): List<Evidence> = ownChanges(facts)
        .filter { withinDays(it.time, facts.now, RuleThresholds.SIGNATURE_CHANGE_WINDOW_DAYS) }
        .sortedBy { it.time }
        .mapNotNull { change ->
            (change.event as? ChangeEvent.SignatureChanged)
                ?.takeIf { signerReplaced(it.old, it.new) }
                ?.let { Evidence.SignatureChange(it.old, it.new, change.time) }
        }
        .distinct()

    private fun special(facts: AppFacts, type: SpecialAccessType): List<Evidence> =
        if (type in facts.state.specialAccess) listOf(Evidence.Special(type)) else emptyList()

    private fun granted(facts: AppFacts, permission: String): List<Evidence> =
        if (isGranted(facts, permission)) listOf(Evidence.GrantedPermission(permission)) else emptyList()

    /** R10: 第三方输入法，并且有联网权限。 */
    private fun thirdPartyKeyboardWithInternet(facts: AppFacts): List<Evidence> {
        if (facts.state.app.isSystem) return emptyList()
        if (SpecialAccessType.INPUT_METHOD !in facts.state.specialAccess) return emptyList()
        if (!isGranted(facts, INTERNET)) return emptyList()
        return listOf(Evidence.Special(SpecialAccessType.INPUT_METHOD), Evidence.GrantedPermission(INTERNET))
    }

    /** R11: 最近 7 天内新授予了危险权限，并且现在仍然是授予的。 */
    private fun newlyGrantedDangerous(facts: AppFacts): List<Evidence> {
        val seenAt = HashMap<String, Long>()
        for (change in ownChanges(facts)) {
            val event = change.event as? ChangeEvent.PermissionChanged ?: continue
            if (!event.newlyGranted || event.new?.protection != Protection.DANGEROUS) continue
            if (!withinDays(change.time, facts.now, RuleThresholds.NEW_GRANT_WINDOW_DAYS)) continue
            val current = facts.state.permissions[event.permission]
            if (current?.granted != true || current.protection != Protection.DANGEROUS) continue
            seenAt[event.permission] = maxOf(seenAt[event.permission] ?: Long.MIN_VALUE, change.time)
        }
        return seenAt.keys.sorted().map { Evidence.GrantedPermission(it, seenAt.getValue(it)) }
    }

    /** R12: 近 30 天没有前台使用，但近 7 天后台流量超过 10 MB。 */
    private fun unusedWithBackgroundTraffic(facts: AppFacts): List<Evidence> {
        val usage = attributableUsage(facts) ?: return emptyList()
        val unusedDays = RuleThresholds.UNUSED_WINDOW_DAYS
        if (!unusedFor(usage, facts.now, unusedDays)) return emptyList()
        val days = RuleThresholds.TRAFFIC_WINDOW_DAYS
        val bytes = traffic(usage.net, facts.now, days) { it.background }
        if (bytes <= RuleThresholds.BACKGROUND_TRAFFIC_BYTES) return emptyList()
        return listOf(
            Evidence.NotUsed(unusedDays, usage.lastUsed),
            Evidence.Traffic(bytes, days, backgroundOnly = true),
        )
    }

    /** R13: 近 7 天在后台读取过剪贴板。 */
    private fun backgroundClipboardRead(facts: AppFacts): List<Evidence> {
        val time = facts.ops?.get(OpCatalog.READ_CLIPBOARD)?.lastAccessBackground
        if (!withinDays(time, facts.now, RuleThresholds.CLIPBOARD_WINDOW_DAYS)) return emptyList()
        return listOf(Evidence.Access(OpCatalog.READ_CLIPBOARD, time!!, background = true))
    }

    /** R17: 用户安装的 App，安装来源不是应用商店。 */
    private fun installedOutsideStore(facts: AppFacts): List<Evidence> {
        val app = facts.state.app
        if (app.isSystem || app.installer in PackageCatalog.STORE_INSTALLERS) return emptyList()
        return listOf(Evidence.Installer(app.installer))
    }

    /** R18: 系统 App 使用共用系统 UID 并且常驻。 */
    private fun persistentSystemUid(facts: AppFacts): List<Evidence> {
        val app = facts.state.app
        if (!app.isSystem || !app.persistent || app.sharedUserId != PackageCatalog.SYSTEM_SHARED_UID) return emptyList()
        return listOf(Evidence.PersistentSystemUid(PackageCatalog.SYSTEM_SHARED_UID))
    }

    /**
     * R19: 权限当前未授予，系统却记录了这个 App 在权限关闭之后的成功访问。
     *
     * 判定很保守。下面的情况都不命中:
     * - 访问发生在我们最早看到"未授予"之前（权限可能是访问之后才关掉的）。
     * - 从最早看到"未授予"到访问之间，用户打开过这个 App: 可能是用户点了"仅这一次"，
     *   用完后系统自动收回了权限。两次快照之间发生这种事我们看不到，所以只要打开过就不算。
     * - 不知道那段时间用户有没有打开过（没有使用情况的授权，或者记录不完整）。
     * - 系统自己的 UID（它们不靠权限）。
     * - App 没有申请这项权限。
     * - 操作不在 [OpCatalog.GATING_PERMISSIONS] 里（没有权限也可能合法访问的那些）。
     */
    private fun accessWhileDenied(facts: AppFacts): List<Evidence> {
        val ops = facts.ops ?: return emptyList()
        val usage = facts.usage ?: return emptyList()
        // 真实的 UID 不会是负数。读到无效值时不下结论。
        val uid = facts.state.app.uid
        if (uid < 0 || PackageCatalog.isSystemUid(uid)) return emptyList()
        val evidence = ArrayList<Evidence>()
        for ((op, gating) in OpCatalog.GATING_PERMISSIONS) {
            val since = deniedSince(facts, gating) ?: continue
            if (usage.knownSince > since) continue
            val accesses = accessesOf(facts, ops[op], op)
                .filter { it.time > since && it.time <= facts.now }
                .filterNot { usedBetween(usage, since, it.time) }
            if (accesses.isEmpty()) continue
            for (permission in gating.sorted()) {
                val seen = facts.deniedSince[permission] ?: continue
                if (permission in facts.state.permissions) evidence += Evidence.DeniedPermission(permission, seen)
            }
            evidence += accesses
        }
        return evidence.distinct()
    }

    /**
     * [gating] 里 App 申请了的权限全部未授予时，返回"从什么时候起我们看到它们全都未授予"。
     * 有一项已授予、一项都没申请、或者缺少观察时间时返回 null。
     */
    private fun deniedSince(facts: AppFacts, gating: Set<String>): Long? {
        var since = Long.MIN_VALUE
        var requested = false
        for (permission in gating) {
            val state = facts.state.permissions[permission] ?: continue
            if (state.granted) return null
            requested = true
            since = maxOf(since, facts.deniedSince[permission] ?: return null)
        }
        return if (requested) since else null
    }

    /** 一个操作的全部已知访问: 最近一次前台、最近一次后台，加上时间线里的。 */
    private fun accessesOf(facts: AppFacts, current: OpAccess?, op: String): List<Evidence.Access> {
        val accesses = ArrayList<Evidence.Access>()
        current?.let { access ->
            access.lastAccessForeground?.let { accesses += Evidence.Access(op, it, background = false) }
            access.lastAccessBackground?.let { accesses += Evidence.Access(op, it, background = true) }
        }
        for (event in facts.opEvents) {
            if (event.op == op && event.packageName == facts.state.packageName) {
                accesses += Evidence.Access(op, event.time, event.background)
            }
        }
        return accesses.distinct().sortedWith(compareBy({ it.time }, { it.background }))
    }

    /**
     * R20: 不是默认短信应用，却在近 7 天发送过短信。
     *
     * 默认电话应用也不算: 发短信是它的本职之一（比如语音信箱的激活短信），报出来就是误报。
     * 下面把默认短信应用和默认电话应用合称"可以发短信的默认应用"（[SMS_SENDING_DEFAULTS]）。
     *
     * 只算"发的时候确定两种都不是"的那些。两种身份各算一个起点，取较晚的那个:
     * - 最近的变化记录里这种身份变过: 从最近一次发现变化的时间算起。
     * - 没有变化记录: 从我们连续读到默认应用的开头算起（[AppFacts.specialAccessSince]）。
     * - 两个都没有: 不下结论。
     * - 最近一次变化是"成为默认"，现状却不是默认（记录和现状对不上）: 不下结论。
     * 起点之前（含那一刻）发的短信不算，因为发的时候它可能还是默认应用。
     */
    private fun smsSentByNonDefaultApp(facts: AppFacts): List<Evidence> {
        val access = facts.ops?.get(OpCatalog.SEND_SMS) ?: return emptyList()
        if (!facts.specialAccessKnown || SMS_SENDING_DEFAULTS.any { it in facts.state.specialAccess }) return emptyList()
        val own = ownChanges(facts)
        var notDefaultSince = Long.MIN_VALUE
        for (type in SMS_SENDING_DEFAULTS) {
            val changes = own.filter { (it.event as? ChangeEvent.SpecialAccessChanged)?.type == type }
            val lastChange = changes.maxOfOrNull { it.time }
            // 最近一条记录说它"成为默认"，现状却不是默认: 少了一条"被换掉"的记录，不下结论。
            if (changes.any { it.time == lastChange && (it.event as ChangeEvent.SpecialAccessChanged).enabled }) return emptyList()
            val since = lastChange ?: facts.specialAccessSince ?: return emptyList()
            notDefaultSince = maxOf(notDefaultSince, since)
        }
        val evidence = ArrayList<Evidence>()
        val days = RuleThresholds.SMS_WINDOW_DAYS
        fun counts(time: Long?) = withinDays(time, facts.now, days) && time!! > notDefaultSince
        if (counts(access.lastAccessForeground)) {
            evidence += Evidence.Access(OpCatalog.SEND_SMS, access.lastAccessForeground!!, background = false)
        }
        if (counts(access.lastAccessBackground)) {
            evidence += Evidence.Access(OpCatalog.SEND_SMS, access.lastAccessBackground!!, background = true)
        }
        return evidence
    }

    /** R21: 近 7 天没有前台使用，但大多数日子都在后台上传。 */
    private fun regularBackgroundUpload(facts: AppFacts): List<Evidence> {
        val usage = attributableUsage(facts) ?: return emptyList()
        val days = RuleThresholds.REGULAR_UPLOAD_WINDOW_DAYS
        if (!unusedFor(usage, facts.now, days)) return emptyList()
        // 从"现在"往回数，每 24 小时一段。流量记录按开始时间归到对应的那一段。
        val perDay = LongArray(days)
        for (bucket in usage.net) {
            val age = facts.now - bucket.startTime
            if (bucket.startTime > facts.now || age < 0 || age >= days * TimeBuckets.DAY) continue
            val index = (age / TimeBuckets.DAY).toInt()
            perDay[index] = saturatingAdd(perDay[index], bucket.txBackground.coerceAtLeast(0))
        }
        val active = perDay.filter { it >= RuleThresholds.REGULAR_UPLOAD_MIN_BYTES_PER_DAY }
        if (active.size < RuleThresholds.REGULAR_UPLOAD_MIN_DAYS) return emptyList()
        return listOf(
            Evidence.NotUsed(days, usage.lastUsed),
            Evidence.RegularUpload(active.size, days, active.fold(0L, ::saturatingAdd)),
        )
    }

    // ---------------------------------------------------------------- 公共的小工具

    /** 变化记录里属于这个 App 的那些。调用方传进来的列表里可能混着别的包的记录。 */
    private fun ownChanges(facts: AppFacts): List<TimedChange> =
        facts.recentChanges.filter { it.event.packageName == facts.state.app.packageName }

    private fun isGranted(facts: AppFacts, permission: String): Boolean =
        facts.state.permissions[permission]?.granted == true

    /** 能算到这个 App 头上的使用情况和流量。读不到，或者 UID 是共用的，就返回 null。 */
    private fun attributableUsage(facts: AppFacts): UsageFacts? = facts.usage?.takeUnless { it.uidShared }

    /** [time] 是否在 ([now] - [window], [now]] 里。null 和"未来"的时间都不算。 */
    private fun within(time: Long?, now: Long, window: Long): Boolean {
        if (time == null || time > now) return false
        val age = now - time
        return age in 0 until window
    }

    private fun withinDays(time: Long?, now: Long, days: Int): Boolean = within(time, now, days * TimeBuckets.DAY)

    /** 最近 [days] 天的流量: 只算开始时间落在这段时间里的记录。 */
    private fun traffic(net: List<NetUsage>, now: Long, days: Int, bytes: (NetUsage) -> Long): Long {
        var sum = 0L
        for (bucket in net) {
            if (withinDays(bucket.startTime, now, days)) sum = saturatingAdd(sum, bytes(bucket).coerceAtLeast(0))
        }
        return sum
    }

    /**
     * 能不能确定最近 [days] 天用户没有打开过这个 App。
     * 记录覆盖不到这么久时，答案是"不能确定"（false）。
     */
    private fun unusedFor(usage: UsageFacts, now: Long, days: Int): Boolean {
        val window = days * TimeBuckets.DAY
        if (now < Long.MIN_VALUE + window) return false
        val from = now - window
        if (usage.knownSince > from) return false
        return !usedBetween(usage, from, Long.MAX_VALUE)
    }

    /**
     * 在 [[from], [to]] 这段时间里，用户有没有可能打开过这个 App。
     * 按天的记录只要和这段时间沾边并且有前台时长，就算打开过（宁可多算）。
     */
    private fun usedBetween(usage: UsageFacts, from: Long, to: Long): Boolean {
        val last = usage.lastUsed
        if (last != null && last in from..to) return true
        return usage.days.any { day ->
            val touched = day.foregroundMs > 0 || day.lastUsed != null
            touched && day.startTime <= to && day.endTime >= from
        }
    }

    private fun saturatingAdd(a: Long, b: Long): Long {
        val sum = a + b
        // 两个非负数相加变成负数，说明溢出了。
        return if (a >= 0 && b >= 0 && sum < 0) Long.MAX_VALUE else sum
    }

    private companion object {
        const val INTERNET = "android.permission.INTERNET"
        const val BACKGROUND_LOCATION = "android.permission.ACCESS_BACKGROUND_LOCATION"
        const val QUERY_ALL_PACKAGES = "android.permission.QUERY_ALL_PACKAGES"

        /** R03 看的三类数据。 */
        val BACKGROUND_SENSITIVE: Set<DataCategory> =
            setOf(DataCategory.LOCATION, DataCategory.CAMERA, DataCategory.MICROPHONE)

        /** R20 不算的两种身份。 */
        val SMS_SENDING_DEFAULTS: List<SpecialAccessType> = RuleThresholds.SMS_SENDING_DEFAULTS
    }
}

/**
 * 新旧两次都读到了签名，并且没有一个共同的签名者。摘要是十六进制，不分大小写。
 *
 * 规则 R04 和动态页用同一个判断: 动态页标成严重的，正好是 R04 会提示的那些。
 */
internal fun signerReplaced(old: Set<String>, new: Set<String>): Boolean {
    if (old.isEmpty() || new.isEmpty()) return false
    val before = old.mapTo(HashSet()) { it.lowercase() }
    return new.none { it.lowercase() in before }
}
