package io.github.handsomevictor.accessmonitor.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File

/**
 * 本 App 唯一的数据库。
 *
 * 版本升级必须写迁移。不允许"版本对不上就清空重建": 那会悄悄丢掉用户的历史记录。
 */
@Database(
    entities = [
        AppEntity::class,
        PermissionStateEntity::class,
        SpecialAccessEntity::class,
        PermissionSeenEntity::class,
        OpLastEntity::class,
        OpEventEntity::class,
        NetDailyEntity::class,
        UsageDailyEntity::class,
        SnapshotEntity::class,
        ChangeEventEntity::class,
        FindingEntity::class,
        TrustEntity::class,
        ReadStateEntity::class,
        CaptureSessionEntity::class,
        CaptureFlowEntity::class,
    ],
    version = MonitorDatabase.VERSION,
    exportSchema = true,
)
abstract class MonitorDatabase : RoomDatabase() {

    abstract fun stateDao(): StateDao
    abstract fun opsDao(): OpsDao
    abstract fun usageDao(): UsageDao
    abstract fun feedDao(): FeedDao
    abstract fun captureDao(): CaptureDao

    companion object {
        const val VERSION: Int = 2
        const val FILE_NAME: String = "monitor.db"

        /**
         * 第 1 版 → 第 2 版: 新建抓包的两张表和它们的索引。已有的表和数据不动。
         *
         * 建表和建索引的语句必须和导出的结构（`data/schemas/` 下的 2.json）一字不差，
         * 不然升级上来的库和全新安装的库结构不一样。迁移测试核对这一点。
         */
        private val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `capture_session` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`startedAt` INTEGER NOT NULL, `endedAt` INTEGER, `scope` TEXT NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_capture_session_startedAt` ON `capture_session` (`startedAt`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `capture_flow` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`sessionId` INTEGER NOT NULL, `uid` INTEGER NOT NULL, `packageName` TEXT NOT NULL, `proto` TEXT NOT NULL, " +
                        "`dstIp` TEXT NOT NULL, `dstPort` INTEGER NOT NULL, `host` TEXT NOT NULL, `hostSource` TEXT NOT NULL, " +
                        "`bytesUp` INTEGER NOT NULL, `bytesDown` INTEGER NOT NULL, `firstSeen` INTEGER NOT NULL, " +
                        "`lastSeen` INTEGER NOT NULL, `count` INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_capture_flow_sessionId_uid_packageName_proto_dstIp_dstPort_host` " +
                        "ON `capture_flow` (`sessionId`, `uid`, `packageName`, `proto`, `dstIp`, `dstPort`, `host`)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_capture_flow_packageName_lastSeen` ON `capture_flow` (`packageName`, `lastSeen`)")
            }
        }

        /** 从旧版本升上来的每一步迁移，按版本顺序。每升一版加一步。 */
        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)

        /**
         * 数据库现在占多少字节: 主文件加上两个辅助文件（还没并进主文件的改动记在那里）。
         *
         * 只是看文件大小，不打开数据库。要读磁盘，在后台线程调。
         */
        fun sizeBytes(context: Context): Long {
            val main = context.applicationContext.getDatabasePath(FILE_NAME)
            return listOf("", "-wal", "-shm").sumOf { suffix -> File(main.path + suffix).length() }
        }

        /** 正式用的数据库（存在 App 的私有目录里）。 */
        fun open(context: Context): MonitorDatabase =
            Room.databaseBuilder(context.applicationContext, MonitorDatabase::class.java, FILE_NAME)
                .addMigrations(*MIGRATIONS)
                .build()
    }
}

/**
 * 测试用的数据库: 只在内存里，[close] 以后就没了。
 *
 * 给别的模块的测试用: 它们看不到 Room，自己建不了也关不了数据库。正式代码不用它。
 */
class InMemoryDatabase(context: Context) : AutoCloseable {
    val database: MonitorDatabase = Room.inMemoryDatabaseBuilder(context.applicationContext, MonitorDatabase::class.java).build()

    override fun close() {
        database.close()
    }
}
