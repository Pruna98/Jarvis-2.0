package com.jarvis.ai

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs only a fixed set of Gradle tasks. Output is redirected to disk before waiting,
 * so a noisy compiler cannot fill a pipe and defeat the timeout.
 *
 * This runner is deliberately not a claim that an Android toolchain is bundled.
 */
internal class BuildProcessRunner(
    private val timeoutMillis: Long = TimeUnit.MINUTES.toMillis(20),
    private val outputLimitChars: Int = 50_000
) {
    fun run(projectRoot: File, task: String): String {
        require(task in ALLOWED_TASKS) { "Задача сборки не разрешена: $task" }
        val root = projectRoot.canonicalFile
        require(root.isDirectory) { "Каталог проекта не существует" }

        val wrapper = File(root, "gradlew").canonicalFile
        require(wrapper.parentFile == root) { "Gradle Wrapper должен находиться в корне проекта" }
        if (!wrapper.isFile || !wrapper.canExecute()) {
            return "BUILD_BLOCKED: gradlew отсутствует или не исполняется."
        }

        val log = File.createTempFile("jarvis-build-", ".log", root)
        var process: Process? = null
        try {
            process = ProcessBuilder(wrapper.absolutePath, "--no-daemon", task)
                .directory(root)
                .redirectErrorStream(true)
                .redirectOutput(log)
                .start()

            val finished = process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroy()
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    process.waitFor(2, TimeUnit.SECONDS)
                }
                return "BUILD_TIMEOUT after ${timeoutMillis}ms\n" + readBounded(log)
            }

            val code=process.exitValue()\n            return "BUILD_EXIT_CODE=${process.exitValue()}\\n" + readBounded(log) + artifactEvidence(root,task,code)
        } catch (e: InterruptedException) {
            process?.destroyForcibly()
            Thread.currentThread().interrupt()
            return "BUILD_INTERRUPTED\n" + readBounded(log)
        } catch (e: Exception) {
            process?.destroyForcibly()
            return "BUILD_ERROR: ${e.javaClass.simpleName}: ${e.message}\n" + readBounded(log)
        } finally {
            log.delete()
        }
    }

    private fun artifactEvidence(root: File, task: String, exitCode: Int): String {
        val relative = when (task) {
            "assembleDebug" -> "app/build/outputs/apk/debug/app-debug.apk"
            "assembleRelease" -> "app/build/outputs/apk/release/app-release.apk"
            else -> return ""
        }
        val receipt = runCatching { VerificationEvidence.buildReceipt(root, task, exitCode, relative) }.getOrNull()
            ?: return "\\nAPK_VERIFICATION=FAILED"
        return "\\nAPK_VERIFICATION=" + if (receipt.passed) "PASSED" else "FAILED" +
            "\\nAPK_PATH=" + (receipt.artifactPath ?: "missing") +
            "\\nAPK_SHA256=" + (receipt.artifactSha256 ?: "missing")
    }

    private fun readBounded(file: File): String {
        if (!file.isFile) return ""
        val length = file.length()
        if (length <= outputLimitChars) return file.readText()
        val half = (outputLimitChars / 2).coerceAtLeast(1)
        val prefix = ByteArray(half)
        val suffix = ByteArray(half)
        file.inputStream().use { input ->
            val prefixCount = input.read(prefix).coerceAtLeast(0)
            input.skip((length - half - prefixCount).coerceAtLeast(0))
            val suffixCount = input.read(suffix).coerceAtLeast(0)
            return prefix.copyOf(prefixCount).toString(Charsets.UTF_8) +
                "\n... [лог сокращён; всего $length байт] ...\n" +
                suffix.copyOf(suffixCount).toString(Charsets.UTF_8)
        }
    }

    private companion object {
        val ALLOWED_TASKS = setOf("assembleDebug", "assembleRelease", "testDebugUnitTest", "lintDebug")
    }
}
