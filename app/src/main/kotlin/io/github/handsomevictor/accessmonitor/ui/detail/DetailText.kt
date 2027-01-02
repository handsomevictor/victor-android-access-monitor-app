package io.github.handsomevictor.accessmonitor.ui.detail

import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import io.github.handsomevictor.accessmonitor.R
import io.github.handsomevictor.accessmonitor.core.chart.Share
import io.github.handsomevictor.accessmonitor.core.chart.UsageTotals
import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.catalog.PermissionCatalog
import io.github.handsomevictor.accessmonitor.core.detail.DeniedAccessNote
import io.github.handsomevictor.accessmonitor.core.detail.DetailNotes
import io.github.handsomevictor.accessmonitor.core.detail.PermissionLine
import io.github.handsomevictor.accessmonitor.core.detail.PermissionSections
import io.github.handsomevictor.accessmonitor.core.format.ByteFormat
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.ui.charts.ChartText
import io.github.handsomevictor.accessmonitor.ui.apps.label
import io.github.handsomevictor.accessmonitor.ui.components.WhenText
import java.util.Locale

/**
 * 详情页上的文字: 把数据写成人看的句子。都是普通函数（不是 Composable），所以能直接测。
 *
 * @param resources 当前语言的资源。
 */
// 同一种语言下，同样的输入永远给出同样的文字；里面没有会变的状态。
@Stable
class DetailText(private val resources: Resources) {

    private val locale: Locale = resources.configuration.locales[0]
    private val whenText = WhenText(resources)

    /** 时长和几点几分的写法和图表里用同一套，图上和图外的字对得上。 */
    private val chart: ChartText = ChartText(resources)

    /**
     * 哪一天加几点几分，按当前语言和时区写。离今天近的写"今天 10:00""昨天 10:00""周一 10:00"，
     * 再早的写日期，不在今年的才带年份。
     *
     * @param today 今天是哪一天（从 1970-01-01 起的第几天，按手机的时区）。
     * @param sentenceStart 放在一句话的开头或者单独成行。英文里"today""yesterday"这时首字母大写。
     */
    fun time(millis: Long, today: Long, sentenceStart: Boolean = false): String = whenText.moment(millis, today, sentenceStart)

    /** 几点几分。 */
    fun clock(millis: Long): String = chart.clock(millis)

    private fun text(@StringRes id: Int, vararg args: Any): String = resources.getString(id, *args)

    /** 带天数的句子: 按 [count] 选单复数。 */
    private fun days(@PluralsRes id: Int, count: Int, vararg args: Any): String = resources.getQuantityString(id, count, *args)

    private fun bytes(value: Long): String = ByteFormat.format(value).display()

    /** 权限的名称。常见的权限有通俗的名称；别的用它的短名字（系统自带的去掉 `android.permission.`）。 */
    fun permission(name: String): String = permissionLabel(name) ?: PermissionSections.shortName(name)

    /** 权限的通俗名称。表里没有的返回 null: 列表里把这些合成"其他权限（N 项）"，不把原始名字摆出来。 */
    fun permissionLabel(name: String): String? = PERMISSION_LABELS[name]?.let(resources::getString)

    /**
     * 权限的原始短名字，只在它和 [permission] 给的名称不一样时才有。
     * 详情页把它用小字写在通俗名称下面，要对照系统设置或文档的人找得到。
     */
    fun permissionRawName(name: String): String? = PermissionSections.shortName(name).takeIf { name in PERMISSION_LABELS }

    /** 流量分区的第一句: 这段时间一共用了多少。 */
    fun trafficTotal(total: Long): String = text(R.string.detail_traffic_total, bytes(total))

    /** 流量分区的第二句: 后台用了多少，占全部的百分之几。和总览页流量排行里那一行是同一个写法、同一个算法。 */
    fun trafficBackground(background: Long, total: Long): String =
        text(R.string.overview_traffic_row, bytes(background), Share.percent(background, total))

    /** 使用时长分区的第一句: 有几天打开过，一共多久。 */
    fun usageSummary(totals: UsageTotals): String =
        days(R.plurals.detail_usage_summary, totals.daysUsed, totals.daysUsed, chart.duration(totals.foregroundMs))

    /** 带着常驻通知持续运行了多久（系统叫它"前台服务"）。 */
    fun usageService(ms: Long): String = text(R.string.detail_usage_service, chart.duration(ms))

