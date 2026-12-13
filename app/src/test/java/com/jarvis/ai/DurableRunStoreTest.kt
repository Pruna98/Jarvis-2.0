package com.jarvis.ai

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class DurableRunStoreTest {
    @Test fun savesAndRestoresRunExactly() {
        val dir = Files.createTempDirectory("jarvis-runs").toFile()
        try {
            val store = DurableRunStore(dir)
            val initial = TaskOrchestrator.create("run-1", "Inspect and patch", listOf(
                PlannedStep("inspect", "Inspect", "workspace.read", false, "Report findings"),
                PlannedStep("patch", "Patch", "workspace.write", true, "Tests pass")
            ), 100)
            val running = (TaskOrchestrator.start(initial, 101) as RunTransition.Accepted).snapshot
            store.save(running)
            assertEquals(running, store.load("run-1"))
            assertEquals(listOf(running), store.list())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun rejectsTraversalAndCorruptFiles() {
        val dir = Files.createTempDirectory("jarvis-runs").toFile()
        try {
            val store = DurableRunStore(dir)
            try {
                store.load("../outside")
                fail("Traversal ID must be rejected")
            } catch (_: IllegalArgumentException) { }
            val file = java.io.File(dir, "bad.run")
            file.writeBytes(byteArrayOf(1, 2, 3, 4))
            try {
                store.load("bad")
                fail("Corrupt snapshot must be rejected")
            } catch (_: IllegalArgumentException) { }
        } finally {
            dir.deleteRecursively()
        }
    }
}
