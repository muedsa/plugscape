package com.muedsa.plugscape

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.muedsa.plugscape.plugin.runtime.storage.AesGcmPluginDataProtection
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataStores
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

private const val PLUGIN_KEY_ALIAS = "plugscape.plugin-data"

internal val androidPluginDataProtection = AesGcmPluginDataProtection { credentialKey }

/** 数据留在本机，凭据使用 Android Keystore 生成的应用密钥。 */
internal fun androidPluginData(context: Context): PluginDataStores = PluginDataStores.persistent(
    dataDir = context.noBackupFilesDir.absolutePath,
    secretProtection = androidPluginDataProtection,
    // 保持已有手动匹配记录的路径，插件凭据仍只写入 noBackupFilesDir。
    hostDataDir = context.filesDir.absolutePath,
)

private val credentialKey: SecretKey by lazy {
    val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    keyStore.getKey(PLUGIN_KEY_ALIAS, null) as? SecretKey
        ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    PLUGIN_KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
}
