package com.jarvis.ai

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WorkspaceFilesTest {
    private fun zip(vararg paths: String) = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            paths.forEach { path ->
                zip.putNextEntry(ZipEntry(path)); zip.write("source".toByteArray()); zip.closeEntry()
            }
        }
    }.toByteArray().inputStream()

    @Test fun importsIntoEmptyWorkspaceAndNeverOverwrites() {
        val root = Files.createTempDirectory("workspace-test").toFile()
        try {
            val workspace = root.resolve("workspace").apply { mkdir() }
            assertEquals(1, WorkspaceFiles.importZip(zip("repo/main.kt"), workspace))
            assertEquals("source", workspace.resolve("main.kt").readText())
            assertThrows(IllegalArgumentException::class.java) {
                WorkspaceFiles.importZip(zip("repo/other.kt"), workspace)
            }
            assertFalse(workspace.resolve("other.kt").exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun rejectsTraversalAndPrivateMaterialWithoutLeavingPartialFiles() {
        val root = Files.createTempDirectory("workspace-test").toFile()
        try {
            val workspace = root.resolve("workspace").apply { mkdir() }
            for (p in listOf("../outside", "dir/release.p12", "/absolute", "dir/.env.local")) {
                assertThrows(IllegalArgumentException::class.java) {
                    WorkspaceFiles.importZip(zip("ok.kt", p), workspace)
                }
                assertArrayEquals(emptyArray<String>(), workspace.list())
            }
            assertFalse(root.resolve("outside").exists())
        } finally { root.deleteRecursively() }
    }
}
