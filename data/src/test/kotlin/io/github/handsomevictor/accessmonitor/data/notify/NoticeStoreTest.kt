package io.github.handsomevictor.accessmonitor.data.notify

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

/** "通知过哪些事"怎么存。 */
@RunWith(AndroidJUnit4::class)
class NoticeStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun <T> withStore(name: String, block: suspend (NoticeStore) -> T): T = runBlocking {
        val job = Job()
        try {
            block(DataStoreNoticeStore(context, name, CoroutineScope(Dispatchers.IO + job)))
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `没存过 - 什么都没通知过`() {
        withStore("fresh-notices") { store -> assertEquals(emptySet<String>(), store.notified()) }
    }

    @Test
    fun `存得下，后写的盖掉先写的，重开也还在；清掉以后是空的`() {
        withStore("kept-notices") { store ->
            store.setNotified(setOf("R19|5|com.example.a"))
            assertEquals(setOf("R19|5|com.example.a"), store.notified())
            store.setNotified(setOf("R20|6|com.example.b", "R04|7|com.example.c"))
        }
        withStore("kept-notices") { store ->
            assertEquals(setOf("R20|6|com.example.b", "R04|7|com.example.c"), store.notified())
            store.clear()
            assertEquals(emptySet<String>(), store.notified())
        }
        withStore("kept-notices") { store -> assertEquals(emptySet<String>(), store.notified()) }
    }

    @Test
    fun `文件坏了 - 当成没存过，之后还能正常存`() {
        val file = context.preferencesDataStoreFile("broken-notices")
        file.parentFile?.mkdirs()
        file.writeBytes(byteArrayOf(0x7f, 0x00, 0x13, 0x37, 0x42))
        withStore("broken-notices") { store ->
            assertEquals(emptySet<String>(), store.notified())
            store.setNotified(setOf("k"))
            assertEquals(setOf("k"), store.notified())
        }
    }

    @Test
    fun `内存里的假实现和真的行为一样`() = runBlocking {
        val store = InMemoryNoticeStore()
        assertEquals(emptySet<String>(), store.notified())
        store.setNotified(setOf("a", "b"))
        assertEquals(setOf("a", "b"), store.notified())
        store.clear()
        assertEquals(emptySet<String>(), store.notified())
        assertEquals(setOf("x"), InMemoryNoticeStore(setOf("x")).notified())
    }
}
