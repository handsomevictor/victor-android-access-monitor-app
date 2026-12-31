package io.github.handsomevictor.accessmonitor.data.export

import android.database.Cursor
import io.github.handsomevictor.accessmonitor.core.json.Json
import io.github.handsomevictor.accessmonitor.core.json.JsonException
import io.github.handsomevictor.accessmonitor.core.json.JsonValue
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter

/** 导出文件里一列是什么样的值。 */
enum class ExportColumnKind {
    /** 文字。 */
    TEXT,

    /** 整数（时间都是从 1970 年起的毫秒数）。 */
    INTEGER,

    /** 数据库里存成 0 / 1，导出成 `true` / `false`。 */
    BOOLEAN,

    /** 数据库里是一段 JSON 文字，导出时直接嵌进去，不再包一层引号。读不懂时照原样当文字导出。 */
    JSON,
}

data class ExportColumn(val name: String, val kind: ExportColumnKind)

data class ExportTable(val name: String, val columns: List<ExportColumn>)

/** 一次导出写了什么。 */
data class ExportSummary(
    /** 每张表导出了几行，和文件开头的 `rowCounts` 一样。 */
    val rowCounts: Map<String, Int>,
) {
    val rows: Int get() = rowCounts.values.sum()
}

/**
 * 把数据库里的全部监控数据和设置导出成一个 JSON 文件。
 *
 * 文件的样子（字段名固定，和表、列的名字一样）:
 * ```
 * {
 *   "formatVersion": 1,
 *   "exportedAt": <毫秒>,
 *   "appVersion": "...",
 *   "databaseVersion": <数据库的版本>,
 *   "rowCounts": { "<表名>": <行数>, ... },
 *   "settings": { ... },
 *   "tables": { "<表名>": [ { "<列名>": <值>, ... }, ... ], ... }
 * }
 * ```
 *
 * - 一行一行地写出去，不把整个库拼成一个大字符串: 数据再多也只占一行的内存。
 * - 全部在一个数据库事务里读: 开头的行数和后面实际写出的行对得上，中途不会被别的写入插进来。
 * - 表和列是在 [TABLES] 里逐个写明的，不是"有什么导什么": 以后加了表或列，测试会要求在这里说清楚它导不导、怎么导。
 * - 设置里没有任何口令或密钥，导出的就是设置页上能看到的那几项。
 *
 * 阻塞，只能在后台线程调。写不出去时抛出流自己的异常（`IOException`）。
 */
