package io.github.handsomevictor.accessmonitor.data.notify

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first

/**
 * 通知自己要记的东西: 哪几条提示已经通知过（`SnapshotNotice` 给的记号）。
 *
 * 提示可能因为某次数据读不到而消失、下次又原样出现；不记下来的话，同一件事会通知两遍。
 * 和用户的设置（`SettingsStore`）分开放: 这不是用户选的设置项，清除全部数据时要一起清掉。
 */
interface NoticeStore {

    suspend fun notified(): Set<String>
    suspend fun setNotified(keys: Set<String>)

    /** 全部忘掉。 */
    suspend fun clear()
}

/**
 * 存在 DataStore 里（App 自己的文件目录下的一个小文件）。
 * 这个文件不进系统备份和换机迁移（清单里 `allowBackup` 关着，提取规则里也全部排除）。
 *
 * 同一个文件在一个进程里只能有一个实例，由 `AppContainer` 建一次。
 */
class DataStoreNoticeStore(
    context: Context,
    name: String = FILE_NAME,
    scope: CoroutineScope? = null,
) : NoticeStore {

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

    override suspend fun notified(): Set<String> = data.first()[NOTIFIED].orEmpty()

    override suspend fun setNotified(keys: Set<String>) {
        val _ = store.edit { it[NOTIFIED] = keys }
    }

    override suspend fun clear() {
        val _ = store.edit { it.clear() }
    }

    companion object {
        const val FILE_NAME: String = "notices"
        private val NOTIFIED = stringSetPreferencesKey("notified")
    }
}

/** 只在内存里的假实现，给测试和预览用。 */
class InMemoryNoticeStore(private var keys: Set<String> = emptySet()) : NoticeStore {

    override suspend fun notified(): Set<String> = keys

    override suspend fun setNotified(keys: Set<String>) {
        this.keys = keys
    }

    override suspend fun clear() {
        keys = emptySet()
    }
}
