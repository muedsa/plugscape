package com.muedsa.plugscape.plugin.runtime.install

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

internal actual fun sha256(bytes: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(bytes)

internal actual fun sha512(bytes: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-512").digest(bytes)

internal actual fun nowMillis(): Long = System.currentTimeMillis()

/**
 * 安全解压：拒绝路径穿越、绝对路径、超大/超数量条目。
 * 调用方负责在失败时删除目标目录。
 */
internal actual fun extractZip(zipPath: String, targetDir: String) {
    try {
        extractZipUnsafe(zipPath, targetDir)
    } catch (error: IllegalArgumentException) {
        throw InstallException(
            InstallErrorCode.INVALID_PACKAGE,
            error.message ?: "invalid zip package",
            error,
        )
    }
}

private fun extractZipUnsafe(zipPath: String, targetDir: String) {
    val target = File(targetDir).canonicalFile
    target.mkdirs()

    var totalBytes = 0L
    var entries = 0

    ZipFile(File(zipPath)).use { zip ->
        val enumeration = zip.entries()
        while (enumeration.hasMoreElements()) {
            val entry = enumeration.nextElement()
            entries += 1
            require(entries <= MAX_ENTRIES) { "zip has too many entries" }

            val name = entry.name.replace('\\', '/')
            require(name.isNotBlank()) { "blank zip entry" }
            require(!name.startsWith("/")) { "absolute zip entry: $name" }
            require(!name.split('/').contains("..")) { "zip entry escapes package root: $name" }
            require(!Regex("^[A-Za-z]:").containsMatchIn(name)) { "drive-letter zip entry: $name" }
            require(name.split('/').filterNot { it.isEmpty() || it == "." }.all(::isPortablePathComponent)) {
                "non-portable zip entry: $name"
            }

            val output = File(target, name).canonicalFile
            require(output.path.startsWith(target.path + File.separator) || output == target) {
                "zip entry escapes package root: $name"
            }

            if (entry.isDirectory) {
                output.mkdirs()
                continue
            }

            require(entry.size <= MAX_FILE_BYTES) { "zip entry too large: $name" }
            if (entry.compressedSize > 0 && entry.size > 0) {
                require(entry.size / entry.compressedSize <= MAX_COMPRESSION_RATIO) {
                    "zip entry compression ratio too high: $name"
                }
            }

            output.parentFile?.mkdirs()
            zip.getInputStream(entry).use { input ->
                output.outputStream().use { sink ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var written = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        written += read
                        totalBytes += read
                        require(written <= MAX_FILE_BYTES) { "zip entry too large: $name" }
                        require(totalBytes <= MAX_TOTAL_BYTES) { "zip expands beyond limit" }
                        sink.write(buffer, 0, read)
                    }
                    require(entry.size < 0 || written == entry.size) {
                        "zip entry size mismatch: $name"
                    }
                }
            }
        }
    }

    require(entries > 0) { "zip is empty" }
}

private const val MAX_ENTRIES = 2048
private const val MAX_FILE_BYTES = 8L * 1024 * 1024
private const val MAX_TOTAL_BYTES = 64L * 1024 * 1024
private const val MAX_COMPRESSION_RATIO = 100L

/** 解包 npm 使用的 tar.gz。逐条校验落盘路径与展开大小，解包失败由调用方清理目标目录。 */
internal actual fun extractTarGz(archivePath: String, targetDir: String) {
    try {
        extractTarGzUnsafe(archivePath, targetDir)
    } catch (error: IllegalArgumentException) {
        throw InstallException(
            InstallErrorCode.INVALID_PACKAGE,
            error.message ?: "invalid tar.gz package",
            error,
        )
    }
}

private fun extractTarGzUnsafe(archivePath: String, targetDir: String) {
    val target = File(targetDir).canonicalFile
    target.mkdirs()

    var totalBytes = 0L
    var entries = 0
    var pendingLongName: String? = null

    GZIPInputStream(FileInputStream(archivePath)).use { input ->
        val header = ByteArray(TAR_BLOCK)
        while (readTarBlock(input, header)) {
            if (header.all { it.toInt() == 0 }) break
            entries += 1
            require(entries <= MAX_ENTRIES) { "tar has too many entries" }

            val name = readTarString(header, 0, 100)
            val prefix = readTarString(header, 345, 155)
            val type = header[156].toInt().and(0xFF).toChar()
            val size = readTarOctal(header, 124, 12)
            val padding = ((TAR_BLOCK - (size % TAR_BLOCK).toInt()) % TAR_BLOCK).toLong()

            val fullName = (pendingLongName ?: if (prefix.isEmpty()) name else "$prefix/$name")
                .replace('\\', '/')
                .removePrefix("./")
            pendingLongName = null

            // GNU 长文件名条目为下一条记录补充路径，内容本身只用于读取名称。
            if (type == 'L') {
                pendingLongName = readTarContent(input, size).toString(Charsets.UTF_8).trimEnd('\u0000')
                skipFully(input, padding)
                continue
            }
            if (type == 'x' || type == 'g') {
                skipFully(input, size)
                skipFully(input, padding)
                continue
            }
            if (type == '2') {
                throw IllegalArgumentException("tar symlink is not allowed: $fullName")
            }

            require(fullName.isNotBlank()) { "blank tar entry" }
            require(!fullName.startsWith("/")) { "absolute tar entry: $fullName" }
            require(!fullName.split('/').contains("..")) { "tar entry escapes package root: $fullName" }
            require(fullName.split('/').filterNot { it.isEmpty() || it == "." }.all(::isPortablePathComponent)) {
                "non-portable tar entry: $fullName"
            }

            val output = File(target, fullName).canonicalFile
            require(output.path.startsWith(target.path + File.separator) || output == target) {
                "tar entry escapes package root: $fullName"
            }

            if (type == '5') {
                output.mkdirs()
                skipFully(input, size)
                skipFully(input, padding)
                continue
            }
            if (type != '0' && type != '\u0000') {
                skipFully(input, size)
                skipFully(input, padding)
                continue
            }

            require(size <= MAX_FILE_BYTES) { "tar entry too large: $fullName" }
            output.parentFile?.mkdirs()
            output.outputStream().use { sink ->
                var remaining = size
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (remaining > 0) {
                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    require(read > 0) { "truncated tar entry: $fullName" }
                    sink.write(buffer, 0, read)
                    remaining -= read
                    totalBytes += read
                    require(totalBytes <= MAX_TOTAL_BYTES) { "tar expands beyond limit" }
                }
            }
            skipFully(input, padding)
        }
    }

    require(entries > 0) { "tar.gz is empty" }
}

private fun readTarBlock(input: java.io.InputStream, header: ByteArray): Boolean {
    var offset = 0
    while (offset < header.size) {
        val read = input.read(header, offset, header.size - offset)
        if (read < 0) {
            if (offset == 0) return false
            throw IllegalArgumentException("truncated tar header")
        }
        offset += read
    }
    return true
}

private fun readTarString(header: ByteArray, offset: Int, length: Int): String {
    var end = offset
    while (end < offset + length && header[end].toInt() != 0) end += 1
    return String(header, offset, end - offset, Charsets.UTF_8)
}

private fun readTarOctal(header: ByteArray, offset: Int, length: Int): Long {
    val text = String(header, offset, length, Charsets.US_ASCII).trim('\u0000', ' ')
    if (text.isEmpty()) return 0
    return text.toLong(8)
}

private fun readTarContent(input: java.io.InputStream, size: Long): ByteArray {
    require(size <= MAX_FILE_BYTES) { "tar entry too large" }
    val bytes = ByteArray(size.toInt())
    var offset = 0
    while (offset < bytes.size) {
        val read = input.read(bytes, offset, bytes.size - offset)
        require(read > 0) { "truncated tar entry" }
        offset += read
    }
    return bytes
}

private fun skipFully(input: java.io.InputStream, size: Long) {
    var remaining = size
    while (remaining > 0) {
        val skipped = input.skip(remaining)
        if (skipped > 0) {
            remaining -= skipped
        } else {
            require(input.read() >= 0) { "truncated tar entry" }
            remaining -= 1
        }
    }
}

private const val TAR_BLOCK = 512
