package io.github.handsomevictor.accessmonitor.data.update

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first

/**
 * 应用内更新自己要记的东西: 上一次检查更新的时间。
 *
 * 和用户的设置（`SettingsStore`）分开放: 这是更新器自己的状态，不是用户选的设置项。
 */
interface UpdateStore {

    /** 上一次检查更新的时间（毫秒）。没查过是 0。 */
    suspend fun lastCheckMs(): Long
    suspend fun setLastCheckMs(timeMs: Long)
}

/**
 * 存在 DataStore 里（App 自己的文件目录下的一个小文件）。
 * 这个文件不进系统备份和换机迁移（清单里 `allowBackup` 关着，提取规则里也全部排除）。
 *
 * 同一个文件在一个进程里只能有一个实例，由 `AppContainer` 建一次。
 */
class DataStoreUpdateStore(
    context: Context,
    name: String = FILE_NAME,
    scope: CoroutineScope? = null,
) : UpdateStore {

    private val appContext = context.applicationContext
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

    private val data: Flow<Preferences> = store.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }

    override suspend fun lastCheckMs(): Long = data.first()[LAST_CHECK] ?: 0L

    override suspend fun setLastCheckMs(timeMs: Long) {
        val _ = store.edit { it[LAST_CHECK] = timeMs }
    }

    companion object {
        const val FILE_NAME: String = "update"
        private val LAST_CHECK = longPreferencesKey("last_check_ms")
    }
}

/** 只在内存里的假实现，给测试和预览用。 */
class InMemoryUpdateStore(private var lastCheck: Long = 0L) : UpdateStore {

    override suspend fun lastCheckMs(): Long = lastCheck

    override suspend fun setLastCheckMs(timeMs: Long) {
        lastCheck = timeMs
    }
}
