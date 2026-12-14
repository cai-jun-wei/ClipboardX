package com.clipboardx.core

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Group row as serialized by the desktop (`clipboardx_model::Group`). */
data class CbxGroup(
    val id: Long,
    val name: String,
    val color: String? = null,
    val sortOrder: Int = 0,
    val createdAtMs: Long = 0,
)

/** History row as serialized by the desktop (`clipboardx_model::ClipItem`). */
data class CbxItem(
    val summary: ClipSummary,
    val fullText: String,
    val payloadInline: String? = null,
    val blobRef: String? = null,
)

/**
 * Vault entry (`clipboardx_model::VaultEntry`). [url] is an Android extension: the desktop
 * ignores unknown fields when it imports, and archives without it read as an empty URL.
 */
data class CbxVaultEntry(
    val id: Long,
    val title: String,
    val username: String,
    val password: String,
    val note: String = "",
    val autoSubmit: Boolean = false,
    val pinyinIndex: String = "",
    val updatedAtMs: Long = 0,
    val url: String = "",
)

class CbxBundle(
    val groups: List<CbxGroup>,
    val historyItems: List<CbxItem>,
    val vaultEntries: List<CbxVaultEntry>,
    /** Decrypted blob payloads keyed by their SHA-256 content hash. */
    val blobsRaw: Map<String, ByteArray>,
)

data class CbxManifest(
    val formatVersion: Int,
    val createdAtMs: Long,
    val encrypted: Boolean,
    val historyCount: Int,
    val groupCount: Int,
    val vaultCount: Int,
    val saltHex: String?,
    val nonceHex: String?,
)

sealed class CbxException(message: String) : Exception(message) {
    class BadPassphrase : CbxException("wrong or missing archive passphrase")
    class InvalidFormat(message: String) : CbxException(message)
}

/**
 * Port of `crates/clipboardx-core/src/archive.rs`: a ZIP holding `manifest.json` plus either
 * `payload.json` (plain) or `payload.enc` (Argon2id-derived key, XChaCha20-Poly1305 with the
 * AAD `clipboardx.cbx.archive.v1`). The bundle JSON matches the desktop's serde layout, so
 * archives move between Windows and Android in both directions.
 */
object CbxArchive {
    const val FORMAT_VERSION = 1
    val ARCHIVE_AAD = "clipboardx.cbx.archive.v1".toByteArray()
    private const val SALT_LEN = 16

    fun write(
        out: OutputStream,
        bundle: CbxBundle,
        passphrase: ByteArray?,
        nowMs: Long = System.currentTimeMillis(),
        random: SecureRandom = SecureRandom(),
    ): CbxManifest {
        val bundleJson = encodeBundle(bundle)
        var saltHex: String? = null
        var nonceHex: String? = null
        val payload: ByteArray
        val payloadName: String
        if (passphrase != null) {
            if (passphrase.size < 4) throw CbxException.InvalidFormat("archive passphrase must be at least 4 bytes")
            val salt = ByteArray(SALT_LEN).also(random::nextBytes)
            val nonce = ByteArray(XChaCha20Poly1305.NONCE_LEN).also(random::nextBytes)
            val key = Argon2Kdf.deriveArchiveKey(passphrase, salt)
            payload = XChaCha20Poly1305.encrypt(key, nonce, bundleJson, ARCHIVE_AAD)
            key.fill(0)
            bundleJson.fill(0)
            saltHex = salt.toHex()
            nonceHex = nonce.toHex()
            payloadName = "payload.enc"
        } else {
            payload = bundleJson
            payloadName = "payload.json"
        }
        val manifest = CbxManifest(
            formatVersion = FORMAT_VERSION,
            createdAtMs = nowMs,
            encrypted = passphrase != null,
            historyCount = bundle.historyItems.size,
            groupCount = bundle.groups.size,
            vaultCount = bundle.vaultEntries.size,
            saltHex = saltHex,
            nonceHex = nonceHex,
        )
        val zip = ZipOutputStream(out)
        zip.setMethod(ZipOutputStream.DEFLATED)
        zip.putNextEntry(ZipEntry("manifest.json"))
        zip.write(encodeManifest(manifest))
        zip.closeEntry()
        zip.putNextEntry(ZipEntry(payloadName))
        zip.write(payload)
        zip.closeEntry()
        zip.finish()
        zip.flush()
        return manifest
    }

    fun writeToBytes(bundle: CbxBundle, passphrase: ByteArray?): ByteArray =
        ByteArrayOutputStream().also { write(it, bundle, passphrase) }.toByteArray()

