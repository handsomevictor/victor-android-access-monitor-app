package io.github.handsomevictor.accessmonitor.core.catalog

import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType

/**
 * 权限属于哪一类数据。界面用它按类别筛选和分组。
 *
 * 只收"拿到了就能读到这类数据"的权限。不在表里的权限不属于任何一类（界面归到"其他"）。
 * 剪贴板、录屏没有对应的权限，所以这两类只可能从访问记录里看到。
 */
object PermissionCatalog {

    private const val P = "android.permission."

    val CATEGORY_BY_PERMISSION: Map<String, DataCategory> = mapOf(
        P + "ACCESS_FINE_LOCATION" to DataCategory.LOCATION,
        P + "ACCESS_COARSE_LOCATION" to DataCategory.LOCATION,
        P + "ACCESS_BACKGROUND_LOCATION" to DataCategory.LOCATION,
        P + "CAMERA" to DataCategory.CAMERA,
        P + "RECORD_AUDIO" to DataCategory.MICROPHONE,
        P + "READ_CONTACTS" to DataCategory.CONTACTS,
        P + "WRITE_CONTACTS" to DataCategory.CONTACTS,
        P + "READ_CALL_LOG" to DataCategory.CALL_LOG,
        P + "WRITE_CALL_LOG" to DataCategory.CALL_LOG,
        P + "PROCESS_OUTGOING_CALLS" to DataCategory.CALL_LOG,
        P + "READ_SMS" to DataCategory.SMS,
        P + "RECEIVE_SMS" to DataCategory.SMS,
        P + "RECEIVE_MMS" to DataCategory.SMS,
        P + "RECEIVE_WAP_PUSH" to DataCategory.SMS,
        P + "SEND_SMS" to DataCategory.SMS,
        P + "READ_CALENDAR" to DataCategory.CALENDAR,
        P + "WRITE_CALENDAR" to DataCategory.CALENDAR,
        P + "GET_ACCOUNTS" to DataCategory.ACCOUNTS,
        P + "READ_PHONE_STATE" to DataCategory.DEVICE_ID,
        P + "READ_PHONE_NUMBERS" to DataCategory.DEVICE_ID,
        P + "READ_PRIVILEGED_PHONE_STATE" to DataCategory.DEVICE_ID,
        P + "READ_EXTERNAL_STORAGE" to DataCategory.STORAGE,
        P + "WRITE_EXTERNAL_STORAGE" to DataCategory.STORAGE,
        P + "READ_MEDIA_IMAGES" to DataCategory.STORAGE,
        P + "READ_MEDIA_VIDEO" to DataCategory.STORAGE,
        P + "READ_MEDIA_AUDIO" to DataCategory.STORAGE,
        P + "READ_MEDIA_VISUAL_USER_SELECTED" to DataCategory.STORAGE,
        P + "ACCESS_MEDIA_LOCATION" to DataCategory.STORAGE,
        P + "BODY_SENSORS" to DataCategory.SENSORS,
        P + "BODY_SENSORS_BACKGROUND" to DataCategory.SENSORS,
        P + "ACTIVITY_RECOGNITION" to DataCategory.SENSORS,
        P + "health.READ_HEART_RATE" to DataCategory.SENSORS,
        P + "health.READ_OXYGEN_SATURATION" to DataCategory.SENSORS,
        P + "health.READ_SKIN_TEMPERATURE" to DataCategory.SENSORS,
        P + "BLUETOOTH_SCAN" to DataCategory.NEARBY,
        P + "BLUETOOTH_CONNECT" to DataCategory.NEARBY,
        P + "BLUETOOTH_ADVERTISE" to DataCategory.NEARBY,
        P + "NEARBY_WIFI_DEVICES" to DataCategory.NEARBY,
        P + "UWB_RANGING" to DataCategory.NEARBY,
    )

    /**
     * 权限对应系统的哪个敏感操作（AppOps）。详情页用它把"最近访问时间"写在对应的权限旁边。
     *
     * 只收一一对应的。没有对应操作的权限（比如后台定位: 它不是一种访问，是一个条件）不在表里。
     */
    val OP_BY_PERMISSION: Map<String, String> = mapOf(
        P + "ACCESS_FINE_LOCATION" to OpCatalog.FINE_LOCATION,
        P + "ACCESS_COARSE_LOCATION" to OpCatalog.COARSE_LOCATION,
        P + "CAMERA" to OpCatalog.CAMERA,
        P + "RECORD_AUDIO" to OpCatalog.RECORD_AUDIO,
        P + "READ_CONTACTS" to OpCatalog.READ_CONTACTS,
        P + "WRITE_CONTACTS" to "android:write_contacts",
        P + "READ_CALL_LOG" to OpCatalog.READ_CALL_LOG,
        P + "READ_SMS" to OpCatalog.READ_SMS,
        P + "RECEIVE_SMS" to "android:receive_sms",
        P + "SEND_SMS" to OpCatalog.SEND_SMS,
        P + "READ_CALENDAR" to OpCatalog.READ_CALENDAR,
        P + "GET_ACCOUNTS" to "android:get_accounts",
        P + "READ_PHONE_STATE" to "android:read_phone_state",
        P + "READ_PHONE_NUMBERS" to "android:read_phone_numbers",
        P + "READ_EXTERNAL_STORAGE" to "android:read_external_storage",
        P + "READ_MEDIA_IMAGES" to "android:read_media_images",
        P + "READ_MEDIA_VIDEO" to "android:read_media_video",
        P + "READ_MEDIA_AUDIO" to "android:read_media_audio",
        P + "ACCESS_MEDIA_LOCATION" to "android:access_media_location",
        P + "BODY_SENSORS" to "android:body_sensors",
        P + "ACTIVITY_RECOGNITION" to "android:activity_recognition",
        P + "BLUETOOTH_SCAN" to "android:bluetooth_scan",
        P + "NEARBY_WIFI_DEVICES" to "android:nearby_wifi_devices",
    )

    /** [permission] 对应的敏感操作。没有对应的返回 null。 */
    fun opOf(permission: String): String? = OP_BY_PERMISSION[permission]

    /** 表里全部的权限名。数据层用它只查这些权限。 */
    val NAMES: Set<String> get() = CATEGORY_BY_PERMISSION.keys

    /** [permission] 属于哪一类。不在表里返回 null。 */
    fun categoryOf(permission: String): DataCategory? = CATEGORY_BY_PERMISSION[permission]

    /**
     * 特殊权限属于哪一类。这几类数据不走普通权限，开了对应的特殊权限才读得到。
     * 没有对应类别的（无障碍、设备管理员、输入法等）返回 null。
     */
    fun categoryOf(access: SpecialAccessType): DataCategory? = when (access) {
        SpecialAccessType.ALL_FILES -> DataCategory.STORAGE
        SpecialAccessType.USAGE_ACCESS -> DataCategory.USAGE_STATS
        SpecialAccessType.OVERLAY -> DataCategory.OVERLAY
        SpecialAccessType.NOTIFICATION_LISTENER -> DataCategory.NOTIFICATIONS
        SpecialAccessType.DEFAULT_SMS -> DataCategory.SMS
        else -> null
    }
}
