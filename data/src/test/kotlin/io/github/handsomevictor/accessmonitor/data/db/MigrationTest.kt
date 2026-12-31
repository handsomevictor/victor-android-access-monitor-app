package io.github.handsomevictor.accessmonitor.data.db

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 数据库升级的测试。
 *
 * 每个版本的结构都导出在 `data/schemas/` 里并提交。这里用导出的旧结构建库，
 * 再用现在的代码打开，确认每一步迁移都写了、迁移后的结构和现在的代码一致、旧数据一行不少。
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private val name = "migration-test.db"
    private val context: Context = ApplicationProvider.getApplicationContext()

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), MonitorDatabase::class.java)

    @After
    fun deleteFiles() {
        context.deleteDatabase(name)
        context.deleteDatabase(MonitorDatabase.FILE_NAME)
    }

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
    fun `每一步迁移都只升一版，从第 1 版连到现在的版本，中间不缺`() {
        assertEquals((1 until MonitorDatabase.VERSION).map { it to it + 1 }, MonitorDatabase.MIGRATIONS.map { it.startVersion to it.endVersion })
    }

    // ---------------------------------------------------------------- 第 1 版 → 第 2 版: 加抓包的两张表

    /** 往第 1 版的库里放几行: 当前状态、历史、提示、信任标记、读取情况各有一些。 */
    private fun seedVersion1(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO app (packageName, uid, label, versionCode, versionName, isSystem, hasLauncher, installer, signingSha256, targetSdk, " +
                "firstInstall, lastUpdate, sharedUserId, persistent, firstSeen, removedAt) VALUES " +
                "('com.example.a', 10001, 'A', 7, '1.7', 0, 1, NULL, 'aa11', 35, 1000, 2000, NULL, 0, 3000, NULL), " +
                "('com.example.b', 10002, 'B', 1, NULL, 1, 0, 'com.example.store', 'bb22,cc33', 34, 1000, 1000, NULL, 0, 3000, 9000)",
        )
        db.execSQL("INSERT INTO permission_state (packageName, permission, granted, protection) VALUES ('com.example.a', 'android.permission.CAMERA', 1, 'DANGEROUS')")
        db.execSQL("INSERT INTO special_access (packageName, type) VALUES ('com.example.a', 'ACCESSIBILITY')")
        db.execSQL("INSERT INTO permission_seen (packageName, permission, deniedSince) VALUES ('com.example.a', 'android.permission.RECORD_AUDIO', 4000)")
        db.execSQL(
            "INSERT INTO op_last (packageName, op, mode, lastAccessFg, lastAccessBg, lastReject, lastDurationMs, running) VALUES " +
                "('com.example.a', 'CAMERA', 'ALLOWED', 5000, NULL, NULL, 40, 0)",
        )
        db.execSQL(
            "INSERT INTO op_event (packageName, op, time, durationMs, background, source) VALUES " +
                "('com.example.a', 'CAMERA', 5000, 40, 0, 'SNAPSHOT'), ('com.example.a', 'CAMERA', 6000, NULL, 1, 'SNAPSHOT')",
        )
        db.execSQL("INSERT INTO net_daily (uid, day, network, rxFg, txFg, rxBg, txBg) VALUES (10001, 86400000, 'WIFI', 1, 2, 3, 4)")
        db.execSQL(
            "INSERT INTO usage_daily (packageName, startTime, endTime, foregroundMs, fgServiceMs, lastUsed) VALUES " +
                "('com.example.a', 0, 86400000, 60000, 0, NULL)",
        )
        db.execSQL("INSERT INTO snapshot (time, trigger) VALUES (7000, 'open'), (8000, 'scheduled')")
        db.execSQL(
            "INSERT INTO change_event (snapshotId, time, packageName, type, detailJson) VALUES " +
                "(2, 8000, 'com.example.a', 'special', '{\"type\":\"ACCESSIBILITY\",\"enabled\":true}')",
        )
        db.execSQL(
            "INSERT INTO finding (packageName, ruleId, severity, evidenceJson, firstSeen, lastSeen) VALUES " +
                "('com.example.a', 'R05', 'MEDIUM', '[]', 8000, 8000)",
        )
        db.execSQL("INSERT INTO trust (packageName, ruleId, createdAt) VALUES ('com.example.a', 'R05', 8500)")
        db.execSQL("INSERT INTO read_state (source, lastAttempt, lastOk, okSince, reason, detail) VALUES ('packages', 8000, 8000, 7000, NULL, NULL)")
    }

    /** 库里有哪些表（不算 SQLite 和系统自己的）。 */
    private fun tables(db: SupportSQLiteDatabase): List<String> =
        db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata' AND name != 'room_master_table' ORDER BY name").use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }

    /** 一张表的全部内容: 每行写成"列名=值"连起来的一段文字，按写入的先后。 */
    private fun rows(db: SupportSQLiteDatabase, table: String): List<String> = db.query("SELECT * FROM `$table` ORDER BY rowid").use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add((0 until cursor.columnCount).joinToString("|") { "${cursor.getColumnName(it)}=${if (cursor.isNull(it)) "NULL" else cursor.getString(it)}" })
            }
        }
    }

    /** 表、索引的名字和建它们的语句。 */
    private fun structure(db: SupportSQLiteDatabase): List<String> =
        db.query("SELECT type, name, tbl_name, sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name != 'android_metadata' ORDER BY type, name").use { cursor ->
            buildList { while (cursor.moveToNext()) add("${cursor.getString(0)} ${cursor.getString(1)} ON ${cursor.getString(2)}: ${cursor.getString(3)}") }
        }

    @Test
    fun `第 1 版升到第 2 版 - 旧的表和数据一行不动，多了抓包的两张空表`() {
        val oldTables: List<String>
        val before: Map<String, List<String>>
        helper.createDatabase(name, 1).use { db ->
            seedVersion1(db)
            oldTables = tables(db)
            before = oldTables.associateWith { rows(db, it) }
        }
        assertEquals(13, oldTables.size)
        assertTrue("每张旧表都放了数据", before.values.all { it.isNotEmpty() })

        helper.runMigrationsAndValidate(name, 2, true, *MonitorDatabase.MIGRATIONS).use { db ->
            assertEquals(2, db.version)
            assertEquals((oldTables + listOf("capture_flow", "capture_session")).sorted(), tables(db))
            for (table in oldTables) assertEquals(table, before[table], rows(db, table))
            assertEquals(emptyList<String>(), rows(db, "capture_session"))
            assertEquals(emptyList<String>(), rows(db, "capture_flow"))

            // 新表能写，会话的编号自己往上加；同一次会话里同一行（App、目的、域名都一样）只能有一条。
            db.execSQL("INSERT INTO capture_session (startedAt, endedAt, scope) VALUES (9000, NULL, '*')")
            val flow = "INSERT INTO capture_flow (sessionId, uid, packageName, proto, dstIp, dstPort, host, hostSource, bytesUp, bytesDown, firstSeen, lastSeen, count) " +
                "VALUES (1, 10001, 'com.example.a', 'TCP', '192.0.2.10', 443, 'example.com', 'SNI', 10, 20, 9100, 9200, 1)"
            db.execSQL(flow)
            assertThrows(SQLiteConstraintException::class.java) { db.execSQL(flow) }
            assertEquals(listOf("id=1|startedAt=9000|endedAt=NULL|scope=*"), rows(db, "capture_session"))
            assertEquals(1, rows(db, "capture_flow").size)
        }
    }

    @Test
    fun `升级上来的库和全新安装的库 - 表、索引、建它们的语句一字不差`() {
        helper.createDatabase(name, 1).close()
        val migrated = helper.runMigrationsAndValidate(name, MonitorDatabase.VERSION, true, *MonitorDatabase.MIGRATIONS).use { structure(it) }

        val fresh = MonitorDatabase.open(context)
        try {
            val created = onWorker { structure(fresh.openHelper.writableDatabase) }
            assertTrue("抓包的两张表和三个索引都在", created.count { "capture_" in it.substringBefore(":") } == 5)
            assertEquals(created, migrated)
        } finally {
            fresh.close()
        }
    }

    @Test
    fun `正式的打开方式 - 手机上已有的第 1 版的库自动升上来，旧数据读得到，抓包的表能读写`() {
        helper.createDatabase(MonitorDatabase.FILE_NAME, 1).use { seedVersion1(it) }

        val db = MonitorDatabase.open(context)
        try {
            onWorker {
                assertEquals(MonitorDatabase.VERSION, db.openHelper.writableDatabase.version)
                // 旧数据经过正式的读写接口读出来，和放进去的一样。
                assertEquals(listOf("com.example.a", "com.example.b"), db.stateDao().apps().map { it.packageName })
                assertEquals(9_000L, db.stateDao().app("com.example.b")!!.removedAt)
                assertEquals(listOf(true), db.stateDao().permissionsOf("com.example.a").map { it.granted })
                assertEquals(listOf(5_000L, 6_000L), db.opsDao().eventsSince(0).map { it.time })
                assertEquals(2, db.feedDao().snapshotCount())
                assertEquals(SnapshotEntity(id = 2, time = 8_000, trigger = "scheduled"), db.feedDao().latestSnapshot())
                assertEquals(listOf("special"), db.feedDao().changesSince(0).map { it.type })
                assertEquals(listOf("R05"), db.feedDao().findings().map { it.ruleId })
                assertEquals(listOf(8_500L), db.feedDao().trusts().map { it.createdAt })
                assertEquals(listOf("packages"), db.stateDao().readStates().map { it.source })
                // 自增的编号接着旧的往下排，不会从头再来。
                assertEquals(3L, db.feedDao().insertSnapshot(SnapshotEntity(time = 9_000, trigger = "manual")))

                val capture = db.captureDao()
                assertEquals(emptyList<CaptureSessionEntity>(), capture.unfinishedSessions())
                val session = capture.insertSession(CaptureSessionEntity(startedAt = 9_000, endedAt = null, scope = "*"))
                assertEquals(1L, session)
                capture.insertFlows(listOf(flowRow(session)))
                assertEquals(flowRow(session).copy(id = 1), capture.flow(session, 10_001, "com.example.a", "TCP", "192.0.2.10", 443, "example.com"))
                assertEquals(9_200L, capture.lastFlowTime(session))
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `全新安装 - 直接建成现在的版本，每张表都能读写`() {
        val db = MonitorDatabase.open(context)
        try {
            onWorker {
                assertEquals(MonitorDatabase.VERSION, db.openHelper.writableDatabase.version)
                assertEquals(15, tables(db.openHelper.writableDatabase).size)
                assertEquals(1L, db.feedDao().insertSnapshot(SnapshotEntity(time = 1_000, trigger = "manual")))

                val capture = db.captureDao()
                val session = capture.insertSession(CaptureSessionEntity(startedAt = 1_000, endedAt = null, scope = "com.example.a"))
                capture.insertFlows(listOf(flowRow(session)))
                assertThrows(SQLiteConstraintException::class.java) { capture.insertFlows(listOf(flowRow(session))) }
                assertEquals(1, capture.endSession(session, 2_000))
                assertEquals(CaptureSessionEntity(session, startedAt = 1_000, endedAt = 2_000, scope = "com.example.a"), capture.session(session))
                assertEquals(1, capture.deleteFlowsOf(session))
                assertEquals(1, capture.deleteSession(session))
                assertNull(capture.session(session))
            }
        } finally {
            db.close()
        }
    }

    private fun flowRow(session: Long) = CaptureFlowEntity(
        sessionId = session, uid = 10_001, packageName = "com.example.a", proto = "TCP", dstIp = "192.0.2.10", dstPort = 443,
        host = "example.com", hostSource = "SNI", bytesUp = 10, bytesDown = 20, firstSeen = 9_100, lastSeen = 9_200, count = 1,
    )

    /** 正式的数据库不允许在主线程上读写，所以放到另一个线程去做。 */
    private fun <T> onWorker(block: () -> T): T {
        var result: Result<T>? = null
        val worker = Thread { result = runCatching(block) }
        worker.start()
        worker.join()
        return result!!.getOrThrow()
    }
}