    /**
     * 敏感操作的名称: 有对应权限的用那个权限的名称，没有的用它自己的通俗名称。
     * 两样都没有的（名单以外的操作）用它所属的类别；连类别也没有才用操作的短名字。
     */
    fun op(op: String): String {
        PERMISSION_BY_OP[op]?.let { return permission(it) }
        OP_LABELS[op]?.let { return text(it) }
        val category = OpCatalog.categoryOf(op) ?: return op.removePrefix("android:")
        return resources.getString(category.label)
    }

    /**
     * 写进句子里的"用了什么": 这个操作属于哪一类数据（位置、相机……）。
     * 句子里不分"精确位置"还是"大致位置"，说到类别就够了；细的在权限分区里看。
     */
    private fun used(op: String): String {
        val category = OpCatalog.categoryOf(op) ?: return op(op)
        return inSentence(resources.getString(category.label))
    }

    /** 英文里放进句子中间的名称改成小写开头（"Location" → "location"）。缩写（"SMS"）和别的语言不动。 */
    private fun inSentence(label: String): String {
        if (locale.language != Locale.ENGLISH.language) return label
        if (label.length < 2 || !label[1].isLowerCase()) return label
        return label.replaceFirstChar { it.lowercase(locale) }
    }

    fun special(type: SpecialAccessType): String = resources.getString(type.label)

    fun rule(rule: RuleId): String = resources.getString(rule.title)

    /** 这条提示是什么意思: 为什么值得留意，什么情况下是正常的。 */
    fun meaning(rule: RuleId): String = resources.getString(rule.meaning)

    /** 看懂以后可以怎么做: 到系统设置里的哪一处、做什么。 */
    fun action(rule: RuleId): String = resources.getString(rule.action)

    /** 一个级别是什么意思，一句话。 */
    fun severityNote(severity: Severity): String = resources.getString(severity.note)

    fun reason(reason: Reading.Reason): String = resources.getString(
        when (reason) {
            Reading.Reason.NOT_GRANTED -> R.string.diag_reason_not_granted
            Reading.Reason.FAILED -> R.string.diag_reason_failed
            Reading.Reason.UNSUPPORTED -> R.string.diag_reason_unsupported
        },
    )

    /**
     * 安装来源。写那个商店应用的名称；它不在本机的应用列表里（[label] 是 null）时才写包名。
     * 系统没有记录时写明，不留空；预装的应用没有记录是正常的，也写明。
     */
    fun installer(packageName: String?, label: String?, isSystem: Boolean): String =
        when (packageName) {
            null -> text(if (isSystem) R.string.detail_installer_system else R.string.detail_installer_unknown)
            else -> label ?: packageName
        }

    /**
     * 一项权限的状态，一行一件事: 授予情况，然后是访问记录。
     *
     * @param accessReadable 访问记录读不读得到。读不到时不写"没有访问记录"（那是不知道，不是没有；页面上另有一句说明）。
     * @param today 今天是哪一天，时间按离它多远来写（见 [time]）。
     */
    fun permissionStatus(line: PermissionLine, accessReadable: Boolean, today: Long): String {
        val lines = ArrayList<String>()
        val since = line.deniedSince
        lines += when {
            line.foregroundOnly -> text(R.string.detail_granted_foreground)
            line.granted -> text(R.string.detail_granted)
            since != null -> text(R.string.detail_denied_since, time(since, today))
            else -> text(R.string.detail_denied)
        }
        if (line.op != null) {
            val access = line.access
            val records = if (access == null) emptyList() else accessLines(access, today)
            when {
                records.isNotEmpty() -> lines += records
                accessReadable -> lines += text(R.string.detail_access_none)
            }
        }
        return lines.joinToString("\n")
    }

    /** 一条访问记录里有什么，一行一件事。什么时间都没有时是空的。 */
    fun accessLines(access: OpAccess, today: Long): List<String> = buildList {
        if (access.running) add(text(R.string.detail_access_running))
        access.lastAccessForeground?.let { add(text(R.string.detail_access_foreground, time(it, today))) }
        access.lastAccessBackground?.let { add(text(R.string.detail_access_background, time(it, today))) }
        access.lastReject?.let { add(text(R.string.detail_access_reject, time(it, today))) }
    }

