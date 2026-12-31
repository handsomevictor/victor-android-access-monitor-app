package io.github.handsomevictor.accessmonitor.capture

/** 能不能开始抓包。 */
internal sealed interface StartDecision {
    data object Go : StartDecision
    data object NeedsConsent : StartDecision
    data class Refused(val reason: StartRefusal) : StartDecision
}

/**
 * 开始抓包之前的判断。纯逻辑: 要问系统的几件事由调用方给，这样电脑上能测。
 *
 * 顺序有讲究:
 * 1. 已经在抓: 别的都不用看。
 * 2. 没有联网权限: 建了 VPN 也转发不了，所有应用都会断网，所以在请求同意之前就拒绝。
 * 3. 别的 VPN 连着: 必须排在"同意"前面，因为光是问系统"同意了没有"（`VpnService.prepare`）就可能把那个 VPN 挤掉:
 *    - 本应用以前被允许过: 系统在回答"同意了"的同时，就把现在连着的那个 VPN 收回了。
 *    - 本应用没被允许过: 系统回答"还没同意"；这时去请求，用户一点同意，那个 VPN 也被挤掉。
 * 4. 还没同意: 交给界面去请求。
 *
 * 后面的事只在前面的都过了才问（每一件都要问系统一次）。
 */
internal object StartGate {

    fun check(
        busy: Boolean,
        hasNetworkPermission: () -> Boolean,
        otherVpnActive: () -> Boolean,
        consentGiven: () -> Boolean,
    ): StartDecision = when {
        busy -> StartDecision.Refused(StartRefusal.ALREADY_RUNNING)
        !hasNetworkPermission() -> StartDecision.Refused(StartRefusal.NO_NETWORK_PERMISSION)
        otherVpnActive() -> StartDecision.Refused(StartRefusal.OTHER_VPN_ACTIVE)
        !consentGiven() -> StartDecision.NeedsConsent
        else -> StartDecision.Go
    }
}
