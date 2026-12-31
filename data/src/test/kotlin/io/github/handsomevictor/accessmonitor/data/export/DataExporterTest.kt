package io.github.handsomevictor.accessmonitor.data.export

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.json.Json
import io.github.handsomevictor.accessmonitor.core.json.JsonValue
import io.github.handsomevictor.accessmonitor.core.notify.NoticeKind
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import io.github.handsomevictor.accessmonitor.data.db.AppEntity
import io.github.handsomevictor.accessmonitor.data.db.CaptureFlowEntity
import io.github.handsomevictor.accessmonitor.data.db.CaptureSessionEntity
import io.github.handsomevictor.accessmonitor.data.db.ChangeEventEntity
import io.github.handsomevictor.accessmonitor.data.db.FindingEntity
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.db.NetDailyEntity
import io.github.handsomevictor.accessmonitor.data.db.OpEventEntity
import io.github.handsomevictor.accessmonitor.data.db.OpLastEntity
import io.github.handsomevictor.accessmonitor.data.db.PermissionSeenEntity
import io.github.handsomevictor.accessmonitor.data.db.PermissionStateEntity
import io.github.handsomevictor.accessmonitor.data.db.ReadStateEntity
import io.github.handsomevictor.accessmonitor.data.db.SnapshotEntity
import io.github.handsomevictor.accessmonitor.data.db.SpecialAccessEntity
import io.github.handsomevictor.accessmonitor.data.db.TrustEntity
import io.github.handsomevictor.accessmonitor.data.db.UsageDailyEntity
import io.github.handsomevictor.accessmonitor.data.settings.ThemeMode
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 导出的文件: 是合法的 JSON，字段齐全，行数和数据库对得上。 */
@RunWith(AndroidJUnit4::class)
class DataExporterTest {

    private lateinit var db: MonitorDatabase
    private val now = 1_700_000_000_000L
    private val a = "com.example.a"
    private val b = "com.example.b"

    @Before
    fun open() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MonitorDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun close() {
        db.close()
    }

    private fun exporter() = DataExporter(db, appVersion = "1.2.3", clock = { now })

    private fun export(settings: UserSettings = UserSettings()): Pair<ExportSummary, JsonValue.Obj> {
        val out = ByteArrayOutputStream()
        val summary = exporter().export(out, settings)
        return summary to Json.parse(out.toString(Charsets.UTF_8.name())) as JsonValue.Obj
    }

    private fun JsonValue.field(name: String): JsonValue = (this as JsonValue.Obj).fields.getValue(name)
    private fun JsonValue.rows(table: String): List<JsonValue.Obj> = (field("tables").field(table) as JsonValue.Arr).items.map { it as JsonValue.Obj }
    private fun str(value: String) = JsonValue.Str(value)
    private fun num(value: Long) = JsonValue.Num(value)

    private fun appRow(name: String, system: Boolean = false, removedAt: Long? = null) = AppEntity(
        packageName = name, uid = 10_001, label = "A \"quoted\" 名字 \uD83D\uDE00", versionCode = 7, versionName = null,
        isSystem = system, hasLauncher = true, installer = null, signingSha256 = "aa11,bb22", targetSdk = 35,
        firstInstall = 1, lastUpdate = 2, sharedUserId = null, persistent = false, firstSeen = 3, removedAt = removedAt,
    )

