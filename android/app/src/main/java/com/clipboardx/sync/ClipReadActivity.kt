package com.clipboardx.sync

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.launch

/**
 * Last-resort clipboard reader for the accessibility capture: an invisible, animation-less,
 * excluded-from-recents activity. Android 10+ lets the focused app read the clipboard, so it
 * reads once its window has focus, hands the result to [BackgroundCapture] and finishes.
 * Only used when the direct read and the accessibility focus overlay both failed.
 */
class ClipReadActivity : Activity() {
    private var done = false
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        App.init(this)
        noAnimation()
        // Never linger if focus does not arrive (another window on top, a locked screen…).
        main.postDelayed({ if (!done) { done = true; deliver(null) } }, FOCUS_TIMEOUT_MS)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        deliver(runCatching { ClipboardHelper.readDetailed(this) }.getOrNull())
    }

    private fun deliver(read: ClipRead?) {
        val source = intent?.getStringExtra(EXTRA_SOURCE)
        val hook = readHook
        if (hook != null) {
            hook(read)
        } else if (read != null) {
            val ctx = applicationContext
            App.scope.launch {
                runCatching { BackgroundCapture.deliver(ctx, read, source) }
                    .onSuccess { CaptureLog.add(ctx, "reader ${source ?: "?"}: " + CaptureLog.describe(it)); CaptureLog.toastIfFailed(it) }
                    .onFailure { CaptureLog.add(ctx, "reader ${source ?: "?"}: error ${it.javaClass.simpleName}: ${it.message}") }
            }
        } else {
            CaptureLog.add(applicationContext, "reader ${source ?: "?"}: no focus / could not read")
        }
        finish()
        noAnimation()
    }

    @Suppress("DEPRECATION")
    private fun noAnimation() {
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            overridePendingTransition(0, 0)
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SOURCE = "source_package"
        private const val FOCUS_TIMEOUT_MS = 1_500L

        /** Tests intercept the read here instead of saving it (keeps history and sync untouched). */
        @VisibleForTesting
        @Volatile
        var readHook: ((ClipRead?) -> Unit)? = null

        fun intent(context: Context, sourcePackage: String?): Intent =
            Intent(context, ClipReadActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or Intent.FLAG_ACTIVITY_NO_HISTORY,
                )
                .putExtra(EXTRA_SOURCE, sourcePackage)
    }
}
