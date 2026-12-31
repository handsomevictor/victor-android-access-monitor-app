package io.github.handsomevictor.accessmonitor.capture

import org.junit.Assert.assertEquals
import org.junit.Test

/** 开始抓包之前的判断: 每种拒绝的情况，和它们之间的先后。 */
class StartGateTest {

    /** 记下问了系统哪几件事。 */
    private class Asked {
        val log = ArrayList<String>()

        fun check(busy: Boolean = false, permission: Boolean = true, otherVpn: Boolean = false, consent: Boolean = true): StartDecision =
            StartGate.check(
                busy = busy,
                hasNetworkPermission = { log += "permission"; permission },
                otherVpnActive = { log += "vpn"; otherVpn },
                consentGiven = { log += "consent"; consent },
            )
    }

    @Test
    fun `都没问题 - 可以开始`() {
        val asked = Asked()
        assertEquals(StartDecision.Go, asked.check())
        assertEquals(listOf("permission", "vpn", "consent"), asked.log)
    }

    @Test
    fun `已经在抓 - 拒绝，别的都不问`() {
        val asked = Asked()
        assertEquals(StartDecision.Refused(StartRefusal.ALREADY_RUNNING), asked.check(busy = true, permission = false, otherVpn = true, consent = false))
        assertEquals(emptyList<String>(), asked.log)
    }

    @Test
    fun `没有联网权限 - 拒绝，不去看 VPN 也不去请求同意`() {
        val asked = Asked()
        assertEquals(StartDecision.Refused(StartRefusal.NO_NETWORK_PERMISSION), asked.check(permission = false, otherVpn = true, consent = false))
        assertEquals(listOf("permission"), asked.log)
    }

    @Test
    fun `别的 VPN 连着 - 拒绝，哪怕系统说还没同意也不去请求同意`() {
        // 别的 VPN 连着的时候，系统对本应用的回答也是"还没同意"。这时去请求同意会把那个 VPN 挤掉。
        val asked = Asked()
        assertEquals(StartDecision.Refused(StartRefusal.OTHER_VPN_ACTIVE), asked.check(otherVpn = true, consent = false))
        assertEquals(listOf("permission", "vpn"), asked.log)
    }

    @Test
    fun `还没同意 - 交给界面去请求`() {
        assertEquals(StartDecision.NeedsConsent, Asked().check(consent = false))
    }

    @Test
    fun `只有空闲、要同意、被拒绝、停了这几种状态下才能再开始`() {
        val scope = io.github.handsomevictor.accessmonitor.core.net.CaptureScope.All
        val states = mapOf(
            CaptureState.Idle to false,
            CaptureState.NeedsConsent to false,
            CaptureState.Refused(StartRefusal.OTHER_VPN_ACTIVE) to false,
            CaptureState.Starting(scope) to true,
            CaptureState.Running(1, 0, null, scope) to true,
            CaptureState.Stopping(StopReason.USER, 1) to true,
            CaptureState.Stopped(StopReason.TIME_UP, 1) to false,
        )
        for ((state, busy) in states) assertEquals("$state", busy, state.busy)
    }
}