    /** 每张表至少一行。 */
    private fun seed() {
        db.stateDao().upsertApps(listOf(appRow(a), appRow(b, system = true, removedAt = 9)))
        db.stateDao().upsertPermissions(
            listOf(
                PermissionStateEntity(a, "android.permission.CAMERA", granted = true, protection = "DANGEROUS"),
                PermissionStateEntity(a, "android.permission.RECORD_AUDIO", granted = false, protection = "DANGEROUS"),
            ),
        )
        db.stateDao().insertSpecialAccess(listOf(SpecialAccessEntity(a, "ACCESSIBILITY")))
        db.stateDao().insertPermissionSeen(listOf(PermissionSeenEntity(a, "android.permission.RECORD_AUDIO", deniedSince = 5)))
        db.opsDao().upsertOpLast(listOf(OpLastEntity(a, "CAMERA", "ALLOWED", lastAccessFg = 11, lastAccessBg = null, lastReject = null, lastDurationMs = 40, running = true)))
        val _ = db.opsDao().insertEvents(
            listOf(
                OpEventEntity(packageName = a, op = "CAMERA", time = 11, durationMs = 40, background = false, source = "last"),
                OpEventEntity(packageName = a, op = "CAMERA", time = 12, durationMs = null, background = true, source = "last"),
                OpEventEntity(packageName = b, op = "FINE_LOCATION", time = 13, durationMs = null, background = true, source = "last"),
            ),
        )
        db.usageDao().upsertNet(listOf(NetDailyEntity(10_001, day = 86_400_000, network = "WIFI", rxFg = 1, txFg = 2, rxBg = 3, txBg = Long.MAX_VALUE)))
        db.usageDao().upsertUsage(listOf(UsageDailyEntity(a, startTime = 0, endTime = 86_400_000, foregroundMs = 60_000, fgServiceMs = 0, lastUsed = null)))
        val snapshot = db.feedDao().insertSnapshot(SnapshotEntity(time = 20, trigger = "scheduled"))
        db.feedDao().insertChanges(
            listOf(
                ChangeEventEntity(snapshotId = snapshot, time = 20, packageName = a, type = "special", detailJson = "{\"type\":\"ACCESSIBILITY\",\"enabled\":true}"),
                // 读不懂的 JSON（不该出现，但出现了也不能让导出失败）: 照原样当文字导出。
                ChangeEventEntity(snapshotId = snapshot, time = 21, packageName = b, type = "odd", detailJson = "not json {"),
            ),
        )
        db.feedDao().upsertFindings(listOf(FindingEntity(a, "R05", "HIGH", "[{\"kind\":\"special\"}]", firstSeen = 20, lastSeen = 21)))
        db.feedDao().insertTrust(TrustEntity(a, "R05", createdAt = 22))
        db.stateDao().upsertReadStates(listOf(ReadStateEntity("packages", lastAttempt = 20, lastOk = 20, okSince = 1, reason = null, detail = null)))
        val capture = db.captureDao().insertSession(CaptureSessionEntity(startedAt = 30, endedAt = 40, scope = "$a,$b"))
        val _ = db.captureDao().insertSession(CaptureSessionEntity(startedAt = 50, endedAt = null, scope = "*"))
        db.captureDao().insertFlows(
            listOf(
                CaptureFlowEntity(
                    sessionId = capture, uid = 10_001, packageName = a, proto = "TCP", dstIp = "192.0.2.10", dstPort = 443,
                    host = "example.com", hostSource = "SNI", bytesUp = 100, bytesDown = Long.MAX_VALUE, firstSeen = 31, lastSeen = 39, count = 2,
                ),
                // 不知道是哪个应用、只有 IP 的一行: 包名和域名是空字符串。
                CaptureFlowEntity(
                    sessionId = capture, uid = -1, packageName = "", proto = "UDP", dstIp = "2001:db8::53", dstPort = 53,
                    host = "", hostSource = "NONE", bytesUp = 1, bytesDown = 2, firstSeen = 32, lastSeen = 32, count = 1,
                ),
            ),
        )
    }

    private fun countOf(table: String): Int = db.query("SELECT COUNT(*) FROM `$table`", null).use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    // ---------------------------------------------------------------- 内容

    @Test
    fun `空的数据库 - 也是合法的文件，每张表都在，都是空的`() {
        val (summary, json) = export()
        assertEquals(listOf("formatVersion", "exportedAt", "appVersion", "databaseVersion", "rowCounts", "settings", "tables"), json.fields.keys.toList())
        assertEquals(num(1), json.field("formatVersion"))
        assertEquals(num(now), json.field("exportedAt"))
        assertEquals(str("1.2.3"), json.field("appVersion"))
        assertEquals(num(MonitorDatabase.VERSION.toLong()), json.field("databaseVersion"))
        val tables = DataExporter.TABLES.map { it.name }
        assertEquals(tables, (json.field("rowCounts") as JsonValue.Obj).fields.keys.toList())
        assertEquals(tables, (json.field("tables") as JsonValue.Obj).fields.keys.toList())
        for (table in tables) {
            assertEquals(num(0), json.field("rowCounts").field(table))
            assertEquals(emptyList<JsonValue>(), json.rows(table))
        }
        assertEquals(0, summary.rows)
    }