class DataExporter(
    private val db: MonitorDatabase,
    private val appVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** 导出到 [out]。写完会冲刷，不关闭 [out]（谁打开的谁关）。 */
    fun export(out: OutputStream, settings: UserSettings): ExportSummary {
        val writer = BufferedWriter(OutputStreamWriter(out, Charsets.UTF_8), BUFFER_CHARS)
        val counts = LinkedHashMap<String, Int>()
        db.runInTransaction {
            for (table in TABLES) counts[table.name] = count(table)
            writer.append("{\"formatVersion\":").append(FORMAT_VERSION.toString())
            writer.append(",\"exportedAt\":").append(clock().toString())
            writer.append(",\"appVersion\":")
            Json.write(JsonValue.Str(appVersion), writer)
            writer.append(",\"databaseVersion\":").append(MonitorDatabase.VERSION.toString())
            writer.append(",\"rowCounts\":")
            Json.write(JsonValue.Obj(counts.mapValuesTo(LinkedHashMap()) { JsonValue.Num(it.value.toLong()) }), writer)
            writer.append(",\"settings\":")
            Json.write(settingsJson(settings), writer)
            writer.append(",\"tables\":{")
            TABLES.forEachIndexed { index, table ->
                if (index > 0) writer.append(',')
                Json.write(JsonValue.Str(table.name), writer)
                writer.append(":[")
                val written = rows(table, writer)
                check(written == counts[table.name]) { "${table.name}: 数到 ${counts[table.name]} 行，写了 $written 行" }
                writer.append(']')
            }
            writer.append("}}\n")
        }
        writer.flush()
        return ExportSummary(counts)
    }

    private fun count(table: ExportTable): Int = db.query("SELECT COUNT(*) FROM `${table.name}`", null).use { cursor ->
        check(cursor.moveToFirst())
        cursor.getInt(0)
    }

    /** 按写入的先后（rowid）导出，所以同样的数据每次导出的顺序一样。 */
    private fun rows(table: ExportTable, out: Appendable): Int {
        val columns = table.columns.joinToString(",") { "`${it.name}`" }
        return db.query("SELECT $columns FROM `${table.name}` ORDER BY rowid", null).use { cursor ->
            var written = 0
            while (cursor.moveToNext()) {
                if (written > 0) out.append(',')
                val row = LinkedHashMap<String, JsonValue>(table.columns.size * 2)
                table.columns.forEachIndexed { index, column -> row[column.name] = value(cursor, index, column.kind) }
                Json.write(JsonValue.Obj(row), out)
                written++
            }
            written
        }
    }

    private fun value(cursor: Cursor, index: Int, kind: ExportColumnKind): JsonValue = when {
        cursor.isNull(index) -> JsonValue.Null
        kind == ExportColumnKind.TEXT -> JsonValue.Str(cursor.getString(index))
        kind == ExportColumnKind.INTEGER -> JsonValue.Num(cursor.getLong(index))
        kind == ExportColumnKind.BOOLEAN -> JsonValue.Bool(cursor.getLong(index) != 0L)
        else -> cursor.getString(index).let { text ->
            try {
                Json.parse(text)
            } catch (_: JsonException) {
                JsonValue.Str(text)
            }
        }
    }

    private fun settingsJson(settings: UserSettings): JsonValue = JsonValue.Obj(
        linkedMapOf(
            "onboardingDone" to JsonValue.Bool(settings.onboardingDone),
            "snapshotEnabled" to JsonValue.Bool(settings.snapshotEnabled),
            "retention" to JsonValue.Str(settings.retention.name),
            "themeMode" to JsonValue.Str(settings.themeMode.name),
            "dynamicColor" to JsonValue.Bool(settings.dynamicColor),
            "autoUpdateCheck" to JsonValue.Bool(settings.autoUpdateCheck),
            "notificationsEnabled" to JsonValue.Bool(settings.notificationsEnabled),
            "noticeKinds" to JsonValue.Arr(settings.noticeKinds.sortedBy { it.ordinal }.map { JsonValue.Str(it.name) }),
        ),
    )

    companion object {
        /** 文件格式的版本。字段的名字或含义变了才加一；只是多了表或列不用加。 */
        const val FORMAT_VERSION: Int = 1

        private const val BUFFER_CHARS = 16 * 1024

        private fun table(name: String, vararg columns: Pair<String, ExportColumnKind>) =
            ExportTable(name, columns.map { ExportColumn(it.first, it.second) })

        private val TEXT = ExportColumnKind.TEXT
        private val INT = ExportColumnKind.INTEGER
        private val BOOL = ExportColumnKind.BOOLEAN
        private val JSON = ExportColumnKind.JSON

        /** 导出的表和列: 数据库里的每一张表、每一列都在这里，名字和数据库里的一样。 */
        val TABLES: List<ExportTable> = listOf(
            table(
                "app",
                "packageName" to TEXT, "uid" to INT, "label" to TEXT, "versionCode" to INT, "versionName" to TEXT,
                "isSystem" to BOOL, "hasLauncher" to BOOL, "installer" to TEXT, "signingSha256" to TEXT, "targetSdk" to INT,
                "firstInstall" to INT, "lastUpdate" to INT, "sharedUserId" to TEXT, "persistent" to BOOL,
                "firstSeen" to INT, "removedAt" to INT,
            ),
            table("permission_state", "packageName" to TEXT, "permission" to TEXT, "granted" to BOOL, "protection" to TEXT),
            table("special_access", "packageName" to TEXT, "type" to TEXT),
            table("permission_seen", "packageName" to TEXT, "permission" to TEXT, "deniedSince" to INT),
            table(
                "op_last",
                "packageName" to TEXT, "op" to TEXT, "mode" to TEXT, "lastAccessFg" to INT, "lastAccessBg" to INT,
                "lastReject" to INT, "lastDurationMs" to INT, "running" to BOOL,
            ),
            table(
                "op_event",
                "id" to INT, "packageName" to TEXT, "op" to TEXT, "time" to INT, "durationMs" to INT,
                "background" to BOOL, "source" to TEXT,
            ),
            table("net_daily", "uid" to INT, "day" to INT, "network" to TEXT, "rxFg" to INT, "txFg" to INT, "rxBg" to INT, "txBg" to INT),
            table(
                "usage_daily",
                "packageName" to TEXT, "startTime" to INT, "endTime" to INT, "foregroundMs" to INT, "fgServiceMs" to INT, "lastUsed" to INT,
            ),
            table("snapshot", "id" to INT, "time" to INT, "trigger" to TEXT),
            table("change_event", "id" to INT, "snapshotId" to INT, "time" to INT, "packageName" to TEXT, "type" to TEXT, "detailJson" to JSON),
            table(
                "finding",
                "packageName" to TEXT, "ruleId" to TEXT, "severity" to TEXT, "evidenceJson" to JSON, "firstSeen" to INT, "lastSeen" to INT,
            ),
            table("trust", "packageName" to TEXT, "ruleId" to TEXT, "createdAt" to INT),
            table("read_state", "source" to TEXT, "lastAttempt" to INT, "lastOk" to INT, "okSince" to INT, "reason" to TEXT, "detail" to TEXT),
            table("capture_session", "id" to INT, "startedAt" to INT, "endedAt" to INT, "scope" to TEXT),
            table(
                "capture_flow",
                "id" to INT, "sessionId" to INT, "uid" to INT, "packageName" to TEXT, "proto" to TEXT, "dstIp" to TEXT, "dstPort" to INT,
                "host" to TEXT, "hostSource" to TEXT, "bytesUp" to INT, "bytesDown" to INT, "firstSeen" to INT, "lastSeen" to INT,
                "count" to INT,
            ),
        )
    }
}
