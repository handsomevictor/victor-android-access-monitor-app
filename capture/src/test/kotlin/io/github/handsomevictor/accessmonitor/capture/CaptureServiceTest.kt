package io.github.handsomevictor.accessmonitor.capture

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.net.CaptureScope
import io.github.handsomevictor.accessmonitor.core.net.MergedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowVpnService
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/** 测试用的 Application: 把会话记在内存里。 */
class TestCaptureApp : Application(), CaptureHost {
    val log = CopyOnWriteArrayList<String>()

    private val store = object : CaptureStore {
        override suspend fun start(scope: CaptureScope): Long {
            log += "start ${CaptureScope.encode(scope)}"
            return 41
        }

        override suspend fun recordRows(sessionId: Long, rows: Collection<MergedFlow>): Boolean = true

        override suspend fun end(sessionId: Long): Boolean {
            log += "end $sessionId"
            return true
        }

        override suspend fun discard(sessionId: Long): Boolean {
            log += "discard $sessionId"
            return true
        }

        override suspend fun closeUnfinished(): Int = 0
    }

    override val captureSessions = CaptureSessions(store)
    override val captureNotificationIcon: Int = android.R.drawable.ic_menu_info_details
    override fun captureContentIntent(): PendingIntent? = null
}

/**
 * 开始和停止的入口、拒绝开始的各种情况、没开始成时的收尾、通知。
 *
 * 真的建 VPN、读网卡、转发在这里测不了（要真的系统），由模拟器上的端到端检查管。
 * 这里的系统不会把 VPN 建起来，正好用来测"没建起来"这条路。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = TestCaptureApp::class)
class CaptureServiceTest {

    private val app: TestCaptureApp = ApplicationProvider.getApplicationContext()
    private val controller = CaptureController.instance
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val request = CaptureRequest(CaptureScope.All, 10)

    @Before
    fun reset() {
        // 整个进程共用一个，上一条测试留下的状态要清掉。
        controller.update(CaptureState.Idle)
        // 默认: 用户已经同意过，有联网权限，没有别的 VPN。
        ShadowVpnService.setPrepareResult(null)
        shadowOf(app).grantPermissions(Manifest.permission.INTERNET)
    }

    private fun consentNeeded() {
        ShadowVpnService.setPrepareResult(Intent("consent"))
    }

    @Suppress("DEPRECATION") // activeNetworkInfo: 测试用的系统登记一张网时要一个这样的对象。
    private fun otherVpnConnected() {
        val network = ShadowNetwork.newInstance(77)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        shadowOf(connectivity).addNetwork(network, connectivity.activeNetworkInfo)
        shadowOf(connectivity).setNetworkCapabilities(network, capabilities)
    }

    /** 让现在用的那张网有可以配给 VPN 的 DNS 服务器。 */
    private fun networkWithDns() {
        val link = LinkProperties()
        link.setDnsServers(listOf(InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 53))))
        shadowOf(connectivity).setLinkProperties(connectivity.activeNetwork, link)
    }

    private fun startedService(): Intent? = shadowOf(app).nextStartedService

    private fun service(intent: Intent): ServiceController<CaptureVpnService> =
        Robolectric.buildService(CaptureVpnService::class.java, intent).create().startCommand(0, 1)

    private fun idleMain() = shadowOf(Looper.getMainLooper()).idle()

    /** 等状态变成想要的。等不到时把实际的状态写进失败的消息。 */
    private fun awaitState(what: String, expected: (CaptureState) -> Boolean) {
        try {
            await(what) { expected(controller.state.value) }
        } catch (e: AssertionError) {
            throw AssertionError("${e.message}。实际的状态: ${controller.state.value}；会话: ${app.log}")
        }
    }

    // ---------------------------------------------------------------- 入口: 开始

    @Test
    fun `都没问题 - 启动服务，状态变成正在开始；启动的指令里带着范围和时长`() {
        val selected = CaptureScope.Selected(setOf("com.example.b", "com.example.a"))
        assertEquals(StartResult.Started, controller.start(app, CaptureRequest(selected, 60)))
        assertEquals(CaptureState.Starting(selected), controller.state.value)
        val intent = startedService()!!
        assertEquals(CaptureVpnService::class.java.name, intent.component?.className)
        assertEquals(app.packageName, intent.component?.packageName)
        val plan = CaptureVpnService.planFrom(intent, debuggable = false)!!
        assertEquals(selected, plan.scope)
        assertEquals(3_600_000L, plan.durationMs)
    }

    @Test
    fun `没有联网权限 - 拒绝，不启动服务`() {
        shadowOf(app).denyPermissions(Manifest.permission.INTERNET)
        assertEquals(StartResult.Refused(StartRefusal.NO_NETWORK_PERMISSION), controller.start(app, request))
        assertEquals(CaptureState.Refused(StartRefusal.NO_NETWORK_PERMISSION), controller.state.value)
        assertNull(startedService())
    }

    @Test
    fun `别的 VPN 连着 - 拒绝，不启动服务，也不去请求同意`() {
        otherVpnConnected()
        // 别的 VPN 连着的时候，系统对本应用也说"还没同意"。
        consentNeeded()
        assertEquals(StartResult.Refused(StartRefusal.OTHER_VPN_ACTIVE), controller.start(app, request))
        assertEquals(CaptureState.Refused(StartRefusal.OTHER_VPN_ACTIVE), controller.state.value)
        assertNull(startedService())
    }

    @Test
    fun `用户还没同意 - 交给界面去请求，不启动服务；同意以后再来一次就开始`() {
        consentNeeded()
        assertEquals(StartResult.NeedsConsent, controller.start(app, request))
        assertEquals(CaptureState.NeedsConsent, controller.state.value)
        assertNotNull(controller.consentIntent(app))
        assertNull(startedService())

        ShadowVpnService.setPrepareResult(null)
        assertNull(controller.consentIntent(app))
        assertEquals(StartResult.Started, controller.start(app, request))
        assertNotNull(startedService())
    }

    @Test
    fun `已经在抓 - 拒绝，原来的状态不动`() {
        val running = CaptureState.Running(5, 1_000, null, CaptureScope.All)
        for (busy in listOf(CaptureState.Starting(CaptureScope.All), running, CaptureState.Stopping(StopReason.USER, 5))) {
            controller.update(busy)
            assertEquals(StartResult.Refused(StartRefusal.ALREADY_RUNNING), controller.start(app, request))
            assertEquals(busy, controller.state.value)
        }
        assertNull(startedService())
        // 停了以后可以再开始。
        controller.update(CaptureState.Stopped(StopReason.TIME_UP, 5))
        assertEquals(StartResult.Started, controller.start(app, request))
    }

    @Test
    fun `没有在抓的时候停止 - 什么都不做`() {
        assertFalse(controller.stop())
        assertEquals(CaptureState.Idle, controller.state.value)
    }

    @Test
    fun `没有在抓的时候要求马上写 - 什么都不做，马上返回`() {
        assertFalse(runBlocking { controller.writeNow() })
        assertEquals(CaptureState.Idle, controller.state.value)
    }

    @Test
    fun `写进库的时刻 - 只记在正在抓的这一次上；别的状态、别的会话不动`() {
        val running = CaptureState.Running(5, 1_000, null, CaptureScope.All)
        assertNull(running.lastWrittenAt)
        controller.update(running)
        controller.written(5, 2_000)
        assertEquals(running.copy(lastWrittenAt = 2_000), controller.state.value)
        controller.written(5, 3_000)
        assertEquals(running.copy(lastWrittenAt = 3_000), controller.state.value)
        // 别的会话的不算。
        controller.written(6, 9_000)
        assertEquals(running.copy(lastWrittenAt = 3_000), controller.state.value)

        // 已经在收尾、停了、空闲: 不会被盖回"正在抓"。
        for (other in listOf(CaptureState.Stopping(StopReason.USER, 5), CaptureState.Stopped(StopReason.USER, 5), CaptureState.Idle, CaptureState.Starting(CaptureScope.All))) {
            controller.update(other)
            controller.written(5, 4_000)
            assertEquals(other, controller.state.value)
        }
    }

    // ---------------------------------------------------------------- 启动指令

    @Test
    fun `启动指令 - 时长只能是那几个选项；读不懂的不开始`() {
        fun intent(scope: String?, minutes: Int?, testMs: Long? = null) = Intent().apply {
            if (scope != null) putExtra(CaptureVpnService.EXTRA_SCOPE, scope)
            if (minutes != null) putExtra(CaptureVpnService.EXTRA_DURATION_MINUTES, minutes)
            if (testMs != null) putExtra(CaptureVpnService.EXTRA_TEST_DURATION_MS, testMs)
        }
        fun duration(intent: Intent, debuggable: Boolean = false) = CaptureVpnService.planFrom(intent, debuggable)?.durationMs

        assertEquals(600_000L, duration(intent("*", 10)))
        assertEquals(1_800_000L, duration(intent("*", 30)))
        // 没写时长: 默认的 30 分钟。
        assertEquals(1_800_000L, duration(intent("*", null)))
        // 不限时。
        val unlimited = CaptureVpnService.planFrom(intent("*", CaptureDefaults.UNLIMITED), debuggable = false)!!
        assertNull(unlimited.durationMs)
        // 不在选项里的时长、没有范围、读不懂的范围: 不开始。
        assertNull(CaptureVpnService.planFrom(intent("*", 5), debuggable = false))
        assertNull(CaptureVpnService.planFrom(intent("*", -7), debuggable = false))
        assertNull(CaptureVpnService.planFrom(intent(null, 10), debuggable = false))
        assertNull(CaptureVpnService.planFrom(intent("not a package,", 10), debuggable = false))
        assertEquals(CaptureScope.Selected(setOf("com.example.a")), CaptureVpnService.planFrom(intent("com.example.a", 10), false)?.scope)
        assertEquals(CaptureScope.AllExcept(setOf("com.example.a", "com.example.b")), CaptureVpnService.planFrom(intent("*-com.example.b,com.example.a", 10), false)?.scope)
        assertNull(CaptureVpnService.planFrom(intent("*-", 10), debuggable = false))
    }

    @Test
    fun `测试用的短时长 - 只有可调试的版本认，正式版忽略`() {
        val intent = CaptureVpnService.startIntent(app, request).putExtra(CaptureVpnService.EXTRA_TEST_DURATION_MS, 4_000L)
        assertEquals(4_000L, CaptureVpnService.planFrom(intent, debuggable = true)?.durationMs)
        assertEquals(600_000L, CaptureVpnService.planFrom(intent, debuggable = false)?.durationMs)
        // 不是正数的不算。
        intent.putExtra(CaptureVpnService.EXTRA_TEST_DURATION_MS, -1L)
        assertEquals(600_000L, CaptureVpnService.planFrom(intent, debuggable = true)?.durationMs)
    }

    // ---------------------------------------------------------------- 服务: 没开始成的各种情况

    @Test
    fun `服务自己再判断一遍 - 不经过入口直接启动服务，别的 VPN 连着时一样拒绝`() {
        otherVpnConnected()
        val service = service(CaptureVpnService.startIntent(app, request))
        assertEquals(CaptureState.Refused(StartRefusal.OTHER_VPN_ACTIVE), controller.state.value)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        // 没进过前台，没有通知，没有在库里开会话。
        assertNull(shadowOf(service.get()).lastForegroundNotification)
        assertTrue(app.log.isEmpty())
    }

    @Test
    fun `服务自己再判断一遍 - 没同意、没有联网权限`() {
        consentNeeded()
        val first = service(CaptureVpnService.startIntent(app, request))
        assertEquals(CaptureState.NeedsConsent, controller.state.value)
        assertTrue(shadowOf(first.get()).isStoppedBySelf)

        ShadowVpnService.setPrepareResult(null)
        shadowOf(app).denyPermissions(Manifest.permission.INTERNET)
        val second = service(CaptureVpnService.startIntent(app, request))
        assertEquals(CaptureState.Refused(StartRefusal.NO_NETWORK_PERMISSION), controller.state.value)
        assertTrue(shadowOf(second.get()).isStoppedBySelf)
        assertTrue(app.log.isEmpty())
    }

    @Test
    fun `读不懂的启动指令、系统自己来启动 - 不开始，服务马上结束`() {
        val bad = service(Intent(app, CaptureVpnService::class.java).setAction(CaptureVpnService.ACTION_START))
        assertEquals(CaptureState.Stopped(StopReason.START_FAILED, null), controller.state.value)
        assertTrue(shadowOf(bad.get()).isStoppedBySelf)

        controller.update(CaptureState.Idle)
        val bare = service(Intent(app, CaptureVpnService::class.java))
        assertEquals(CaptureState.Idle, controller.state.value)
        assertTrue(shadowOf(bare.get()).isStoppedBySelf)

        // 没有在抓的时候点了通知上留着的"停止": 一样马上结束。
        val stop = service(Intent(app, CaptureVpnService::class.java).setAction(CaptureVpnService.ACTION_STOP))
        assertEquals(CaptureState.Idle, controller.state.value)
        assertTrue(shadowOf(stop.get()).isStoppedBySelf)
        assertTrue(app.log.isEmpty())
    }

    @Test
    fun `现在没有网、或者没有可以配的 DNS 服务器 - 拒绝，不在库里开会话，退出前台`() {
        val service = service(CaptureVpnService.startIntent(app, request))
        awaitState("拒绝") { it == CaptureState.Refused(StartRefusal.NO_NETWORK) }
        idleMain()
        assertTrue(app.log.isEmpty())
        assertTrue(shadowOf(service.get()).isForegroundStopped)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        // 之后可以再开始。
        assertFalse(controller.state.value.busy)
    }

    @Test
    fun `系统没有把 VPN 建起来 - 这次会话从库里去掉不留空记录，状态是没开始成并且不带会话，退出前台并结束服务`() {
        networkWithDns()
        val service = service(CaptureVpnService.startIntent(app, request))
        awaitState("没开始成") { it == CaptureState.Stopped(StopReason.START_FAILED, null) }
        idleMain()
        assertEquals(listOf("start *", "discard 41"), app.log.toList())
        assertTrue(shadowOf(service.get()).isForegroundStopped)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        assertFalse(controller.state.value.busy)
        // 没开始成: 没有留下跟着网络变化的回调。
        assertTrue(shadowOf(connectivity).networkCallbacks.isEmpty())
    }

    // ---------------------------------------------------------------- 配给 VPN 的地址

    @Test
    fun `虚拟域名服务器的地址 - 在网卡自己的网段里，不是网卡的地址，也不是网段的第一个和最后一个地址`() {
        /** [address] 里前 [prefix] 位以后的部分（主机号）。 */
        fun hostPart(address: ByteArray, prefix: Int): java.math.BigInteger {
            val bits = address.size * 8 - prefix
            return java.math.BigInteger(1, address).and(java.math.BigInteger.ONE.shiftLeft(bits).subtract(java.math.BigInteger.ONE))
        }
        fun networkPart(address: ByteArray, prefix: Int): java.math.BigInteger =
            java.math.BigInteger(1, address).shiftRight(address.size * 8 - prefix)

        val pairs = listOf(
            Triple(CaptureVpnService.TUNNEL_V4, CaptureVpnService.VIRTUAL_DNS_V4, CaptureVpnService.TUNNEL_V4_PREFIX),
            Triple(CaptureVpnService.TUNNEL_V6, CaptureVpnService.VIRTUAL_DNS_V6, CaptureVpnService.TUNNEL_V6_PREFIX),
        )
        for ((tunnel, virtual, prefix) in pairs) {
            assertEquals(tunnel.size, virtual.size)
            // 同一个网段: 发给它的包不用另外加路由就进 VPN 网卡，也不多占网段以外的地址。
            assertEquals(networkPart(tunnel, prefix), networkPart(virtual, prefix))
            assertFalse(tunnel.contentEquals(virtual))
            val host = hostPart(virtual, prefix)
            val last = java.math.BigInteger.ONE.shiftLeft(tunnel.size * 8 - prefix).subtract(java.math.BigInteger.ONE)
            assertTrue(host.signum() > 0)
            assertTrue(host < last)
        }
        assertEquals("10.215.173.2", InetAddress.getByAddress(CaptureVpnService.VIRTUAL_DNS_V4).hostAddress)
    }

    @Test
    fun `正在开始的时候又来一次开始 - 不理，不会开出两次会话`() {
        networkWithDns()
        val service = service(CaptureVpnService.startIntent(app, request))
        service.startCommand(0, 2)
        awaitState("没开始成") { it is CaptureState.Stopped }
        idleMain()
        assertEquals(1, app.log.count { it.startsWith("start") })
    }

    @Test
    fun `服务被系统结束 - 入口不再指着它`() {
        networkWithDns()
        val service = service(CaptureVpnService.startIntent(app, request))
        awaitState("没开始成") { it is CaptureState.Stopped }
        idleMain()
        service.destroy()
        assertFalse(controller.stop())
    }

    // ---------------------------------------------------------------- 清单

    @Test
    fun `清单里的服务 - 不导出，只有系统能绑定，前台服务类型是系统豁免的那一种，不能设成始终开启`() {
        val info = app.packageManager.getServiceInfo(
            ComponentName(app, CaptureVpnService::class.java),
            PackageManager.GET_META_DATA,
        )
        assertFalse(info.exported)
        assertEquals(Manifest.permission.BIND_VPN_SERVICE, info.permission)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED, info.foregroundServiceType)
        assertFalse(info.metaData.getBoolean("android.net.VpnService.SUPPORTS_ALWAYS_ON", true))
    }

    @Test
    fun `抓包要用的四项权限都声明了`() {
        // 这里看到的是合并以后的清单，里面还有别的模块的权限；这个模块自己的清单只有这四项。
        val requested = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        val needed = listOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED",
        )
        assertEquals(emptyList<String>(), needed - requested.toSet())
        val own = Regex("""<uses-permission android:name="([^"]+)"""")
            .findAll(java.io.File("src/main/AndroidManifest.xml").readText()).map { it.groupValues[1] }.toList()
        assertEquals(needed, own)
    }

    // ---------------------------------------------------------------- 通知

    @Test
    fun `进前台时的通知 - 一直显示，带停止按钮，文字写着几点自动停止`() {
        networkWithDns()
        val service = service(CaptureVpnService.startIntent(app, request))
        val shadow = shadowOf(service.get())
        val notification = shadow.lastForegroundNotification
        assertNotNull(notification)
        assertEquals(CaptureVpnService.NOTIFICATION_ID, shadow.lastForegroundNotificationId)
        assertEquals(CaptureVpnService.CHANNEL_ID, notification.channelId)
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals("Capture in progress", notification.extras.getString(Notification.EXTRA_TITLE))
        val text = notification.extras.getString(Notification.EXTRA_TEXT)!!
        assertTrue(text, Regex("""Stops automatically at \d{1,2}:\d{2}.*""").matches(text))
        // 一个按钮: 停止。它只指向本应用自己的服务。
        val action = notification.actions.single()
        assertEquals("Stop", action.title.toString())
        val stop = shadowOf(action.actionIntent)
        assertTrue(stop.isService)
        assertEquals(CaptureVpnService::class.java.name, stop.savedIntent.component?.className)
        assertEquals(CaptureVpnService.ACTION_STOP, stop.savedIntent.action)
        assertTrue(stop.isImmutable)

        // 通知类别: 不出声、不弹出。
        val channel = app.getSystemService(NotificationManager::class.java).getNotificationChannel(CaptureVpnService.CHANNEL_ID)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertEquals("Capture in progress", channel.name.toString())
        awaitState("收尾") { it is CaptureState.Stopped }
        idleMain()
    }

    @Test
    fun `通知上的字 - 有时限的写几点几分，不限时的写怎么停`() {
        // 2026 年 1 月 1 日 15:05（按测试机的时区）。
        val moment = java.util.GregorianCalendar(2026, 0, 1, 15, 5).timeInMillis
        val limited = CaptureVpnService.notificationText(app, moment)
        assertTrue(limited, limited.startsWith("Stops automatically at "))
        assertTrue(limited, "3:05" in limited || "15:05" in limited)
        assertEquals("No time limit. Tap Stop when you're done.", CaptureVpnService.notificationText(app, null))
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `通知上的字 - 中文`() {
        val moment = java.util.GregorianCalendar(2026, 0, 1, 15, 5).timeInMillis
        val limited = CaptureVpnService.notificationText(app, moment)
        assertTrue(limited, limited.endsWith(" 自动停止"))
        assertTrue(limited, "3:05" in limited || "15:05" in limited)
        assertEquals("不限时，用完请点“停止”。", CaptureVpnService.notificationText(app, null))
        assertEquals("正在抓包", (app as Context).getString(R.string.capture_notification_title))
    }
}
