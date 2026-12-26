package io.github.handsomevictor.accessmonitor.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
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
    ],
    version = MonitorDatabase.VERSION,
    exportSchema = true,
)
abstract class MonitorDatabase : RoomDatabase() {

    abstract fun stateDao(): StateDao
    abstract fun opsDao(): OpsDao
    abstract fun usageDao(): UsageDao
    abstract fun feedDao(): FeedDao

    companion object {
        const val VERSION: Int = 1
        const val FILE_NAME: String = "monitor.db"

        /** 从旧版本升上来的每一步迁移，按版本顺序。现在只有第 1 版，所以是空的。 */
        val MIGRATIONS: Array<Migration> = emptyArray()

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
