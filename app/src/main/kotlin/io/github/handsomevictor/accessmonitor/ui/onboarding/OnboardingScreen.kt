package io.github.handsomevictor.accessmonitor.ui.onboarding

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.ui.TestTags
import io.github.handsomevictor.accessmonitor.ui.components.PageScaffold
import io.github.handsomevictor.accessmonitor.ui.components.pageWidth
import io.github.handsomevictor.accessmonitor.ui.components.scaledIconSize
import io.github.handsomevictor.accessmonitor.ui.icons.AppIcons
import io.github.handsomevictor.accessmonitor.ui.theme.Spacing
import io.github.handsomevictor.accessmonitor.ui.theme.monospace

/** 引导的四步，按顺序。 */
enum class OnboardingStep {
    INTRO,

    /** 使用情况访问: 流量和使用时长要用。 */
    USAGE,

    /** 访问记录: 用 ADB 授予一次。 */
    ACCESS,

    /** 通知: 可选。 */
    NOTIFICATIONS,
    ;

    val isLast: Boolean get() = this == entries.last()

    /** 这一步要的授权现在有没有。说明那一步没有要授权的东西，返回 null；还没看过授权状态也是 null。 */
    fun granted(grants: Grants?): Boolean? = when (this) {
        INTRO -> null
        USAGE -> grants?.usageAccess
        ACCESS -> grants?.appOpsStats
        NOTIFICATIONS -> grants?.notifications
    }

    companion object {
        /** 存下来的序号读回来。超出范围的当成第一步。 */
        fun of(index: Int): OnboardingStep = entries.getOrElse(index) { INTRO }
    }
}

/** 引导页要显示的内容。 */
@Immutable
data class OnboardingUiState(
    val step: OnboardingStep,

    /** 各项授权现在的状态。null 是还没看过。 */
    val grants: Grants?,

    /** 第 3 步要在电脑上运行的命令（里面是这个 App 自己的包名）。 */
    val command: String,

    /** 用户在第 3 步点过"检查"，结果还是没有。这时多显示一句提示。 */
    val checkedWithoutGrant: Boolean = false,

    /**
     * 第 2 步多显示一段"受限制的设置"怎么解除。
     *
     * Android 15 起，不是从应用商店安装的应用，系统默认不让打开"使用情况访问"的开关，
     * 要用户先在应用信息里选"允许受限制的设置"。本 App 读不到自己是不是被限制了，所以在这些系统上一律显示。
     */
    val restrictedSettingsHint: Boolean = false,

    /**
     * 第 4 步里用户刚才没有允许通知（点了"不允许"，或者系统已经不再弹出询问）。
     * 这时再问一次多半没有反应，所以按钮换成"打开通知设置"。
     */
    val notificationsDenied: Boolean = false,

    /** 这个版本有没有应用内更新。没有时第 1 步里"什么时候联网"只说抓包那一种，和设置页的"联网"一组一致。 */
    val updates: Boolean = true,
)

/** 引导页上用户能做的事。 */
@Stable
class OnboardingActions(
    /** 顶栏的返回: 回上一步，已经是打开时的那一步就关掉引导。 */
    val onBack: () -> Unit = {},

    /** 下一步、跳过: 最后一步时就是完成。 */
    val onNext: () -> Unit = {},
    val onOpenUsageSettings: () -> Unit = {},

    /** 打开系统设置里本 App 的"应用信息"页（解除"受限制的设置"要从那里进）。 */
    val onOpenAppInfo: () -> Unit = {},
    val onCopyCommand: (String) -> Unit = {},
    val onCheck: () -> Unit = {},
    val onRequestNotifications: () -> Unit = {},
    val onOpenNotificationSettings: () -> Unit = {},
)

/**
 * 首次引导: 说明、使用情况访问、访问记录、通知。每一步都能跳过。
 *
 * 这里只显示和转发点击。授权本身都由用户在系统界面或电脑上完成，本 App 不替用户做。
 */
