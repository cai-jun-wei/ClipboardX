package com.clipboardx.sync

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import com.clipboardx.core.CaptureDebouncer
import com.clipboardx.core.CopyEventMatcher
import com.clipboardx.core.CopySource
import kotlinx.coroutines.launch

/**
 * Opt-in background capture (Android 10+ blocks background clipboard reads).
 *
 * Listens only for events that signal a copy — a click on a "复制 / Copy" button, a "已复制 /
 * Copied" toast or announcement, a text selection collapsing — and never reads window content
 * (canRetrieveWindowContent=false). Event text is compared against fixed label lists in memory
 * and dropped; it is never stored or logged.
 *
 * On a trigger it reads the clipboard: directly first, then through a 1×1 transparent focusable
 * accessibility overlay (the focused window's app may read the clipboard), and as a last
 * resort through the invisible [ClipReadActivity]. Reads go to [BackgroundCapture].
 */
class ClipCaptureAccessibilityService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val debouncer = CaptureDebouncer()
    private var lastForeground: String? = null
    private var imePackages: Set<String> = emptySet()
    private val selectionNonEmpty = HashMap<String, Boolean>()
    private var overlay: View? = null

    override fun onCreate() {
        super.onCreate()
        App.init(this)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
        App.prefs.a11yCaptureExpected = true
        CaptureLog.add(applicationContext, "a11y service started")
        imePackages = runCatching {
            getSystemService(InputMethodManager::class.java)?.enabledInputMethodList?.map { it.packageName }?.toSet()
        }.getOrNull().orEmpty()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString()
        if (pkg == packageName) return
        val kind = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> CopyEventMatcher.Kind.Click
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> CopyEventMatcher.Kind.LongClick
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> CopyEventMatcher.Kind.SelectionChanged
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> CopyEventMatcher.Kind.Notification
            AccessibilityEvent.TYPE_ANNOUNCEMENT -> CopyEventMatcher.Kind.Announcement
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> CopyEventMatcher.Kind.WindowState
            else -> CopyEventMatcher.Kind.Other
        }
        if (kind == CopyEventMatcher.Kind.WindowState && pkg != null &&
            pkg !in CopySource.SYSTEM_PACKAGES && pkg !in imePackages
        ) {
            lastForeground = pkg
        }

        var wasNonEmpty = false
        var nowEmpty = false
        if (kind == CopyEventMatcher.Kind.SelectionChanged) {
            val key = pkg.orEmpty()
            nowEmpty = event.fromIndex < 0 || event.fromIndex == event.toIndex
            wasNonEmpty = selectionNonEmpty[key] == true
            selectionNonEmpty[key] = !nowEmpty
        }

        val texts = ArrayList<CharSequence?>(event.text.size + 1).apply {
            addAll(event.text)
            add(event.contentDescription)
        }
        val strength = CopyEventMatcher.classify(
            kind = kind,
            texts = texts,
            className = event.className,
            isPassword = event.isPassword,
            selectionWasNonEmpty = wasNonEmpty,
            selectionNowEmpty = nowEmpty,
            editable = event.className?.contains("EditText") == true,
        )
        if (strength == CopyEventMatcher.Strength.None) return

        val source = CopySource.resolve(pkg, lastForeground, packageName, imePackages)
        // Blacklisted apps: don't even read the clipboard.
        if (CopySource.isBlacklisted(source, App.prefs.appBlacklist)) return

        val delay = debouncer.offer(strength, SystemClock.uptimeMillis()) ?: return
        val strong = strength == CopyEventMatcher.Strength.Strong
        main.postDelayed({
            debouncer.onRun(SystemClock.uptimeMillis())
            readClipboard(source, allowActivity = strong)
        }, delay)
    }

    private fun readClipboard(source: String?, allowActivity: Boolean) {
        val direct = runCatching { ClipboardHelper.readDetailed(this) }.getOrNull()
        if (direct == null && !allowActivity) CaptureLog.add(applicationContext, "a11y ${source ?: "?"}: weak trigger, direct read blocked, trying overlay")
        if (direct != null) {
            deliver(direct, source)
            return
        }
        if (!readViaOverlay(source, allowActivity) && allowActivity) launchReader(source)
    }

    /** Adds a 1×1 transparent focusable TYPE_ACCESSIBILITY_OVERLAY window and reads once it has focus. */
    private fun readViaOverlay(source: String?, allowActivity: Boolean): Boolean {
        if (overlay != null) return true
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        var handled = false
        val view = object : View(this) {
            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (!hasWindowFocus || handled) return
                handled = true
                val read = runCatching { ClipboardHelper.readDetailed(this@ClipCaptureAccessibilityService) }.getOrNull()
                removeOverlay()
                if (read != null) deliver(read, source) else if (allowActivity) launchReader(source) else CaptureLog.add(applicationContext, "a11y ${source ?: "?"}: weak trigger, overlay could not read")
            }
        }
        val lp = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // Focusable (no FLAG_NOT_FOCUSABLE) but never touchable, and never the IME target so
            // the keyboard of the app underneath stays put.
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            windowAnimations = 0
        }
        val added = runCatching { wm.addView(view, lp) }.isSuccess
        if (!added) return false
        overlay = view
        // Focus normally arrives within a frame or two; if it never does, try once more and fall back.
        main.postDelayed({
            if (handled) return@postDelayed
            handled = true
            val read = runCatching { ClipboardHelper.readDetailed(this) }.getOrNull()
            removeOverlay()
            if (read != null) deliver(read, source) else if (allowActivity) launchReader(source) else CaptureLog.add(applicationContext, "a11y ${source ?: "?"}: weak trigger, overlay could not read")
        }, OVERLAY_TIMEOUT_MS)
        return true
    }

    private fun removeOverlay() {
        val v = overlay ?: return
        overlay = null
        runCatching { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeViewImmediate(v) }
    }

    private fun launchReader(source: String?) {
        runCatching { startActivity(ClipReadActivity.intent(this, source)) }
            .onFailure { CaptureLog.add(applicationContext, "a11y ${source ?: "?"}: reader activity blocked (${it.javaClass.simpleName})") }
    }

    private fun deliver(read: ClipRead, source: String?) {
        val ctx = applicationContext
        App.scope.launch {
            runCatching { BackgroundCapture.deliver(ctx, read, source) }
                .onSuccess { CaptureLog.add(ctx, "a11y ${source ?: "?"}: " + CaptureLog.describe(it)); CaptureLog.toastIfFailed(it) }
                .onFailure { CaptureLog.add(ctx, "a11y ${source ?: "?"}: error ${it.javaClass.simpleName}: ${it.message}") }
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        // Reached when the user turns the service off (the process is still alive). A system
        // kill skips this, which is how Settings tells "turned off" from "dropped by the system".
        App.prefs.a11yCaptureExpected = false
        CaptureLog.add(applicationContext, "a11y service turned off")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        running = false
        CaptureLog.add(applicationContext, "a11y service stopped")
        main.removeCallbacksAndMessages(null)
        debouncer.reset()
        removeOverlay()
        super.onDestroy()
    }

    companion object {
        private const val OVERLAY_TIMEOUT_MS = 400L

        /** True while the system has this service bound in our process. */
        @Volatile
        var running: Boolean = false
            private set
    }
}
