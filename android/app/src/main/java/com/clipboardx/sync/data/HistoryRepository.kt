package com.clipboardx.sync.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.room.withTransaction
import com.clipboardx.core.CbxArchive
import com.clipboardx.core.CbxBundle
import com.clipboardx.core.CbxGroup
import com.clipboardx.core.CbxItem
import com.clipboardx.core.CbxVaultEntry
import com.clipboardx.core.ClipKind
import com.clipboardx.core.ClipSummary
import com.clipboardx.core.FilterTab
import com.clipboardx.core.Hashing
import com.clipboardx.core.Inspector
import com.clipboardx.core.PinMove
import com.clipboardx.core.PinyinIndex
import com.clipboardx.core.Retention
import com.clipboardx.core.RetentionPolicy
import com.clipboardx.core.Search
import com.clipboardx.core.SmartSubtype
import com.clipboardx.sync.ClipPayload
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** Counts reported after a `.cbx` export or import (desktop `CbxExportStats` / `CbxImportStats`). */
data class CbxStats(val history: Int, val skipped: Int, val groups: Int, val vault: Int, val encrypted: Boolean)

/**
 * History store: Room rows + content-addressed blobs (`files/blobs/<2 hex>/<sha256>`).
 * Ingestion follows `ClipboardService::ingest_event` (size guard, inspection, pinyin index,
 * SHA-256 dedup that bumps the existing row), and pins/retention follow `HistoryStore`.
 */
class HistoryRepository(private val context: Context, val db: ClipDatabase) {
    private val dao = db.clips()
    private val blobDir = File(context.filesDir, "blobs")

    companion object {
        const val INLINE_TEXT_LIMIT_BYTES = 64 * 1024
        const val PREVIEW_TRUNCATE_CHARS = 240
        private const val THUMB_MAX_EDGE = 320

        fun truncatePreview(s: String): String {
            val n = s.trim()
            val cps = n.codePointCount(0, n.length)
            if (cps <= PREVIEW_TRUNCATE_CHARS) return n
            return n.substring(0, n.offsetByCodePoints(0, PREVIEW_TRUNCATE_CHARS)) + "…"
        }

        fun formatBytes(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
            else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
        }
    }

    val candidates: Flow<List<com.clipboardx.core.SearchCandidate>> =
        dao.observeCandidates().map { rows -> rows.map { it.toCandidate() } }
    val groups: Flow<List<GroupEntity>> = dao.observeGroups()
    val count: Flow<Int> = dao.observeCount()

    fun observe(id: Long): Flow<ClipEntity?> = dao.observe(id)
    suspend fun get(id: Long): ClipEntity? = dao.get(id)

    // ---------------- blobs ----------------

    fun blobFile(hash: String): File = File(File(blobDir, hash.take(2)), hash)

    fun putBlob(bytes: ByteArray): String {
        val hash = Hashing.sha256Hex(bytes)
        val f = blobFile(hash)
        if (!f.exists()) {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "$hash.tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(f)
        }
        return hash
    }

    fun readBlob(hash: String): ByteArray? = blobFile(hash).takeIf { it.exists() }?.readBytes()

    private suspend fun gcBlob(hash: String?) {
        if (hash == null) return
        if (dao.blobRefCount(hash) == 0) blobFile(hash).delete()
    }

    fun blobBytesOnDisk(): Long = blobDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    fun dbBytesOnDisk(): Long = context.getDatabasePath("clipboardx.db").let { f ->
        listOf(f, File(f.path + "-wal"), File(f.path + "-shm")).sumOf { if (it.exists()) it.length() else 0L }
    }

