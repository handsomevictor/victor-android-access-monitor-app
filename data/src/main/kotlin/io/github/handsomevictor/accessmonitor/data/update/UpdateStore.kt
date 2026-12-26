package io.github.handsomevictor.accessmonitor.data.update

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import io.github.handsomevictor.accessmonitor.core.update.TokenRules
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * 应用内更新自己要记的两样东西: 加密后的 token，和上一次检查更新的时间。
 *
 * 和用户的设置（`SettingsStore`）分开放: 设置以后会有导出功能，token 不能跟着出去。
 */
interface UpdateStore {

    /** 存没存 token。界面只显示"已设置"，不显示 token 本身。 */
    val hasToken: Flow<Boolean>

    /**
     * 保存用户粘贴的 token。内容不合规矩（见 [TokenRules]）或者加密不了时不保存，返回 false。
     */
    suspend fun saveToken(input: String): Boolean

    /** 删掉 token，连同加密它的密钥。 */
    suspend fun clearToken()

    /** 解密后的 token。没存、解不开都返回 null。**只给更新器的网络层用**，不要显示、不要写日志、不要存到别处。 */
    suspend fun token(): String?

    /** 上一次检查更新的时间（毫秒）。没查过是 0。 */
    suspend fun lastCheckMs(): Long
    suspend fun setLastCheckMs(timeMs: Long)
}

/**
 * 存在 DataStore 里（App 自己的文件目录下的一个小文件）。文件里只有密文。
 * 这个文件不进系统备份和换机迁移（清单里 `allowBackup` 关着，提取规则里也全部排除）。
 *
 * 同一个文件在一个进程里只能有一个实例，由 `AppContainer` 建一次。
 */
class DataStoreUpdateStore(
    context: Context,
    private val cipher: TokenCipher,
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

    override val hasToken: Flow<Boolean> = data.map { it[TOKEN] != null }.distinctUntilChanged()

    override suspend fun saveToken(input: String): Boolean {
        val token = TokenRules.clean(input) ?: return false
        val sealed = cipher.encrypt(token.toByteArray(Charsets.US_ASCII)) ?: return false
        val _ = store.edit { it[TOKEN] = sealed }
        return true
    }

    override suspend fun clearToken() {
        val _ = store.edit { it.remove(TOKEN) }
        cipher.forget()
    }

    override suspend fun token(): String? {
        val sealed = data.first()[TOKEN] ?: return null
        val token = cipher.decrypt(sealed)?.let { String(it, Charsets.US_ASCII) }?.takeIf(TokenRules::isValid)
        // 解不开（密钥没了、文件被改过）: 这份密文已经没用了，删掉，界面回到"没设置"。
        if (token == null) clearToken()
        return token
    }

    override suspend fun lastCheckMs(): Long = data.first()[LAST_CHECK] ?: 0L

    override suspend fun setLastCheckMs(timeMs: Long) {
        val _ = store.edit { it[LAST_CHECK] = timeMs }
    }

    companion object {
        const val FILE_NAME: String = "update"
        private val TOKEN = byteArrayPreferencesKey("token")
        private val LAST_CHECK = longPreferencesKey("last_check_ms")
    }
}

/** 只在内存里的假实现，给测试和预览用。 */
class InMemoryUpdateStore(token: String? = null, private var lastCheck: Long = 0L) : UpdateStore {

    private val state = MutableStateFlow(token)

    override val hasToken: Flow<Boolean> = state.map { it != null }

    override suspend fun saveToken(input: String): Boolean {
        val token = TokenRules.clean(input) ?: return false
        state.value = token
        return true
    }

    override suspend fun clearToken() {
        state.value = null
    }

    override suspend fun token(): String? = state.value

    override suspend fun lastCheckMs(): Long = lastCheck

    override suspend fun setLastCheckMs(timeMs: Long) {
        lastCheck = timeMs
    }
}
