package com.muedsa.plugscape.plugin.runtime

import org.conscrypt.Conscrypt
import java.security.GeneralSecurityException
import java.security.NoSuchAlgorithmException
import javax.crypto.Cipher

// 只向本次 Cipher 提供兼容实现，不注册到系统，避免影响应用的 TLS、RSA 或其他插件。
private val fallbackProvider by lazy { Conscrypt.newProvider() }

internal fun createChaCha20Poly1305(): Cipher {
    // Android 的标准名称使用斜杠，JDK 和部分系统提供者使用连字符。
    for (name in listOf("ChaCha20/Poly1305/NoPadding", "ChaCha20-Poly1305")) {
        try {
            return Cipher.getInstance(name)
        } catch (_: NoSuchAlgorithmException) {
            // 只在算法缺失时尝试别名。密钥初始化、认证失败均不会触发回退。
        }
    }
    try {
        return Cipher.getInstance("ChaCha20/Poly1305/NoPadding", fallbackProvider)
    } catch (_: LinkageError) {
        // 缺少当前设备 ABI 的 JNI 库时，向插件报告能力不可用，避免原生加载错误中断会话。
        throw NativeCallError("CAPABILITY_MISSING", "设备缺少 ChaCha20-Poly1305 实现")
    } catch (_: GeneralSecurityException) {
        throw NativeCallError("CAPABILITY_MISSING", "设备缺少 ChaCha20-Poly1305 实现")
    }
}
