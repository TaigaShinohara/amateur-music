package com.taigashinohara.amateurmusic

import com.taigashinohara.amateurmusic.playback.QueueState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The queue model (baseline check #13–#16, v0.9.0): every edit returns
 * the player primitive the host must apply, so the model math is
 * verified here on the JVM.
 */
class QueueStateTest {

    private fun queueOf(vararg ids: String) = QueueState().apply { setAll(ids.toList()) }

    @Test
    fun setAllDeduplicates() {
        val q = queueOf("a", "b", "a")
        assertEquals(listOf("a", "b"), q.ids)
    }

    @Test
    fun moveSwapsAndReportsPrimitive() {
        val q = queueOf("a", "b", "c")
        val edit = q.move(0, 2)
        assertEquals(QueueState.Edit.Move(0, 2), edit)
        assertEquals(listOf("b", "c", "a"), q.ids)
        // Out of range / same index are no-ops.
        assertEquals(QueueState.Edit.None, q.move(0, 5))
        assertEquals(QueueState.Edit.None, q.move(1, 1))
    }

    @Test
    fun removeAtReportsPrimitive() {
        val q = queueOf("a", "b", "c")
        assertEquals(QueueState.Edit.Remove(1), q.removeAt(1))
        assertEquals(listOf("a", "c"), q.ids)
        assertEquals(QueueState.Edit.None, q.removeAt(9))
    }

    @Test
    fun insertNextLandsDirectlyAfterCurrent() {
        val q = queueOf("a", "b", "c")
        val edit = q.insertNext("x", currentIndex = 0)
        assertEquals(QueueState.Edit.Insert(1, "x"), edit)
        assertEquals(listOf("a", "x", "b", "c"), q.ids)
    }

    @Test
    fun insertNextMovesExistingIdInsteadOfDuplicating() {
        // Later item pulled up to just after the current one.
        val q = queueOf("a", "b", "c", "d")
        assertEquals(QueueState.Edit.Move(3, 1), q.insertNext("d", currentIndex = 0))
        assertEquals(listOf("a", "d", "b", "c"), q.ids)
        // Earlier item pushed down to just after the current one.
        val q2 = queueOf("a", "b", "c", "d")
        assertEquals(QueueState.Edit.Move(0, 2), q2.insertNext("a", currentIndex = 2))
        assertEquals(listOf("b", "c", "a", "d"), q2.ids)
    }

    @Test
    fun insertNextForCurrentItemOrEmptyQueueIsNoOp() {
        val q = queueOf("a", "b")
        assertEquals(QueueState.Edit.None, q.insertNext("a", currentIndex = 0))
        assertEquals(listOf("a", "b"), q.ids)
        assertEquals(QueueState.Edit.None, QueueState().insertNext("x", currentIndex = 0))
    }

    @Test
    fun appendLaterAddsOrMovesToEnd() {
        val q = queueOf("a", "b")
        assertEquals(QueueState.Edit.Insert(2, "x"), q.appendLater("x"))
        assertEquals(listOf("a", "b", "x"), q.ids)
        assertEquals(QueueState.Edit.Move(0, 2), q.appendLater("a"))
        assertEquals(listOf("b", "x", "a"), q.ids)
        // Already last: no-op. Empty queue: no-op (caller plays directly).
        assertEquals(QueueState.Edit.None, q.appendLater("a"))
        assertEquals(QueueState.Edit.None, QueueState().appendLater("x"))
    }

    @Test
    fun serializeRoundTrips() {
        val q = queueOf("ver-1", "ver-2", "ver-3")
        assertEquals("ver-1,ver-2,ver-3", q.serialize())
        assertEquals(
            listOf("ver-1", "ver-2", "ver-3"),
            QueueState.deserialize(q.serialize()),
        )
        assertTrue(QueueState.deserialize(null).isEmpty())
        assertTrue(QueueState.deserialize("").isEmpty())
        assertEquals("", QueueState().serialize())
    }
}
