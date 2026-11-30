package com.muedsa.plugscape.plugin.runtime.storage

import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 每次写入使用新随机 IV，Android 和桌面按平台提供加密密钥。 */
class AesGcmPluginDataProtection(private val key: () -> SecretKey) : PluginDataProtection {
    override fun protect(pluginId: String, bytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(pluginId.encodeToByteArray())
        return cipher.iv + cipher.doFinal(bytes)
    }

    override fun unprotect(pluginId: String, bytes: ByteArray): ByteArray {
        require(bytes.size >= IV_SIZE + TAG_BITS / 8) { "凭据文件不完整" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_SIZE))
        cipher.updateAAD(pluginId.encodeToByteArray())
        return cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE)
    }

    private companion object {
        const val IV_SIZE = 12
        const val TAG_BITS = 128
    }
}
