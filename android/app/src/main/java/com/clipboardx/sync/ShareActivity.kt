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

/** 系统分享入口：接收文字或图片并发送到其他设备 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!SyncRepository.prefs.isPaired) {
            SyncRepository.toastMain("请先在 ClipboardX 里设置匹配码")
            finish()
            return
        }
        val intent = intent
        CoroutineScope(Dispatchers.Main).launch {
            val payload = withContext(Dispatchers.IO) { runCatching { readShare(intent) }.getOrNull() }
            if (payload == null) {
                SyncRepository.toastMain("没有可发送的内容")
            } else {
                val res = SyncRepository.send(payload)
                SyncRepository.toastMain(
                    res.fold({ "已发送到其他设备" }, { "发送失败：${it.message}" }),
                )
            }
            finish()
        }
    }

    private fun readShare(intent: Intent): ClipPayload? {
        if (intent.action != Intent.ACTION_SEND) return null
        val type = intent.type ?: return null
        if (type.startsWith("image/")) {
            val uri: Uri = (
                if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                ) ?: return null
            val mime = contentResolver.getType(uri) ?: type
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
            return ClipboardHelper.prepareImage(bytes, mime)
        }
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        return if (text.isNullOrBlank()) null else ClipPayload.Text(text)
    }
}