    /** Reads just the manifest, so the UI can ask for a passphrase before decrypting. */
    fun readManifest(input: InputStream): CbxManifest {
        val entries = readEntries(input, setOf("manifest.json"))
        val raw = entries["manifest.json"] ?: throw CbxException.InvalidFormat("missing manifest.json")
        return decodeManifest(raw)
    }

    fun read(input: InputStream, passphrase: ByteArray?): Pair<CbxManifest, CbxBundle> {
        val entries = readEntries(input, setOf("manifest.json", "payload.json", "payload.enc"))
        val manifest = decodeManifest(entries["manifest.json"] ?: throw CbxException.InvalidFormat("missing manifest.json"))
        val bundleBytes = if (manifest.encrypted) {
            val pass = passphrase ?: throw CbxException.BadPassphrase()
            val salt = manifest.saltHex?.let { decodeHex(it, "salt") } ?: throw CbxException.InvalidFormat("missing salt in manifest")
            val nonce = manifest.nonceHex?.let { decodeHex(it, "nonce") } ?: throw CbxException.InvalidFormat("missing nonce in manifest")
            if (nonce.size != XChaCha20Poly1305.NONCE_LEN) throw CbxException.InvalidFormat("invalid archive nonce length")
            val cipher = entries["payload.enc"] ?: throw CbxException.InvalidFormat("missing payload.enc")
            val key = Argon2Kdf.deriveArchiveKey(pass, salt)
            try {
                XChaCha20Poly1305.decrypt(key, nonce, cipher, ARCHIVE_AAD)
            } catch (_: CryptoException) {
                throw CbxException.BadPassphrase()
            } finally {
                key.fill(0)
            }
        } else {
            entries["payload.json"] ?: throw CbxException.InvalidFormat("missing payload.json")
        }
        val bundle = try {
            decodeBundle(bundleBytes)
        } catch (e: CbxException) {
            throw e
        } catch (e: Exception) {
            throw CbxException.InvalidFormat("corrupt bundle payload: ${e.message}")
        } finally {
            bundleBytes.fill(0)
        }
        return manifest to bundle
    }

    fun readFromBytes(bytes: ByteArray, passphrase: ByteArray?) = read(ByteArrayInputStream(bytes), passphrase)

    private fun decodeHex(s: String, what: String): ByteArray = try {
        s.hexToBytes()
    } catch (e: Exception) {
        throw CbxException.InvalidFormat("decode $what: ${e.message}")
    }

