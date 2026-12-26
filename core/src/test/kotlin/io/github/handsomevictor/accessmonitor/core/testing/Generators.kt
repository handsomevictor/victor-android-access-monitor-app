package io.github.handsomevictor.accessmonitor.core.testing

import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.OpEventSource
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.Snapshot
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import io.github.handsomevictor.accessmonitor.core.rules.AppFacts
import io.github.handsomevictor.accessmonitor.core.rules.TimedChange
import io.github.handsomevictor.accessmonitor.core.rules.UsageFacts
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.orNull

/**
 * property test 用的生成器: 任意的 App、权限状态、访问记录、流量、使用情况、快照。
 *
 * 包名、权限名、操作名都取自很小的集合。这样两个独立生成的快照会有很多重合的 App，
 * 比对时"新增、删除、修改"三种情况都能经常遇到。
 * 生成的数据全部是合成的（`com.example.*`），不含任何真实设备的信息。
 */
object Generators {

    /** 测试里的"现在": 2026-01-01 00:00:00 UTC。 */
    const val NOW: Long = 1_767_225_600_000L

    const val HOUR: Long = 3_600_000L
    const val DAY: Long = 24 * HOUR

    val PACKAGES: List<String> = (0 until 12).map { "com.example.app$it" }

    val PERMISSIONS: List<String> = listOf(
        "android.permission.INTERNET",
        "android.permission.CAMERA",
        "android.permission.RECORD_AUDIO",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.ACCESS_BACKGROUND_LOCATION",
        "android.permission.READ_CONTACTS",
        "android.permission.READ_SMS",
        "android.permission.SEND_SMS",
        "android.permission.READ_PHONE_STATE",
        "android.permission.READ_MEDIA_IMAGES",
        "android.permission.QUERY_ALL_PACKAGES",
        "android.permission.BODY_SENSORS",
        "com.example.permission.CUSTOM",
    )

    val OPS: List<String> = listOf(
        "android:camera",
        "android:record_audio",
        "android:fine_location",
        "android:coarse_location",
        "android:read_contacts",
        "android:read_sms",
        "android:send_sms",
        "android:read_clipboard",
        "android:read_media_images",
        "android:get_usage_stats",
        "android:some_future_op",
    )

    private val SIGNATURES: List<String> = listOf("aa".repeat(32), "bb".repeat(32), "cc".repeat(32))
    private val INSTALLERS: List<String> = listOf("com.android.vending", "com.example.store", "com.example.files")
    private val LABELS: List<String> = listOf("Example", "示例", "", "A very long application name that goes on", "x")

    /** 正常范围内的时间: "现在"前后 400 天。 */
    val time: Arb<Long> = Arb.long((NOW - 400 * DAY)..(NOW + 400 * DAY))

    /** 任意时间，包括 0、负数和极大值。给"任何输入都不抛异常"的测试用。 */
    val anyTime: Arb<Long> = Arb.choice(
        time,
        Arb.long(),
        Arb.element(0L, -1L, 1L, Long.MIN_VALUE, Long.MAX_VALUE, NOW, NOW - 1, NOW + 1),
    )

    /** 任意的字节数，包括 0 和极大值。 */
    val bytes: Arb<Long> = Arb.choice(
        Arb.long(0L..5_000_000_000L),
        Arb.element(0L, 1L, 1023L, 1024L, 10L * 1024 * 1024, Long.MAX_VALUE / 8),
    )

    val packageName: Arb<String> = Arb.element(PACKAGES)

    val permissionState: Arb<PermissionState> = arbitrary {
        PermissionState(granted = Arb.boolean().bind(), protection = Arb.enum<Protection>().bind())
    }

    val permissions: Arb<Map<String, PermissionState>> =
        Arb.map(Arb.element(PERMISSIONS), permissionState, minSize = 0, maxSize = PERMISSIONS.size)

    val specialAccess: Arb<Set<SpecialAccessType>> =
        Arb.list(Arb.enum<SpecialAccessType>(), 0..4).map { it.toSet() }

    fun appRecord(name: Arb<String> = packageName, times: Arb<Long> = time): Arb<AppRecord> = arbitrary {
        AppRecord(
            packageName = name.bind(),
            uid = Arb.int(10_000..10_040).bind(),
            label = Arb.element(LABELS).bind(),
            versionCode = Arb.long(1L..5L).bind(),
            versionName = Arb.element("1.0", "2.0-beta", "").orNull(0.2).bind(),
            isSystem = Arb.boolean().bind(),
            hasLauncher = Arb.boolean().bind(),
            installer = Arb.element(INSTALLERS).orNull(0.3).bind(),
            signingSha256 = Arb.list(Arb.element(SIGNATURES), 0..2).bind().toSet(),
            targetSdk = Arb.int(23..37).bind(),
            firstInstall = times.bind(),
            lastUpdate = times.bind(),
            sharedUserId = Arb.element("android.uid.system", "com.example.shared").orNull(0.8).bind(),
            persistent = Arb.boolean().bind(),
        )
    }

    fun appState(name: Arb<String> = packageName, times: Arb<Long> = time): Arb<AppState> = arbitrary {
        AppState(
            app = appRecord(name, times).bind(),
            permissions = permissions.bind(),
            specialAccess = specialAccess.bind(),
        )
    }

    /** 任意的快照，0 到 12 个 App，包名不重复，顺序随机。 */
    val snapshot: Arb<Snapshot> = arbitrary {
        val apps = Arb.list(appState(), 0..PACKAGES.size).bind().distinctBy { it.packageName }
        Snapshot(time = time.bind(), apps = apps)
    }

