package io.github.handsomevictor.accessmonitor.ui.detail

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.detail.DetailSummary
import io.github.handsomevictor.accessmonitor.core.detail.PermissionSections
import io.github.handsomevictor.accessmonitor.core.model.AppComponents
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.Evidence
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpMode
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Protection
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType

/** 测试和截图用的例子。名字、时间和数字都是编的。 */
internal object DetailSamples {

    const val HOUR: Long = 3_600_000L
    const val DAY: Long = 24 * HOUR

    /** 2026-06-15 12:00 UTC。 */
    const val NOW: Long = 1_781_524_800_000L

    const val PACKAGE: String = "com.example.chat"
    private const val P = "android.permission."

    val app = AppRecord(
        packageName = PACKAGE,
        uid = 10_234,
        label = "Example Chat",
        versionCode = 4_120,
        versionName = "4.12.0",
        isSystem = false,
        hasLauncher = true,
        installer = "com.example.store",
        signingSha256 = setOf("0f1e2d3c4b5a69788796a5b4c3d2e1f00f1e2d3c4b5a69788796a5b4c3d2e1f0"),
        targetSdk = 36,
        firstInstall = NOW - 400 * DAY,
        lastUpdate = NOW - 9 * DAY,
    )

    val findings = listOf(
        FindingUi(
            rule = RuleId.R19,
            severity = Severity.HIGH,
            downgraded = false,
            evidence = listOf(
                Evidence.DeniedPermission(P + "CAMERA", NOW - 20 * DAY),
                Evidence.Access(OpCatalog.CAMERA, NOW - 3 * HOUR, background = true),
            ),
            firstSeen = NOW - 2 * HOUR,
            trusted = false,
        ),
        FindingUi(
            rule = RuleId.R03,
            severity = Severity.MEDIUM,
            downgraded = false,
            evidence = listOf(Evidence.Access(OpCatalog.FINE_LOCATION, NOW - 5 * HOUR, background = true)),
            firstSeen = NOW - 4 * HOUR,
            trusted = false,
        ),
        FindingUi(
            rule = RuleId.R15,
            severity = Severity.LOW,
            downgraded = false,
            evidence = listOf(Evidence.GrantedPermission(P + "QUERY_ALL_PACKAGES", null)),
            firstSeen = NOW - 30 * DAY,
            trusted = true,
        ),
    )

    private fun dangerous(granted: Boolean) = PermissionState(granted, Protection.DANGEROUS)

    val permissionStates: Map<String, PermissionState> = mapOf(
        P + "ACCESS_FINE_LOCATION" to dangerous(true),
        P + "ACCESS_COARSE_LOCATION" to dangerous(true),
        P + "ACCESS_BACKGROUND_LOCATION" to dangerous(false),
        P + "CAMERA" to dangerous(false),
        P + "RECORD_AUDIO" to dangerous(true),
        P + "READ_CONTACTS" to dangerous(true),
        P + "POST_NOTIFICATIONS" to dangerous(true),
        P + "INTERNET" to PermissionState(true, Protection.NORMAL),
        P + "QUERY_ALL_PACKAGES" to PermissionState(true, Protection.NORMAL),
        P + "VIBRATE" to PermissionState(true, Protection.NORMAL),
        "com.example.chat.permission.INTERNAL" to PermissionState(true, Protection.SIGNATURE),
    )

    val ops: Map<String, OpAccess> = mapOf(
        OpCatalog.FINE_LOCATION to OpAccess(OpMode.FOREGROUND, lastAccessForeground = NOW - 26 * HOUR, lastAccessBackground = NOW - 5 * HOUR),
        OpCatalog.CAMERA to OpAccess(OpMode.IGNORED, lastAccessBackground = NOW - 3 * HOUR, lastReject = NOW - 50 * HOUR),
        OpCatalog.RECORD_AUDIO to OpAccess(OpMode.ALLOWED, lastAccessForeground = NOW - 2 * DAY),
        OpCatalog.READ_CLIPBOARD to OpAccess(OpMode.ALLOWED, lastAccessForeground = NOW - 6 * HOUR),
    )

    val deniedSince: Map<String, Long> = mapOf(P + "CAMERA" to NOW - 20 * DAY)

    val components = AppComponents(
        services = listOf("com.example.chat.push.PushService", "com.example.chat.sync.SyncService"),
        bootReceivers = listOf("com.example.chat.boot.BootReceiver"),
    )

    fun state(
        app: AppRecord? = this.app,
        findings: List<FindingUi> = this.findings,
        ops: Map<String, OpAccess>? = this.ops,
        permissions: Map<String, PermissionState> = permissionStates,
        special: List<SpecialAccessType> = listOf(SpecialAccessType.NOTIFICATION_LISTENER, SpecialAccessType.OVERLAY),
        specialUnreadable: List<SpecialUnreadableUi> = emptyList(),
        accessUnreadable: io.github.handsomevictor.accessmonitor.core.model.Reading.Reason? = null,
        components: ComponentsUi = ComponentsUi.Loaded(this.components),
        removedAt: Long? = null,
    ) = AppDetailUiState(
        packageName = app?.packageName ?: PACKAGE,
        loading = false,
        app = app,
        firstSeen = NOW - 60 * DAY,
        removedAt = removedAt,
        // 和 ViewModel 里一样的算法。
        summary = DetailSummary.build(
            alerts = findings.map { DetailSummary.Alert(it.rule, it.severity, it.trusted) },
            sections = PermissionSections.build(permissions, ops, deniedSince),
            special = special,
        ),
        findings = findings,
        permissions = PermissionSections.build(permissions, ops, deniedSince),
        special = special,
        specialUnreadable = specialUnreadable,
        accessUnreadable = accessUnreadable,
        components = components,
    )
}
