package io.github.handsomevictor.accessmonitor.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons

/**
 * 一个页面的框: 顶栏，下面是内容。
 *
 * 顶栏有两种:
 * - 四个标签页用固定的小标题（[pinned]）: 标题一直在最上面，不随内容滚动。
 *   原来的问题: 应用页的大标题把搜索框挤在下面，一滑就整块上移，下拉刷新又让它回不来。
 * - 其他页面（设置、详情、引导）用大标题，往上滑时收起。
 *
 * @param onBack 不是 null 就在左上角显示返回箭头。四个标签页不显示。
 * @param pinned 用固定的小标题。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageScaffold(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    pinned: Boolean = false,
    content: @Composable (PaddingValues) -> Unit,
) {
    if (pinned) {
        Scaffold(
            topBar = {
                TopAppBar(title = { Text(title) }, navigationIcon = { BackButton(onBack) }, actions = actions, modifier = Modifier.testTag(TestTags.TOP_BAR))
            },
            content = content,
        )
        return
    }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(title) },
                navigationIcon = { BackButton(onBack) },
                actions = actions,
                scrollBehavior = scroll,
                modifier = Modifier.testTag(TestTags.TOP_BAR),
            )
        },
        content = content,
    )
}

@Composable
private fun BackButton(onBack: (() -> Unit)?) {
    if (onBack != null) {
        IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = stringResource(R.string.action_back)) }
    }
}
