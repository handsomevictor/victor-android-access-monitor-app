package io.github.handsomevictor.accessmonitor.core.model

/** 权限的保护级别。只区分规则用得到的几种。 */
enum class Protection {
    /** 普通权限，安装时自动授予（比如联网）。 */
    NORMAL,

    /** 危险权限，要用户同意（比如相机、位置）。 */
    DANGEROUS,

    /** 只有系统签名或特权 App 才能拿到。 */
    SIGNATURE,

    /** 其他（内部、角色、AppOps 类等）。 */
    OTHER,
}

/**
 * 一个 App 的一项权限的当前状态。
 *
 * 权限的名字是 [AppState.permissions] 的键，不放在这里。
 * 只有 App 在清单里申请了的权限才会出现。
 */
data class PermissionState(
    val granted: Boolean,
    val protection: Protection,
)

/**
 * 特殊权限和默认角色。它们不走普通的权限弹窗，由用户在系统设置里单独开关。
 *
 * [AppState.specialAccess] 里只放"当前已启用"的项。
 */
enum class SpecialAccessType {
    ACCESSIBILITY,
    NOTIFICATION_LISTENER,
    DEVICE_ADMIN,

    /** 已启用的输入法。 */
    INPUT_METHOD,
    OVERLAY,
    ALL_FILES,
    USAGE_ACCESS,
    INSTALL_UNKNOWN_APPS,
    WRITE_SETTINGS,
    DEFAULT_SMS,
    DEFAULT_DIALER,
    DEFAULT_BROWSER,
    DEFAULT_HOME,
}
