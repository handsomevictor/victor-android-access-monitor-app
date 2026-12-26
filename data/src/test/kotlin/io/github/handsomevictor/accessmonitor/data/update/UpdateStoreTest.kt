package io.github.handsomevictor.accessmonitor.data.update

import android.content.Context
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 上一次检查更新的时间怎么存（docs/RELEASE.md 的"应用内更新"）。 */
@RunWith(AndroidJUnit4::class)
class UpdateStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun <T> withStore(name: String, block: suspend (UpdateStore) -> T): T = runBlocking {
        val job = Job()
        try {
            block(DataStoreUpdateStore(context, name, CoroutineScope(Dispatchers.IO + job)))
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `没存过 - 没查过更新`() {
        withStore("fresh") { store -> assertEquals(0L, store.lastCheckMs()) }
    }

    @Test
    fun `上次检查的时间存得下，后写的盖掉先写的，重开也还在`() {
        withStore("time") { store ->
            store.setLastCheckMs(1_700_000_000_000)
            assertEquals(1_700_000_000_000, store.lastCheckMs())
            store.setLastCheckMs(1_700_000_500_000)
        }
        withStore("time") { store -> assertEquals(1_700_000_500_000, store.lastCheckMs()) }
    }

    @Test
    fun `文件坏了 - 当成没存过，之后还能正常存`() {
        val file = context.preferencesDataStoreFile("broken-update")
        file.parentFile?.mkdirs()
        file.writeBytes(byteArrayOf(0x7f, 0x00, 0x13, 0x37, 0x42))
        withStore("broken-update") { store ->
            assertEquals(0L, store.lastCheckMs())
            store.setLastCheckMs(42)
            assertEquals(42L, store.lastCheckMs())
        }
        withStore("broken-update") { store -> assertEquals(42L, store.lastCheckMs()) }
    }

    @Test
    fun `内存里的假实现和真的行为一样`() = runBlocking {
        val store = InMemoryUpdateStore()
        assertEquals(0L, store.lastCheckMs())
        store.setLastCheckMs(5)
        assertEquals(5L, store.lastCheckMs())
        assertEquals(9L, InMemoryUpdateStore(lastCheck = 9).lastCheckMs())
    }
}
