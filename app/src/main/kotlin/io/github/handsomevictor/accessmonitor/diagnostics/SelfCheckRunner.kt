package io.github.handsomevictor.accessmonitor.diagnostics

import io.github.handsomevictor.accessmonitor.Refresher
import io.github.handsomevictor.accessmonitor.data.diag.SelfCheck
import io.github.handsomevictor.accessmonitor.data.diag.SelfCheckReport
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 跑一次诊断（在后台线程），并把结果存成 App 私有目录里的 `selfcheck.json`。
 *
 * 先等界面触发的刷新跑完（打开 App 时可能正好有一次）: 不等的话，诊断里"数据库里有多少东西"是刷新写到一半的数，
 * 两边还会同时去读同一批系统接口，耗时也量不准，冒烟测试会时过时不过。
 * 最多等 [waitMs]: 刷新卡住了诊断也照样跑。诊断正是用来查哪个数据源有问题的，不能被有问题的数据源拖住。
 *
 * 文件里只有数量和耗时。存不下来（比如空间满了）不影响页面显示，所以不当成错误。
 */
class SelfCheckRunner(
    private val refresher: Refresher,
    private val check: suspend () -> SelfCheckReport,

    /** 存结果的目录。用到时才取: 取目录本身可能要读磁盘。 */
    private val directory: () -> File,
    private val waitMs: Long = WAIT_FOR_REFRESH_MS,
) {
    suspend fun run(): SelfCheckReport = withContext(Dispatchers.IO) {
        // 等没等到都往下走（见上面的说明），所以结果不用看。
        val _ = refresher.awaitIdle(waitMs)
        val report = check()
        try {
            File(directory(), SelfCheck.FILE_NAME).writeText(SelfCheck.toJson(report))
        } catch (_: IOException) {
            // 见上面的说明。
        }
        report
    }

    companion object {
        /** 正常的刷新在 3 秒以内（性能预算 PF-05）。等这么久还没完就是卡住了。 */
        const val WAIT_FOR_REFRESH_MS: Long = 15_000
    }
}