    /**
     * 写在"没有对应权限的访问"那几行的第一行: 为什么这条记录旁边没有权限的状态。
     *
     * 两种情况分开说，免得被读成"它没有权限却访问了":
     * 这个操作有对应的权限、只是这个应用没有申请；或者它本来就不归哪一项普通权限单独管（比如读剪贴板）。
     */
    fun accessOnly(op: String): String =
        text(if (op in PERMISSION_BY_OP) R.string.detail_access_unrequested else R.string.detail_access_only)

    /** 权限关着却有访问时间的那一行下面补的一句（见 [DetailNotes.deniedAccess]）。 */
    fun deniedAccess(note: DeniedAccessNote): String = when (note) {
        DeniedAccessNote.SEE_ALERT -> text(R.string.detail_denied_access_alert, rule(RuleId.R19))
        DeniedAccessNote.MAYBE_EARLIER -> text(R.string.detail_denied_access_earlier)
        DeniedAccessNote.LATER_UNSURE -> text(R.string.detail_denied_access_later)
        DeniedAccessNote.NOT_REQUIRED -> text(R.string.detail_denied_access_not_required)
    }

    /**
     * 一条依据写成一句话。
     *
     * @param today 今天是哪一天，时间按离它多远来写（见 [time]）。
     * @param installerLabel 安装来源那个应用的名称。不知道时传 null，句子里写包名。
     */
    fun evidence(evidence: Evidence, today: Long, installerLabel: String? = null): String = when (evidence) {
        is Evidence.KnownCollector -> text(R.string.evidence_known_collector, evidence.what, evidence.basis)
        Evidence.NoLauncherIcon -> text(R.string.evidence_no_launcher)
        is Evidence.GrantedPermission -> {
            val seen = evidence.grantedSeenAt
            if (seen == null) {
                text(R.string.evidence_granted, permission(evidence.permission))
            } else {
                text(R.string.evidence_granted_seen, permission(evidence.permission), time(seen, today))
            }
        }
        is Evidence.DeniedPermission -> text(R.string.evidence_denied, permission(evidence.permission), time(evidence.deniedSince, today))
        is Evidence.Access -> access(evidence, today)
        is Evidence.Special -> text(R.string.evidence_special, special(evidence.type))
        is Evidence.Traffic -> days(
            if (evidence.backgroundOnly) R.plurals.evidence_traffic_background else R.plurals.evidence_traffic,
            evidence.windowDays,
            bytes(evidence.bytes),
            evidence.windowDays,
        )
        is Evidence.RegularUpload -> days(
            R.plurals.evidence_regular_upload,
            evidence.windowDays,
            evidence.daysWithUpload,
            evidence.windowDays,
            bytes(evidence.bytes),
        )
        is Evidence.NotUsed -> {
            val last = evidence.lastUsed
            if (last == null) {
                days(R.plurals.evidence_not_used, evidence.windowDays, evidence.windowDays)
            } else {
                days(R.plurals.evidence_not_used_since, evidence.windowDays, evidence.windowDays, time(last, today))
            }
        }
        // 句子里不写签名摘要: 一串十六进制对多数人没有意义。新旧摘要都在"技术信息"里。
        is Evidence.SignatureChange -> text(R.string.evidence_signature, time(evidence.seenAt, today))
        is Evidence.Installer -> {
            val by = installerLabel ?: evidence.packageName
            if (by == null) text(R.string.evidence_installer_unknown) else text(R.string.evidence_installer, by)
        }
        is Evidence.PersistentSystemUid -> text(R.string.evidence_persistent_uid, evidence.sharedUserId)
    }

    /** 一次访问写成一句话。发短信和读剪贴板各有自己的说法: 套"用了某类数据"的句式读起来不通。 */
    private fun access(evidence: Evidence.Access, today: Long): String {
        val time = time(evidence.time, today)
        return when (evidence.op) {
            OpCatalog.SEND_SMS -> text(if (evidence.background) R.string.evidence_sms_background else R.string.evidence_sms_foreground, time)
            OpCatalog.READ_CLIPBOARD ->
                text(if (evidence.background) R.string.evidence_clipboard_background else R.string.evidence_clipboard_foreground, time)
            else -> text(
                if (evidence.background) R.string.evidence_access_background else R.string.evidence_access_foreground,
                used(evidence.op),
                time,
            )
        }
    }

