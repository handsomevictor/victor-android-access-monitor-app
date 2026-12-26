package io.github.handsomevictor.accessmonitor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.json.Json
import io.github.handsomevictor.accessmonitor.core.json.JsonValue
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.data.diag.SelfCheck
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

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
}
