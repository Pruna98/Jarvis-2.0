package com.jarvis.ai

import org.junit.Assert.*
import org.junit.Test

class ModelDownloadProtocolTest {
    @Test fun parsesValidContentRange() {
        val range = ModelDownloadProtocol.parseContentRange("bytes 1048576-2097151/5027783488")
        assertNotNull(range)
        assertEquals(1_048_576L, range!!.start)
        assertEquals(2_097_151L, range.endInclusive)
        assertEquals(5_027_783_488L, range.total)
    }

    @Test fun rejectsMalformedOrImpossibleRanges() {
        assertNull(ModelDownloadProtocol.parseContentRange("bytes */5027783488"))
        assertNull(ModelDownloadProtocol.parseContentRange("bytes 9-4/5027783488"))
        assertNull(ModelDownloadProtocol.parseContentRange("bytes 0-5027783488/5027783488"))
        assertFalse(ModelDownloadProtocol.matchesRequestedRange("bytes 0-9/10", 10, 10))
    }

    @Test fun resumeNeverUsesUnsyncedTail() {
        assertEquals(8_388_608L, ModelDownloadProtocol.safeResumeOffset(9_000_000L, 8_388_608L))
        assertNull(ModelDownloadProtocol.safeResumeOffset(7_000_000L, 8_388_608L))
        assertNull(ModelDownloadProtocol.safeResumeOffset(7_000_000L, null))
        assertEquals(0L, ModelDownloadProtocol.safeResumeOffset(0L, null))
        assertEquals(8_388_608L, ModelDownloadProtocol.safeResumeOffset(8_388_608L, 8_388_608L))
    }

    @Test fun pinnedQwenArtifactHasExactIntegrityMetadata() {
        assertEquals(5_027_783_488L, QwenModelSpec.EXPECTED_BYTES)
        assertEquals(64, QwenModelSpec.SHA256.length)
        assertTrue(QwenModelSpec.DOWNLOAD_URL.contains("/resolve/7c41481f57cb95916b40956ab2f0b139b296d974/"))
    }
}
