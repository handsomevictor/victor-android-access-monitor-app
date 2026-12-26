package io.github.handsomevictor.accessmonitor.macrobenchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 生成 Baseline Profile: 把"启动、看应用列表、进详情页"用到的代码记下来。
 *
 * 装 App 的时候系统按这份清单提前编译这些代码，所以第一次打开就快，不用等系统自己慢慢学。
 * 结果由 `scripts/bench profile` 取回，放到 `app/src/main/baseline-prof.txt`，提交进仓库。
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() = rule.collect(packageName = Args.target) {
        pressHome()
        startActivityAndWait()
        dismissOnboardingIfShown()
        val list = openAppsTab()
        flingList(list, times = 2)
        openFirstAppAndReturn()
    }
}
