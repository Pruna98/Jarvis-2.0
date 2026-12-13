package com.jarvis.ai

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class BuildProcessRunnerTest {
    private fun script(root: File, body: String): File {
        val file = File(root, "gradlew")
        file.writeText("#!/bin/sh\n$body\n")
        file.setExecutable(true)
        return file
    }

    @Test fun rejectsTasksOutsideAllowlist() {
        val root = Files.createTempDirectory("jarvis-build-test").toFile()
        try {
            script(root, "exit 0")
            val result = runCatching { BuildProcessRunner().run(root, "clean") }
            assertTrue(result.isFailure)
        } finally { root.deleteRecursively() }
    }

    @Test fun returnsExitCodeAndOutput() {
        val root = createTempDir(prefix = "jarvis-build-test")
        try {
            script(root, "echo build-ok\nexit 0")
            val result = BuildProcessRunner().run(root, "assembleDebug")
            assertTrue(result.contains("BUILD_EXIT_CODE=0"))
            assertTrue(result.contains("build-ok"))
        } finally { root.deleteRecursively() }
    }

    @Test fun timeoutIsAppliedBeforeReadingOutput() {
        val root = createTempDir(prefix = "jarvis-build-test")
        try {
            script(root, "i=0; while [ \$i -lt 10000 ]; do echo line-\$i; i=$((i+1)); done; sleep 5")
            val start = System.nanoTime()
            val result = BuildProcessRunner(TimeUnit.MILLISECONDS.toMillis(150), 1024)
                .run(root, "assembleDebug")
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            assertTrue(result.contains("BUILD_TIMEOUT"))
            assertTrue("runner exceeded bounded timeout: $elapsed ms", elapsed < 4000)
        } finally { root.deleteRecursively() }
    }
}
