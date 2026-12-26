package io.github.handsomevictor.accessmonitor

import android.app.Application
import io.github.handsomevictor.accessmonitor.data.job.SnapshotHost
import io.github.handsomevictor.accessmonitor.data.job.SnapshotWork

/** App 的入口。只做两件事: 建依赖容器；让定时快照任务跟着设置走（开着就登记，用户关了就取消）。 */
class MonitorApp : Application(), SnapshotHost {

    lateinit var container: AppContainer
        private set

    override val snapshotWork: SnapshotWork get() = container.snapshotWork

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // 在后台线程做，不拖慢启动。已经登记过并且设置没变时什么都不改。
        container.keepSnapshotScheduleInStep()
    }
}