    @Test
    fun `有数据 - 每张表的行数和数据库、和开头的行数都对得上，每一行的字段和列一样`() {
        seed()
        val (summary, json) = export()
        for (table in DataExporter.TABLES) {
            val rows = json.rows(table.name)
            val expected = countOf(table.name)
            assertTrue("${table.name} 应该有数据", expected > 0)
            assertEquals(table.name, expected, rows.size)
            assertEquals(table.name, num(expected.toLong()), json.field("rowCounts").field(table.name))
            assertEquals(table.name, expected, summary.rowCounts[table.name])
            for (row in rows) assertEquals(table.name, table.columns.map { it.name }, row.fields.keys.toList())
        }
        assertEquals(DataExporter.TABLES.sumOf { countOf(it.name) }, summary.rows)
    }

    @Test
    fun `有数据 - 值原样导出，开关是 true 和 false，没有值是 null，存成 JSON 的那两列直接嵌进去`() {
        seed()
        val (_, json) = export()
        val first = json.rows("app").first()
        assertEquals(str(a), first.field("packageName"))
        assertEquals(str("A \"quoted\" 名字 \uD83D\uDE00"), first.field("label"))
        assertEquals(num(7), first.field("versionCode"))
        assertEquals(JsonValue.Null, first.field("versionName"))
        assertEquals(JsonValue.Bool(false), first.field("isSystem"))
        assertEquals(JsonValue.Bool(true), first.field("hasLauncher"))
        assertEquals(str("aa11,bb22"), first.field("signingSha256"))
        assertEquals(JsonValue.Null, first.field("removedAt"))
        val second = json.rows("app")[1]
        assertEquals(JsonValue.Bool(true), second.field("isSystem"))
        assertEquals(num(9), second.field("removedAt"))

        assertEquals(listOf(JsonValue.Bool(true), JsonValue.Bool(false)), json.rows("permission_state").map { it.field("granted") })
        assertEquals(JsonValue.Bool(true), json.rows("op_last").single().field("running"))
        assertEquals(listOf(false, true, true).map { JsonValue.Bool(it) }, json.rows("op_event").map { it.field("background") })
        assertEquals(listOf(1L, 2L, 3L).map(::num), json.rows("op_event").map { it.field("id") })
        assertEquals(num(Long.MAX_VALUE), json.rows("net_daily").single().field("txBg"))

        val changes = json.rows("change_event")
        assertEquals(JsonValue.Obj(linkedMapOf("type" to str("ACCESSIBILITY"), "enabled" to JsonValue.Bool(true))), changes[0].field("detailJson"))
        assertEquals(str("not json {"), changes[1].field("detailJson"))
        assertEquals(json.rows("snapshot").single().field("id"), changes[0].field("snapshotId"))
        assertEquals(JsonValue.Arr(listOf(JsonValue.Obj(linkedMapOf("kind" to str("special"))))), json.rows("finding").single().field("evidenceJson"))
        assertEquals(listOf(str(a), str("R05"), num(22)), json.rows("trust").single().fields.values.toList())
    }

    @Test
    fun `抓包的两张表 - 会话和连接记录原样导出，只有地址、域名、字节数和时间，没有内容`() {
        seed()
        val (_, json) = export()
        assertEquals(
            listOf(
                listOf(num(1), num(30), num(40), str("$a,$b")),
                listOf(num(2), num(50), JsonValue.Null, str("*")),
            ),
            json.rows("capture_session").map { it.fields.values.toList() },
        )
        val flows = json.rows("capture_flow")
        assertEquals(
            listOf(
                num(1), num(1), num(10_001), str(a), str("TCP"), str("192.0.2.10"), num(443), str("example.com"), str("SNI"),
                num(100), num(Long.MAX_VALUE), num(31), num(39), num(2),
            ),
            flows[0].fields.values.toList(),
        )
        assertEquals(
            listOf(num(2), num(1), num(-1), str(""), str("UDP"), str("2001:db8::53"), num(53), str(""), str("NONE"), num(1), num(2), num(32), num(32), num(1)),
            flows[1].fields.values.toList(),
        )
        assertEquals(
            listOf("id", "sessionId", "uid", "packageName", "proto", "dstIp", "dstPort", "host", "hostSource", "bytesUp", "bytesDown", "firstSeen", "lastSeen", "count"),
            flows[0].fields.keys.toList(),
        )
    }

