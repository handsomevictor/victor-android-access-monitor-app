package io.github.handsomevictor.accessmonitor.ui.feed

import io.github.handsomevictor.accessmonitor.core.feed.FeedChange
import io.github.handsomevictor.accessmonitor.core.feed.FeedKind
import io.github.handsomevictor.accessmonitor.core.feed.FeedVersion
import io.github.handsomevictor.accessmonitor.core.feed.InfoDetail
import io.github.handsomevictor.accessmonitor.core.feed.PermissionShift
import io.github.handsomevictor.accessmonitor.core.feed.SignatureShift
import io.github.handsomevictor.accessmonitor.core.model.DataCategory
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType

/** 测试和截图用的例子。名字、版本和签名都是编的。 */
internal object FeedSamples {

    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR
    private const val P = "android.permission."

    /** 测试里的"现在": 第 20619 天的中午（UTC）。 */
    const val NOW: Long = 1_781_524_800_000L

    /** [NOW] 是哪一天。 */
    const val TODAY: Long = NOW / DAY

    private const val MAPS = "com.example.maps"
    private const val CHAT = "com.example.chat"
    private const val NOTES = "com.example.notes"
    private const val OLD = "com.example.old"
    private const val SERVICE = "com.example.service"

    private val oldSigner = setOf("3f9a1c0be2d4" + "0".repeat(52))
    private val newSigner = setOf("b71e55a09c3d" + "1".repeat(52))

    fun row(
        id: Long,
        name: String,
        packageName: String,
        change: FeedChange,
        time: Long,
        installed: Boolean = true,
        severity: Severity? = null,
        installerLabel: String? = null,
    ) = FeedRowUi(id, time, packageName, name, versionCode = 1, installed = installed, change = change, severity = severity, installerLabel = installerLabel)

    /** 今天: 更新、一批新权限、换了签名（标"高"）、新安装。 */
    val today = FeedDayUi(
        TODAY,
        listOf(
            row(40, "Example Maps", MAPS, FeedChange.Updated(FeedVersion("4.1", 410), FeedVersion("4.2", 420)), NOW - 1 * HOUR),
            row(
                39, "Example Maps", MAPS,
                FeedChange.Permissions(PermissionShift.REQUESTED_GRANTED, listOf(P + "ACCESS_BACKGROUND_LOCATION", P + "BLUETOOTH_SCAN", P + "FOREGROUND_SERVICE", P + "INTERNET", P + "POST_NOTIFICATIONS", P + "WAKE_LOCK")),
                NOW - 1 * HOUR,
            ),
            row(38, "Example Chat", CHAT, FeedChange.Signature(SignatureShift.REPLACED, oldSigner, newSigner), NOW - 4 * HOUR, severity = Severity.HIGH),
            row(37, "示例笔记", NOTES, FeedChange.Installed(FeedVersion("2.0.1", 201)), NOW - 7 * HOUR),
        ),
    )

    /** 昨天: 特殊权限（新开启的无障碍带着对应那条提示的级别"中"）、首次后台访问、撤销权限、卸载。 */
    val yesterday = FeedDayUi(
        TODAY - 1,
        listOf(
            row(30, "Example Chat", CHAT, FeedChange.Special(SpecialAccessType.ACCESSIBILITY, enabled = true), NOW - 20 * HOUR, severity = Severity.MEDIUM),
            row(29, "Example Maps", MAPS, FeedChange.BackgroundAccess(DataCategory.LOCATION, "android:fine_location", NOW - 22 * HOUR), NOW - 21 * HOUR),
            row(28, "Example Chat", CHAT, FeedChange.Permissions(PermissionShift.REVOKED, listOf(P + "RECORD_AUDIO")), NOW - 27 * HOUR),
            row(27, "Example Old", OLD, FeedChange.Removed, NOW - 27 * HOUR, installed = false),
        ),
    )

