package io.github.handsomevictor.accessmonitor.ui.feed

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.Refresher
import io.github.handsomevictor.accessmonitor.core.feed.FeedChange
import io.github.handsomevictor.accessmonitor.core.feed.FeedLevels
import io.github.handsomevictor.accessmonitor.core.feed.SignatureShift
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.data.db.InMemoryDatabase
import io.github.handsomevictor.accessmonitor.data.gateway.FakeAppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeComponentGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeNetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakePackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeSpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.FakeUsageGateway
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshOutcome
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.repo.MonitorRepository
import io.github.handsomevictor.accessmonitor.data.repo.StoredFinding
import io.github.handsomevictor.accessmonitor.stopAndWait
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 从"手机上出现一个变化"一路走到"动态页的状态"，中间每一段都是真的:
 * 刷新流程、比对、规则引擎（不是空规则）、数据库、仓库、动态页的 ViewModel。假的只有读系统数据的网关。
 *
 * 守的是: 动态页那一行上标的级别，和规则引擎给这个应用算出来的那条提示是同一个级别。
 */
@RunWith(AndroidJUnit4::class)
class FeedRulesEndToEndTest {

    private val hour = 3_600_000L
    private val day = 24 * hour
    private val start = 20_000 * day + 10 * hour
    private var now = start
    private val packages = FakePackageGateway()
    private val special = FakeSpecialAccessGateway()
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var db: InMemoryDatabase
    private lateinit var repository: MonitorRepository
    private lateinit var viewModel: FeedViewModel

    private val chat = "com.example.chat"
    private val maps = "com.example.maps"