    companion object {
        /** 没有对应权限的敏感操作 → 它的通俗名称。 */
        internal val OP_LABELS: Map<String, Int> = mapOf(
            "android:monitor_location" to R.string.op_monitor_location,
            "android:monitor_location_high_power" to R.string.op_monitor_location_high_power,
            "android:phone_call_microphone" to R.string.op_phone_call_microphone,
            "android:read_device_identifiers" to R.string.op_read_device_identifiers,
            "android:wifi_scan" to R.string.op_wifi_scan,
            OpCatalog.READ_CLIPBOARD to R.string.op_read_clipboard,
            "android:get_usage_stats" to R.string.op_get_usage_stats,
            "android:project_media" to R.string.op_project_media,
            "android:system_alert_window" to R.string.op_system_alert_window,
            "android:access_notifications" to R.string.op_access_notifications,
        )

        /** 敏感操作 → 对应的权限（[PermissionCatalog.OP_BY_PERMISSION] 反过来）。 */
        private val PERMISSION_BY_OP: Map<String, String> = PermissionCatalog.OP_BY_PERMISSION.entries.associate { it.value to it.key }

        internal val PERMISSION_LABELS: Map<String, Int> = mapOf(
            "android.permission.ACCESS_FINE_LOCATION" to R.string.perm_fine_location,
            "android.permission.ACCESS_COARSE_LOCATION" to R.string.perm_coarse_location,
            "android.permission.ACCESS_BACKGROUND_LOCATION" to R.string.perm_background_location,
            "android.permission.CAMERA" to R.string.perm_camera,
            "android.permission.RECORD_AUDIO" to R.string.perm_record_audio,
            "android.permission.READ_CONTACTS" to R.string.perm_read_contacts,
            "android.permission.WRITE_CONTACTS" to R.string.perm_write_contacts,
            "android.permission.READ_CALL_LOG" to R.string.perm_read_call_log,
            "android.permission.WRITE_CALL_LOG" to R.string.perm_write_call_log,
            "android.permission.PROCESS_OUTGOING_CALLS" to R.string.perm_process_outgoing_calls,
            "android.permission.READ_SMS" to R.string.perm_read_sms,
            "android.permission.RECEIVE_SMS" to R.string.perm_receive_sms,
            "android.permission.RECEIVE_MMS" to R.string.perm_receive_mms,
            "android.permission.RECEIVE_WAP_PUSH" to R.string.perm_receive_wap_push,
            "android.permission.SEND_SMS" to R.string.perm_send_sms,
            "android.permission.READ_CALENDAR" to R.string.perm_read_calendar,
            "android.permission.WRITE_CALENDAR" to R.string.perm_write_calendar,
            "android.permission.GET_ACCOUNTS" to R.string.perm_get_accounts,
            "android.permission.READ_PHONE_STATE" to R.string.perm_read_phone_state,
            "android.permission.READ_PHONE_NUMBERS" to R.string.perm_read_phone_numbers,
            "android.permission.READ_PRIVILEGED_PHONE_STATE" to R.string.perm_read_privileged_phone_state,
            "android.permission.READ_EXTERNAL_STORAGE" to R.string.perm_read_external_storage,
            "android.permission.WRITE_EXTERNAL_STORAGE" to R.string.perm_write_external_storage,
            "android.permission.READ_MEDIA_IMAGES" to R.string.perm_read_media_images,
            "android.permission.READ_MEDIA_VIDEO" to R.string.perm_read_media_video,
            "android.permission.READ_MEDIA_AUDIO" to R.string.perm_read_media_audio,
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" to R.string.perm_read_media_selected,
            "android.permission.ACCESS_MEDIA_LOCATION" to R.string.perm_access_media_location,
            "android.permission.BODY_SENSORS" to R.string.perm_body_sensors,
            "android.permission.BODY_SENSORS_BACKGROUND" to R.string.perm_body_sensors_background,
            "android.permission.ACTIVITY_RECOGNITION" to R.string.perm_activity_recognition,
            "android.permission.health.READ_HEART_RATE" to R.string.perm_health_heart_rate,
            "android.permission.health.READ_OXYGEN_SATURATION" to R.string.perm_health_oxygen,
            "android.permission.health.READ_SKIN_TEMPERATURE" to R.string.perm_health_skin_temperature,
            "android.permission.BLUETOOTH_SCAN" to R.string.perm_bluetooth_scan,
            "android.permission.BLUETOOTH_CONNECT" to R.string.perm_bluetooth_connect,
            "android.permission.BLUETOOTH_ADVERTISE" to R.string.perm_bluetooth_advertise,
            "android.permission.NEARBY_WIFI_DEVICES" to R.string.perm_nearby_wifi_devices,
            "android.permission.UWB_RANGING" to R.string.perm_uwb_ranging,
            // 下面这些不属于哪一类敏感数据，但很常见: 没有名称的话，列表里只能摆出原始的权限名。
            "android.permission.INTERNET" to R.string.perm_internet,
            "android.permission.ACCESS_NETWORK_STATE" to R.string.perm_network_state,
            "android.permission.ACCESS_WIFI_STATE" to R.string.perm_wifi_state,
            "android.permission.CHANGE_WIFI_STATE" to R.string.perm_change_wifi_state,
            "android.permission.CHANGE_NETWORK_STATE" to R.string.perm_change_network_state,
            "android.permission.POST_NOTIFICATIONS" to R.string.perm_post_notifications,
            "android.permission.FOREGROUND_SERVICE" to R.string.perm_foreground_service,
            "android.permission.FOREGROUND_SERVICE_LOCATION" to R.string.perm_fgs_location,
            "android.permission.FOREGROUND_SERVICE_CAMERA" to R.string.perm_fgs_camera,
            "android.permission.FOREGROUND_SERVICE_MICROPHONE" to R.string.perm_fgs_microphone,
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC" to R.string.perm_fgs_data_sync,
            "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" to R.string.perm_fgs_media_playback,
            "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" to R.string.perm_fgs_media_projection,
            "android.permission.FOREGROUND_SERVICE_PHONE_CALL" to R.string.perm_fgs_phone_call,
            "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" to R.string.perm_fgs_connected_device,
            "android.permission.FOREGROUND_SERVICE_HEALTH" to R.string.perm_fgs_health,
            "android.permission.FOREGROUND_SERVICE_REMOTE_MESSAGING" to R.string.perm_fgs_remote_messaging,
            "android.permission.FOREGROUND_SERVICE_SPECIAL_USE" to R.string.perm_fgs_special_use,
            "android.permission.RECEIVE_BOOT_COMPLETED" to R.string.perm_boot_completed,
            "android.permission.WAKE_LOCK" to R.string.perm_wake_lock,
            "android.permission.VIBRATE" to R.string.perm_vibrate,
            "android.permission.NFC" to R.string.perm_nfc,
            "android.permission.BLUETOOTH" to R.string.perm_bluetooth_legacy,
            "android.permission.BLUETOOTH_ADMIN" to R.string.perm_bluetooth_admin,
            "android.permission.USE_BIOMETRIC" to R.string.perm_use_biometric,
            "android.permission.USE_FINGERPRINT" to R.string.perm_use_fingerprint,
            "android.permission.QUERY_ALL_PACKAGES" to R.string.perm_query_all_packages,
            "android.permission.REQUEST_INSTALL_PACKAGES" to R.string.perm_request_install,
            "android.permission.REQUEST_DELETE_PACKAGES" to R.string.perm_request_delete,
            "android.permission.INSTALL_PACKAGES" to R.string.perm_install_packages,
            "android.permission.DELETE_PACKAGES" to R.string.perm_delete_packages,
            "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION" to R.string.perm_update_without_asking,
            "android.permission.SYSTEM_ALERT_WINDOW" to R.string.perm_system_alert_window,
            "android.permission.WRITE_SETTINGS" to R.string.perm_write_settings,
            "android.permission.WRITE_SECURE_SETTINGS" to R.string.perm_write_secure_settings,
            "android.permission.PACKAGE_USAGE_STATS" to R.string.perm_package_usage_stats,
            "android.permission.GET_APP_OPS_STATS" to R.string.perm_get_app_ops_stats,
            "android.permission.MANAGE_EXTERNAL_STORAGE" to R.string.perm_manage_external_storage,
            "android.permission.MANAGE_MEDIA" to R.string.perm_manage_media,
            "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" to R.string.perm_ignore_battery_optimizations,
            "android.permission.SCHEDULE_EXACT_ALARM" to R.string.perm_exact_alarm,
            "android.permission.USE_EXACT_ALARM" to R.string.perm_exact_alarm,
            "com.android.alarm.permission.SET_ALARM" to R.string.perm_set_alarm,
            "android.permission.CALL_PHONE" to R.string.perm_call_phone,
            "android.permission.ANSWER_PHONE_CALLS" to R.string.perm_answer_phone_calls,
            "android.permission.MANAGE_OWN_CALLS" to R.string.perm_manage_own_calls,
            "android.permission.USE_SIP" to R.string.perm_use_sip,
            "com.android.voicemail.permission.ADD_VOICEMAIL" to R.string.perm_add_voicemail,
            "android.permission.READ_BASIC_PHONE_STATE" to R.string.perm_read_basic_phone_state,
            "android.permission.MODIFY_AUDIO_SETTINGS" to R.string.perm_modify_audio_settings,
            "android.permission.SET_WALLPAPER" to R.string.perm_set_wallpaper,
            "android.permission.EXPAND_STATUS_BAR" to R.string.perm_expand_status_bar,
            "android.permission.KILL_BACKGROUND_PROCESSES" to R.string.perm_kill_background_processes,
            "android.permission.USE_FULL_SCREEN_INTENT" to R.string.perm_full_screen_intent,
            "android.permission.ACCESS_NOTIFICATION_POLICY" to R.string.perm_notification_policy,
            "android.permission.READ_SYNC_SETTINGS" to R.string.perm_read_sync_settings,
            "android.permission.WRITE_SYNC_SETTINGS" to R.string.perm_write_sync_settings,
            "android.permission.READ_SYNC_STATS" to R.string.perm_read_sync_stats,
            "android.permission.DISABLE_KEYGUARD" to R.string.perm_disable_keyguard,
            "android.permission.REORDER_TASKS" to R.string.perm_reorder_tasks,
            "android.permission.GET_TASKS" to R.string.perm_get_tasks,
            "android.permission.GET_PACKAGE_SIZE" to R.string.perm_get_package_size,
            "android.permission.HIGH_SAMPLING_RATE_SENSORS" to R.string.perm_high_sampling_sensors,
            "android.permission.DETECT_SCREEN_CAPTURE" to R.string.perm_detect_screen_capture,
            "android.permission.TURN_SCREEN_ON" to R.string.perm_turn_screen_on,
            "android.permission.TRANSMIT_IR" to R.string.perm_transmit_ir,
            "com.android.launcher.permission.INSTALL_SHORTCUT" to R.string.perm_install_shortcut,
            "com.google.android.c2dm.permission.RECEIVE" to R.string.perm_push_messages,
            "com.android.vending.BILLING" to R.string.perm_billing,
            "com.google.android.gms.permission.AD_ID" to R.string.perm_ad_id,
            "android.permission.ACCESS_ADSERVICES_AD_ID" to R.string.perm_ad_id,
            "android.permission.ACCESS_ADSERVICES_ATTRIBUTION" to R.string.perm_ad_attribution,
            "android.permission.ACCESS_ADSERVICES_TOPICS" to R.string.perm_ad_topics,
            "com.google.android.finsky.permission.BIND_GET_INSTALL_REFERRER_SERVICE" to R.string.perm_install_referrer,
        )
    }
}

