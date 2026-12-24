package com.cocode.vcode.ide.ui.preview

import com.cocode.vcode.ide.core.console.ConsoleLogEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewConsoleFilterAndBufferTest {

    private fun sampleEntries(): List<ConsoleItem> = listOf(
        ConsoleItem(1L, ConsoleLogEntry.Level.LOG, "Boot complete", 100L, "main.js:1"),
        ConsoleItem(2L, ConsoleLogEntry.Level.INFO, "Connected to server", 200L, "net.js:18"),
        ConsoleItem(3L, ConsoleLogEntry.Level.WARN, "Deprecated API call", 300L, "app.js:42"),
        ConsoleItem(4L, ConsoleLogEntry.Level.ERROR, "TypeError: undefined is not a function", 400L, "app.js:99")
    )

    @Test
    fun filterMatchesLevelsSearchAndCombinedCriteria() {
        val all = sampleEntries()
        assertEquals(4, ConsoleLogBuffer.filter(all, ConsoleFilter.ALL, "").size)
        assertEquals(1, ConsoleLogBuffer.filter(all, ConsoleFilter.LOG, "").size)
        assertEquals(1, ConsoleLogBuffer.filter(all, ConsoleFilter.INFO, "").size)
        assertEquals(1, ConsoleLogBuffer.filter(all, ConsoleFilter.WARN, "").size)
        assertEquals(1, ConsoleLogBuffer.filter(all, ConsoleFilter.ERROR, "").size)

        val byMessage = ConsoleLogBuffer.filter(all, ConsoleFilter.ALL, "typeerror")
        assertEquals(1, byMessage.size)
        assertEquals(4L, byMessage.first().id)

        val bySource = ConsoleLogBuffer.filter(all, ConsoleFilter.ALL, "APP.JS:42")
        assertEquals(1, bySource.size)
        assertEquals(3L, bySource.first().id)

        val combined = ConsoleLogBuffer.filter(all, ConsoleFilter.ERROR, "app.js")
        assertEquals(1, combined.size)
        assertEquals(4L, combined.first().id)
        assertTrue(ConsoleLogBuffer.filter(all, ConsoleFilter.INFO, "app.js").isEmpty())
    }

    @Test
    fun bufferTracksCountsEvictionAndClearAccurately() {
        val buffer = ConsoleLogBuffer()
        buffer.enqueue(ConsoleLogEntry.Level.LOG, "l", 1L)
        buffer.enqueue(ConsoleLogEntry.Level.INFO, "i", 2L)
        buffer.enqueue(ConsoleLogEntry.Level.WARN, "w", 3L)
        buffer.enqueue(ConsoleLogEntry.Level.ERROR, "e", 4L)

        val initial = buffer.drainIntoDisplayed()
        assertEquals(4, initial.totalReceived)
        assertEquals(1, initial.warnCount)
        assertEquals(1, initial.errorCount)
        assertEquals(0, initial.omittedCount)

        // Push 305 more LOG entries to evict all 4 initial items (including the WARN and ERROR).
        for (idx in 0 until 305) {
            buffer.enqueue(ConsoleLogEntry.Level.LOG, "fill-$idx", 10L + idx)
        }
        val evicted = buffer.drainIntoDisplayed()
        assertEquals(ConsoleLogBuffer.MAX_CONSOLE_LINES, evicted.entries.size)
        assertEquals(309, evicted.totalReceived)
        assertEquals(9, evicted.omittedCount)
        assertEquals(0, evicted.warnCount)
        assertEquals(0, evicted.errorCount)

        buffer.clear()
        val cleared = buffer.snapshot()
        assertTrue(cleared.entries.isEmpty())
        assertEquals(0, cleared.omittedCount)
        assertEquals(0, cleared.warnCount)
        assertEquals(0, cleared.errorCount)
        assertEquals(0, cleared.totalReceived)
    }

    @Test
    fun replFlagsArePreservedThroughDrain() {
        val buffer = ConsoleLogBuffer()
        buffer.enqueue(ConsoleLogEntry.Level.LOG, "2 + 2", 10L, isReplInput = true)
        buffer.enqueue(ConsoleLogEntry.Level.INFO, "4", 11L, isReplResult = true)

        val snapshot = buffer.drainIntoDisplayed()
        assertEquals(2, snapshot.entries.size)
        assertTrue(snapshot.entries[0].isReplInput)
        assertFalse(snapshot.entries[0].isReplResult)
        assertFalse(snapshot.entries[1].isReplInput)
        assertTrue(snapshot.entries[1].isReplResult)
    }
}
