package com.muedsa.plugscape.plugin.runtime.install

import kotlin.random.Random
import okio.Path
import okio.Path.Companion.toPath

/** 临时路径只使用宿主生成的名称，避免候选版本进入路径或并发任务共用同一文件。 */
internal fun temporaryInstallPath(directory: String, prefix: String, suffix: String): Path =
    directory.toPath() / "$prefix-${Random.nextLong().toULong().toString(16)}$suffix"

internal expect fun sha256(bytes: ByteArray): ByteArray

internal expect fun sha512(bytes: ByteArray): ByteArray

internal expect fun nowMillis(): Long

internal expect fun extractZip(zipPath: String, targetDir: String)

internal expect fun extractTarGz(archivePath: String, targetDir: String)
