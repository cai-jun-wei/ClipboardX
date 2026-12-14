package com.clipboardx.sync

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 系统分享入口：把分享来的文字、图片或文件记入历史；已配对同步时同时发送到其他设备。
 * 分享是 Android 上唯一能知道来源应用的入口（referrer），应用黑名单在这里生效。
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        App.init(this)
        val intent = intent
        val sourcePackage = referrer?.takeIf { it.scheme == "android-app" }?.host
            ?: callingPackage
        CoroutineScope(Dispatchers.Main).launch {
            val payload = withContext(Dispatchers.IO) { runCatching { readShare(intent) }.getOrNull() }
            if (payload == null) {
                App.toast(I18n.t("toast.nothing"))
            } else {
                val outcome = Capture.save(payload, appLabel(sourcePackage), send = true, sourcePackage = sourcePackage, onlyIfNew = false)
                App.toast(
                    when (outcome) {
                        is Capture.Outcome.Saved -> outcome.sent ?: I18n.t("toast.share_saved")
                        else -> Capture.describe(outcome)
                    },
                )
            }
            finish()
        }
    }

    private fun appLabel(pkg: String?): String? {
        if (pkg == null) return null
        return runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrNull() ?: pkg
    }

    @Suppress("DEPRECATION")
    private fun streams(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else intent.getParcelableExtra(Intent.EXTRA_STREAM),
        )
        Intent.ACTION_SEND_MULTIPLE ->
            (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
        else -> emptyList()
    }

    private fun readShare(intent: Intent): ClipPayload? {
        val type = intent.type ?: return null
        val uris = streams(intent)
        if (type.startsWith("image/") && uris.size == 1) {
            val uri = uris[0]
            val mime = contentResolver.getType(uri) ?: type
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
            return ClipboardHelper.prepareImage(bytes, mime)
        }
        if (uris.isNotEmpty()) return ClipPayload.Files(uris.map { ClipboardHelper.describeUri(this, it) })
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        val html = intent.getStringExtra(Intent.EXTRA_HTML_TEXT)
        if (!text.isNullOrBlank() && !html.isNullOrBlank()) return ClipPayload.Rich(text, html)
        return if (text.isNullOrBlank()) null else ClipPayload.Text(text)
    }
}
