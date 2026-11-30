package com.muedsa.plugscape.plugin.runtime.install

import okio.Buffer
import okio.FileSystem
import okio.Path

/**
 * 计算解包内容的稳定哈希。跳过根目录的系统元数据文件，相对路径统一使用斜杠，
 * 并按 UTF-8 字节排序。每个文件依次写入路径、零字节、二进制 SHA-256、零字节，再计算整体 SHA-256。
 */
class BundleHasher(
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) {

    fun hash(root: Path): String {
        val files = mutableListOf<Pair<String, Path>>()
        val directory = fileSystem.canonicalize(root)
        collect(directory, directory, files)
        files.sortWith { a, b -> compareUtf8(a.first, b.first) }

        val buffer = Buffer()
        for ((relative, path) in files) {
            val content = fileSystem.read(path) { readByteArray() }
            buffer.writeUtf8(relative)
            buffer.writeByte(0)
            buffer.write(sha256(content))
            buffer.writeByte(0)
        }
        return sha256(buffer.readByteArray()).toHex()
    }

    private fun collect(root: Path, directory: Path, out: MutableList<Pair<String, Path>>) {
        for (child in fileSystem.list(directory)) {
            fileSystem.checkPackagePath(child)
            val metadata = fileSystem.metadata(child)
            when {
                metadata.isDirectory -> collect(root, child, out)
                metadata.isRegularFile -> {
                    val relative = child.relativeTo(root).toString().replace('\\', '/')
                    if (relative in SKIPPED_FILES) continue
                    out += relative to child
                }

                else -> throw InstallException(
                    InstallErrorCode.INVALID_PACKAGE,
                    "unsupported file type: $child",
                )
            }
        }
    }

    private fun compareUtf8(a: String, b: String): Int {
        val left = a.encodeToByteArray()
        val right = b.encodeToByteArray()
        val limit = minOf(left.size, right.size)
        for (index in 0 until limit) {
            val diff = (left[index].toInt() and 0xFF) - (right[index].toInt() and 0xFF)
            if (diff != 0) return diff
        }
        return left.size - right.size
    }

    private fun ByteArray.toHex(): String = joinToString("") {
        (it.toInt() and 0xFF).toString(16).padStart(2, '0')
    }

    private companion object {
        val SKIPPED_FILES = setOf(".DS_Store", "Thumbs.db")
    }
}
