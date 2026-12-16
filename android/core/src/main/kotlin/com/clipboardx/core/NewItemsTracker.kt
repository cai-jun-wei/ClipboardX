package com.clipboardx.core

/**
 * Decides what the main list does when its (filtered) rows change: stay pinned to the top, jump to
 * the top, or show the 「↑ N 条新内容」 pill. Pure so it can be unit-tested without Compose.
 *
 * An item is *new* when it is newer than the newest item the user had seen: a larger
 * [ClipSummary.updatedAtMs] (new copy, or an old clip copied again) or a larger
 * [ClipSummary.id] (a fresh row whose timestamp came from another device's clock).
 *
 * The baseline resets whenever [viewKey] changes (another filter tab, search query or group), so
 * rows that merely enter the list because the filter changed are never counted.
 * An empty list is not a baseline: rows that fill it later are visible anyway.
 */
class NewItemsTracker {
    sealed interface Decision {
        /** Nothing to do. */
        data object None : Decision

        /** Bring the newest rows into view (user was at the top, or created the item here). */
        data object ScrollToTop : Decision

        /** User is scrolled down: show the pill with [count] unseen new rows. */
        data class ShowPill(val count: Int) : Decision
    }

    private var viewKey: Any? = null
    private var initialized = false
    private var seenUpdatedAt = Long.MIN_VALUE
    private var seenId = Long.MIN_VALUE
    private val pending = LinkedHashSet<Long>()

    /** Unseen new rows still present in the last list. */
    val pendingCount: Int get() = pending.size

    /**
     * Feed every new filtered list.
     * @param atTop whether the list was scrolled to the very top *before* this list is applied.
     * @param isLocal whether a row was created on this phone (the + button, a local copy).
     */
    fun onList(viewKey: Any?, list: List<ClipSummary>, atTop: Boolean, isLocal: (ClipSummary) -> Boolean): Decision {
        // An empty baseline (history still loading, or nothing matched) has nothing to be "newer"
        // than, so the first non-empty list becomes the baseline instead of all counting as new.
        if (!initialized || viewKey != this.viewKey || seenId == Long.MIN_VALUE) {
            this.viewKey = viewKey
            markAllSeen(list)
            return Decision.None
        }
        val fresh = list.filter { it.updatedAtMs > seenUpdatedAt || it.id > seenId }
        val ids = list.mapTo(HashSet()) { it.id }
        pending.retainAll(ids)
        if (fresh.isEmpty()) {
            return if (pending.isEmpty()) Decision.None else Decision.ShowPill(pending.size)
        }
        if (atTop || fresh.any(isLocal)) {
            markAllSeen(list)
            return Decision.ScrollToTop
        }
        advance(fresh)
        for (s in fresh) pending.add(s.id)
        return Decision.ShowPill(pending.size)
    }

    /** The user saw the top of the list (tapped the pill or scrolled back up). */
    fun markAllSeen(list: List<ClipSummary>) {
        initialized = true
        pending.clear()
        advance(list)
    }

    private fun advance(list: List<ClipSummary>) {
        for (s in list) {
            if (s.updatedAtMs > seenUpdatedAt) seenUpdatedAt = s.updatedAtMs
            if (s.id > seenId) seenId = s.id
        }
    }
}
