package com.clipboardx.sync

import android.app.Activity
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 透明页面（快捷磁贴 / 通知按钮）：拿到窗口焦点后读取剪贴板，记入历史；
 * 已配对同步时同时发送到其他设备，然后立刻关闭。
 */
class SendClipboardActivity : Activity() {
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        App.init(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        val ctx = this
        CoroutineScope(Dispatchers.Main).launch {
            val outcome = Capture.captureClipboard(ctx, null, send = true, onlyIfNew = false)
            App.toast(Capture.describe(outcome))
            finish()
        }
    }
}
