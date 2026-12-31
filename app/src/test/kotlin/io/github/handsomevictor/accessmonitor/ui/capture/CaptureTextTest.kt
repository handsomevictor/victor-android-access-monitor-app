package io.github.handsomevictor.accessmonitor.ui.capture

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.capture.SeenLine
import io.github.handsomevictor.accessmonitor.core.capture.SessionLine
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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 抓包记录写成文字: 页面测试里走不到的那些情况（跨天、数量是 1、读不出来的会话、很大的数）。 */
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
        selectedApps: Int? = null,
        apps: Int = 2,
        unknownOwner: Boolean = false,
        hosts: Int = 3,
        bareAddresses: Int = 0,
        traffic: Traffic = Traffic(5, 1_000, 2_000),
    ) = SessionLine(1, NOW - HOUR, durationMs, selectedApps, apps, unknownOwner, hosts, bareAddresses, traffic)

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
    fun `记到了什么 - 数量是 1 时用单数；一个认得出的应用都没有时不写 0 个应用`() {
        assertEquals("1 app · 1 domain name · 1 address without a domain name", text.found(line(apps = 1, hosts = 1, bareAddresses = 1)))
        assertEquals("2 apps · 3 domain names", text.found(line()))
        assertEquals("App not identified · 2 addresses without a domain name", text.found(line(apps = 0, unknownOwner = true, hosts = 0, bareAddresses = 2)))
        assertEquals("No connections recorded", text.found(line(apps = 0, hosts = 0, traffic = Traffic.NONE)))
        assertEquals("1 selected app", text.scope(line(selectedApps = 1)))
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
        assertEquals("认不出是哪个应用 · 2 个不知道域名的地址", text.found(line(apps = 0, unknownOwner = true, hosts = 0, bareAddresses = 2)))
        val seen = SeenLine(
            "198.51.100.7", addressOnly = true, HostSource.NONE, Traffic(1, 10, 20),
            firstSeen = NOW - HOUR, lastSeen = NOW - HOUR, sessions = 3, lastSessionId = 1, lastSessionStartedAt = null,
        )
        assertEquals("1 次连接 · 发出 10 B，收到 20 B\n最近一次：今天 11:00\n在 3 次抓包里见过\n不知道域名，只有地址", text.seenSummary(seen, TODAY).plain())
    }
}