    private fun makeThumbnail(bytes: ByteArray): String? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMB_MAX_EDGE) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val scale = minOf(1f, THUMB_MAX_EDGE.toFloat() / maxOf(bmp.width, bmp.height))
        val thumb = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
        val out = ByteArrayOutputStream()
        thumb.compress(Bitmap.CompressFormat.PNG, 100, out)
        putBlob(out.toByteArray())
    }.getOrNull()

    // ---------------- ingest ----------------

    /** Inserts a payload, or bumps the existing row with the same content hash. Returns the row id. */
    suspend fun ingest(
        payload: ClipPayload,
        sourceApp: String?,
        policy: RetentionPolicy,
        now: Long = System.currentTimeMillis(),
        sourceAppId: String? = null,
        local: Boolean = true,
    ): Long? {
        val built = buildRecord(payload, sourceApp, policy, now) ?: return null
        val rec = if (sourceAppId != null) built.copy(sourceAppId = sourceAppId) else built
        // Marked before the write so the list sees the mark on the very first emission.
        synchronized(localWrites) { if (local) localWrites[rec.contentHash] = rec.updatedAt else localWrites.remove(rec.contentHash) }
        return upsert(rec)
    }

    /** content hash → updated_at of the clips this phone wrote itself (not received from another device). */
    private val localWrites = object : LinkedHashMap<String, Long>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 64
    }

    /** Whether this row's latest write came from this phone (the + button, a local copy, share…). */
    fun isLocalWrite(s: ClipSummary): Boolean = synchronized(localWrites) { localWrites[s.contentHash] == s.updatedAtMs }

    private suspend fun upsert(rec: ClipEntity): Long {
        val existing = dao.byHash(rec.contentHash)
        if (existing != null) {
            dao.bump(existing.id, rec.updatedAt, rec.sourceAppName)
            return existing.id
        }
        return try {
            dao.insert(rec)
        } catch (e: android.database.sqlite.SQLiteConstraintException) {
            // A concurrent capture inserted the same content first.
            dao.byHash(rec.contentHash)?.id ?: throw e
        }
    }

    private fun textRecord(plain: String, sourceApp: String?, now: Long): ClipEntity {
        val bytes = plain.toByteArray()
        val ins = Inspector.inspectText(plain)
        val (inline, blob) = if (bytes.size <= INLINE_TEXT_LIMIT_BYTES) plain to null else null to putBlob(bytes)
        val meta = JSONObject()
            .put("chars", plain.codePointCount(0, plain.length))
            .put("lines", maxOf(Inspector.rustLines(plain).size, 1))
            .put("color_hex", ins.colorHex ?: JSONObject.NULL)
        return ClipEntity(
            contentHash = Hashing.sha256Hex(bytes), kind = ClipKind.Text.key, subtype = ins.subtype.key,
            detectedLang = ins.detectedLang, previewText = oneLine(truncatePreview(plain)), searchText = plain,
            pinyinIndex = PinyinIndex.build(plain), payloadInline = inline, blobRef = blob, thumbRef = null,
            metaJson = meta.toString(), sourceAppName = sourceApp, sourceAppId = null, byteSize = bytes.size.toLong(),
            createdAt = now, updatedAt = now,
        )
    }

    private fun oneLine(s: String) = s.replace('\r', ' ').replace('\n', ' ')

    fun buildRecord(payload: ClipPayload, sourceApp: String?, policy: RetentionPolicy, now: Long): ClipEntity? = when (payload) {
        is ClipPayload.Text -> {
            val plain = payload.text
            if (plain.isBlank() || Retention.tooLarge(plain.toByteArray().size.toLong(), policy)) null
            else textRecord(plain, sourceApp, now)
        }
        is ClipPayload.Rich -> {
            val plain = payload.text
            // Same JSON shape as the desktop: {"plain":…,"html":…,"rtf":null}
            val serialized = JSONObject().put("plain", plain).put("html", payload.html).put("rtf", JSONObject.NULL).toString()
            val bytes = serialized.toByteArray()
            if ((plain.isBlank() && payload.html.isBlank()) || Retention.tooLarge(bytes.size.toLong(), policy)) {
                null
            } else {
                val ins = Inspector.inspectText(plain)
                val (inline, blob) = if (bytes.size <= INLINE_TEXT_LIMIT_BYTES) serialized to null else null to putBlob(bytes)
                val meta = JSONObject()
                    .put("chars", plain.codePointCount(0, plain.length))
                    .put("lines", maxOf(Inspector.rustLines(plain).size, 1))
                    .put("has_html", true).put("has_rtf", false)
                ClipEntity(
                    contentHash = Hashing.sha256Hex(bytes), kind = ClipKind.RichText.key, subtype = ins.subtype.key,
                    detectedLang = ins.detectedLang, previewText = oneLine(truncatePreview(plain)), searchText = plain,
                    pinyinIndex = PinyinIndex.build(plain), payloadInline = inline, blobRef = blob, thumbRef = null,
                    metaJson = meta.toString(), sourceAppName = sourceApp, sourceAppId = null,
                    byteSize = bytes.size.toLong(), createdAt = now, updatedAt = now,
                )
            }
        }
        is ClipPayload.Image -> {
            val bytes = payload.bytes
            if (bytes.isEmpty() || Retention.tooLarge(bytes.size.toLong(), policy)) {
                null
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val w = maxOf(bounds.outWidth, 0)
                val h = maxOf(bounds.outHeight, 0)
                val hash = putBlob(bytes)
                val format = when (payload.mime) {
                    "image/jpeg" -> "JPEG"
                    "image/webp" -> "WEBP"
                    "image/gif" -> "GIF"
                    else -> "PNG"
                }
                ClipEntity(
                    contentHash = hash, kind = ClipKind.Image.key, subtype = SmartSubtype.Plain.key, detectedLang = null,
                    previewText = "截图 $w×$h · ${formatBytes(bytes.size.toLong())}", searchText = "image ${w}x$h",
                    pinyinIndex = "", payloadInline = null, blobRef = hash, thumbRef = makeThumbnail(bytes),
                    metaJson = JSONObject().put("width", w).put("height", h).put("format", format).toString(),
                    sourceAppName = sourceApp, sourceAppId = null, byteSize = bytes.size.toLong(), createdAt = now, updatedAt = now,
                )
            }
        }
        is ClipPayload.Files -> {
            val paths = payload.names
            if (paths.isEmpty()) {
                null
            } else {
                val serialized = JSONArray(paths).toString()
                val joined = paths.joinToString("\n")
                val first = paths[0].substringAfterLast('/').substringAfterLast('\\')
                ClipEntity(
                    contentHash = Hashing.sha256Hex(serialized.toByteArray()), kind = ClipKind.Files.key,
                    subtype = SmartSubtype.Plain.key, detectedLang = null,
                    previewText = oneLine(if (paths.size == 1) first else "${paths.size} 个文件 · $first"),
                    searchText = joined, pinyinIndex = PinyinIndex.build(joined), payloadInline = serialized, blobRef = null,
                    thumbRef = null,
                    metaJson = JSONObject().put("file_count", paths.size).put("paths", JSONArray(paths)).toString(),
                    sourceAppName = sourceApp, sourceAppId = null, byteSize = 0, createdAt = now, updatedAt = now,
                )
            }
        }
    }

    // ---------------- read back ----------------

    /** Full text of a text/rich/files row (desktop `full_text`). */
    fun fullText(e: ClipEntity): String = when (ClipKind.parse(e.kind)) {
        ClipKind.Text -> e.payloadInline ?: e.blobRef?.let { readBlob(it)?.toString(Charsets.UTF_8) } ?: e.searchText
        else -> e.searchText
    }

    /** Rebuilds the payload to write back (desktop `load_payload_for_paste`). */
    fun payloadOf(e: ClipEntity, plainOnly: Boolean): ClipPayload? {
        if (plainOnly && e.kind != ClipKind.Image.key) return ClipPayload.Text(fullText(e))
        return when (ClipKind.parse(e.kind)) {
            ClipKind.Text -> ClipPayload.Text(fullText(e))
            ClipKind.RichText -> {
                val raw = e.payloadInline ?: e.blobRef?.let { readBlob(it)?.toString(Charsets.UTF_8) }
                val o = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
                val plain = o?.optString("plain")?.takeIf { it.isNotEmpty() } ?: e.searchText
                val html = o?.takeIf { !it.isNull("html") }?.optString("html")
                if (html.isNullOrEmpty()) ClipPayload.Text(plain) else ClipPayload.Rich(plain, html)
            }
            ClipKind.Image -> {
                val bytes = e.blobRef?.let { readBlob(it) } ?: return null
                val fmt = runCatching { JSONObject(e.metaJson).optString("format") }.getOrNull()
                ClipPayload.Image(bytes, when (fmt) { "JPEG" -> "image/jpeg"; "WEBP" -> "image/webp"; "GIF" -> "image/gif"; else -> "image/png" })
            }
            ClipKind.Files -> ClipPayload.Text(fullText(e))
            null -> null
        }
    }

    // ---------------- actions ----------------

    suspend fun toggleFavorite(id: Long): Boolean {
        val e = dao.get(id) ?: return false
        dao.setFavorite(id, !e.isFavorite)
        return !e.isFavorite
    }

    suspend fun setAlias(id: Long, alias: String) = dao.setAlias(id, alias.trim())
    suspend fun assignGroup(id: Long, groupId: Long?) = dao.setGroup(id, groupId)

    /** Pins [id] at the end of [tab]'s pin list; re-pinning in the same tab keeps its slot. */
    suspend fun pin(id: Long, tab: FilterTab) = db.withTransaction {
        val e = dao.get(id) ?: return@withTransaction
        if (e.pinOrder != null && e.pinScope == tab.pinScope) return@withTransaction
        dao.setPin(id, dao.maxPinOrder() + 1, tab.pinScope)
    }

    /** Unpins and renumbers the remaining pins compactly from 1. */
    suspend fun unpin(id: Long) = db.withTransaction {
        val e = dao.get(id) ?: return@withTransaction
        if (e.pinOrder == null) return@withTransaction
        dao.setPin(id, null, null)
        dao.pinned().forEachIndexed { i, p -> dao.setPin(p.id, (i + 1).toLong(), p.pinScope) }
    }

    /** Moves a pin inside [tab]'s scope (desktop `move_pinned_in`). Returns false when nothing moved. */
    suspend fun movePin(id: Long, step: PinMove, tab: FilterTab): Boolean = reorderScope(tab) { ids ->
        val pos = ids.indexOf(id)
        if (pos < 0) return@reorderScope false
        val target = when (step) {
            PinMove.Up, PinMove.Top -> if (pos == 0) return@reorderScope false else if (step == PinMove.Up) pos - 1 else 0
            PinMove.Down -> if (pos + 1 >= ids.size) return@reorderScope false else pos + 1
        }
        ids.add(target, ids.removeAt(pos))
        true
    }

    /** Drops pin [id] into pin [target]'s slot (drag and drop). */
    suspend fun movePinTo(id: Long, target: Long, tab: FilterTab): Boolean {
        if (id == target) return false
        return reorderScope(tab) { ids ->
            val pos = ids.indexOf(id)
            val tPos = ids.indexOf(target)
            if (pos < 0 || tPos < 0) return@reorderScope false
            ids.add(tPos, ids.removeAt(pos))
            true
        }
    }

    private suspend fun reorderScope(tab: FilterTab, reorder: (MutableList<Long>) -> Boolean): Boolean = db.withTransaction {
        val all = dao.pinned()
        val scoped = all.filter { it.pinScope == tab.pinScope }.map { it.id }.toMutableList()
        if (!reorder(scoped)) return@withTransaction false
        val it = scoped.iterator()
        all.map { p -> if (p.pinScope == tab.pinScope) it.next() to p.pinScope else p.id to p.pinScope }
            .forEachIndexed { i, (pid, scope) -> dao.setPin(pid, (i + 1).toLong(), scope) }
        true
    }

    suspend fun delete(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        val rows = ids.mapNotNull { dao.get(it) }
        db.withTransaction {
            dao.deleteIds(ids.toList())
            dao.pinned().forEachIndexed { i, p -> dao.setPin(p.id, (i + 1).toLong(), p.pinScope) }
        }
        for (r in rows) {
            gcBlob(r.blobRef)
            gcBlob(r.thumbRef)
        }
    }

    suspend fun createGroup(name: String): Long {
        val trimmed = name.trim()
        dao.groups().firstOrNull { it.name == trimmed }?.let { return it.id }
        return dao.insertGroup(GroupEntity(name = trimmed, sortOrder = dao.groups().size, createdAt = System.currentTimeMillis()))
    }

    suspend fun deleteGroup(id: Long) = db.withTransaction {
        dao.ungroupAll(id)
        dao.deleteGroupRow(id)
    }

    suspend fun prune(policy: RetentionPolicy, now: Long = System.currentTimeMillis()): Int {
        val rows = dao.retentionRows().map { Retention.Row(it.id, it.isFavorite, it.pinOrder != null, it.groupId, it.updatedAt) }
        val ids = Retention.selectForPruning(rows, policy, now)
        delete(ids)
        return ids.size
    }

    suspend fun clearUnprotected(): Int {
        val ids = dao.unprotectedIds()
        delete(ids)
        return ids.size
    }

    /** Search pipeline shared with the desktop semantics (see [Search.query]). */
    fun query(rows: List<com.clipboardx.core.SearchCandidate>, tab: FilterTab, groupId: Long?, raw: String): List<ClipSummary> {
        val inGroup = if (groupId == null) rows else rows.filter { it.summary.groupId == groupId }
        return Search.query(inGroup, tab, raw, limit = 500)
    }

    // ---------------- .cbx ----------------

    suspend fun exportCbx(out: OutputStream, vault: List<CbxVaultEntry>, passphrase: ByteArray?): CbxStats {
        val rows = dao.all()
        val groups = dao.groups().map { CbxGroup(it.id, it.name, it.color, it.sortOrder, it.createdAt) }
        val blobs = LinkedHashMap<String, ByteArray>()
        val items = rows.map { e ->
            for (h in listOfNotNull(e.blobRef, e.thumbRef)) if (h !in blobs) readBlob(h)?.let { blobs[h] = it }
            CbxItem(e.toSummary(), fullText(e), e.payloadInline, e.blobRef)
        }
        val bundle = CbxBundle(groups, items, vault, blobs)
        CbxArchive.write(out, bundle, passphrase)
        return CbxStats(items.size, 0, groups.size, vault.size, passphrase != null)
    }

    /**
     * Merges an archive idempotently (desktop `import_from_path`): groups by name, blobs by
     * hash, history by content hash (an existing row only gains a missing alias / OCR text),
     * pinned items appended in their archived order. Vault entries are returned to the caller.
     */
    suspend fun importCbx(input: InputStream, passphrase: ByteArray?): Pair<CbxStats, List<CbxVaultEntry>> {
        val (manifest, bundle) = CbxArchive.read(input, passphrase)
        var groupsCreated = 0
        var imported = 0
        var skipped = 0
        db.withTransaction {
            val existing = dao.groups()
            val groupMap = HashMap<Long, Long>()
            for (g in bundle.groups) {
                val found = existing.firstOrNull { it.name == g.name }
                val local = found?.id ?: dao.insertGroup(GroupEntity(name = g.name, color = g.color, sortOrder = g.sortOrder, createdAt = g.createdAtMs)).also { groupsCreated++ }
                groupMap[g.id] = local
            }
            val remap = HashMap<String, String>()
            for ((old, bytes) in bundle.blobsRaw) remap[old] = putBlob(bytes)
            val ordered = bundle.historyItems.withIndex().sortedWith(
                compareBy<IndexedValue<CbxItem>>({ it.value.summary.pinOrder == null }, { it.value.summary.pinOrder ?: 0L }, { it.index }),
            ).map { it.value }
            for (item in ordered) {
                val s = item.summary
                val cur = dao.byHash(s.contentHash)
                if (cur != null) {
                    val alias = cur.alias.ifEmpty { s.alias }
                    val ocr = cur.ocrText.ifEmpty { s.ocrText }
                    if (alias != cur.alias || ocr != cur.ocrText) dao.update(cur.copy(alias = alias, ocrText = ocr))
                    skipped++
                    continue
                }
                val pinOrder = if (s.pinOrder != null) dao.maxPinOrder() + 1 else null
                dao.insert(
                    ClipEntity(
                        contentHash = s.contentHash, kind = s.kind.key, subtype = s.subtype.key, detectedLang = s.detectedLang,
                        previewText = s.previewText, searchText = item.fullText, pinyinIndex = PinyinIndex.build(item.fullText),
                        ocrText = s.ocrText, alias = s.alias, payloadInline = item.payloadInline,
                        blobRef = item.blobRef?.let { remap[it] ?: it }, thumbRef = s.thumbRef?.let { remap[it] ?: it },
                        metaJson = s.metaJson, sourceAppName = s.sourceAppName, sourceAppId = null,
                        isFavorite = s.isFavorite, pinOrder = pinOrder, pinScope = pinOrder?.let { s.pinScope ?: FilterTab.All.pinScope },
                        groupId = s.groupId?.let { groupMap[it] }, useCount = maxOf(s.useCount, 1), byteSize = s.byteSize,
                        createdAt = s.createdAtMs, updatedAt = s.updatedAtMs,
                    ),
                )
                imported++
            }
        }
        return CbxStats(imported, skipped, groupsCreated, 0, manifest.encrypted) to bundle.vaultEntries
    }
}