internal val SpecialAccessType.label: Int
    @StringRes get() = when (this) {
        SpecialAccessType.ACCESSIBILITY -> R.string.special_accessibility
        SpecialAccessType.NOTIFICATION_LISTENER -> R.string.special_notification_listener
        SpecialAccessType.DEVICE_ADMIN -> R.string.special_device_admin
        SpecialAccessType.INPUT_METHOD -> R.string.special_input_method
        SpecialAccessType.OVERLAY -> R.string.special_overlay
        SpecialAccessType.ALL_FILES -> R.string.special_all_files
        SpecialAccessType.USAGE_ACCESS -> R.string.special_usage_access
        SpecialAccessType.INSTALL_UNKNOWN_APPS -> R.string.special_install_unknown_apps
        SpecialAccessType.WRITE_SETTINGS -> R.string.special_write_settings
        SpecialAccessType.DEFAULT_SMS -> R.string.special_default_sms
        SpecialAccessType.DEFAULT_DIALER -> R.string.special_default_dialer
        SpecialAccessType.DEFAULT_BROWSER -> R.string.special_default_browser
        SpecialAccessType.DEFAULT_HOME -> R.string.special_default_home
    }

internal val RuleId.title: Int
    @StringRes get() = when (this) {
        RuleId.R01 -> R.string.rule_r01
        RuleId.R02 -> R.string.rule_r02
        RuleId.R03 -> R.string.rule_r03
        RuleId.R04 -> R.string.rule_r04
        RuleId.R05 -> R.string.rule_r05
        RuleId.R06 -> R.string.rule_r06
        RuleId.R07 -> R.string.rule_r07
        RuleId.R08 -> R.string.rule_r08
        RuleId.R09 -> R.string.rule_r09
        RuleId.R10 -> R.string.rule_r10
        RuleId.R11 -> R.string.rule_r11
        RuleId.R12 -> R.string.rule_r12
        RuleId.R13 -> R.string.rule_r13
        RuleId.R14 -> R.string.rule_r14
        RuleId.R15 -> R.string.rule_r15
        RuleId.R16 -> R.string.rule_r16
        RuleId.R17 -> R.string.rule_r17
        RuleId.R18 -> R.string.rule_r18
        RuleId.R19 -> R.string.rule_r19
        RuleId.R20 -> R.string.rule_r20
        RuleId.R21 -> R.string.rule_r21
    }

