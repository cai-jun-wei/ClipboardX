package com.clipboardx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetentionTest {
    private val day = 86_400_000L
    private val now = 100 * day

    private fun row(id: Long, ageDays: Long, fav: Boolean = false, pin: Boolean = false, group: Long? = null) =
        Retention.Row(id, fav, pin, group, now - ageDays * day)

    @Test
    fun prunesItemsOlderThanMaxDays() {
        val rows = listOf(row(1, 1), row(2, 31), row(3, 29))
        assertEquals(listOf(2L), Retention.selectForPruning(rows, RetentionPolicy(maxDays = 30, maxItems = 100), now))
    }

    @Test
    fun keepsOnlyTheNewestMaxItems() {
        val rows = (1L..10L).map { row(it, ageDays = 10 - it) } // id 10 is newest
        val pruned = Retention.selectForPruning(rows, RetentionPolicy(maxDays = 365, maxItems = 3), now)
        assertEquals((1L..7L).toList(), pruned.sorted())
    }

    @Test
    fun favoritesPinsAndGroupsAreExempt() {
        val rows = listOf(
            row(1, 400, fav = true),
            row(2, 400, pin = true),
            row(3, 400, group = 7),
            row(4, 400),
            row(5, 0),
        )
        val pruned = Retention.selectForPruning(rows, RetentionPolicy(maxDays = 30, maxItems = 1), now)
        assertEquals(listOf(4L), pruned)
    }

    @Test
    fun exemptItemsDoNotCountTowardsMaxItems() {
        val rows = listOf(row(1, 0, fav = true), row(2, 0, pin = true), row(3, 1), row(4, 2))
        val pruned = Retention.selectForPruning(rows, RetentionPolicy(maxDays = 30, maxItems = 2), now)
        assertTrue(pruned.isEmpty())
    }

    @Test
    fun maxItemBytes() {
        val p = RetentionPolicy(maxItemBytes = 10)
        assertTrue(Retention.tooLarge(11, p))
        assertTrue(!Retention.tooLarge(10, p))
    }
}
