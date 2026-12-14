package com.clipboardx.core

/** Port of `HistoryStore::prune_retention`'s selection rule. */
object Retention {
    data class Row(
        val id: Long,
        val isFavorite: Boolean,
        val pinned: Boolean,
        val groupId: Long?,
        val updatedAtMs: Long,
    ) {
        /** Favorites, pins and grouped items never expire. */
        val exempt: Boolean get() = isFavorite || pinned || groupId != null
    }

    /**
     * Returns the ids to delete: every non-exempt item older than `maxDays`, plus every
     * non-exempt item beyond the newest `maxItems` non-exempt items.
     */
    fun selectForPruning(rows: List<Row>, policy: RetentionPolicy, nowMs: Long): List<Long> {
        val cutoff = nowMs - policy.maxDays.toLong() * 86_400_000L
        val eligible = rows.filter { !it.exempt }
        val keep = eligible
            .sortedWith(compareByDescending<Row> { it.updatedAtMs }.thenByDescending { it.id })
            .take(maxOf(policy.maxItems, 0))
            .map { it.id }
            .toHashSet()
        return eligible.filter { it.updatedAtMs < cutoff || it.id !in keep }.map { it.id }
    }

    /** Whether a single new item is too large to keep (`max_item_bytes`). */
    fun tooLarge(byteSize: Long, policy: RetentionPolicy): Boolean = byteSize > policy.maxItemBytes
}