    @Test
    fun `设置 - 导出设置页上的那几项，没有别的`() {
        val settings = UserSettings(
            onboardingDone = true,
            snapshotEnabled = false,
            retention = RetentionPeriod.DAYS_30,
            themeMode = ThemeMode.DARK,
            dynamicColor = false,
            autoUpdateCheck = false,
            notificationsEnabled = false,
            noticeKinds = setOf(NoticeKind.BACKGROUND_ACCESS, NoticeKind.DENIED_ACCESS),
        )
        val (_, json) = export(settings)
        assertEquals(
            JsonValue.Obj(
                linkedMapOf(
                    "onboardingDone" to JsonValue.Bool(true),
                    "snapshotEnabled" to JsonValue.Bool(false),
                    "retention" to str("DAYS_30"),
                    "themeMode" to str("DARK"),
                    "dynamicColor" to JsonValue.Bool(false),
                    "autoUpdateCheck" to JsonValue.Bool(false),
                    "notificationsEnabled" to JsonValue.Bool(false),
                    "noticeKinds" to JsonValue.Arr(listOf(str("DENIED_ACCESS"), str("BACKGROUND_ACCESS"))),
                ),
            ),
            json.field("settings"),
        )
    }

    @Test
    fun `同样的数据导出两次 - 一字不差`() {
        seed()
        val first = ByteArrayOutputStream().also { exporter().export(it, UserSettings()) }.toByteArray()
        val second = ByteArrayOutputStream().also { exporter().export(it, UserSettings()) }.toByteArray()
        assertTrue(first.contentEquals(second))
        assertEquals('\n'.code.toByte(), first.last())
    }

    @Test
    fun `数据很多 - 一段一段地写出去，不是攒成一整块最后才写`() {
        db.runInTransaction {
            val _ = db.opsDao().insertEvents(
                (1..5_000L).map { OpEventEntity(packageName = a, op = "CAMERA", time = it, durationMs = null, background = it % 2 == 0L, source = "last") },
            )
        }
        var writes = 0
        var bytes = 0L
        var largest = 0
        val counting = object : OutputStream() {
            override fun write(b: Int) = error("一个字节一个字节地写太慢")
            override fun write(b: ByteArray, off: Int, len: Int) {
                writes++
                bytes += len
                largest = maxOf(largest, len)
            }
        }
        val summary = exporter().export(counting, UserSettings())
        assertEquals(5_000, summary.rowCounts["op_event"])
        assertTrue("写了 $writes 次", writes > 10)
        assertTrue("最大的一次 $largest 字节，总共 $bytes 字节", largest < bytes / 10)
    }

    // ---------------------------------------------------------------- 失败

    @Test
    fun `写到一半失败 - 抛出来，不当成成功`() {
        seed()
        var allowed = 100
        val failing = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                allowed -= len
                if (allowed < 0) throw IOException("disk full")
            }
        }
        val error = assertThrows(IOException::class.java) { val _ = exporter().export(failing, UserSettings()) }
        assertEquals("disk full", error.message)
        // 失败以后数据库照常能用。
        assertEquals(2, db.stateDao().apps().size)
        assertEquals(2, export().second.rows("app").size)
    }

    // ---------------------------------------------------------------- 和数据库的结构对得上

    @Test
    fun `数据库里的每一张表、每一列都写明了怎么导出`() {
        val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }.filter { it != "room_master_table" && it != "android_metadata" && !it.startsWith("sqlite_") }
        assertEquals(tables, DataExporter.TABLES.map { it.name }.sorted())

        for (table in DataExporter.TABLES) {
            val columns = db.query("PRAGMA table_info(`${table.name}`)", null).use { cursor ->
                val name = cursor.getColumnIndexOrThrow("name")
                val type = cursor.getColumnIndexOrThrow("type")
                buildList { while (cursor.moveToNext()) add(cursor.getString(name) to cursor.getString(type)) }
            }
            assertEquals(table.name, columns.map { it.first }, table.columns.map { it.name })
            for ((column, declared) in columns) {
                val kind = table.columns.single { it.name == column }.kind
                val stored = if (kind == ExportColumnKind.TEXT || kind == ExportColumnKind.JSON) "TEXT" else "INTEGER"
                assertEquals("${table.name}.$column", stored, declared)
            }
        }
    }
}
