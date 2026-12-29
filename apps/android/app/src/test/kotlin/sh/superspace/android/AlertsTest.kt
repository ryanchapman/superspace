package sh.superspace.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlertsTest {
    private val calm = AlertState("a", waiting = 0, blockers = 3, goals = 1, goal = "finished")

    private fun change(needsYou: Boolean = false, clear: Boolean = false, goal: String? = null) =
        AlertChange(needsYou, clear, goal)

    @Test fun alertsOncePerNewBlocker() {
        val one = calm.copy(waiting = 1, blockers = 4)
        assertEquals(change(needsYou = true), alertChange(calm, one))
        assertEquals("a reconnect repeats nothing", change(), alertChange(one, one))
        val two = one.copy(waiting = 2, blockers = 5)
        assertEquals(change(needsYou = true), alertChange(one, two))
        assertEquals("one of two answered", change(), alertChange(two, two.copy(waiting = 1)))
        assertEquals(change(clear = true), alertChange(two, two.copy(waiting = 0)))
    }

    @Test fun catchesUpAfterBeingOffline() {
        assertEquals(change(needsYou = true), alertChange(calm, calm.copy(waiting = 1, blockers = 9)))
        assertEquals("came and went", change(clear = true), alertChange(calm, calm.copy(blockers = 9)))
        assertEquals(change(clear = true, goal = "attention"), alertChange(calm, calm.copy(goals = 2, goal = "attention")))
    }

    @Test fun startsOverWithARestartedHost() {
        assertEquals(change(needsYou = true), alertChange(calm, AlertState("b", 1, 0, 0, null)))
        assertEquals(change(clear = true), alertChange(calm, AlertState("b", 0, 0, 0, null)))
        assertEquals(change(needsYou = true), alertChange(null, AlertState("a", 2, 0, 0, null)))
    }

    @Test fun parsesTheStream() {
        val parser = EventParser()
        assertNull(parser.line(": ok"))
        assertNull(parser.line(""))
        assertNull(parser.line("event: alerts"))
        assertNull(parser.line("data: {\"waiting\":1}"))
        assertEquals("alerts" to "{\"waiting\":1}", parser.line(""))
        assertNull(parser.line(""))
    }
}
