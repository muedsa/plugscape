package com.muedsa.plugscape.player

import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** 逐个验证后返回整组绝对路径。实际路径也须位于着色器目录内，避免符号链接越出目录。 */
fun resolveDesktopShaderFiles(directory: String, fileNames: List<String>): List<String> {
    if (fileNames.isEmpty()) return emptyList()
    val root = Path.of(directory).toAbsolutePath().normalize()
    val realRoot = try {
        root.toRealPath()
    } catch (failure: IOException) {
        throw IllegalArgumentException("着色器目录不可用：$root", failure)
    }
    return fileNames.map { name ->
        val relative = try {
            Path.of(name)
        } catch (failure: InvalidPathException) {
            throw IllegalArgumentException("着色器文件名无效：$name", failure)
        }
        val candidate = root.resolve(relative).normalize()
        require(relative.root == null && candidate.startsWith(root)) { "请输入着色器目录下的相对文件名：$name" }
        val path = try {
            candidate.toRealPath()
        } catch (failure: IOException) {
            throw IllegalArgumentException("找不到或无法读取着色器：$name", failure)
        }
        require(path.startsWith(realRoot) && Files.isRegularFile(path) && Files.isReadable(path)) {
            "着色器必须是目录下可读取的文件：$name"
        }
        path.toString()
    }
}