/** 每条规则的"这是什么意思"。新加一条规则时这里不写就编译不过。 */
internal val RuleId.meaning: Int
    @StringRes get() = when (this) {
        RuleId.R01 -> R.string.rule_r01_meaning
        RuleId.R02 -> R.string.rule_r02_meaning
        RuleId.R03 -> R.string.rule_r03_meaning
        RuleId.R04 -> R.string.rule_r04_meaning
        RuleId.R05 -> R.string.rule_r05_meaning
        RuleId.R06 -> R.string.rule_r06_meaning
        RuleId.R07 -> R.string.rule_r07_meaning
        RuleId.R08 -> R.string.rule_r08_meaning
        RuleId.R09 -> R.string.rule_r09_meaning
        RuleId.R10 -> R.string.rule_r10_meaning
        RuleId.R11 -> R.string.rule_r11_meaning
        RuleId.R12 -> R.string.rule_r12_meaning
        RuleId.R13 -> R.string.rule_r13_meaning
        RuleId.R14 -> R.string.rule_r14_meaning
        RuleId.R15 -> R.string.rule_r15_meaning
        RuleId.R16 -> R.string.rule_r16_meaning
        RuleId.R17 -> R.string.rule_r17_meaning
        RuleId.R18 -> R.string.rule_r18_meaning
        RuleId.R19 -> R.string.rule_r19_meaning
        RuleId.R20 -> R.string.rule_r20_meaning
        RuleId.R21 -> R.string.rule_r21_meaning
    }

