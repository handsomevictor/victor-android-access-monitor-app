package io.github.handsomevictor.accessmonitor

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import io.github.handsomevictor.accessmonitor.capture.CaptureHost
import io.github.handsomevictor.accessmonitor.capture.CaptureSessions
import io.github.handsomevictor.accessmonitor.data.job.SnapshotHost
import io.github.handsomevictor.accessmonitor.data.job.SnapshotWork

/**
 * App 的入口。只做四件事: 建依赖容器；让定时快照任务跟着设置走（开着就登记，用户关了就取消）；保证通知类别存在；
 * 给上一次没来得及结束的抓包收尾。
 */
class MonitorApp : Application(), SnapshotHost, CaptureHost {

    lateinit var container: AppContainer
        private set

    override val snapshotWork: SnapshotWork get() = container.snapshotWork

    override val captureSessions: CaptureSessions get() = container.captureSessions

    override val captureNotificationIcon: Int get() = R.drawable.ic_notification

    /** 点"正在抓包"的通知: 打开本 App。只指向本 App 自己的页面，内容之后不能被别人改。 */
    override fun captureContentIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            // 已经开着时回到原来的页面，不再叠一层。
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // 编号和"值得知道的变化"那条通知用的不一样: 两个 Intent 只差一个参数，编号一样的话系统会把它们当成同一个。
        return PendingIntent.getActivity(this, CAPTURE_REQUEST, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // 在后台线程做，不拖慢启动。已经登记过并且设置没变时什么都不改。
        container.keepSnapshotScheduleInStep()
        // 通知类别: 用户还没收到过通知时，也能在系统设置里看到并调整它。重复建没有副作用。
        container.ensureNotificationChannel()
        // 抓包的服务和 App 在同一个进程里，进程刚启动时一定没有抓包在跑。
        container.closeUnfinishedCaptures()
    }

    private companion object {
        const val CAPTURE_REQUEST = 1
    }
}
