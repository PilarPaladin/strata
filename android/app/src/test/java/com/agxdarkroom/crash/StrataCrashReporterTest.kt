package com.agxdarkroom.crash

import org.junit.Assert.assertTrue
import org.junit.Test

class StrataCrashReporterTest {

    @Test
    fun `formats readable plain-English summaries and causes for OOM, security, and generic errors`() {
        val oom = RuntimeException("wrapper", OutOfMemoryError("Failed to allocate 64MB bitmap"))
        assertTrue(StrataCrashReporter.buildPlainEnglishSummary(oom).contains("memory", ignoreCase = true))
        assertTrue(StrataCrashReporter.buildReadableCause(oom).contains("OutOfMemoryError"))
        assertTrue(StrataCrashReporter.formatNonFatalMessage("Preview failed", oom).contains("Out of memory"))

        val sec = SecurityException("Permission denied for DNG")
        assertTrue(StrataCrashReporter.buildPlainEnglishSummary(sec).contains("permission", ignoreCase = true))
        assertTrue(StrataCrashReporter.formatNonFatalMessage("Import failed", sec).contains("permission", ignoreCase = true))

        val generic = IllegalStateException("Pipeline busy")
        assertTrue(StrataCrashReporter.buildReadableCause(generic).contains("Pipeline busy"))
        assertTrue(StrataCrashReporter.formatNonFatalMessage("Export failed", generic).contains("Pipeline busy"))
    }
}
