package com.clipboardx.core

import com.clipboardx.core.NewItemsTracker.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class NewItemsTrackerTest {
    private fun clip(id: Long, at: Long, kind: ClipKind = ClipKind.Text) = ClipSummary(
        id = id, contentHash = "h$id", kind = kind, subtype = SmartSubtype.Plain, previewText = "#$id",
        createdAtMs = at, updatedAtMs = at,
    )

    private val none: (ClipSummary) -> Boolean = { false }
    private val base = listOf(clip(3, 300), clip(2, 200), clip(1, 100))

    @Test
    fun firstListIsBaselineNotNew() {
        val t = NewItemsTracker()
        assertEquals(Decision.None, t.onList("all", base, atTop = false, isLocal = none))
        assertEquals(0, t.pendingCount)
    }

    @Test
    fun atTopKeepsPinnedToTop() {
        val t = NewItemsTracker()
        t.onList("all", base, atTop = true, isLocal = none)
        assertEquals(Decision.ScrollToTop, t.onList("all", listOf(clip(4, 400)) + base, atTop = true, isLocal = none))
        assertEquals(0, t.pendingCount)
    }

    @Test
    fun scrolledDownCountsNewItemsAndAccumulates() {
        val t = NewItemsTracker()
        t.onList("all", base, atTop = false, isLocal = none)
        val l1 = listOf(clip(5, 500), clip(4, 400)) + base
        assertEquals(Decision.ShowPill(2), t.onList("all", l1, atTop = false, isLocal = none))
        val l2 = listOf(clip(6, 600)) + l1
        assertEquals(Decision.ShowPill(3), t.onList("all", l2, atTop = false, isLocal = none))
        // An unrelated re-emit (e.g. favourite toggled) keeps the count, not doubles it.
        assertEquals(Decision.ShowPill(3), t.onList("all", l2, atTop = false, isLocal = none))
    }

    @Test
    fun recopiedOldItemCountsOnce() {
        val t = NewItemsTracker()
        t.onList("all", base, atTop = false, isLocal = none)
        val bumped = listOf(clip(1, 900), clip(3, 300), clip(2, 200))
        assertEquals(Decision.ShowPill(1), t.onList("all", bumped, atTop = false, isLocal = none))
    }

    @Test
    fun newRowWithOlderRemoteClockStillCounts() {
        val t = NewItemsTracker()
        t.onList("all", base, atTop = false, isLocal = none)
        // Desktop clock behind the phone: timestamp older than what we saw, but a new row id.
        assertEquals(Decision.ShowPill(1), t.onList("all", base + clip(4, 250), atTop = false, isLocal = none))
    }

    @Test
    fun markAllSeenDismisses() {
        val t = NewItemsTracker()
        t.onList("all", base, atTop = false, isLocal = none)
        val l1 = listOf(clip(4, 400)) + base
        t.onList("all", l1, atTop = false, isLocal = none)
        t.markAllSeen(l1)
        assertEquals(0, t.pendingCount)
        assertEquals(Decision.None, t.onList("all", l1, atTop = false, isLocal = none))
    }

    @Test
    fun filterOrSearchChangeResets() {
        val t = NewItemsTracker()
        t.onList("all", base, atTop = false, isLocal = none)
        t.onList("all", listOf(clip(4, 400)) + base, atTop = false, isLocal = none)
        assertEquals(1, t.pendingCount)
        // Switching tab: a whole new set of rows is not "new".
        val images = listOf(clip(10, 1000, ClipKind.Image), clip(9, 50, ClipKind.Image))
        assertEquals(Decision.None, t.onList("image|", images, atTop = false, isLocal = none))
        assertEquals(0, t.pendingCount)
    }

    @Test
    fun countsOnlyRowsInTheFilteredList() {
        val t = NewItemsTracker()
        val all = base
        val textOnly = { l: List<ClipSummary> -> l.filter { it.kind == ClipKind.Text } }
        t.onList("text", textOnly(all), atTop = false, isLocal = none)
        val next = listOf(clip(6, 600, ClipKind.Image), clip(5, 500), clip(4, 400, ClipKind.Image)) + all
        assertEquals(Decision.ShowPill(1), t.onList("text", textOnly(next), atTop = false, isLocal = none))
    }

    @Test
    fun localItemScrollsToTopWithoutPill() {
        val t = NewItemsTracker()
        t.onList("all", base, atTop = false, isLocal = none)
        val l1 = listOf(clip(4, 400)) + base
        assertEquals(Decision.ScrollToTop, t.onList("all", l1, atTop = false, isLocal = { it.id == 4L }))
        assertEquals(0, t.pendingCount)
    }

    @Test
    fun deletedPendingRowDropsFromCount() {
        val t = NewItemsTracker()
        t.onList("all", base, atTop = false, isLocal = none)
        t.onList("all", listOf(clip(5, 500), clip(4, 400)) + base, atTop = false, isLocal = none)
        assertEquals(Decision.ShowPill(1), t.onList("all", listOf(clip(4, 400)) + base, atTop = false, isLocal = none))
        assertEquals(Decision.None, t.onList("all", base, atTop = false, isLocal = none))
    }

    @Test
    fun emptyLoadingListIsNotABaseline() {
        val t = NewItemsTracker()
        // History flow starts empty, then the real rows arrive with a restored scroll position.
        assertEquals(Decision.None, t.onList("all", emptyList(), atTop = false, isLocal = none))
        assertEquals(Decision.None, t.onList("all", base, atTop = false, isLocal = none))
        assertEquals(Decision.ShowPill(1), t.onList("all", listOf(clip(4, 400)) + base, atTop = false, isLocal = none))
    }
}
