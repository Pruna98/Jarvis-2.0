package com.jarvis.ai

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class PassportTest {
    @Test fun staleAndTerminalEventsCannotAdvanceTask() {
        val queued = TaskState()
        val running = queued.transition(0, TaskState.Phase.RUNNING)
        val waiting = running.transition(1, TaskState.Phase.WAITING_APPROVAL)
        assertEquals(waiting, waiting.transition(1, TaskState.Phase.COMPLETED))
        assertEquals(waiting, waiting.transition(2, TaskState.Phase.COMPLETED))
        val cancelled = waiting.transition(2, TaskState.Phase.CANCELLED)
        assertEquals(TaskState.Phase.CANCELLED, cancelled.phase)
        assertEquals(cancelled, cancelled.transition(3, TaskState.Phase.RUNNING))
    }

    @Test fun exactRangeAndContentDigest() {
        assertTrue(VerifiedGguf.validRange("bytes 8-23/24", 8, 24))
        assertFalse(VerifiedGguf.validRange("bytes 7-23/24", 8, 24))
        assertFalse(VerifiedGguf.validRange("bytes 8-23/25", 8, 24))
        val f = File.createTempFile("gguf-test", ".bin")
        try {
            val payload = "GGUF".toByteArray() + byteArrayOf(3, 0, 0, 0) + ByteArray(16)
            f.writeBytes(payload)
            val hash = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
            assertEquals(3, VerifiedGguf.verify(f, 24, hash) { false })
            f.writeBytes(payload.copyOf().apply { this[23] = 4 })
            assertNull(VerifiedGguf.verify(f, 24, hash) { false })
            assertNull(VerifiedGguf.verify(f, 23, hash) { false })
        } finally { f.delete() }
    }

    @Test fun toolArgumentValidationAndIteration() = runBlocking {
        var count = 0
        val tools = LocalTools { name, args ->
            assertEquals("file_read", name)
            assertEquals("readme.md", args.getString("path"))
            count++
            "текст"
        }
        val result = tools.run("Прочитай readme") { input ->
            if (input.contains("result")) """{"answer":"прочитал"}"""
            else """{"tool":"file_read","args":{"path":"readme.md"}}"""
        }
        assertEquals("прочитал", result)
        assertEquals(1, count)
        tools.run("запрос") { """{"tool":"build_project","args":{"task":"assembleRelease"}}""" }
        tools.run("запрос") { """{"tool":"file_read","args":{"path":"readme.md","extra":"a"}}""" }
        tools.run("запрос") { """{"tool":"file_read","args":{"path":"readme.md"}} garbage""" }
        assertEquals(1, count)
    }
}
