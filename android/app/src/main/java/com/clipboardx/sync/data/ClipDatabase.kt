package com.clipboardx.sync.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import com.clipboardx.core.ClipKind
import com.clipboardx.core.ClipSummary
import com.clipboardx.core.SearchCandidate
import com.clipboardx.core.SmartSubtype
import kotlinx.coroutines.flow.Flow

/** History row; columns mirror the desktop `clip_items` table. */
@Entity(
    tableName = "clip_items",
    indices = [Index(value = ["content_hash"], unique = true), Index("updated_at"), Index("group_id")],
)
data class ClipEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "content_hash") val contentHash: String,
    val kind: String,
    @ColumnInfo(name = "detected_subtype") val subtype: String,
    @ColumnInfo(name = "detected_lang") val detectedLang: String?,
    @ColumnInfo(name = "preview_text") val previewText: String,
    @ColumnInfo(name = "search_text") val searchText: String,
    @ColumnInfo(name = "pinyin_index") val pinyinIndex: String,
    @ColumnInfo(name = "ocr_text") val ocrText: String = "",
    val alias: String = "",
    @ColumnInfo(name = "payload_inline") val payloadInline: String?,
    @ColumnInfo(name = "blob_ref") val blobRef: String?,
    @ColumnInfo(name = "thumb_ref") val thumbRef: String?,
    @ColumnInfo(name = "meta_json") val metaJson: String,
    @ColumnInfo(name = "source_app_name") val sourceAppName: String?,
    @ColumnInfo(name = "source_app_id") val sourceAppId: String?,
    @ColumnInfo(name = "is_favorite") val isFavorite: Boolean = false,
    @ColumnInfo(name = "pin_order") val pinOrder: Long? = null,
    @ColumnInfo(name = "pin_scope") val pinScope: String? = null,
    @ColumnInfo(name = "group_id") val groupId: Long? = null,
    @ColumnInfo(name = "use_count") val useCount: Int = 1,
    @ColumnInfo(name = "byte_size") val byteSize: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
) {
    fun toSummary() = ClipSummary(
        id = id, contentHash = contentHash, kind = ClipKind.parse(kind) ?: ClipKind.Text,
        subtype = SmartSubtype.parse(subtype), detectedLang = detectedLang, previewText = previewText,
        alias = alias, ocrText = ocrText, thumbRef = thumbRef, sourceAppName = sourceAppName,
        isFavorite = isFavorite, pinOrder = pinOrder, pinScope = pinScope, groupId = groupId,
        useCount = useCount, byteSize = byteSize, metaJson = metaJson, createdAtMs = createdAt, updatedAtMs = updatedAt,
    )
}

/** Projection used by the list/search: full search text is capped to keep memory bounded. */
data class CandidateRow(
    val id: Long,
    @ColumnInfo(name = "content_hash") val contentHash: String,
    val kind: String,
    @ColumnInfo(name = "detected_subtype") val subtype: String,
    @ColumnInfo(name = "detected_lang") val detectedLang: String?,
    @ColumnInfo(name = "preview_text") val previewText: String,
    val alias: String,
    @ColumnInfo(name = "ocr_text") val ocrText: String,
    @ColumnInfo(name = "thumb_ref") val thumbRef: String?,
    @ColumnInfo(name = "source_app_name") val sourceAppName: String?,
    @ColumnInfo(name = "is_favorite") val isFavorite: Boolean,
    @ColumnInfo(name = "pin_order") val pinOrder: Long?,
    @ColumnInfo(name = "pin_scope") val pinScope: String?,
    @ColumnInfo(name = "group_id") val groupId: Long?,
    @ColumnInfo(name = "use_count") val useCount: Int,
    @ColumnInfo(name = "byte_size") val byteSize: Long,
    @ColumnInfo(name = "meta_json") val metaJson: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "search_text") val searchText: String,
    @ColumnInfo(name = "pinyin_index") val pinyinIndex: String,
) {
    fun toCandidate() = SearchCandidate(
        ClipSummary(
            id = id, contentHash = contentHash, kind = ClipKind.parse(kind) ?: ClipKind.Text,
            subtype = SmartSubtype.parse(subtype), detectedLang = detectedLang, previewText = previewText,
            alias = alias, ocrText = ocrText, thumbRef = thumbRef, sourceAppName = sourceAppName,
            isFavorite = isFavorite, pinOrder = pinOrder, pinScope = pinScope, groupId = groupId,
            useCount = useCount, byteSize = byteSize, metaJson = metaJson, createdAtMs = createdAt, updatedAtMs = updatedAt,
        ),
        searchText, pinyinIndex,
    )
}

data class RetentionRow(
    val id: Long,
    @ColumnInfo(name = "is_favorite") val isFavorite: Boolean,
    @ColumnInfo(name = "pin_order") val pinOrder: Long?,
    @ColumnInfo(name = "group_id") val groupId: Long?,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

data class PinRow(
    val id: Long,
    @ColumnInfo(name = "pin_order") val pinOrder: Long,
    @ColumnInfo(name = "pin_scope") val pinScope: String?,
)

@Entity(tableName = "clip_groups")
data class GroupEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val color: String? = null,
    @ColumnInfo(name = "sort_order") val sortOrder: Int = 0,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** Vault row: every user field is AES-GCM encrypted with the Android Keystore key. */
@Entity(tableName = "vault_entries")
data class VaultEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "title_enc") val titleEnc: String,
    @ColumnInfo(name = "username_enc") val usernameEnc: String,
    @ColumnInfo(name = "password_enc") val passwordEnc: String,
    @ColumnInfo(name = "url_enc") val urlEnc: String,
    @ColumnInfo(name = "note_enc") val noteEnc: String,
    @ColumnInfo(name = "auto_submit") val autoSubmit: Boolean,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

