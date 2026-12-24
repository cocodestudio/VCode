package com.cocode.vcode.ide.ui.preview

import com.cocode.vcode.ide.core.console.ConsoleLogEntry
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Immutable console row rendered inside the preview console list.
 */
data class ConsoleItem(
    val id: Long,
    val level: ConsoleLogEntry.Level,
    val message: String,
    val timestampMs: Long,
    val source: String = "",
    val isReplInput: Boolean = false,
    val isReplResult: Boolean = false
)

/**
 * Immutable UI snapshot emitted after draining the pending console queue.
 */
data class ConsoleSnapshot(
    val entries: List<ConsoleItem> = emptyList(),
    val omittedCount: Int = 0,
    val errorCount: Int = 0,
    val warnCount: Int = 0,
    val totalReceived: Int = 0
)

/**
 * Thread-safe bounded ring buffer and pending queue that coalesces preview console floods
 * off the UI layout path while keeping counts accurate for badge counters and omitted notices.
 */
class ConsoleLogBuffer(
    private val maxLines: Int = MAX_CONSOLE_LINES,
    private val maxMessageLength: Int = MAX_MESSAGE_LENGTH,
    private val maxPendingLogs: Int = MAX_PENDING_LOGS
) {
    private val pending = ConcurrentLinkedQueue<ConsoleItem>()
    private val pendingSize = AtomicInteger(0)
    private val droppedPending = AtomicInteger(0)
    private val nextId = AtomicLong(1L)

    // Guarded by synchronized(stateLock) so callers can drain/clear safely from any thread.
    private val stateLock = Any()
    private val displayed = ArrayDeque<ConsoleItem>(maxLines)
    private var totalReceived = 0
    private var evictedCount = 0
    private var errorCount = 0
    private var warnCount = 0

    fun enqueue(
        level: ConsoleLogEntry.Level,
        message: String?,
        timestampMs: Long = System.currentTimeMillis(),
        source: String = "",
        isReplInput: Boolean = false,
        isReplResult: Boolean = false
    ): Boolean {
        if (pendingSize.get() >= maxPendingLogs) {
            droppedPending.incrementAndGet()
            return false
        }
        val item = ConsoleItem(
            id = nextId.getAndIncrement(),
            level = level,
            message = truncateMessage(message, maxMessageLength),
            timestampMs = if (timestampMs > 0L) timestampMs else System.currentTimeMillis(),
            source = source,
            isReplInput = isReplInput,
            isReplResult = isReplResult
        )
        pendingSize.incrementAndGet()
        pending.offer(item)
        return true
    }

    fun drainIntoDisplayed(): ConsoleSnapshot {
        val dropped = droppedPending.getAndSet(0)
        synchronized(stateLock) {
            if (dropped > 0) {
                evictedCount += dropped
                totalReceived += dropped
            }
            while (true) {
                val item = pending.poll() ?: break
                pendingSize.decrementAndGet()
                totalReceived++
                if (displayed.size >= maxLines) {
                    val removed = displayed.pollFirst()
                    evictedCount++
                    if (removed != null && !removed.isReplInput) {
                        if (removed.level == ConsoleLogEntry.Level.ERROR && errorCount > 0) errorCount--
                        if (removed.level == ConsoleLogEntry.Level.WARN && warnCount > 0) warnCount--
                    }
                }
                displayed.addLast(item)
                if (!item.isReplInput) {
                    when (item.level) {
                        ConsoleLogEntry.Level.ERROR -> errorCount++
                        ConsoleLogEntry.Level.WARN -> warnCount++
                        else -> Unit
                    }
                }
            }
            return ConsoleSnapshot(
                entries = ArrayList(displayed),
                omittedCount = evictedCount,
                errorCount = errorCount,
                warnCount = warnCount,
                totalReceived = totalReceived
            )
        }
    }

    fun snapshot(): ConsoleSnapshot = synchronized(stateLock) {
        ConsoleSnapshot(
            entries = ArrayList(displayed),
            omittedCount = evictedCount,
            errorCount = errorCount,
            warnCount = warnCount,
            totalReceived = totalReceived
        )
    }

    fun clear() {
        while (pending.poll() != null) {
            pendingSize.decrementAndGet()
        }
        droppedPending.set(0)
        synchronized(stateLock) {
            displayed.clear()
            totalReceived = 0
            evictedCount = 0
            errorCount = 0
            warnCount = 0
        }
    }

    companion object {
        const val MAX_CONSOLE_LINES = 300
        const val MAX_MESSAGE_LENGTH = 2_000
        const val MAX_PENDING_LOGS = 600
        const val FLUSH_INTERVAL_MS = 50L
        const val TRUNCATED_SUFFIX = "… (truncated)"

        @JvmStatic
        fun truncateMessage(raw: String?, maxLength: Int = MAX_MESSAGE_LENGTH): String {
            if (raw == null) return ""
            if (raw.length <= maxLength) return raw
            val keep = (maxLength - TRUNCATED_SUFFIX.length).coerceAtLeast(0)
            return raw.substring(0, keep) + TRUNCATED_SUFFIX
        }

        @JvmStatic
        fun filter(
            entries: List<ConsoleItem>,
            levelFilter: ConsoleFilter,
            searchQuery: String
        ): List<ConsoleItem> {
            val query = searchQuery.trim()
            val hasQuery = query.isNotEmpty()
            if (levelFilter == ConsoleFilter.ALL && !hasQuery) return entries
            return entries.filter { item ->
                val matchesLevel = when (levelFilter) {
                    ConsoleFilter.ALL -> true
                    ConsoleFilter.LOG -> item.level == ConsoleLogEntry.Level.LOG
                    ConsoleFilter.INFO -> item.level == ConsoleLogEntry.Level.INFO
                    ConsoleFilter.WARN -> item.level == ConsoleLogEntry.Level.WARN
                    ConsoleFilter.ERROR -> item.level == ConsoleLogEntry.Level.ERROR
                }
                if (!matchesLevel) return@filter false
                if (!hasQuery) return@filter true
                item.message.contains(query, ignoreCase = true) ||
                    item.source.contains(query, ignoreCase = true)
            }
        }
    }
}
