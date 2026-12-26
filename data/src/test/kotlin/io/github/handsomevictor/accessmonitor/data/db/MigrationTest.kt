package io.github.handsomevictor.accessmonitor.data.db

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 数据库升级的测试。
 *
 * 每个版本的结构都导出在 `data/schemas/` 里并提交。这里用导出的旧结构建库，
 * 再用现在的代码打开，确认每一步迁移都写了、迁移后的结构和现在的代码一致。
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private val name = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), MonitorDatabase::class.java)

    @Test
    fun `每个版本都导出了结构`() {
        val dir = File("schemas/${MonitorDatabase::class.java.name}")
        for (version in 1..MonitorDatabase.VERSION) {
            assertTrue("缺 $version.json（在 ${dir.path} 下）", File(dir, "$version.json").isFile)
        }
    }

    @Test
    fun `从第 1 版一路升到现在的版本，结构和现在的代码一致`() {
        helper.createDatabase(name, 1).close()
        helper.runMigrationsAndValidate(name, MonitorDatabase.VERSION, true, *MonitorDatabase.MIGRATIONS).close()
    }

    @Test
    fun `正式的打开方式带着全部迁移，打开后能读写`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = MonitorDatabase.open(context)
        try {
            assertEquals(MonitorDatabase.VERSION, db.openHelper.readableDatabase.version)
            assertEquals(1L, db.feedDaoOnWorker { it.insertSnapshot(SnapshotEntity(time = 1_000, trigger = "manual")) })
        } finally {
            db.close()
            context.deleteDatabase(MonitorDatabase.FILE_NAME)
        }
    }

    /** 正式的数据库不允许在主线程上读写，所以放到另一个线程去做。 */
    private fun <T> MonitorDatabase.feedDaoOnWorker(block: (FeedDao) -> T): T {
        var result: Result<T>? = null
        val worker = Thread { result = runCatching { block(feedDao()) } }
        worker.start()
        worker.join()
        return result!!.getOrThrow()
    }
}
