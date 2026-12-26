package io.github.handsomevictor.accessmonitor.data

import android.content.Context

/**
 * 最早的占位入口: 当时用它证明 Android 库模块能构建，Robolectric 测试能跑。
 *
 * 真正的东西在各个子包里: `gateway`（读系统数据）、`db`（数据库）、`refresh`（刷新流程和保留期清理）、
 * `repo`（界面读数据的入口）、`job`（定时快照）、`diag`（诊断）。
 */
object DataModule {

    /** 这台设备上本 App 的包名（调试版带 `.debug` 后缀）。 */
    fun ownPackageName(context: Context): String = context.packageName
}
