package io.github.handsomevictor.accessmonitor.core.list

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.catalog.PermissionCatalog
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.rules.FindingSummary
import io.github.handsomevictor.accessmonitor.core.testing.Generators
import io.github.handsomevictor.accessmonitor.core.testing.Generators.DAY
import io.github.handsomevictor.accessmonitor.core.testing.Generators.HOUR
import io.github.handsomevictor.accessmonitor.core.testing.Generators.NOW
import io.github.handsomevictor.accessmonitor.core.testing.PropTest
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.arbitrary.next
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.set
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppListTest {

    private val recentSince = NOW - DAY

    private fun item(
        name: String,
        label: String = name,
        system: Boolean = false,
        launcher: Boolean = true,
        installed: Long = NOW - 30 * DAY,
        findings: FindingSummary = FindingSummary(null, 0),
        granted: Set<DataCategory> = emptySet(),
        lastAccess: Map<DataCategory, Long> = emptyMap(),
        background: Long? = null,
    ) = AppListItem(
        packageName = name,
        uid = 10_000,
        label = label,
        versionCode = 1,
        isSystem = system,
        hasLauncher = launcher,
        firstInstall = installed,
        findings = findings,
        granted = granted,
        lastAccess = lastAccess,
        backgroundBytes = background,
        sharedUid = false,
    )

    private fun names(items: List<AppListItem>) = items.map { it.packageName }

    private fun apply(items: List<AppListItem>, filter: AppFilter = AppFilter(), sort: AppSort = AppSort.NAME) =
        AppList.apply(items, filter, sort, recentSince)

    // ---- 例子: 搜索 ----

    @Test
    fun `搜索按名称和包名，不分大小写，前后空格不算`() {
        val items = listOf(
            item("com.example.maps", label = "Example Maps"),
            item("com.example.chat", label = "聊天"),
            item("com.example.notes", label = "Notes"),
        )
        assertEquals(listOf("com.example.maps"), names(apply(items, AppFilter(query = "  MAPS "))))
        assertEquals(listOf("com.example.chat"), names(apply(items, AppFilter(query = "聊"))))
        assertEquals(listOf("com.example.chat"), names(apply(items, AppFilter(query = "example.CHAT"))))
        assertEquals(3, apply(items, AppFilter(query = "   ")).size)
        assertEquals(0, apply(items, AppFilter(query = "nothing")).size)
    }

    @Test
    fun `没有名称的 App 用包名显示和排序`() {
        val items = listOf(item("com.example.b", label = ""), item("com.example.a", label = "  "), item("com.example.c", label = "Alpha"))
        assertEquals("com.example.b", items[0].displayName)
        assertEquals(listOf("com.example.c", "com.example.a", "com.example.b"), names(apply(items)))
    }

    // ---- 例子: 筛选 ----

    @Test
    fun `用户 App 和系统 App，都选或都不选等于不筛`() {
        val items = listOf(item("com.example.user"), item("com.example.system", system = true))
        assertEquals(listOf("com.example.user"), names(apply(items, AppFilter(kinds = setOf(AppKind.USER)))))
        assertEquals(listOf("com.example.system"), names(apply(items, AppFilter(kinds = setOf(AppKind.SYSTEM)))))
        assertEquals(2, apply(items, AppFilter(kinds = setOf(AppKind.USER, AppKind.SYSTEM))).size)
        assertEquals(2, apply(items, AppFilter()).size)
    }

    @Test
    fun `有提示的，无桌面图标的`() {
        val items = listOf(
            item("com.example.a", findings = FindingSummary(Severity.INFO, 1)),
            item("com.example.b", launcher = false),
            item("com.example.c"),
        )
        assertEquals(listOf("com.example.a"), names(apply(items, AppFilter(withFindings = true))))
        assertEquals(listOf("com.example.b"), names(apply(items, AppFilter(noLauncher = true))))
        assertEquals(0, apply(items, AppFilter(withFindings = true, noLauncher = true)).size)
    }

    @Test
    fun `有某类权限的，同一组里选几类，有其中一类就算`() {
        val items = listOf(
            item("com.example.a", granted = setOf(DataCategory.LOCATION)),
            item("com.example.b", granted = setOf(DataCategory.CAMERA, DataCategory.MICROPHONE)),
            item("com.example.c"),
        )
        assertEquals(listOf("com.example.a"), names(apply(items, AppFilter(granted = setOf(DataCategory.LOCATION)))))
        assertEquals(
            listOf("com.example.a", "com.example.b"),
            names(apply(items, AppFilter(granted = setOf(DataCategory.LOCATION, DataCategory.CAMERA)))),
        )
    }

    @Test
    fun `最近访问过某类数据的，只算时间窗口里的`() {
        val items = listOf(
            item("com.example.a", lastAccess = mapOf(DataCategory.LOCATION to NOW - HOUR)),
            item("com.example.b", lastAccess = mapOf(DataCategory.LOCATION to NOW - 3 * DAY, DataCategory.CAMERA to NOW - HOUR)),
            item("com.example.c", lastAccess = mapOf(DataCategory.LOCATION to recentSince)),
        )
        assertEquals(
            listOf("com.example.a", "com.example.c"),
            names(apply(items, AppFilter(accessed = setOf(DataCategory.LOCATION)))),
        )
    }

    @Test
    fun `不同组的条件要同时满足`() {
        val items = listOf(
            item("com.example.a", system = true, granted = setOf(DataCategory.LOCATION)),
            item("com.example.b", granted = setOf(DataCategory.LOCATION)),
            item("com.example.c", system = true),
        )
        val filter = AppFilter(kinds = setOf(AppKind.SYSTEM), granted = setOf(DataCategory.LOCATION))
        assertEquals(listOf("com.example.a"), names(apply(items, filter)))
        assertTrue(filter.isActive)
        assertFalse(AppFilter().isActive)
        assertFalse(AppFilter(query = "  ").isActive)
        assertEquals(2, filter.activeCount)
        assertEquals(0, AppFilter(query = "x").activeCount)
    }

    // ---- 例子: 排序 ----

    @Test
    fun `按提示严重程度，先比最高的严重程度，再比条数，再比名称`() {
        val items = listOf(
            item("com.example.none"),
            item("com.example.low3", findings = FindingSummary(Severity.LOW, 3)),
            item("com.example.high1", findings = FindingSummary(Severity.HIGH, 1)),
            item("com.example.high2", findings = FindingSummary(Severity.HIGH, 2)),
            item("com.example.another", findings = FindingSummary(Severity.HIGH, 1)),
        )
        assertEquals(
            listOf("com.example.high2", "com.example.another", "com.example.high1", "com.example.low3", "com.example.none"),
            names(apply(items, sort = AppSort.SEVERITY)),
        )
    }

    @Test
    fun `按后台流量，多的在前，没有记录的排最后`() {
        val items = listOf(item("com.example.a"), item("com.example.b", background = 5), item("com.example.c", background = 900), item("com.example.d", background = 0))
        assertEquals(
            listOf("com.example.c", "com.example.b", "com.example.d", "com.example.a"),
            names(apply(items, sort = AppSort.BACKGROUND_TRAFFIC)),
        )
    }

    @Test
    fun `按最近访问时间，新的在前，没访问过的排最后`() {
        val items = listOf(
            item("com.example.a"),
            item("com.example.b", lastAccess = mapOf(DataCategory.CAMERA to NOW - DAY, DataCategory.LOCATION to NOW - HOUR)),
            item("com.example.c", lastAccess = mapOf(DataCategory.CAMERA to NOW - 2 * HOUR)),
        )
        assertEquals(NOW - HOUR, items[1].latestAccess)
        assertNull(items[0].latestAccess)
        assertEquals(listOf("com.example.b", "com.example.c", "com.example.a"), names(apply(items, sort = AppSort.LAST_ACCESS)))
    }

    @Test
    fun `按安装时间，新装的在前`() {
        val items = listOf(item("com.example.old", installed = NOW - 90 * DAY), item("com.example.new", installed = NOW - DAY))
        assertEquals(listOf("com.example.new", "com.example.old"), names(apply(items, sort = AppSort.INSTALLED)))
    }

    @Test
    fun `名称相同时按包名，名称的比较方法可以换`() {
        val items = listOf(item("com.example.b", label = "same"), item("com.example.a", label = "Same"), item("com.example.c", label = "alpha"))
        assertEquals(listOf("com.example.c", "com.example.a", "com.example.b"), names(apply(items)))
        val reversed = AppList.apply(items, AppFilter(), AppSort.NAME, recentSince, names = Comparator.reverseOrder())
        assertEquals(listOf("com.example.b", "com.example.c", "com.example.a"), names(reversed))
    }

    // ---- 例子: 从各项数据拼出一行 ----

    @Test
    fun `一行的内容，权限类别、特殊权限、最近访问、提示概况`() {
        val app = Generators.appRecord().next().copy(packageName = "com.example.app", label = "Example")
        val findings = listOf(
            Finding("com.example.app", RuleId.R01, Severity.MEDIUM, listOf(Evidence.KnownCollector("x", "basis"))),
            Finding("com.example.app", RuleId.R15, Severity.LOW, listOf(Evidence.KnownCollector("y", "basis"))),
        )
        val row = AppList.item(
            app = app,
            alerts = findings,
            grantedPermissions = listOf("android.permission.CAMERA", "android.permission.INTERNET", "android.permission.ACCESS_FINE_LOCATION"),
            specialAccess = setOf(SpecialAccessType.ALL_FILES, SpecialAccessType.ACCESSIBILITY),
            ops = mapOf(
                OpCatalog.CAMERA to OpAccess(OpMode.ALLOWED, lastAccessForeground = NOW - HOUR),
                OpCatalog.FINE_LOCATION to OpAccess(OpMode.ALLOWED, lastAccessBackground = NOW - 2 * HOUR),
                OpCatalog.COARSE_LOCATION to OpAccess(OpMode.ALLOWED, lastAccessForeground = NOW - 5 * HOUR),
                OpCatalog.READ_CONTACTS to OpAccess(OpMode.IGNORED),
                "android:some_future_op" to OpAccess(OpMode.ALLOWED, lastAccessForeground = NOW),
            ),
            backgroundBytes = 42,
            sharedUid = true,
        )
        assertEquals(FindingSummary(Severity.MEDIUM, 2), row.findings)
        assertEquals(setOf(DataCategory.CAMERA, DataCategory.LOCATION, DataCategory.STORAGE), row.granted)
        assertEquals(mapOf(DataCategory.CAMERA to NOW - HOUR, DataCategory.LOCATION to NOW - 2 * HOUR), row.lastAccess)
        assertEquals(42L, row.backgroundBytes)
        assertTrue(row.sharedUid)
        assertEquals("Example", row.displayName)
    }

    @Test
    fun `权限属于哪一类`() {
        assertEquals(DataCategory.LOCATION, PermissionCatalog.categoryOf("android.permission.ACCESS_BACKGROUND_LOCATION"))
        assertEquals(DataCategory.STORAGE, PermissionCatalog.categoryOf("android.permission.READ_MEDIA_IMAGES"))
        assertEquals(DataCategory.SMS, PermissionCatalog.categoryOf("android.permission.READ_SMS"))
        assertNull(PermissionCatalog.categoryOf("android.permission.INTERNET"))
        assertNull(PermissionCatalog.categoryOf(""))
        assertEquals(DataCategory.NOTIFICATIONS, PermissionCatalog.categoryOf(SpecialAccessType.NOTIFICATION_LISTENER))
        assertNull(PermissionCatalog.categoryOf(SpecialAccessType.ACCESSIBILITY))
        for (name in PermissionCatalog.NAMES) assertTrue(name.startsWith("android.permission."), name)
        // 拦得住访问的那些权限（R19 用的）都要归得了类，不然"有某类权限的"会漏掉它们。
        for (permissions in OpCatalog.GATING_PERMISSIONS.values) {
            for (permission in permissions) assertTrue(PermissionCatalog.categoryOf(permission) != null, permission)
        }
    }

    // ---- 性质 ----

    private val categories: Arb<Set<DataCategory>> = Arb.set(Arb.enum<DataCategory>(), 0..3)

    private val accessTime: Arb<Long> = Arb.element(NOW - HOUR, NOW - DAY, NOW - DAY - 1, NOW - 9 * DAY)

    private val listItem: Arb<AppListItem> = arbitrary {
        AppListItem(
            packageName = "",
            uid = Arb.int(10_000..10_005).bind(),
            label = Arb.element("Example", "example", "示例", "", "Zed", "alpha").bind(),
            versionCode = 1,
            isSystem = Arb.boolean().bind(),
            hasLauncher = Arb.boolean().bind(),
            firstInstall = Arb.element(NOW - DAY, NOW - 2 * DAY, NOW - 300 * DAY).bind(),
            findings = Arb.enum<Severity>().orNull(0.5).bind().let { FindingSummary(it, if (it == null) 0 else Arb.int(1..3).bind()) },
            granted = categories.bind(),
            lastAccess = Arb.map(Arb.enum<DataCategory>(), accessTime, minSize = 0, maxSize = 3).bind(),
            backgroundBytes = Arb.long(0L..3L).orNull(0.3).bind(),
            sharedUid = Arb.boolean().bind(),
        )
    }

    /** 一批包名各不相同的行。 */
    private val items: Arb<List<AppListItem>> =
        Arb.list(listItem, 0..12).map { rows -> rows.mapIndexed { index, row -> row.copy(packageName = "com.example.app$index") } }

    private val filter: Arb<AppFilter> = arbitrary {
        AppFilter(
            query = Arb.element("", "", "exam", "APP1", "示", "zzz", " alpha ").bind(),
            kinds = Arb.set(Arb.enum<AppKind>(), 0..2).bind(),
            withFindings = Arb.boolean().bind(),
            noLauncher = Arb.boolean().bind(),
            granted = categories.bind(),
            accessed = categories.bind(),
        )
    }

    private val sort: Arb<AppSort> = Arb.enum<AppSort>()

    @Test
    fun `PT-29 筛选的结果正好是符合条件的那些，一个不多一个不少`() {
        PropTest.forAll(items, filter, sort) { rows, filter, sort ->
            val result = AppList.apply(rows, filter, sort, recentSince)
            val kept = result.map { it.packageName }.toSet()
            assertEquals(result.size, kept.size, "不能有重复")
            for (row in rows) {
                assertEquals(AppList.matches(row, filter, recentSince), row.packageName in kept, row.toString())
            }
            assertTrue(result.all { it in rows }, "结果里的行都是原来的行，内容不变")
        }
    }

    @Test
    fun `PT-30 结果和输入的顺序无关`() {
        PropTest.forAll(items, filter, sort) { rows, filter, sort ->
            val expected = AppList.apply(rows, filter, sort, recentSince)
            assertEquals(expected, AppList.apply(rows.reversed(), filter, sort, recentSince))
            assertEquals(expected, AppList.apply(rows.shuffled(java.util.Random(7)), filter, sort, recentSince))
        }
    }

    @Test
    fun `PT-31 排好以后相邻两行的先后符合所选的排序`() {
        PropTest.forAll(items, sort) { rows, sort ->
            val result = AppList.apply(rows, AppFilter(), sort, recentSince)
            assertEquals(rows.size, result.size, "不筛选时一行都不少")
            for ((a, b) in result.zipWithNext()) {
                when (sort) {
                    AppSort.SEVERITY -> assertTrue(a.findings >= b.findings)
                    AppSort.NAME -> assertTrue(String.CASE_INSENSITIVE_ORDER.compare(a.displayName, b.displayName) <= 0)
                    AppSort.BACKGROUND_TRAFFIC -> assertTrue((a.backgroundBytes ?: -1) >= (b.backgroundBytes ?: -1))
                    AppSort.LAST_ACCESS -> assertTrue((a.latestAccess ?: Long.MIN_VALUE) >= (b.latestAccess ?: Long.MIN_VALUE))
                    AppSort.INSTALLED -> assertTrue(a.firstInstall >= b.firstInstall)
                }
            }
        }
    }

    @Test
    fun `PT-32 多加一个条件，结果只会变少不会变多`() {
        PropTest.forAll(items, filter, filter) { rows, first, second ->
            val both = first.copy(
                query = first.query,
                kinds = first.kinds,
                withFindings = first.withFindings || second.withFindings,
                noLauncher = first.noLauncher || second.noLauncher,
            )
            val base = AppList.apply(rows, first, AppSort.NAME, recentSince).map { it.packageName }
            val narrowed = AppList.apply(rows, both, AppSort.NAME, recentSince).map { it.packageName }
            assertTrue(base.containsAll(narrowed))
            // 换一种排序不改变留下了哪些。
            assertEquals(base.toSet(), AppList.apply(rows, first, AppSort.SEVERITY, recentSince).map { it.packageName }.toSet())
        }
    }
}
