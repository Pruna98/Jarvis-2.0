package com.jarvis.ai

internal data class ContentByteRange(val start: Long, val endInclusive: Long, val total: Long)

/** Pure protocol helpers kept separate so the resume rules can be unit-tested. */
internal object ModelDownloadProtocol {
    private val rangePattern = Regex("bytes (\\d+)-(\\d+)/(\\d+)")

    fun parseContentRange(header: String): ContentByteRange? {
        val match = rangePattern.matchEntire(header.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: return null
        if (start < 0L || end < start || total <= end) return null
        return ContentByteRange(start, end, total)
    }

    /** Returns only a byte count known to have been fsynced, or null if metadata is unsafe. */
    fun safeResumeOffset(fileLength: Long, durableOffset: Long?): Long? {
        if (fileLength < 0L) return null
        if (fileLength == 0L) return 0L
        if (durableOffset == null || durableOffset < 0L) return null
        // A file shorter than its last committed fsync checkpoint indicates an inconsistent
        // checkpoint/filesystem state. Do not guess that the remaining prefix is trustworthy.
        if (fileLength < durableOffset) return null
        return durableOffset
    }

    fun matchesRequestedRange(header: String, requestedOffset: Long, expectedTotal: Long): Boolean {
        val range = parseContentRange(header) ?: return false
        return range.start == requestedOffset && range.total == expectedTotal
    }
}
