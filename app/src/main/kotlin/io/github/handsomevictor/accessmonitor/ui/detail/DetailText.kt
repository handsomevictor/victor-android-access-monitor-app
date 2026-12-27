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
import io.github.handsomevictor.accessmonitor.core.detail.PermissionLine
import io.github.handsomevictor.accessmonitor.core.detail.PermissionSections
import io.github.handsomevictor.accessmonitor.core.format.ByteFormat
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.ui.charts.ChartText
import io.github.handsomevictor.accessmonitor.ui.apps.label
import java.text.DateFormat
import java.util.Date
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
    private val dateTime: DateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale)

    /** 时长和几点几分的写法和图表里用同一套，图上和图外的字对得上。 */
    private val chart: ChartText = ChartText(resources)

    /** 日期加时间，按当前语言和时区写，例如 "Jun 15, 2026, 10:00 AM"。 */
    fun time(millis: Long): String = dateTime.format(Date(millis))

    /** 几点几分。 */
    fun clock(millis: Long): String = chart.clock(millis)

    private fun text(@StringRes id: Int, vararg args: Any): String = resources.getString(id, *args)

    /** 带天数的句子: 按 [count] 选单复数。 */
    private fun days(@PluralsRes id: Int, count: Int, vararg args: Any): String = resources.getQuantityString(id, count, *args)

    private fun bytes(value: Long): String = ByteFormat.format(value).toString()

    /** 权限的名称。归了类的权限有通俗的名称；别的用它的短名字（系统自带的去掉 `android.permission.`）。 */
    fun permission(name: String): String = PERMISSION_LABELS[name]?.let(resources::getString) ?: PermissionSections.shortName(name)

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

    /** 敏感操作的名称: 有对应权限的用那个权限的名称，没有的写成"类别 · 操作的短名字"。 */
    fun op(op: String): String {
        PERMISSION_BY_OP[op]?.let { return permission(it) }
        val short = op.removePrefix("android:")
        val category = OpCatalog.categoryOf(op) ?: return short
        return text(R.string.detail_op_label, resources.getString(category.label), short)
    }

    fun special(type: SpecialAccessType): String = resources.getString(type.label)

    fun rule(rule: RuleId): String = resources.getString(rule.title)

    fun reason(reason: Reading.Reason): String = resources.getString(
        when (reason) {
            Reading.Reason.NOT_GRANTED -> R.string.diag_reason_not_granted
            Reading.Reason.FAILED -> R.string.diag_reason_failed
            Reading.Reason.UNSUPPORTED -> R.string.diag_reason_unsupported
        },
    )

    /** 安装来源。系统没有记录时写明，不留空；预装的应用没有记录是正常的，也写明。 */
    fun installer(packageName: String?, isSystem: Boolean): String =
        packageName ?: text(if (isSystem) R.string.detail_installer_system else R.string.detail_installer_unknown)

    /**
     * 一项权限的状态，一行一件事: 授予情况，然后是访问记录。
     *
     * @param accessReadable 访问记录读不读得到。读不到时不写"没有访问记录"（那是不知道，不是没有；页面上另有一句说明）。
     */
    fun permissionStatus(line: PermissionLine, accessReadable: Boolean): String {
        val lines = ArrayList<String>()
        val since = line.deniedSince
        lines += when {
            line.foregroundOnly -> text(R.string.detail_granted_foreground)
            line.granted -> text(R.string.detail_granted)
            since != null -> text(R.string.detail_denied_since, time(since))
            else -> text(R.string.detail_denied)
        }
        if (line.op != null) {
            val access = line.access
            val records = if (access == null) emptyList() else accessLines(access)
            when {
                records.isNotEmpty() -> lines += records
                accessReadable -> lines += text(R.string.detail_access_none)
            }
        }
        return lines.joinToString("\n")
    }

    /** 一条访问记录里有什么，一行一件事。什么时间都没有时是空的。 */
    fun accessLines(access: OpAccess): List<String> = buildList {
        if (access.running) add(text(R.string.detail_access_running))
        access.lastAccessForeground?.let { add(text(R.string.detail_access_foreground, time(it))) }
        access.lastAccessBackground?.let { add(text(R.string.detail_access_background, time(it))) }
        access.lastReject?.let { add(text(R.string.detail_access_reject, time(it))) }
    }

    /** 写在"没有对应权限的访问"那几行的第一行。 */
    fun accessOnly(): String = text(R.string.detail_access_only)

    /** 一条依据写成一句话。 */
    fun evidence(evidence: Evidence): String = when (evidence) {
        is Evidence.KnownCollector -> text(R.string.evidence_known_collector, evidence.what, evidence.basis)
        Evidence.NoLauncherIcon -> text(R.string.evidence_no_launcher)
        is Evidence.GrantedPermission -> {
            val seen = evidence.grantedSeenAt
            if (seen == null) {
                text(R.string.evidence_granted, permission(evidence.permission))
            } else {
                text(R.string.evidence_granted_seen, permission(evidence.permission), time(seen))
            }
        }
        is Evidence.DeniedPermission -> text(R.string.evidence_denied, permission(evidence.permission), time(evidence.deniedSince))
        is Evidence.Access -> text(
            if (evidence.background) R.string.evidence_access_background else R.string.evidence_access_foreground,
            op(evidence.op),
            time(evidence.time),
        )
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
                days(R.plurals.evidence_not_used_since, evidence.windowDays, evidence.windowDays, time(last))
            }
        }
        is Evidence.SignatureChange -> text(R.string.evidence_signature, digests(evidence.old), digests(evidence.new), time(evidence.seenAt))
        is Evidence.Installer -> {
            val by = evidence.packageName
            if (by == null) text(R.string.evidence_installer_unknown) else text(R.string.evidence_installer, by)
        }
        is Evidence.PersistentSystemUid -> text(R.string.evidence_persistent_uid, evidence.sharedUserId)
    }

    /** 签名摘要太长，句子里只写每个的前 [DIGEST_PREFIX] 位。完整的在"技术信息"里。动态页写签名变化时也用它。 */
    fun digests(values: Set<String>): String =
        values.sorted().joinToString(", ") { if (it.length > DIGEST_PREFIX) it.take(DIGEST_PREFIX) + "…" else it }

    companion object {
        const val DIGEST_PREFIX: Int = 12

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
