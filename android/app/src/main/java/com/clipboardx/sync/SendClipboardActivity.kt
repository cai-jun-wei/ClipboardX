package com.clipboardx.sync

import android.app.Activity
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 透明页面：拿到窗口焦点后读取剪贴板并发送，然后立刻关闭 */
class SendClipboardActivity : Activity() {
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!SyncRepository.prefs.isPaired) {
            SyncRepository.toastMain("请先在 ClipboardX 里设置匹配码")
            finish()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        val ctx = this
        CoroutineScope(Dispatchers.Main).launch {
            val msg = SyncRepository.sendClipboard(ctx, onlyIfNew = false)
            msg?.let { SyncRepository.toastMain(it) }
            finish()
        }
    }
}
