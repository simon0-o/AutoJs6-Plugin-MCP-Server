package io.github.supermonster003.autojs6.plugin.mcp.server.server

import java.util.concurrent.CopyOnWriteArrayList

/**
 * The ceilings of one listener's session table. A client that initializes and then goes away
 * without a `DELETE` leaves its session behind, so without a bound a client that reconnects
 * often would accumulate sessions until the process runs out of memory; a reconnect that first
 * sends `DELETE` never raises the count at all, [maxSessions] only has to absorb the clients
 * that skip it. A session that sees no traffic for [idleTimeoutMs] is finished and forgotten,
 * whatever its client is doing.
 */
data class SessionLimits(
    val maxSessions: Int = DEFAULT_MAX_SESSIONS,
    val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
) {
    init {
        require(maxSessions > 0) { "maxSessions must be positive" }
        require(idleTimeoutMs > 0) { "idleTimeoutMs must be positive" }
    }

    companion object {

        /**
         * Sessions kept at once. A single agent uses one or two and a handful of clients stay far
         * below this; the ceiling only stops a reconnect loop from growing the table without end.
         */
        const val DEFAULT_MAX_SESSIONS = 64

        /** A session with no request for this long is finished and forgotten. */
        const val DEFAULT_IDLE_TIMEOUT_MS = 30L * 60L * 1_000L
    }
}

/** The activity and order of one session; only read and written under the table's lock. */
private class SessionEntry(var lastActivityAt: Long, var sequence: Long)

/**
 * The bounded session table of one listener (roadmap P6): a session is remembered per
 * `Mcp-Session-Id`, its last activity is stamped on every request, and one that stays idle past
 * [SessionLimits.idleTimeoutMs] or that falls off the end of [SessionLimits.maxSessions] is
 * reported to the [onEvicted] listeners and forgotten here.
 *
 * The mount owns the transports behind the ids, so it adds the listener that closes an evicted
 * session; [McpHttpServer] owns the table itself, sweeps it for idle sessions and reads [size] for
 * the status. Reaping and eviction drop the entry first and hand the id to the listeners
 * afterwards, so no listener runs while the table lock is held.
 */
internal class SessionTable(
    private val limits: SessionLimits = SessionLimits(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {

    private val entries = LinkedHashMap<String, SessionEntry>()
    private var nextSequence = 0L

    /** Every listener that wants the id of a session the table dropped; the mount adds its own. */
    private val evictionListeners = CopyOnWriteArrayList<(String) -> Unit>()

    /**
     * Registers a listener for ids the table drops (idle timeout or the ceiling). The mount adds
     * the handler that closes the session's transport; more than one listener is fine, so a
     * diagnostic listener (the status log) and the mount's own can both be present.
     */
    fun onEvicted(listener: (String) -> Unit) {
        evictionListeners += listener
    }

    private fun notifyEvicted(sessionId: String) {
        evictionListeners.forEach { listener -> runCatching { listener(sessionId) } }
    }

    /** The ceiling this table was built with, for the status dump. */
    val limit: Int get() = limits.maxSessions

    val size: Int get() = synchronized(entries) { entries.size }

    /** True when [sessionId] is a live entry of this table. */
    fun contains(sessionId: String): Boolean = synchronized(entries) { sessionId in entries }

    /** Marks [sessionId] as seen now; ids the listener never registered are ignored. */
    fun touch(sessionId: String?) {
        if (sessionId.isNullOrEmpty()) return
        val now = clock()
        synchronized(entries) { entries[sessionId]?.lastActivityAt = now }
    }

    /** Registers a session the SDK created on `initialize`, evicting the oldest at the ceiling. */
    fun register(sessionId: String) {
        val evicted = synchronized(entries) {
            entries[sessionId] = SessionEntry(clock(), nextSequence++)
            if (entries.size <= limits.maxSessions) {
                null
            } else {
                entries.entries.minByOrNull { it.value.sequence }?.key
                    ?.takeIf { it != sessionId }
                    ?.also { entries.remove(it) }
            }
        }
        evicted?.let(::notifyEvicted)
    }

    /** Forgets [sessionId] when its own `DELETE` closed it; the SDK already dropped its session. */
    fun removed(sessionId: String) {
        synchronized(entries) { entries.remove(sessionId) }
    }

    /** Forgets every session without closing anything; the listener stopped and owns the close. */
    fun clear() {
        synchronized(entries) { entries.clear() }
    }

    /** True when a new session would not fit without an eviction. */
    fun isAtCapacity(): Boolean = synchronized(entries) { entries.size >= limits.maxSessions }

    /** Evicts the oldest registered session; false when the table is empty. */
    fun evictOldest(): Boolean {
        val evicted = synchronized(entries) {
            entries.entries.minByOrNull { it.value.sequence }?.key?.also { entries.remove(it) }
        }
        return evicted?.let { id -> notifyEvicted(id); true } ?: false
    }

    /** Finishes and forgets every session idle for longer than the timeout; returns how many. */
    fun reap(): Int {
        val now = clock()
        val stale = synchronized(entries) {
            val expired = entries.entries.filter { now - it.value.lastActivityAt >= limits.idleTimeoutMs }.map { it.key }
            expired.forEach { entries.remove(it) }
            expired
        }
        stale.forEach(::notifyEvicted)
        return stale.size
    }
}
