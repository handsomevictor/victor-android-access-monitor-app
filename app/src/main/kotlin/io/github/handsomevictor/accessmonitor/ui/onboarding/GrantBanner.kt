package io.github.handsomevictor.accessmonitor.ui.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.ui.components.Banner

/** 读数据要用的授权里，现在缺哪几项。两项都不缺时不建这个对象。 */
@Immutable
data class MissingGrants(val usageAccess: Boolean, val accessRecords: Boolean) {

    /** 点"去设置"时打开引导的哪一步: 缺的第一项。 */
    val firstStep: OnboardingStep get() = if (usageAccess) OnboardingStep.USAGE else OnboardingStep.ACCESS

    companion object {
        /** 还没看过授权状态（null）时不说缺: 不知道的事不乱提醒。 */
        fun of(grants: Grants?): MissingGrants? {
            if (grants == null || (grants.usageAccess && grants.appOpsStats)) return null
            return MissingGrants(usageAccess = !grants.usageAccess, accessRecords = !grants.appOpsStats)
        }
    }
}

/** "授权缺失"的横幅: 说清楚缺什么、因此读不到什么，带"去设置"，可以关掉。 */
@Composable
fun GrantBanner(missing: MissingGrants, onSetUp: (OnboardingStep) -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val text = when {
        missing.usageAccess && missing.accessRecords -> R.string.grant_banner_both
        missing.usageAccess -> R.string.grant_banner_usage
        else -> R.string.grant_banner_access
    }
    Banner(
        text = stringResource(text),
        actionLabel = stringResource(R.string.grant_set_up),
        onAction = { onSetUp(missing.firstStep) },
        onDismiss = onDismiss,
        modifier = modifier,
    )
}