    private fun readEntries(input: InputStream, wanted: Set<String>): Map<String, ByteArray> {
        val out = HashMap<String, ByteArray>()
        try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.name in wanted) out[e.name] = zip.readBytes()
                    zip.closeEntry()
                }
            }
        } catch (e: Exception) {
            throw CbxException.InvalidFormat("read zip container failed: ${e.message}")
        }
        if (out.isEmpty()) throw CbxException.InvalidFormat("not a .cbx archive")
        return out
    }

    // ---------------- JSON ----------------

    fun encodeManifest(m: CbxManifest): ByteArray {
        val bos = ByteArrayOutputStream()
        JsonWriter(OutputStreamWriter(bos, Charsets.UTF_8)).use { w ->
            w.setIndent("  ")
            w.serializeNulls = true
            w.beginObject()
            w.name("format_version").value(m.formatVersion.toLong())
            w.name("created_at_ms").value(m.createdAtMs)
            w.name("encrypted").value(m.encrypted)
            w.name("history_count").value(m.historyCount.toLong())
            w.name("group_count").value(m.groupCount.toLong())
            w.name("vault_count").value(m.vaultCount.toLong())
            w.name("salt_hex").value(m.saltHex)
            w.name("nonce_hex").value(m.nonceHex)
            w.endObject()
        }
        return bos.toByteArray()
    }

    fun decodeManifest(raw: ByteArray): CbxManifest = try {
        JsonReader(InputStreamReader(ByteArrayInputStream(raw), Charsets.UTF_8)).use { r ->
            var fv = -1; var created = 0L; var enc: Boolean? = null
            var hc = 0; var gc = 0; var vc = 0
            var salt: String? = null; var nonce: String? = null
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "format_version" -> fv = r.nextInt()
                    "created_at_ms" -> created = r.nextLong()
                    "encrypted" -> enc = r.nextBoolean()
                    "history_count" -> hc = r.nextInt()
                    "group_count" -> gc = r.nextInt()
                    "vault_count" -> vc = r.nextInt()
                    "salt_hex" -> salt = r.nullableString()
                    "nonce_hex" -> nonce = r.nullableString()
                    else -> r.skipValue()
                }
            }
            r.endObject()
            if (fv < 0 || enc == null) throw CbxException.InvalidFormat("corrupt manifest: missing fields")
            CbxManifest(fv, created, enc, hc, gc, vc, salt, nonce)
        }
    } catch (e: CbxException) {
        throw e
    } catch (e: Exception) {
        throw CbxException.InvalidFormat("corrupt manifest: ${e.message}")
    }

    fun encodeBundle(b: CbxBundle): ByteArray {
        val bos = ByteArrayOutputStream()
        JsonWriter(OutputStreamWriter(bos, Charsets.UTF_8)).use { w ->
            w.serializeNulls = true
            w.beginObject()
            w.name("groups").beginArray()
            for (g in b.groups) {
                w.beginObject()
                w.name("id").value(g.id)
                w.name("name").value(g.name)
                w.name("color").value(g.color)
                w.name("sort_order").value(g.sortOrder.toLong())
                w.name("created_at_ms").value(g.createdAtMs)
                w.endObject()
            }
            w.endArray()
            w.name("history_items").beginArray()
            for (it in b.historyItems) writeItem(w, it)
            w.endArray()
            w.name("vault_entries").beginArray()
            for (v in b.vaultEntries) {
                w.beginObject()
                w.name("id").value(v.id)
                w.name("title").value(v.title)
                w.name("username").value(v.username)
                w.name("password").value(v.password)
                w.name("note").value(v.note)
                w.name("auto_submit").value(v.autoSubmit)
                w.name("pinyin_index").value(v.pinyinIndex)
                w.name("updated_at_ms").value(v.updatedAtMs)
                w.name("url").value(v.url)
                w.endObject()
            }
            w.endArray()
            // serde serializes Vec<u8> as an array of numbers; keep it identical.
            w.name("blobs_raw").beginObject()
            for (k in b.blobsRaw.keys.sorted()) {
                w.name(k).beginArray()
                for (byte in b.blobsRaw.getValue(k)) w.value((byte.toInt() and 0xFF).toLong())
                w.endArray()
            }
            w.endObject()
            w.endObject()
        }
        return bos.toByteArray()
    }

    private fun writeItem(w: JsonWriter, item: CbxItem) {
        val s = item.summary
        w.beginObject()
        w.name("summary").beginObject()
        w.name("id").value(s.id)
        w.name("content_hash").value(s.contentHash)
        w.name("kind").value(s.kind.key)
        w.name("subtype").value(s.subtype.key)
        w.name("detected_lang").value(s.detectedLang)
        w.name("preview_text").value(s.previewText)
        w.name("alias").value(s.alias)
        w.name("ocr_text").value(s.ocrText)
        w.name("thumb_ref").value(s.thumbRef)
        w.name("source_app_name").value(s.sourceAppName)
        w.name("is_favorite").value(s.isFavorite)
        w.name("pin_order").value(s.pinOrder)
        w.name("group_id").value(s.groupId)
        w.name("use_count").value(s.useCount.toLong())
        w.name("byte_size").value(s.byteSize)
        w.name("meta_json").value(s.metaJson)
        w.name("created_at_ms").value(s.createdAtMs)
        w.name("updated_at_ms").value(s.updatedAtMs)
        if (s.pinOrder != null && s.pinScope != null) w.name("pin_scope").value(s.pinScope)
        w.endObject()
        w.name("full_text").value(item.fullText)
        w.name("payload_inline").value(item.payloadInline)
        w.name("blob_ref").value(item.blobRef)
        w.endObject()
    }

    fun decodeBundle(raw: ByteArray): CbxBundle {
        val groups = mutableListOf<CbxGroup>()
        val items = mutableListOf<CbxItem>()
        val vault = mutableListOf<CbxVaultEntry>()
        val blobs = LinkedHashMap<String, ByteArray>()
        JsonReader(InputStreamReader(ByteArrayInputStream(raw), Charsets.UTF_8)).use { r ->
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "groups" -> r.array { groups.add(readGroup(r)) }
                    "history_items" -> r.array { items.add(readItem(r)) }
                    "vault_entries" -> r.array { vault.add(readVault(r)) }
                    "blobs_raw" -> {
                        r.beginObject()
                        while (r.hasNext()) {
                            val key = r.nextName()
                            val bos = ByteArrayOutputStream()
                            r.beginArray()
                            while (r.hasNext()) bos.write(r.nextInt())
                            r.endArray()
                            blobs[key] = bos.toByteArray()
                        }
                        r.endObject()
                    }
                    else -> r.skipValue()
                }
            }
            r.endObject()
        }
        return CbxBundle(groups, items, vault, blobs)
    }

    private fun readGroup(r: JsonReader): CbxGroup {
        var id = 0L; var name = ""; var color: String? = null; var sort = 0; var created = 0L
        r.obj { k ->
            when (k) {
                "id" -> id = r.nextLong()
                "name" -> name = r.nextString()
                "color" -> color = r.nullableString()
                "sort_order" -> sort = r.nextInt()
                "created_at_ms" -> created = r.nextLong()
                else -> r.skipValue()
            }
        }
        return CbxGroup(id, name, color, sort, created)
    }

    private fun readItem(r: JsonReader): CbxItem {
        var summary: ClipSummary? = null
        var full = ""; var inline: String? = null; var blob: String? = null
        r.obj { k ->
            when (k) {
                "summary" -> summary = readSummary(r)
                "full_text" -> full = r.nextString()
                "payload_inline" -> inline = r.nullableString()
                "blob_ref" -> blob = r.nullableString()
                else -> r.skipValue()
            }
        }
        return CbxItem(summary ?: throw CbxException.InvalidFormat("history item without summary"), full, inline, blob)
    }

    private fun readSummary(r: JsonReader): ClipSummary {
        var id = 0L; var hash = ""; var kind = ClipKind.Text; var subtype = SmartSubtype.Plain
        var lang: String? = null; var preview = ""; var alias = ""; var ocr = ""
        var thumb: String? = null; var app: String? = null; var fav = false
        var pin: Long? = null; var scope: String? = null; var group: Long? = null
        var use = 1; var size = 0L; var meta = "{}"; var created = 0L; var updated = 0L
        r.obj { k ->
            when (k) {
                "id" -> id = r.nextLong()
                "content_hash" -> hash = r.nextString()
                "kind" -> kind = ClipKind.parse(r.nextString()) ?: throw CbxException.InvalidFormat("unknown clip kind")
                "subtype" -> subtype = SmartSubtype.parse(r.nextString())
                "detected_lang" -> lang = r.nullableString()
                "preview_text" -> preview = r.nextString()
                "alias" -> alias = r.nextString()
                "ocr_text" -> ocr = r.nextString()
                "thumb_ref" -> thumb = r.nullableString()
                "source_app_name" -> app = r.nullableString()
                "is_favorite", "is_pinned" -> fav = r.nextBoolean()
                "pin_order" -> pin = r.nullableLong()
                "pin_scope" -> scope = r.nullableString()
                "group_id" -> group = r.nullableLong()
                "use_count" -> use = r.nextInt()
                "byte_size" -> size = r.nextLong()
                "meta_json" -> meta = r.nextString()
                "created_at_ms" -> created = r.nextLong()
                "updated_at_ms" -> updated = r.nextLong()
                else -> r.skipValue()
            }
        }
        return ClipSummary(
            id = id, contentHash = hash, kind = kind, subtype = subtype, detectedLang = lang,
            previewText = preview, alias = alias, ocrText = ocr, thumbRef = thumb, sourceAppName = app,
            isFavorite = fav, pinOrder = pin, pinScope = if (pin != null) scope ?: FilterTab.All.pinScope else null,
            groupId = group, useCount = use, byteSize = size, metaJson = meta,
            createdAtMs = created, updatedAtMs = updated,
        )
    }

    private fun readVault(r: JsonReader): CbxVaultEntry {
        var id = 0L; var title = ""; var user = ""; var pass = ""; var note = ""
        var auto = false; var py = ""; var updated = 0L; var url = ""
        r.obj { k ->
            when (k) {
                "id" -> id = r.nextLong()
                "title" -> title = r.nextString()
                "username" -> user = r.nextString()
                "password" -> pass = r.nextString()
                "note" -> note = r.nextString()
                "auto_submit" -> auto = r.nextBoolean()
                "pinyin_index" -> py = r.nextString()
                "updated_at_ms" -> updated = r.nextLong()
                "url" -> url = r.nullableString() ?: ""
                else -> r.skipValue()
            }
        }
        return CbxVaultEntry(id, title, user, pass, note, auto, py, updated, url)
    }

    private inline fun JsonReader.array(each: () -> Unit) {
        beginArray()
        while (hasNext()) each()
        endArray()
    }

    private inline fun JsonReader.obj(each: (String) -> Unit) {
        beginObject()
        while (hasNext()) each(nextName())
        endObject()
    }

    private fun JsonReader.nullableString(): String? =
        if (peek() == JsonToken.NULL) { nextNull(); null } else nextString()

    private fun JsonReader.nullableLong(): Long? =
        if (peek() == JsonToken.NULL) { nextNull(); null } else nextLong()
}