    /** 五天前: 其余的每一种写法，包括一个已经卸载的 App 更早的记录（带"已卸载"的标签）和一个没有名称的 App。 */
    val earlier = FeedDayUi(
        TODAY - 5,
        listOf(
            row(20, "Example Old", OLD, FeedChange.Permissions(PermissionShift.GRANTED, listOf(P + "READ_CONTACTS")), NOW - 5 * DAY, installed = false),
            row(19, "Example Maps", MAPS, FeedChange.Info(listOf(InfoDetail.Renamed("Example Map", "Example Maps"), InfoDetail.Launcher(false))), NOW - 5 * DAY),
            row(
                18, SERVICE, SERVICE, FeedChange.Info(listOf(InfoDetail.Installer("com.example.store"), InfoDetail.Other)), NOW - 5 * DAY,
                installerLabel = "Example Store",
            ),
            row(17, SERVICE, SERVICE, FeedChange.Info(listOf(InfoDetail.Launcher(true), InfoDetail.Installer(null))), NOW - 5 * DAY - HOUR),
            row(16, "Example Chat", CHAT, FeedChange.Signature(SignatureShift.PARTIAL, oldSigner, oldSigner + newSigner), NOW - 5 * DAY - HOUR),
            row(15, "Example Chat", CHAT, FeedChange.Signature(SignatureShift.FIRST_READ, emptySet(), oldSigner), NOW - 5 * DAY - 2 * HOUR),
            row(14, "示例笔记", NOTES, FeedChange.Signature(SignatureShift.UNREAD, oldSigner, emptySet()), NOW - 5 * DAY - 2 * HOUR),
            row(13, "示例笔记", NOTES, FeedChange.Permissions(PermissionShift.REQUESTED, listOf(P + "CAMERA")), NOW - 5 * DAY - 3 * HOUR),
            row(12, "示例笔记", NOTES, FeedChange.Permissions(PermissionShift.DROPPED, listOf(P + "READ_EXTERNAL_STORAGE")), NOW - 5 * DAY - 3 * HOUR),
            row(11, "示例笔记", NOTES, FeedChange.Permissions(PermissionShift.OTHER, listOf(P + "READ_PHONE_STATE")), NOW - 5 * DAY - 3 * HOUR),
            row(10, "Example Chat", CHAT, FeedChange.Special(SpecialAccessType.DEVICE_ADMIN, enabled = false), NOW - 5 * DAY - 4 * HOUR),
            row(9, "Example Maps", MAPS, FeedChange.Updated(FeedVersion("4.1", 410), FeedVersion("4.1", 410)), NOW - 5 * DAY - 5 * HOUR),
            row(8, "Example Maps", MAPS, FeedChange.Updated(FeedVersion("4.1", 409), FeedVersion("4.1", 410)), NOW - 5 * DAY - 6 * HOUR),
            row(7, "Example Chat", CHAT, FeedChange.Signature(SignatureShift.REPLACED, oldSigner, newSigner), NOW - 5 * DAY - 7 * HOUR, severity = Severity.INFO),
        ),
    )

    val days: List<FeedDayUi> = listOf(today, yesterday, earlier)

    val apps: List<FeedAppUi> = listOf(
        FeedAppUi(SERVICE, SERVICE, installed = true),
        FeedAppUi(CHAT, "Example Chat", installed = true),
        FeedAppUi(MAPS, "Example Maps", installed = true),
        FeedAppUi(OLD, "Example Old", installed = false),
        FeedAppUi(NOTES, "示例笔记", installed = true),
    )

    fun state(
        days: List<FeedDayUi> = this.days,
        loading: Boolean = false,
        everRefreshed: Boolean = true,
        hasRecords: Boolean = days.isNotEmpty(),
        kinds: Set<FeedKind> = emptySet(),
        app: FeedAppUi? = null,
        truncated: Boolean = false,
        unreadable: Reading.Reason? = null,
        appsLastOk: Long? = null,
        refreshing: Boolean = false,
        refreshFailed: Boolean = false,
    ) = FeedUiState(
        loading = loading,
        everRefreshed = everRefreshed,
        hasRecords = hasRecords,
        days = days,
        today = TODAY,
        kinds = kinds,
        app = app,
        apps = apps,
        truncated = truncated,
        unreadable = unreadable,
        appsLastOk = appsLastOk,
        refreshing = refreshing,
        refreshFailed = refreshFailed,
    )
}
