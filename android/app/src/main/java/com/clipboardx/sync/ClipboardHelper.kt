package com.clipboardx.sync

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.PersistableBundle
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

sealed class ClipPayload {
    data class Text(val text: String) : ClipPayload()
    class Image(val bytes: ByteArray, val mime: String) : ClipPayload()
}

object ClipboardHelper {
    private const val MAX_IMAGE_BYTES = 10 * 1024 * 1024
    const val LABEL = "ClipboardX"

    private fun cm(context: Context) =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    /** 读取剪贴板。Android 10+ 只有在前台且窗口获得焦点后才能读到内容。 */
    fun read(context: Context): ClipPayload? {
        val clip = cm(context).primaryClip ?: return null
        if (clip.itemCount == 0) return null
        val item = clip.getItemAt(0)
        item.uri?.let { uri ->
            val mime = context.contentResolver.getType(uri)
            if (mime != null && mime.startsWith("image/")) {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes != null && bytes.isNotEmpty()) return prepareImage(bytes, mime)
            }
        }
        val text = item.coerceToText(context)?.toString()
        return if (text.isNullOrBlank()) null else ClipPayload.Text(text)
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
            is ClipPayload.Image -> {
                md.update("i:${p.bytes.size}:".toByteArray())
                md.update(p.bytes, 0, minOf(p.bytes.size, 256 * 1024))
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }.take(32)
    }

    fun writeText(context: Context, text: String) {
        val clip = ClipData.newPlainText(LABEL, text)
        cm(context).setPrimaryClip(clip)
    }

    fun writeImage(context: Context, file: File, mime: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val clip = ClipData(ClipDescription(LABEL, arrayOf(mime)), ClipData.Item(uri))
        if (Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", false)
            }
        }
        cm(context).setPrimaryClip(clip)
    }
}