private const val CANDIDATE_COLUMNS = """
    id, content_hash, kind, detected_subtype, detected_lang, preview_text, alias, ocr_text, thumb_ref,
    source_app_name, is_favorite, pin_order, pin_scope, group_id, use_count, byte_size, meta_json,
    created_at, updated_at, substr(search_text, 1, 20000) AS search_text, pinyin_index
"""

@Dao
interface ClipDao {
    @Query("SELECT $CANDIDATE_COLUMNS FROM clip_items ORDER BY updated_at DESC")
    fun observeCandidates(): Flow<List<CandidateRow>>

    @Query("SELECT $CANDIDATE_COLUMNS FROM clip_items ORDER BY updated_at DESC")
    suspend fun candidates(): List<CandidateRow>

    @Query("SELECT * FROM clip_items WHERE id = :id")
    suspend fun get(id: Long): ClipEntity?

    @Query("SELECT * FROM clip_items WHERE id = :id")
    fun observe(id: Long): Flow<ClipEntity?>

    @Query("SELECT * FROM clip_items WHERE content_hash = :hash")
    suspend fun byHash(hash: String): ClipEntity?

    @Query("SELECT * FROM clip_items ORDER BY updated_at DESC")
    suspend fun all(): List<ClipEntity>

    /** Recent text rows for ClipboardX 输入法 (blocking: called on a ContentProvider binder thread). */
    @Query("SELECT * FROM clip_items WHERE kind IN ('text', 'rich_text') ORDER BY updated_at DESC LIMIT :limit")
    fun recentTextNow(limit: Int): List<ClipEntity>

    @Insert
    suspend fun insert(e: ClipEntity): Long

    @Update
    suspend fun update(e: ClipEntity)

    @Query(
        """UPDATE clip_items SET updated_at = :ts, use_count = use_count + 1,
           source_app_name = COALESCE(:app, source_app_name) WHERE id = :id""",
    )
    suspend fun bump(id: Long, ts: Long, app: String?)

    @Query("UPDATE clip_items SET is_favorite = :fav WHERE id = :id")
    suspend fun setFavorite(id: Long, fav: Boolean)

    @Query("UPDATE clip_items SET alias = :alias WHERE id = :id")
    suspend fun setAlias(id: Long, alias: String)

    @Query("UPDATE clip_items SET group_id = :groupId WHERE id = :id")
    suspend fun setGroup(id: Long, groupId: Long?)

    @Query("UPDATE clip_items SET pin_order = :order, pin_scope = :scope WHERE id = :id")
    suspend fun setPin(id: Long, order: Long?, scope: String?)

    @Query("SELECT COALESCE(MAX(pin_order), 0) FROM clip_items")
    suspend fun maxPinOrder(): Long

    @Query("SELECT id, pin_order, pin_scope FROM clip_items WHERE pin_order IS NOT NULL ORDER BY pin_order ASC")
    suspend fun pinned(): List<PinRow>

    @Query("SELECT id, is_favorite, pin_order, group_id, updated_at FROM clip_items")
    suspend fun retentionRows(): List<RetentionRow>

    @Query("DELETE FROM clip_items WHERE id IN (:ids)")
    suspend fun deleteIds(ids: List<Long>)

    @Query("SELECT COUNT(*) FROM clip_items")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM clip_items WHERE blob_ref = :hash OR thumb_ref = :hash")
    suspend fun blobRefCount(hash: String): Int

    @Query("SELECT id FROM clip_items WHERE is_favorite = 0 AND pin_order IS NULL AND group_id IS NULL")
    suspend fun unprotectedIds(): List<Long>

    // ---- groups ----
    @Query("SELECT * FROM clip_groups ORDER BY sort_order ASC, id ASC")
    fun observeGroups(): Flow<List<GroupEntity>>

    @Query("SELECT * FROM clip_groups ORDER BY sort_order ASC, id ASC")
    suspend fun groups(): List<GroupEntity>

    @Insert
    suspend fun insertGroup(g: GroupEntity): Long

    @Query("DELETE FROM clip_groups WHERE id = :id")
    suspend fun deleteGroupRow(id: Long)

    @Query("UPDATE clip_items SET group_id = NULL WHERE group_id = :id")
    suspend fun ungroupAll(id: Long)
}

@Dao
interface VaultDao {
    @Query("SELECT * FROM vault_entries ORDER BY updated_at DESC")
    fun observeAll(): Flow<List<VaultEntity>>

    @Query("SELECT * FROM vault_entries ORDER BY updated_at DESC")
    suspend fun all(): List<VaultEntity>

    @Query("SELECT * FROM vault_entries WHERE id = :id")
    suspend fun get(id: Long): VaultEntity?

    @Insert
    suspend fun insert(e: VaultEntity): Long

    @Update
    suspend fun update(e: VaultEntity)

    @Query("DELETE FROM vault_entries WHERE id = :id")
    suspend fun delete(id: Long)
}

@Database(entities = [ClipEntity::class, GroupEntity::class, VaultEntity::class], version = 1, exportSchema = true)
abstract class ClipDatabase : RoomDatabase() {
    abstract fun clips(): ClipDao
    abstract fun vault(): VaultDao

    companion object {
        fun open(context: Context): ClipDatabase =
            Room.databaseBuilder(context, ClipDatabase::class.java, "clipboardx.db").build()

        fun inMemory(context: Context): ClipDatabase =
            Room.inMemoryDatabaseBuilder(context, ClipDatabase::class.java).allowMainThreadQueries().build()
    }
}
