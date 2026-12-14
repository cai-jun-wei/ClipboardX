package com.clipboardx.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class CbxArchiveTest {
    companion object {
        /** Same 4x3 PNG as `crates/clipboardx-core/tests/android_cbx_interop.rs`. */
        val TINY_PNG = intArrayOf(
            0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x00, 0x00, 0x0d, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x04, 0x00, 0x00, 0x00, 0x03, 0x08, 0x06, 0x00, 0x00, 0x00, 0xb4, 0xf4, 0xae,
            0xc6, 0x00, 0x00, 0x00, 0x12, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9c, 0x63, 0x90, 0x5b, 0x70, 0xe7,
            0x3f, 0x32, 0x66, 0x20, 0x28, 0x00, 0x00, 0x0a, 0x08, 0x1f, 0x2d, 0xcb, 0x11, 0x0b, 0xc4, 0x00,
            0x00, 0x00, 0x00, 0x49, 0x45, 0x4e, 0x44, 0xae, 0x42, 0x60, 0x82,
        ).map { it.toByte() }.toByteArray()

        const val ANDROID_PASS = "android-pass-2026"
        const val DESKTOP_PASS = "desktop-pass-2026"

        private fun text(id: Long, text: String, at: Long, fav: Boolean = false, alias: String = "", group: Long? = null, pin: Long? = null): CbxItem {
            val ins = Inspector.inspectText(text)
            return CbxItem(
                ClipSummary(
                    id = id, contentHash = Hashing.sha256Hex(text.toByteArray()), kind = ClipKind.Text,
                    subtype = ins.subtype, detectedLang = ins.detectedLang, previewText = text, alias = alias,
                    sourceAppName = "Android", isFavorite = fav, pinOrder = pin, pinScope = pin?.let { "all" },
                    groupId = group, byteSize = text.toByteArray().size.toLong(),
                    metaJson = "{\"chars\":${text.length},\"lines\":1,\"color_hex\":${ins.colorHex?.let { "\"$it\"" } ?: "null"}}",
                    createdAtMs = at, updatedAtMs = at,
                ),
                fullText = text, payloadInline = text,
            )
        }

        /** The bundle the Android side exports; the Rust interop test asserts on its contents. */
        fun androidBundle(): CbxBundle {
            val pngHash = Hashing.sha256Hex(TINY_PNG)
            val rich = "{\"plain\":\"Hello rich text\",\"html\":\"<b>Hello</b> rich text\",\"rtf\":null}"
            val items = listOf(
                text(11, "Android 剪贴板管理器", 1_760_000_000_000),
                text(12, "{\"from\":\"android\"}", 1_760_000_001_000, fav = true, alias = "安卓备注", group = 5, pin = 1),
                text(13, "#22c55e", 1_760_000_002_000),
                CbxItem(
                    ClipSummary(
                        id = 14, contentHash = pngHash, kind = ClipKind.Image, subtype = SmartSubtype.Plain,
                        previewText = "截图 4×3 · 75 B", thumbRef = pngHash, sourceAppName = "Android",
                        byteSize = TINY_PNG.size.toLong(), metaJson = "{\"width\":4,\"height\":3,\"format\":\"PNG\"}",
                        createdAtMs = 1_760_000_003_000, updatedAtMs = 1_760_000_003_000,
                    ),
                    fullText = "image 4x3", payloadInline = null, blobRef = pngHash,
                ),
                CbxItem(
                    ClipSummary(
                        id = 15, contentHash = Hashing.sha256Hex(rich.toByteArray()), kind = ClipKind.RichText,
                        subtype = SmartSubtype.Plain, previewText = "Hello rich text", sourceAppName = "Android",
                        byteSize = rich.length.toLong(), metaJson = "{\"chars\":15,\"lines\":1,\"has_html\":true,\"has_rtf\":false}",
                        createdAtMs = 1_760_000_004_000, updatedAtMs = 1_760_000_004_000,
                    ),
                    fullText = "Hello rich text", payloadInline = rich,
                ),
            )
            return CbxBundle(
                groups = listOf(CbxGroup(5, "安卓分组", null, 0, 1_760_000_000_000)),
                historyItems = items,
                vaultEntries = listOf(
                    CbxVaultEntry(
                        1, "GitHub", "octo@example.com", "Andr0id!Vault#42", "from android", false,
                        PinyinIndex.build("GitHub"), 1_760_000_000_000, "https://github.com",
                    ),
                ),
                blobsRaw = mapOf(pngHash to TINY_PNG),
            )
        }

        private fun resource(name: String): ByteArray =
            CbxArchiveTest::class.java.getResourceAsStream("/cbx/$name")?.readBytes()
                ?: error("missing test resource cbx/$name")
    }

    private fun assertSameBundle(a: CbxBundle, b: CbxBundle) {
        assertEquals(a.groups, b.groups)
        assertEquals(a.historyItems, b.historyItems)
        assertEquals(a.vaultEntries, b.vaultEntries)
        assertEquals(a.blobsRaw.keys, b.blobsRaw.keys)
        for (k in a.blobsRaw.keys) assertArrayEquals(a.blobsRaw[k], b.blobsRaw[k])
    }

    @Test
    fun plainRoundTrip() {
        val bundle = androidBundle()
        val bytes = CbxArchive.writeToBytes(bundle, null)
        val (manifest, back) = CbxArchive.readFromBytes(bytes, null)
        assertFalse(manifest.encrypted)
        assertEquals(1, manifest.formatVersion)
        assertEquals(5, manifest.historyCount)
        assertEquals(1, manifest.vaultCount)
        assertNull(manifest.saltHex)
        assertSameBundle(bundle, back)
    }

    @Test
    fun encryptedRoundTripHidesPlaintextAndChecksThePassphrase() {
        val bundle = androidBundle()
        val bytes = CbxArchive.writeToBytes(bundle, ANDROID_PASS.toByteArray())
        val raw = String(bytes, Charsets.ISO_8859_1)
        assertFalse(raw.contains("Andr0id!Vault#42"))
        assertFalse(raw.contains("octo@example.com"))
        val manifest = CbxArchive.readManifest(bytes.inputStream())
        assertTrue(manifest.encrypted)
        assertEquals(32, manifest.saltHex!!.length)
        assertEquals(48, manifest.nonceHex!!.length)
        try {
            CbxArchive.readFromBytes(bytes, "wrong-pass".toByteArray())
            fail("wrong passphrase must fail")
        } catch (_: CbxException.BadPassphrase) {
        }
        try {
            CbxArchive.readFromBytes(bytes, null)
            fail("missing passphrase must fail")
        } catch (_: CbxException.BadPassphrase) {
        }
        val (_, back) = CbxArchive.readFromBytes(bytes, ANDROID_PASS.toByteArray())
        assertSameBundle(bundle, back)
    }

    @Test
    fun rejectsShortPassphraseAndGarbage() {
        try {
            CbxArchive.writeToBytes(androidBundle(), "abc".toByteArray())
            fail()
        } catch (_: CbxException.InvalidFormat) {
        }
        try {
            CbxArchive.readFromBytes("not a zip".toByteArray(), null)
            fail()
        } catch (_: CbxException.InvalidFormat) {
        }
    }

    @Test
    fun blobBytesKeepEveryValue() {
        val all = ByteArray(256) { it.toByte() }
        val hash = Hashing.sha256Hex(all)
        val bundle = CbxBundle(emptyList(), emptyList(), emptyList(), mapOf(hash to all))
        val (_, back) = CbxArchive.readFromBytes(CbxArchive.writeToBytes(bundle, null), null)
        assertArrayEquals(all, back.blobsRaw[hash])
    }

    @Test
    fun readsLegacyIsPinnedAliasAsFavorite() {
        val json = """{"groups":[],"history_items":[{"summary":{"id":1,"content_hash":"h","kind":"text","subtype":"plain",
            "detected_lang":null,"preview_text":"p","alias":"","ocr_text":"","thumb_ref":null,"source_app_name":null,
            "is_pinned":true,"group_id":null,"use_count":1,"byte_size":1,"meta_json":"{}","created_at_ms":1,"updated_at_ms":2},
            "full_text":"p","payload_inline":"p","blob_ref":null}],"vault_entries":[],"blobs_raw":{}}"""
        val b = CbxArchive.decodeBundle(json.toByteArray())
        assertTrue(b.historyItems[0].summary.isFavorite)
        assertNull(b.historyItems[0].summary.pinOrder)
    }

    /** Archives exported by the Windows app (see `write_desktop_fixtures_for_android`). */
    @Test
    fun importsDesktopArchives() {
        for ((name, pass) in listOf("desktop-plain.cbx" to null, "desktop-encrypted.cbx" to DESKTOP_PASS)) {
            val (manifest, b) = CbxArchive.readFromBytes(resource(name), pass?.toByteArray())
            assertEquals(name, pass != null, manifest.encrypted)
            assertEquals(name, 7, b.historyItems.size)
            assertEquals(listOf("工作"), b.groups.map { it.name })
            val byText = b.historyItems.associateBy { it.fullText }
            val zh = byText.getValue("跨平台离线剪贴板")
            assertEquals("中文备注", zh.summary.alias)
            val json = byText.getValue("{\"ok\":true}")
            assertEquals(SmartSubtype.Json, json.summary.subtype)
            assertTrue(json.summary.isFavorite)
            assertEquals(b.groups[0].id, json.summary.groupId)
            assertNotNull(json.summary.pinOrder)
            val color = byText.getValue("#3b82f6")
            assertEquals(SmartSubtype.Color, color.summary.subtype)
            assertTrue(color.summary.pinOrder!! < json.summary.pinOrder!!)
            assertEquals(SmartSubtype.Url, byText.getValue("https://example.com/a?utm_source=x&id=7").summary.subtype)
            val rich = b.historyItems.first { it.summary.kind == ClipKind.RichText }
            assertTrue(rich.payloadInline!!.contains("<b>Bold text</b>"))
            val image = b.historyItems.first { it.summary.kind == ClipKind.Image }
            assertArrayEquals(TINY_PNG, b.blobsRaw.getValue(image.blobRef!!))
            assertTrue(b.blobsRaw.containsKey(image.summary.thumbRef!!))
            val files = b.historyItems.first { it.summary.kind == ClipKind.Files }
            assertEquals("[\"C:\\\\Users\\\\me\\\\report.pdf\"]", files.payloadInline)
            // Every item the desktop inspected gets the same subtype from the Android port.
            for (item in b.historyItems.filter { it.summary.kind == ClipKind.Text }) {
                assertEquals(item.fullText, item.summary.subtype, Inspector.inspectText(item.fullText).subtype)
                assertEquals(item.fullText, item.summary.contentHash, Hashing.sha256Hex(item.fullText.toByteArray()))
            }
            val v = b.vaultEntries.single()
            assertEquals("Gitea 内网", v.title)
            assertEquals("Desk!Vault#2026", v.password)
            assertTrue(v.autoSubmit)
            assertEquals("", v.url)
        }
    }

    @Test
    fun committedAndroidFixturesStillRead() {
        val (_, plain) = CbxArchive.readFromBytes(resource("android-plain.cbx"), null)
        assertEquals(5, plain.historyItems.size)
        val (_, enc) = CbxArchive.readFromBytes(resource("android-encrypted.cbx"), ANDROID_PASS.toByteArray())
        assertEquals("Andr0id!Vault#42", enc.vaultEntries.single().password)
    }

    /**
     * Regenerates the Android-made fixtures the Rust test imports:
     * `./gradlew :core:test -Pcbx.writeFixtures=true`.
     */
    @Test
    fun writeAndroidFixturesWhenAsked() {
        val dir = System.getProperty("cbx.fixtureDir") ?: return
        File(dir).mkdirs()
        File(dir, "android-plain.cbx").writeBytes(CbxArchive.writeToBytes(androidBundle(), null))
        File(dir, "android-encrypted.cbx").writeBytes(CbxArchive.writeToBytes(androidBundle(), ANDROID_PASS.toByteArray()))
    }
}
