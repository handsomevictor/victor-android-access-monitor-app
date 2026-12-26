package io.github.handsomevictor.accessmonitor

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.handsomevictor.accessmonitor.data.update.KeystoreTokenCipher
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真的 Android Keystore 加密器。只能在模拟器或手机上跑（电脑上没有 Keystore）。
 * 测试里要加密的内容只写 `example` 这个词。
 */
@RunWith(AndroidJUnit4::class)
class KeystoreTokenCipherTest {

    private val cipher = KeystoreTokenCipher()
    private val plain = "example".toByteArray(Charsets.US_ASCII)

    @After
    fun tearDown() {
        cipher.forget()
    }

    @Test
    fun encryptedBytesDecryptBackAndDoNotContainThePlainText() {
        val sealed = cipher.encrypt(plain)
        assertNotNull(sealed)
        assertFalse(String(sealed!!, Charsets.ISO_8859_1).contains("example"))
        assertArrayEquals(plain, cipher.decrypt(sealed))
        // 换一个实例（相当于 App 重启）也解得开: 密钥在系统里，不在对象里。
        assertArrayEquals(plain, KeystoreTokenCipher().decrypt(sealed))
    }

    @Test
    fun everyEncryptionUsesAFreshNonce() {
        val first = cipher.encrypt(plain)!!
        val second = cipher.encrypt(plain)!!
        assertFalse(first.contentEquals(second))
    }

    @Test
    fun tamperedOrTruncatedBytesDoNotDecrypt() {
        val sealed = cipher.encrypt(plain)!!
        val tampered = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertNull(cipher.decrypt(tampered))
        assertNull(cipher.decrypt(sealed.copyOf(5)))
        assertNull(cipher.decrypt(ByteArray(0)))
    }

    @Test
    fun afterForgetTheOldBytesNoLongerDecrypt() {
        val sealed = cipher.encrypt(plain)!!
        cipher.forget()
        assertNull(cipher.decrypt(sealed))
    }
}
