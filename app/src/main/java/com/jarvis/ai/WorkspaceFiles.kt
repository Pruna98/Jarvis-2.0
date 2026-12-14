package com.jarvis.ai

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipInputStream

internal object WorkspaceFiles {
    fun allowed(relative: String): Boolean {
        if (relative == ".") return true
        if (relative.isBlank() || relative.startsWith("/") || relative.contains('\\')) return false
        return relative.split('/').all { path ->
            val part = path.lowercase()
            part.isNotBlank() && part != "." && part != ".." &&
                part !in setOf(".git", ".gradle", ".cxx", "build", "local.properties", ".aws", ".ssh") &&
                !part.startsWith(".env") && !part.contains("keystore") && !part.contains("credential") &&
                !part.endsWith(".jks") && !part.endsWith(".p12") && !part.endsWith(".pem") &&
                !part.endsWith(".pfx") && !part.endsWith(".key")
        }
    }

    /** Import project snapshots without executing scripts or replacing the current workspace. */
    fun importZip(input: InputStream, workspace: File): Int {
        require(workspace.list().orEmpty().isEmpty()) { "Рабочая папка не пуста. Импорт ничего не перезаписывает." }
        val parent = checkNotNull(workspace.parentFile)
        val stage = Files.createTempDirectory(parent.toPath(), "workspace-import-").toFile()
        try {
            var files = 0
            var entries = 0
            var total = 0L
            val visited = hashSetOf<String>()
            ZipInputStream(input.buffered()).use { archive ->
                while (true) {
                    val entry = archive.nextEntry ?: break
                    val path = entry.name.trimEnd('/')
                    require(++entries <= 12_000 && path.length <= 512 && path != "." && allowed(path)) {
                        "ZIP содержит закрытые или недопустимые пути (например, .git, ключи или кэш)."
                    }
                    require(visited.add(path)) { "Повторяющийся путь в ZIP." }
                    val dest = File(stage, path)
                    if (entry.isDirectory) {
                        check(dest.isDirectory || dest.mkdirs())
                    } else {
                        check(!dest.exists() && (dest.parentFile!!.isDirectory || dest.parentFile!!.mkdirs()))
                        dest.outputStream().use { out ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val n = archive.read(buffer)
                                if (n < 0) break
                                total += n
                                require(total <= 200L * 1024 * 1024) { "Распакованный проект превышает 200 МиБ." }
                                out.write(buffer, 0, n)
                            }
                        }
                        files++
                    }
                    archive.closeEntry()
                }
            }
            require(files > 0) { "ZIP не содержит файлов." }
            val roots = stage.listFiles().orEmpty()
            val source = if (roots.size == 1 && roots[0].isDirectory) roots[0] else stage
            check(workspace.list().orEmpty().isEmpty() && workspace.delete())
            try { Files.move(source.toPath(), workspace.toPath(), StandardCopyOption.ATOMIC_MOVE) }
            catch (e: Exception) { workspace.mkdirs(); throw e }
            return files
        } finally { stage.deleteRecursively() }
    }
}
