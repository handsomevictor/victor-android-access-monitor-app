package io.github.handsomevictor.accessmonitor.data.update

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 把更新用的 token 加密、解密。做不到时返回 null，不抛异常。 */
interface TokenCipher {
    fun encrypt(plain: ByteArray): ByteArray?
    fun decrypt(sealed: ByteArray): ByteArray?

    /** 把密钥删掉。之后以前加密的东西再也解不开。 */
    fun forget()
}

/**
 * 用 Android Keystore 里的一把密钥加密（AES-256-GCM）。
 *
 * - 密钥由系统在安全硬件里生成，App 拿不到它的值，也导不出来。代码里没有任何密钥或口令。
 * - 密文的格式: 12 个字节的随机数（每次加密系统新生成一个），后面是加密的内容和校验。
 * - 密钥没了（比如系统把它作废了）以后解不开，返回 null: 调用方当成"没设过 token"。
 */
class KeystoreTokenCipher : TokenCipher {

    override fun encrypt(plain: ByteArray): ByteArray? = guarded {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        cipher.iv + cipher.doFinal(plain)
    }

    override fun decrypt(sealed: ByteArray): ByteArray? = guarded {
        if (sealed.size <= IV_BYTES) return@guarded null
        val key = key(create = false) ?: return@guarded null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
        cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
    }

    override fun forget() {
        val _ = guarded { keyStore().deleteEntry(ALIAS) }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun key(create: Boolean): SecretKey? {
        (keyStore().getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_BITS)
            .build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(spec)
        return generator.generateKey()
    }

    private fun <T> guarded(block: () -> T?): T? = try {
        block()
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: ProviderException) {
        // Keystore 自己出错时抛的是这个（不是受检异常）。
        null
    } catch (_: IOException) {
        null
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "update_token"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
