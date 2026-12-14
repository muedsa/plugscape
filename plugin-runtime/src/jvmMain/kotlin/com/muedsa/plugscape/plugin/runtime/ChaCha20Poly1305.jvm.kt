package com.muedsa.plugscape.plugin.runtime

import javax.crypto.Cipher

/** 桌面端随应用打包的 JDK 已内置 RFC 8439 实现。 */
internal fun createChaCha20Poly1305(): Cipher = Cipher.getInstance("ChaCha20-Poly1305")
