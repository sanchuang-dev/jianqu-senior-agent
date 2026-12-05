package cn.sanchuang.jianqu.admission

import org.junit.Assert.*
import org.junit.Test

class RentalOrderJournalTest {
    private val plan = "00000000-0000-4000-8000-000000000001"
    private val key = "00000000-0000-4000-8000-000000000002"
    private val order = "00000000-0000-4000-8000-000000000003"
    private var stored: String? = null
    private var fail = false
    private fun journal() = RentalOrderJournal({ stored }) { value ->
        if (fail) false else { stored = value; true }
    }

    @Test fun unknownWriteRetainsPlanAndKeyAcrossRestart() {
        val pending = RentalOrderJournal.Pending(plan, key)
        assertTrue(journal().begin(pending))
        assertEquals(pending, journal().current())
        assertFalse(journal().begin(pending.copy(key = order)))
        assertTrue(journal().accept(order, false))
        assertEquals(RentalOrderJournal.Active(order), journal().current())
        assertFalse(journal().accept(key, false))
        assertTrue(journal().accept(order, true))
        assertNull(journal().current())
    }

    @Test fun failedPersistenceNeverLosesDurableRecoveryRecord() {
        val pending = RentalOrderJournal.Pending(plan, key)
        fail = true
        assertFalse(journal().begin(pending))
        assertNull(journal().current())
        fail = false
        assertTrue(journal().begin(pending))
        fail = true
        assertFalse(journal().accept(order, false))
        assertEquals(pending, journal().current())
    }

    @Test(expected = IllegalArgumentException::class)
    fun malformedJournalFailsClosed() {
        stored = "pending|broken"
        journal().current()
    }
}
