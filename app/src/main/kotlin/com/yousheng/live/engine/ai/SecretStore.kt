package com.yousheng.live.engine.ai

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 密钥保管：明文只在内存；落盘一律经过实现类加密。单测用明文实现，不能进 Release。 */
interface SecretStore {
    fun encrypt(plain: String): String
    fun decrypt(blob: String): String
}

/** Android Keystore 内生成 AES-256 密钥（不可导出），GCM 加密；输出 Base64(iv ‖ 密文)。 */
class KeystoreSecretStore(private val alias: String = "yousheng.llm.key") : SecretStore {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return gen.generateKey()
    }

    override fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + ct, Base64.NO_WRAP)
    }

    override fun decrypt(blob: String): String {
        if (blob.isBlank()) return ""
        val all = Base64.decode(blob, Base64.NO_WRAP)
        val iv = all.copyOfRange(0, 12)
        val ct = all.copyOfRange(12, all.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }
}

/** 仅限 JVM 单测与无 Keystore 的环境；不提供任何保护。 */
class PlainSecretStore : SecretStore {
    override fun encrypt(plain: String): String = "plain:" + java.util.Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8))
    override fun decrypt(blob: String): String = if (blob.startsWith("plain:")) String(java.util.Base64.getDecoder().decode(blob.removePrefix("plain:")), Charsets.UTF_8) else ""
}