/** 每条规则的"你可以怎么做"。 */
internal val RuleId.action: Int
    @StringRes get() = when (this) {
        RuleId.R01 -> R.string.rule_r01_action
        RuleId.R02 -> R.string.rule_r02_action
        RuleId.R03 -> R.string.rule_r03_action
        RuleId.R04 -> R.string.rule_r04_action
        RuleId.R05 -> R.string.rule_r05_action
        RuleId.R06 -> R.string.rule_r06_action
        RuleId.R07 -> R.string.rule_r07_action
        RuleId.R08 -> R.string.rule_r08_action
        RuleId.R09 -> R.string.rule_r09_action
        RuleId.R10 -> R.string.rule_r10_action
        RuleId.R11 -> R.string.rule_r11_action
        RuleId.R12 -> R.string.rule_r12_action
        RuleId.R13 -> R.string.rule_r13_action
        RuleId.R14 -> R.string.rule_r14_action
        RuleId.R15 -> R.string.rule_r15_action
        RuleId.R16 -> R.string.rule_r16_action
        RuleId.R17 -> R.string.rule_r17_action
        RuleId.R18 -> R.string.rule_r18_action
        RuleId.R19 -> R.string.rule_r19_action
        RuleId.R20 -> R.string.rule_r20_action
        RuleId.R21 -> R.string.rule_r21_action
    }

/** 四个级别各是什么意思。 */
internal val Severity.note: Int
    @StringRes get() = when (this) {
        Severity.HIGH -> R.string.severity_high_note
        Severity.MEDIUM -> R.string.severity_medium_note
        Severity.LOW -> R.string.severity_low_note
        Severity.INFO -> R.string.severity_info_note
    }
