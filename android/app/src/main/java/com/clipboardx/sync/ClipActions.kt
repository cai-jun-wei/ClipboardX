package com.clipboardx.sync

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import com.clipboardx.sync.data.ClipEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Writing history items and vault secrets back to the system clipboard. */
object ClipActions {
    private val main = Handler(Looper.getMainLooper())
    private var clearToken = 0

    /** Copies a history row (desktop "copy only" / "paste plain"). Returns false when nothing could be written. */
    suspend fun copy(context: Context, e: ClipEntity, plain: Boolean = false): Boolean {
        val payload = withContext(Dispatchers.IO) { App.history.payloadOf(e, plain) } ?: return false
        writePayload(context, payload)
        App.prefs.lastClipFingerprint = ClipboardHelper.fingerprint(payload)
        return true
    }

    suspend fun copyById(context: Context, id: Long, plain: Boolean = false): Boolean {
        val e = withContext(Dispatchers.IO) { App.history.get(id) } ?: return false
        return copy(context, e, plain)
    }

    suspend fun writePayload(context: Context, payload: ClipPayload) {
        when (payload) {
            is ClipPayload.Text -> withContext(Dispatchers.Main) { ClipboardHelper.writeText(context, payload.text) }
            is ClipPayload.Rich -> withContext(Dispatchers.Main) { ClipboardHelper.writeHtml(context, payload.text, payload.html) }
            is ClipPayload.Files -> withContext(Dispatchers.Main) { ClipboardHelper.writeText(context, payload.names.joinToString("\n")) }
            is ClipPayload.Image -> {
                val f = withContext(Dispatchers.IO) { shareFile(context, payload) }
                withContext(Dispatchers.Main) { ClipboardHelper.writeImage(context, f, payload.mime) }
            }
        }
    }

    /** Copies plain text (e.g. a decoded JWT or a formatted JSON) without touching history. */
    fun copyText(context: Context, text: String) {
        ClipboardHelper.writeText(context, text)
        App.prefs.lastClipFingerprint = ClipboardHelper.fingerprint(ClipPayload.Text(text))
    }

    /**
     * Copies a vault secret flagged IS_SENSITIVE (keyboards hide it, ClipboardX does not record it)
     * and, when enabled, clears the clipboard after 45 s — the Android stand-in for the desktop's
     * "restore clipboard after autofill".
     */
    fun copySecret(context: Context, secret: String, isPassword: Boolean) {
        ClipboardHelper.writeText(context, secret, sensitive = true)
        if (isPassword && App.prefs.clearCopiedSecrets) {
            val token = ++clearToken
            main.postDelayed({ if (token == clearToken) runCatching { ClipboardHelper.clear(context.applicationContext) } }, 45_000)
            App.toast(I18n.t("vault.secret_cleared"))
        } else {
            App.toast(I18n.t("preview.copied"))
        }
    }

    fun shareFile(context: Context, payload: ClipPayload.Image): File {
        val ext = when (payload.mime) {
            "image/jpeg" -> "jpg"; "image/webp" -> "webp"; "image/gif" -> "gif"; else -> "png"
        }
        val dir = File(context.cacheDir, "images").apply { mkdirs() }
        val f = File(dir, "clip_${ClipboardHelper.fingerprint(payload)}.$ext")
        if (!f.exists()) f.writeBytes(payload.bytes)
        return f
    }

    suspend fun shareImage(context: Context, e: ClipEntity) {
        val p = withContext(Dispatchers.IO) { App.history.payloadOf(e, false) } as? ClipPayload.Image ?: return
        val f = withContext(Dispatchers.IO) { shareFile(context, p) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
        val send = Intent(Intent.ACTION_SEND).setType(p.mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Desktop "另存 PNG": writes the image to Pictures/ClipboardX (MediaStore, Android 10+); older versions share it. */
    suspend fun saveImage(context: Context, e: ClipEntity): Boolean {
        val p = withContext(Dispatchers.IO) { App.history.payloadOf(e, false) } as? ClipPayload.Image ?: return false
        if (android.os.Build.VERSION.SDK_INT < 29) {
            shareImage(context, e)
            return false
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val ext = when (p.mime) { "image/jpeg" -> "jpg"; "image/webp" -> "webp"; "image/gif" -> "gif"; else -> "png" }
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "clipboardx_${System.currentTimeMillis()}.$ext")
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, p.mime)
                    put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ClipboardX")
                }
                val r = context.contentResolver
                val uri = r.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
                r.openOutputStream(uri)?.use { it.write(p.bytes) } ?: return@runCatching false
                true
            }.getOrDefault(false)
        }
    }
}