    /**
     * 一对"前后"快照: 第二个是在第一个的基础上随机改出来的
     * （大部分 App 不变，少数被删除、替换或修改）。更接近真实的两次快照。
     */
    val snapshotPair: Arb<Pair<Snapshot, Snapshot>> = arbitrary { source ->
        val before = snapshot.bind()
        val kept = before.apps.mapNotNull { app ->
            when (Arb.int(0..9).bind()) {
                0 -> null
                1 -> appState(Arb.constant(app.packageName)).bind()
                2 -> app.copy(permissions = permissions.bind())
                3 -> app.copy(specialAccess = specialAccess.bind())
                else -> app
            }
        }
        val added = Arb.list(appState(), 0..2).bind()
        val after = (kept + added).distinctBy { it.packageName }.shuffled(source.random)
        before to Snapshot(time = time.bind(), apps = after)
    }

    fun opAccess(times: Arb<Long> = time): Arb<OpAccess> = arbitrary {
        OpAccess(
            mode = Arb.enum<OpMode>().bind(),
            lastAccessForeground = times.orNull(0.4).bind(),
            lastAccessBackground = times.orNull(0.5).bind(),
            lastReject = times.orNull(0.6).bind(),
            lastDurationMs = Arb.long(-1L..600_000L).orNull(0.6).bind(),
            running = Arb.boolean().bind(),
        )
    }

    fun ops(times: Arb<Long> = time): Arb<Map<String, OpAccess>> =
        Arb.map(Arb.element(OPS), opAccess(times), minSize = 0, maxSize = OPS.size)

    fun netUsage(uid: Arb<Int> = Arb.int(10_000..10_040), times: Arb<Long> = time): Arb<NetUsage> = arbitrary {
        val start = times.bind()
        NetUsage(
            uid = uid.bind(),
            startTime = start,
            endTime = start + Arb.element(2 * HOUR, DAY, 0L, -HOUR).bind(),
            network = Arb.enum<NetworkType>().bind(),
            rxForeground = bytes.bind(),
            txForeground = bytes.bind(),
            rxBackground = bytes.bind(),
            txBackground = bytes.bind(),
        )
    }

    fun usageDay(name: Arb<String> = packageName, times: Arb<Long> = time): Arb<UsageDay> = arbitrary {
        val start = times.bind()
        UsageDay(
            packageName = name.bind(),
            startTime = start,
            endTime = start + Arb.element(DAY, DAY - HOUR, 0L, -HOUR).bind(),
            foregroundMs = Arb.element(0L, 0L, 1L, 5 * 60_000L, DAY).bind(),
            foregroundServiceMs = Arb.long(0L..DAY).bind(),
            lastUsed = times.orNull(0.6).bind(),
        )
    }

    /** "现在"前 40 天到后 1 天。规则里的时间窗口都在这个范围里，所以用它生成的数据经常能命中规则。 */
    val recentTime: Arb<Long> = Arb.choice(
        Arb.long((NOW - 40 * DAY)..(NOW + DAY)),
        Arb.long((NOW - 2 * DAY)..NOW),
    )

    private val changeEvent: Arb<ChangeEvent> = arbitrary {
        val name = packageName.bind()
        when (Arb.int(0..2).bind()) {
            0 -> ChangeEvent.SignatureChanged(name, setOf(SIGNATURES[0]), setOf(SIGNATURES[1]))
            1 -> ChangeEvent.PermissionChanged(
                name,
                Arb.element(PERMISSIONS).bind(),
                old = PermissionState(false, Protection.DANGEROUS).takeIf { Arb.boolean().bind() },
                new = PermissionState(true, Arb.enum<Protection>().bind()),
            )
            else -> ChangeEvent.SpecialAccessChanged(name, Arb.enum<SpecialAccessType>().bind(), Arb.boolean().bind())
        }
    }

    fun usageFacts(times: Arb<Long> = recentTime, uid: Int = 10_001): Arb<UsageFacts> = arbitrary {
        UsageFacts(
            knownSince = Arb.choice(times, Arb.constant(NOW - 400 * DAY)).bind(),
            lastUsed = times.orNull(0.5).bind(),
            days = Arb.list(usageDay(times = times), 0..6).bind(),
            net = Arb.list(netUsage(Arb.constant(uid), times), 0..12).bind(),
            uidShared = Arb.int(0..9).bind() == 0,
        )
    }

    /**
     * 规则引擎的输入。[times] 决定里面所有时间的范围，[now] 是"现在"。
     * 包名固定取前几个，测试里可以把其中一个设成"已知数据收集组件"或"核心组件"。
     */
    fun appFacts(times: Arb<Long> = recentTime, now: Arb<Long> = Arb.constant(NOW)): Arb<AppFacts> = arbitrary {
        val state = appState(Arb.element(PACKAGES.take(4)), times).bind()
        AppFacts(
            state = state,
            now = now.bind(),
            recentChanges = Arb.list(arbitrary { TimedChange(times.bind(), changeEvent.bind()) }, 0..4).bind(),
            ops = ops(times).orNull(0.15).bind(),
            opEvents = Arb.list(
                arbitrary {
                    OpEvent(
                        packageName = Arb.element(state.packageName, state.packageName, PACKAGES[5]).bind(),
                        op = Arb.element(OPS).bind(),
                        time = times.bind(),
                        background = Arb.boolean().bind(),
                        source = Arb.enum<OpEventSource>().bind(),
                    )
                },
                0..5,
            ).bind(),
            deniedSince = Arb.map(Arb.element(PERMISSIONS), times, minSize = 0, maxSize = PERMISSIONS.size).bind(),
            usage = usageFacts(times, state.app.uid).orNull(0.15).bind(),
            specialAccessKnown = Arb.int(0..9).bind() != 0,
            specialAccessSince = times.orNull(0.15).bind(),
        )
    }
}
