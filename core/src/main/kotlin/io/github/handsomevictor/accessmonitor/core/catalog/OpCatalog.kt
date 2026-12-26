package io.github.handsomevictor.accessmonitor.core.catalog

import io.github.handsomevictor.accessmonitor.core.model.DataCategory

/**
 * 我们关心的敏感操作（AppOps），以及每个操作属于哪一类数据。
 *
 * 名字是系统的字符串名（`AppOpsManager.OPSTR_*` 的值）。
 * 名单来自 docs/DATA_SOURCES.md 的 S3。系统返回了不在这里的操作时，直接忽略，不报错。
 */
object OpCatalog {

    const val CAMERA = "android:camera"
    const val RECORD_AUDIO = "android:record_audio"
    const val FINE_LOCATION = "android:fine_location"
    const val COARSE_LOCATION = "android:coarse_location"
    const val READ_CONTACTS = "android:read_contacts"
    const val READ_CALL_LOG = "android:read_call_log"
    const val READ_SMS = "android:read_sms"
    const val SEND_SMS = "android:send_sms"
    const val READ_CALENDAR = "android:read_calendar"
    const val READ_CLIPBOARD = "android:read_clipboard"

    val CATEGORY_BY_OP: Map<String, DataCategory> = mapOf(
        COARSE_LOCATION to DataCategory.LOCATION,
        FINE_LOCATION to DataCategory.LOCATION,
        "android:monitor_location" to DataCategory.LOCATION,
        "android:monitor_location_high_power" to DataCategory.LOCATION,
        CAMERA to DataCategory.CAMERA,
        RECORD_AUDIO to DataCategory.MICROPHONE,
        "android:phone_call_microphone" to DataCategory.MICROPHONE,
        READ_CONTACTS to DataCategory.CONTACTS,
        "android:write_contacts" to DataCategory.CONTACTS,
        READ_CALL_LOG to DataCategory.CALL_LOG,
        READ_SMS to DataCategory.SMS,
        "android:receive_sms" to DataCategory.SMS,
        SEND_SMS to DataCategory.SMS,
        READ_CALENDAR to DataCategory.CALENDAR,
        "android:get_accounts" to DataCategory.ACCOUNTS,
        "android:read_phone_state" to DataCategory.DEVICE_ID,
        "android:read_phone_numbers" to DataCategory.DEVICE_ID,
        "android:read_device_identifiers" to DataCategory.DEVICE_ID,
        "android:read_external_storage" to DataCategory.STORAGE,
        "android:read_media_images" to DataCategory.STORAGE,
        "android:read_media_video" to DataCategory.STORAGE,
        "android:read_media_audio" to DataCategory.STORAGE,
        "android:access_media_location" to DataCategory.STORAGE,
        "android:body_sensors" to DataCategory.SENSORS,
        "android:activity_recognition" to DataCategory.SENSORS,
        "android:bluetooth_scan" to DataCategory.NEARBY,
        "android:nearby_wifi_devices" to DataCategory.NEARBY,
        "android:wifi_scan" to DataCategory.NEARBY,
        READ_CLIPBOARD to DataCategory.CLIPBOARD,
        "android:get_usage_stats" to DataCategory.USAGE_STATS,
        "android:project_media" to DataCategory.SCREEN_CAPTURE,
        "android:system_alert_window" to DataCategory.OVERLAY,
        "android:access_notifications" to DataCategory.NOTIFICATIONS,
    )

    /** 读访问记录时要查的全部操作。 */
    val WATCHED_OPS: Set<String> get() = CATEGORY_BY_OP.keys

    /** [op] 属于哪一类数据。不认识的操作返回 null。 */
    fun categoryOf(op: String): DataCategory? = CATEGORY_BY_OP[op]

    /**
     * 规则 R19（权限没授予却有访问）用的对应表: 操作 → 能放行它的权限。
     *
     * 只收"没有这些权限就一定访问不了"的操作。一个操作列了多个权限时，
     * 只要其中一个已授予，访问就是正常的（比如只给了"大致位置"时系统也可能记在精确定位名下）。
     *
     * 故意不收的:
     * - 电话状态、设备标识: 有运营商特权或特权权限的 App 不需要普通权限也能读。
     * - 存储和媒体: App 读自己的文件、通过系统选图器读，都不需要权限。
     * - 蓝牙、Wi-Fi 扫描、传感器: 放行条件随系统版本变化，容易误报。
     */
    val GATING_PERMISSIONS: Map<String, Set<String>> = mapOf(
        CAMERA to setOf("android.permission.CAMERA"),
        RECORD_AUDIO to setOf("android.permission.RECORD_AUDIO"),
        FINE_LOCATION to LOCATION_PERMISSIONS,
        COARSE_LOCATION to LOCATION_PERMISSIONS,
        READ_CONTACTS to setOf("android.permission.READ_CONTACTS"),
        READ_CALL_LOG to setOf("android.permission.READ_CALL_LOG"),
        READ_SMS to setOf("android.permission.READ_SMS"),
        READ_CALENDAR to setOf("android.permission.READ_CALENDAR"),
    )
}

private val LOCATION_PERMISSIONS: Set<String> = setOf(
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
)
