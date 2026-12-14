package com.clipboardx.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.clipboardx.core.CbxArchive
import com.clipboardx.core.FilterTab
import com.clipboardx.core.PinMove
import com.clipboardx.core.RetentionPolicy
import com.clipboardx.core.SmartSubtype
import com.clipboardx.sync.data.ClipDatabase
import com.clipboardx.sync.data.HistoryRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** History on a real Room database: ingest, dedup, search, pins, retention and .cbx. */
@RunWith(AndroidJUnit4::class)
class HistoryRepositoryTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: ClipDatabase
    private lateinit var repo: HistoryRepository
    private val policy = RetentionPolicy()

    @Before
    fun setUp() {
        db = ClipDatabase.inMemory(ctx)
        repo = HistoryRepository(ctx, db)
    }

    @After
    fun tearDown() = db.close()

    private suspend fun search(q: String, tab: FilterTab = FilterTab.All) =
        repo.query(repo.candidates.first(), tab, null, q)

    @Test
    fun insertDedupAndSearch() = runBlocking {
        val a = repo.ingest(ClipPayload.Text("跨平台离线剪贴板"), "Notes", policy, now = 1_000)!!
        val b = repo.ingest(ClipPayload.Text("{\"ok\":true}"), "Chrome", policy, now = 2_000)!!
        repo.ingest(ClipPayload.Text("#3b82f6"), "Figma", policy, now = 3_000)
        // Same content again bumps the row instead of inserting a duplicate.
        assertEquals(a, repo.ingest(ClipPayload.Text("跨平台离线剪贴板"), null, policy, now = 4_000))
        val row = repo.get(a)!!
        assertEquals(2, row.useCount)
        assertEquals(4_000, row.updatedAt)
        assertEquals("Notes", row.sourceAppName)

        assertEquals(listOf(a), search("jtb").map { it.id })
        assertEquals(listOf(a), search("jiantie").map { it.id })
        assertEquals(listOf(b), search("type:code").map { it.id })
        assertEquals(SmartSubtype.Color, search("", FilterTab.Color).single().subtype)
        assertEquals(1, search("app:figma").size)
        assertEquals(listOf(b), search("/\\{\"ok\"/").map { it.id })
        assertTrue(repo.ingest(ClipPayload.Text("   "), null, policy) == null)
    }

    @Test
    fun pinsFavoritesAliasGroupsAndDelete() = runBlocking {
        val ids = (1..4).map { repo.ingest(ClipPayload.Text("item $it"), null, policy, now = it * 1000L)!! }
        repo.pin(ids[0], FilterTab.All)
        repo.pin(ids[1], FilterTab.All)
        assertEquals(listOf(ids[0], ids[1], ids[3], ids[2]), search("").map { it.id })
        assertTrue(repo.movePin(ids[1], PinMove.Top, FilterTab.All))
        assertEquals(listOf(ids[1], ids[0]), search("").take(2).map { it.id })
        repo.unpin(ids[1])
        assertEquals(ids[0], search("").first().id)
        assertNull(repo.get(ids[1])!!.pinOrder)

        assertTrue(repo.toggleFavorite(ids[2]))
        assertEquals(listOf(ids[2]), search("", FilterTab.Favorites).map { it.id })
        repo.setAlias(ids[3], "Brand Color")
        assertEquals(ids[3], search("brand").first().id)
        val g = repo.createGroup("工作")
        repo.assignGroup(ids[3], g)
        assertEquals(listOf(ids[3]), repo.query(repo.candidates.first(), FilterTab.All, g, "").map { it.id })

        repo.delete(listOf(ids[2], ids[3]))
        assertEquals(2, search("").size)
    }

    @Test
    fun retentionKeepsFavoritesPinsAndGroups() = runBlocking {
        val day = 86_400_000L
        val now = 100 * day
        val old = repo.ingest(ClipPayload.Text("old"), null, policy, now = now - 40 * day)!!
        val fav = repo.ingest(ClipPayload.Text("old fav"), null, policy, now = now - 40 * day)!!
        val fresh = repo.ingest(ClipPayload.Text("fresh"), null, policy, now = now - day)!!
        repo.toggleFavorite(fav)
        assertEquals(1, repo.prune(RetentionPolicy(maxDays = 30), now))
        assertNull(repo.get(old))
        assertNotNull(repo.get(fav))
        assertNotNull(repo.get(fresh))
        // Items bigger than max_item_bytes are not recorded at all.
        assertNull(repo.ingest(ClipPayload.Text("x".repeat(100)), null, RetentionPolicy(maxItemBytes = 10)))
    }

    @Test
    fun imagesGetBlobsAndThumbnails() = runBlocking {
        val png = android.graphics.Bitmap.createBitmap(640, 480, android.graphics.Bitmap.Config.ARGB_8888).let { bmp ->
            bmp.eraseColor(android.graphics.Color.RED)
            ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        val id = repo.ingest(ClipPayload.Image(png, "image/png"), null, policy)!!
        val e = repo.get(id)!!
        assertTrue(e.previewText.contains("640×480"))
        assertNotNull(repo.readBlob(e.blobRef!!))
        assertNotNull(e.thumbRef)
        val payload = repo.payloadOf(e, false) as ClipPayload.Image
        assertTrue(payload.bytes.contentEquals(png))
        assertEquals(1, search("", FilterTab.Image).size)
    }

    @Test
    fun cbxExportImportRoundTrip() = runBlocking {
        val a = repo.ingest(ClipPayload.Text("export me"), "Notes", policy)!!
        repo.ingest(ClipPayload.Rich("Bold", "<b>Bold</b>"), "Docs", policy)
        repo.toggleFavorite(a)
        repo.pin(a, FilterTab.All)
        val out = ByteArrayOutputStream()
        val stats = repo.exportCbx(out, emptyList(), "pass-1234".toByteArray())
        assertEquals(2, stats.history)
        assertTrue(CbxArchive.readManifest(ByteArrayInputStream(out.toByteArray())).encrypted)

        val db2 = ClipDatabase.inMemory(ctx)
        val repo2 = HistoryRepository(ctx, db2)
        val (imp, _) = repo2.importCbx(ByteArrayInputStream(out.toByteArray()), "pass-1234".toByteArray())
        assertEquals(2, imp.history)
        val rows = repo2.query(repo2.candidates.first(), FilterTab.All, null, "")
        assertEquals("export me", rows.first().previewText)
        assertTrue(rows.first().isFavorite)
        assertNotNull(rows.first().pinOrder)
        val (again, _) = repo2.importCbx(ByteArrayInputStream(out.toByteArray()), "pass-1234".toByteArray())
        assertEquals(0, again.history)
        assertEquals(2, again.skipped)
        db2.close()
    }

    @Test
    fun importsTheDesktopFixture() = runBlocking {
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("desktop-encrypted.cbx").use { it.readBytes() }
        val (stats, vault) = repo.importCbx(ByteArrayInputStream(bytes), "desktop-pass-2026".toByteArray())
        assertEquals(7, stats.history)
        assertEquals(1, vault.size)
        assertEquals(1, search("jtb").size)
        assertEquals(2, search("").count { it.pinOrder != null })
    }
}
