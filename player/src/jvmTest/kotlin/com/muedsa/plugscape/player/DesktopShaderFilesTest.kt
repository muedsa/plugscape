package com.muedsa.plugscape.player

import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DesktopShaderFilesTest {
    @Test
    fun resolvesAbsolutePathsInInputOrder() {
        // 目录中的分号、文件名中的空格和中文都应作为路径字面值传给 libmpv。
        val directory = createTempDirectory("plugscape;shaders")
        try {
            val first = Files.createFile(directory.resolve("2 放大.glsl"))
            val second = Files.createFile(directory.resolve("1 锐化.glsl"))
            assertEquals(
                listOf(first.toRealPath().toString(), second.toRealPath().toString()),
                resolveDesktopShaderFiles(directory.toString(), listOf("2 放大.glsl", "1 锐化.glsl")),
            )
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun rejectsEntireListWhenAFileIsMissingOrOutsideTheShaderDirectory() {
        val root = createTempDirectory("plugscape")
        try {
            val directory = Files.createDirectory(root.resolve("shaders"))
            Files.createFile(directory.resolve("valid.glsl"))
            val outside = Files.createFile(root.resolve("outside.glsl"))
            for (invalid in listOf("missing.glsl", "../outside.glsl", outside.toString(), ".")) {
                assertFailsWith<IllegalArgumentException> {
                    resolveDesktopShaderFiles(directory.toString(), listOf("valid.glsl", invalid))
                }
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
