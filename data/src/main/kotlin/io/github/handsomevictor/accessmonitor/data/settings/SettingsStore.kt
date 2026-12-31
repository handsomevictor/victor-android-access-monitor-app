package io.github.handsomevictor.accessmonitor.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import io.github.handsomevictor.accessmonitor.core.notify.NoticeKind
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** 外观: 跟随系统、总是浅色、总是深色。 */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** 用户的全部设置。每一项的默认值就是这里写的。 */
data class UserSettings(
    /** 首次引导走完或跳过了没有。 */
    val onboardingDone: Boolean = false,

    /** 定时快照（每 6 小时一次）开不开。关掉以后只在打开 App 时刷新。 */
    val snapshotEnabled: Boolean = true,

    /** 历史记录保留多久。 */
    val retention: RetentionPeriod = RetentionPeriod.DEFAULT,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,

    /** 用不用系统的动态取色（跟着壁纸变）。 */
    val dynamicColor: Boolean = true,

    /** 打开 App 时自动检查更新（最多每 24 小时一次）。关掉以后只在用户点"检查更新"时才检查。 */
    val autoUpdateCheck: Boolean = true,

    /** 定时快照发现值得马上知道的变化时发不发通知。系统里没允许通知时，开着也发不出去。 */
    val notificationsEnabled: Boolean = true,

    /** 哪几种情况发通知。默认全开: 能选的就是 docs/SPEC.md 的"通知"列出的那几种。 */
    val noticeKinds: Set<NoticeKind> = NoticeKind.entries.toSet(),
)

/**
 * 用户的设置。和监控数据分开存: 清除监控数据不会动它。
 *
 * 这里只管存和取。设置改了以后要做的事（比如取消定时任务）由调用方做。
 */
interface SettingsStore {

    val settings: Flow<UserSettings>

    /** 改一项或几项: 在现有设置的基础上改。 */
    suspend fun update(change: (UserSettings) -> UserSettings)
}

/**
 * 存在 DataStore 里（App 自己的文件目录下的一个小文件）。读写都在 DataStore 自己的后台线程上。
 *
 * 同一个文件在一个进程里只能有一个实例，由 `AppContainer` 建一次。
 *
 * @param scope 读写用的协程范围。不传就用 DataStore 默认的（IO 线程，跟着进程走）。
 */
class DataStoreSettings(context: Context, name: String = FILE_NAME, scope: CoroutineScope? = null) : SettingsStore {

    private val appContext = context.applicationContext

    // 文件坏了（内容读不懂）: 换成一份空的，之后照常读写。设置丢了可以重设，不能让 App 打不开。
    private val onCorruption = ReplaceFileCorruptionHandler<Preferences> { emptyPreferences() }

    private val store: DataStore<Preferences> = if (scope == null) {
        PreferenceDataStoreFactory.create(corruptionHandler = onCorruption, produceFile = { appContext.preferencesDataStoreFile(name) })
    } else {
        PreferenceDataStoreFactory.create(
            corruptionHandler = onCorruption,
            scope = scope,
            produceFile = { appContext.preferencesDataStoreFile(name) },
        )
    }

    override val settings: Flow<UserSettings> = store.data
        // 文件读不出来（比如存储出了问题）: 当成什么都没设过，不让界面崩。
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map(::read)
        .distinctUntilChanged()

    override suspend fun update(change: (UserSettings) -> UserSettings) {
        val _ = store.edit { stored -> write(stored, change(read(stored))) }
    }

    private fun read(stored: Preferences): UserSettings {
        val defaults = UserSettings()
        return UserSettings(
            onboardingDone = stored[ONBOARDING_DONE] ?: defaults.onboardingDone,
            snapshotEnabled = stored[SNAPSHOT_ENABLED] ?: defaults.snapshotEnabled,
            // 存的是名字。读不懂的名字（比如以后的版本删掉了某个选项）当成没设过。
            retention = RetentionPeriod.entries.firstOrNull { it.name == stored[RETENTION] } ?: defaults.retention,
            themeMode = ThemeMode.entries.firstOrNull { it.name == stored[THEME_MODE] } ?: defaults.themeMode,
            dynamicColor = stored[DYNAMIC_COLOR] ?: defaults.dynamicColor,
            autoUpdateCheck = stored[AUTO_UPDATE_CHECK] ?: defaults.autoUpdateCheck,
            notificationsEnabled = stored[NOTIFICATIONS_ENABLED] ?: defaults.notificationsEnabled,
            // 存的是关掉的那几种: 以后的版本新增一种时，它默认是开着的。读不懂的名字不管。
            noticeKinds = stored[NOTICE_KINDS_OFF].orEmpty().let { off -> NoticeKind.entries.filterTo(LinkedHashSet()) { it.name !in off } },
        )
    }

    private fun write(stored: androidx.datastore.preferences.core.MutablePreferences, value: UserSettings) {
        stored[ONBOARDING_DONE] = value.onboardingDone
        stored[SNAPSHOT_ENABLED] = value.snapshotEnabled
        stored[RETENTION] = value.retention.name
        stored[THEME_MODE] = value.themeMode.name
        stored[DYNAMIC_COLOR] = value.dynamicColor
        stored[AUTO_UPDATE_CHECK] = value.autoUpdateCheck
        stored[NOTIFICATIONS_ENABLED] = value.notificationsEnabled
        stored[NOTICE_KINDS_OFF] = NoticeKind.entries.filter { it !in value.noticeKinds }.mapTo(LinkedHashSet()) { it.name }
    }

    companion object {
        const val FILE_NAME: String = "settings"
        private val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        private val SNAPSHOT_ENABLED = booleanPreferencesKey("snapshot_enabled")
        private val RETENTION = stringPreferencesKey("retention")
        private val THEME_MODE = stringPreferencesKey("theme_mode")
        private val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        private val AUTO_UPDATE_CHECK = booleanPreferencesKey("auto_update_check")
        private val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        private val NOTICE_KINDS_OFF = stringSetPreferencesKey("notice_kinds_off")
    }
}

/** 只在内存里的假实现，给测试和预览用。 */
class InMemorySettings(initial: UserSettings = UserSettings()) : SettingsStore {

    private val state = MutableStateFlow(initial)

    override val settings: Flow<UserSettings> = state

    override suspend fun update(change: (UserSettings) -> UserSettings) = state.update(change)
}
