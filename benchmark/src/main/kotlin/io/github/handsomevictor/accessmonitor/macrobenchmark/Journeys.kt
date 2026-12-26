package io.github.handsomevictor.accessmonitor.macrobenchmark

import android.os.Bundle
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/**
 * 基准里共用的东西: 被测的是哪个 App、怎么编译、在界面上走哪几步。
 *
 * 界面元素靠 `:app` 的 `ui/TestTags.kt` 里的名字找，不靠文字（文字随语言变）。
 * 两边不能共用代码（基准是另一个 App），所以名字在这里又写了一遍，改名要两边一起改。
 */
internal object Tags {
    const val TAB_APPS = "tab_apps"
    const val APPS_LIST = "apps_list"
    const val APP_ROW = "app_row"
    const val DETAIL_LIST = "detail_list"
    const val ONBOARDING = "onboarding"
}

/** `scripts/bench` 用 `-e 名字 值` 传进来的参数。 */
internal object Args {
    private val arguments: Bundle get() = InstrumentationRegistry.getArguments()

    /** 被测 App 的包名。必须给: 基准不猜要测哪个包。 */
    val target: String
        get() = requireNotNull(arguments.getString("targetAppId")) { "缺少参数 targetAppId（用 scripts/bench 运行）" }

    /** 每项跑几轮。至少 5 轮，结果才稳定。 */
    val iterations: Int get() = arguments.getString("iterations")?.toInt() ?: DEFAULT_ITERATIONS

    /**
     * 怎么编译被测的 App:
     * - `baseline`（默认）: 只按 Baseline Profile 预编译，和用户装上以后的状态一样。App 里没有 Baseline Profile 就报错。
     * - `none`: 完全不预编译。用来对比 Baseline Profile 有没有用。
     */
    val compilation: CompilationMode
        get() = when (val name = arguments.getString("compilation") ?: "baseline") {
            "baseline" -> CompilationMode.Partial(BaselineProfileMode.Require)
            "none" -> CompilationMode.None()
            else -> error("不认识的 compilation: $name")
        }

    private const val DEFAULT_ITERATIONS = 5
}

private const val WAIT_MS = 10_000L
private const val SHORT_WAIT_MS = 1_500L

/** 第一次打开会出现首次引导。出现了就在第一步上按返回（等于全部跳过），回到总览。 */
internal fun MacrobenchmarkScope.dismissOnboardingIfShown() {
    if (device.wait(Until.hasObject(By.res(Tags.ONBOARDING)), SHORT_WAIT_MS)) {
        device.pressBack()
        check(device.wait(Until.gone(By.res(Tags.ONBOARDING)), WAIT_MS)) { "首次引导没有关掉" }
    }
}

/** 点底部的"应用"标签，等列表里出现第一行。 */
internal fun MacrobenchmarkScope.openAppsTab(): UiObject2 {
    val tab = checkNotNull(device.wait(Until.findObject(By.res(Tags.TAB_APPS)), WAIT_MS)) { "找不到应用标签" }
    tab.click()
    check(device.wait(Until.hasObject(By.res(Tags.APP_ROW)), WAIT_MS)) { "应用列表里没有出现任何一行" }
    return appsList()
}

internal fun MacrobenchmarkScope.appsList(): UiObject2 {
    val list = checkNotNull(device.wait(Until.findObject(By.res(Tags.APPS_LIST)), WAIT_MS)) { "找不到应用列表" }
    // 不从屏幕边缘开始滑，免得触发系统的返回手势。
    list.setGestureMargin(device.displayWidth / 5)
    return list
}

/** 快速往下滑几次，再滑回去。 */
internal fun MacrobenchmarkScope.flingList(list: UiObject2, times: Int = 3) {
    repeat(times) {
        list.fling(Direction.DOWN)
        device.waitForIdle()
    }
    repeat(times) {
        list.fling(Direction.UP)
        device.waitForIdle()
    }
}

/** 点列表里的第一行进详情页，往下滑一下，再按返回回到列表。 */
internal fun MacrobenchmarkScope.openFirstAppAndReturn() {
    val row = checkNotNull(device.wait(Until.findObject(By.res(Tags.APP_ROW)), WAIT_MS)) { "应用列表里没有行可点" }
    row.click()
    val detail = checkNotNull(device.wait(Until.findObject(By.res(Tags.DETAIL_LIST)), WAIT_MS)) { "详情页没有打开" }
    detail.setGestureMargin(device.displayWidth / 5)
    detail.fling(Direction.DOWN)
    device.waitForIdle()
    device.pressBack()
    check(device.wait(Until.hasObject(By.res(Tags.APPS_LIST)), WAIT_MS)) { "没有回到应用列表" }
    device.waitForIdle()
}