@Composable
fun OnboardingScreen(state: OnboardingUiState, actions: OnboardingActions) {
    val step = state.step
    // 每一步是一个新页面: 换了步就从最上面开始，顶栏也重新展开。
    // 不这样的话，上一步往下滑过，下一步一进来顶栏就是收起的，内容也可能停在半中间。
    key(step) { OnboardingStepPage(state, actions) }
}

@Composable
private fun OnboardingStepPage(state: OnboardingUiState, actions: OnboardingActions) {
    val step = state.step
    PageScaffold(title = stringResource(step.title), onBack = actions.onBack) { padding ->
        val scroll = rememberScrollState()
        // 授权刚拿到时回到最上面: 状态那一行在上面，而用户这时多半停在下面的按钮旁边，
        // 不回去的话点完"检查"看不到结果。
        val granted = step.granted(state.grants)
        LaunchedEffect(granted) { if (granted == true) scroll.animateScrollTo(0) }
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .testTag(TestTags.ONBOARDING)
                    .verticalScroll(scroll)
                    .pageWidth()
                    .padding(bottom = Spacing.l),
                verticalArrangement = Arrangement.spacedBy(Spacing.l),
            ) {
                Text(
                    stringResource(R.string.onboarding_step, step.ordinal + 1, OnboardingStep.entries.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when (step) {
                    OnboardingStep.INTRO -> Intro(state.updates)
                    OnboardingStep.USAGE -> Usage(state.grants, state.restrictedSettingsHint, actions)
                    OnboardingStep.ACCESS -> Access(state, actions)
                    OnboardingStep.NOTIFICATIONS -> Notifications(state.grants, state.notificationsDenied, actions)
                }
            }
            // 内容一屏放不下时，在内容和按钮之间画一条细线: 不然被按钮区切掉一半的那行字看着像显示坏了
            // 放得下时不画。位置一直留着，线出不出现都不会让页面跳动。
            Box(modifier = Modifier.fillMaxWidth().height(1.dp)) {
                if (scroll.maxValue > 0) {
                    HorizontalDivider(
                        modifier = Modifier.testTag(TestTags.ONBOARDING_DIVIDER),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
            }
            // 按钮不跟着内容滚动: 内容再长，"下一步 / 跳过"也一直在屏幕底部。
            // 第 3 步内容长，三键导航的手机上"跳过"一开始在屏幕下面，要先往下滑才看得到。
            Footer(step = step, granted = granted, onNext = actions.onNext)
        }
    }
}

@Composable
private fun Intro(updates: Boolean) {
    AppMark()
    Text(
        stringResource(R.string.onboarding_intro_headline),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.semantics { heading() },
    )
    Point(R.string.onboarding_intro_1)
    Point(R.string.onboarding_intro_2)
    Point(if (updates) R.string.onboarding_intro_3 else R.string.onboarding_intro_3_no_update)
    Point(R.string.onboarding_intro_4)
    Body(R.string.onboarding_intro_next)
}

/**
 * 说明页最上面的应用图标: 一眼认得出是哪个 App。
 *
 * 图标的前景是白色的，直接放在页面上看不见，所以垫一块和桌面图标同色的圆角底。
 * 前景图四周留着给桌面裁切用的空白，这里放大到只露出中间那一块，和桌面上看到的一样大。
 */
@Composable
private fun AppMark() {
    Box(
        modifier = Modifier
            .size(MarkSize)
            .clip(MaterialTheme.shapes.large)
            .background(colorResource(R.color.ic_launcher_background)),
        contentAlignment = Alignment.Center,
    ) {
        // 只是装饰: 页面的标题已经写了 App 的名字。
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier.requiredSize(MarkSize * MARK_FOREGROUND_SCALE),
        )
    }
}

private val MarkSize = 72.dp

/** 自适应图标的前景是 108dp，桌面上只露出中间的 72dp。 */
private const val MARK_FOREGROUND_SCALE = 1.5f

// 授权页的写法: 一句话说是什么 → 现在的状态 → 给了能看到什么 → 它做不到什么 → 不给会怎样 → 怎么打开 → 以后怎么补。
// 第 3 步（访问记录）例外: "怎么打开"紧跟在状态后面。它的步骤多，放在后面的话要滑过好几段才知道要做什么。
// 说明的几条在授权有了以后也留着: 用户从设置里回来看时，要能看到这项授权到底让 App 看到了什么。

@Composable
private fun Usage(grants: Grants?, restrictedSettingsHint: Boolean, actions: OnboardingActions) {
    Body(R.string.onboarding_usage_body)
    Status(granted = grants?.usageAccess, yes = R.string.grant_on, no = R.string.grant_off)
    Fact(R.string.onboarding_label_with, R.string.onboarding_usage_with)
    Fact(R.string.onboarding_label_cannot, R.string.onboarding_usage_cannot)
    Fact(R.string.onboarding_label_without, R.string.onboarding_usage_skip)
    if (grants?.usageAccess != true) {
        Label(R.string.onboarding_label_how)
        Body(R.string.onboarding_usage_how)
        FilledTonalButton(onClick = actions.onOpenUsageSettings) {
            Icon(AppIcons.OpenExternal, contentDescription = null, modifier = Modifier.size(scaledIconSize(18.dp)))
            Text(stringResource(R.string.onboarding_usage_open), modifier = Modifier.padding(start = Spacing.s))
        }
        if (restrictedSettingsHint) {
            Body(R.string.onboarding_usage_restricted)
            OutlinedButton(onClick = actions.onOpenAppInfo) {
                Text(stringResource(R.string.onboarding_usage_app_info))
            }
        }
    }
    Fact(R.string.onboarding_label_later, R.string.onboarding_usage_later)
}

@Composable
private fun Access(state: OnboardingUiState, actions: OnboardingActions) {
    val granted = state.grants?.appOpsStats
    if (granted != true) {
        // 放在最前面: 没有电脑的人不用往下读就知道这一步可以不做。
        Text(
            stringResource(R.string.onboarding_access_notice),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .padding(Spacing.m),
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
    Body(R.string.onboarding_access_body)
    Status(granted = granted, yes = R.string.grant_granted, no = R.string.grant_not_granted)
    if (granted != true) {
        Label(R.string.onboarding_label_how)
        Body(R.string.onboarding_access_1)
        Body(R.string.onboarding_access_2)
        // 第 3 步的说明、命令和"复制命令"是一件事，挨在一起；按钮紧跟在命令下面，读到命令就能复制。
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Body(R.string.onboarding_access_3)
            // 命令可以长按选中；下面也有复制按钮。
            SelectionContainer {
                Text(
                    state.command,
                    style = MaterialTheme.typography.bodyMedium.monospace(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .padding(Spacing.m),
                )
            }
            OutlinedButton(onClick = { actions.onCopyCommand(state.command) }) {
                Icon(AppIcons.Copy, contentDescription = null, modifier = Modifier.size(scaledIconSize(18.dp)))
                Text(stringResource(R.string.onboarding_access_copy), modifier = Modifier.padding(start = Spacing.s))
            }
        }
        // "检查"是最后一步要点的，放在第 4 步下面: 字体多大它都排在"复制命令"之后。
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Body(R.string.onboarding_access_4)
            FilledTonalButton(onClick = actions.onCheck) { Text(stringResource(R.string.onboarding_access_check)) }
            if (state.checkedWithoutGrant) {
                Text(
                    stringResource(R.string.onboarding_access_not_yet),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    // 点了"检查"以后才出现: 读屏时要念出来。
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
    Fact(R.string.onboarding_label_with, R.string.onboarding_access_with)
    Fact(R.string.onboarding_label_cannot, R.string.onboarding_access_cannot)
    Fact(R.string.onboarding_label_without, R.string.onboarding_access_skip)
    Fact(R.string.onboarding_label_why, R.string.onboarding_access_why)
    Fact(R.string.onboarding_label_later, R.string.onboarding_access_later)
}

@Composable
private fun Notifications(grants: Grants?, denied: Boolean, actions: OnboardingActions) {
    Body(R.string.onboarding_notify_body)
    Status(granted = grants?.notifications, yes = R.string.grant_allowed, no = R.string.grant_not_allowed)
    Body(R.string.onboarding_notify_choose)
    Body(R.string.onboarding_notify_delay)
    Fact(R.string.onboarding_label_without, R.string.onboarding_notify_skip)
    if (grants?.notifications != true) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            // 只放一个按钮，不让人在两个里面挑: 还没拒绝过就问系统；
            // 拒绝过以后系统多半不再弹出询问，这时只能去系统设置里开。
            if (denied) {
                FilledTonalButton(onClick = actions.onOpenNotificationSettings) {
                    Icon(AppIcons.OpenExternal, contentDescription = null, modifier = Modifier.size(scaledIconSize(18.dp)))
                    Text(stringResource(R.string.onboarding_notify_settings), modifier = Modifier.padding(start = Spacing.s))
                }
            } else {
                FilledTonalButton(onClick = actions.onRequestNotifications) { Text(stringResource(R.string.onboarding_notify_allow)) }
            }
            Body(R.string.onboarding_notify_optional, secondary = true)
        }
    }
    Fact(R.string.onboarding_label_later, R.string.onboarding_notify_later)
}

/** 固定在屏幕底部的按钮: 这一步的授权有了（或者这一步不需要授权）就是"下一步"，没有就是"跳过"。最后一步是"完成"。 */
@Composable
private fun Footer(step: OnboardingStep, granted: Boolean?, onNext: () -> Unit) {
    val label = when {
        step == OnboardingStep.INTRO -> R.string.onboarding_start
        step.isLast -> R.string.onboarding_done
        granted == true -> R.string.onboarding_next
        else -> R.string.onboarding_skip
    }
    val primary = step == OnboardingStep.INTRO || step.isLast || granted == true
    Box(modifier = Modifier.pageWidth().padding(vertical = Spacing.m), contentAlignment = Alignment.CenterEnd) {
        if (primary) {
            Button(onClick = onNext) { Text(stringResource(label)) }
        } else {
            TextButton(onClick = onNext) { Text(stringResource(label)) }
        }
    }
}

@Composable
private fun Body(@StringRes text: Int, secondary: Boolean = false) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodyLarge,
        color = if (secondary) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
    )
}

/** 说明页里的一条要点。 */
@Composable
private fun Point(@StringRes text: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m), verticalAlignment = Alignment.Top) {
        Icon(
            AppIcons.Check,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 2.dp).size(scaledIconSize(20.dp)),
        )
        Text(stringResource(text), style = MaterialTheme.typography.bodyLarge)
    }
}

