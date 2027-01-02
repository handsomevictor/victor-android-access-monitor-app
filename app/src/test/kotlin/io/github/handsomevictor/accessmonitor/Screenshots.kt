package io.github.handsomevictor.accessmonitor

import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage

/**
 * 截图测试统一用这个函数拍: 先让整个页面重画一次，再和基准图比对。
 *
 * 为什么要先重画:
 * - 现象: 全部测试一起跑时，没有底部导航的页面（设置、详情）拍出来是一张空白图，只有窗口的底色；
 *   单独跑这个测试类时是正常的。空白的那几张每次还不完全一样。
 * - 查到的: 拍的时候窗口只有一个，页面的大小、可见性都正常，系统认为它"不需要重画"。
 *   强制重画之后再拍，同一个测试里立刻就正常了。
 * - 推断（没有再往下证实）: 在电脑上模拟的系统里，第一帧在内容准备好之前就画了，之后没有东西再要求重画。
 *   有底部导航的页面不受影响，是因为导航栏的选中动画会带来后续的重画。
 * - 真机和模拟器上系统每一帧都会正常重画，不是 App 的问题（在模拟器上看过设置页）。
 *
 * 基准图在 app/src/test/screenshots/ ，提交进仓库。
 * 界面有意改动后用 `scripts/gw :app:recordRoborazziDebug` 重新生成，**看过**再提交。
 */
fun ComposeTestRule.captureScreen(name: String) {
    val view = (onRoot().fetchSemanticsNode().root as ViewRootForTest).view
    runOnUiThread {
        view.invalidate()
        view.rootView.invalidate()
    }
    waitForIdle()
    onRoot().captureRoboImage("src/test/screenshots/$name.png")
}

/**
 * 拍弹出来的选择框。
 *
 * 选择框是另一个窗口，[captureScreen] 只认一个窗口，所以单独拍它: 图里只有选择框本身，没有后面变暗的页面。
 */
fun ComposeTestRule.captureDialog(name: String) {
    waitForIdle()
    onNode(isDialog()).captureRoboImage("src/test/screenshots/$name.png")
}

/**
 * 拍弹出来的菜单。
 *
 * 菜单也是另一个窗口，和选择框一样单独拍: 图里只有菜单本身，没有它后面的页面。
 */
fun ComposeTestRule.captureMenu(name: String) {
    waitForIdle()
    onNode(isPopup()).captureRoboImage("src/test/screenshots/$name.png")
}
