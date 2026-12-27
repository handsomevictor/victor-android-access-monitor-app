package io.github.handsomevictor.accessmonitor.data.export

import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.notify.NoticeStore
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 用户对本 App 自己存的数据能做的两件事: 导出、全部清除。
 *
 * 两件事都在 [dispatcher] 上做（后台线程），并且都和刷新互斥（[RefreshPipeline.exclusive]）:
 * 有刷新在跑就等它跑完；它们进行期间，新来的刷新（包括定时快照）这一次不跑。
 * 所以不会出现"清到一半又被写进去"或者"导出到一半数据变了"。
 *
 * 只碰本 App 自己的数据库和自己记的通知状态。别的应用、系统设置、给本 App 的授权都不动。
 */
class LocalData(
    private val db: MonitorDatabase,
    private val pipeline: RefreshPipeline,
    private val exporter: DataExporter,
    private val notices: NoticeStore,
    private val settings: suspend () -> UserSettings,
    /** 清除时要一起删掉的别的东西（比如存下来的诊断结果）。在后台线程调。 */
    private val alsoClear: () -> Unit = {},
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * 导出到 [open] 打开的流里，写完关掉它。
     *
     * 只写到这一个流里: 不另存副本，不写临时文件，内容不进日志。
     * 打不开、写到一半失败、关不上，都抛 `IOException`: 没有抛异常才算导出成功。
     *
     * @param open 打开用户选的那个位置。在后台线程调。
     */
    suspend fun export(open: () -> OutputStream?): ExportSummary {
        val current = settings()
        return pipeline.exclusive {
            withContext(dispatcher) {
                val out = open() ?: throw IOException("cannot open the destination")
                // 关的时候才把最后一段真正写出去的位置（比如网盘）也有: 关失败也算失败，所以不能吞掉它的异常。
                out.use { exporter.export(it, current) }
            }
        }
    }

    /**
     * 清掉全部监控数据: 数据库里的每一张表（包括信任标记和各数据源的读取情况），和"通知过哪些事"的记录。
     *
     * 设置不动。清完以后和刚装好、还没检查过一样: 下一次刷新是新的起点，只记状态，不记变化。
     */
    suspend fun clear() {
        pipeline.exclusive {
            withContext(dispatcher) {
                db.clearAllTables()
                alsoClear()
            }
            notices.clear()
        }
    }
}
