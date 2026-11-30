package com.muedsa.plugscape

import com.muedsa.plugscape.plugin.runtime.storage.AesGcmPluginDataProtection
import com.muedsa.plugscape.plugin.runtime.storage.PluginDataProtection
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.WinCrypt
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** Windows 使用当前用户的 DPAPI，Linux 和 macOS 使用仅当前用户可读写的本地 AES 密钥。 */
internal fun desktopPluginDataProtection(dataDir: String): PluginDataProtection =
    if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
        WindowsPluginDataProtection
    } else {
        val key by lazy { readOrCreateKey(Path.of(dataDir, "plugin-data", "credential.key")) }
        AesGcmPluginDataProtection { key }
    }

private object WindowsPluginDataProtection : PluginDataProtection {
    override fun protect(pluginId: String, bytes: ByteArray): ByteArray =
        Crypt32Util.cryptProtectData(
            bytes, pluginId.encodeToByteArray(), WinCrypt.CRYPTPROTECT_UI_FORBIDDEN, "Plugscape", null,
        )

    override fun unprotect(pluginId: String, bytes: ByteArray): ByteArray =
        Crypt32Util.cryptUnprotectData(bytes, pluginId.encodeToByteArray(), WinCrypt.CRYPTPROTECT_UI_FORBIDDEN, null)
}

private fun readOrCreateKey(path: Path): SecretKey {
    Files.createDirectories(path.parent)
    val permissions = PosixFilePermissions.fromString("rw-------")
    val options = setOf(StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)
    val bytes = FileChannel.open(path, options, PosixFilePermissions.asFileAttribute(permissions)).use { channel ->
        channel.lock().use {
            Files.setPosixFilePermissions(path, permissions)
            if (channel.size() > 0L) {
                Files.readAllBytes(path)
            } else {
                val generated = ByteArray(32).also(SecureRandom()::nextBytes)
                val buffer = ByteBuffer.wrap(generated)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
                generated
            }
        }
    }
    require(bytes.size == 32) { "桌面凭据密钥文件无效" }
    return SecretKeySpec(bytes, "AES")
}
