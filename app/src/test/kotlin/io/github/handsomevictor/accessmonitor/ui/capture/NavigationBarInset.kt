package io.github.handsomevictor.accessmonitor.ui.capture

import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * 让 [view] 所在的页面以为屏幕底部有一条 [bottomPx] 像素高的系统导航栏。
 *
 * 测试用的窗口没有系统栏，页面给导航栏留的位置一直是 0，留没留看不出来。页面排好以后调用；之后页面按这条导航栏重新排。
 */
internal fun showNavigationBar(view: View, bottomPx: Int) {
    val insets = WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, bottomPx))
        .build()
    val _ = ViewCompat.dispatchApplyWindowInsets(view, insets)
}