/** 小标题: "给了以后"、"不给的话"这类。 */
@Composable
private fun Label(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.semantics { heading() },
    )
}

/** 一个小标题加一段话。两行挨得近，和别的段落分得开。 */
@Composable
private fun Fact(@StringRes label: Int, @StringRes text: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Label(label)
        Text(stringResource(text), style = MaterialTheme.typography.bodyLarge)
    }
}

/** 这一步的授权现在有没有。带图标和文字，不只靠颜色。 */
@Composable
private fun Status(granted: Boolean?, @StringRes yes: Int, @StringRes no: Int) {
    val text = when (granted) {
        true -> yes
        false -> no
        null -> R.string.grant_unknown
    }
    Row(
        // 回到 App 或点"检查"以后会变: 读屏时要念出来。
        modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (granted == true) AppIcons.Check else AppIcons.SeverityLow,
            contentDescription = null,
            tint = if (granted == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(scaledIconSize(20.dp)),
        )
        Text(
            stringResource(text),
            style = MaterialTheme.typography.titleMedium,
            color = if (granted == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

private val OnboardingStep.title: Int
    @StringRes get() = when (this) {
        OnboardingStep.INTRO -> R.string.onboarding_intro_title
        OnboardingStep.USAGE -> R.string.onboarding_usage_title
        OnboardingStep.ACCESS -> R.string.onboarding_access_title
        OnboardingStep.NOTIFICATIONS -> R.string.onboarding_notify_title
    }
