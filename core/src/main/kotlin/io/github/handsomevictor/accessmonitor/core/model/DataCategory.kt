package io.github.handsomevictor.accessmonitor.core.model

/**
 * 敏感数据的类别。界面按它分组，规则按它判断。
 *
 * 一个系统操作（AppOps）或一项权限属于哪个类别，由 `catalog` 包里的映射决定。
 */
enum class DataCategory {
    LOCATION,
    CAMERA,
    MICROPHONE,
    CONTACTS,
    CALL_LOG,
    SMS,
    CALENDAR,
    ACCOUNTS,

    /** 设备标识和电话状态（IMEI、号码、SIM 信息）。 */
    DEVICE_ID,

    /** 共享存储和媒体文件。 */
    STORAGE,

    /** 身体传感器和运动识别。 */
    SENSORS,

    /** 附近设备: 蓝牙扫描、Wi-Fi 扫描。 */
    NEARBY,
    CLIPBOARD,

    /** 读取其他 App 的使用情况。 */
    USAGE_STATS,

    /** 录屏和投屏。 */
    SCREEN_CAPTURE,
    OVERLAY,

    /** 读取通知内容。 */
    NOTIFICATIONS,
}
