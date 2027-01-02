package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.CaptureScope

/**
 * 一次抓包的要求: 抓哪些应用、抓多久。
 *
 * [durationMinutes] 只能是 [CaptureDefaults.DURATION_OPTIONS_MINUTES] 里的一个（[CaptureDefaults.UNLIMITED] 是不限时）。
 */
data class CaptureRequest(val scope: CaptureScope, val durationMinutes: Int = CaptureDefaults.DEFAULT_DURATION_MINUTES) {
    init {
        require(durationMinutes in CaptureDefaults.DURATION_OPTIONS_MINUTES) { "时长只能是给出的那几个选项" }
    }

    /** 抓多少毫秒。不限时是 null。 */
    val durationMs: Long? get() = if (durationMinutes == CaptureDefaults.UNLIMITED) null else durationMinutes * MILLIS_PER_MINUTE

    private companion object {
        const val MILLIS_PER_MINUTE = 60_000L
    }
}

/** 为什么不能开始。 */
enum class StartRefusal {
    /** 已经有一次抓包在开始、在进行或者在收尾。 */
    ALREADY_RUNNING,

    /** 本应用没有联网的权限（有的系统可以把它关掉）。本机代理开不了套接字，一条连接都转发不了。 */
    NO_NETWORK_PERMISSION,

    /** 别的 VPN 连着。系统同一时间只允许一个 VPN，开始抓包会把它挤掉，所以不开始。 */
    OTHER_VPN_ACTIVE,

    /** 手机现在没有连着任何网络: 没有可以配给 VPN 的 DNS 服务器，也没有地方可以转发。 */
    NO_NETWORK,

    /** 只抓选中的应用，但选中的一个都没装在手机上。 */
    NO_APP_TO_CAPTURE,

    /** 本应用不在前台，系统不让它启动服务。 */
    NOT_IN_FOREGROUND,
}

/** 为什么停了。 */
enum class StopReason {
    /** 用户点了停止。 */
    USER,

    /** 到了设定的时长。 */
    TIME_UP,

    /** 系统把 VPN 收回了: 用户在系统设置里断开了它，或者另一个 VPN 连上了。 */
    REVOKED,

    /** 系统没有让 VPN 建起来，或者没有让前台服务开始。 */
    START_FAILED,

    /** VPN 的网卡读写出错。 */
    TUNNEL_ERROR,

    /** 记录写不进数据库。 */
    STORAGE_ERROR,

    /** 这次抓包的记录被删掉了（用户删了这一次，或者清除了全部数据）。 */
    RECORD_DELETED,

    /** 系统结束了服务。 */
    SERVICE_DESTROYED,
}

/**
 * 抓包现在的状态。界面观察 [CaptureController.state]。
 *
 * 时间都是墙上的时间（毫秒）。
 */
sealed interface CaptureState {

    /** 有一次抓包在开始、在进行或者在收尾: 这时不能再开始一次。 */
    val busy: Boolean get() = false

    /** 没有在抓，也没有上一次的结果要说。 */
    data object Idle : CaptureState

    /** 用户还没有同意本应用建 VPN。界面拿 [CaptureController.consentIntent] 去请求同意，同意以后再开始一次。 */
    data object NeedsConsent : CaptureState

    /** 上一次开始被拒绝了。 */
    data class Refused(val reason: StartRefusal) : CaptureState

    /** 已经决定开始，VPN 还没建好。 */
    data class Starting(val scope: CaptureScope) : CaptureState {
        override val busy: Boolean get() = true
    }

    /**
     * 正在抓。[endsAt] 是到时间自动停止的时刻；不限时是 null。
     *
     * [lastWrittenAt] 是最近一次把记录写进库的时刻；这一次还没有写过是 null。
     * 界面上看到的数是库里的，所以它就是"界面上的数是什么时候的"。
     */
    data class Running(
        val sessionId: Long,
        val startedAt: Long,
        val endsAt: Long?,
        val scope: CaptureScope,
        val lastWrittenAt: Long? = null,
    ) : CaptureState {
        override val busy: Boolean get() = true
    }

    /** 正在收尾: VPN 在断开，最后一批记录在写。 */
    data class Stopping(val reason: StopReason, val sessionId: Long?) : CaptureState {
        override val busy: Boolean get() = true
    }

    /** 停了。[sessionId] 是这次抓包在库里的编号；还没来得及建记录就停了的是 null。 */
    data class Stopped(val reason: StopReason, val sessionId: Long?) : CaptureState
}

/** [CaptureController.start] 的结果。 */
sealed interface StartResult {
    /** 已经交给服务去开始。之后看 [CaptureController.state]。 */
    data object Started : StartResult

    /** 要先请用户允许建 VPN。 */
    data object NeedsConsent : StartResult

    data class Refused(val reason: StartRefusal) : StartResult
}
