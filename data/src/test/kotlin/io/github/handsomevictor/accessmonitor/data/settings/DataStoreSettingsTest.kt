package io.github.handsomevictor.accessmonitor.data.settings

import android.content.Context
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.core.notify.NoticeKind
import io.github.handsomevictor.accessmonitor.core.time.RetentionPeriod
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 设置真的写进了文件: 换一个实例（相当于 App 重启）还读得到。 */
@RunWith(AndroidJUnit4::class)
class DataStoreSettingsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** 开一个实例，用完把它的协程范围停掉: 同一个文件同时只能有一个实例。 */
    private fun <T> withStore(name: String, block: suspend (SettingsStore) -> T): T = runBlocking {
        val job = Job()
        try {
            block(DataStoreSettings(context, name, CoroutineScope(Dispatchers.IO + job)))
        } finally {
            job.cancelAndJoin()
        }
    }

    private fun stored(name: String): UserSettings = withStore(name) { it.settings.first() }

    @Test
    fun `没设过 - 全部是默认值`() {
        val settings = stored("fresh")
        assertEquals(UserSettings(), settings)
        // 默认值是规格里定的，改了要有人知道。
        assertEquals(false, settings.onboardingDone)
        assertEquals(true, settings.snapshotEnabled)
        assertEquals(RetentionPeriod.DAYS_90, settings.retention)
        assertEquals(ThemeMode.SYSTEM, settings.themeMode)
        assertEquals(true, settings.dynamicColor)
        assertEquals(true, settings.autoUpdateCheck)
        assertEquals(true, settings.notificationsEnabled)
        assertEquals(NoticeKind.entries.toSet(), settings.noticeKinds)
    }

    @Test
    fun `每一项改了以后读得到，重开也还在，还能改回去`() {
        val changed = UserSettings(
            onboardingDone = true,
            snapshotEnabled = false,
            retention = RetentionPeriod.DAYS_365,
            themeMode = ThemeMode.DARK,
            dynamicColor = false,
            autoUpdateCheck = false,
            notificationsEnabled = false,
            noticeKinds = setOf(NoticeKind.DENIED_ACCESS, NoticeKind.SPECIAL_ACCESS),
        )
        withStore("kept") { store ->
            store.update { changed }
            assertEquals(changed, store.settings.first())
        }
        assertEquals("重开以后", changed, stored("kept"))
        withStore("kept") { it.update { UserSettings() } }
        assertEquals(UserSettings(), stored("kept"))
    }

    @Test
    fun `只改一项 - 别的不动`() {
        withStore("one") { it.update { s -> s.copy(retention = RetentionPeriod.DAYS_30, onboardingDone = true) } }
        withStore("one") { it.update { s -> s.copy(themeMode = ThemeMode.LIGHT) } }
        assertEquals(
            UserSettings(onboardingDone = true, retention = RetentionPeriod.DAYS_30, themeMode = ThemeMode.LIGHT),
            stored("one"),
        )
    }

    @Test
    fun `每个选项都存得下、读得回`() {
        for (period in RetentionPeriod.entries) {
            withStore("each") { it.update { s -> s.copy(retention = period) } }
            assertEquals(period, stored("each").retention)
        }
        for (mode in ThemeMode.entries) {
            withStore("each") { it.update { s -> s.copy(themeMode = mode) } }
            assertEquals(mode, stored("each").themeMode)
        }
        for (kind in NoticeKind.entries) {
            withStore("each") { it.update { s -> s.copy(noticeKinds = setOf(kind)) } }
            assertEquals(setOf(kind), stored("each").noticeKinds)
        }
        withStore("each") { it.update { s -> s.copy(noticeKinds = emptySet()) } }
        assertEquals(emptySet<NoticeKind>(), stored("each").noticeKinds)
    }

    @Test
    fun `文件坏了 - 当成没设过，不抛异常；之后还能正常写`() {
        val file = context.preferencesDataStoreFile("broken")
        file.parentFile?.mkdirs()
        file.writeBytes(byteArrayOf(0x7f, 0x00, 0x13, 0x37, 0x42))
        assertEquals(UserSettings(), stored("broken"))
        withStore("broken") { it.update { s -> s.copy(onboardingDone = true) } }
        assertEquals(true, stored("broken").onboardingDone)
    }

    @Test
    fun `内存里的假实现和真的行为一样`() = runBlocking {
        val store = InMemorySettings()
        assertEquals(UserSettings(), store.settings.first())
        store.update { it.copy(snapshotEnabled = false) }
        store.update { it.copy(themeMode = ThemeMode.DARK) }
        assertEquals(UserSettings(snapshotEnabled = false, themeMode = ThemeMode.DARK), store.settings.first())
    }
}
