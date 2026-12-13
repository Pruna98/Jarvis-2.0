package com.jarvis.ai

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class VerificationEvidenceTest {
    @Test fun noArtifactCannotPass() {
        assertFalse(VerificationReceipt("assembleDebug", 0, null, null, 1, null).passed)
    }

    @Test fun changedRevisionMakesReceiptStale() {
        val receipt = VerificationReceipt("assembleDebug", 0, "app.apk", "a".repeat(64), 1, "old")
        assertTrue(receipt.passed)
        assertFalse(VerificationEvidence.isCurrent(receipt, "new"))
    }

    @Test fun receiptHashesRealArtifactOnlyAfterZeroExit() {
        val root = Files.createTempDirectory("jarvis-evidence").toFile()
        try {
            val apk = java.io.File(root, "app/build/outputs/apk/debug/app-debug.apk")
            apk.parentFile?.mkdirs()
            apk.writeBytes(byteArrayOf(1, 2, 3, 4))
            val passed = VerificationEvidence.buildReceipt(root, "assembleDebug", 0,
                "app/build/outputs/apk/debug/app-debug.apk", "abc")
            assertTrue(passed.passed)
            assertEquals(64, passed.artifactSha256?.length)
            val failed = VerificationEvidence.buildReceipt(root, "assembleDebug", 1,
                "app/build/outputs/apk/debug/app-debug.apk", "abc")
            assertFalse(failed.passed)
        } finally { root.deleteRecursively() }
    }

    @Test fun redactKnownCredentialShapes() {
        val value = SecretRedactor.redact("Authorization: Bearer abcdefghijklmnop and sk-proj-abcdefghijklmnop")
        assertFalse(value.contains("abcdefghijklmnop"))
    }
}
