package io.github.handsomevictor.accessmonitor.macrobenchmark

import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 界面流畅度（docs/TESTING.md 的 PF-03、PF-04）。看 `frameOverrunMs`: 一帧比它该完成的时间晚了多少，负数是提前。
 *
 * 列表里是这台设备上真实的应用，不灌合成的数据。
 */
@RunWith(AndroidJUnit4::class)
class ScrollBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    /** PF-03: 应用列表快速滑动。 */
    @Test
    fun appListFling() = rule.measureRepeated(
        packageName = Args.target,
        metrics = listOf(FrameTimingMetric()),
        iterations = Args.iterations,
        startupMode = StartupMode.WARM,
        compilationMode = Args.compilation,
        setupBlock = {
            pressHome()
            startActivityAndWait()
            dismissOnboardingIfShown()
            openAppsTab()
        },
    ) {
        flingList(appsList())
    }

    /** PF-04: 详情页打开和返回。 */
    @Test
    fun detailOpenAndReturn() = rule.measureRepeated(
        packageName = Args.target,
        metrics = listOf(FrameTimingMetric()),
        iterations = Args.iterations,
        startupMode = StartupMode.WARM,
        compilationMode = Args.compilation,
        setupBlock = {
            pressHome()
            startActivityAndWait()
            dismissOnboardingIfShown()
            openAppsTab()
        },
    ) {
        openFirstAppAndReturn()
    }
}
