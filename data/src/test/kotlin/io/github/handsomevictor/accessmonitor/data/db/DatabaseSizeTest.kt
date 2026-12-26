package io.github.handsomevictor.accessmonitor.data.db

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 设置页显示的"占用空间": 数据库文件有多大。 */
@RunWith(AndroidJUnit4::class)
class DatabaseSizeTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `还没有数据库文件时是 0；写了数据以后大于 0，并且把辅助文件也算上`() {
        assertEquals(0L, MonitorDatabase.sizeBytes(context))

        val db = MonitorDatabase.open(context)
        try {
            // 正式的数据库不允许在主线程上访问，和 App 里一样放到后台线程。
            val _ = runBlocking(Dispatchers.IO) { db.feedDao().insertSnapshot(SnapshotEntity(time = 1, trigger = "manual")) }
            val main = context.getDatabasePath(MonitorDatabase.FILE_NAME)
            assertTrue("主文件应该已经在了", main.length() > 0)
            val files = main.parentFile!!.listFiles { file -> file.name.startsWith(MonitorDatabase.FILE_NAME) }!!
            assertEquals("目录里和数据库有关的文件一个不落", files.sumOf { it.length() }, MonitorDatabase.sizeBytes(context))
        } finally {
            db.close()
        }
    }
}
