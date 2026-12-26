package io.github.handsomevictor.accessmonitor.core.rules

import io.github.handsomevictor.accessmonitor.core.catalog.KnownCollector
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.testing.Generators

/**
 * 规则测试用的例子。[base] 是一个什么规则都不命中的普通 App，
 * [hits] 给每条规则准备了一个刚好命中它的例子（在 [base] 上只改必要的地方）。
 */
object RuleFixtures {

    const val NOW: Long = Generators.NOW
    const val HOUR: Long = Generators.HOUR
    const val DAY: Long = Generators.DAY

    const val PACKAGE = "com.example.app0"
    const val COLLECTOR = "com.example.collector"
    const val CORE = "com.example.core"

    const val CAMERA = "android.permission.CAMERA"
    const val FINE = "android.permission.ACCESS_FINE_LOCATION"
    const val COARSE = "android.permission.ACCESS_COARSE_LOCATION"
    const val BACKGROUND_LOCATION = "android.permission.ACCESS_BACKGROUND_LOCATION"
    const val INTERNET = "android.permission.INTERNET"
    const val QUERY_ALL = "android.permission.QUERY_ALL_PACKAGES"

    val GRANTED = PermissionState(granted = true, protection = Protection.DANGEROUS)
    val DENIED = PermissionState(granted = false, protection = Protection.DANGEROUS)
    val NORMAL = PermissionState(granted = true, protection = Protection.NORMAL)

    /** 测试用的引擎: 清单里各放一个合成的包名。 */
    val engine = RuleEngine(
        knownCollectors = mapOf(COLLECTOR to KnownCollector(COLLECTOR, "示例组件", "示例依据")),
        coreComponents = setOf(CORE),
    )

    fun record(
        name: String = PACKAGE,
        uid: Int = 10_050,
        isSystem: Boolean = false,
        hasLauncher: Boolean = true,
        installer: String? = "com.android.vending",
        sharedUserId: String? = null,
        persistent: Boolean = false,
    ) = AppRecord(
        packageName = name,
        uid = uid,
        label = "Example",
        versionCode = 1,
        versionName = "1.0",
        isSystem = isSystem,
        hasLauncher = hasLauncher,
        installer = installer,
        signingSha256 = setOf("aa"),
        targetSdk = 36,
        firstInstall = NOW - 200 * DAY,
        lastUpdate = NOW - 100 * DAY,
        sharedUserId = sharedUserId,
        persistent = persistent,
    )

    /** 记录完整（覆盖 100 天），用户一小时前刚打开过，没有流量。 */
    val activeUsage = UsageFacts(
        knownSince = NOW - 100 * DAY,
        lastUsed = NOW - HOUR,
        days = emptyList(),
        net = emptyList(),
        uidShared = false,
    )

    /** 记录完整，用户 50 天前打开过，之后没有再打开。 */
    val idleUsage = activeUsage.copy(lastUsed = NOW - 50 * DAY)

    fun facts(
        record: AppRecord = record(),
        permissions: Map<String, PermissionState> = emptyMap(),
        special: Set<SpecialAccessType> = emptySet(),
        changes: List<TimedChange> = emptyList(),
        ops: Map<String, OpAccess>? = emptyMap(),
        opEvents: List<OpEvent> = emptyList(),
        deniedSince: Map<String, Long> = emptyMap(),
        usage: UsageFacts? = activeUsage,
        specialAccessKnown: Boolean = true,
        specialAccessSince: Long? = NOW - 100 * DAY,
        now: Long = NOW,
    ) = AppFacts(
        state = AppState(record, permissions, special),
        now = now,
        recentChanges = changes,
        ops = ops,
        opEvents = opEvents,
        deniedSince = deniedSince,
        usage = usage,
        specialAccessKnown = specialAccessKnown,
        specialAccessSince = specialAccessSince,
    )

    val base: AppFacts = facts()

    fun background(time: Long) = OpAccess(mode = OpMode.ALLOWED, lastAccessBackground = time)

