package io.github.handsomevictor.accessmonitor.macrobenchmark

import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 冷启动（docs/TESTING.md 的 PF-01、PF-02）。
 *
 * - `timeToInitialDisplayMs`: 到第一帧。
 * - `timeToFullDisplayMs`: 到首页报告"画完了"。现在首页是总览的占位页，所以这个数现在只说明"外壳起来了"；
 *   做了真的总览以后才是"到内容可用"。
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    private var prepared = false

    @Test
    fun coldStart() = rule.measureRepeated(
        packageName = Args.target,
        metrics = listOf(StartupTimingMetric()),
        iterations = Args.iterations,
        startupMode = StartupMode.COLD,
        compilationMode = Args.compilation,
        setupBlock = {
            if (!prepared) {
                // 刚装上的 App 第一次打开会先出引导。先走掉它，量的才是平常的启动。
                startActivityAndWait()
                dismissOnboardingIfShown()
                prepared = true
            }
            pressHome()
        },
    ) {
        startActivityAndWait()
    }
}
