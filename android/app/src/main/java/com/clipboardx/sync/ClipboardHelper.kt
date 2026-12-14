package com.clipboardx.sync

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/** 剪贴板 / 分享 / 同步里流转的一条内容 */
sealed class ClipPayload {
    data class Text(val text: String) : ClipPayload()
    data class Rich(val text: String, val html: String) : ClipPayload()
    class Image(val bytes: ByteArray, val mime: String) : ClipPayload()
    data class Files(val names: List<String>) : ClipPayload()
}

/** A clipboard read plus the metadata privacy filtering needs. */
data class ClipRead(val payload: ClipPayload, val sensitive: Boolean, val label: String?)

object ClipboardHelper {
    private const val MAX_IMAGE_BYTES = 10 * 1024 * 1024
    const val LABEL = "ClipboardX"
    const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

    private fun cm(context: Context) =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    /** 读取剪贴板。Android 10+ 只有在前台且窗口获得焦点后才能读到内容。 */
    fun read(context: Context): ClipPayload? = readDetailed(context)?.payload

    fun readDetailed(context: Context): ClipRead? {
        val clip = cm(context).primaryClip ?: return null
        if (clip.itemCount == 0) return null
        val desc = clip.description
        val sensitive = desc?.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true
        val label = desc?.label?.toString()
        val item = clip.getItemAt(0)
        item.uri?.let { uri ->
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            if (mime != null && mime.startsWith("image/")) {
                val bytes = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
                if (bytes != null && bytes.isNotEmpty()) {
                    prepareImage(bytes, mime)?.let { return ClipRead(it, sensitive, label) }
                }
            } else if (item.text == null && item.htmlText == null) {
                val names = (0 until clip.itemCount).mapNotNull { i -> clip.getItemAt(i).uri?.let { describeUri(context, it) } }
                if (names.isNotEmpty()) return ClipRead(ClipPayload.Files(names), sensitive, label)
            }
        }
        val html = item.htmlText
        val text = (item.text ?: item.coerceToText(context))?.toString()
        if (!html.isNullOrBlank() && !text.isNullOrBlank()) return ClipRead(ClipPayload.Rich(text, html), sensitive, label)
        return if (text.isNullOrBlank()) null else ClipRead(ClipPayload.Text(text), sensitive, label)
    }

    /** "name (content://…)" so a file clip stays recognisable after its grant expires. */
    fun describeUri(context: Context, uri: Uri): String {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        return if (name.isNullOrBlank()) uri.toString() else "$name ($uri)"
    }

    /** 超过 10MB 的图片缩小并转成 JPEG，保证中转能收下 */
    fun prepareImage(bytes: ByteArray, mime: String): ClipPayload.Image? {
        if (bytes.size <= MAX_IMAGE_BYTES) return ClipPayload.Image(bytes, mime)
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        var scaled = bmp
        val maxSide = maxOf(bmp.width, bmp.height)
        if (maxSide > 2560) {
            val f = 2560f / maxSide
            scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * f).toInt(), (bmp.height * f).toInt(), true)
        }
        var quality = 90
        while (true) {
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (out.size() <= MAX_IMAGE_BYTES || quality <= 40) {
                return ClipPayload.Image(out.toByteArray(), "image/jpeg")
            }
            quality -= 15
        }
    }

    fun fingerprint(p: ClipPayload): String {
        val md = MessageDigest.getInstance("SHA-256")
        when (p) {
            is ClipPayload.Text -> md.update(("t:" + p.text.trim()).toByteArray())
            // Rich text compares by its plain text so an HTML copy and its synced plain copy match.
            is ClipPayload.Rich -> md.update(("t:" + p.text.trim()).toByteArray())
            is ClipPayload.Files -> md.update(("f:" + p.names.joinToString("\n")).toByteArray())
            is ClipPayload.Image -> {
                md.update("i:${p.bytes.size}:".toByteArray())
                md.update(p.bytes, 0, minOf(p.bytes.size, 256 * 1024))
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }.take(32)
    }

    fun writeText(context: Context, text: String, sensitive: Boolean = false) {
        val clip = ClipData.newPlainText(LABEL, text)
        markSensitive(clip, sensitive)
        cm(context).setPrimaryClip(clip)
    }

    fun writeHtml(context: Context, text: String, html: String) {
        cm(context).setPrimaryClip(ClipData.newHtmlText(LABEL, text, html))
    }

    fun writeImage(context: Context, file: File, mime: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val clip = ClipData(ClipDescription(LABEL, arrayOf(mime)), ClipData.Item(uri))
        markSensitive(clip, false)
        cm(context).setPrimaryClip(clip)
    }

    fun clear(context: Context) {
        if (Build.VERSION.SDK_INT >= 28) cm(context).clearPrimaryClip()
        else cm(context).setPrimaryClip(ClipData.newPlainText("", ""))
    }

    private fun markSensitive(clip: ClipData, sensitive: Boolean) {
        clip.description.extras = PersistableBundle().apply { putBoolean(EXTRA_IS_SENSITIVE, sensitive) }
    }
}
