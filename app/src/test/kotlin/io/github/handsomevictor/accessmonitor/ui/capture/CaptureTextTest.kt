package io.github.handsomevictor.accessmonitor.ui.capture

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.capture.CaptureDefaults
import io.github.handsomevictor.accessmonitor.core.capture.SeenLine
import io.github.handsomevictor.accessmonitor.core.capture.SessionLine
import io.github.handsomevictor.accessmonitor.core.capture.SessionSort
import io.github.handsomevictor.accessmonitor.core.capture.Traffic
import io.github.handsomevictor.accessmonitor.core.net.HostSource
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureSamples.DAY
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureSamples.HOUR
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureSamples.MINUTE
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureSamples.NOW
import io.github.handsomevictor.accessmonitor.ui.capture.CaptureSamples.TODAY
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 抓包记录写成文字: 页面测试里走不到的那些情况（跨天、数量是 1、读不出来的会话、很大的数），和看不出来的字符（不断行的空格）。 */
@RunWith(AndroidJUnit4::class)
class CaptureTextTest {

    private val zone = TimeZone.getDefault()
    private lateinit var text: CaptureText

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        text = CaptureText(ApplicationProvider.getApplicationContext<Context>().resources)
    }

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun line(
        durationMs: Long? = 30 * MINUTE,
        selected: Set<String>? = null,
        apps: Int = 2,
        unknownOwner: Boolean = false,
        hosts: Int = 3,
        bareAddresses: Int = 0,
        traffic: Traffic = Traffic(5, 1_000, 2_000),
    ) = SessionLine(1, NOW - HOUR, durationMs, selected, apps, unknownOwner, hosts, bareAddresses, traffic)

    private val chat = "com.example.chat"
    private val maps = "com.example.maps"
    private val names = mapOf(chat to "Chat", maps to "Maps", "com.example.notes" to "notes", "com.example.zebra" to "Zebra")

    @Test
    fun `时长的选项 - 几分钟，或者不限时；数字和单位不在中间断行`() {
        assertEquals("10\u00A0min", text.durationOption(10))
        assertEquals("60 min", text.durationOption(60).plain())
        assertEquals("No time limit", text.durationOption(CaptureDefaults.UNLIMITED))
    }

    @Test
    fun `选了哪些应用 - 没选、选了一个、选了几个、名称没写全`() {
        assertEquals("No apps chosen yet", text.picked(0, emptyList()))
        assertEquals("1 app chosen\nChat", text.picked(1, listOf("Chat")).plain())
        assertEquals("3 apps chosen\nChat, Maps, Notes", text.picked(3, listOf("Chat", "Maps", "Notes")).plain())
        assertEquals("4 apps chosen\nChat, Maps, Notes and 1 more", text.picked(4, listOf("Chat", "Maps", "Notes")).plain())
        // 名称还没读出来: 只写数目。
        assertEquals("2 apps chosen", text.picked(2, emptyList()).plain())
        assertEquals("No apps chosen yet", text.pickedCount(0))
        assertEquals("5\u00A0apps chosen", text.pickedCount(5))
    }

    @Test
    fun `几个名称连成一句 - 没有名称是空的；写不全的写还有几个`() {
        assertNull(text.names(emptyList()))
        assertEquals("Chat", text.names(listOf("Chat")))
        assertEquals("Chat, Maps", text.names(listOf("Chat", "Maps")))
        assertEquals("Chat, Maps and 40 more", text.names(listOf("Chat", "Maps"), total = 42)?.plain())
        assertEquals("", text.sharedList(emptyList()))
    }

    @Test
    fun `正在抓 - 什么时候停、目前记到了什么`() {
        assertEquals("By itself, today at 12:10 PM", text.stops(NOW + 10 * MINUTE, TODAY).plain())
        // 跨到明天的也说得清是哪一天。
        assertEquals("By itself, Jun 16 at 12:30 AM", text.stops(NOW + 12 * HOUR + 30 * MINUTE, TODAY).plain())
        assertEquals("No time limit. It keeps running, and keeps using battery, until you stop it.", text.stops(null, TODAY))
        assertEquals("Today at 11:00 AM", text.moment(NOW - HOUR, TODAY).plain())

        assertEquals("Nothing yet", text.recorded(null))
        assertEquals("Nothing yet", text.recorded(line(apps = 0, hosts = 0, traffic = Traffic(0, 0, 0))))
        assertEquals("2 apps · 3 domain names", text.recorded(line()).plain())
    }

    @Test
    fun `抓了哪些应用 - 全部应用，或者选中的那几个的名称 - 按名称排，最多三个，后面写还有几个`() {
        assertEquals("All apps", text.scope(null))
        assertEquals("All apps", text.scope(null, names))
        assertEquals("Chat", text.scope(setOf(chat), names))
        // 按名称排，不分大小写；不是按包名，也不是按选的先后。
        assertEquals("Chat, Maps, notes", text.scope(setOf("com.example.notes", maps, chat), names))
        assertEquals("Chat, Maps, notes and 1 more", text.scope(setOf("com.example.zebra", "com.example.notes", maps, chat), names).plain())
        assertEquals(3, CaptureText.SCOPE_NAMES)
        // 查不到名称的（已经卸载的、没有名称的）写包名，和别的一起排。
        assertEquals("Chat, com.example.gone", text.scope(setOf("com.example.gone", chat), names))
        assertEquals("com.example.chat", text.scope(setOf(chat)))
        // "还有 2 个"里的数字和后面的词不在中间断行。
        assertTrue("and 2\u00A0more" in text.scope(setOf(chat, maps, "com.example.notes", "com.example.zebra", "com.example.gone"), names))
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `中文 - 时长的选项、选了哪些应用、什么时候自己停`() {
        assertEquals("30 分钟", text.durationOption(30).plain())
        assertEquals("不限时", text.durationOption(CaptureDefaults.UNLIMITED))
        assertEquals("还没有选", text.picked(0, emptyList()))
        assertEquals("已选 4 个应用\n甲、乙、丙，还有 1 个", text.picked(4, listOf("甲", "乙", "丙")).plain())
        // 时刻在一句的开头。
        assertEquals("今天 12:10 自动停止", text.stops(NOW + 10 * MINUTE, TODAY).plain())
        assertEquals("全部应用", text.scope(null))
        assertEquals("Chat、com.example.gone、Maps，还有 2 个", text.scope(setOf(chat, maps, "com.example.notes", "com.example.zebra", "com.example.gone"), names).plain())
        assertEquals("不限时。在你手动停止之前会一直运行、一直耗电。", text.stops(null, TODAY))
        assertEquals("还没有记到连接", text.recorded(null))
    }

    @Test
    fun `从什么时候到什么时候 - 同一分钟只写一个；同一天后一个只写几点；跨天两个都写全`() {
        assertEquals("Today at 10:00 AM", text.timeRange(NOW - 2 * HOUR, NOW - 2 * HOUR + 20_000, TODAY).plain())
        assertEquals("Today at 10:00 AM to 11:30 AM", text.timeRange(NOW - 2 * HOUR, NOW - 30 * MINUTE, TODAY).plain())
        assertEquals("Yesterday at 11:00 PM to today at 1:00 AM", text.timeRange(NOW - 13 * HOUR, NOW - 11 * HOUR, TODAY).plain())
        assertEquals("Jun 6 at 12:00 PM to yesterday at 12:00 PM", text.timeRange(NOW - 9 * DAY, NOW - DAY, TODAY).plain())
    }

    @Test
    fun `持续多久 - 不知道的是 null；同一刻开始和结束的写不到 1 分钟，不写 0`() {
        assertNull(text.duration(line(durationMs = null)))
        assertEquals("under 1 min", text.duration(line(durationMs = 0))?.plain())
        assertEquals("1 h 5 min", text.duration(line(durationMs = 65 * MINUTE))?.plain())
    }

    @Test
    fun `开了很多天的 - 超过 48 小时写几天几小时，48 小时以内照旧；数字和单位不在中间断行`() {
        assertEquals("48 h", text.duration(line(durationMs = 48 * HOUR))?.plain())
        assertEquals("2 d", text.duration(line(durationMs = 48 * HOUR + MINUTE))?.plain())
        assertEquals("40\u00A0d 2\u00A0h", text.duration(line(durationMs = 40 * DAY + 2 * HOUR)))
        assertEquals("Lasted 40 d 2 h · Scope: all apps", text.sessionSummary(line(durationMs = 40 * DAY + 2 * HOUR)).plain().lines().first())
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 开了很多天的`() {
        assertEquals("40\u00A0天 2\u00A0小时", text.duration(line(durationMs = 40 * DAY + 2 * HOUR)))
        assertEquals("持续 40 天 2 小时 · 范围：全部应用", text.sessionSummary(line(durationMs = 40 * DAY + 2 * HOUR)).plain().lines().first())
        assertEquals("持续 7 天 · 范围：全部应用", text.sessionSummary(line(durationMs = 7 * DAY)).plain().lines().first())
    }

    @Test
    fun `记到了什么 - 数量是 1 时用单数；一个认得出的应用都没有时不写 0 个应用`() {
        assertEquals("1 app · 1 domain name · 1 address without a domain name", text.found(line(apps = 1, hosts = 1, bareAddresses = 1)).plain())
        assertEquals("2 apps · 3 domain names", text.found(line()).plain())
        assertEquals("App not identified · 2 addresses without a domain name", text.found(line(apps = 0, unknownOwner = true, hosts = 0, bareAddresses = 2)).plain())
        assertEquals("No connections recorded", text.found(line(apps = 0, hosts = 0, traffic = Traffic.NONE)))
    }

    @Test
    fun `列表里一次抓包的摘要 - 范围和有连接的应用数各写明是哪一个；选中的应用写出名称，单独一行；流量单独一行`() {
        assertEquals(
            "Lasted 30 min · Scope: all apps\n2 apps made connections · 3 domain names\nData: 3.0 KB",
            text.sessionSummary(line()).plain(),
        )
        assertEquals(
            "Didn't end normally\nScope: Chat\n1 app made connections · 1 domain name · 1 address without a domain name\nData: 3.0 KB",
            text.sessionSummary(line(durationMs = null, selected = setOf(chat), apps = 1, hosts = 1, bareAddresses = 1), names).plain(),
        )
        // 一个认得出的应用都没有: 不写"0 个应用有连接"。
        assertEquals(
            "Lasted 30 min\nScope: Chat, Maps\nApp not identified · 2 addresses without a domain name\nData: 3.0 KB",
            text.sessionSummary(line(selected = setOf(maps, chat), apps = 0, unknownOwner = true, hosts = 0, bareAddresses = 2), names).plain(),
        )
        // 名称表里查不到的写包名。
        assertEquals("Scope: com.example.chat", text.sessionSummary(line(selected = setOf(chat))).lines()[1])
        // 一条连接都没有记到: 没有流量那一行。
        assertEquals(
            "Lasted 30 min · Scope: all apps\nNo connections recorded",
            text.sessionSummary(line(apps = 0, hosts = 0, traffic = Traffic.NONE)).plain(),
        )
    }

    @Test
    fun `数字和它后面的词之间是不断行的空格 - 一行放不下时不会把数字单独留在行尾`() {
        val nbsp = '\u00A0'
        val summary = text.sessionSummary(line(bareAddresses = 4))
        for (kept in listOf("2${nbsp}apps made connections", "3${nbsp}domain names", "4${nbsp}addresses without", "3.0${nbsp}KB")) {
            assertTrue("$kept 不在 $summary 里", kept in summary)
        }
        assertTrue("2${nbsp}apps" in text.found(line()))
        val seen = seen(sessions = 2)
        assertTrue("5${nbsp}connections" in text.seenSummary(seen, TODAY))
        assertTrue("2${nbsp}captures" in text.seenSummary(seen, TODAY))
        assertTrue("2${nbsp}captures" in text.connectionsIntro(2))
        assertTrue("12${nbsp}entries" in text.showAll(12))
    }

    private fun seen(sessions: Int = 1, addressOnly: Boolean = false, source: HostSource = HostSource.SNI) = SeenLine(
        if (addressOnly) "198.51.100.7" else "example.com", addressOnly, if (addressOnly) HostSource.NONE else source, Traffic(5, 1_000, 2_000),
        firstSeen = NOW - 2 * HOUR, lastSeen = NOW - HOUR, sessions = sessions, lastSessionId = 1, lastSessionStartedAt = NOW - 3 * HOUR,
    )

    @Test
    fun `详情页的一行 - 两行；只在一次抓包里见过的不写见过几次；只有地址的写在标题里`() {
        assertEquals("5 connections · 1.0 KB sent, 2.0 KB received\nLast seen today at 11:00 AM", text.seenSummary(seen(), TODAY).plain())
        assertEquals(
            "5 connections · 1.0 KB sent, 2.0 KB received\nLast seen today at 11:00 AM · Seen in 3 captures",
            text.seenSummary(seen(sessions = 3), TODAY).plain(),
        )
        assertEquals("example.com", text.seenTitle(seen()))
        assertEquals("198.51.100.7 (domain name unknown)", text.seenTitle(seen(addressOnly = true)))
        // 摘要里不再另起一行写"不知道域名"。
        assertEquals(2, text.seenSummary(seen(addressOnly = true, sessions = 2), TODAY).lines().size)
    }

    @Test
    fun `放不下一行的名字 - 在点、冒号、连字符后面留断行位置；分隔点跟着后一项，不挂在行尾`() {
        val gap = "\u200B"
        assertEquals("edge-${gap}cache.${gap}example.${gap}net", CaptureText.breakable("edge-cache.example.net"))
        assertEquals("2001:${gap}db8:${gap}:${gap}10", CaptureText.breakable("2001:db8::10"))
        assertEquals("com.${gap}example.${gap}chat", CaptureText.breakable("com.example.chat"))
        // 去掉看不见的字符就是原来的名字。
        assertEquals(CaptureSamples.LONG_HOST, CaptureText.breakable(CaptureSamples.LONG_HOST).plain())
        assertTrue(CaptureSamples.LONG_HOST.length > 60)

        val summary = text.sessionSummary(line(bareAddresses = 4))
        assertTrue(summary, " ·\u00A03\u00A0domain names ·\u00A04\u00A0addresses" in summary)
        assertFalse(summary, "·\n" in summary || "· " in summary)
    }

    @Test
    fun `字体放得很大时 - 并排的几项各占一行，没有分隔点；每一项里的字不变`() {
        val stacked = CaptureText(ApplicationProvider.getApplicationContext<Context>().resources, stacked = true)
        assertEquals("2 apps\n3 domain names\n4 addresses without a domain name", stacked.found(line(bareAddresses = 4)).plain())
        assertEquals(
            "Lasted 30 min\nScope: all apps\n2 apps made connections\n3 domain names\nData: 3.0 KB",
            stacked.sessionSummary(line()).plain(),
        )
        assertEquals(
            "5 connections\n1.0 KB sent, 2.0 KB received\nLast seen today at 11:00 AM\nSeen in 3 captures",
            stacked.seenSummary(seen(sessions = 3), TODAY).plain(),
        )
        for (summary in listOf(stacked.found(line(bareAddresses = 4)), stacked.sessionSummary(line()), stacked.seenSummary(seen(sessions = 3), TODAY))) {
            assertFalse(summary, "·" in summary)
        }
        // 只有一项的不受影响。
        assertEquals(text.found(line(apps = 0, hosts = 0, traffic = Traffic.NONE)), stacked.found(line(apps = 0, hosts = 0, traffic = Traffic.NONE)))
    }

    @Test
    fun `认不出是哪个应用的那一组 - 收着的时候摘要最前面多一行为什么认不出`() {
        val group = CaptureSamples.session().apps.single { it.packageName == null && !it.shared }.group
        val collapsed = text.groupSummary(group, unknown = true).plain().lines()
        assertEquals("The phone didn't say which app made these. That is common for the system's own connections.", collapsed.first())
        assertEquals(text.groupSummary(group).plain().lines(), collapsed.drop(1))
    }

    @Test
    fun `域名是怎么知道的 - 只有推断的和没加密的才写；最常见的那种和只有地址的不写`() {
        assertEquals("Domain name inferred from name lookups during the capture, so it may be wrong", text.source(HostSource.DNS))
        assertEquals("Domain name seen in an unencrypted web request", text.source(HostSource.HTTP_HOST))
        assertNull(text.source(HostSource.SNI))
        assertNull(text.source(HostSource.NONE))
    }

    @Test
    fun `很大的数照原样写，不会变成别的数`() {
        val seen = SeenLine(
            "example.com", addressOnly = false, HostSource.SNI, Traffic(5_000_000_000, 0, Long.MAX_VALUE),
            firstSeen = NOW - HOUR, lastSeen = NOW - HOUR, sessions = 1, lastSessionId = 1, lastSessionStartedAt = null,
        )
        val first = text.seenSummary(seen, TODAY).plain().lines().first()
        assertEquals("5000000000 connections · 0 B sent, 9223372 TB received", first)
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 跨天的时间、不知道域名的地址、只在一次里见过`() {
        assertEquals("昨天 23:00 到 今天 01:00", text.timeRange(NOW - 13 * HOUR, NOW - 11 * HOUR, TODAY).plain())
        assertEquals("认不出是哪个应用 · 2 个不知道域名的地址", text.found(line(apps = 0, unknownOwner = true, hosts = 0, bareAddresses = 2)).plain())
        val seen = SeenLine(
            "198.51.100.7", addressOnly = true, HostSource.NONE, Traffic(1, 10, 20),
            firstSeen = NOW - HOUR, lastSeen = NOW - HOUR, sessions = 3, lastSessionId = 1, lastSessionStartedAt = null,
        )
        assertEquals("1 次连接 · 发出 10 B，收到 20 B\n最近一次：今天 11:00 · 在 3 次抓包里见过", text.seenSummary(seen, TODAY).plain())
        assertEquals("198.51.100.7（不知道域名）", text.seenTitle(seen))
        assertEquals("最近一次：今天 11:00", text.seenSummary(seen(), TODAY).plain().lines().last())
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 列表里的摘要；数字和量词之间是不断行的空格；时间前面没有多余的空格`() {
        assertEquals(
            "没有正常结束\n范围：Chat、Maps\n2 个应用有连接 · 3 个域名 · 4 个不知道域名的地址\n流量：3.0 KB",
            text.sessionSummary(line(durationMs = null, selected = setOf(chat, maps), bareAddresses = 4), names).plain(),
        )
        assertEquals("持续 30 分钟 · 范围：全部应用", text.sessionSummary(line()).plain().lines().first())
        assertEquals("手机没说是哪个应用发起的，系统自己的连接常常这样", text.groupSummary(CaptureSamples.session().apps.last().group, unknown = true).lines().first())
        val nbsp = '\u00A0'
        val summary = text.sessionSummary(line(bareAddresses = 4))
        for (kept in listOf("2${nbsp}个应用有连接", "3${nbsp}个域名", "4${nbsp}个不知道域名的地址")) {
            assertTrue("$kept 不在 $summary 里", kept in summary)
        }
        assertTrue("5${nbsp}次连接" in text.seenSummary(seen(sessions = 2), TODAY))
        assertTrue("2${nbsp}次抓包" in text.seenSummary(seen(sessions = 2), TODAY))
        // 时间在一句的开头: 以"今天"开头时前面没有空格。
        assertEquals("今天 11:00 开始的这次抓包，记到的连接会全部删掉。删了就找不回来。", text.deleteDeleted(line(), TODAY).plain())
        assertEquals("域名是根据抓包期间的域名查询推断的，可能不准", text.source(HostSource.DNS))
    }

    // ---------------------------------------------------------------- 全部应用，除了选中的

    @Test
    fun `不抓的应用 - 挑了几个写不抓几个；范围只写一句，是哪几个另外写`() {
        assertEquals("No apps chosen yet", text.picked(0, emptyList(), excluding = true))
        assertEquals("1 app left out\nChat", text.picked(1, listOf("Chat"), excluding = true).plain())
        assertEquals("4 apps left out\nChat, Maps, Notes and 1 more", text.picked(4, listOf("Chat", "Maps", "Notes"), excluding = true).plain())
        assertEquals("No apps chosen yet", text.pickedCount(0, excluding = true))
        assertEquals("5\u00A0apps left out", text.pickedCount(5, excluding = true))

        // 范围那一项不列名称: 接在"除了"后面的话，"还有 2 个"读不出是抓了还是没抓。
        assertEquals("All apps except the ones left out", text.scope(null, names, excluded = setOf(chat)))
        // 是哪几个: 写法和选中的那几个一样，按名称排，最多三个，查不到名称的写包名。
        assertEquals("Chat", text.excluded(setOf(chat), names))
        assertEquals("Chat, Maps, notes and 1 more", text.excluded(setOf("com.example.zebra", "com.example.notes", maps, chat), names).plain())
        assertEquals("Chat, com.example.gone", text.excluded(setOf("com.example.gone", chat), names))
        assertEquals("com.example.chat", text.excluded(setOf(chat)))
    }

    @Test
    fun `列表里一次抓包的摘要 - 除了几个应用的那种，写出没有抓的是谁，单独一行`() {
        assertEquals(
            "Lasted 30 min\nScope: all apps, leaving out Chat, Maps\n2 apps made connections · 3 domain names\nData: 3.0 KB",
            text.sessionSummary(line().copy(excluded = setOf(maps, chat)), names).plain(),
        )
        assertEquals("Scope: all apps, leaving out com.example.chat", text.sessionSummary(line().copy(excluded = setOf(chat))).lines()[1])
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 不抓的应用`() {
        assertEquals("不抓 4 个应用\n甲、乙、丙，还有 1 个", text.picked(4, listOf("甲", "乙", "丙"), excluding = true).plain())
        assertEquals("不抓 1\u00A0个应用", text.pickedCount(1, excluding = true))
        assertEquals("全部应用，除了不抓的", text.scope(null, names, excluded = setOf(chat)))
        assertEquals("Chat、Maps", text.excluded(setOf(maps, chat), names))
        assertEquals(
            "持续 30 分钟\n范围：全部应用；没有抓：Chat、Maps\n2 个应用有连接 · 3 个域名\n流量：3.0 KB",
            text.sessionSummary(line().copy(excluded = setOf(maps, chat)), names).plain(),
        )
    }

    // ---------------------------------------------------------------- 上次更新、排序

    @Test
    fun `上次更新 - 写到秒；还没有写过库的写还没有更新`() {
        // 11:59:42。只写到分的话，隔几秒刷新一次看不出变化。
        assertEquals("Updated 11:59:42 AM", text.updated(CaptureSamples.LIVE_WRITTEN).plain())
        assertEquals("Updated 12:00:00 PM", text.updated(NOW).plain())
        assertEquals("Not updated yet", text.updated(null))
    }

    @Test
    fun `一组的摘要 - 要的时候把连接次数写在最前面；平时不写`() {
        val chatGroup = CaptureSamples.session().apps.single { it.packageName == CaptureSamples.CHAT }.group
        assertEquals("3 domain names · 2 addresses without a domain name\nData: 8.9 MB", text.groupSummary(chatGroup).plain())
        assertEquals(
            "32 connections · 3 domain names · 2 addresses without a domain name\nData: 8.9 MB",
            text.groupSummary(chatGroup, connections = true).plain(),
        )
        // 数字和后面的词不在中间断行。
        assertTrue("32\u00A0connections" in text.groupSummary(chatGroup, connections = true))
    }

    @Test
    fun `排序 - 三种排法的名字，和按钮上写的字`() {
        assertEquals(listOf("Data", "Name", "Connections"), SessionSort.entries.map(text::sortName))
        assertEquals(listOf("Sort: Data", "Sort: Name", "Sort: Connections"), SessionSort.entries.map(text::sortLabel))
    }

    @Test
    @Config(qualifiers = "+zh-rCN")
    fun `中文 - 上次更新、排序`() {
        assertEquals("上次更新 11:59:42", text.updated(CaptureSamples.LIVE_WRITTEN).plain())
        assertEquals("还没有更新", text.updated(null))
        assertEquals(listOf("排序：流量", "排序：名称", "排序：连接数"), SessionSort.entries.map(text::sortLabel))
    }
}