    fun foreground(time: Long) = OpAccess(mode = OpMode.ALLOWED, lastAccessForeground = time)

    /** 一天一条的流量记录: 从昨天起往前 [days] 天，每天后台上传 [txBackground] 字节。 */
    fun dailyNet(days: Int, txBackground: Long, rxBackground: Long = 0, uid: Int = 10_050): List<NetUsage> =
        (0 until days).map { i ->
            NetUsage(
                uid = uid,
                startTime = NOW - (i + 1) * DAY + HOUR,
                endTime = NOW - i * DAY + HOUR,
                network = NetworkType.WIFI,
                txBackground = txBackground,
                rxBackground = rxBackground,
            )
        }

    /** R19 的标准例子: 相机权限 3 天前起就没授予，昨天却有一次后台访问，这期间用户没打开过 App。 */
    val accessWhileDenied: AppFacts = facts(
        permissions = mapOf(CAMERA to DENIED),
        deniedSince = mapOf(CAMERA to NOW - 3 * DAY),
        ops = mapOf(OpCatalog.CAMERA to background(NOW - DAY)),
        usage = idleUsage,
    )

    /** 每条规则一个刚好命中的例子。 */
    val hits: Map<RuleId, AppFacts> = mapOf(
        RuleId.R01 to facts(record = record(name = COLLECTOR)),
        RuleId.R02 to facts(
            record = record(hasLauncher = false),
            permissions = mapOf(CAMERA to GRANTED),
            usage = activeUsage.copy(net = dailyNet(days = 1, txBackground = 1)),
        ),
        RuleId.R03 to facts(ops = mapOf(OpCatalog.FINE_LOCATION to background(NOW - HOUR))),
        RuleId.R04 to facts(
            changes = listOf(TimedChange(NOW - 5 * DAY, ChangeEvent.SignatureChanged(PACKAGE, setOf("aa"), setOf("bb")))),
        ),
        RuleId.R05 to facts(special = setOf(SpecialAccessType.ACCESSIBILITY)),
        RuleId.R06 to facts(special = setOf(SpecialAccessType.NOTIFICATION_LISTENER)),
        RuleId.R07 to facts(special = setOf(SpecialAccessType.DEVICE_ADMIN)),
        RuleId.R08 to facts(permissions = mapOf(BACKGROUND_LOCATION to GRANTED)),
        RuleId.R09 to facts(special = setOf(SpecialAccessType.ALL_FILES)),
        RuleId.R10 to facts(special = setOf(SpecialAccessType.INPUT_METHOD), permissions = mapOf(INTERNET to NORMAL)),
        RuleId.R11 to facts(
            permissions = mapOf(CAMERA to GRANTED),
            changes = listOf(TimedChange(NOW - DAY, ChangeEvent.PermissionChanged(PACKAGE, CAMERA, DENIED, GRANTED))),
        ),
        RuleId.R12 to facts(usage = idleUsage.copy(net = dailyNet(days = 2, txBackground = 0, rxBackground = 6_000_000))),
        RuleId.R13 to facts(ops = mapOf(OpCatalog.READ_CLIPBOARD to background(NOW - 2 * DAY))),
        RuleId.R14 to facts(special = setOf(SpecialAccessType.OVERLAY)),
        RuleId.R15 to facts(permissions = mapOf(QUERY_ALL to NORMAL)),
        RuleId.R16 to facts(special = setOf(SpecialAccessType.USAGE_ACCESS)),
        RuleId.R17 to facts(record = record(installer = null)),
        RuleId.R18 to facts(
            record = record(isSystem = true, uid = 1000, sharedUserId = "android.uid.system", persistent = true),
        ),
        RuleId.R19 to accessWhileDenied,
        RuleId.R20 to facts(ops = mapOf(OpCatalog.SEND_SMS to background(NOW - 3 * DAY))),
        RuleId.R21 to facts(usage = idleUsage.copy(net = dailyNet(days = 7, txBackground = 50_000))),
    )
}
