package io.github.handsomevictor.accessmonitor.ui.settings

import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.repo.TrustedRule
import io.github.handsomevictor.accessmonitor.data.settings.UserSettings

/** 设置页测试和截图共用的样例。包名和名称都是编的。 */
internal object SettingsSamples {

    /** 一项有、两项没有: 两种样子都看得到。 */
    val grants = Grants(appOpsStats = false, usageAccess = true, notifications = false)

    val loaded = SettingsUiState(
        settings = UserSettings(),
        grants = grants,
        storageBytes = 1_572_864,
        trustCount = 3,
        language = AppLanguage.SYSTEM,
        networkAllowed = true,
    )

    /** 有应用内更新的版本（正式版）: 设置页多一行"更新"，"联网"那一组也多说一种时候。 */
    val withUpdates = loaded.copy(update = UpdateRow(current = "0.1.0", available = null))

    /** 什么都还没读出来。 */
    val loading = SettingsUiState()

    private fun app(name: String, label: String) = AppRecord(
        name, 10_001, label, 3, "1.2", isSystem = false, hasLauncher = true, installer = null,
        signingSha256 = setOf("aa11"), targetSdk = 35, firstInstall = 1, lastUpdate = 1,
    )

    const val CHAT = "com.example.chat"
    const val MAPS = "com.example.maps"

    /** 本 App 已经没有记录的包（卸载很久了），变化记录里也找不到它的名称。 */
    const val GONE = "com.example.gone"

    /** 已经卸载、记录清掉了，但变化记录里还留着卸载前的名称。 */
    const val OLD = "com.example.old"

    /** 刚卸载不久，记录还在: 详情页还打得开。 */
    const val RECENT = "com.example.recent"

    val trusted: List<TrustedRule> = listOf(
        TrustedRule(CHAT, RuleId.R01, since = 1, app = app(CHAT, "Chat")),
        TrustedRule(CHAT, RuleId.R17, since = 2, app = app(CHAT, "Chat")),
        TrustedRule(GONE, RuleId.R17, since = 3, app = null, removed = true),
        TrustedRule(MAPS, RuleId.R15, since = 4, app = app(MAPS, "Maps")),
        TrustedRule(OLD, RuleId.R01, since = 5, app = app(OLD, "Old Notes"), removed = true, recorded = false),
        TrustedRule(RECENT, RuleId.R15, since = 6, app = app(RECENT, "Recent Game"), removed = true),
    )
}
