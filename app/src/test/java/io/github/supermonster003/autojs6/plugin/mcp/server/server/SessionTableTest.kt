package io.github.supermonster003.autojs6.plugin.mcp.server.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bounded session table (roadmap P6): the ceiling evicts the oldest session, the idle sweep
 * finishes sessions that saw no request for the timeout, and the lookup stays O(1) so the
 * interceptors and the dump can ask it per request without walking every session.
 */
class SessionTableTest {

    private var now = 10_000L

    private fun table(limits: SessionLimits = SessionLimits()): Pair<SessionTable, MutableList<String>> {
        val evicted = mutableListOf<String>()
        val table = SessionTable(limits, clock = { now })
        table.onEvicted { id -> evicted += id }
        return table to evicted
    }

    @Test fun aRegistrationIsFoundByIdAndTheLookupStaysBounded() {
        val (table, _) = table()
        assertFalse(table.contains("session-a"))
        table.register("session-a")
        assertEquals(1, table.size)
        assertTrue(table.contains("session-a"))
        assertFalse(table.contains("missing"))
    }

    @Test fun theCeilingEvictsTheOldestRegistrationAndReportsIt() {
        val (table, evicted) = table(SessionLimits(maxSessions = 2))
        table.register("first")
        table.register("second")
        table.register("third")

        assertEquals(2, table.size)
        assertEquals(listOf("first"), evicted)
        assertFalse("the evicted id is forgotten", table.contains("first"))
        assertTrue(table.contains("second"))
        assertTrue(table.contains("third"))
    }

    @Test fun anIdleSessionIsReapedAndTheActiveOneSurvives() {
        val (table, evicted) = table(SessionLimits(idleTimeoutMs = 1_000L))
        table.register("idle")
        now += 500
        table.register("active")
        now += 600 // "idle" is 1_100 ms old, "active" only 600
        assertEquals(1, table.reap())

        assertEquals(listOf("idle"), evicted)
        assertTrue(table.contains("active"))
        assertFalse(table.contains("idle"))
    }

    @Test fun aTouchKeepsAnIdleSessionAlive() {
        val (table, evicted) = table(SessionLimits(idleTimeoutMs = 1_000L))
        table.register("kept")
        now += 900
        table.touch("kept")
        now += 900 // 1_800 since registration, but only 900 since the touch
        assertEquals(0, table.reap())
        assertTrue(evicted.isEmpty())
        assertTrue(table.contains("kept"))
    }

    @Test fun aSessionThatClosedItsOwnDeleteIsForgottenWithoutAnEviction() {
        val (table, evicted) = table()
        table.register("closed")
        table.removed("closed")
        assertEquals(0, table.size)
        assertTrue(evicted.isEmpty())
    }

    @Test fun theCapacityCheckIsFalseBelowTheCeilingAndTrueAtIt() {
        val (table, _) = table(SessionLimits(maxSessions = 2))
        assertFalse(table.isAtCapacity())
        table.register("one")
        assertFalse(table.isAtCapacity())
        table.register("two")
        assertTrue(table.isAtCapacity())
    }

    @Test fun clearingForgetsEverythingWithoutNotifying() {
        val (table, evicted) = table()
        table.register("one")
        table.register("two")
        table.clear()
        assertEquals(0, table.size)
        assertTrue(evicted.isEmpty())
    }

    @Test fun anUnregisteredIdIsIgnoredByTouchAndRemoval() {
        val (table, _) = table()
        table.touch("never-registered")
        table.removed("never-registered")
        assertEquals(0, table.size)
    }
}
