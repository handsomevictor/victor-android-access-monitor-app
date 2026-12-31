package io.github.handsomevictor.accessmonitor

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.capture.CaptureController
import io.github.handsomevictor.accessmonitor.capture.CaptureVpnService
import io.github.handsomevictor.accessmonitor.core.json.Json
import io.github.handsomevictor.accessmonitor.core.json.JsonValue
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.data.diag.SelfCheck
import io.github.handsomevictor.accessmonitor.data.notify.NotifyingSnapshot
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshOutcome
import io.github.handsomevictor.accessmonitor.export.DocumentTarget
import io.github.handsomevictor.accessmonitor.export.ExportResult
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 依赖容器: 真的网关能接起来，诊断能跑完并把结果存下来。 */
@RunWith(AndroidJUnit4::class)
class AppContainerTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `App 的入口持有容器，并且把定时快照要做的事交给任务`() {
        val monitor = app as MonitorApp
        assertSame(monitor.container.snapshotWork, monitor.snapshotWork)
        assertSame("对象只建一次", monitor.container.repository, monitor.container.repository)
    }

    @Test
    fun `诊断 - 跑完后结果存进私有目录的 selfcheck json，里面没有包名`() = runBlocking {
        val container = (app as MonitorApp).container
        val file = File(app.filesDir, SelfCheck.FILE_NAME)
        check(!file.exists() || file.delete())

        val report = container.runSelfCheck()
        assertEquals(4 + SpecialAccessType.entries.size, report.items.size)
        assertTrue("已装的 App 读得到", report.items.first().ok)

        val text = file.readText()
        assertEquals(SelfCheck.toJson(report), text)
        assertTrue(Json.parse(text) is JsonValue.Obj)
        assertTrue("没有包名", !text.contains(app.packageName))
    }

    @Test
    fun `正在抓包这一类通知开着没有 - 还没建出来的算开着；在系统设置里关掉了才算关`() = runBlocking {
        val container = (app as MonitorApp).container
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel(CaptureVpnService.CHANNEL_ID)
        assertEquals(true, container.captureChannelOn())

        manager.createNotificationChannel(NotificationChannel(CaptureVpnService.CHANNEL_ID, "example", NotificationManager.IMPORTANCE_LOW))
        assertEquals(true, container.captureChannelOn())

        // 用户在系统设置里关掉这一类: 系统把它的重要程度改成"无"。
        manager.deleteNotificationChannel(CaptureVpnService.CHANNEL_ID)
        manager.createNotificationChannel(NotificationChannel(CaptureVpnService.CHANNEL_ID, "example", NotificationManager.IMPORTANCE_NONE))
        assertEquals(false, container.captureChannelOn())
        manager.deleteNotificationChannel(CaptureVpnService.CHANNEL_ID)
    }

    @Test
    fun `联网权限 - 系统里有就是有；被单独关掉了就是没有`() = runBlocking {
        val container = (app as MonitorApp).container
        shadowOf(app).grantPermissions(Manifest.permission.INTERNET)
        assertEquals(true, container.networkAllowed())

        // 有的系统可以单独关掉一个应用的联网权限: 清单里声明着，问系统时却是没有。
        shadowOf(app).denyPermissions(Manifest.permission.INTERNET)
        assertEquals(false, container.networkAllowed())

        shadowOf(app).grantPermissions(Manifest.permission.INTERNET)
        assertEquals(true, container.networkAllowed())
    }

    @Test
    fun `抓包页用的是整个进程只有一个的那个抓包入口`() {
        val container = (app as MonitorApp).container
        assertSame(CaptureController.instance.state, container.captureControl.state)
    }

    @Test
    fun `定时快照要做的事 - 是带通知的那一个`() {
        assertTrue((app as MonitorApp).container.snapshotWork is NotifyingSnapshot)
    }

    @Test
    fun `导出 - 真的数据库和设置写成一个合法的文件，写到给的那个位置`() = runBlocking {
        val container = (app as MonitorApp).container
        check(container.snapshotWork.run().outcome is RefreshOutcome.Done)
        container.settings.update { it.copy(notificationsEnabled = false) }

        val uri = Uri.parse("content://com.example.documents/document/export")
        val bytes = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(uri, bytes)
        val result = container.userData.export(DocumentTarget(app.contentResolver, uri))

        val json = Json.parse(bytes.toString(Charsets.UTF_8.name())) as JsonValue.Obj
        val counts = (json.fields.getValue("rowCounts") as JsonValue.Obj).fields.values.sumOf { (it as JsonValue.Num).value }
        assertEquals(ExportResult.Done(counts.toInt()), result)
        assertTrue("至少有这次快照和已装的应用", counts >= 2)
        assertEquals(JsonValue.Num(1), json.fields.getValue("formatVersion"))
        assertEquals(JsonValue.Str(container.versionName.orEmpty()), json.fields.getValue("appVersion"))
        val settings = json.fields.getValue("settings") as JsonValue.Obj
        assertEquals(JsonValue.Bool(false), settings.fields.getValue("notificationsEnabled"))
        val tables = json.fields.getValue("tables") as JsonValue.Obj
        assertEquals(1, (tables.fields.getValue("snapshot") as JsonValue.Arr).items.size)
    }

    @Test
    fun `清除所有数据 - 数据库和存下来的诊断结果都没了；下一次定时快照是新的起点，不记变化，不发通知`() = runBlocking {
        val container = (app as MonitorApp).container
        val manager = app.getSystemService(NotificationManager::class.java)
        check(container.snapshotWork.run().outcome is RefreshOutcome.Done)
        val _ = container.runSelfCheck()
        val file = File(app.filesDir, SelfCheck.FILE_NAME)
        check(file.exists())
        val apps = withContext(Dispatchers.IO) { container.database.stateDao().apps().size }
        check(apps > 0)

        assertTrue(container.userData.clear())
        assertTrue(!file.exists())
        withContext(Dispatchers.IO) {
            assertEquals(0, container.database.stateDao().apps().size)
            assertEquals(0, container.database.feedDao().snapshotCount())
            assertEquals(0, container.database.stateDao().readStates().size)
        }

        val outcome = container.snapshotWork.run().outcome as RefreshOutcome.Done
        assertEquals("已装的应用不算新安装", 0, outcome.result.changes)
        withContext(Dispatchers.IO) {
            assertEquals(apps, container.database.stateDao().apps().size)
            assertEquals(0, container.database.feedDao().changesSince(0).size)
        }
        assertEquals(0, shadowOf(manager).allNotifications.size)
    }
}
