package io.github.handsomevictor.accessmonitor.data.update

import android.content.Context
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 更新用的 token 怎么存（docs/RELEASE.md 的"私有仓库"）。测试里的 token 只写 `example` 这个词。
 *
 * 电脑上没有 Android Keystore，所以这里用一个假的加密器（把字节倒过来再加个标记）。
 * 真的加密器在模拟器或手机上测（`KeystoreTokenCipherTest`）。
 */
@RunWith(AndroidJUnit4::class)
class UpdateStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** 假的加密器: 不是真的加密，只是让"存进去的"和"原文"不一样，并且记下被调用了几次。 */
    private class FakeCipher(var works: Boolean = true) : TokenCipher {
        var forgotten = 0

        override fun encrypt(plain: ByteArray): ByteArray? = if (works) byteArrayOf(MARK) + plain.reversedArray() else null

        override fun decrypt(sealed: ByteArray): ByteArray? =
            if (works && sealed.firstOrNull() == MARK) sealed.drop(1).reversed().toByteArray() else null

        override fun forget() {
            forgotten++
        }

        private companion object {
            const val MARK: Byte = 0x2a
        }
    }

    private fun <T> withStore(name: String, cipher: TokenCipher = FakeCipher(), block: suspend (UpdateStore) -> T): T = runBlocking {
        val job = Job()
        try {
            block(DataStoreUpdateStore(context, cipher, name, CoroutineScope(Dispatchers.IO + job)))
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `没存过 - 没有 token，没查过更新`() {
        withStore("fresh") { store ->
            assertFalse(store.hasToken.first())
            assertNull(store.token())
            assertEquals(0L, store.lastCheckMs())
        }
    }

    @Test
    fun `存了以后读得到，重开也还在`() {
        withStore("kept") { store ->
            assertTrue(store.saveToken("  example\n"))
            assertTrue(store.hasToken.first())
            assertEquals("example", store.token())
        }
        withStore("kept") { store ->
            assertTrue(store.hasToken.first())
            assertEquals("example", store.token())
        }
    }

    @Test
    fun `文件里没有 token 的原文`() {
        withStore("sealed") { store -> assertTrue(store.saveToken("example")) }
        val bytes = context.preferencesDataStoreFile("sealed").readBytes()
        assertTrue(bytes.isNotEmpty())
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("example"))
    }

    @Test
    fun `不合规矩的内容不保存，原来的 token 不动`() {
        withStore("invalid") { store ->
            assertTrue(store.saveToken("example"))
            for (input in listOf("", "   ", "exa mple", "example\nX-Injected: 1", "例子")) {
                assertFalse(input, store.saveToken(input))
            }
            assertEquals("example", store.token())
        }
    }

    @Test
    fun `加密不了时不保存`() {
        withStore("nocipher", FakeCipher(works = false)) { store ->
            assertFalse(store.saveToken("example"))
            assertFalse(store.hasToken.first())
        }
    }

    @Test
    fun `清除以后没有了，密钥也删了，重开也没有`() {
        val cipher = FakeCipher()
        withStore("cleared", cipher) { store ->
            assertTrue(store.saveToken("example"))
            store.clearToken()
            assertFalse(store.hasToken.first())
            assertNull(store.token())
        }
        assertEquals(1, cipher.forgotten)
        withStore("cleared") { store -> assertFalse(store.hasToken.first()) }
        assertFalse(String(context.preferencesDataStoreFile("cleared").readBytes(), Charsets.ISO_8859_1).contains("elpmaxe"))
    }

    @Test
    fun `解不开时当成没设过，并把没用的密文删掉`() {
        withStore("lostkey") { store -> assertTrue(store.saveToken("example")) }
        val broken = FakeCipher(works = false)
        withStore("lostkey", broken) { store ->
            assertTrue(store.hasToken.first())
            assertNull(store.token())
            assertFalse(store.hasToken.first())
        }
        assertEquals(1, broken.forgotten)
    }

    @Test
    fun `上次检查的时间存得下，和 token 互不影响`() {
        withStore("time") { store ->
            store.setLastCheckMs(1_700_000_000_000)
            assertTrue(store.saveToken("example"))
            store.setLastCheckMs(1_700_000_500_000)
            store.clearToken()
        }
        withStore("time") { store ->
            assertEquals(1_700_000_500_000, store.lastCheckMs())
            assertFalse(store.hasToken.first())
        }
    }

    @Test
    fun `文件坏了 - 当成没存过，之后还能正常存`() {
        val file = context.preferencesDataStoreFile("broken-update")
        file.parentFile?.mkdirs()
        file.writeBytes(byteArrayOf(0x7f, 0x00, 0x13, 0x37, 0x42))
        withStore("broken-update") { store ->
            assertFalse(store.hasToken.first())
            assertTrue(store.saveToken("example"))
            assertEquals("example", store.token())
        }
    }

    @Test
    fun `内存里的假实现和真的行为一样`() = runBlocking {
        val store = InMemoryUpdateStore()
        assertFalse(store.hasToken.first())
        assertFalse(store.saveToken("exa mple"))
        assertTrue(store.saveToken(" example "))
        assertEquals("example", store.token())
        assertTrue(store.hasToken.first())
        store.setLastCheckMs(5)
        assertEquals(5L, store.lastCheckMs())
        store.clearToken()
        assertNull(store.token())
        assertFalse(store.hasToken.first())
    }
}