    // 系统核心组件的名字是系统里固定的，不是哪个用户的数据。
    private val systemUi = "com.android.systemui"

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = InMemoryDatabase(context)
        // 不传 rules: 用的是正式的规则引擎。
        val pipeline = RefreshPipeline(db.database, packages, special, FakeAppOpsGateway(), FakeNetStatsGateway(), FakeUsageGateway(), clock = { now })
        repository = MonitorRepository(db.database, pipeline, FakeComponentGateway(), clock = { now })
        viewModel = FeedViewModel(repository, Refresher(repository, scope), clock = { now }, zone = { ZoneId.of("UTC") }, started = SharingStarted.Eagerly)
        // 页面在的时候一直有人订阅；这里模拟它。
        scope.launch(Dispatchers.Main) { viewModel.state.collect { } }
    }

    @After
    fun close() {
        // 先等协程都停了再关数据库，见 stopAndWait 的说明。
        viewModel.stopAndWait()
        scope.stopAndWait()
        db.close()
    }

    private fun app(name: String, uid: Int, label: String, signer: String = "aa11", system: Boolean = false) = AppState(
        AppRecord(
            name, uid, label, 1, "1.0", isSystem = system, hasLauncher = true, installer = null,
            signingSha256 = setOf(signer), targetSdk = 35, firstInstall = start - 30 * day, lastUpdate = start - 30 * day,
        ),
        emptyMap(),
    )

    private fun refresh(vararg apps: AppState) {
        packages.result = Reading.Ok(apps.toList())
        val outcome = runBlocking { repository.refresh(RefreshTrigger.MANUAL) }
        assertTrue("刷新跑完了", outcome is RefreshOutcome.Done)
    }

    /** 数据库的查询和整理都在后台线程上，结果回到主线程: 等到 [done] 成立为止。 */
    private fun await(what: String, done: (FeedUiState) -> Boolean): FeedUiState {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.state.value
            if (done(state)) return state
            Thread.sleep(10)
        }
        throw AssertionError("等不到: $what。现在是 ${viewModel.state.value}")
    }

    private fun FeedUiState.rows() = days.flatMap { it.rows }

    private fun findingsOf(packageName: String): List<StoredFinding> = runBlocking { repository.findingsOf(packageName).first() }

    private fun rulesOf(packageName: String): Set<RuleId> = findingsOf(packageName).mapTo(LinkedHashSet()) { it.finding.rule }

    @Test
    fun `开了无障碍服务 - 动态页出现这一行，带着 R05 的级别；这个应用的提示里确实有 R05，级别和行上标的一样`() {
        // 第一次检查是起点: 只记下现状，不算变化。
        refresh(app(chat, 10_002, "Chat"), app(maps, 10_001, "Maps"))
        val baseline = await("第一次检查") { it.everRefreshed && !it.loading }
        assertEquals(emptyList<FeedDayUi>(), baseline.days)
        assertFalse("还没开无障碍，没有这条提示", RuleId.R05 in rulesOf(chat))

        // 一小时以后聊天应用开了无障碍服务，别的都没变。
        now = start + hour
        special.result = mapOf(SpecialAccessType.ACCESSIBILITY to Reading.Ok(setOf(chat)))
        refresh(app(chat, 10_002, "Chat"), app(maps, 10_001, "Maps"))

        // 变化记录和"还装着哪些应用"是两条查询，先后到: 等这一行出来，并且它的应用信息也到齐了。
        val state = await("开了无障碍的那一行") { current ->
            current.rows().any { it.packageName == chat && it.installed && it.appName == "Chat" } &&
                current.apps == listOf(FeedAppUi(chat, "Chat", installed = true))
        }

        // 动态页: 只有这一行，说的是聊天应用新开了无障碍服务，时间是发现它的那次检查。
        val row = state.rows().single()
        assertEquals(chat, row.packageName)
        assertEquals(FeedChange.Special(SpecialAccessType.ACCESSIBILITY, enabled = true), row.change)
        assertEquals(start + hour, row.time)
        assertEquals(listOf(20_000L), state.days.map { it.day })
        assertTrue(state.everRefreshed && state.hasRecords && !state.loading)

        // 行上的级别标记是 R05 的级别。
        assertEquals(RuleId.R05, FeedLevels.ruleOf(row.change))
        assertEquals(RuleId.R05.severity, row.severity)
        assertEquals(Severity.MEDIUM, row.severity)

        // 这个应用的提示里有规则引擎算出来的 R05: 级别和行上的一样，依据就是开着的无障碍服务，没有被标成信任。
        val finding = findingsOf(chat).single { it.finding.rule == RuleId.R05 }
        assertEquals(row.severity, finding.finding.severity)
        assertEquals(listOf<Evidence>(Evidence.Special(SpecialAccessType.ACCESSIBILITY)), finding.finding.evidence)
        assertEquals(start + hour, finding.firstSeen)
        assertFalse(finding.trusted)

        // 没变的那个应用: 动态页没有它的行，它也没有这条提示。
        assertFalse(RuleId.R05 in rulesOf(maps))
    }

    @Test
    fun `每一种带级别标记的变化 - 行上的级别和规则引擎给的那条提示一样；系统核心组件两边都是信息`() {
        val chatApp = app(chat, 10_002, "Chat")
        val system = app(systemUi, 1_000, "System UI", system = true)
        refresh(chatApp, system)
        await("第一次检查") { it.everRefreshed && !it.loading }

        // 聊天应用: 会带标记的特殊权限全部新开，签名整个换了。系统界面: 开了无障碍，签名也换了。
        now = start + hour
        special.result = FeedLevels.SPECIAL_RULES.keys.associateWith { type ->
            Reading.Ok(if (type == SpecialAccessType.ACCESSIBILITY) setOf(chat, systemUi) else setOf(chat))
        }
        refresh(
            chatApp.copy(app = chatApp.app.copy(signingSha256 = setOf("bb22"))),
            system.copy(app = system.app.copy(signingSha256 = setOf("cc33"))),
        )
        val expectedRows = FeedLevels.SPECIAL_RULES.size + 1 + 2
        val state = await("全部变化的行") { current ->
            current.rows().size == expectedRows && current.rows().all { it.installed } && current.apps.size == 2
        }

        val marked = state.rows().filter { it.severity != null }
        assertEquals("这些变化每一行都带标记", expectedRows, marked.size)
        for (row in marked) {
            val rule = FeedLevels.ruleOf(row.change)!!
            val finding = findingsOf(row.packageName).singleOrNull { it.finding.rule == rule }
            assertTrue("${row.packageName} 的 ${row.change} 标了级别，提示里却没有 $rule", finding != null)
            assertEquals("${row.packageName} $rule", finding!!.finding.severity, row.severity)
        }

        // 聊天应用是普通应用: 每条规则本来的级别。系统界面是核心组件: 一律是信息。
        val chatLevels = marked.filter { it.packageName == chat }.associate { FeedLevels.ruleOf(it.change)!! to it.severity }
        assertEquals((FeedLevels.SPECIAL_RULES.values + RuleId.R04).associateWith { it.severity }, chatLevels)
        assertEquals(setOf(Severity.MEDIUM, Severity.LOW, Severity.HIGH), chatLevels.values.toSet())
        val systemRows = marked.filter { it.packageName == systemUi }
        assertEquals(setOf(RuleId.R05, RuleId.R04), systemRows.map { FeedLevels.ruleOf(it.change) }.toSet())
        assertTrue(systemRows.all { it.severity == Severity.INFO })
        assertEquals(2, state.rows().count { (it.change as? FeedChange.Signature)?.shift == SignatureShift.REPLACED })
    }
}
